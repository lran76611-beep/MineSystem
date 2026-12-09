package com.minesystem.tasks;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;

class QuestReadWatermarkTest {

    @Test
    void existingQuestsStartReadAndNewQuestsSurviveWatermarkReload(@TempDir Path dir) throws Exception {
        Quest legacy = new Quest();
        legacy.id = "legacy";
        legacy.title = "legacy quest";
        legacy.createdAt = System.currentTimeMillis();
        Files.writeString(dir.resolve("quests.json"), "[" + legacy.toJson() + "]",
                StandardCharsets.UTF_8);

        QuestStore store = QuestStore.load(dir.toFile());
        assertEquals(0, store.unreadCount(), "quests present during first load are already read");

        Quest first = new Quest("first-new", "new quest", "", "ai", "");
        first.createdAt = System.currentTimeMillis() + 1000;
        store.put(first);
        store.save();
        assertEquals(1, store.unreadCount());

        store.markRead();
        assertEquals(0, store.unreadCount());

        Quest second = new Quest("second-new", "another new quest", "", "ai", "");
        second.createdAt = System.currentTimeMillis() + 2000;
        store.put(second);
        store.save();
        assertEquals(1, store.unreadCount());

        QuestStore reloaded = QuestStore.load(dir.toFile());
        assertEquals(1, reloaded.unreadCount(), "the read watermark must survive reinitialization");
        reloaded.markRead();
        assertEquals(0, reloaded.unreadCount());
    }
}
