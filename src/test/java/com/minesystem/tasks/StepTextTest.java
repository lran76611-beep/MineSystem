package com.minesystem.tasks;

import org.junit.jupiter.api.Test;

import java.util.function.BiFunction;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The player's wording of a quest step. Registry-dependent names are supplied by a pure lookup so these
 * assertions remain deterministic when Minecraft registries are not initialized.
 */
class StepTextTest {
    private static final BiFunction<String, String, String> NO_REGISTRY = (kind, id) -> null;

    @Test void aStepWithoutDescriptionIsItsActionAndTarget() {
        assertEquals("Collect minecraft:stone ×4", StepText.line(Step.COLLECT, "minecraft:stone", 4, "", NO_REGISTRY));
        assertEquals("Defeat minecraft:zombie", StepText.line(Step.KILL, "minecraft:zombie", 1, "", NO_REGISTRY));
        assertEquals("Gain 30 XP", StepText.line(Step.XP, "", 30, "", NO_REGISTRY));
        assertEquals("Manual step", StepText.line(Step.CUSTOM, "", 1, "", NO_REGISTRY));
    }

    @Test void anFtbStepNeverShowsItsRawTaskId() {
        String described = StepText.line(Step.FTB_TASK, "5CE79CE60BD5FC4D", 1, "点击「欢迎来到CTNH!」任务完成确认", NO_REGISTRY);
        assertEquals("点击「欢迎来到CTNH!」任务完成确认", described);
        String bare = StepText.line(Step.FTB_TASK, "5CE79CE60BD5FC4D", 1, "", NO_REGISTRY);
        assertFalse(bare.contains("5CE79CE60BD5FC4D"), bare);
        assertFalse(bare.isBlank());
        String quest = StepText.line(Step.FTB_QUEST, "1B4FFE71B4C66E14", 1, "", NO_REGISTRY);
        assertFalse(quest.contains("1B4FFE71B4C66E14"), quest);
    }

    @Test void aDescriptionLeadsAndTheTargetFollowsOnlyWhenItIsNotNamed() {
        assertEquals("Gather stone — Collect minecraft:stone ×4",
                StepText.line(Step.COLLECT, "minecraft:stone", 4, "Gather stone", NO_REGISTRY));
        assertEquals("拿到 twilightforest:lamp_of_cinders",
                StepText.line(Step.COLLECT, "twilightforest:lamp_of_cinders", 1,
                        "拿到 twilightforest:lamp_of_cinders", NO_REGISTRY),
                "a description that already names the target is not repeated");
        assertEquals("Talk to the guide", StepText.line(Step.CUSTOM, "", 1, "Talk to the guide", NO_REGISTRY));
    }

    @Test void neitherTheTypeTagNorTheModelFormLeaks() {
        String line = StepText.line(Step.COLLECT, "avaritia:infinity_ingot", 1, "留在包里别丢", NO_REGISTRY);
        assertFalse(line.contains("[collect]"), line);
        assertTrue(line.startsWith("留在包里别丢"));
    }

    @Test void tagsAndSpecialTargetsReadAsWords() {
        assertEquals("any \"ingots\"", StepText.name(Step.COLLECT, "#forge:ingots", NO_REGISTRY));
        assertEquals("any hostile mob", StepText.name(Step.KILL, "any_hostile", NO_REGISTRY));
        assertEquals("unknown:thing", StepText.name(Step.COLLECT, "unknown:thing", NO_REGISTRY), "unknown ids are not guessed");
        assertEquals("Bring any \"logs\" here", StepText.names("Bring #minecraft:logs here", NO_REGISTRY));
        assertEquals("at 12:30", StepText.names("at 12:30", NO_REGISTRY));
    }

    @Test void aTooLongStepKeepsItsConcretePartAndShortensTheDescription() {
        Step step = new Step("s", Step.COLLECT, "gtceu:raw_pyrite", 16, "挖粗黄铁矿".repeat(20));
        String label = StepText.line(step, 80);
        assertTrue(label.codePointCount(0, label.length()) <= 80, label);
        assertTrue(label.contains("×16") && label.contains("gtceu:raw_pyrite"), "the concrete part survives: " + label);
        assertTrue(label.contains("…"), label);
        assertEquals(StepText.line(new Step("t", Step.COLLECT, "a:b", 2, "short"), 80), StepText.line(new Step("t", Step.COLLECT, "a:b", 2, "short")));
    }

    @Test void formatTokenNamesFallBackInsteadOfShowingLiteralPercentS() {
        assertEquals("粗黄铁矿", StepText.pickLabel("粗黄铁矿", "粗%s"));
        assertEquals("粗黄铁矿", StepText.pickLabel("粗%s", "粗黄铁矿"));
        org.junit.jupiter.api.Assertions.assertNull(StepText.pickLabel("粗%s", "粗%s"));
        org.junit.jupiter.api.Assertions.assertNull(StepText.pickLabel("Raw %1$s", null));
        assertEquals("粗 %", StepText.pickLabel("粗 %", null));
    }

    @Test void pureLookupResolvesLocalizedTargetIdsAndKillEntityBeforeItemCollision() {
        BiFunction<String, String, String> lookup = (kind, id) -> {
            if (Step.KILL.equals(kind) && id.equals("minecraft:zombie")) return "Zombie name";
            if (id.equals("minecraft:stone")) return "Stone name";
            if (id.equals("example:biome")) return "Biome name";
            return null;
        };
        assertEquals("Collect Stone name ×4", StepText.line(Step.COLLECT, "minecraft:stone", 4, "", lookup));
        assertEquals("Defeat Zombie name", StepText.line(Step.KILL, "minecraft:zombie", 1, "", lookup));
        assertEquals("Visit Biome name", StepText.line(Step.VISIT, "example:biome", 1, "", lookup));
        assertEquals("Bring Stone name", StepText.line(Step.COLLECT, "minecraft:stone", 2, "Bring minecraft:stone", lookup));
    }

    @Test void tagTokensRemainTagsInProseAndUnknownIdsRemainExact() {
        BiFunction<String, String, String> lookup = (kind, id) -> id.equals("minecraft:logs") ? "Oak Logs" : null;
        assertEquals("Bring any \"logs\" here", StepText.names("Bring #minecraft:logs here", lookup));
        assertEquals("Keep unresolved:mod_item, (unknown:thing)!",
                StepText.names("Keep unresolved:mod_item, (unknown:thing)!", lookup));
        assertEquals("any \"logs\"", StepText.name(Step.COLLECT, "#forge:logs", lookup));
    }

    @Test void untranslatedTagsShowExampleItemsAndFtbPromptAndOrTargetsJoinCleanly() throws Exception {
        var previous = net.minecraft.locale.Language.getInstance();
        try {
            var zhValues = com.google.gson.JsonParser.parseString(java.nio.file.Files.readString(
                    java.nio.file.Path.of("src/main/resources/assets/minesystem/lang/zh_cn.json"),
                    java.nio.charset.StandardCharsets.UTF_8)).getAsJsonObject();
            net.minecraft.locale.Language.inject(new net.minecraft.locale.Language() {
                @Override public String getOrDefault(String key) { return getOrDefault(key, key); }
                @Override public String getOrDefault(String key, String fallback) {
                    return zhValues.has(key) ? zhValues.get(key).getAsString() : fallback;
                }
                @Override public boolean has(String key) { return zhValues.has(key); }
                @Override public boolean isDefaultRightToLeft() { return false; }
                @Override public net.minecraft.util.FormattedCharSequence getVisualOrder(net.minecraft.network.chat.FormattedText text) {
                    return net.minecraft.util.FormattedCharSequence.forward(text.getString(), net.minecraft.network.chat.Style.EMPTY);
                }
            });

            // 1. Localized tag name wins when available
            String localized = StepText.name(Step.COLLECT, "#minecraft:logs", NO_REGISTRY,
                    (k, t) -> new StepText.TagDisplay("原木", java.util.List.of(), false, false));
            assertEquals("任意「原木」", localized);

            // 2. Untranslated tag with >2 example items lists examples + "等，详见 FTB 任务书"
            String withMore = StepText.name(Step.COLLECT, "#pack:exotic_ores", NO_REGISTRY,
                    (k, t) -> new StepText.TagDisplay(null, java.util.List.of("粉碎铁矿", "粉碎铜矿"), true, true));
            assertEquals("任意同类物品（如：粉碎铁矿、粉碎铜矿 等，详见 FTB 任务书）", withMore);

            // 3. Untranslated tag with 1-2 example items lists examples + "详见 FTB 任务书" without "等"
            String exactTwo = StepText.name(Step.COLLECT, "#pack:pair", NO_REGISTRY,
                    (k, t) -> new StepText.TagDisplay(null, java.util.List.of("物品甲", "物品乙"), false, true));
            assertEquals("任意同类物品（如：物品甲、物品乙，详见 FTB 任务书）", exactTwo);

            // 4. Untranslated empty tag after registry check prompts FTB quest book
            String emptyChecked = StepText.name(Step.COLLECT, "#pack:empty_tag", NO_REGISTRY,
                    (k, t) -> new StepText.TagDisplay(null, java.util.List.of(), false, true));
            assertEquals("任意「empty_tag」（详见 FTB 任务书）", emptyChecked);

            // 5. Legacy filter placeholder never displays as "标签选择器"
            String legacyPlaceholder = StepText.name(Step.COLLECT, "itemfilters:tag",
                    (k, id) -> "标签选择器", null);
            assertEquals("符合筛选条件的物品（详见 FTB 任务书）", legacyPlaceholder);

            // 6. Pipe-separated OR targets render cleanly for 2 items and >3 items
            BiFunction<String, String, String> mixers = (k, id) -> switch (id) {
                case "gtceu:lv_mixer" -> "LV 搅拌机";
                case "ctnhcore:mechanical_mixer" -> "动力搅拌器";
                case "a:1" -> "甲";
                case "a:2" -> "乙";
                case "a:3" -> "丙";
                case "a:4" -> "丁";
                default -> null;
            };
            assertEquals("LV 搅拌机 或 动力搅拌器",
                    StepText.name(Step.COLLECT, "gtceu:lv_mixer|ctnhcore:mechanical_mixer", mixers, null));
            assertEquals("甲、乙 等 4 种之一",
                    StepText.name(Step.COLLECT, "a:1|a:2|a:3|a:4", mixers, null));
        } finally {
            net.minecraft.locale.Language.inject(previous);
        }
    }

    @Test void resolverFailuresAreNotSilentlyConvertedToRawIds() {
        var failure = new IllegalStateException("registry bug");
        assertSame(failure, assertThrows(IllegalStateException.class,
                () -> StepText.name(Step.COLLECT, "example:item", (kind, id) -> { throw failure; })));
    }
    @Test void theRequirementStaysConcreteEvenWhenTheDescriptionNamesTheItemInPassing() {
        // The reported page: the first step's description says "烧成铜锭" in passing, so line() keeps the
        // description and drops the concrete part; the requirement must still say what the step watches.
        String need = StepText.requirement(Step.SMELT, "minecraft:copper_ingot", 16, null, NO_REGISTRY);
        assertTrue(need.endsWith("minecraft:copper_ingot ×16"), need);
        BiFunction<String, String, String> named = (kind, id) -> id.equals("minecraft:copper_ingot") ? "铜锭" : null;
        String spoken = StepText.requirement(Step.SMELT, "minecraft:copper_ingot", 16, null, named);
        assertEquals(StepText.action(Step.SMELT) + " 铜锭 ×16", spoken, "the action word, the display name and the amount");
        assertEquals("", StepText.requirement(Step.COLLECT, "", 1, null, NO_REGISTRY),
                "a step with nothing concrete needs nothing");
    }

    @Test void anFtbRequirementSpellsOutTheGoalsOwnConditionsButNeverItsId() {
        com.minesystem.goals.BaseGoal goal = new com.minesystem.goals.BaseGoal();
        goal.id = "mineral-ingots";
        goal.ftbQuestId = "5BA86B01337A91D5";
        goal.completions.add(condition(Step.SMELT, "minecraft:iron_ingot", 16));
        goal.completions.add(condition(Step.SMELT, "minecraft:copper_ingot", 16));

        String need = StepText.requirement(Step.FTB_QUEST, "5BA86B01337A91D5", 1, goal, NO_REGISTRY);
        assertTrue(need.contains("minecraft:iron_ingot ×16"), need);
        assertTrue(need.contains("minecraft:copper_ingot ×16"), need);
        assertFalse(need.contains("5BA86B01337A91D5"), "the quest id is never what the player is asked for: " + need);
        assertEquals("", StepText.requirement(Step.FTB_QUEST, "5BA86B01337A91D5", 1, null, NO_REGISTRY),
                "an unresolved goal shows nothing rather than a raw id");
        assertEquals("", StepText.requirement(Step.FTB_TASK, "5CE79CE60BD5FC4D", 1, null, NO_REGISTRY));
    }

    @Test void aGoalWithManyConditionsIsCappedAtFourAndWordlessOnesAreSkipped() {
        com.minesystem.goals.BaseGoal goal = new com.minesystem.goals.BaseGoal();
        goal.id = "many";
        goal.completions.add(condition("manual", "", 1));
        goal.completions.add(condition(Step.FTB_TASK, "5CE79CE60BD5FC4D", 1));
        for (int i = 0; i < 6; i++) goal.completions.add(condition(Step.COLLECT, "example:item_" + i, 2));

        String need = StepText.requirement(Step.FTB_QUEST, "5BA86B01337A91D5", 1, goal, NO_REGISTRY);
        assertTrue(need.endsWith("…"), need);
        assertEquals(4, need.split("example:item_").length - 1, "at most four conditions are spelled out: " + need);
        assertFalse(need.contains("5CE79CE60BD5FC4D"), need);
        assertFalse(need.startsWith("、"), need);
    }

    private static com.minesystem.goals.BaseGoal.Completion condition(String type, String target, int amount) {
        com.minesystem.goals.BaseGoal.Completion completion = new com.minesystem.goals.BaseGoal.Completion();
        completion.type = type;
        completion.target = target;
        completion.amount = amount;
        return completion;
    }

    @Test void bundledEnglishAndChineseLanguageFilesDriveTaskRewardAndGoalText() throws Exception {
        var previous = net.minecraft.locale.Language.getInstance();
        try {
            for (String locale : new String[] { "en_us", "zh_cn" }) {
                var values = com.google.gson.JsonParser.parseString(java.nio.file.Files.readString(
                        java.nio.file.Path.of("src/main/resources/assets/minesystem/lang/" + locale + ".json")))
                        .getAsJsonObject();
                net.minecraft.locale.Language.inject(new net.minecraft.locale.Language() {
                    @Override public String getOrDefault(String key) { return getOrDefault(key, key); }
                    @Override public String getOrDefault(String key, String fallback) {
                        return values.has(key) ? values.get(key).getAsString() : fallback;
                    }
                    @Override public boolean has(String key) { return values.has(key); }
                    @Override public boolean isDefaultRightToLeft() { return false; }
                    @Override public net.minecraft.util.FormattedCharSequence getVisualOrder(net.minecraft.network.chat.FormattedText text) {
                        return net.minecraft.util.FormattedCharSequence.forward(text.getString(), net.minecraft.network.chat.Style.EMPTY);
                    }
                });
                assertEquals(locale.equals("zh_cn") ? "手动步骤" : "Manual step",
                        StepText.line(Step.CUSTOM, "", 1, "", NO_REGISTRY));
                assertEquals(locale.equals("zh_cn") ? "7 点经验" : "7 XP",
                        new Reward("r", Reward.XP, "", 7, "").describe());
                assertEquals(locale.equals("zh_cn") ? "未完成" : "Not done",
                        com.minesystem.goals.GoalPresentation.label(false, false));
            }
            net.minecraft.locale.Language.inject(new net.minecraft.locale.Language() {
                @Override public String getOrDefault(String key) { return key; }
                @Override public String getOrDefault(String key, String fallback) { return fallback; }
                @Override public boolean has(String key) { return false; }
                @Override public boolean isDefaultRightToLeft() { return false; }
                @Override public net.minecraft.util.FormattedCharSequence getVisualOrder(net.minecraft.network.chat.FormattedText text) {
                    return net.minecraft.util.FormattedCharSequence.forward(text.getString(), net.minecraft.network.chat.Style.EMPTY);
                }
            });
            assertEquals("Manual step", StepText.line(Step.CUSTOM, "", 1, "", NO_REGISTRY));
            assertEquals("7 XP", new Reward("r", Reward.XP, "", 7, "").describe());
            assertEquals("Not done", com.minesystem.goals.GoalPresentation.label(false, false));
        } finally {
            net.minecraft.locale.Language.inject(previous);
        }
    }
}

