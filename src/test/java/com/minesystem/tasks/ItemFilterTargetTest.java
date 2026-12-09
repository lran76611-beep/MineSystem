package com.minesystem.tasks;

import com.minesystem.conditions.Targets;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ItemFilterTargetTest {

    @Test
    void targetsIdentifiesFilterPlaceholdersAndParsesPipeAlternatives() {
        assertTrue(Targets.isFilterPlaceholder("itemfilters:tag"));
        assertTrue(Targets.isFilterPlaceholder("ITEMFILTERS:OR"));
        assertTrue(Targets.isFilterPlaceholder("ftbfiltersystem:smart_filter"));
        assertFalse(Targets.isFilterPlaceholder("#minecraft:logs"));
        assertFalse(Targets.isFilterPlaceholder("minecraft:oak_log"));

        assertTrue(Targets.containsFilterPlaceholder("minecraft:stone|itemfilters:tag"));
        assertFalse(Targets.containsFilterPlaceholder("gtceu:lv_mixer|ctnhcore:mechanical_mixer"));
        assertEquals(List.of("gtceu:lv_mixer", "ctnhcore:mechanical_mixer"),
                Targets.alternatives(" gtceu:lv_mixer | ctnhcore:mechanical_mixer | "));
        assertEquals(List.of("#minecraft:logs"), Targets.alternatives("#minecraft:logs"));
    }

    @Test
    void createQuestRejectsFilterPlaceholderTargetsAndAllowsTagsAndOrLists() {
        Quest badTag = new Quest("q1", "Bad", "", "ai", "");
        String errTag = QuestTools.addModelSteps(badTag, JsonParser.parseString(
                "[{\"type\":\"collect\",\"target\":\"itemfilters:tag\",\"amount\":1}]").getAsJsonArray());
        assertNotNull(errTag, "itemfilters:tag must be rejected");
        assertTrue(errTag.contains("itemfilters:tag"), errTag);

        Quest badOr = new Quest("q2", "Bad OR", "", "ai", "");
        String errOr = QuestTools.addModelSteps(badOr, JsonParser.parseString(
                "[{\"type\":\"collect\",\"target\":\"minecraft:stone|itemfilters:or\",\"amount\":1}]").getAsJsonArray());
        assertNotNull(errOr, "filter placeholder inside OR list must be rejected");

        Quest badSmart = new Quest("q3", "Bad Smart", "", "ai", "");
        assertNotNull(QuestTools.addModelSteps(badSmart, JsonParser.parseString(
                "[{\"type\":\"collect\",\"target\":\"ftbfiltersystem:smart_filter\",\"amount\":1}]").getAsJsonArray()));

        Quest good = new Quest("q4", "Good", "", "ai", "");
        String ok = QuestTools.addModelSteps(good, JsonParser.parseString(
                "[{\"type\":\"collect\",\"target\":\"#minecraft:logs\",\"amount\":8},"
                        + "{\"type\":\"collect\",\"target\":\"gtceu:lv_mixer|ctnhcore:mechanical_mixer\",\"amount\":1}]")
                .getAsJsonArray());
        assertNull(ok, "tags and pipe-separated OR alternatives must be accepted: " + ok);
        assertEquals(2, good.steps.size());
        assertEquals("#minecraft:logs", good.steps.get(0).target);
        assertEquals("gtceu:lv_mixer|ctnhcore:mechanical_mixer", good.steps.get(1).target);
    }
}
