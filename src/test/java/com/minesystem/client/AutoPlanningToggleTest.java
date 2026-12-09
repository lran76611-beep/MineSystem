package com.minesystem.client;

import com.minesystem.client.ui.AisysGoalsUi;
import com.minesystem.client.ui.AisysPageTheme;
import com.minesystem.client.ui.AisysQuestUi;
import com.minesystem.client.ui.AutoPlanningUi;
import com.minesystem.goals.PackRouteStore;
import com.minesystem.goals.PackRouteTool;
import com.minesystem.state.CompanionState;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import com.sighs.apricityui.layout.Size;
import com.sighs.apricityui.parser.CSS;
import com.sighs.apricityui.parser.HTML;
import net.minecraft.network.chat.Component;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class AutoPlanningToggleTest {

    @TempDir
    Path root;

    @AfterEach
    void clearViewport() {
        Size.clearViewportOverride();
        System.clearProperty("aui.test.viewport.width");
        System.clearProperty("aui.test.viewport.height");
    }

    private static void layout(Document document) {
        document.flushPendingStyleUpdates();
        Document.runWithContext(document, () -> {
            document.commitRenderState();
            com.minesystem.client.ui.AuiDom.commitLayout(document);
        });
    }

    private static Document openPage(String name, int width, int height) throws Exception {
        Size.clearViewportOverride();
        System.setProperty("aui.test.viewport.width", Integer.toString(width));
        System.setProperty("aui.test.viewport.height", Integer.toString(height));
        Size.setViewportOverride(width, height);
        Path base = Path.of("src/main/resources/assets/apricityui/apricity");
        String html = Files.readString(base.resolve("screens/" + name + ".html"), StandardCharsets.UTF_8);
        String path = "test/autoplan-" + name + "-" + width + "-" + height + ".html";
        HTML.putTemple(path, html);
        Document document = new Document(path, false);
        document.applyViewport(false);
        HTML.DocumentRoot parsed;
        try (var context = Document.withContext(document)) {
            parsed = HTML.create(document, path);
        }
        assertNotNull(parsed, "real AUI page parser");
        document.documentElement = parsed.documentElement();
        document.head = parsed.head();
        document.body = parsed.body();
        document.body.setInlineStyleProperty("width", width + "px");
        document.body.setInlineStyleProperty("height", height + "px");
        String css = "";
        var links = java.util.regex.Pattern.compile("href=\"/aisys/([^\"]+)\"").matcher(html);
        String tokens = Files.readString(base.resolve("aisys/tokens.css"), StandardCharsets.UTF_8);
        while (links.find()) {
            css += Files.readString(base.resolve("aisys/" + links.group(1)), StandardCharsets.UTF_8)
                    .replace("@import \"tokens.css\";", tokens);
        }
        CSS.readCSS(css, document.CSSCache, "test://autoplan.css", new Size(width, height));
        document.rebuildSelectorIndex();
        document.documentElement.invalidateStyle();
        document.body.invalidateStyle();
        AisysPageTheme.apply(document, true);
        layout(document);
        return document;
    }

    @Test
    void readStatusIsPureAndNeverCreatesOrRepairsRouteFiles() throws Exception {
        CompanionState state = CompanionState.load(root.resolve("fresh-slot").toFile());
        Path routeFile = state.worldDir().toPath().resolve("pack-route.json");
        assertFalse(Files.exists(routeFile));

        assertEquals(AutoPlanningUi.Status.ENABLED, AutoPlanningUi.readStatus(state));
        assertFalse(Files.exists(routeFile), "readStatus must not create pack-route.json on fresh slot");

        Files.createDirectories(routeFile.getParent());
        Files.writeString(routeFile, "{broken-json", StandardCharsets.UTF_8);
        byte[] corruptBytes = Files.readAllBytes(routeFile);

        assertEquals(AutoPlanningUi.Status.UNAVAILABLE, AutoPlanningUi.readStatus(state));
        assertArrayEquals(corruptBytes, Files.readAllBytes(routeFile), "readStatus must not repair or overwrite corrupt pack-route.json");
        assertEquals(AutoPlanningUi.Status.UNAVAILABLE, AutoPlanningUi.readStatus(null));
    }

    @Test
    void toggleAndSetEnabledFlipPausedFlagAndPreserveSavedRoute() throws Exception {
        CompanionState state = CompanionState.load(root.resolve("toggle-slot").toFile());
        Path routeFile = state.worldDir().toPath().resolve("pack-route.json");

        // Fresh slot with empty summary -> toggle pauses and persists paused=true
        assertEquals(AutoPlanningUi.Status.PAUSED, AutoPlanningUi.toggle(state));
        assertTrue(Files.exists(routeFile));
        PackRouteStore.Snapshot pausedSnap = PackRouteTool.store(state).snapshot();
        assertTrue(pausedSnap.paused());
        assertEquals("", pausedSnap.summary());
        assertEquals("", pausedSnap.fingerprint());

        // Toggle back -> resumes
        assertEquals(AutoPlanningUi.Status.ENABLED, AutoPlanningUi.toggle(state));
        assertFalse(PackRouteTool.store(state).snapshot().paused());

        // Saved route summary & fingerprint are preserved across pause/resume
        PackRouteStore store = PackRouteTool.store(state);
        String rev = store.snapshot().revision();
        assertTrue(store.update(rev, "Saved summary text", "fp-123", false));

        assertTrue(AutoPlanningUi.setEnabled(state, false));
        PackRouteStore.Snapshot afterPause = store.snapshot();
        assertTrue(afterPause.paused());
        assertEquals("Saved summary text", afterPause.summary());
        assertEquals("fp-123", afterPause.fingerprint());

        assertTrue(AutoPlanningUi.setEnabled(state, true));
        PackRouteStore.Snapshot afterResume = store.snapshot();
        assertFalse(afterResume.paused());
        assertEquals("Saved summary text", afterResume.summary());
        assertEquals("fp-123", afterResume.fingerprint());
    }

    @Test
    void goalsAndQuestsDomRenderToggleAndRespect360pxRouteGeometry() throws Exception {
        for (int width : List.of(360, 640, 1000)) {
            Document goals = openPage("goals", width, 540);
            try (var ignored = Document.withContext(goals)) {
                Element toggle = AisysGoalsUi.byId(goals, AisysGoalsUi.AUTO_PLAN_TOGGLE_ID);
                assertNotNull(toggle, "goals.html must have #autoPlanToggle");

                AutoPlanningUi.paintButton(toggle, AutoPlanningUi.Status.ENABLED);
                assertEquals(Component.translatable("minesystem.autoplan.toggle.on").getString(), toggle.getTextContent());
                assertTrue(toggle.getClassList().contains("primary"));
                assertEquals("true", toggle.getAttribute("aria-pressed"));
                assertEquals(Component.translatable("minesystem.autoplan.tip.on").getString(), toggle.getAttribute("title"));

                AutoPlanningUi.paintButton(toggle, AutoPlanningUi.Status.PAUSED);
                assertEquals(Component.translatable("minesystem.autoplan.toggle.off").getString(), toggle.getTextContent());
                assertFalse(toggle.getClassList().contains("primary"));
                assertEquals("false", toggle.getAttribute("aria-pressed"));
                assertEquals(Component.translatable("minesystem.autoplan.tip.off").getString(), toggle.getAttribute("title"));

                AisysGoalsUi.showPackRoute(goals, true);
                layout(goals);
                assertTrue(toggle.getBoundingClientRect().height < 0.01,
                        "showPackRoute(true) must hide #autoPlanToggle at width " + width);

                AisysGoalsUi.showPackRoute(goals, false);
                layout(goals);
                assertTrue(toggle.getBoundingClientRect().height > 0.01,
                        "showPackRoute(false) must show #autoPlanToggle at width " + width);
            } finally {
                goals.disposeLifecycle();
            }
        }

        Document quests = openPage("quests", 640, 540);
        try (var ignored = Document.withContext(quests)) {
            Element toggle = AisysQuestUi.byId(quests, AisysQuestUi.AUTO_PLAN_TOGGLE_ID);
            assertNotNull(toggle, "quests.html must have #autoPlanToggle");
            AutoPlanningUi.paintButton(toggle, AutoPlanningUi.Status.UNAVAILABLE);
            assertEquals(Component.translatable("minesystem.autoplan.toggle.unavailable").getString(), toggle.getTextContent());
            assertTrue(toggle.hasAttribute("disabled"));
        } finally {
            quests.disposeLifecycle();
        }
    }

    @Test
    void firstLinkDraftDefaultsAndCopiesAutoPlanAndLangKeysExist() throws Exception {
        AisysFirstLinkScreen.Draft from = new AisysFirstLinkScreen.Draft();
        assertTrue(from.autoPlan, "Draft.autoPlan must default to true");
        from.autoPlan = false;

        AisysFirstLinkScreen.Draft to = new AisysFirstLinkScreen.Draft();
        AisysFirstLinkScreen.copy(from, to);
        assertFalse(to.autoPlan, "Draft.copy must copy autoPlan");

        Path langDir = Path.of("src/main/resources/assets/minesystem/lang");
        List<String> keys = List.of(
                "minesystem.autoplan.toggle.on",
                "minesystem.autoplan.toggle.off",
                "minesystem.autoplan.toggle.unavailable",
                "minesystem.autoplan.tip.on",
                "minesystem.autoplan.tip.off",
                "minesystem.autoplan.tip.unavailable",
                "minesystem.autoplan.status.enabled",
                "minesystem.autoplan.status.paused",
                "minesystem.autoplan.status.failed",
                "minesystem.firstlink.save.autoPlan",
                "minesystem.firstlink.save.autoPlan.on",
                "minesystem.firstlink.save.autoPlan.onBadge",
                "minesystem.firstlink.save.autoPlan.onLead",
                "minesystem.firstlink.save.autoPlan.off",
                "minesystem.firstlink.save.autoPlan.offBadge",
                "minesystem.firstlink.save.autoPlan.offLead",
                "minesystem.firstlink.save.autoPlanHint",
                "minesystem.firstlink.confirm.warnOff",
                "minesystem.firstlink.fact.autoPlan"
        );
        for (String file : List.of("zh_cn.json", "en_us.json")) {
            JsonObject lang = JsonParser.parseString(Files.readString(langDir.resolve(file), StandardCharsets.UTF_8)).getAsJsonObject();
            for (String key : keys) {
                assertTrue(lang.has(key) && !lang.get(key).getAsString().isBlank(), file + " missing " + key);
            }
        }
    }
}
