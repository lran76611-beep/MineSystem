package com.minesystem.client.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.minesystem.llm.ChatProtocol;
import com.minesystem.llm.LlmSource;
import com.minesystem.llm.ModelInfo;
import com.sighs.apricityui.element.Body;
import com.sighs.apricityui.element.Head;
import com.sighs.apricityui.element.Html;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

/**
 * The management page's two lists, built the way the renderer builds them.
 *
 * <p>Written because the page had the source's type and the source itself confused, and because the
 * models were reachable only through a dropdown. Both were structural, so both are checked as
 * structure: a list of sources that each carry their type as an attribute, and a list of models where
 * every kept model is a row.
 *
 * <p>The rows are found by class and their parts by attribute, which is also what the click handling
 * depends on - so a change that breaks the handlers tends to break these too.
 */
class SourceListRenderTest {
    private net.minecraft.locale.Language previousLanguage;

    @org.junit.jupiter.api.BeforeEach
    void loadActualTranslations() throws Exception {
        previousLanguage = net.minecraft.locale.Language.getInstance();
        var translations = com.google.gson.JsonParser.parseString(java.nio.file.Files.readString(
                java.nio.file.Path.of("src/main/resources/assets/minesystem/lang/zh_cn.json"))).getAsJsonObject();
        net.minecraft.locale.Language.inject(new net.minecraft.locale.Language() {
            @Override public String getOrDefault(String key) { return getOrDefault(key, key); }
            @Override public String getOrDefault(String key, String fallback) {
                return translations.has(key) ? translations.get(key).getAsString() : fallback;
            }
            @Override public boolean has(String key) { return translations.has(key); }
            @Override public boolean isDefaultRightToLeft() { return false; }
            @Override public net.minecraft.util.FormattedCharSequence getVisualOrder(net.minecraft.network.chat.FormattedText text) {
                return net.minecraft.util.FormattedCharSequence.forward(text.getString(), net.minecraft.network.chat.Style.EMPTY);
            }
        });
    }

    @org.junit.jupiter.api.AfterEach
    void restoreLanguage() { net.minecraft.locale.Language.inject(previousLanguage); }


    private static Document page() {
        Document document = new Document("test://settings", false);
        document.documentElement = new Html(document);
        document.head = new Head(document);
        document.body = new Body(document);
        document.documentElement.appendChild(document.head);
        document.documentElement.appendChild(document.body);

        Element sources = new Element(document, "div");
        sources.setAttribute("id", AisysSettingsUi.SOURCES_ID);
        Element models = new Element(document, "div");
        models.setAttribute("id", AisysSettingsUi.MODELS_ID);
        document.body.appendChild(sources);
        document.body.appendChild(models);
        return document;
    }

    private static Element byId(Document document, String id) {
        return document.getElementById(id);
    }

    /**
     * Children carrying a class token.
     *
     * <p>Matched token by token rather than by substring: {@code "model-empty".contains("model")} is
     * true, so a substring check reported the empty-state message as a model row - which made the
     * empty-list assertion fail against correct code.
     */
    private static List<Element> childrenWithClass(Element parent, String className) {
        List<Element> found = new ArrayList<>();
        for (Element child : parent.getChildren()) {
            if (hasClass(child, className)) found.add(child);
        }
        return found;
    }

    /** True when the element's class attribute lists exactly this token. */
    private static boolean hasClass(Element element, String className) {
        String classes = element.getAttribute("class");
        if (classes == null) return false;
        for (String token : classes.trim().split("\\s+")) {
            if (token.equals(className)) return true;
        }
        return false;
    }

    private static LlmSource source(String id, String name, String preset, boolean enabled,
                                    String... models) {
        LlmSource source = new LlmSource(id, name, preset, ChatProtocol.OPENAI_CHAT, "http://x/v1");
        source.enabled = enabled;
        for (String model : models) source.addModel(model);
        if (models.length > 0) source.currentModel = models[0];
        return source;
    }

    /** Renders over plain data, so no store (and no config directory) is involved. */
    private static void renderSources(Document document, List<LlmSource> sources, String activeId) {
        AisysSettingsUi.renderSourceList(document, sources, activeId);
    }

    @Test
    void everySourceGetsARowCarryingItsOwnId() {
        Document document = page();
        List<LlmSource> sources = List.of(
                source("s1", "小泉捡垃圾中转", "custom", true, "deepseek-v4.1-flash"),
                source("s2", "本地 llama.cpp", "ollama", true, "qwen3:8b"),
                source("s3", "随想 gemini", "gemini", true));

        renderSources(document, sources, "s1");

        List<Element> rows = childrenWithClass(byId(document, AisysSettingsUi.SOURCES_ID), "source");
        assertEquals(3, rows.size(), "one row per source");
        // The ids are what the click handler resolves, so they have to be on the rows.
        assertEquals("s1", rows.get(0).getAttribute("data-id"));
        assertEquals("s2", rows.get(1).getAttribute("data-id"));
        assertEquals("s3", rows.get(2).getAttribute("data-id"));
        // The player's own names, not the template's.
        assertTrue(rows.get(0).getTextContent().contains("小泉捡垃圾中转"),
                rows.get(0).getTextContent());
        assertTrue(rows.get(1).getTextContent().contains("本地 llama.cpp"),
                rows.get(1).getTextContent());
    }

    @Test
    void theTypeOfASourceIsABadgeAndNotItsName() {
        // The reported problem: two sources of one type were indistinguishable because the type WAS
        // the name. The type still has to be visible - it says which wire dialect a source speaks -
        // so it is an attribute of the row.
        Document document = page();
        List<LlmSource> sources = List.of(
                source("s1", "小泉捡垃圾中转", "custom", true),
                source("s2", "备用中转", "custom", true));

        renderSources(document, sources, "s1");

        List<Element> rows = childrenWithClass(byId(document, AisysSettingsUi.SOURCES_ID), "source");
        assertEquals(2, rows.size());
        // Both are the same type and carry the same badge, yet are told apart by name.
        assertTrue(rows.get(0).getTextContent().contains("自定义"), rows.get(0).getTextContent());
        assertTrue(rows.get(1).getTextContent().contains("自定义"), rows.get(1).getTextContent());
        assertTrue(rows.get(0).getTextContent().contains("小泉捡垃圾中转"),
                rows.get(0).getTextContent());
        assertTrue(rows.get(1).getTextContent().contains("备用中转"),
                rows.get(1).getTextContent());
    }

    @Test
    void theEnableDotIsAControlOnTheRow() {
        Document document = page();
        List<LlmSource> sources = List.of(
                source("s1", "开着的", "custom", true),
                source("s2", "关掉的", "custom", false));

        renderSources(document, sources, "s1");

        List<Element> rows = childrenWithClass(byId(document, AisysSettingsUi.SOURCES_ID), "source");
        // The dot carries data-toggle, which is how the click is routed, and each names its own source.
        assertEquals("s1", rows.get(0).getAttribute("data-toggle") == null
                ? findAttr(rows.get(0), "data-toggle") : rows.get(0).getAttribute("data-toggle"));
        assertEquals("s2", findAttr(rows.get(1), "data-toggle"));
        // A disabled source is marked on the row, so the list says so without opening it.
        assertTrue(rows.get(1).getAttribute("class").contains("off"),
                rows.get(1).getAttribute("class"));
        assertTrue(!rows.get(0).getAttribute("class").contains("off"),
                rows.get(0).getAttribute("class"));
    }

    @Test
    void theActiveSourceIsMarkedOnTheRowNotInItsName() {
        // The name is the player's; state appended to it made the two indistinguishable.
        Document document = page();
        List<LlmSource> sources = List.of(
                source("s1", "当前用的", "custom", true),
                source("s2", "备用的", "custom", true));

        renderSources(document, sources, "s1");

        List<Element> rows = childrenWithClass(byId(document, AisysSettingsUi.SOURCES_ID), "source");
        assertTrue(rows.get(0).getAttribute("class").contains("active"),
                rows.get(0).getAttribute("class"));
        assertTrue(!rows.get(1).getAttribute("class").contains("active"),
                rows.get(1).getAttribute("class"));
    }

    @Test
    void selectedSourceIsDistinctFromTheActiveSource() {
        Document document = page();
        List<LlmSource> sources = List.of(
                source("active", "当前", "custom", true),
                source("editing", "正在编辑", "custom", true));

        AisysSettingsUi.renderSourceList(document, sources, "active", "editing");

        List<Element> rows = childrenWithClass(byId(document, AisysSettingsUi.SOURCES_ID), "source");
        assertTrue(rows.get(0).getAttribute("class").contains("active"));
        assertTrue(!rows.get(0).getAttribute("class").contains("selected"));
        assertTrue(rows.get(1).getAttribute("class").contains("selected"));
        assertTrue(!rows.get(1).getAttribute("class").contains("active"),
                "editing a standby source must not imply activation");
    }

    @Test
    void theWholeModelRowIsAClickTargetNotJustTheDot() {
        // Reported: a model could only be selected by clicking the small circle, even though the row
        // looked clickable. Only the dot carried data-pick, so a click on the name did nothing.
        Document document = page();
        LlmSource source = source("s1", "中转", "custom", true, "first", "second");

        AisysSettingsUi.renderModels(document, source);

        List<Element> rows = childrenWithClass(byId(document, AisysSettingsUi.MODELS_ID), "model");
        assertEquals("first", rows.get(0).getAttribute("data-pick"),
                "the row itself must name the model it selects");
        assertEquals("second", rows.get(1).getAttribute("data-pick"));
        // The dot stays as the mark, and the delete control keeps its own separate attribute so the
        // handler can tell the two apart.
        assertNotNull(findChildWithAttr(rows.get(0), "data-pick"), "the mark is still there");
        assertEquals("first", findAttr(rows.get(0), "data-remove"));
    }

    /** The first descendant carrying the attribute, or null. */
    private static Element findChildWithAttr(Element element, String attr) {
        String own = element.getAttribute(attr);
        if (own != null && !own.isBlank()) return element;
        for (Element child : element.getChildren()) {
            Element found = findChildWithAttr(child, attr);
            if (found != null) return found;
        }
        return null;
    }

    @Test
    void everyKeptModelGetsARow() {
        // The point of the change: the whole set visible at once, instead of one dropdown entry.
        Document document = page();
        LlmSource source = source("s1", "中转", "custom", true,
                "deepseek-v4.1-flash", "gemini-3.8-flash-high", "my/alias");
        source.addModel("hand-added");

        AisysSettingsUi.renderModels(document, source);

        List<Element> rows = childrenWithClass(byId(document, AisysSettingsUi.MODELS_ID), "model");
        assertEquals(4, rows.size(), "every kept model, including the hand-added one");
        assertEquals("deepseek-v4.1-flash", findAttr(rows.get(0), "data-pick"));
        assertEquals("hand-added", findAttr(rows.get(3), "data-pick"));
    }

    @Test
    void theSelectedModelIsMarkedAndTheOthersAreNot() {
        Document document = page();
        LlmSource source = source("s1", "中转", "custom", true, "first", "second");
        source.currentModel = "second";

        AisysSettingsUi.renderModels(document, source);

        List<Element> rows = childrenWithClass(byId(document, AisysSettingsUi.MODELS_ID), "model");
        assertTrue(!rows.get(0).getAttribute("class").contains("current"));
        assertTrue(rows.get(1).getAttribute("class").contains("current"),
                rows.get(1).getAttribute("class"));
    }

    @Test
    void eachModelRowCarriesItsOwnRemoveControl() {
        Document document = page();
        LlmSource source = source("s1", "中转", "custom", true, "a", "b");

        AisysSettingsUi.renderModels(document, source);

        List<Element> rows = childrenWithClass(byId(document, AisysSettingsUi.MODELS_ID), "model");
        assertEquals("a", findAttr(rows.get(0), "data-remove"));
        assertEquals("b", findAttr(rows.get(1), "data-remove"));
    }

    @Test
    void aHandAddedModelIsMarkedAsSuch() {
        // The one thing about a row a player cannot infer: whether the endpoint knows about it. A
        // fetched model is plain, a hand-added one is labelled.
        Document document = page();
        LlmSource source = new LlmSource("s1", "中转", "custom", ChatProtocol.OPENAI_CHAT, "http://x/v1");
        ModelInfo fetched = new ModelInfo("from-endpoint");
        source.cachedModels.add(fetched);
        source.mergeFetched(List.of(fetched));
        source.addModel("by-hand");

        AisysSettingsUi.renderModels(document, source);

        List<Element> rows = childrenWithClass(byId(document, AisysSettingsUi.MODELS_ID), "model");
        assertEquals(2, rows.size());
        // The fetched row has the pick and delete controls but no manual mark.
        assertTrue(childrenWithClass(rows.get(0), "mc-note").isEmpty(),
                "a fetched model must not be marked manual: " + rows.get(0).getTextContent());
        assertTrue(!childrenWithClass(rows.get(1), "mc-note").isEmpty(),
                "a hand-added model must be marked: " + rows.get(1).getTextContent());
    }

    @Test
    void anEmptyListSaysSoRatherThanRenderingNothing() {
        Document document = page();
        LlmSource source = new LlmSource("s1", "中转", "custom", ChatProtocol.OPENAI_CHAT, "http://x/v1");

        AisysSettingsUi.renderModels(document, source);

        Element list = byId(document, AisysSettingsUi.MODELS_ID);
        assertTrue(childrenWithClass(list, "model").isEmpty(), "no model rows");
        assertTrue(!childrenWithClass(list, "model-empty").isEmpty(),
                "an empty list must explain itself: " + list.getTextContent());
    }

    @Test
    void theToolFilterNeverHidesTheModelInUse() {
        // A source whose selection vanished from under it would go on using a model the page appeared
        // not to have, which reads as a bug in the model rather than in the filter.
        Document document = page();
        LlmSource source = source("s1", "中转", "custom", true, "no-tools", "with-tools");
        source.findModel("no-tools").supportsTools = Boolean.FALSE;
        source.findModel("with-tools").supportsTools = Boolean.TRUE;
        source.currentModel = "no-tools";

        AisysSettingsUi.renderModels(document, source, true);

        List<Element> rows = childrenWithClass(byId(document, AisysSettingsUi.MODELS_ID), "model");
        assertEquals(2, rows.size(), "the filtered-out model is the selected one, so it stays");
    }

    @Test
    void theToolFilterHidesUnsupportedModelsOtherwise() {
        Document document = page();
        LlmSource source = source("s1", "中转", "custom", true, "no-tools", "with-tools");
        source.findModel("no-tools").supportsTools = Boolean.FALSE;
        source.findModel("with-tools").supportsTools = Boolean.TRUE;
        source.currentModel = "with-tools";

        AisysSettingsUi.renderModels(document, source, true);

        List<Element> rows = childrenWithClass(byId(document, AisysSettingsUi.MODELS_ID), "model");
        assertEquals(1, rows.size());
        assertEquals("with-tools", findAttr(rows.get(0), "data-pick"));
    }

    @Test
    void perModelEditorsExpandIndependentlyAndKeepTheCurrentDefault() {
        Document document = page();
        LlmSource source = source("s1", "中转", "custom", true, "first", "second");
        source.currentModel = "second";

        AisysSettingsUi.renderModels(document, source, false, "first");

        Element list = byId(document, AisysSettingsUi.MODELS_ID);
        List<Element> rows = childrenWithClass(list, "model");
        assertEquals("second", source.currentModel, "opening an editor must not select its model");
        Element firstEditor = list.getChildren().get(1);
        Element secondEditor = list.getChildren().get(3);
        assertTrue("model-editor".equals(firstEditor.getAttribute("class")));
        assertFalse("none".equals(firstEditor.getInlineStylePropertyValue("display")), "the requested model expands");
        assertEquals("none", secondEditor.getInlineStylePropertyValue("display"), "the other stays collapsed");
        Element context = findChildWithAttr(firstEditor, "data-model-context");
        Element maxTokens = findChildWithAttr(firstEditor, "data-model-maxTokens");
        assertNotNull(context);
        assertNotNull(maxTokens);
        context.setValue("120000");
        maxTokens.setValue("4096");

        AisysSettingsUi.applyModelEditors(document, source);

        assertEquals(120000, source.findModel("first").contextLength);
        assertTrue(source.findModel("first").contextManual);
        assertEquals(4096, source.findModel("first").maxTokens);
        assertTrue(source.findModel("first").maxTokensManual);
        assertEquals("second", source.currentModel, "editing metadata must preserve the active model");
    }

    /** The first descendant (or self) carrying the attribute, or null. */
    private static String findAttr(Element element, String attr) {
        String own = element.getAttribute(attr);
        if (own != null && !own.isBlank()) return own;
        for (Element child : element.getChildren()) {
            String found = findAttr(child, attr);
            if (found != null) return found;
        }
        return null;
    }
}