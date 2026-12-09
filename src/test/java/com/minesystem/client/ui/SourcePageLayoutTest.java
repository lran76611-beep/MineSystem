package com.minesystem.client.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.minesystem.llm.ChatProtocol;
import com.minesystem.llm.LlmSource;
import com.sighs.apricityui.element.Body;
import com.sighs.apricityui.element.Head;
import com.sighs.apricityui.element.Html;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import com.sighs.apricityui.layout.Size;
import com.sighs.apricityui.parser.CSS;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

/**
 * The management page still lays out, with its new lists populated.
 *
 * <p>Written because this page's own header records that re-deriving its flex chain once made AUI
 * loop forever on open, and this change added elements to that chain - a list of models inside the
 * detail column, plus section headings and the add-a-model row.
 *
 * <p>The layout runs on its own thread with a time limit, because that is what the failure mode
 * actually is: a hang, not an assertion. A loop would otherwise wedge the whole test run instead of
 * failing one test.
 */
class SourcePageLayoutTest {

    private static final String PAGE = "assets/apricityui/apricity/screens/settings.html";
    private static final String TOKENS = "assets/apricityui/apricity/aisys/tokens.css";
    private static final String UI = "assets/apricityui/apricity/aisys/ui.css";

    private static String resource(String path) throws Exception {
        try (java.io.InputStream in = SourcePageLayoutTest.class.getClassLoader().getResourceAsStream(path)) {
            if (in == null) throw new IllegalStateException("missing shipped resource: " + path);
            return new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        }
    }

    private static String styleBlock(String html) {
        int open = html.indexOf("<style>");
        int close = html.indexOf("</style>");
        return open < 0 || close < 0 ? "" : html.substring(open + "<style>".length(), close);
    }

    /** The page with its own markup, stylesheets and a populated pair of lists. */
    private static Document page(int sourceCount, int modelCount) throws Exception {
        Document document = new Document("test://settings", false);
        document.documentElement = new Html(document);
        document.head = new Head(document);
        document.body = new Body(document);
        document.documentElement.appendChild(document.head);
        document.documentElement.appendChild(document.body);

        Map<String, Map<String, CSS.Declaration>> cache = new LinkedHashMap<>();
        String html = resource(PAGE);
        CSS.readCSS(resource(TOKENS), cache, "test://tokens.css");
        CSS.readCSS(resource(UI), cache, "test://ui.css");
        CSS.readCSS(styleBlock(html), cache, "test://settings.css");
        document.CSSCache.putAll(cache);
        document.rebuildSelectorIndex();

        // The real containers, since the geometry under test is the chain around them.
        Element body = new Element(document, "div");
        body.setAttribute("class", "body");
        Element side = new Element(document, "div");
        side.setAttribute("class", "side");
        Element sources = new Element(document, "div");
        sources.setAttribute("class", "sources");
        sources.setAttribute("id", AisysSettingsUi.SOURCES_ID);
        Element detail = new Element(document, "div");
        detail.setAttribute("class", "detail");
        Element models = new Element(document, "div");
        models.setAttribute("class", "models");
        models.setAttribute("id", AisysSettingsUi.MODELS_ID);

        document.body.appendChild(body);
        body.appendChild(side);
        body.appendChild(detail);
        side.appendChild(sources);
        detail.appendChild(models);
        Size.setViewportOverride(512, 288);

        List<LlmSource> all = new ArrayList<>();
        for (int i = 0; i < sourceCount; i++) {
            all.add(new LlmSource("s" + i, "来源 " + i, "custom", ChatProtocol.OPENAI_CHAT, "http://x/v1"));
        }
        AisysSettingsUi.renderSourceList(document, all, "s0");

        LlmSource source = new LlmSource("s1", "中转", "custom", ChatProtocol.OPENAI_CHAT, "http://x/v1");
        for (int i = 0; i < modelCount; i++) source.addModel("model-" + i);
        source.currentModel = "model-0";
        AisysSettingsUi.renderModels(document, source);
        return document;
    }

    private static List<Element> modelRows(Element models) {
        return models.getChildren().stream().filter(e -> java.util.Arrays.asList(
                String.valueOf(e.getAttribute("class")).split("\\s+")).contains("model")).toList();
    }

    /** Runs the layout on a worker thread, so a loop fails instead of hanging the run. */
    private static <T> T withTimeout(java.util.concurrent.Callable<T> work, long millis) throws Exception {
        AtomicReference<T> out = new AtomicReference<>();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread thread = new Thread(() -> {
            try {
                out.set(work.call());
            } catch (Throwable t) {
                failure.set(t);
            }
        }, "test-layout");
        thread.setDaemon(true);
        thread.start();
        thread.join(millis);
        if (thread.isAlive()) {
            throw new AssertionError("layout did not finish in " + millis
                    + "ms - the flex chain is looping, which is the failure this page's header warns about");
        }
        if (failure.get() != null) throw new AssertionError("layout threw", failure.get());
        return out.get();
    }

    @Test
    void thePageLaysOutWithBothListsPopulated() throws Exception {
        // Sized like the reported screenshot's list: several sources, a few models. The empty and
        // one-element cases are covered by the render test; this one is about geometry.
        Document document = page(6, 3);

        var geometry = withTimeout(() -> {
            Element sources = document.getElementById(AisysSettingsUi.SOURCES_ID);
            Element models = document.getElementById(AisysSettingsUi.MODELS_ID);
            return new double[]{
                    sources.getBoundingClientRect().width,
                    sources.getBoundingClientRect().height,
                    models.getBoundingClientRect().width,
                    models.getBoundingClientRect().height,
                    sources.getChildren().size(),
                    modelRows(models).size(),
            };
        }, 8000);

        System.out.println("[minesystem] sources " + geometry[0] + "x" + geometry[1]
                + " | models " + geometry[2] + "x" + geometry[3]
                + " | rows " + geometry[4] + "/" + geometry[5]);

        assertEquals(6, (int) geometry[4], "every source row was built");
        assertEquals(3, (int) geometry[5], "every model row was built");
        assertTrue(geometry[0] > 0 && geometry[1] > 0,
                "the source column must have a box to draw in: " + geometry[0] + "x" + geometry[1]);
        assertTrue(geometry[2] > 0 && geometry[3] > 0,
                "the model list must have a box to draw in: " + geometry[2] + "x" + geometry[3]);
    }

    @Test
    void aLongModelListStaysInsideItsColumn() throws Exception {
        // A fetch can return dozens of ids, which is the case the list exists for. The column scrolls
        // (overflow-y on .detail), so what matters is that the rows are laid out inside it rather
        // than beside or outside it - an element laid out outside its parent is clipped by it, which
        // looks identical to not existing.
        Document document = page(3, 40);

        var geometry = withTimeout(() -> {
            Element models = document.getElementById(AisysSettingsUi.MODELS_ID);
            List<Element> rows = modelRows(models);
            Element first = rows.get(0);
            Element last = rows.get(rows.size() - 1);
            return new double[]{
                    models.getBoundingClientRect().x,
                    models.getBoundingClientRect().right,
                    first.getBoundingClientRect().x,
                    first.getBoundingClientRect().width,
                    last.getBoundingClientRect().x,
                    rows.size(),
            };
        }, 8000);

        System.out.println("[minesystem] models x " + geometry[0] + ".." + geometry[1]
                + " | first row x " + geometry[2] + " w " + geometry[3]
                + " | last row x " + geometry[4] + " | rows " + (int) geometry[5]);

        assertEquals(40, (int) geometry[5], "all forty rows must be built, not capped");
        assertTrue(geometry[2] >= geometry[0] - 1,
                "a row must not start left of its list: row x=" + geometry[2] + " list x=" + geometry[0]);
        assertNotNull(document.getElementById(AisysSettingsUi.MODELS_ID));
    }
}