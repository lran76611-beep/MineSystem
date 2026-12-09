package com.minesystem.client;

import com.minesystem.llm.ModelInfo;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The system terminal's first link (docs/HANDOFF_FIRST_LINK.md): call lines, the wizard's rules, its page. */
class FirstLinkTest {

    private static final Path SCREEN = Path.of("src/main/java/com/minesystem/client/AisysFirstLinkScreen.java");
    private static final Path PAGE = Path.of("src/main/resources/assets/apricityui/apricity/screens/firstlink.html");
    private static final Path LANG = Path.of("src/main/resources/assets/minesystem/lang");

    // ---- call lines -----------------------------------------------------------------------------------

    @Test
    void callLinesAreTrimmedBlankFreeAndCut() {
        String longLine = "长".repeat(TerminalSummons.MAX_LINE + 5);
        List<String> lines = TerminalSummons.usableLines(new String[]{"  你好  ", "", null, "   ", "a\n  b", longLine});
        assertEquals(List.of("你好", "a b", "长".repeat(TerminalSummons.MAX_LINE) + "…"), lines);
        assertTrue(TerminalSummons.usableLines(null).isEmpty());
    }

    @Test
    void aCallNeverRepeatsTheLastLineWhenAnotherExists() {
        List<TerminalSummons.Caller> callers = List.of(
                new TerminalSummons.Caller("demon", List.of("甲", "乙")),
                new TerminalSummons.Caller("observer", List.of("丙")));
        Random random = new Random(7);
        String previous = "甲";
        for (int i = 0; i < 200; i++) {
            TerminalSummons.Call call = TerminalSummons.pick(callers, previous, random);
            assertNotEquals(previous, call.line());
            assertTrue(call.personaId().equals("demon") ? List.of("甲", "乙").contains(call.line()) : call.line().equals("丙"),
                    "a line comes from its own persona");
            previous = call.line();
        }
    }

    @Test
    void noCallerMeansNoCallAndASingleLineMayRepeat() {
        assertNull(TerminalSummons.pick(List.of(), "", new Random(1)));
        List<TerminalSummons.Caller> one = List.of(new TerminalSummons.Caller("observer", List.of("只有一句")));
        assertEquals("只有一句", TerminalSummons.pick(one, "只有一句", new Random(1)).line());
    }

    @Test
    void timingMatchesTheDesign() {
        assertEquals(40_000L, TerminalSummons.NEXT_MIN_MS);
        assertEquals(90_000L, TerminalSummons.NEXT_MAX_MS);
        assertEquals(4200L, TerminalSummons.CALL_MS);
    }

    // ---- the wizard -----------------------------------------------------------------------------------

    @Test
    void eachStepNeedsItsOwnPieceAndConfirmNeedsAll() {
        AisysFirstLinkScreen.Draft draft = new AisysFirstLinkScreen.Draft();
        draft.slotName = "  ";
        assertFalse(AisysFirstLinkScreen.stepDone(draft, 0, false));
        assertTrue(AisysFirstLinkScreen.stepDone(draft, 0, true));
        assertFalse(AisysFirstLinkScreen.stepDone(draft, 1, true));
        assertFalse(AisysFirstLinkScreen.stepDone(draft, 2, true));
        draft.connected = true;
        draft.slotName = "第一次相遇";
        assertTrue(AisysFirstLinkScreen.stepDone(draft, 1, true));
        assertTrue(AisysFirstLinkScreen.stepDone(draft, 2, true));
        assertTrue(AisysFirstLinkScreen.stepDone(draft, 3, true));
        assertFalse(AisysFirstLinkScreen.stepDone(draft, 3, false));
    }

    private static ModelInfo model(String id, Boolean tools) {
        ModelInfo info = new ModelInfo();
        info.id = id;
        info.supportsTools = tools;
        return info;
    }

    @Test
    void theListHidesOnlyModelsThatSayTheyCannotCallTools() {
        List<ModelInfo> models = List.of(model("a", true), model("b", false), model("c", null), model(" ", true));
        assertEquals(List.of("a", "c"), AisysFirstLinkScreen.visibleModels(models, false).stream().map(m -> m.id).toList());
        assertEquals(List.of("a", "b", "c"), AisysFirstLinkScreen.visibleModels(models, true).stream().map(m -> m.id).toList());
    }

    @Test
    void aFetchKeepsTheChoiceThenPrefersDeepSeekFlashThenAToolModel() {
        List<ModelInfo> visible = List.of(model("x", null), model("deepseek-flash", true), model("y", true));
        assertEquals("y", AisysFirstLinkScreen.defaultModel(AisysFirstLinkScreen.Provider.DEEPSEEK, visible, "y"));
        assertEquals("deepseek-flash", AisysFirstLinkScreen.defaultModel(AisysFirstLinkScreen.Provider.DEEPSEEK, visible, "gone"));
        assertEquals("deepseek-flash", AisysFirstLinkScreen.defaultModel(AisysFirstLinkScreen.Provider.OPENAI, visible, ""));
        assertEquals("x", AisysFirstLinkScreen.defaultModel(AisysFirstLinkScreen.Provider.OPENAI, List.of(model("x", null)), ""));
        assertEquals("typed", AisysFirstLinkScreen.defaultModel(AisysFirstLinkScreen.Provider.CUSTOM, List.of(), "typed"));
    }

    @Test
    void theTestConversationForcesItsOneTool() {
        var tool = AisysFirstLinkScreen.testTool();
        assertEquals("function", tool.get("type").getAsString());
        assertEquals(AisysFirstLinkScreen.TEST_TOOL, tool.getAsJsonObject("function").get("name").getAsString());
        assertTrue(AisysFirstLinkScreen.TEST_PROMPT.contains(AisysFirstLinkScreen.TEST_TOOL));
        String screen;
        try {
            screen = Files.readString(SCREEN, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new AssertionError(e);
        }
        int test = screen.indexOf("private void test(Document document)");
        int forced = screen.indexOf("chatForcing(spec,", test);
        int write = screen.indexOf("adopt(sources, provider.preset, key, baseUrl)", test);
        assertTrue(test > 0 && forced > test && write > forced,
                "the source is written only after the forced-tool conversation succeeded");
    }

    @Test
    void cardTextIsClippedAndMarkupEscaped() {
        assertEquals("一二…", AisysFirstLinkScreen.clip("一二三", 2));
        assertEquals("&lt;b&gt;&amp;&quot;", AisysFirstLinkScreen.escape("<b>&\""));
    }

    @Test
    void switchingWorldsOrCompletingLinkResetsBootState() {
        AisysFirstLinkScreen.Draft backup = new AisysFirstLinkScreen.Draft();
        AisysFirstLinkScreen.copy(AisysFirstLinkScreen.DRAFT, backup);
        try {
            AisysFirstLinkScreen.copy(new AisysFirstLinkScreen.Draft(), AisysFirstLinkScreen.DRAFT);
            AisysFirstLinkScreen.syncDraftWorld("local:world-a");
            assertFalse(AisysFirstLinkScreen.DRAFT.booted);
            assertEquals(0, AisysFirstLinkScreen.DRAFT.step);

            AisysFirstLinkScreen.DRAFT.booted = true;
            AisysFirstLinkScreen.DRAFT.step = 1;
            AisysFirstLinkScreen.syncDraftWorld("local:world-a");
            assertTrue(AisysFirstLinkScreen.DRAFT.booted, "reopening in the same world resumes the draft");
            assertEquals(1, AisysFirstLinkScreen.DRAFT.step);

            AisysFirstLinkScreen.syncDraftWorld("local:world-b");
            assertFalse(AisysFirstLinkScreen.DRAFT.booted, "a different save must not inherit quick-boot resume");
            assertEquals(0, AisysFirstLinkScreen.DRAFT.step);
            assertEquals("local:world-b", AisysFirstLinkScreen.DRAFT.worldKey);

            AisysFirstLinkScreen.DRAFT.booted = true;
            AisysFirstLinkScreen.DRAFT.step = 3;
            AisysFirstLinkScreen.resetDraftAfterLink();
            assertFalse(AisysFirstLinkScreen.DRAFT.booted, "completing a link clears booted so a recreated same-name world starts fresh");
            assertNull(AisysFirstLinkScreen.DRAFT.worldKey);
            assertEquals(0, AisysFirstLinkScreen.DRAFT.step);
        } finally {
            AisysFirstLinkScreen.copy(backup, AisysFirstLinkScreen.DRAFT);
        }
    }

    @Test
    void playGuideButtonKeepsFlexDisplayForVerticalCentering() throws IOException {
        String screen = Files.readString(SCREEN, StandardCharsets.UTF_8);
        assertTrue(screen.contains("display(document, \"playGuide\", DRAFT.provider.hasTutorial ? \"flex\" : \"none\")"),
                "playGuide must keep flex display so .btn centers its label vertically inside the pill");
    }

    // ---- the page and its words -----------------------------------------------------------------------

    @Test
    void everyIdTheScreenWritesExistsOnThePage() throws IOException {
        String screen = Files.readString(SCREEN, StandardCharsets.UTF_8);
        String page = Files.readString(PAGE, StandardCharsets.UTF_8);
        Set<String> ids = new LinkedHashSet<>();
        Matcher matcher = Pattern.compile("\\b(?:text|display|enabled|enabledVisible|on|placeholder|facts)\\(document, \"([A-Za-z0-9]+)\"[,)]").matcher(screen);
        while (matcher.find()) ids.add(matcher.group(1));
        Matcher byId = Pattern.compile("byId\\(document, \"([A-Za-z0-9]+)\"\\)").matcher(screen);
        while (byId.find()) ids.add(byId.group(1));
        for (int i = 0; i < AisysFirstLinkScreen.STEPS; i++) {
            ids.add("pane" + i);
            ids.add("title" + i);
            ids.add("sub" + i);
        }
        ids.remove("facts2");
        ids.remove("facts3");
        List<String> missing = new ArrayList<>();
        for (String id : ids) if (!page.contains("id=\"" + id + "\"")) missing.add(id);
        assertTrue(missing.isEmpty(), "ids written by the screen but missing from firstlink.html: " + missing);
        assertTrue(page.contains("id=\"facts2\"") && page.contains("id=\"facts3\""));
        assertFalse(page.contains("ui.css"), "the first-link page skins itself like the key guide");
    }

    @Test
    void everyKeyTheScreenReadsExistsInBothLanguages() throws IOException {
        String screen = Files.readString(SCREEN, StandardCharsets.UTF_8);
        Set<String> keys = new LinkedHashSet<>();
        Matcher plain = Pattern.compile("\\bt\\(\"([a-zA-Z0-9.]+)\"\\)").matcher(screen);
        while (plain.find()) keys.add("minesystem.firstlink." + plain.group(1));
        Matcher formatted = Pattern.compile("K \\+ \"([a-zA-Z0-9.]+)\"").matcher(screen);
        while (formatted.find()) {
            String key = formatted.group(1);
            if (!key.endsWith(".")) keys.add("minesystem.firstlink." + key);
        }
        for (String suffix : new String[]{"step0.chip", "step1.chip", "step2.chip", "step3.chip",
                "step1.subExisting", "confirm.warnOff",
                "save.autoPlan.onBadge", "save.autoPlan.onLead", "save.autoPlan.onPoint1",
                "save.autoPlan.onPoint2", "save.autoPlan.onPoint3",
                "save.autoPlan.offBadge", "save.autoPlan.offLead", "save.autoPlan.offPoint1",
                "save.autoPlan.offPoint2", "save.autoPlan.offPoint3",
                "provider.deepseek", "provider.openai", "provider.gemini", "provider.custom",
                "guide.deepseek.title", "guide.openai.title", "guide.gemini.title", "guide.custom.title",
                "guide.deepseek.1", "guide.custom.1"}) keys.add("minesystem.firstlink." + suffix);
        for (String other : new String[]{"minesystem.terminal.unknownCaller", "minesystem.terminal.fromBag",
                "minesystem.terminal.absorbed", "minesystem.keyguide.toPaste",
                "item.minesystem.system_link", "item.minesystem.system_link.tip",
                "item.minesystem.system_link.recipe"}) keys.add(other);
        for (String file : new String[]{"zh_cn.json", "en_us.json"}) {
            JsonObject lang = JsonParser.parseString(Files.readString(LANG.resolve(file), StandardCharsets.UTF_8)).getAsJsonObject();
            List<String> missing = new ArrayList<>();
            for (String key : keys) if (!lang.has(key) || lang.get(key).getAsString().isBlank()) missing.add(key);
            assertTrue(missing.isEmpty(), file + " lacks " + missing);
        }
    }

    @Test
    void theKeyTutorialHandsBackInsteadOfTakingTheKeyItself() throws IOException {
        String guide = Files.readString(Path.of("src/main/java/com/minesystem/client/AisysKeyGuideScreen.java"),
                StandardCharsets.UTF_8);
        assertTrue(guide.contains("return firstLink ? STEPS.size() - 1 : STEPS.size();"),
                "from the first-link page the tutorial stops before its own paste step");
        assertTrue(guide.contains("if (firstLink) {\n            AisysFirstLinkScreen.returnFromGuide();"),
                "the last button goes back to the page's key field");
        assertTrue(guide.contains("display(document, \"openSite\", hasSite ? \"flex\" : \"none\");"),
                "key-guide openSite button must use flex display so label text stays vertically centered");
        String kgCss = Files.readString(Path.of("src/main/resources/assets/apricityui/apricity/aisys/opus-keyguide.css"),
                StandardCharsets.UTF_8);
        assertTrue(kgCss.contains(".opus-keyguide .btn") && kgCss.contains("align-items:center")
                        && kgCss.contains("justify-content:center"),
                "key-guide buttons and close icon must explicitly flex-center since ui.css is not loaded");
        String guideCss = Files.readString(Path.of("src/main/resources/assets/apricityui/apricity/aisys/opus-guide.css"),
                StandardCharsets.UTF_8);
        assertTrue(guideCss.contains(".guide-tab") && guideCss.contains("align-items: center"),
                "usage guide tabs must vertically center their labels");
    }

    @Test
    void configuredSourcesFilterReadyEndpointsAndDraftCopiesSourcePickerMode() throws IOException {
        com.minesystem.llm.LlmSource ds = new com.minesystem.llm.LlmSource(
                "s1", "DeepSeek", "deepseek", "openai_chat", "https://api.deepseek.com");
        ds.apiKey = "sk-test";
        ds.currentModel = "deepseek-chat";

        com.minesystem.llm.LlmSource custom = new com.minesystem.llm.LlmSource(
                "s2", "Local Relay", "custom", "openai_chat", "http://127.0.0.1:8080/v1");
        custom.currentModel = "qwen3";

        com.minesystem.llm.LlmSource disabled = new com.minesystem.llm.LlmSource(
                "s3", "Disabled", "openai", "openai_chat", "https://api.openai.com/v1");
        disabled.apiKey = "sk-off";
        disabled.currentModel = "gpt-4o";
        disabled.enabled = false;

        com.minesystem.llm.LlmSource unconfigured = new com.minesystem.llm.LlmSource(
                "s4", "Empty", "openai", "openai_chat", "https://api.openai.com/v1");
        unconfigured.currentModel = "gpt-4o";

        List<com.minesystem.llm.LlmSource> ready = AisysFirstLinkScreen.configuredSources(
                List.of(ds, custom, disabled, unconfigured));
        assertEquals(List.of("s1", "s2"), ready.stream().map(s -> s.id).toList());
        assertEquals("DeepSeek · deepseek-chat", AisysFirstLinkScreen.sourceLabel(ds));

        AisysFirstLinkScreen.Draft from = new AisysFirstLinkScreen.Draft();
        from.selectedSourceId = "s2";
        from.addingNewSource = true;
        AisysFirstLinkScreen.Draft to = new AisysFirstLinkScreen.Draft();
        AisysFirstLinkScreen.copy(from, to);
        assertEquals("s2", to.selectedSourceId);
        assertTrue(to.addingNewSource);

        String page = Files.readString(PAGE, StandardCharsets.UTF_8);
        for (String id : new String[]{"existingPane", "existingSources", "addNewSource", "newSourcePane", "useExistingSource"}) {
            assertTrue(page.contains("id=\"" + id + "\""), "firstlink.html must contain #" + id);
        }
    }

    @Test
    void firstLinkWizardFrameStaysInsideViewportWithoutTopClippingAcrossStepsAndSizes() throws Exception {
        com.sighs.apricityui.layout.Size.clearViewportOverride();
        try {
            for (int[] vp : new int[][]{{960, 540}, {854, 480}, {640, 360}}) {
                int vw = vp[0], vh = vp[1];
                System.setProperty("aui.test.viewport.width", Integer.toString(vw));
                System.setProperty("aui.test.viewport.height", Integer.toString(vh));
                com.sighs.apricityui.layout.Size.setViewportOverride(vw, vh);
                String html = Files.readString(PAGE, StandardCharsets.UTF_8);
                String path = "test/firstlink-geo-" + vw + "-" + vh + ".html";
                com.sighs.apricityui.parser.HTML.putTemple(path, html);
                var doc = new com.sighs.apricityui.init.Document(path, false);
                try (var ctx = com.sighs.apricityui.init.Document.withContext(doc)) {
                    doc.applyViewport(false);
                    var parsed = com.sighs.apricityui.parser.HTML.create(doc, path);
                    doc.documentElement = parsed.documentElement();
                    doc.head = parsed.head();
                    doc.body = parsed.body();
                    // Deliberately do NOT set inline height on body: match live AUI (where CSS must establish viewport height).
                    String amber = Files.readString(Path.of("src/main/resources/assets/apricityui/apricity/aisys/amber.css"), StandardCharsets.UTF_8);
                    String fl = Files.readString(Path.of("src/main/resources/assets/apricityui/apricity/aisys/opus-firstlink.css"), StandardCharsets.UTF_8);
                    com.sighs.apricityui.parser.CSS.readCSS(amber + "\n" + fl, doc.CSSCache, "test://fl.css",
                            new com.sighs.apricityui.layout.Size(vw, vh));
                    doc.rebuildSelectorIndex();
                    doc.documentElement.invalidateStyle();
                    doc.body.invalidateStyle();

                    var wiz = doc.getElementById("wiz");
                    var pane0 = doc.getElementById("pane0");
                    var pane1 = doc.getElementById("pane1");
                    var pane2 = doc.getElementById("pane2");
                    var pane3 = doc.getElementById("pane3");
                    wiz.setInlineStyleProperty("display", "flex");
                    doc.getElementById("brand").setTextContent("SYSTEM TERMINAL · FIRST LINK");
                    doc.getElementById("footNote").setTextContent("Esc 关闭：已填的内容保留，下次右键终端从这一步继续。");
                    doc.getElementById("back").setTextContent("上一步");
                    doc.getElementById("next").setTextContent("下一步");

                    // ---- Step 0: persona cards fill width symmetrically without stretching vertically ----
                    pane0.setInlineStyleProperty("display", "flex");
                    doc.getElementById("title0").setTextContent("是谁在呼唤你？");
                    doc.getElementById("sub0").setTextContent("选择一个人格作为你的系统。之后可以在存档页为每个人格建立不同的存档。");
                    int[] cardMetrics = AisysFirstLinkScreen.personaCardMetrics(vw, vh, 2);
                    var cardsHost = doc.getElementById("cards");
                    cardsHost.setInnerHTML(
                            "<div class=\"fl-card\" id=\"c0\" style=\"width:" + cardMetrics[0] + "px\">"
                            + "<div class=\"fl-card-art\" style=\"width:" + cardMetrics[1] + "px;height:" + cardMetrics[2] + "px\"></div>"
                            + "<div class=\"fl-card-info\"><div class=\"fl-card-name\">恶魔</div>"
                            + "<div class=\"fl-card-role\">掮客 · 爱讲条件、从不收钱的帮手</div>"
                            + "<div class=\"fl-card-text\">嘴上句句是买卖和赌约，实际上什么都不收。</div>"
                            + "<div class=\"fl-call\">「喂——有人在吗？我这边可是带着好买卖来的。」</div></div></div>"
                            + "<div class=\"fl-card\" id=\"c1\" style=\"width:" + cardMetrics[0] + "px\">"
                            + "<div class=\"fl-card-art\" style=\"width:" + cardMetrics[1] + "px;height:" + cardMetrics[2] + "px\"></div>"
                            + "<div class=\"fl-card-info\"><div class=\"fl-card-name\">观测者</div>"
                            + "<div class=\"fl-card-role\">记录者 · 核对事实与规划助手</div>"
                            + "<div class=\"fl-card-text\">核对当前情况并查找信息，协助你拆解任务。</div>"
                            + "<div class=\"fl-call\">「信号很弱。有人在吗？」</div></div></div>");
                    doc.flushPendingStyleUpdates();
                    doc.commitRenderState();
                    com.minesystem.client.ui.AuiDom.commitLayout(doc);

                    var cardsRect = cardsHost.getBoundingClientRect();
                    var c0Rect = doc.getElementById("c0").getBoundingClientRect();
                    var c1Rect = doc.getElementById("c1").getBoundingClientRect();
                    assertTrue(c0Rect.height <= cardMetrics[2] + 55.0,
                            vw + "x" + vh + " persona card stretched with empty void: cardH=" + c0Rect.height
                                    + " artH=" + cardMetrics[2] + " cardsH=" + cardsRect.height);
                    assertTrue(c0Rect.height >= cardMetrics[2],
                            vw + "x" + vh + " persona card clipped portrait: cardH=" + c0Rect.height + " artH=" + cardMetrics[2]);
                    if (vw >= 854) {
                        assertEquals(c0Rect.top, c1Rect.top, 2.0, vw + "x" + vh + " 2 persona cards must align on one row");
                        assertTrue(c1Rect.left >= c0Rect.right - 0.5, vw + "x" + vh + " persona cards must not overlap");
                        double rightGap = cardsRect.right - c1Rect.right;
                        assertTrue(rightGap >= -2.0 && rightGap <= 14.0,
                                vw + "x" + vh + " persona cards should fill width symmetrically: rightGap=" + rightGap);
                    }

                    // ---- Step 1: existing source picker + new-source form ----
                    pane0.setInlineStyleProperty("display", "none");
                    pane1.setInlineStyleProperty("display", "flex");
                    doc.getElementById("title1").setTextContent("接上能回应你的那一边");
                    doc.getElementById("sub1").setTextContent("检测到已有配置好的模型源，直接选择一个即可继续。");
                    doc.getElementById("existingPane").setInlineStyleProperty("display", "flex");
                    doc.getElementById("newSourcePane").setInlineStyleProperty("display", "none");
                    doc.getElementById("existingLabel").setTextContent("已配置的模型源");
                    doc.getElementById("addNewSource").setTextContent("+ 添加新模型源");
                    doc.getElementById("existingSources").setInnerHTML(
                            "<div class=\"fl-source-card\" id=\"src0\"><div class=\"fl-source-head\"><span class=\"fl-source-name\">DeepSeek</span></div>"
                            + "<div class=\"fl-source-meta\"><span class=\"fl-source-model\">deepseek-chat</span></div></div>"
                            + "<div class=\"fl-source-card\" id=\"src1\"><div class=\"fl-source-head\"><span class=\"fl-source-name\">OpenAI</span></div>"
                            + "<div class=\"fl-source-meta\"><span class=\"fl-source-model\">gpt-4o</span></div></div>");
                    doc.flushPendingStyleUpdates();
                    doc.commitRenderState();
                    com.minesystem.client.ui.AuiDom.commitLayout(doc);

                    var src0Rect = doc.getElementById("src0").getBoundingClientRect();
                    var src1Rect = doc.getElementById("src1").getBoundingClientRect();
                    var addBtnRect = doc.getElementById("addNewSource").getBoundingClientRect();
                    assertTrue(src0Rect.height >= 36.0 && src1Rect.height >= 36.0,
                            vw + "x" + vh + " source cards must not squish: h0=" + src0Rect.height + " h1=" + src1Rect.height);
                    assertTrue(src1Rect.top >= src0Rect.bottom - 0.5,
                            vw + "x" + vh + " source cards must not overlap");
                    assertTrue(addBtnRect.height >= 20.0 && addBtnRect.bottom <= wiz.getBoundingClientRect().bottom + 0.5,
                            vw + "x" + vh + " addNewSource button must stay visible inside frame");

                    // Also check Step 1 new-source form (two-column form + guide)
                    doc.getElementById("existingPane").setInlineStyleProperty("display", "none");
                    doc.getElementById("newSourcePane").setInlineStyleProperty("display", "flex");
                    doc.getElementById("backToExistingBar").setInlineStyleProperty("display", "flex");
                    doc.getElementById("useExistingSource").setTextContent("← 返回选择已有源");
                    doc.getElementById("providerLabel").setTextContent("模型服务商");
                    doc.getElementById("providers").setInnerHTML("<span class=\"fl-chip\">DeepSeek</span><span class=\"fl-chip\">OpenAI</span><span class=\"fl-chip\">自定义</span>");
                    doc.getElementById("keyLabel").setTextContent("API Key");
                    doc.getElementById("pasteKey").setTextContent("粘贴");
                    doc.getElementById("fetchModels").setTextContent("拉取模型列表");
                    doc.getElementById("test").setTextContent("测试连接");
                    doc.getElementById("guideTitle").setTextContent("DeepSeek 申请步骤");
                    doc.getElementById("guideSteps").setInnerHTML("<div class=\"fl-guide-line\">1. 打开平台创建 API Key</div><div class=\"fl-guide-line\">2. 粘贴回左侧并测试</div>");
                    doc.getElementById("playGuide").setTextContent("交互式引导");
                    doc.getElementById("playGuide").setInlineStyleProperty("display", "flex");
                    doc.flushPendingStyleUpdates();
                    doc.commitRenderState();
                    com.minesystem.client.ui.AuiDom.commitLayout(doc);

                    var testBtnRect = doc.getElementById("test").getBoundingClientRect();
                    var guideBtnRect = doc.getElementById("playGuide").getBoundingClientRect();
                    assertTrue(testBtnRect.height >= 20.0 && guideBtnRect.height >= 20.0,
                            vw + "x" + vh + " new-source buttons must not squish: testH=" + testBtnRect.height + " guideH=" + guideBtnRect.height);
                    assertTrue(guideBtnRect.left >= testBtnRect.right - 0.5,
                            vw + "x" + vh + " guide column must sit cleanly to the right of left form column");

                    // ---- Step 2: save name & auto-plan comparison cards ----
                    pane1.setInlineStyleProperty("display", "none");
                    pane2.setInlineStyleProperty("display", "flex");
                    doc.getElementById("title2").setTextContent("建立这份存档");
                    doc.getElementById("sub2").setTextContent("同一个人格可以在不同存档里从头开始。");
                    doc.getElementById("slotLabel").setTextContent("存档名称");
                    doc.getElementById("autoPlanLabel").setTextContent("玩法模式（自动规划）");
                    doc.getElementById("autoPlanHint").setTextContent("开启或关闭都可以随时在「目标」面板一键切换。");
                    int planW = AisysFirstLinkScreen.planCardWidth(vw);
                    doc.getElementById("autoPlanChips").setInnerHTML(
                            "<div class=\"fl-plan-card\" id=\"planOn\" style=\"width:" + planW + "px\"><div class=\"fl-plan-head\"><span class=\"fl-plan-title\">开启自动规划</span><span class=\"fl-plan-badge\">系统主导推进</span></div>"
                            + "<div class=\"fl-plan-lead\">由系统分析整合包路线并在后台自动派发阶段任务。</div>"
                            + "<div class=\"fl-plan-points\"><div class=\"fl-plan-point\">· 会结合当前进度主动拆解任务</div><div class=\"fl-plan-point\">· 完成后自动衔接下一阶段</div></div></div>"
                            + "<div class=\"fl-plan-card\" id=\"planOff\" style=\"width:" + planW + "px\"><div class=\"fl-plan-head\"><span class=\"fl-plan-title\">关闭自动规划</span><span class=\"fl-plan-badge\">玩家主导探索</span></div>"
                            + "<div class=\"fl-plan-lead\">系统不主动派发任务，完全按你的节奏和对话协助。</div>"
                            + "<div class=\"fl-plan-points\"><div class=\"fl-plan-point\">· 适合自由探索与按需提问</div><div class=\"fl-plan-point\">· 随时可在目标页重新开启</div></div></div>");
                    doc.getElementById("facts2").setInnerHTML(
                            "<div class=\"fl-fact\"><span class=\"fl-fact-k\">世界</span><span class=\"fl-fact-v\">Create New Horizon</span></div>"
                            + "<div class=\"fl-fact\"><span class=\"fl-fact-k\">人格</span><span class=\"fl-fact-v\">恶魔</span></div>");
                    doc.flushPendingStyleUpdates();
                    doc.commitRenderState();
                    com.minesystem.client.ui.AuiDom.commitLayout(doc);

                    var slotRect = doc.getElementById("slotName").getBoundingClientRect();
                    var planOnRect = doc.getElementById("planOn").getBoundingClientRect();
                    var planOffRect = doc.getElementById("planOff").getBoundingClientRect();
                    var planHintRect = doc.getElementById("autoPlanHint").getBoundingClientRect();
                    var facts2Rect = doc.getElementById("facts2").getBoundingClientRect();
                    assertTrue(slotRect.width >= 150.0 && slotRect.width <= 28.0 * 12.0 + 2.0,
                            vw + "x" + vh + " slotName width bounded cleanly: w=" + slotRect.width);
                    assertTrue(planOnRect.height >= 70.0 && planOffRect.height >= 70.0,
                            vw + "x" + vh + " auto-plan cards must not squish: hOn=" + planOnRect.height + " hOff=" + planOffRect.height);
                    assertTrue(planHintRect.top >= Math.max(planOnRect.bottom, planOffRect.bottom) - 1.0,
                            vw + "x" + vh + " autoPlanHint must not overlap plan cards");
                    assertTrue(facts2Rect.top >= planHintRect.bottom - 1.0,
                            vw + "x" + vh + " facts2 must not overlap autoPlanHint");

                    // ---- Step 3: confirmation pane ----
                    pane2.setInlineStyleProperty("display", "none");
                    pane3.setInlineStyleProperty("display", "flex");
                    var art = doc.getElementById("confirmArt");
                    doc.getElementById("title3").setTextContent("确认链接");
                    doc.getElementById("sub3").setTextContent("激活后，系统终端会融入你的身体，不再是一件物品。");
                    doc.getElementById("warn").setTextContent("激活后会立刻开始初次见面，接着在后台分析整合包路线并按进度自动规划。");
                    doc.getElementById("next").setTextContent("激活");
                    int[] artSize = AisysFirstLinkScreen.confirmPortraitSize(vh);
                    art.setInlineStyleProperty("width", artSize[0] + "px");
                    art.setInlineStyleProperty("height", artSize[1] + "px");

                    doc.flushPendingStyleUpdates();
                    doc.commitRenderState();
                    com.minesystem.client.ui.AuiDom.commitLayout(doc);

                    var wizRect = wiz.getBoundingClientRect();
                    var headRect = doc.getElementById("brand").getBoundingClientRect();
                    var footRect = doc.getElementById("next").getBoundingClientRect();
                    assertTrue(wizRect.top >= -0.5,
                            vw + "x" + vh + " wiz pushed above top: top=" + wizRect.top + " h=" + wizRect.height + " bottom=" + wizRect.bottom);
                    assertTrue(wizRect.bottom <= vh + 0.5,
                            vw + "x" + vh + " wiz overflows bottom: top=" + wizRect.top + " bottom=" + wizRect.bottom);
                    assertTrue(Math.abs(wizRect.top - (vh - wizRect.bottom)) <= 2.5,
                            vw + "x" + vh + " wiz must stay vertically centered: top=" + wizRect.top + " bottomGap=" + (vh - wizRect.bottom));
                    assertTrue(headRect.top >= 0 && headRect.height > 8,
                            vw + "x" + vh + " header must be visible inside viewport: top=" + headRect.top + " h=" + headRect.height);
                    assertTrue(footRect.bottom <= vh + 0.5 && footRect.height > 12,
                            vw + "x" + vh + " footer must be visible inside viewport: bottom=" + footRect.bottom + " h=" + footRect.height);
                } finally {
                    doc.disposeLifecycle();
                }
            }
        } finally {
            com.sighs.apricityui.layout.Size.clearViewportOverride();
            System.clearProperty("aui.test.viewport.width");
            System.clearProperty("aui.test.viewport.height");
        }
    }

    @Test
    void englishFirstLinkLayoutHasNoOverflowOrOverlapAcrossAllStepsAndSizes() throws Exception {
        JsonObject en = JsonParser.parseString(
                Files.readString(LANG.resolve("en_us.json"), StandardCharsets.UTF_8)).getAsJsonObject();
        com.sighs.apricityui.layout.Size.clearViewportOverride();
        try {
            for (int[] vp : new int[][]{{1280, 720}, {960, 540}, {854, 480}, {640, 360}}) {
                int vw = vp[0], vh = vp[1];
                System.setProperty("aui.test.viewport.width", Integer.toString(vw));
                System.setProperty("aui.test.viewport.height", Integer.toString(vh));
                com.sighs.apricityui.layout.Size.setViewportOverride(vw, vh);
                String html = Files.readString(PAGE, StandardCharsets.UTF_8);
                String path = "test/firstlink-en-" + vw + "-" + vh + ".html";
                com.sighs.apricityui.parser.HTML.putTemple(path, html);
                var doc = new com.sighs.apricityui.init.Document(path, false);
                try (var ctx = com.sighs.apricityui.init.Document.withContext(doc)) {
                    doc.applyViewport(false);
                    var parsed = com.sighs.apricityui.parser.HTML.create(doc, path);
                    doc.documentElement = parsed.documentElement();
                    doc.head = parsed.head();
                    doc.body = parsed.body();
                    String amber = Files.readString(Path.of("src/main/resources/assets/apricityui/apricity/aisys/amber.css"), StandardCharsets.UTF_8);
                    String fl = Files.readString(Path.of("src/main/resources/assets/apricityui/apricity/aisys/opus-firstlink.css"), StandardCharsets.UTF_8);
                    com.sighs.apricityui.parser.CSS.readCSS(amber + "\n" + fl, doc.CSSCache, "test://fl-en.css",
                            new com.sighs.apricityui.layout.Size(vw, vh));
                    doc.rebuildSelectorIndex();
                    doc.documentElement.invalidateStyle();
                    doc.body.invalidateStyle();

                    var wiz = doc.getElementById("wiz");
                    wiz.setInlineStyleProperty("display", "flex");
                    doc.getElementById("brand").setTextContent(en.get("minesystem.firstlink.brand").getAsString());
                    doc.getElementById("footNote").setTextContent(en.get("minesystem.firstlink.footNote").getAsString());
                    doc.getElementById("back").setTextContent(en.get("minesystem.firstlink.back").getAsString());
                    doc.getElementById("next").setTextContent(en.get("minesystem.firstlink.next").getAsString());

                    // ---- Step 0 (Persona) with REAL en_us strings ----
                    var pane0 = doc.getElementById("pane0");
                    pane0.setInlineStyleProperty("display", "flex");
                    doc.getElementById("title0").setTextContent(en.get("minesystem.firstlink.step0.title").getAsString());
                    doc.getElementById("sub0").setTextContent(en.get("minesystem.firstlink.step0.sub").getAsString());
                    int[] cm = AisysFirstLinkScreen.personaCardMetrics(vw, vh, 2);
                    doc.getElementById("cards").setInnerHTML(
                            "<div class=\"fl-card\" id=\"enC0\" style=\"width:" + cm[0] + "px\">"
                            + "<div class=\"fl-card-art\" style=\"width:" + cm[1] + "px;height:" + cm[2] + "px\"></div>"
                            + "<div class=\"fl-card-info\" id=\"enC0Info\"><div class=\"fl-card-name\">Observer</div>"
                            + "<div class=\"fl-card-role\">" + en.get("minesystem.personas.observer.role").getAsString() + "</div>"
                            + "<div class=\"fl-tags\"><span class=\"fl-tag\">" + en.get("minesystem.personas.observer.tag.verify").getAsString() + "</span>"
                            + "<span class=\"fl-tag\">" + en.get("minesystem.personas.observer.tag.plan").getAsString() + "</span>"
                            + "<span class=\"fl-tag\">" + en.get("minesystem.personas.observer.tag.playerDirection").getAsString() + "</span></div>"
                            + "<div class=\"fl-card-text\">" + AisysFirstLinkScreen.clip(en.get("minesystem.personas.observer.description").getAsString(), 70) + "</div>"
                            + "<div class=\"fl-call\" id=\"enC0Call\">「Signal is weak. Is anyone there?」</div></div></div>"
                            + "<div class=\"fl-card\" id=\"enC1\" style=\"width:" + cm[0] + "px\">"
                            + "<div class=\"fl-card-art\" style=\"width:" + cm[1] + "px;height:" + cm[2] + "px\"></div>"
                            + "<div class=\"fl-card-info\" id=\"enC1Info\"><div class=\"fl-card-name\">Demon</div>"
                            + "<div class=\"fl-card-role\">" + en.get("minesystem.personas.demon.role").getAsString() + "</div>"
                            + "<div class=\"fl-tags\"><span class=\"fl-tag\">" + en.get("minesystem.personas.demon.tag.1").getAsString() + "</span>"
                            + "<span class=\"fl-tag\">" + en.get("minesystem.personas.demon.tag.2").getAsString() + "</span>"
                            + "<span class=\"fl-tag\">" + en.get("minesystem.personas.demon.tag.3").getAsString() + "</span></div>"
                            + "<div class=\"fl-card-text\">" + AisysFirstLinkScreen.clip(en.get("minesystem.personas.demon.description").getAsString(), 70) + "</div>"
                            + "<div class=\"fl-call\" id=\"enC1Call\">「Hey—anyone home? I brought a pretty good deal.」</div></div></div>");
                    doc.flushPendingStyleUpdates();
                    doc.commitRenderState();
                    com.minesystem.client.ui.AuiDom.commitLayout(doc);
                    var c0R = doc.getElementById("enC0").getBoundingClientRect();
                    var c0CallR = doc.getElementById("enC0Call").getBoundingClientRect();
                    var c1R = doc.getElementById("enC1").getBoundingClientRect();
                    var c1CallR = doc.getElementById("enC1Call").getBoundingClientRect();

                    // ---- Step 1 (Model — DSH guide + Custom) with REAL en_us strings ----
                    pane0.setInlineStyleProperty("display", "none");
                    var pane1 = doc.getElementById("pane1");
                    pane1.setInlineStyleProperty("display", "flex");
                    doc.getElementById("title1").setTextContent(en.get("minesystem.firstlink.step1.title").getAsString());
                    doc.getElementById("sub1").setTextContent(en.get("minesystem.firstlink.step1.sub").getAsString());
                    doc.getElementById("newSourcePane").setInlineStyleProperty("display", "flex");
                    doc.getElementById("providerLabel").setTextContent(en.get("minesystem.firstlink.model.provider").getAsString());
                    doc.getElementById("providers").setInnerHTML(
                            "<span class=\"fl-chip\">DeepSeek</span><span class=\"fl-chip\">DSH (No Key)</span>"
                            + "<span class=\"fl-chip\">OpenAI</span><span class=\"fl-chip\">Gemini</span>"
                            + "<span class=\"fl-chip\">Claude</span><span class=\"fl-chip\">Custom</span>");
                    doc.getElementById("keyLabel").setTextContent(en.get("minesystem.firstlink.model.key").getAsString());
                    doc.getElementById("toggleKey").setTextContent(en.get("minesystem.firstlink.model.showKey").getAsString());
                    doc.getElementById("pasteKey").setTextContent(en.get("minesystem.firstlink.model.paste").getAsString());
                    doc.getElementById("fetchModels").setTextContent(en.get("minesystem.firstlink.model.fetch").getAsString());
                    doc.getElementById("test").setTextContent(en.get("minesystem.firstlink.model.test").getAsString());
                    doc.getElementById("guideTitle").setTextContent(en.get("minesystem.firstlink.guide.dsh.title").getAsString());
                    doc.getElementById("guideSteps").setInnerHTML(
                            "<div class=\"fl-guide-line\">1. " + en.get("minesystem.firstlink.guide.dsh.1").getAsString() + "</div>"
                            + "<div class=\"fl-guide-line\">2. " + en.get("minesystem.firstlink.guide.dsh.2").getAsString() + "</div>"
                            + "<div class=\"fl-guide-line\">3. " + en.get("minesystem.firstlink.guide.dsh.3").getAsString() + "</div>"
                            + "<div class=\"fl-guide-line\" id=\"enG4\">4. " + en.get("minesystem.firstlink.guide.dsh.4").getAsString() + "</div>");
                    doc.getElementById("playGuide").setTextContent(en.get("minesystem.firstlink.model.copyDshPrompt").getAsString());
                    doc.getElementById("playGuide").setInlineStyleProperty("display", "flex");
                    doc.flushPendingStyleUpdates();
                    doc.commitRenderState();
                    com.minesystem.client.ui.AuiDom.commitLayout(doc);
                    var keyInR = doc.getElementById("keyInput").getBoundingClientRect();
                    var eyeR = doc.getElementById("toggleKey").getBoundingClientRect();
                    var pasteR = doc.getElementById("pasteKey").getBoundingClientRect();
                    var gBoxR = doc.getElementById("guideSteps").parentElement.getBoundingClientRect();
                    var provR = doc.getElementById("providers").getBoundingClientRect();
                    var keyLblR = doc.getElementById("keyLabel").getBoundingClientRect();
                    assertTrue(keyLblR.top >= provR.bottom - 0.5, vw + "x" + vh + " keyLabel overlaps providers");
                    assertTrue(keyInR.width >= 40.0 && eyeR.left >= keyInR.right - 0.5 && pasteR.left >= eyeR.right - 0.5,
                            vw + "x" + vh + " keyRow controls overlap: keyW=" + keyInR.width + " eyeL=" + eyeR.left + " pasteL=" + pasteR.left);
                    assertTrue(pasteR.right <= gBoxR.left + 0.5,
                            vw + "x" + vh + " pasteKey spills into guide column: pasteR=" + pasteR.right + " guideL=" + gBoxR.left);

                    // ---- Step 2 (Save + Auto-planning) with REAL en_us strings ----
                    pane1.setInlineStyleProperty("display", "none");
                    doc.getElementById("pane2").setInlineStyleProperty("display", "flex");
                    doc.getElementById("title2").setTextContent(en.get("minesystem.firstlink.step2.title").getAsString());
                    doc.getElementById("sub2").setTextContent(en.get("minesystem.firstlink.step2.sub").getAsString());
                    doc.getElementById("slotLabel").setTextContent(en.get("minesystem.firstlink.save.name").getAsString());
                    doc.getElementById("autoPlanLabel").setTextContent(en.get("minesystem.firstlink.save.autoPlan").getAsString());
                    doc.getElementById("autoPlanHint").setTextContent(en.get("minesystem.firstlink.save.autoPlanHint").getAsString());

                    int enPlanW = AisysFirstLinkScreen.planCardWidth(vw);
                    String onHtml = "<div class=\"fl-plan-card\" id=\"enPlanOn\" style=\"width:" + enPlanW + "px\">"
                            + "<div class=\"fl-plan-head\"><span class=\"fl-plan-title\">" + en.get("minesystem.firstlink.save.autoPlan.on").getAsString() + "</span>"
                            + "<span class=\"fl-spacer\"></span><span class=\"fl-plan-badge\">" + en.get("minesystem.firstlink.save.autoPlan.onBadge").getAsString() + "</span></div>"
                            + "<div class=\"fl-plan-lead\" id=\"enOnLead\">" + en.get("minesystem.firstlink.save.autoPlan.onLead").getAsString() + "</div>"
                            + "<div class=\"fl-plan-points\" id=\"enOnPoints\">"
                            + "<div class=\"fl-plan-point\" id=\"enOnP1\">· " + en.get("minesystem.firstlink.save.autoPlan.onPoint1").getAsString() + "</div>"
                            + "<div class=\"fl-plan-point\" id=\"enOnP2\">· " + en.get("minesystem.firstlink.save.autoPlan.onPoint2").getAsString() + "</div>"
                            + "<div class=\"fl-plan-point\" id=\"enOnP3\">· " + en.get("minesystem.firstlink.save.autoPlan.onPoint3").getAsString() + "</div>"
                            + "</div></div>";
                    String offHtml = "<div class=\"fl-plan-card\" id=\"enPlanOff\" style=\"width:" + enPlanW + "px\">"
                            + "<div class=\"fl-plan-head\"><span class=\"fl-plan-title\">" + en.get("minesystem.firstlink.save.autoPlan.off").getAsString() + "</span>"
                            + "<span class=\"fl-spacer\"></span><span class=\"fl-plan-badge\">" + en.get("minesystem.firstlink.save.autoPlan.offBadge").getAsString() + "</span></div>"
                            + "<div class=\"fl-plan-lead\" id=\"enOffLead\">" + en.get("minesystem.firstlink.save.autoPlan.offLead").getAsString() + "</div>"
                            + "<div class=\"fl-plan-points\" id=\"enOffPoints\">"
                            + "<div class=\"fl-plan-point\" id=\"enOffP1\">· " + en.get("minesystem.firstlink.save.autoPlan.offPoint1").getAsString() + "</div>"
                            + "<div class=\"fl-plan-point\" id=\"enOffP2\">· " + en.get("minesystem.firstlink.save.autoPlan.offPoint2").getAsString() + "</div>"
                            + "<div class=\"fl-plan-point\" id=\"enOffP3\">· " + en.get("minesystem.firstlink.save.autoPlan.offPoint3").getAsString() + "</div>"
                            + "</div></div>";
                    doc.getElementById("autoPlanChips").setInnerHTML(onHtml + offHtml);
                    doc.getElementById("facts2").setInnerHTML(
                            "<div class=\"fl-fact\"><span class=\"fl-fact-k\" id=\"fkAuto\">" + en.get("minesystem.firstlink.fact.autoPlan").getAsString()
                            + "</span><span class=\"fl-fact-v\" id=\"fvAuto\">" + en.get("minesystem.firstlink.save.autoPlan.on").getAsString() + "</span></div>");
                    doc.flushPendingStyleUpdates();
                    doc.commitRenderState();
                    com.minesystem.client.ui.AuiDom.commitLayout(doc);

                    var onR = doc.getElementById("enPlanOn").getBoundingClientRect();
                    var offR = doc.getElementById("enPlanOff").getBoundingClientRect();
                    var onP3R = doc.getElementById("enOnP3").getBoundingClientRect();
                    var offP3R = doc.getElementById("enOffP3").getBoundingClientRect();
                    var hintR = doc.getElementById("autoPlanHint").getBoundingClientRect();
                    var factsR = doc.getElementById("facts2").getBoundingClientRect();
                    if (vw >= 854) {
                        assertEquals(onR.top, offR.top, 2.0, vw + "x" + vh + " plan cards must sit side-by-side on one row");
                        assertTrue(offR.left >= onR.right - 0.5, vw + "x" + vh + " plan cards must not overlap horizontally");
                    }
                    assertTrue(c0CallR.bottom <= c0R.bottom - 1.0 && c1CallR.bottom <= c1R.bottom - 1.0,
                            vw + "x" + vh + " EN persona call line overflows persona card");
                    assertTrue(onP3R.bottom <= onR.bottom - 2.0,
                            vw + "x" + vh + " enOnP3 overflows enPlanOn: p3.bottom=" + onP3R.bottom + " card.bottom=" + onR.bottom);
                    assertTrue(offP3R.bottom <= offR.bottom - 2.0,
                            vw + "x" + vh + " enOffP3 overflows enPlanOff: p3.bottom=" + offP3R.bottom + " card.bottom=" + offR.bottom);
                    assertTrue(hintR.top >= Math.max(onR.bottom, offR.bottom) - 0.5,
                            vw + "x" + vh + " autoPlanHint overlaps plan cards: hint.top=" + hintR.top + " cards.bottom=" + Math.max(onR.bottom, offR.bottom));
                    assertTrue(hintR.top >= Math.max(onP3R.bottom, offP3R.bottom) + 1.0,
                            vw + "x" + vh + " autoPlanHint overlaps point 3 text: hint.top=" + hintR.top + " p3.bottom=" + Math.max(onP3R.bottom, offP3R.bottom));
                    assertTrue(factsR.top >= hintR.bottom - 0.5,
                            vw + "x" + vh + " facts2 overlaps autoPlanHint: facts.top=" + factsR.top + " hint.bottom=" + hintR.bottom);

                    // ---- Step 3 (Confirm) with REAL en_us strings ----
                    doc.getElementById("pane2").setInlineStyleProperty("display", "none");
                    var pane3 = doc.getElementById("pane3");
                    pane3.setInlineStyleProperty("display", "flex");
                    doc.getElementById("title3").setTextContent(en.get("minesystem.firstlink.step3.title").getAsString());
                    doc.getElementById("sub3").setTextContent(en.get("minesystem.firstlink.step3.sub").getAsString());
                    doc.getElementById("facts3").setInnerHTML(
                            "<div class=\"fl-fact\"><span class=\"fl-fact-k\">" + en.get("minesystem.firstlink.fact.persona").getAsString() + "</span><span class=\"fl-fact-v\">Observer</span></div>"
                            + "<div class=\"fl-fact\"><span class=\"fl-fact-k\">" + en.get("minesystem.firstlink.fact.save").getAsString() + "</span><span class=\"fl-fact-v\">First meeting</span></div>"
                            + "<div class=\"fl-fact\"><span class=\"fl-fact-k\">" + en.get("minesystem.firstlink.fact.model").getAsString() + "</span><span class=\"fl-fact-v\">DeepSeek · deepseek-flash</span></div>"
                            + "<div class=\"fl-fact\"><span class=\"fl-fact-k\" id=\"fk3Auto\">" + en.get("minesystem.firstlink.fact.autoPlan").getAsString() + "</span><span class=\"fl-fact-v\" id=\"fv3Auto\">" + en.get("minesystem.firstlink.save.autoPlan.on").getAsString() + "</span></div>");
                    doc.getElementById("warn").setTextContent(en.get("minesystem.firstlink.confirm.warn").getAsString());
                    int[] aSz = AisysFirstLinkScreen.confirmPortraitSize(vh);
                    doc.getElementById("confirmArt").setInlineStyleProperty("width", aSz[0] + "px");
                    doc.getElementById("confirmArt").setInlineStyleProperty("height", aSz[1] + "px");
                    doc.flushPendingStyleUpdates();
                    doc.commitRenderState();
                    com.minesystem.client.ui.AuiDom.commitLayout(doc);
                    var f3R = doc.getElementById("facts3").getBoundingClientRect();
                    var warnR = doc.getElementById("warn").getBoundingClientRect();
                    var fk3R = doc.getElementById("fk3Auto").getBoundingClientRect();
                    var fv3R = doc.getElementById("fv3Auto").getBoundingClientRect();
                    assertTrue(fv3R.left >= fk3R.right + 4.0,
                            vw + "x" + vh + " Auto-planning label crowds value: fk3.right=" + fk3R.right + " fv3.left=" + fv3R.left);
                    assertTrue(warnR.top >= f3R.bottom - 0.5,
                            vw + "x" + vh + " confirm warn overlaps facts3");
                } finally {
                    doc.disposeLifecycle();
                }
            }
        } finally {
            com.sighs.apricityui.layout.Size.clearViewportOverride();
            System.clearProperty("aui.test.viewport.width");
            System.clearProperty("aui.test.viewport.height");
        }
    }

    @Test
    void firstLinkAndKeyGuideUseNativePasswordMaskingWithoutFocusAutoReveal() throws IOException {
        String flHtml = Files.readString(PAGE, StandardCharsets.UTF_8);
        String kgHtml = Files.readString(Path.of("src/main/resources/assets/apricityui/apricity/screens/keyguide.html"), StandardCharsets.UTF_8);
        String flSrc = Files.readString(SCREEN, StandardCharsets.UTF_8);
        String kgSrc = Files.readString(Path.of("src/main/java/com/minesystem/client/AisysKeyGuideScreen.java"), StandardCharsets.UTF_8);

        assertTrue(flHtml.contains("id=\"keyInput\" type=\"password\""), "firstlink.html #keyInput must default to native type=\"password\"");
        assertTrue(flHtml.contains("id=\"toggleKey\""), "firstlink.html must offer explicit #toggleKey button");
        assertTrue(kgHtml.contains("id=\"keyInput\" type=\"password\""), "keyguide.html #keyInput must default to native type=\"password\"");
        assertTrue(kgHtml.contains("id=\"toggleKey\""), "keyguide.html must offer explicit #toggleKey button");

        assertFalse(flSrc.contains("keyInput.addEventListener(\"focus\""),
                "AisysFirstLinkScreen must never auto-reveal plaintext on focus");
        assertFalse(kgSrc.contains("input.addEventListener(\"focus\""),
                "AisysKeyGuideScreen must never auto-reveal plaintext on focus");

        int flPaste = flSrc.indexOf("private void pasteFromClipboard(Document document)");
        int flPasteEnd = flSrc.indexOf("}", flSrc.indexOf("fetch(document);", flPaste));
        String flPasteBody = flSrc.substring(flPaste, flPasteEnd);
        assertTrue(flPasteBody.contains("keyRevealed = false;") && flPasteBody.contains("syncKeyVisibility(document);"),
                "FirstLink pasteFromClipboard must keep key masked");

        int kgPaste = kgSrc.indexOf("private void pasteFromClipboard(Document document)");
        int kgPasteEnd = kgSrc.indexOf("}", kgSrc.indexOf("status.notSk", kgPaste));
        String kgPasteBody = kgSrc.substring(kgPaste, kgPasteEnd);
        assertTrue(kgPasteBody.contains("keyRevealed = false;") && kgPasteBody.contains("syncKeyVisibility(document);"),
                "KeyGuide pasteFromClipboard must keep key masked");
    }

    @Test
    void existingLinkReportOnlyRequestsConsumeForLegacyMigrationOnOlderServers() {
        assertTrue(TerminalSummons.shouldConsumeOnExistingLinkReport(true, null),
                "older server without playerLinked hint needs consume=true on one-time legacy migration");
        assertFalse(TerminalSummons.shouldConsumeOnExistingLinkReport(false, null),
                "older server normal login must preserve crafted spare terminals");
        assertFalse(TerminalSummons.shouldConsumeOnExistingLinkReport(true, Boolean.TRUE),
                "0.15.234+ server manages login-grant reclaim on consume=false");
        assertFalse(TerminalSummons.shouldConsumeOnExistingLinkReport(true, Boolean.FALSE),
                "0.15.234+ server silently reclaims login grant on consume=false");
    }
}
