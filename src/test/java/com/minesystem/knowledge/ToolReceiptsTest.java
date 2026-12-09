package com.minesystem.knowledge;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The receipt contract from docs/PROPOSAL_TOOL_RECEIPTS.md: fixed wording comes from the language
 * files in both languages, notes are capped, and the default recipe receipt carries no debug evidence.
 *
 * <p>Tests have no game language loaded, so receipts here read in the bundled English.
 */
class ToolReceiptsTest {
    private static final Path LANG = Path.of("src/main/resources/assets/minesystem/lang");
    private static final String PREFIX = "minesystem.receipt.";
    private static final Pattern ARG = Pattern.compile("%(?:\\d+\\$)?[sd]");
    private static final Pattern USE = Pattern.compile("\"(minesystem\\.receipt\\.[A-Za-z0-9_.]+)\"");

    @Test
    void everyReceiptKeyIsInBothLanguagesWithTheSamePlaceholders() throws Exception {
        Map<String, String> zh = receiptKeys("zh_cn.json");
        Map<String, String> en = receiptKeys("en_us.json");
        assertFalse(en.isEmpty());
        assertEquals(en.keySet(), zh.keySet(), "both languages must carry every receipt key");
        for (String key : en.keySet()) {
            assertEquals(placeholders(en.get(key)), placeholders(zh.get(key)), key);
            assertFalse(zh.get(key).isBlank(), key);
        }
    }

    @Test
    void everyKeyTheCodeUsesExists() throws Exception {
        Set<String> known = receiptKeys("en_us.json").keySet();
        Set<String> used = new TreeSet<>();
        try (Stream<Path> files = Files.walk(Path.of("src/main/java"))) {
            for (Path file : files.filter(path -> path.toString().endsWith(".java")).toList()) {
                Matcher matcher = USE.matcher(Files.readString(file, StandardCharsets.UTF_8));
                while (matcher.find()) used.add(matcher.group(1));
            }
        }
        assertFalse(used.isEmpty());
        used.removeAll(known);
        assertEquals(Set.of(), used, "keys used in code but missing from the language files");
    }

    @Test
    void phaseOneToolsCarryNoHardcodedReceiptWording() throws Exception {
        List<String> banned = List.of("return \"Error: ", "\"状态：", "已列出全部", "当前仅展示",
                "\"（催化物/工具，不是消耗材料）\"", "Reply with the conclusion only", "\"\\n提示：",
                "未核对", "缺失 tooltip 不代表概率为 100%");
        for (String name : List.of("RecipeTool", "RecipeQuery", "RecipeWays", "ItemInfoTool", "TooltipSummary",
                "Pagination", "InventoryTool", "Cards", "JeiRecipes", "JeiLayoutReader",
                "ItemListTool", "WikiTool", "EnvironmentTool", "McModTool",
                "../goals/GoalTools", "../tasks/QuestTools", "../affinity/AffinityTools", "../chat/ChatTools")) {
            String source = Files.readString(Path.of("src/main/java/com/minesystem/knowledge/" + name + ".java"));
            for (String phrase : banned) assertFalse(source.contains(phrase), name + " still says " + phrase);
        }
    }

    @Test
    void phaseTwoReceiptsDropUsageHints() throws Exception {
        // Usage now lives in the tool descriptions (docs/PROPOSAL_TOOL_RECEIPTS.md, phase 2).
        List<String> banned = List.of("下次尽量只用一个词", "先决定要哪一类", "挑相关的用 page", "要看具体有哪些模组",
                "查看完整条件、进度、奖励和发布任务的建议", "错误：必须提供", "(source: ");
        for (String name : List.of("knowledge/McModTool", "knowledge/EnvironmentTool", "knowledge/WikiTool",
                "goals/GoalTools", "tasks/QuestTools")) {
            String source = Files.readString(Path.of("src/main/java/com/minesystem/" + name + ".java"));
            for (String phrase : banned) assertFalse(source.contains(phrase), name + " still says " + phrase);
        }
    }

    @Test
    void localizedEmptyLookupsAreRecognisedByTheirFixedWording() {
        // The planning loop stops on repeated empty lookups; it must recognise them in any language.
        assertTrue(ReceiptText.startsWithPhrase(
                ReceiptText.t("minesystem.receipt.wiki.none", "warden"), "minesystem.receipt.wiki.none"));
        assertTrue(ReceiptText.startsWithPhrase(
                ReceiptText.t("minesystem.receipt.mcmod.noEntries", 4, "url"), "minesystem.receipt.mcmod.noEntries"));
        assertFalse(ReceiptText.startsWithPhrase("Warden\nA hostile mob.", "minesystem.receipt.wiki.none"));
        assertFalse(ReceiptText.startsWithPhrase("anything", "minesystem.receipt.no.such.key"));
    }

    @Test
    void affinityResultsKeepTheMarkersTheDailyReviewReads() throws Exception {
        // AgentLoop's daily review branches on "OK:" and "No change"; only the text after them is localized.
        String source = Files.readString(Path.of("src/main/java/com/minesystem/affinity/AffinityTools.java"));
        assertTrue(source.contains("return \"OK: \" + ReceiptText.t("));
        assertTrue(source.contains("return \"No change: \" + ReceiptText.t("));
        assertTrue(source.contains("return \"Rejected: \" + "));
    }

    @Test
    void anErrorKeepsItsFixedMarkerWhateverTheLanguage() {
        // The agent loop and the chat page's tool rows recognise failures by this prefix.
        assertTrue(ReceiptText.error("minesystem.receipt.error.noWorld").startsWith("Error: "));
        assertEquals("Error: ", ReceiptText.ERROR_PREFIX);
    }

    @Test
    void aMissingKeyFallsBackToItselfAndABadPatternNeverThrows() {
        assertEquals("minesystem.receipt.no.such.key", ReceiptText.t("minesystem.receipt.no.such.key"));
        assertDoesNotThrow(() -> ReceiptText.t("minesystem.receipt.page.next", "only one"));
    }

    @Test
    void withoutPhraseRecognizesBothChineseAndEnglishCachedHintTemplates() {
        String ids = "568A61DF7C797555";
        String binding = "{\"type\":\"ftb_quest\",\"target\":\"058A83E9EB8D10C7\",\"amount\":1,\"consume\":false}";
        String chineseCheckmarks = "FTB checkmark 由服务端按原始任务 ID 读取；对应操作应使用 ftb_task，并仅使用以下精确原始 ID：" + ids;
        String englishCheckmarks = "FTB checkmarks are read by the server by original task ID; use ftb_task for a matching action with one of these exact raw targets: " + ids;
        String chineseBinding = "ftb_quest_binding=" + binding + "。可选 whole-quest 服务端绑定；完成状态与奖励领取独立。";
        String englishBinding = "ftb_quest_binding=" + binding + ". Optional whole-quest server binding; completion is independent of rewards.";
        for (String text : List.of(chineseCheckmarks + " " + chineseBinding + " Readable.",
                englishCheckmarks + " " + englishBinding + " Readable.")) {
            String withoutIds = ReceiptText.withoutPhrase(text,
                    "minesystem.ftb.import.checkmarkTasks", "[0-9A-Fa-f]+(?:,[0-9A-Fa-f]+)*");
            String withoutBinding = ReceiptText.withoutPhrase(withoutIds,
                    "minesystem.ftb.import.wholeQuestBinding", "\\{[^{}]*\\}");
            assertEquals("Readable.", withoutBinding);
        }
    }

    @Test
    void notesAreDeduplicatedAndCappedAtTwo() {
        String text = Receipt.of("head").row("row").note("a").note("a").note("b").note("c").next("next").build();
        assertEquals(List.of("head", "row", "a", "b", "next"), text.lines().toList());
    }

    @Test
    void aRowStaysOneBoundedLine() {
        String text = Receipt.of("h").row("x\n".repeat(400)).build();
        List<String> lines = text.lines().toList();
        assertEquals(2, lines.size());
        assertTrue(lines.get(1).codePointCount(0, lines.get(1).length()) <= Receipt.MAX_LINE_CODE_POINTS);
    }

    @Test
    void theDefaultRecipeReceiptIsOneLinePerRecipeWithoutEvidenceOrBoilerplate() {
        RecipeQuery.Value pickaxe = new RecipeQuery.Value(RecipeQuery.Kind.ITEM, "minecraft:iron_pickaxe", 1);
        var tooltip = new RecipeQuery.TooltipEvidence("captured", null, null,
                List.of(new RecipeQuery.TooltipEntry("text", "Iron Pickaxe", "{}", "", "supported"),
                        new RecipeQuery.TooltipEntry("text", "Chance: 25%", "{}", "", "supported")));
        var layout = new RecipeQuery.RawLayout("test:category", "neutral",
                List.of(new RecipeQuery.RawSlot(0, "OUTPUT", "", "readable", List.of(), tooltip)));
        var recipe = new RecipeQuery.Recipe("recipe:test:r", "test:r", "minecraft:crafting", "",
                List.of(new RecipeQuery.Slot(List.of(new RecipeQuery.Value(RecipeQuery.Kind.ITEM, "minecraft:iron_ingot", 3)), null, true)),
                List.of(new RecipeQuery.Slot(List.of(pickaxe), null, true)), "", true, true, true, List.of(), List.of(layout));

        String text = RecipeTool.render(List.of(recipe), List.of(), pickaxe, null, Pagination.of(null), false, id -> id);
        List<String> lines = text.lines().toList();
        assertEquals(3, lines.size(), text);
        assertTrue(lines.get(1).contains("Crafting table") && lines.get(1).contains("minecraft:crafting_table"), text);
        assertTrue(lines.get(2).startsWith("1. minecraft:iron_ingot x3 → minecraft:iron_pickaxe"), text);
        assertTrue(lines.get(2).contains("Chance: 25%"), "a chance goes on the row: " + text);
        assertFalse(lines.get(2).contains("Iron Pickaxe"), "only chance-like tooltip lines are hints: " + text);
        for (String absent : List.of("{id:", "Layout ", "tooltip", "100%", "Note:", "offset=")) {
            assertFalse(text.contains(absent), absent + " in " + text);
        }
        String detail = RecipeTool.render(List.of(recipe), List.of(), pickaxe, null, Pagination.of(null), true, id -> id);
        assertTrue(detail.contains("{id: test:r}") && detail.contains("Layout test:category"), detail);
    }

    @Test
    void anIncompleteRecipeIsMarkedOnceAndExplainedOnce() {
        RecipeQuery.Value out = new RecipeQuery.Value(RecipeQuery.Kind.ITEM, "test:out", 1);
        var recipe = new RecipeQuery.Recipe("recipe:test:p", "test:p", "test:machine", "",
                List.of(new RecipeQuery.Slot(List.of(new RecipeQuery.Value(RecipeQuery.Kind.ITEM, "test:in", 1)), null, true)),
                List.of(new RecipeQuery.Slot(List.of(out), null, true)), "", false, true, false, List.of());
        String text = RecipeTool.render(List.of(recipe, recipe), List.of(), out, null, Pagination.of(null), false, id -> id);
        assertEquals(2, text.lines().filter(line -> line.endsWith(" *")).count(), text);
        assertEquals(1, text.lines().filter(line -> line.startsWith("* ")).count(), text);
    }

    private static Map<String, String> receiptKeys(String file) throws Exception {
        JsonObject root = JsonParser.parseString(Files.readString(LANG.resolve(file), StandardCharsets.UTF_8)).getAsJsonObject();
        Map<String, String> keys = new TreeMap<>();
        for (Map.Entry<String, JsonElement> entry : root.entrySet()) {
            if (entry.getKey().startsWith(PREFIX)) keys.put(entry.getKey(), entry.getValue().getAsString());
        }
        return keys;
    }

    private static List<String> placeholders(String value) {
        List<String> found = new ArrayList<>();
        Matcher matcher = ARG.matcher(value);
        while (matcher.find()) found.add(matcher.group());
        found.sort(String::compareTo);
        return found;
    }
}
