package com.minesystem.client;

import com.minesystem.client.ui.AisysStoryUi;
import com.minesystem.affinity.Affinity;
import com.minesystem.persona.Persona;
import com.minesystem.state.CompanionState;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import com.sighs.apricityui.parser.HTML;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AisysStoryUiTest {
    private static final List<String> ACTOR_SENTINELS = List.of(
            "ACTOR_TEXT_LOCKED_SENTINEL", "ACTOR_TEXT_PENDING_SENTINEL",
            "ACTOR_TEXT_UNLOCKED_SENTINEL", "ACTOR_TEXT_PRESENTED_SENTINEL");
    private static final String NOTICE = "似乎想起了什么，还没和你说。";
    private static final String EMPTY_RECOLLECTION = "这段往事已经讲给你听过了。";
    private net.minecraft.locale.Language previousLanguage;

    @org.junit.jupiter.api.BeforeEach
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

    @org.junit.jupiter.api.AfterEach
    void restoreLanguage() {
        if (previousLanguage != null) net.minecraft.locale.Language.inject(previousLanguage);
    }

    @Test
    void chapterStatesHaveStablePrecedence() {
        assertEquals(AisysStoryUi.LOCKED, AisysStoryUi.statusOf(false, false, false));
        assertEquals(AisysStoryUi.PENDING, AisysStoryUi.statusOf(true, true, false));
        assertEquals(AisysStoryUi.PRESENTED, AisysStoryUi.statusOf(true, true, true));
        assertEquals(AisysStoryUi.UNLOCKED, AisysStoryUi.statusOf(true, false, false));
    }

    @Test
    void recollectionIsEligibleOnlyAfterPresentation() {
        assertFalse(AisysStoryUi.shouldRenderRecollection(AisysStoryUi.LOCKED));
        assertFalse(AisysStoryUi.shouldRenderRecollection(AisysStoryUi.PENDING));
        assertFalse(AisysStoryUi.shouldRenderRecollection(AisysStoryUi.UNLOCKED));
        assertTrue(AisysStoryUi.shouldRenderRecollection(AisysStoryUi.PRESENTED));
    }

    @Test
    void productionDomShowsOnlyTheAudienceVersionForEachChapterState(@TempDir Path root) throws Exception {
        Persona persona = personaWithChapters();
        CompanionState state = stateWithFourStatuses(root, persona);
        Document document = storyPage();
        try {
            assertState(document, state, persona, persona.backstory.chapters.get(0),
                    "Locked title", null);
            assertState(document, state, persona, persona.backstory.chapters.get(1),
                    "Pending title", NOTICE);
            assertState(document, state, persona, persona.backstory.chapters.get(2),
                    "Unlocked title", NOTICE);
            assertState(document, state, persona, persona.backstory.chapters.get(3),
                    "Presented title", "A first-person recollection.");
        } finally {
            document.disposeLifecycle();
        }
    }

    @Test
    void presentedEmptyRecollectionFallsBackAndHtmlRemainsLiteral(@TempDir Path root) throws Exception {
        Persona persona = personaWithChapters();
        Persona.Chapter presented = persona.backstory.chapters.get(3);
        presented.recollection = "";
        CompanionState state = stateWithFourStatuses(root, persona);
        Document document = storyPage();
        try {
            AisysStoryUi.render(document, state, presented.id, persona);
            Element reader = document.getElementById(AisysStoryUi.READER_ID);
            assertEquals(EMPTY_RECOLLECTION, reader.getTextContent());
            assertEquals("Presented title", document.getElementById(AisysStoryUi.READER_TITLE_ID).getTextContent());

            presented.recollection = null;
            AisysStoryUi.render(document, state, presented.id, persona);
            assertEquals(EMPTY_RECOLLECTION, reader.getTextContent());

            String markup = "<img src=x onerror=alert(1)>&amp;<b>literal</b>";
            presented.recollection = markup;
            AisysStoryUi.render(document, state, presented.id, persona);
            assertEquals(markup, reader.getTextContent());
            assertTrue(reader.getChildren().isEmpty(), "recollection markup stays text and creates no elements");
            assertNoActorSentinels(document);
        } finally {
            document.disposeLifecycle();
        }
    }

    @Test
    void presentedRecollectionUsesTheExistingTrueNameGate(@TempDir Path root) throws Exception {
        Persona persona = personaWithChapters();
        persona.realName = "Private True Name";
        persona.realNameKana = "ひみつの名前";
        persona.realNameFacet = "True name";
        Persona.Facet gate = new Persona.Facet();
        gate.title = persona.realNameFacet;
        gate.requires.put(Affinity.CLOSENESS, 80);
        persona.facets = new ArrayList<>(List.of(gate));
        Persona.Chapter presented = persona.backstory.chapters.get(3);
        presented.recollection = "My name is Private True Name / ひみつの名前.";
        CompanionState state = stateWithFourStatuses(root, persona);
        Document document = storyPage();
        try {
            AisysStoryUi.render(document, state, presented.id, persona);
            String guarded = document.getElementById(AisysStoryUi.READER_ID).getTextContent();
            assertFalse(guarded.contains(persona.realName));
            assertFalse(guarded.contains(persona.realNameKana));
            assertTrue(guarded.contains("[private name]"));

            state.affinity().set(Affinity.CLOSENESS, 80);
            AisysStoryUi.render(document, state, presented.id, persona);
            String revealed = document.getElementById(AisysStoryUi.READER_ID).getTextContent();
            assertTrue(revealed.contains(persona.realName));
            assertTrue(revealed.contains(persona.realNameKana));
            assertNoActorSentinels(document);
        } finally {
            document.disposeLifecycle();
        }
    }

    @Test
    void privateNameComponentsNeverReachStoryTextOrAttributes(@TempDir Path root) throws Exception {
        Persona persona = personaWithChapters();
        persona.realName = "埃莉诺·阿什韦尔";
        persona.realNameKana = "Elinor Ashwell";
        persona.realNameFacet = "True name";
        Persona.Facet gate = new Persona.Facet();
        gate.title = persona.realNameFacet;
        gate.requires.put(Affinity.CLOSENESS, 80);
        persona.facets = new ArrayList<>(List.of(gate));
        List<String> privateForms = List.of(persona.realName, persona.realNameKana,
                "埃莉诺", "阿什韦尔", "Elinor", "Ashwell");
        String names = String.join(" / ", privateForms);
        Persona.Chapter presented = persona.backstory.chapters.get(3);
        presented.recollection = "My name: " + names;
        CompanionState state = stateWithFourStatuses(root, persona);
        Document document = storyPage();
        try {
            for (Persona.Chapter chapter : persona.backstory.chapters) {
                AisysStoryUi.render(document, state, chapter.id, persona);
                assertNoPrivateForms(document.documentElement, privateForms);
            }
            state.affinity().set(Affinity.CLOSENESS, 80);
            AisysStoryUi.render(document, state, presented.id, persona);
            assertTrue(document.getElementById(AisysStoryUi.READER_ID).getTextContent().contains(presented.recollection));
        } finally { document.disposeLifecycle(); }
    }

    @Test
    void privateNameComponentsStayOutOfChapterTitles(@TempDir Path root) throws Exception {
        Persona persona = personaWithChapters();
        persona.realName = "埃莉诺·阿什韦尔";
        persona.realNameKana = "Elinor Ashwell";
        List<String> forms = List.of(persona.realName, persona.realNameKana,
                "埃莉诺", "阿什韦尔", "Elinor", "Ashwell");
        for (Persona.Chapter chapter : persona.backstory.chapters) chapter.title += " " + String.join(" / ", forms);
        CompanionState state = stateWithFourStatuses(root, persona);
        Document document = storyPage();
        try {
            for (Persona.Chapter chapter : persona.backstory.chapters) {
                AisysStoryUi.render(document, state, chapter.id, persona);
                assertNoPrivateForms(document.documentElement, forms);
            }
        } finally { document.disposeLifecycle(); }
    }

    private static void assertNoPrivateForms(Element element, List<String> forms) {
        for (String form : forms) {
            assertFalse(element.getTextContent().contains(form), "private component in DOM: " + form);
            for (String attribute : element.getAttributes().values()) {
                assertFalse(attribute.contains(form), "private component in attribute: " + form);
            }
        }
        for (Element child : element.getChildren()) assertNoPrivateForms(child, forms);
    }

    @Test
    void manualReadReceiptDoesNotRevealUnpublishedRecollection(@TempDir Path root) throws Exception {
        Persona persona = personaWithChapters();
        CompanionState state = stateWithFourStatuses(root, persona);
        Persona.Chapter pending = persona.backstory.chapters.get(1);
        assertTrue(AisysStoryUi.canMarkRead(state, pending.id, persona));
        assertTrue(state.storyProgress().markRead(persona.id, pending.id));

        Document document = storyPage();
        try {
            AisysStoryUi.render(document, state, pending.id, persona);
            assertEquals(NOTICE, document.getElementById(AisysStoryUi.READER_ID).getTextContent());
            assertNoActorSentinels(document);
        } finally {
            document.disposeLifecycle();
        }
    }

    @Test
    void authoredIntroIdRemainsAChapterSeparateFromThePrologue(@TempDir Path root) throws Exception {
        Persona persona = personaWithChapters();
        persona.backstory.intro = "Audience prologue.";
        Persona.Chapter chapter = persona.backstory.chapters.get(0);
        chapter.id = "_intro";
        chapter.requires.put(Affinity.CLOSENESS, 20);
        chapter.recollection = "Public collision chapter.";
        CompanionState state = stateWithFourStatuses(root, persona);
        Document document = storyPage();
        try {
            AisysStoryUi.render(document, state, null, persona);
            List<Element> buttons = document.getElementById(AisysStoryUi.CHAPTERS_ID).querySelectorAll(".ch-btn");
            assertEquals(5, buttons.size(), "the prologue must not hide a legal authored chapter");
            assertEquals("_intro", buttons.get(1).getAttribute("data-id"));
            assertFalse(buttons.get(0).getAttribute("data-id").equals(chapter.id));
            var click = new com.sighs.apricityui.event.Event(buttons.get(1).querySelector(".ch-t"), "click");
            assertEquals(chapter.id, AisysStoryUi.clickedChapterId(click));
            assertEquals(chapter.id, AisysStoryUi.nextChapter(state, persona).id());
            assertEquals("Audience prologue.", document.getElementById(AisysStoryUi.READER_ID).getTextContent());

            assertState(document, state, persona, chapter, "Locked title", null);
            assertEquals(1, document.querySelectorAll(".ch-btn.on").size());
            assertFalse(AisysStoryUi.canMarkRead(state, chapter.id, persona));
            state.storyProgress().unlocked.get(persona.id).add(chapter.id);
            state.storyProgress().pending.get(persona.id).add(chapter.id);
            assertState(document, state, persona, chapter, "Locked title", NOTICE);
            assertTrue(AisysStoryUi.canMarkRead(state, chapter.id, persona));
            assertTrue(state.storyProgress().markRead(persona.id, chapter.id));
            assertFalse(state.storyProgress().isPresented(persona.id, chapter.id));
            assertState(document, state, persona, chapter, "Locked title", NOTICE);
            state.storyProgress().presented.get(persona.id).add(chapter.id);
            assertState(document, state, persona, chapter, "Locked title", chapter.recollection);

            AisysStoryUi.render(document, state, AisysStoryUi.INTRO_ID, persona);
            assertEquals("Audience prologue.", document.getElementById(AisysStoryUi.READER_ID).getTextContent());
            assertEquals(1, document.querySelectorAll(".ch-btn.on").size());
            assertTrue(document.getElementById(AisysStoryUi.READ_BUTTON_ID).hasAttribute("disabled"));
            assertNoActorSentinels(document);
        } finally { document.disposeLifecycle(); }
    }

    /** The page title sits in its own heading; the body node holds only the audience text. */
    private static void assertState(Document document, CompanionState state, Persona persona,
                                    Persona.Chapter chapter, String title, String expectedBody) {
        AisysStoryUi.render(document, state, chapter.id, persona);
        String rendered = document.getElementById(AisysStoryUi.READER_ID).getTextContent();
        String page = document.getElementById(AisysStoryUi.READER_PAGE_ID).getTextContent();
        assertEquals(title, document.getElementById(AisysStoryUi.READER_TITLE_ID).getTextContent());
        if (expectedBody == null) {
            assertTrue(page.contains(title), "locked chapter title remains available");
            assertEquals("", rendered, "a locked chapter has no body text at all");
            assertFalse(page.contains("LOCKED_RECOLLECTION_SHOULD_NOT_APPEAR"));
        } else {
            assertEquals(expectedBody, rendered);
        }
        assertNoActorSentinels(document);
    }

    private static void assertNoActorSentinels(Document document) {
        assertDomTreeHasNoActorSentinels(document.documentElement);
    }

    private static void assertDomTreeHasNoActorSentinels(Element element) {
        for (String sentinel : ACTOR_SENTINELS) {
            assertFalse(element.getTextContent().contains(sentinel), "actor prose appeared in DOM text: " + sentinel);
            for (String attribute : element.getAttributes().values()) {
                assertFalse(attribute.contains(sentinel), "actor prose appeared in a DOM attribute: " + sentinel);
            }
        }
        for (Element child : element.getChildren()) assertDomTreeHasNoActorSentinels(child);
    }

    private static CompanionState stateWithFourStatuses(Path root, Persona persona) {
        CompanionState state = CompanionState.load(root.toFile());
        state.setPersonaId(persona.id);
        state.storyProgress().unlocked.put(persona.id,
                new LinkedHashSet<>(List.of("pending", "unlocked", "presented")));
        state.storyProgress().pending.put(persona.id, new LinkedHashSet<>(List.of("pending")));
        state.storyProgress().presented.put(persona.id, new LinkedHashSet<>(List.of("presented")));
        return state;
    }

    private static Persona personaWithChapters() {
        Persona persona = new Persona();
        persona.id = "story-ui-test";
        persona.codename = "Observer";
        persona.backstory.summary = "Safe summary.";
        persona.backstory.chapters = new ArrayList<>(List.of(
                chapter("locked", "Locked title", ACTOR_SENTINELS.get(0), "LOCKED_RECOLLECTION_SHOULD_NOT_APPEAR"),
                chapter("pending", "Pending title", ACTOR_SENTINELS.get(1), "PENDING_RECOLLECTION_SHOULD_NOT_APPEAR"),
                chapter("unlocked", "Unlocked title", ACTOR_SENTINELS.get(2), "UNLOCKED_RECOLLECTION_SHOULD_NOT_APPEAR"),
                chapter("presented", "Presented title", ACTOR_SENTINELS.get(3), "A first-person recollection.")));
        return persona;
    }

    private static Persona.Chapter chapter(String id, String title, String actorText, String recollection) {
        Persona.Chapter chapter = new Persona.Chapter();
        chapter.id = id;
        chapter.title = title;
        chapter.text = actorText;
        chapter.recollection = recollection;
        return chapter;
    }

    private static Document storyPage() throws Exception {
        String template = "test/story-recollection.html";
        String html = Files.readString(Path.of(
                "src/main/resources/assets/apricityui/apricity/screens/story.html"));
        HTML.putTemple(template, html);
        Document document = new Document("test://story-recollection", false);
        HTML.DocumentRoot parsed;
        try (var context = Document.withContext(document)) {
            parsed = HTML.create(document, template);
        }
        assertNotNull(parsed, "the shipped story page parses through ApricityUI");
        document.documentElement = parsed.documentElement();
        document.head = parsed.head();
        document.body = parsed.body();
        return document;
    }
}
