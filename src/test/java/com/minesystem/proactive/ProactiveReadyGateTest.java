package com.minesystem.proactive;

import com.minesystem.agent.AgentLoop;
import com.minesystem.chat.ChatStore;
import com.minesystem.llm.LlmClient;
import com.minesystem.llm.ProviderSpec;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import static org.junit.jupiter.api.Assertions.*;

class ProactiveReadyGateTest {
    private static final long MS = 1_000_000L;

    @AfterEach void restoreShared() { ProactiveReadyGate.shared().disarm(); }

    private static void frames(ProactiveReadyGate gate, long fromMs, long toMs, long stepMs) {
        for (long t = fromMs; t <= toMs; t += stepMs) gate.frame(t * MS);
    }

    @Test void neverArmedGateIsOpen() {
        assertTrue(new ProactiveReadyGate().ready(0));
    }

    @Test void armedGateIsClosedUntilThreeStableSeconds() {
        ProactiveReadyGate gate = new ProactiveReadyGate();
        gate.arm(0);
        assertFalse(gate.ready(0));
        frames(gate, 1000, 3900, 16);
        assertFalse(gate.ready(4000), "just under three stable seconds");
        frames(gate, 3916, 4100, 16);
        assertTrue(gate.ready(4200));
        assertEquals("frame rate stable", gate.reason());
    }

    @Test void slowFrameRestartsTheWindow() {
        ProactiveReadyGate gate = new ProactiveReadyGate();
        gate.arm(0);
        frames(gate, 1000, 3500, 16);
        gate.frame(3500 * MS + 60 * MS + 1_000_000L); // a 61 ms frame
        long after = 3561;
        frames(gate, after + 16, after + 2900, 16);
        assertFalse(gate.ready(7000), "window restarted at the slow frame");
        frames(gate, after + 2916, after + 3200, 16);
        assertTrue(gate.ready(7000));
    }

    @Test void maxWaitOpensWithoutFrames() {
        ProactiveReadyGate gate = new ProactiveReadyGate();
        gate.arm(10_000);
        assertFalse(gate.ready(10_000 + 44_999));
        assertTrue(gate.ready(10_000 + 45_000));
        assertTrue(gate.reason().startsWith("max wait"));
    }

    @Test void playerMessageOpensImmediatelyAndStaysOpen() {
        ProactiveReadyGate gate = new ProactiveReadyGate();
        gate.arm(0);
        gate.openForSession();
        assertTrue(gate.ready(1));
        gate.frame(0); gate.frame(500 * MS); // later jank does not close it
        assertTrue(gate.ready(2));
        assertEquals("player message", gate.reason());
    }

    @Test void rearmClosesAgain() {
        ProactiveReadyGate gate = new ProactiveReadyGate();
        gate.arm(0);
        gate.openForSession();
        gate.arm(100_000);
        assertFalse(gate.ready(100_001));
    }

    @Test void controllerRefusesWithWaitingReasonWhileClosedAndTestButtonBypassesIt(@TempDir Path root) throws Exception {
        var controller = new ProactiveController(ProactiveSettings.load(root.toFile()));
        ProactiveReadyGate.shared().arm(System.currentTimeMillis());
        assertEquals(ProactiveController.WAITING_FOR_STABLE_FRAMES, controller.refuse(null));
        ProactiveReadyGate.shared().openForSession();
        assertNotEquals(ProactiveController.WAITING_FOR_STABLE_FRAMES, controller.refuse(null));
        // tryNow needs a live client (AisysMod), so pin its bypass at the source: it opens the gate before anything else.
        String source = java.nio.file.Files.readString(Path.of("src/main/java/com/minesystem/proactive/ProactiveController.java"));
        int tryNow = source.indexOf("public String tryNow()");
        int open = source.indexOf("ProactiveReadyGate.shared().openForSession()", tryNow);
        int collect = source.indexOf("collect(player)", tryNow);
        assertTrue(tryNow > 0 && open > tryNow && open < collect, "test button must open the gate before collecting/refusing");
    }

    @Test void sendProactiveIsRefusedWhileClosedAndUserMessageOpensTheGate() throws Exception {
        LlmClient client = new LlmClient() {
            @Override public ChatResult chat(ProviderSpec spec, List<com.google.gson.JsonObject> messages,
                    List<com.google.gson.JsonObject> tools, StreamCallback stream) {
                return new ChatResult("ok", List.of());
            }
        };
        AgentLoop loop = new AgentLoop(ChatStore.memoryOnly(), new com.minesystem.agent.ToolRegistry(), client) {
            @Override protected ProviderSpec providerForTurn() { return ProviderSpec.defaults("custom"); }
        };
        try {
            ProactiveReadyGate.shared().arm(System.currentTimeMillis());
            assertFalse(loop.sendProactive("obs", "", false, null));
            loop.sendUserMessage("hello", new AgentLoop.AgentCallback() {
                @Override public void onChunk(String delta) { }
                @Override public void onComplete(String text) { }
                @Override public void onError(String error) { }
                @Override public void onCancelled(String text) { }
            });
            assertTrue(ProactiveReadyGate.shared().ready(System.currentTimeMillis()));
        } finally { loop.shutdown(); }
    }

    @Test void planningAnnouncementWaitsForTheGateThenProceeds() throws Exception {
        ProactiveReadyGate gate = new ProactiveReadyGate();
        gate.arm(System.currentTimeMillis());
        AtomicBoolean result = new AtomicBoolean();
        AtomicBoolean finished = new AtomicBoolean();
        Thread worker = new Thread(() -> {
            result.set(AgentLoop.awaitProactiveGate(gate, () -> true, 20_000));
            finished.set(true);
        });
        worker.start();
        Thread.sleep(400);
        assertFalse(finished.get(), "announcement must not proceed while the gate is closed");
        gate.openForSession();
        worker.join(5000);
        assertTrue(finished.get());
        assertTrue(result.get());
    }

    @Test void waitingAnnouncementGivesUpWhenNoLongerWanted() {
        ProactiveReadyGate gate = new ProactiveReadyGate();
        gate.arm(System.currentTimeMillis());
        assertFalse(AgentLoop.awaitProactiveGate(gate, () -> false, 20_000));
    }
}
