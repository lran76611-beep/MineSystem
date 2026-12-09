package com.minesystem.compat.ftb;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Translation and title fallback behavior for readable FTB imports. */
class FtbTextTest {
    private static FtbText text() {
        Map<String, String> words = Map.of(
                "chapter.title", "神化",
                "quest.title", "一段旅途的起点",
                "quest.subtitle", "&6这是你上手本模组最好的工具",
                "task.title", "阴影编年史");
        return new FtbText(words::get,
                id -> "minecraft:bookshelf".equals(id) ? "书架" : id,
                id -> "minecraft:zombie".equals(id) ? "僵尸" : id);
    }

    @Test
    void translationKeysResolveAndUnknownKeysNeverLeaveBraces() {
        FtbText text = text();
        assertEquals("神化", text.resolve("{chapter.title}"));
        assertEquals("先 神化 再说", text.resolve("先 {chapter.title} 再说"));
        assertEquals("", text.resolve("{missing.quest.title}"));
        assertEquals("A B", text.resolve("A {missing.quest.title} B"), "removed keys leave readable spacing");
        assertEquals("先找点木头", text.resolve("先找点木头"));
        assertEquals("", text.resolve(null));
    }

    @Test
    void formattingDirectivesAndEscapedAmpersandsAreHandledInResolvedValues() {
        FtbText text = new FtbText(key -> "formatting".equals(key)
                ? "&6A §lB §x§F§F§0§0§A§Acolor" : null, id -> id, id -> id);
        assertEquals("A B color", text.resolve("{formatting}"));
        assertEquals("A & B", text.resolve("A \\& B"));
        assertEquals("&6literal", text.resolve("\\&6literal"), "escaped style-like text stays literal");
        assertEquals("看图", text.resolve("看图 {image:ftbquests:textures/a.png width:100 height:50}"));
        assertEquals("", text.resolve("{@pagebreak}"));
    }

    @Test
    void translatedEscapesAreProcessedOnceAfterNestedKeys() {
        Map<String, String> words = Map.of("outer", "{inner}",
                "inner", "\\&6literal {image:example:a.png} {@pagebreak} &lbold");
        FtbText text = new FtbText(words::get, id -> id, id -> id);
        assertEquals("&6literal bold", text.resolve("{outer}"));
    }

    @Test
    void questTitleUsesExplicitQuestThenTaskTitleThenFirstNameableTarget() {
        FtbText text = text();
        assertEquals("一段旅途的起点", text.questTitle("{quest.title}", List.of()));
        assertEquals("阴影编年史", text.questTitle("", List.of(
                new FtbText.TaskName("checkmark", "{task.title}", "", 1))));
        assertEquals("一段旅途的起点", text.questTitle("{quest.title}", List.of(
                new FtbText.TaskName("checkmark", "{task.title}", "", 1))), "quest title wins over task title");
        assertEquals("阴影编年史", text.questTitle("", List.of(
                new FtbText.TaskName("item", "", "minecraft:bookshelf", 1),
                new FtbText.TaskName("checkmark", "{task.title}", "", 1))),
                "an explicit task title wins over an earlier item task name");
        assertEquals("书架", text.questTitle("", List.of(
                new FtbText.TaskName("item", "", "minecraft:bookshelf", 1))));
        assertEquals("书架 ×18", text.questTitle("", List.of(
                new FtbText.TaskName("item", "", "minecraft:bookshelf", 18))));
        assertEquals("僵尸 ×10", text.questTitle("", List.of(
                new FtbText.TaskName("kill", "", "minecraft:zombie", 10))));
        assertEquals("书架", text.questTitle("{unknown.key}", List.of(
                new FtbText.TaskName("checkmark", "", "", 1),
                new FtbText.TaskName("item", "", "minecraft:bookshelf", 1))));
        assertEquals("", text.questTitle("", List.of(
                new FtbText.TaskName("checkmark", "", "", 1))));
    }

    @Test
    void loadedLanguageWinsAndDiskLocalesFallbackIndependentlyWhenFilesAreMalformed(@TempDir Path root)
            throws Exception {
        Path chapters = Files.createDirectories(root.resolve("config/ftbquests/quests/chapters"));
        Path assets = root.resolve("kubejs/assets");
        String machine = localeCode(Locale.getDefault());
        write(assets.resolve("a_pack/lang/" + machine + ".json"),
                "{\"priority\":\"disk machine\",\"machine.only\":\"machine value\"}");
        write(assets.resolve("b_broken/lang/" + machine + ".json"), "{");
        write(assets.resolve("c_pack/lang/" + machine + ".json"), "{\"after.broken\":\"still loaded\"}");
        write(assets.resolve("z_english/lang/en_us.json"),
                "{\"priority\":\"English value\",\"english.only\":\"English fallback\"}");

        FtbText text = FtbText.forPack(chapters, key -> "priority".equals(key) ? "loaded language" : null);
        assertEquals("loaded language", text.resolve("{priority}"), "loaded Language has first authority");
        assertEquals("machine value", text.resolve("{machine.only}"));
        assertEquals("English fallback", text.resolve("{english.only}"));
        assertEquals("still loaded", text.resolve("{after.broken}"), "a malformed namespace file must not stop later files");

        write(assets.resolve("zh_pack/lang/zh_cn.json"), "{\"locale.priority\":\"简体中文\"}");
        write(assets.resolve("en_pack/lang/en_us.json"), "{\"locale.priority\":\"English\",\"english.fill\":\"fallback\"}");
        Map<String, String> chinese = FtbText.packLanguage(chapters, Locale.CHINA);
        assertEquals("简体中文", chinese.get("locale.priority"));
        assertEquals("fallback", chinese.get("english.fill"));
    }

    @Test
    void languageMarkUsesLoadedLanguageAndLocaleFallback() {
        assertEquals("zh_cn", FtbText.languageMark(key -> "language.code".equals(key) ? "zh_cn" : null));
        assertEquals("en_us", FtbText.languageMark(key -> null, Locale.US));
    }

    @Test
    void importerResolvesChapterAndQuestTextWithoutChangingTaskAuthority() throws Exception {
        var raw = Snbt.parse("""
                {
                    id: "47E83B3FF8355CCC"
                    subtitle: "{quest.subtitle}"
                    description: ["{missing.key}", "&l第二行"]
                    tasks: [{ id: "1A2B3C4D5E6F7A8B", type: "item", item: "minecraft:bookshelf", count: 18L }]
                }""");
        var goal = FtbImport.toGoal(raw, "chapter", Map.of(), text());
        assertEquals("书架 ×18", goal.title);
        assertEquals("这是你上手本模组最好的工具 第二行", goal.desc);
        assertEquals("minecraft:bookshelf", goal.conditions().get(0).target,
                "the localized title does not rewrite the completion target");
        assertEquals(18, goal.conditions().get(0).amount);
        assertEquals("47E83B3FF8355CCC", goal.ftbQuestId);
        var unnamed = FtbImport.toGoal(Snbt.parse("""
                {
                    id: "47E83B3FF8355CCC"
                }
                """), "chapter", Map.of(), text());
        assertEquals("任务 47E83B3FF8355CCC", unnamed.title,
                "the quest ID is used only after no title or nameable task exists");
    }

    @Test
    void buildResolvesChapterTitlesDescriptionsAndQuestFieldsFromPackLanguage(@TempDir Path root)
            throws Exception {
        Path chapters = Files.createDirectories(root.resolve("config/ftbquests/quests/chapters"));
        write(root.resolve("kubejs/assets/testpack/lang/en_us.json"), """
                {"ftbquests.chapter.Test.title":"测试章节",
                 "ftbquests.chapter.Test.description":"章节说明",
                 "ftbquests.chapter.Test.quest.title":"目标标题",
                 "ftbquests.chapter.Test.quest.subtitle":"目标副标题",
                 "ftbquests.chapter.Test.quest.description":"目标描述"}
                """);
        write(chapters.resolve("Test.snbt"), """
                {
                    filename: "Test"
                    title: "{ftbquests.chapter.Test.title}"
                    description: ["{ftbquests.chapter.Test.description}"]
                    quests: [{
                        id: "47E83B3FF8355CCC"
                        title: "{ftbquests.chapter.Test.quest.title}"
                        subtitle: "{ftbquests.chapter.Test.quest.subtitle}"
                        description: ["{ftbquests.chapter.Test.quest.description}"]
                    }]
                }
                """);

        var set = FtbImport.build(chapters);
        assertEquals("测试章节", set.chapters.get(0).title);
        assertEquals("章节说明", set.chapters.get(0).desc);
        assertEquals("目标标题", set.nodes.get(0).title);
        assertEquals("目标副标题 目标描述", set.nodes.get(0).desc);
    }

    @Test
    void generatedMaterialNamesRemainDisplayOnlyAndKeepNativeTaskIdentity() throws Exception {
        FtbText materialNames = new FtbText(key -> null,
                id -> "gtceu:copper_dust".equals(id) ? "铜粉" : id, id -> id);
        var raw = Snbt.parse("""
                {
                    id: "47E83B3FF8355CCC"
                    dependencies: ["1A2B3C4D5E6F7A8B"]
                    tasks: [{id: "2A2B3C4D5E6F7A8B", type: "item", item: "gtceu:copper_dust", count: 18L}]
                }
                """);
        var goal = FtbImport.toGoal(raw, "chapter", Map.of(), materialNames);
        assertEquals("铜粉 ×18", goal.title, "the resolved stack name is not a bare %s粉 template");
        assertEquals("gtceu:copper_dust", goal.conditions().get(0).target);
        assertEquals(18, goal.conditions().get(0).amount);
        assertEquals("47E83B3FF8355CCC", goal.ftbQuestId);
        assertEquals("collect", goal.conditions().get(0).type);
        assertTrue(goal.originalConditionTypes.contains("item"));
    }

    @Test
    void productionItemResolverUsesHoverNameRatherThanTheDescriptionTemplate() throws Exception {
        String source = Files.readString(Path.of(
                "src/main/java/com/minesystem/compat/ftb/FtbText.java"));
        String resolver = source.substring(source.indexOf("private static String itemName("),
                source.indexOf("private static String entityName("));
        assertTrue(resolver.contains("new net.minecraft.world.item.ItemStack(item).getHoverName().getString()"));
        assertTrue(!resolver.contains("getDescriptionId()"),
                "generated item description keys are format templates, not player-facing stack names");
        assertTrue(resolver.contains("catch (Throwable unavailable)") && resolver.contains("return id;"),
                "unknown registries must retain the original ID rather than inventing a name");
    }

    private static void write(Path file, String text) throws Exception {
        Files.createDirectories(file.getParent());
        Files.writeString(file, text, StandardCharsets.UTF_8);
    }

    private static String localeCode(Locale locale) {
        if (locale == null || locale.getLanguage().isBlank()) return "en_us";
        String country = locale.getCountry().isBlank() ? locale.getLanguage() : locale.getCountry();
        return (locale.getLanguage() + "_" + country).toLowerCase(Locale.ROOT);
    }
}
