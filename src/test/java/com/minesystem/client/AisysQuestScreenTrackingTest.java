package com.minesystem.client;

import com.minesystem.tasks.Quest;
import com.minesystem.tasks.QuestStore;
import com.minesystem.tasks.Step;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class AisysQuestScreenTrackingTest {
    @Test
    void taskActionsRequireTheBoundWorldSlotStoreAndTaskToken(@TempDir Path directory) {
        Object world = new Object();
        Object otherWorld = new Object();
        QuestStore slotA = QuestStore.load(directory.resolve("slot-a").toFile());
        QuestStore slotB = QuestStore.load(directory.resolve("slot-b").toFile());
        Quest taskA = task("same-id");
        Quest taskB = task("same-id");
        slotA.put(taskA);
        slotB.put(taskB);
        long tokenA = slotA.taskToken(taskA);

        assertTrue(AisysQuestScreen.taskActionCurrent(world, world, slotA, slotA,
                "same-id", tokenA));
        assertFalse(AisysQuestScreen.taskActionCurrent(world, world, slotA, slotB,
                "same-id", tokenA), "colliding task ids from a switched slot cannot dispatch");
        assertFalse(AisysQuestScreen.taskActionCurrent(world, otherWorld, slotA, slotA,
                "same-id", tokenA), "an old world document cannot dispatch");
        assertFalse(AisysQuestScreen.taskActionCurrent(world, world, slotA, slotA,
                "same-id", tokenA + 1), "replaced-task tokens are rejected");
    }

    private static Quest task(String id) {
        Quest quest = new Quest(id, "Task", "", "ai", "");
        quest.steps.add(new Step("s1", Step.CUSTOM, "", 1, "Manual step"));
        return quest;
    }
}
