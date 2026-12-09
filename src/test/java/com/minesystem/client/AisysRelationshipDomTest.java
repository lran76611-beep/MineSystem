package com.minesystem.client;

import com.minesystem.affinity.Affinity;
import com.minesystem.client.ui.AisysAffinityUi;
import com.minesystem.client.ui.AisysPersonaUi;
import com.minesystem.client.ui.AisysStoryUi;
import com.minesystem.persona.Persona;
import com.minesystem.state.CompanionState;
import com.sighs.apricityui.element.Canvas;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import com.sighs.apricityui.parser.HTML;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The shared page's tabs, raw impression history and locked/unlocked reader projection. */
class AisysRelationshipDomTest {
    private static final Path ASSETS = Path.of("src/main/resources/assets/apricityui/apricity");
    private net.minecraft.locale.Language previousLanguage;

    @BeforeEach
    void translations() throws Exception {
        previousLanguage = net.minecraft.locale.Language.getInstance();
        var translations = com.google.gson.JsonParser.parseString(Files.readString(
                Path.of("src/main/resources/assets/minesystem/lang/en_us.json"))).getAsJsonObject();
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

    @AfterEach
    void restoreCanvasFactory() {
        Element.register("CANVAS", Element::new);
        if (previousLanguage != null) net.minecraft.locale.Language.inject(previousLanguage);
    }

    private static Document page() throws Exception {
        return page("affinity");
    }

    private static Document page(String name) throws Exception {
        Element.register("CANVAS", (document, tag) -> new Canvas(document));
        String path = "test/opus-relationship.html";
        String html = Files.readString(ASSETS.resolve("screens/" + name + ".html"));
        HTML.putTemple(path, html);
        Document document = new Document("test://opus-relationship", false);
        HTML.DocumentRoot parsed;
        try (var context = Document.withContext(document)) {
            parsed = HTML.create(document, path);
        }
        assertNotNull(parsed, "the combined relationship page must parse through ApricityUI");
        document.documentElement = parsed.documentElement();
        document.head = parsed.head();
        document.body = parsed.body();
        return document;
    }

    private static Persona builtIn() throws Exception {
        return new com.google.gson.Gson().fromJson(Files.readString(Path.of(
                "src/main/resources/assets/minesystem/personas/observer/persona.json")), Persona.class);
    }


    @Test
    void tabSwitchUpdatesPanelsAndAriaSelection(@TempDir Path root) throws Exception {
        Document document = page();
        Element impression = document.getElementById("impressionPanel");
        Element story = document.getElementById("storyPanel");
        assertFalse(impression.hasAttribute("hidden"));
        assertTrue(story.hasAttribute("hidden"));

        AisysAffinityUi.setTab(document, true);
        assertTrue(impression.hasAttribute("hidden"));
        assertFalse(story.hasAttribute("hidden"));
        assertTrue("true".equals(document.getElementById("tabStory").getAttribute("aria-selected")));
        assertTrue("false".equals(document.getElementById("tabImpression").getAttribute("aria-selected")));
        AisysAffinityUi.setTab(document, false);
        assertFalse(impression.hasAttribute("hidden"));
        assertTrue(story.hasAttribute("hidden"));
    }

    @Test
    void impressionUsesRawValuesAndRecentStoredEvidenceWhileReaderWithholdsLockedText(@TempDir Path root)
            throws Exception {
        Persona persona = builtIn();
        CompanionState state = CompanionState.load(root.toFile());
        state.setPersonaId(persona.id);
        state.affinity().set(Affinity.CLOSENESS, 27);
        state.affinity().set(Affinity.FAMILIARITY, 10);
        state.affinityLog().record(Affinity.TRUST, 2, "first saved reason", "gameplay", "event-1", 0, 2);
        state.affinityLog().record(Affinity.CLOSENESS, -1, "second saved reason", "gameplay", "event-2", 27, 26);
        assertTrue(state.storyProgress().refresh(persona, state.affinity()));

        Document document = page();
        AisysAffinityUi.render(document, state, persona);
        String rows = document.getElementById("rows").getTextContent();
        String history = document.getElementById("history").getTextContent();
        assertTrue(rows.contains("27"), "the raw affinity value is shown");
        assertTrue(history.contains("first saved reason"));
        assertTrue(history.contains("second saved reason"));
        assertTrue(history.indexOf("first saved reason") < history.indexOf("second saved reason"),
                "recent evidence stays in AffinityLog.recent order");

        assertFalse(AisysStoryUi.canMarkRead(state, "unnamed", persona), "locked chapters cannot be manually marked read");
        AisysStoryUi.render(document, state, "unnamed", persona);
        String lockedReader = document.getElementById("readerPage").getTextContent();
        Persona.Chapter locked = persona.backstory.chapters.stream()
                .filter(chapter -> "unnamed".equals(chapter.id)).findFirst().orElseThrow();
        assertTrue(lockedReader.contains(locked.title), "the reader explains the locked chapter");
        assertFalse(lockedReader.contains(locked.text), "locked prose never reaches the reader DOM");
        assertFalse(document.getElementById("storyPanel").getTextContent().contains(locked.text),
                "locked prose must never be inserted anywhere in the story tab DOM");
        assertFalse(document.getElementById("storyPanel").getTextContent().contains(persona.realName),
                "private real names never reach any story tab node");

        assertTrue(AisysStoryUi.canMarkRead(state, "paper", persona));
        AisysStoryUi.render(document, state, "paper", persona);
        Persona.Chapter paper = persona.backstory.chapters.stream()
                .filter(chapter -> "paper".equals(chapter.id)).findFirst().orElseThrow();
        assertTrue(document.getElementById("reader").getTextContent().contains("似乎想起了什么，还没和你说。"));
        assertFalse(document.getElementById("reader").getTextContent().contains(paper.text));
        assertFalse(document.getElementById("reader").getTextContent().contains(paper.recollection));
        Element read = document.getElementById("markRead");
        assertFalse(read.hasAttribute("disabled"), "an unlocked unread chapter offers the manual receipt action");
        assertTrue(state.recordReadChapter(persona.id, "paper"));
        AisysStoryUi.render(document, state, "paper", persona);
        assertTrue(read.hasAttribute("disabled"), "a stored receipt is not offered again");
        assertFalse(state.storyProgress().isPresented(persona.id, "paper"), "manual read is not presentation");
        assertFalse(document.getElementById("reader").getTextContent().contains(paper.recollection));
        assertTrue(document.getElementById("chapters").getTextContent().contains(
                        net.minecraft.network.chat.Component.translatable("minesystem.story.status.read").getString()),
                "the selected chapter's stored receipt is displayed");
    }

    @Test
    void everyPublicProjectionWithholdsBothPrivateSpellingsAndLockedProse(@TempDir Path root) throws Exception {
        Persona persona = builtIn();
        persona.codename = "Public companion";
        persona.realName = "Secret.Name";
        persona.realNameKana = "シークレット";
        persona.speechExamples = new String[]{"[e:smile] Safe example Secret.Name / シークレット"};
        persona.backstory.summary = "Safe summary Secret.Name / シークレット";
        Persona.Chapter open = new Persona.Chapter();
        open.id = "open"; open.title = "Open シークレット";
        open.text = "Safe body Secret.Name / シークレット";
        open.recollection = "Safe recollection Secret.Name / シークレット";
        Persona.Chapter locked = new Persona.Chapter();
        locked.id = "locked"; locked.title = "Locked Secret.Name / シークレット";
        locked.text = "LOCKED_BODY_SENTINEL";
        locked.requires.put(Affinity.CLOSENESS, 100);
        persona.backstory.chapters = java.util.List.of(open, locked);
        CompanionState state = CompanionState.load(root.toFile());
        state.setPersonaId(persona.id);
        state.storyProgress().refresh(persona, state.affinity());
        state.affinityLog().record(Affinity.TRUST, 1,
                "Safe reason Secret.Name / シークレット", "gameplay", "private-test", 0, 1);
        String before = state.storyProgress().toJson();

        Document document = page();
        try {
            AisysAffinityUi.render(document, state, persona);
            assertTrue(document.getElementById("history").getTextContent().contains("Safe reason"));
            AisysStoryUi.render(document, state, open.id, persona);
            assertTrue(document.getElementById("reader").getTextContent().contains("似乎想起了什么，还没和你说。"));
            assertFalse(document.getElementById("reader").getTextContent().contains(open.text));
            assertFalse(document.getElementById("reader").getTextContent().contains(open.recollection));
            assertNoPrivateText(document, persona);
            AisysStoryUi.render(document, state, locked.id, persona);
            assertNoPrivateText(document, persona);
            assertFalse(document.body.getTextContent().contains(locked.text));
            assertTrue(document.getElementById("markRead").hasAttribute("disabled"));
            assertEquals(before, state.storyProgress().toJson(), "viewing does not unlock, present or mark read");

            Persona wrongOwner = persona.copy(); wrongOwner.id = "other-persona";
            AisysAffinityUi.render(document, state, wrongOwner);
            AisysStoryUi.render(document, state, open.id, wrongOwner);
            assertEquals("", document.getElementById("history").getTextContent());
            assertEquals("", document.getElementById("reader").getTextContent());
        } finally { document.disposeLifecycle(); }

        Document chooser = page("personas");
        try {
            AisysPersonaUi.render(chooser, java.util.List.of(persona), persona.id);
            String text = chooser.getElementById("cards").getTextContent();
            assertTrue(text.contains("Public companion"));
            assertTrue(chooser.getElementById("voice").getTextContent().contains("Safe example"));
            assertFalse(chooser.body.getTextContent().contains("[e:smile]"));
            assertNoPrivateText(chooser, persona);
            assertEquals("[e:smile] Safe example Secret.Name / シークレット", persona.speechExamples[0]);
        } finally { chooser.disposeLifecycle(); }
    }

    @Test
    void screenActionsKeepOwnerAndHiddenTabGuardsAtDispatchTime() throws Exception {
        Path source = Path.of("src/main/java/com/minesystem/client");
        String saves = Files.readString(source.resolve("AisysSavesScreen.java"));
        assertTrue(saves.contains("PersonaRegistry.all().get(personaId)"));
        assertFalse(saves.contains("PersonaRegistry.get(personaId)"), "unknown owners cannot resolve a fallback persona");
        assertTrue(saves.contains("setPersonaNote(document, PublicPersonaText.name(persona))"));
        String relationship = Files.readString(source.resolve("AisysAffinityScreen.java"));
        int read = relationship.indexOf("markRead.addEventListener");
        int write = relationship.indexOf("renderedState.recordReadChapter", read);
        assertTrue(read > 0 && write > read);
        String guard = relationship.substring(read, write);
        assertTrue(guard.contains("!\"story\".equals(tab)"), "a hidden story tab cannot record a receipt");
        assertTrue(guard.contains("inspectDir != null"), "read-only inspection cannot record receipts");
        assertTrue(guard.contains("!isCurrentBoundState(context)"));
        assertTrue(guard.contains("!AisysStoryUi.canMarkRead(renderedState, selectedChapterId)"));
    }

    @Test
    void impressionFollowsTheReferenceLayoutWithRealValues(@TempDir Path root) throws Exception {
        Persona persona = builtIn();
        CompanionState state = CompanionState.load(root.toFile());
        state.setPersonaId(persona.id);
        state.affinity().set(Affinity.FAMILIARITY, 14);
        state.affinity().set(Affinity.CURIOSITY, 26);
        state.affinity().set(Affinity.TRUST, -25);
        state.affinityLog().record(Affinity.TRUST, -3, "went to the swamp at night", "gameplay", "event-a", 0, -3);
        state.storyProgress().refresh(persona, state.affinity());

        Document document = page();
        try {
            AisysAffinityUi.render(document, state, persona);
            var rows = document.getElementById("rows").querySelectorAll(".dimension");
            assertEquals(Affinity.DIMENSIONS.length, rows.size(), "one row per dimension");
            for (Element row : rows) {
                assertNotNull(row.querySelector(".scale .scale-pt"), "each dimension has its star on the scale");
                assertFalse(row.querySelector(".dim-desc").getTextContent().isBlank(), "each dimension says what it measures");
            }
            Element trust = rows.stream().filter(row -> Affinity.TRUST.equals(row.getAttribute("data-dimension")))
                    .findFirst().orElseThrow();
            assertTrue(trust.querySelector(".dim-value").getTextContent().contains("0"));

            assertEquals(Affinity.DIMENSIONS.length, document.getElementById("chartLabels").querySelectorAll(".chart-label").size());
            Canvas chart = (Canvas) document.getElementById(AisysAffinityUi.CHART_ID);
            assertFalse(chart.getAttribute("data-values").contains("-25"), "the chart receives the floored effective values");
            int painted = 0;
            for (int y = 0; y < chart.getHeight(); y += 7)
                for (int x = 0; x < chart.getWidth(); x += 7)
                    if ((chart.getSurface().getRGB(x, y) >>> 24) != 0) painted++;
            assertTrue(painted > 200, "the chart is drawn: " + painted);
            assertTrue(hasPaintNear(chart, 281, 102), "outer 100 ring is painted away from the axes");
            assertTrue(hasPaintNear(chart, 217, 190), "inner 10 ring is painted away from the axes");
            Element topLabel = document.getElementById("chartLabels").querySelectorAll(".chart-label").get(0);
            assertEquals("50.000%", topLabel.getInlineStylePropertyValue("left"));
            assertEquals("3.333%", topLabel.getInlineStylePropertyValue("top"), "axis label uses radius value 114");
            Element neutralLabel = document.getElementById("chartLabels").querySelector(".chart-zero");
            double nx = (210 + 210 + Math.cos(-Math.PI / 2 + 2 * Math.PI / 5) * 45) / 2 + 4;
            double ny = (155 + 200 + Math.sin(-Math.PI / 2 + 2 * Math.PI / 5) * 45) / 2 - 6;
            assertEquals(String.format(java.util.Locale.ROOT, "%.3f%%", nx / 420 * 100), neutralLabel.getInlineStylePropertyValue("left"));
            assertEquals(String.format(java.util.Locale.ROOT, "%.3f%%", ny / 420 * 100), neutralLabel.getInlineStylePropertyValue("top"));
            assertEquals(net.minecraft.network.chat.Component.translatable("minesystem.affinity.chartZero").getString(), neutralLabel.getTextContent());

            assertEquals("neutral", AisysAffinityUi.voiceKey(state.effectiveAffinity().snapshot()),
                    "zero trust is not hostility, and familiarity 14 is past \"just met\"");
            assertEquals("wary", AisysAffinityUi.voiceKey(state.effectiveAffinity().snapshot(), state.affinityLog().recent(4)),
                    "the newest change is a trust loss, so the wary line is chosen from the direction, not a value");
            Element curiosity = rows.stream().filter(row -> Affinity.CURIOSITY.equals(row.getAttribute("data-dimension")))
                    .findFirst().orElseThrow();
            Element run = curiosity.querySelector(".scale-run");
            assertEquals("0%", run.getInlineStylePropertyValue("left"), "the scale runs one way, from 0");
            assertTrue(run.getInlineStylePropertyValue("width").startsWith("26."), "and as far as the value");
            assertEquals(4, curiosity.querySelectorAll(".scale-tick").size(), "ticks at the four tier edges");
            var ticks = curiosity.querySelectorAll(".scale-tick");
            for (int i = 0; i < 4; i++) assertEquals(new String[]{"10.000%", "30.000%", "55.000%", "80.000%"}[i], ticks.get(i).getInlineStylePropertyValue("left"));
            assertEquals("30.000%", curiosity.querySelector(".scale-tick.mid").getInlineStylePropertyValue("left"));
            assertEquals("26.000%", curiosity.querySelector(".scale-pt").getInlineStylePropertyValue("left"));
            assertEquals("0.000%", trust.querySelector(".scale-pt").getInlineStylePropertyValue("left"));
            assertNull(trust.querySelector(".scale-run"), "a zero value has no run, only its star at the left end");
            assertFalse(document.getElementById("voiceLine").getTextContent().isBlank());

            Element change = document.getElementById("history").querySelector(".history-entry");
            assertNotNull(change.querySelector(".chg-d.down"), "a loss reads as a loss");
            assertTrue(change.querySelector(".chg-r").getTextContent().contains("went to the swamp at night"));

            Element link = document.getElementById(AisysAffinityUi.NEXT_LINK_ID);
            assertNotNull(link, "the next chapter is offered as a link");
            assertEquals("unnamed", link.getAttribute("data-id"), "familiarity 14 has opened \"paper\" but not \"unnamed\"");
            assertTrue(document.getElementById("nextText").getTextContent().contains("30"), "the unmet condition is named");
        } finally { document.disposeLifecycle(); }
    }

    @Test
    void storyContentsLeadWithThePrologueAndLockedPagesShowTheirConditions(@TempDir Path root) throws Exception {
        Persona persona = builtIn();
        CompanionState state = CompanionState.load(root.toFile());
        state.setPersonaId(persona.id);
        state.affinity().set(Affinity.FAMILIARITY, 14);
        state.affinity().set(Affinity.TRUST, 20);
        state.storyProgress().refresh(persona, state.affinity());

        Document document = page("story");
        try {
            AisysStoryUi.render(document, state, AisysStoryUi.INTRO_ID, persona);
            var items = document.getElementById("chapters").querySelectorAll(".ch-btn");
            assertEquals(persona.backstory.chapters.size() + 1, items.size(), "prologue plus every chapter");
            assertEquals(AisysStoryUi.INTRO_ID, items.get(0).getAttribute("data-id"));
            assertTrue(items.get(0).getAttribute("class").contains("on"), "the prologue opens first");
            assertEquals("1 / " + persona.backstory.chapters.size(), document.getElementById("chapterCount").getTextContent());
            String intro = persona.backstory.intro.strip();
            assertTrue(document.getElementById("reader").getTextContent().contains(intro.split("\\R")[0]),
                    "the prologue shows the public intro, not the actor summary");
            assertFalse(document.getElementById("storyPanel").getTextContent()
                            .contains(persona.backstory.summary.strip().substring(0, 12)),
                    "the model-only summary never reaches player DOM");
            assertEquals("none", document.getElementById("readRow").getInlineStylePropertyValue("display"), "no receipt for the prologue");
            assertEquals(1, document.getElementById("chapters").querySelectorAll(".ch-s.upcoming").size(),
                    "exactly one chapter is marked as next");

            AisysStoryUi.render(document, state, "fire", persona);
            assertEquals("", document.getElementById("reader").getTextContent());
            assertEquals("flex", document.getElementById("lockedBox").getInlineStylePropertyValue("display"));
            var conditions = document.getElementById("conds").querySelectorAll(".cond");
            assertEquals(2, conditions.size(), "closeness and trust are both listed");
            assertTrue(document.getElementById("conds").getTextContent().contains("20 / 50"));
            assertTrue(document.getElementById("readerTitle").getTextContent().contains("门还开着"));
            assertTrue(AisysStoryUi.selectable(state, AisysStoryUi.INTRO_ID), "the prologue is a valid selection");
        } finally { document.disposeLifecycle(); }
    }

    @Test
    void tabsArePaintedInlineBecauseClassChangesAreNotRecomputed() throws Exception {
        Document document = page();
        try {
            AisysAffinityUi.setTab(document, true);
            assertEquals("var(--paper)", document.getElementById("tabStory").getInlineStylePropertyValue("background"));
            assertEquals("transparent", document.getElementById("tabImpression").getInlineStylePropertyValue("background"));
            AisysAffinityUi.setTab(document, false);
            assertEquals("var(--paper)", document.getElementById("tabImpression").getInlineStylePropertyValue("background"));
        } finally { document.disposeLifecycle(); }
    }

    @Test
    void thePrologueShowsTheAudienceIntroAndNeverTheActorSummary(@TempDir Path root) throws Exception {
        Persona persona = builtIn();
        assertFalse(persona.backstory.intro.isBlank(), "the built-in observer ships an audience intro");
        CompanionState state = CompanionState.load(root.toFile());
        state.setPersonaId(persona.id);
        Document document = page("story");
        try {
            AisysStoryUi.render(document, state, AisysStoryUi.INTRO_ID, persona);
            String shown = document.getElementById("reader").getTextContent();
            String firstLine = persona.backstory.intro.strip().split("\\R")[0];
            assertTrue(shown.contains(firstLine), "the prologue is the intro");
            assertFalse(document.body.getTextContent().contains(persona.backstory.summary.strip().substring(0, 12)),
                    "the actor's summary never reaches the page");

            Persona older = persona.copy();
            older.backstory.intro = "";
            AisysStoryUi.render(document, state, AisysStoryUi.INTRO_ID, older);
            assertEquals(net.minecraft.network.chat.Component.translatable("minesystem.story.intro.missing").getString(),
                    document.getElementById("reader").getTextContent(), "a persona without an intro gets a placeholder");
            assertFalse(document.body.getTextContent().contains(persona.backstory.summary.strip().substring(0, 12)),
                    "the summary is not a fallback");
        } finally { document.disposeLifecycle(); }
    }

    @Test
    void prologueRedactsPrivateNameFormsAndStandaloneParts(@TempDir Path root) throws Exception {
        Persona persona = builtIn();
        persona.realName = "Secret·Name";
        persona.realNameKana = "秘密・名";
        persona.realNameFacet = "unreachable-name";
        persona.backstory.intro = "Secret·Name / Secret / Name / 秘密・名 / 秘密 / 名";
        CompanionState state = CompanionState.load(root.toFile());
        state.setPersonaId(persona.id);
        Document document = page("story");
        try {
            AisysStoryUi.render(document, state, AisysStoryUi.INTRO_ID, persona);
            String shown = document.getElementById("reader").getTextContent();
            assertTrue(shown.contains("[private name]"), "the public prologue masks secret-name forms");
            for (String part : new String[]{"Secret", "Name", "秘密", "名"}) {
                assertFalse(shown.contains(part), "private name component leaked: " + part);
            }
        } finally { document.disposeLifecycle(); }
    }

    @Test
    void renderedVoiceAndHistoryFollowLatestActualTrustLoss(@TempDir Path root) throws Exception {
        Persona persona = builtIn();
        CompanionState state = CompanionState.load(root.toFile());
        state.setPersonaId(persona.id);
        state.affinity().set(Affinity.CLOSENESS, 60);
        state.affinityLog().record(Affinity.TRUST, -2, "trust loss", "gameplay", "trust-loss", 10, 8);
        Document document = page();
        try {
            AisysAffinityUi.render(document, state, persona);
            assertEquals(net.minecraft.network.chat.Component.translatable("minesystem.affinity.voice.wary").getString(),
                    document.getElementById("voiceLine").getTextContent());
            assertTrue(document.getElementById("history").getTextContent().contains("-2"),
                    "historical negative movement remains displayed");
        } finally { document.disposeLifecycle(); }
    }

    @Test
    void historyStripsInternalAndLegacyCorruptedAiReasonPrefixes(@TempDir Path root) throws Exception {
        Persona persona = builtIn();
        CompanionState state = CompanionState.load(root.toFile());
        state.setPersonaId(persona.id);
        state.affinityLog().record(Affinity.REGARD, 1, "ai没磨蹭，见面不久就砍回五十四根原木。",
                com.minesystem.affinity.AffinityPolicy.SOURCE_AI, "daily-review:2:regard", 0, 1);
        state.affinityLog().record(Affinity.FAMILIARITY, 1,
                com.minesystem.affinity.AffinityPolicy.AI_MARKER + "看清了对方的习性。",
                com.minesystem.affinity.AffinityPolicy.SOURCE_AI, "daily-review:3:familiarity", 0, 1);
        Document document = page();
        try {
            AisysAffinityUi.render(document, state, persona);
            var reasons = document.getElementById("history").querySelectorAll(".chg-r").stream()
                    .map(Element::getTextContent).toList();
            assertEquals(java.util.List.of("没磨蹭，见面不久就砍回五十四根原木。", "看清了对方的习性。"), reasons);
        } finally { document.disposeLifecycle(); }
    }

    private static boolean hasPaintNear(Canvas canvas, int x, int y) {
        x = (int) Math.round(x * canvas.getWidth() / 420.0);
        y = (int) Math.round(y * canvas.getHeight() / 420.0);
        for (int dy = -2; dy <= 2; dy++) for (int dx = -2; dx <= 2; dx++)
            if ((canvas.getSurface().getRGB(x + dx, y + dy) >>> 24) != 0) return true;
        return false;
    }

    private static void assertNoPrivateText(Document document, Persona persona) {
        String text = document.body.getTextContent();
        assertFalse(text.contains(persona.realName), "private name is not merely hidden by CSS");
        assertFalse(text.contains(persona.realNameKana), "alternate private spelling never enters DOM");
    }
}
