package com.minesystem.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.minesystem.chat.ChatStore;
import com.minesystem.chat.ContextCompactor;
import com.minesystem.llm.LlmClient;
import java.io.File;
import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

/**
 * {@code /minesystem clear} deletes the log, but two things outlive it unless they are cleared with
 * it: the summary of the older part of that same conversation, and the cache accounting the
 * hover prints. Both are readings taken from the log rather than parts of it, which is exactly
 * why deleting the log did not touch them — and why the first request after a clear still
 * carried "（更早对话的摘要…）", a summary of the conversation the player had just asked to
 * forget.
 */
class ForgetConversationTest {

    private static AgentLoop loop() throws IOException {
        File log = Files.createTempFile("aisys-forget", ".jsonl").toFile();
        log.deleteOnExit();
        return new AgentLoop(new ChatStore(log), new ToolRegistry(), new LlmClient());
    }

    private static ContextCompactor compactorOf(AgentLoop loop) throws Exception {
        Field field = AgentLoop.class.getDeclaredField("compactor");
        field.setAccessible(true);
        return (ContextCompactor) field.get(loop);
    }

    @Test
    void forgettingDropsTheSummaryOfTheDeletedConversation() throws Exception {
        AgentLoop loop = loop();
        ContextCompactor compactor = compactorOf(loop);
        compactor.record("玩家在下界找铁砧，聊了半小时。", 12);
        assertTrue(compactor.hasSummary(), "the fixture has to start with something to forget");

        loop.forgetConversation();

        assertFalse(compactor.hasSummary(), "the summary describes the log that was just deleted");
        assertEquals(0, compactor.compactedUpTo(),
                "the cursor counted messages that no longer exist, so it would point into the "
                        + "middle of the next conversation");
    }

    @Test
    void forgettingDropsTheCacheAccounting() throws Exception {
        AgentLoop loop = loop();
        loop.cacheStats().record(new LlmClient.Usage(2000, 40, 1600, 400));
        assertTrue(loop.cacheStats().cacheReported(), "the fixture has to start with a rate");

        loop.forgetConversation();

        assertFalse(loop.cacheStats().cacheReported(),
                "the rate measured one prompt in one conversation");
        assertEquals(0, loop.cacheStats().rounds());
        assertEquals(0, loop.cacheStats().prompt());
        assertEquals(-1, loop.cacheStats().hitRate(), 1e-9);
    }

    @Test
    void forgettingTwiceIsHarmless() throws Exception {
        // The command can be typed twice, and the second one finds nothing to clear.
        AgentLoop loop = loop();
        loop.forgetConversation();
        loop.forgetConversation();
        assertFalse(loop.cacheStats().cacheReported());
        assertFalse(compactorOf(loop).hasSummary());
    }

    @Test
    void theClearCommandAsksTheLoopToForget() throws IOException {
        // The wiring is the whole fix: forgetConversation() is correct on its own and useless
        // until the command that deletes the log calls it. Nothing else in the client does.
        Path file = Path.of("src/main/java/com/minesystem/client/AisysClientCommands.java");
        String[] lines = Files.readString(file, StandardCharsets.UTF_8).split("\n");
        int clearAt = -1;
        for (int i = 0; i < lines.length; i++) {
            if (lines[i].contains("store.clearAll()")) clearAt = i;
        }
        assertTrue(clearAt >= 0, "the clear command no longer calls clearAll(); update this test");

        int end = -1;
        for (int i = clearAt; i < lines.length; i++) {
            if (lines[i].contains("return ok ? 1 : 0")) { end = i; break; }
        }
        assertTrue(end > clearAt);
        boolean forgets = false;
        for (int i = clearAt; i < end; i++) {
            if (lines[i].contains("forgetConversation()")) forgets = true;
        }
        assertTrue(forgets, "clearing the log leaves a summary of it in the next request");
    }

    @Test
    void clearingAlsoCancelsSpeechAndRebindsHudBeforeReturningToTheWorld() throws IOException {
        String source = Files.readString(Path.of("src/main/java/com/minesystem/client/AisysClientCommands.java"),
                StandardCharsets.UTF_8);
        int clear = source.indexOf("boolean ok = store.clearAll()");
        int returned = source.indexOf("return ok ? 1 : 0", clear);
        assertTrue(clear >= 0 && returned > clear);
        String command = source.substring(clear, returned);
        int cancel = command.indexOf("voice.onChatStoreChanged()");
        int unbind = command.indexOf("hud.rebindStore(null)");
        int rebind = command.indexOf("hud.rebindStore(store)");
        int close = command.indexOf("setScreen(null)");
        assertTrue(cancel > 0 && unbind > cancel && rebind > unbind && close > rebind,
                "same-object clear must invalidate old speech and HUD before the old page closes");
    }
}
