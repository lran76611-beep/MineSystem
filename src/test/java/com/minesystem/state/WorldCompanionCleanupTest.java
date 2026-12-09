package com.minesystem.state;

import com.minesystem.chat.ChatStore;
import com.minesystem.llm.LlmClient;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Files;
import java.nio.file.Path;
import static org.junit.jupiter.api.Assertions.*;

class WorldCompanionCleanupTest {
    @TempDir Path root;

    private Path config() throws Exception { return Files.createDirectories(root.resolve("config")); }
    private String key(Path world) { return WorldCompanionCleanup.singleplayerKey(world); }
    private Path record(Path path) throws Exception {
        Files.createDirectories(path.getParent()); Files.writeString(path, "retained evidence"); return path;
    }
    private void directoryLink(Path link, Path target) throws Exception {
        if (System.getProperty("os.name").startsWith("Windows")) {
            Process process = new ProcessBuilder("cmd", "/c", "mklink", "/J", link.toString(), target.toString())
                    .redirectErrorStream(true).start();
            String output = new String(process.getInputStream().readAllBytes());
            assertEquals(0, process.waitFor(), output);
        } else {
            Files.createSymbolicLink(link, target);
        }
    }

    @Test void successfulDeleteRemovesAllSlotsAndExactLegacyFilesButPreservesOtherData() throws Exception {
        Path config = config(); Path world = Files.createDirectories(root.resolve("world"));
        CompanionSlots slots = CompanionSlots.open(config.toFile(), key(world));
        slots.activate(slots.active().id());
        record(slots.active().dir().toPath().resolve("chat.jsonl"));
        record(slots.create("second").dir().toPath().resolve("goals.json"));
        Path save = slots.active().dir().toPath().getParent().getParent();
        Path base = config.resolve("minesystem"); String safe = CompanionSlots.safeName(key(world));
        Path oldWorld = record(base.resolve("worlds").resolve(safe).resolve("journal.json"));
        Path oldQuest = record(base.resolve("quests").resolve(safe + ".json"));
        CompanionSlots other = CompanionSlots.open(config.toFile(), key(root.resolve("world (1)")));
        other.activate(other.active().id());
        Path otherChat = record(other.active().dir().toPath().resolve("chat.jsonl"));
        Path nameOnly = record(base.resolve("saves").resolve(CompanionSlots.safeName("sp_world")).resolve("keep.json"));
        Path multiplayer = record(CompanionSlots.open(config.toFile(), "mp_localhost").active().dir().toPath().resolve("chat.jsonl"));
        Path global = record(base.resolve("prompts.json"));
        assertFalse(WorldCompanionCleanup.deleteAfterWorldRemoval(config, world), "existing world must protect its data");
        assertTrue(Files.exists(save));
        Files.delete(world);
        assertTrue(WorldCompanionCleanup.deleteAfterWorldRemoval(config, world));
        assertFalse(Files.exists(save)); assertFalse(Files.exists(oldWorld)); assertFalse(Files.exists(oldQuest));
        for (Path keep : new Path[]{otherChat, nameOnly, multiplayer, global})
            assertEquals("retained evidence", Files.readString(keep));
        assertTrue(WorldCompanionCleanup.deleteAfterWorldRemoval(config, world), "repeated notification is harmless");
    }

    @Test void samePathRecreationStartsOfflineWithNoOldConversationEvenInTheSameSession() throws Exception {
        Path config = config(); Path world = Files.createDirectories(root.resolve("world"));
        CompanionContext context = new CompanionContext(config.toFile());
        context.refresh(key(world)); context.activate(context.slots().active().id());
        context.chatStore().add(LlmClient.userMsg("old conversation"));
        ChatStore old = context.chatStore();
        assertFalse(context.forgetDeletedWorld(root.resolve("other")));
        assertSame(old, context.chatStore());
        Files.delete(world);
        assertTrue(context.forgetDeletedWorld(world));
        assertNull(context.boundWorldKey());
        assertNull(context.chatStore().file());
        assertTrue(context.chatStore().history().isEmpty());
        assertTrue(WorldCompanionCleanup.deleteAfterWorldRemoval(config, world));
        Files.createDirectory(world);
        assertTrue(context.refresh(key(world)));
        assertFalse(context.isActivated()); assertFalse(context.state().firstMeetingDone());
        assertTrue(context.chatStore().history().isEmpty());
    }

    @Test void linkedChildDoesNotDeleteItsDestination() throws Exception {
        Path config = config(); Path world = root.resolve("removed");
        var slots = CompanionSlots.open(config.toFile(), key(world));
        Path outside = record(root.resolve("outside/keep.txt"));
        directoryLink(slots.active().dir().toPath().resolve("linked"), outside.getParent());
        assertTrue(WorldCompanionCleanup.deleteAfterWorldRemoval(config, world));
        assertEquals("retained evidence", Files.readString(outside));
    }

    @Test void redirectedParentCannotDeleteAnExternalSave() throws Exception {
        Path config = config(); Path base = Files.createDirectories(config.resolve("minesystem"));
        Path world = root.resolve("removed");
        Path external = Files.createDirectories(root.resolve("external"));
        Path evidence = record(external.resolve(CompanionSlots.safeName(key(world))).resolve("keep.txt"));
        directoryLink(base.resolve("saves"), external);
        assertFalse(WorldCompanionCleanup.deleteAfterWorldRemoval(config, world));
        assertEquals("retained evidence", Files.readString(evidence));
    }
}
