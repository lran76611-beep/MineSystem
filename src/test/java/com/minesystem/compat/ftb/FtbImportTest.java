package com.minesystem.compat.ftb;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.minesystem.goals.BaseGoal;
import com.minesystem.goals.GoalProgress;
import com.minesystem.goals.GoalSet;
import com.minesystem.tasks.Reward;
import net.minecraft.nbt.CompoundTag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Reading a modpack's FTB Quests as goals.
 *
 * <p>The mapping changed direction: a pack's quests are acceptance criteria, so they become goal
 * nodes - grouped by the pack's own chapters - and the tasks under them are the agent's to propose.
 * These tests are written in the pack's own SNBT dialect, because a parser that only handles pretty
 * JSON would pass here and fail on every real file; the shapes used are the ones measured in a real
 * pack, not invented ones.
 */
class FtbImportTest {

    private static final String HEX_A = "7942A6A571A4C5EB";
    private static final String HEX_B = "58920EE9A298549B";
    private static final String HEX_TASK = "1234567890ABCDEF";

    /** A chapter file as FTB writes it, trimmed to the fields that matter. */
    private static String chapter(String... quests) {
        return """
                {
                	filename: "TESTCHAPTER00001"
                	id: "TESTCHAPTER00001"
                	order_index: 0
                	title: "从零开始"
                	quests: [
                %s
                	]
                }
                """.formatted(String.join("\n", quests));
    }

    private static CompoundTag questTag(String snbt) throws Exception {
        CompoundTag chapter = Snbt.parse(chapter(snbt));
        return chapter.getList("quests", net.minecraft.nbt.Tag.TAG_COMPOUND).getCompound(0);
    }

    /** Maps one quest the way build() does, with its own id in its own chapter. */
    private static BaseGoal oneGoal(String snbt, String chapterKey) throws Exception {
        CompoundTag raw = questTag(snbt);
        Map<String, String> index = new HashMap<>();
        index.put(raw.getString("id"), chapterKey);
        return FtbImport.toGoal(raw, chapterKey, index);
    }

    @Test
    void aQuestBecomesAGoalNodeWithItsTasksAsConditions() throws Exception {
        BaseGoal goal = oneGoal("""
                		{
                			id: "%s"
                			title: "先找点木头"
                			x: -3.5d
                			y: 0.0d
                			tasks: [{
                				id: "%s"
                				type: "item"
                				item: { count: 8, id: "minecraft:oak_log" }
                				count: 8L
                				consume_items: false
                			}]
                		}""".formatted(HEX_A, HEX_TASK), "从零开始");

        assertNotNull(goal);
        assertEquals("先找点木头", goal.title);
        assertEquals("从零开始", goal.chapter, "the node belongs to the chapter it was declared in");
        assertEquals(-3.5, goal.x, "FTB coordinates are preserved for graph layout");
        assertEquals(0.0, goal.y, "zero-valued FTB coordinates remain explicit");
        assertEquals(1, goal.conditions().size());

        BaseGoal.Completion condition = goal.conditions().get(0);
        assertEquals("collect", condition.type);
        assertEquals("minecraft:oak_log", condition.target);
        assertEquals(8, condition.amount);
    }

    @Test
    void severalTasksAllBecomeConditions() throws Exception {
        // The reason conditions are a list: 29% of one pack's quests have more than one watchable
        // task, and taking only the first would complete those nodes after one part was done.
        BaseGoal goal = oneGoal("""
                		{
                			id: "%s"
                			tasks: [
                				{ id: "1", type: "item", item: { count: 8, id: "minecraft:oak_log" } }
                				{ id: "2", type: "kill", entity: "minecraft:zombie", value: 3L }
                			]
                		}""".formatted(HEX_A), "章节");

        assertEquals(2, goal.conditions().size(), "both tasks are conditions");
        assertEquals("collect", goal.conditions().get(0).type);
        assertEquals("kill", goal.conditions().get(1).type);

        // And the node is not met until both are.
        GoalProgress progress = new GoalProgress("ftb");
        progress.setProgress(goal.id, goal.conditions().get(0), 8);
        assertFalse(progress.conditionsMet(goal.id, goal));
        progress.setProgress(goal.id, goal.conditions().get(1), 3);
        assertTrue(progress.conditionsMet(goal.id, goal));
    }

    @Test
    void aBareItemIdStringIsRead() throws Exception {
        // The more common shape in a real pack - 448 of them against 337 object forms - and only
        // the object form used to be handled, losing about half of every pack's items.
        BaseGoal goal = oneGoal("""
                		{
                			id: "%s"
                			tasks: [{
                				id: "%s"
                				type: "item"
                				item: "minecraft:apple"
                			}]
                		}""".formatted(HEX_A, HEX_TASK), "章节");

        assertEquals("collect", goal.conditions().get(0).type);
        assertEquals("minecraft:apple", goal.conditions().get(0).target);
        assertEquals(1, goal.conditions().get(0).amount);
    }

    @Test
    void anItemStackWithNbtIsReadByItsId() throws Exception {
        // A full stack: Count with a capital C, and a `tag` that is the stack's NBT rather than an
        // item tag - reading that field as a tag name would ask for an item that does not exist.
        BaseGoal goal = oneGoal("""
                		{
                			id: "%s"
                			tasks: [{
                				id: "%s"
                				type: "item"
                				item: {
                					Count: 1
                					id: "twilightforest:naga_chestplate"
                					tag: { Damage: 0 }
                				}
                			}]
                		}""".formatted(HEX_A, HEX_TASK), "章节");

        assertEquals("twilightforest:naga_chestplate", goal.conditions().get(0).target);
        assertEquals(1, goal.conditions().get(0).amount);
    }

    @Test
    void anItemTaskAskingForSeveralReadsTheCountBesideTheItem() throws Exception {
        BaseGoal goal = oneGoal("""
                		{
                			id: "%s"
                			tasks: [{
                				id: "%s"
                				type: "item"
                				item: { id: "minecraft:diamond" }
                				count: 4L
                			}]
                		}""".formatted(HEX_A, HEX_TASK), "章节");

        assertEquals("minecraft:diamond", goal.conditions().get(0).target);
        assertEquals(4, goal.conditions().get(0).amount);
    }

    @Test
    void theOtherTaskKindsBecomeTheirOwnConditions() throws Exception {
        BaseGoal goal = oneGoal("""
                		{
                			id: "%s"
                			tasks: [
                				{ id: "1", type: "kill", entity: "minecraft:blaze", value: 10L }
                				{ id: "2", type: "dimension", dimension: "minecraft:the_nether" }
                				{ id: "3", type: "biome", biome: "minecraft:desert" }
                				{ id: "4", type: "advancement", advancement: "minecraft:story/iron_tools" }
                				{ id: "5", type: "xp", value: 30L }
                			]
                		}""".formatted(HEX_A), "章节");

        assertEquals("kill", goal.conditions().get(0).type);
        assertEquals("minecraft:blaze", goal.conditions().get(0).target);
        assertEquals(10, goal.conditions().get(0).amount);

        assertEquals("visit", goal.conditions().get(1).type);
        assertEquals("minecraft:the_nether", goal.conditions().get(1).target);

        // Prefixed, because a biome id and a dimension id are both namespaced ids.
        assertEquals("visit", goal.conditions().get(2).type);
        assertEquals("biome:minecraft:desert", goal.conditions().get(2).target);

        assertEquals("advancement", goal.conditions().get(3).type);
        assertEquals("minecraft:story/iron_tools", goal.conditions().get(3).target);

        assertEquals("xp", goal.conditions().get(4).type);
        assertEquals(30, goal.conditions().get(4).amount);
    }

    @Test
    void aTaskThatCannotBeWatchedBecomesGuidance() throws Exception {
        // Not a condition, because it cannot be checked - and not dropped either: the agent is told
        // what the pack asked for, so the tasks it proposes can take it into account.
        BaseGoal goal = oneGoal("""
                		{
                			id: "%s"
                			tasks: [
                				{ id: "1", type: "stat", stat: "minecraft:walk_one_cm", value: 1000L }
                				{ id: "2", type: "item", item: { count: 1, id: "minecraft:stone" } }
                			]
                		}""".formatted(HEX_A), "章节");

        assertEquals(1, goal.conditions().size(), "only the watchable task is a condition");
        assertEquals("collect", goal.conditions().get(0).type);
        assertTrue(goal.taskHints.contains("minecraft:walk_one_cm"),
                "the unwatchable requirement is stated: " + goal.taskHints);
    }

    @Test
    void aQuestWithNothingWatchableNeedsConfirming() throws Exception {
        // Keep the legacy test name: a valid FTB checkmark is not a local/manual confirmation.
        BaseGoal goal = oneGoal("""
                		{
                			id: "%s"
                			tasks: [{ id: "1", type: "checkmark" }]
                		}""".formatted(HEX_A), "章节");

        assertEquals(1, goal.conditions().size());
        BaseGoal.Completion condition = goal.conditions().get(0);
        assertEquals(com.minesystem.tasks.Step.FTB_TASK, condition.type);
        assertEquals("1", condition.target, "the original raw task ID is preserved");
        assertEquals("checkmark", condition.originalType);
        assertFalse(condition.isObjective(), "FTB owns the native checkmark state");
        assertFalse(condition.isManual(), "the checkmark is server-read, not AI-confirmed");
        assertFalse(goal.hasObjectiveCondition());
        assertTrue(goal.taskHints.contains("ftb_task"));
        assertTrue(goal.taskHints.contains("ftb_quest_binding="));
    }

    @Test
    void missingOrMalformedCheckmarkIdsRemainUnwatchable() throws Exception {
        BaseGoal goal = oneGoal("""
                		{
                			id: "%s"
                			tasks: [{ type: "checkmark" }, { id: "not-hex", type: "checkmark" }]
                		}""".formatted(HEX_A), "章节");

        assertFalse(goal.completions.stream().anyMatch(condition ->
                com.minesystem.tasks.Step.FTB_TASK.equals(condition.type)),
                "invalid task ids must not become server-auto-completable metadata");
        assertTrue(goal.completions.get(0).isManual(), "unknown requirements remain non-detected");
        assertTrue(goal.taskHints.contains("ftb_quest_binding="),
                "a separately valid whole-quest binding may still be offered");
    }

    @Test
    void optionalQuestsCarryAnOptionalHintAndOthersDoNot() throws Exception {
        BaseGoal optional = oneGoal("""
                \t\t{
                \t\t\tid: "%s"
                \t\t\toptional: true
                \t\t\ttasks: [{ id: "%s", type: "checkmark" }]
                \t\t}""".formatted(HEX_A, HEX_TASK), "章节");
        assertTrue(optional.taskHints.contains("Optional node"), optional.taskHints);
        BaseGoal normal = oneGoal("""
                \t\t{
                \t\t\tid: "%s"
                \t\t\ttasks: [{ id: "%s", type: "checkmark" }]
                \t\t}""".formatted(HEX_A, HEX_TASK), "章节");
        assertFalse(normal.taskHints.contains("Optional node"), normal.taskHints);
        assertEquals(Boolean.TRUE, optional.optional, "structured optional flag set by the importer");
        assertTrue(optional.isOptional());
        assertNull(normal.optional, "ordinary nodes keep the field absent so their JSON is unchanged");
        assertFalse(normal.isOptional());
        assertFalse(normal.toJson().has("optional"));
    }

    @Test
    void dependenciesBecomeAChainAndKeepTheirMode() throws Exception {
        Map<String, String> index = new HashMap<>();
        index.put(HEX_A, "本章");
        index.put(HEX_B, "本章");
        index.put("AAAAA6A571A4C5EB", "本章");
        index.put("BBBBB6A571A4C5EB", "本章");

        CompoundTag all = questTag("""
                		{
                			id: "%s"
                			dependencies: ["%s"]
                		}""".formatted(HEX_A, HEX_B));
        BaseGoal goal = FtbImport.toGoal(all, "从零开始", index);
        assertEquals(1, goal.requires.size());
        assertEquals(0, goal.minRequired, "the default is all of them");

        CompoundTag anyOne = questTag("""
                		{
                			id: "%s"
                			dependencies: ["%s", "AAAAA6A571A4C5EB"]
                			dependency_requirement: "one_completed"
                		}""".formatted(HEX_A, HEX_B));
        BaseGoal loose = FtbImport.toGoal(anyOne, "从零开始", index);
        assertEquals(2, loose.requires.size());
        assertEquals(1, loose.minRequired, "one_completed means any one of them");
        assertEquals(1, loose.requiredCount());

        CompoundTag two = questTag("""
                		{
                			id: "%s"
                			dependencies: ["%s", "AAAAA6A571A4C5EB", "BBBBB6A571A4C5EB"]
                			min_required_dependencies: 2
                		}""".formatted(HEX_A, HEX_B));
        assertEquals(2, FtbImport.toGoal(two, "从零开始", index).requiredCount());
    }

    @Test
    void aDependencyInAnotherChapterPointsAtThatChapter() throws Exception {
        // The defect this pins: every dependency used to be prefixed with the CURRENT chapter's key,
        // so a dependency naming a quest in another chapter became a reference to a quest that does
        // not exist - and an unresolvable reference does not block, so those nodes unlocked with no
        // gating. One measured pack had 31 such dependencies out of 273.
        Map<String, String> index = new HashMap<>();
        index.put(HEX_A, "第一章");
        index.put(HEX_B, "第二章");

        CompoundTag raw = questTag("""
                		{
                			id: "%s"
                			dependencies: ["%s"]
                		}""".formatted(HEX_A, HEX_B));
        BaseGoal goal = FtbImport.toGoal(raw, "第一章", index);

        assertEquals(1, goal.requires.size(), "the cross-chapter dependency must survive");
        String required = goal.requires.get(0);
        assertTrue(required.contains("第二章"), "and it must point at the other chapter: " + required);
        assertTrue(required.endsWith(HEX_B));
    }

    @Test
    void aDependencyOnAnUndefinedIdIsDropped() throws Exception {
        // FTB does the same: an id that names no quest is discarded. Inventing a reference would
        // leave the node locked for ever; satisfying it silently would unlock it wrongly.
        Map<String, String> index = new HashMap<>();
        index.put(HEX_A, "本章");

        CompoundTag raw = questTag("""
                		{
                			id: "%s"
                			dependencies: ["%s", "DEADBEEFDEADBEEF"]
                		}""".formatted(HEX_A, "DEADBEEFDEADBEEF"));
        BaseGoal goal = FtbImport.toGoal(raw, "本章", index);

        assertTrue(goal.requires.isEmpty(),
                "an undefined dependency is dropped, not kept as a dangling reference");
    }

    @Test
    void rewardsAreMappedAndTheUnpayableOnesAreNamed() throws Exception {
        BaseGoal goal = oneGoal("""
                		{
                			id: "%s"
                			rewards: [
                				{ id: "1", type: "item", item: { id: "minecraft:diamond" }, count: 4 }
                				{ id: "2", type: "xp", xp: 500 }
                				{ id: "3", type: "xp_levels", xp_levels: 5 }
                				{ id: "4", type: "command", command: "/tp @p ~ ~5 ~", permission_level: 2 }
                				{ id: "5", type: "choice", table_id: "ABC" }
                				{ id: "6", type: "loot", table_id: "DEF" }
                			]
                		}""".formatted(HEX_A), "章节");

        assertEquals(6, goal.rewards.size());
        assertEquals(Reward.ITEM, goal.rewards.get(0).type);
        assertEquals("minecraft:diamond", goal.rewards.get(0).target);
        assertEquals(4, goal.rewards.get(0).amount);

        assertEquals(Reward.XP, goal.rewards.get(1).type);
        assertEquals(500, goal.rewards.get(1).amount);

        assertEquals(Reward.XP_LEVELS, goal.rewards.get(2).type);
        assertEquals(5, goal.rewards.get(2).amount);

        assertEquals(Reward.COMMAND, goal.rewards.get(3).type);
        assertEquals("/tp @p ~ ~5 ~", goal.rewards.get(3).target);

        // A reward table cannot be paid by this mod. It arrives as a line saying so.
        assertEquals(Reward.TEXT, goal.rewards.get(4).type);
        assertTrue(goal.rewards.get(4).note.contains("奖励表"), goal.rewards.get(4).note);
        assertEquals(Reward.TEXT, goal.rewards.get(5).type);
    }

    @Test
    void itemTagsAndReadableUnsupportedMetadataAreRetainedWithoutPayloads() throws Exception {
        BaseGoal tagged = oneGoal("""
                {
                    id: "%s"
                    tasks: [{ id: "1", type: "item", item: "#forge:ores/copper" }]
                    rewards: [{ id: "2", type: "item", item: "#forge:ingots/copper" }]
                }""".formatted(HEX_A), "章节");
        assertEquals(List.of("#forge:ores/copper"), tagged.requirementItems);
        assertEquals(List.of("#forge:ingots/copper"), tagged.rewardItems);

        BaseGoal unsupported = oneGoal("""
                {
                    id: "%s"
                    tasks: [{ id: "1", type: "ritual", target: "sky altar", data: { secret: "opaque" } }]
                    rewards: [
                        { id: "2", type: "loot", table_id: "pack:rare_cache", payload: "opaque" }
                        { id: "3", type: "command", command: "say hidden-command" }
                    ]
                }""".formatted(HEX_B), "章节");
        assertTrue(unsupported.information.contains("sky altar"), unsupported.information);
        assertTrue(unsupported.information.contains("pack:rare_cache"), unsupported.information);
        assertFalse(unsupported.information.contains("opaque"), unsupported.information);
        assertFalse(unsupported.information.contains("hidden-command"), unsupported.information);
    }


    @Test
    void aQuestWithNoIdIsSkipped() throws Exception {
        assertNull(oneGoal("""
                		{
                			title: "无 id"
                		}""", "章节"));
    }

    @Test
    void theTitleAndDescriptionSurvive() throws Exception {
        BaseGoal goal = oneGoal("""
                		{
                			id: "%s"
                			title: "点火"
                			subtitle: "第一步"
                			description: ["先找点木头", "然后做个工作台"]
                		}""".formatted(HEX_A), "章节");

        assertEquals("点火", goal.title);
        assertTrue(goal.desc.contains("第一步"), goal.desc);
        assertTrue(goal.desc.contains("然后做个工作台"), goal.desc);
        assertTrue(goal.id.startsWith("ch"), goal.id);
        assertTrue(goal.id.endsWith(HEX_A), "the original id is in ours: " + goal.id);
    }

    // ---- a whole folder ----------------------------------------------------

    private static final String FULL = """
            {
            	filename: "TESTCHAPTER00001"
            	id: "TESTCHAPTER00001"
            	order_index: 0
            	title: "从零开始"
            description: ["章节背景：深入矿洞"]
            	quests: [
            		{
            			id: "7942A6A571A4C5EB"
            			title: "先找点木头"
            			subtitle: "第一步"
            			tasks: [
            				{
            					id: "1234567890ABCDEF"
            					type: "item"
            					item: { count: 8, id: "minecraft:oak_log" }
            					count: 8L
            				}
            			]
            			rewards: [
            				{
            					id: "AAAA567890ABCDEF"
            					type: "item"
            					item: { id: "minecraft:bread" }
            					count: 3
            				}
            			]
            		}
            		{
            			id: "58920EE9A298549B"
            			title: "点火"
            			description: ["做一支火把", "把它插在地上"]
            			dependencies: ["7942A6A571A4C5EB"]
            			tasks: [
            				{ id: "1", type: "item", item: { count: 1, id: "minecraft:torch" } }
            				{ id: "2", type: "kill", entity: "minecraft:zombie", value: 3L }
            				{ id: "3", type: "stat", stat: "minecraft:walk_one_cm", value: 1000L }
            			]
            			rewards: [
            				{ id: "1", type: "xp", xp: 30 }
            				{ id: "2", type: "command", command: "/time set day" }
            				{ id: "3", type: "choice", table_id: "TABLE" }
            			]
            		}
            	]
            }
            """;

    private static Path chaptersWith(@TempDir Path dir, String name, String content) throws Exception {
        Path chapters = dir.resolve("chapters");
        Files.createDirectories(chapters);
        Files.writeString(chapters.resolve(name), content, StandardCharsets.UTF_8);
        return chapters;
    }

    @Test
    void aChapterFolderBecomesAGoalSetWithAChapter(@TempDir Path dir) throws Exception {
        GoalSet set = FtbImport.build(chaptersWith(dir, "TESTCHAPTER00001.snbt", FULL));

        assertEquals(FtbImport.LINE_ID, set.id);
        assertEquals(1, set.chapters.size(), "the chapter is declared");
        assertEquals("从零开始", set.chapters.get(0).title);
        assertEquals("章节背景：深入矿洞", set.chapters.get(0).desc);
        assertEquals(2, set.nodes.size());

        BaseGoal first = set.nodes.get(0);
        assertEquals("先找点木头", first.title);
        assertEquals("TESTCHAPTER00001", first.chapter, "the node is in the chapter");
        assertEquals(1, first.conditions().size());
        assertEquals("minecraft:oak_log", first.conditions().get(0).target);
        assertEquals(8, first.conditions().get(0).amount);
        assertEquals(1, first.rewards.size());
        assertEquals(List.of("minecraft:oak_log"), first.requirementItems);
        assertEquals(List.of("minecraft:bread"), first.rewardItems);
        assertTrue(set.nodes.get(1).information.contains("minecraft:walk_one_cm"));

        BaseGoal second = set.nodes.get(1);
        assertEquals(2, second.conditions().size(), "two watchable tasks, one unwatchable");
        assertEquals("kill", second.conditions().get(1).type);
        assertFalse(second.originalConditionTypes.isEmpty(), "retain FTB types before local mapping");
        assertEquals(3, second.rewards.size());
    }

    @Test
    void anImportedSetGatesItsOwnChain(@TempDir Path dir) throws Exception {
        GoalSet set = FtbImport.build(chaptersWith(dir, "TESTCHAPTER00001.snbt", FULL));
        GoalProgress progress = new GoalProgress(set.id);

        BaseGoal second = set.node(set.nodes.get(1).id);
        assertFalse(progress.available(set).contains(second), "the dependency gates it");

        BaseGoal first = set.node(set.nodes.get(0).id);
        progress.complete(first.id);
        assertFalse(progress.available(set).contains(second), "local completion cannot infer FTB unlock state");
        progress.ftbUnlocked.put(second.id, true);
        assertTrue(progress.available(set).contains(second), "FTB confirms the actual unlock state");
    }

    @Test
    void aBadFileIsSkippedAndTheGoodOneStillLoads(@TempDir Path dir) throws Exception {
        Path chapters = dir.resolve("chapters");
        Files.createDirectories(chapters);
        // A truncated file, which is what a half-written save looks like.
        Files.writeString(chapters.resolve("BROKEN.snbt"), "{ id: \"ABC\" quests: [ { id: ",
                StandardCharsets.UTF_8);
        Files.writeString(chapters.resolve("TESTCHAPTER00001.snbt"), FULL, StandardCharsets.UTF_8);

        GoalSet set = FtbImport.build(chapters);
        assertEquals(2, set.nodes.size(), "one unreadable chapter must not cost the others");
        assertTrue(set.validate().isEmpty(), set.validate().toString());
    }

    @Test
    void twoChaptersDoNotCollideEvenWithTheSameQuestIds(@TempDir Path dir) throws Exception {
        // The chapter's FILENAME keys the ids, not its title: two chapters may share a title.
        Path chapters = dir.resolve("chapters");
        Files.createDirectories(chapters);
        Files.writeString(chapters.resolve("ONE.snbt"),
                FULL.replace("TESTCHAPTER00001", "ONE"), StandardCharsets.UTF_8);
        Files.writeString(chapters.resolve("TWO.snbt"),
                FULL.replace("TESTCHAPTER00001", "TWO"), StandardCharsets.UTF_8);

        GoalSet set = FtbImport.build(chapters);
        assertEquals(4, set.nodes.size());
        long distinct = set.nodes.stream().map(g -> g.id).distinct().count();
        assertEquals(4, distinct, "two chapters shipping the same ids must not overwrite each other");
        assertEquals(2, set.chapters.size());
    }

    @Test
    void theImportedSetSurvivesBeingWrittenAndReadBack(@TempDir Path dir) throws Exception {
        // What the importer writes is what the registry reads on the next start.
        GoalSet set = FtbImport.build(chaptersWith(dir, "TESTCHAPTER00001.snbt", FULL));
        set.importedHash = "abc123";

        Path out = dir.resolve("ftb.json");
        Files.writeString(out, new com.google.gson.GsonBuilder().setPrettyPrinting()
                .disableHtmlEscaping().create().toJson(set.toJson()), StandardCharsets.UTF_8);

        GoalSet restored = new com.google.gson.Gson().fromJson(
                Files.readString(out, StandardCharsets.UTF_8), GoalSet.class);
        assertEquals("abc123", restored.importedHash);
        assertEquals(1, restored.chapters.size());
        assertEquals("章节背景：深入矿洞", restored.chapters.get(0).desc);
        assertEquals(2, restored.nodes.size());
        assertEquals("先找点木头", restored.nodes.get(0).title);
        assertEquals("minecraft:oak_log", restored.nodes.get(0).conditions().get(0).target);
        assertEquals(List.of("minecraft:oak_log"), restored.nodes.get(0).requirementItems);
        assertEquals(List.of("minecraft:bread"), restored.nodes.get(0).rewardItems);
        assertTrue(restored.nodes.get(1).information.contains("minecraft:walk_one_cm"));
        assertTrue(restored.validate().isEmpty(), restored.validate().toString());
    }

    @Test
    void theImportIsKeyedOnTheSourceFilesNotTheClock() throws Exception {
        // The hash is what stops the output being rewritten when nothing changed - so a second run
        // over unchanged files must produce the same digest.
        Path chapters = chaptersWith(new java.io.File(System.getProperty("java.io.tmpdir"),
                "ftb-hash-" + java.util.UUID.randomUUID()).toPath(), "T.snbt", FULL);
        String first = FtbImport.sourceHash(chapters);
        String second = FtbImport.sourceHash(chapters);
        assertEquals(first, second);
    }
    @Test
    void readableTextCacheKeyChangesWithLanguageAndUsesTheNewSchema(@TempDir Path dir) throws Exception {
        Path chapters = chaptersWith(dir, "TESTCHAPTER00001.snbt", FULL);
        String zh = FtbImport.importHash(chapters, "zh_cn");
        String en = FtbImport.importHash(chapters, "en_us");
        assertTrue(zh.startsWith("readable-text-v7:"));
        assertFalse(zh.equals(en), "switching languages forces a readable-text reimport");
        assertTrue(en.endsWith(":en_us"));
    }

    @Test
    void sameLocaleDiskTranslationEditsInvalidateTheImportEvenWithUnchangedMetadata(@TempDir Path root)
            throws Exception {
        Path chapters = cacheChapter(root);
        Path lang = root.resolve("kubejs/assets/testpack/lang/en_us.json");
        Files.createDirectories(lang.getParent());
        Files.writeString(lang, "{\"aisys140.test.title\":\"Alpha\"}", StandardCharsets.UTF_8);
        var timestamp = Files.getLastModifiedTime(lang);
        long size = Files.size(lang);
        String source = FtbImport.sourceHash(chapters);
        String before = FtbImport.importHash(chapters, "en_us");
        assertEquals("Alpha", FtbImport.build(chapters).nodes.get(0).title);
        Files.writeString(lang, "{\"aisys140.test.title\":\"Bravo\"}", StandardCharsets.UTF_8);
        Files.setLastModifiedTime(lang, timestamp);
        assertEquals(size, Files.size(lang));
        assertEquals(source, FtbImport.sourceHash(chapters));
        assertEquals("Bravo", FtbImport.build(chapters).nodes.get(0).title);
        String after = FtbImport.importHash(chapters, "en_us");
        assertFalse(before.equals(after), "same-locale language content must invalidate cached text");
        assertEquals(after, FtbImport.importHash(chapters, "en_us"));
    }

    @Test
    void sameLocaleLoadedNestedTranslationEditsInvalidateOnlyRelevantText(@TempDir Path root)
            throws Exception {
        Path chapters = cacheChapter(root);
        var previous = net.minecraft.locale.Language.getInstance();
        Map<String, String> words = new HashMap<>(Map.of("language.code", "en_us",
                "aisys140.test.title", "{aisys140.test.inner}", "aisys140.test.inner", "Alpha"));
        try {
            net.minecraft.locale.Language.inject(new net.minecraft.locale.Language() {
                @Override public String getOrDefault(String key) { return getOrDefault(key, key); }
                @Override public String getOrDefault(String key, String fallback) {
                    return words.getOrDefault(key, fallback);
                }
                @Override public boolean has(String key) { return words.containsKey(key); }
                @Override public boolean isDefaultRightToLeft() { return false; }
                @Override public net.minecraft.util.FormattedCharSequence getVisualOrder(
                        net.minecraft.network.chat.FormattedText text) {
                    return net.minecraft.util.FormattedCharSequence.forward(
                            text.getString(), net.minecraft.network.chat.Style.EMPTY);
                }
            });
            String before = FtbImport.importHash(chapters, FtbText.languageMark());
            words.put("unrelated.menu.title", "Changed");
            assertEquals(before, FtbImport.importHash(chapters, FtbText.languageMark()));
            words.put("aisys140.test.inner", "Bravo");
            assertEquals("en_us", FtbText.languageMark());
            assertEquals("Bravo", FtbImport.build(chapters).nodes.get(0).title);
            assertFalse(before.equals(FtbImport.importHash(chapters, FtbText.languageMark())),
                    "loaded resource changes matter even without a locale switch or disk edit");
        } finally {
            net.minecraft.locale.Language.inject(previous);
        }
    }

    private static Path cacheChapter(Path root) throws Exception {
        Path chapters = Files.createDirectories(root.resolve("config/ftbquests/quests/chapters"));
        Files.writeString(chapters.resolve("C.snbt"), """
                {filename: "C", title: "Chapter", quests: [
                    {id: "A", title: "{aisys140.test.title}", tasks: [{id: "B", type: "checkmark"}]}
                ]}
                """, StandardCharsets.UTF_8);
        return chapters;
    }

    @Test
    void nativeCheckmarkAndWholeQuestBindingsRemainExactAndModelHintsRemainStored() throws Exception {
        String questId = "058A83E9EB8D10C7";
        String taskId = "568A61DF7C797555";
        CompoundTag raw = questTag("""
                {
                    id: "%s"
                    tasks: [{ id: "%s", type: "checkmark" }]
                }""".formatted(questId, taskId));
        BaseGoal goal = FtbImport.toGoal(raw, "chapter", Map.of(questId, "chapter"));

        assertEquals(questId, goal.ftbQuestId);
        assertEquals(1, goal.completions.size());
        assertEquals(com.minesystem.tasks.Step.FTB_TASK, goal.completions.get(0).type);
        assertEquals(taskId, goal.completions.get(0).target);
        assertEquals("checkmark", goal.completions.get(0).originalType);
        String binding = "{\"type\":\"ftb_quest\",\"target\":\"" + questId
                + "\",\"amount\":1,\"consume\":false}";
        String stored = com.minesystem.knowledge.ReceiptText.t(
                "minesystem.ftb.import.checkmarkTasks", taskId) + " "
                + com.minesystem.knowledge.ReceiptText.t(
                "minesystem.ftb.import.wholeQuestBinding", binding);
        assertEquals(stored, goal.taskHints, "the model-facing binding stays exactly available in taskHints");
        assertEquals("", com.minesystem.goals.GoalPresentation.playerHint(goal.taskHints));
        assertEquals(stored, goal.taskHints, "player presentation must not mutate stored/model hints");
    }

    @Test
    void itemFiltersTagAndOrUnpackCleanlyAndOuterCountWinsOverStackCountOne() throws Exception {
        BaseGoal crushed = oneGoal("""
                {
                    id: "%s"
                    title: "粉碎矿物"
                    tasks: [{
                        id: "%s"
                        type: "item"
                        count: 8L
                        item: {
                            Count: 1
                            id: "itemfilters:tag"
                            tag: { value: "forge:crushed_ores" }
                        }
                    }]
                }""".formatted(HEX_A, HEX_TASK), "chapter");

        assertEquals(1, crushed.conditions().size());
        assertEquals("collect", crushed.conditions().get(0).type);
        assertEquals("#forge:crushed_ores", crushed.conditions().get(0).target);
        assertEquals(8, crushed.conditions().get(0).amount, "outer task count: 8L must win over stack Count: 1");
        assertEquals(List.of("#forge:crushed_ores"), crushed.requirementItems);

        BaseGoal wool = oneGoal("""
                {
                    id: "%s"
                    tasks: [{
                        id: "%s"
                        type: "item"
                        item: {
                            Count: 2
                            id: "itemfilters:tag"
                            tag: { value: "minecraft:wool" }
                        }
                    }]
                }""".formatted(HEX_B, HEX_TASK), "chapter");
        assertEquals("#minecraft:wool", wool.conditions().get(0).target);
        assertEquals(2, wool.conditions().get(0).amount, "inner stack Count applies when no outer count is given");

        BaseGoal orGoal = oneGoal("""
                {
                    id: "%s"
                    title: "搅拌机"
                    tasks: [{
                        id: "%s"
                        type: "item"
                        item: {
                            Count: 1
                            id: "itemfilters:or"
                            tag: {
                                items: [
                                    { Count: 1b, id: "gtceu:lv_mixer" }
                                    { Count: 1b, id: "ctnhcore:mechanical_mixer" }
                                ]
                            }
                        }
                    }]
                }""".formatted(HEX_A, HEX_TASK), "chapter");
        assertEquals("collect", orGoal.conditions().get(0).type);
        assertEquals("gtceu:lv_mixer|ctnhcore:mechanical_mixer", orGoal.conditions().get(0).target);
        assertEquals(List.of("gtceu:lv_mixer", "ctnhcore:mechanical_mixer"), orGoal.requirementItems);

        BaseGoal complex = oneGoal("""
                {
                    id: "%s"
                    title: "复杂筛选"
                    tasks: [{
                        id: "%s"
                        type: "item"
                        item: {
                            Count: 1
                            id: "itemfilters:mod"
                            tag: { value: "create" }
                        }
                    }]
                }""".formatted(HEX_B, HEX_TASK), "chapter");
        assertTrue(complex.conditions().get(0).isManual(), "unsupported filter must not become collect itemfilters:mod");
        assertTrue(complex.requirementItems.isEmpty(), "placeholder filter id must never enter requirementItems");
        assertTrue(complex.taskHints.contains("create"), complex.taskHints);
        assertFalse(complex.taskHints.contains("itemfilters:mod"), complex.taskHints);
    }

}