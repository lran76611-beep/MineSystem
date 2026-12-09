package com.minesystem.tasks;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class StepPresentationTest {
    @Test
    void concreteActionAndTargetSurviveGenericLongDescriptions() {
        String generic = "完成附近的重要工作 ".repeat(30);
        Step collect = new Step("s1", Step.COLLECT, "minecraft:iron_ingot", 16, generic);
        Step kill = new Step("s2", Step.KILL, "minecraft:zombie", 4, generic);

        assertTrue(collect.label().endsWith("收集 minecraft:iron_ingot ×16"), collect.label());
        assertTrue(collect.label().contains("…"), "the verbose description is bounded before the concrete suffix");
        assertTrue(kill.label().endsWith("击杀 minecraft:zombie ×4"), kill.label());
    }

    @Test
    void everyKnownKindKeepsItsChineseActionAndLiteralTarget() {
        assertAction(Step.COLLECT, "#forge:ores/iron", "收集 #forge:ores/iron ×3");
        assertAction(Step.CRAFT, "minecraft:torch", "合成 minecraft:torch ×3");
        assertAction(Step.SMELT, "minecraft:glass", "冶炼 minecraft:glass ×3");
        assertAction(Step.VISIT, "minecraft:the_nether", "到达 minecraft:the_nether");
        assertAction(Step.KILL, "any_hostile", "击杀 any_hostile ×3");
        assertAction(Step.PLACE, "#minecraft:logs", "放置 #minecraft:logs ×3");
        assertAction(Step.ADVANCEMENT, "minecraft:story/root#crafting", "完成进度 minecraft:story/root#crafting");
        assertAction(Step.XP, "", "获得经验 ×3");
        assertAction(Step.CUSTOM, "Talk to the guide", "手动 Talk to the guide");
        assertAction(Step.CHAT, "Tell the guide about the cave", "手动 Tell the guide about the cave");
    }

    @Test
    void targetlessLegacyAndNullFieldsAreHonestAndWellFormed() {
        Step legacy = new Step();
        legacy.type = Step.CHAT;
        legacy.target = "";
        legacy.desc = "聊聊旧矿洞";
        String chat = legacy.label();
        assertTrue(chat.contains("手动 （目标缺失）"), chat);
        assertTrue(chat.startsWith("[chat]"));

        Step absent = new Step();
        absent.type = null;
        absent.target = null;
        absent.desc = null;
        String missing = absent.label();
        assertTrue(missing.contains("手动 （目标缺失）"), missing);
        assertWellFormed(missing);

        String xp = StepPresentation.label(Step.XP, null, 12, null, 80);
        assertTrue(xp.endsWith("获得经验 ×12"), xp);
        assertWellFormed(chat);
    }

    @Test
    void longQualifiedTargetsRetainNamespaceAndDistinguishingTailWithinHudLimit() {
        String target = "examplemod:" + "very_long_path_".repeat(20) + "_rare_finish";
        String label = StepPresentation.label(Step.KILL, target, 9,
                "击败某种强大的敌人", TaskHudProjection.STEP_LABEL_CODE_POINT_LIMIT);
        assertTrue(label.codePointCount(0, label.length()) <= TaskHudProjection.STEP_LABEL_CODE_POINT_LIMIT);
        assertTrue(label.contains("examplemod:"), label);
        assertTrue(label.contains("rare_finish"), label);
        assertTrue(label.endsWith(" ×9"), label);
        assertWellFormed(label);
    }

    @Test
    void supplementaryUnicodeAndMalformedSurrogatesAreSafelyBounded() {
        String malformed = "描述😀".repeat(80) + "\uD800";
        String label = StepPresentation.label(Step.CRAFT, "examplemod:" + "😀".repeat(100) + "tail",
                2, malformed, 80);
        assertTrue(label.codePointCount(0, label.length()) <= 80);
        assertTrue(label.endsWith("合成 examplemod:…😀😀😀😀😀😀😀😀😀😀😀😀😀😀😀😀😀😀😀😀tail ×2")
                        || label.contains("examplemod:") && label.endsWith("tail ×2"), label);
        assertWellFormed(label);
    }

    private static void assertAction(String type, String target, String expectedSuffix) {
        String label = StepPresentation.label(type, target, 3, "", 160);
        assertTrue(label.endsWith(expectedSuffix), label);
    }

    private static void assertWellFormed(String value) {
        for (int i = 0; i < value.length(); i++) {
            char ch = value.charAt(i);
            if (Character.isHighSurrogate(ch)) {
                assertTrue(i + 1 < value.length() && Character.isLowSurrogate(value.charAt(i + 1)), value);
                i++;
            } else {
                assertFalse(Character.isLowSurrogate(ch), value);
            }
        }
    }
}
