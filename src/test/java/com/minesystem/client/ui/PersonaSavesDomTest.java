package com.minesystem.client.ui;

import com.minesystem.affinity.Affinity;
import com.minesystem.persona.Persona;
import com.minesystem.state.CompanionSlot;
import com.minesystem.state.CompanionState;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import com.sighs.apricityui.layout.Box;
import com.sighs.apricityui.style.Text;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

/** Exercises the actual shipped persona and slot documents through AUI's style and layout commits. */
class PersonaSavesDomTest {
    @Test
    void additionalPersonasUseGenericLocalizedRoleAndDescriptionFallbacks() throws Exception {
        for (String locale : LOCALES) {
            useLanguage(locale);
            Persona custom = persona("community_persona", "Community", "A custom voice.");
            Document page = ScreenThemeDomTest.page("personas", 640, 720);
            try {
                AisysPersonaUi.render(page, List.of(custom), custom.id, "");
                assertEquals(language(locale).get("minesystem.personas.role.unavailable").getAsString(),
                        page.getElementById("aboutRole").getTextContent());
                assertEquals(language(locale).get("minesystem.personas.description.unavailable").getAsString(),
                        page.getElementById("description").getTextContent());
            } finally {
                page.disposeLifecycle();
            }

            Document saves = ScreenThemeDomTest.page("saves", 640, 720);
            try {
                AisysSavesUi.localize(saves);
                AisysSavesUi.setPersona(saves, custom);
                assertEquals(language(locale).get("minesystem.personas.role.unavailable").getAsString(),
                        saves.getElementById("personaRole").getTextContent());
            } finally {
                saves.disposeLifecycle();
            }
        }
    }

    @Test
    void personaAndSlotChoicesAreNativeKeyboardButtons(@TempDir Path root) throws Exception {
        Document personas = ScreenThemeDomTest.page("personas", 1280, 800);
        AisysPersonaUi.localize(personas);
        Persona persona = persona("observer", "Observer", "A real example.");
        AisysPersonaUi.render(personas, List.of(persona), persona.id, "");
        Element card = personas.getElementById("cards").querySelector(".persona-card");
        assertEquals("BUTTON", card.tagName);
        assertEquals("button", card.getAttribute("type"));
        assertEquals("0", card.getAttribute("tabindex"));
        assertTrue(personas.getElementById("cards").querySelectorAll(".placeholder[tabindex]").isEmpty());
        assertKeyboardActivation(personas, card);
        personas.disposeLifecycle();

        Document saves = ScreenThemeDomTest.page("saves", 1280, 800);
        AisysSavesUi.localize(saves);
        CompanionSlot slot = new CompanionSlot("s1", "A slot", root.resolve("s1").toFile(), 0);
        AisysSavesUi.renderList(saves, List.of(slot), slot.id(), "");
        AisysSavesUi.showSlot(saves, slot, persona, null, null, null, false, false);
        Element row = saves.getElementById("slots").querySelector(".slot-row");
        assertEquals("BUTTON", row.tagName);
        assertEquals("button", row.getAttribute("type"));
        assertEquals("0", row.getAttribute("tabindex"));
        assertKeyboardActivation(saves, row);
        saves.disposeLifecycle();
    }

    private static void assertKeyboardActivation(Document document, Element choice) {
        layout(document);
        var clicks = new java.util.concurrent.atomic.AtomicInteger();
        choice.addEventListener("click", event -> clicks.incrementAndGet());
        choice.focus();
        com.sighs.apricityui.event.KeyEvent.triggerEvent(document, "keydown", 258, 0, 0, false,
                com.sighs.apricityui.event.KeyEvent.Source.INPUT_EVENT);
        assertNotSame(choice, document.getFocusedElement(), "Tab advances without a mouse from "
                + choice.getAttribute("class") + " choices=" + document.body.querySelectorAll("button, input").stream()
                .map(e -> e.tagName + "#" + e.getAttribute("id") + ":" + e.isConnected() + ":"
                        + e.getComputedStyle().get("display")).toList());
        com.sighs.apricityui.event.KeyEvent.triggerEvent(document, "keydown", 258, 0, 1, false,
                com.sighs.apricityui.event.KeyEvent.Source.INPUT_EVENT);
        assertSame(choice, document.getFocusedElement(), "Shift+Tab returns to the real choice");
        for (int key : List.of(257, 32))
            com.sighs.apricityui.event.KeyEvent.triggerEvent(document, "keydown", key, 0, 0, false,
                    com.sighs.apricityui.event.KeyEvent.Source.INPUT_EVENT);
        assertEquals(2, clicks.get(), "Enter and Space activate the guarded click route exactly once each");
    }

    @Test
    void slotAvatarCropsTheExistingPortraitIntoItsCircularIdentityContainer() throws Exception {
        for (int width : List.of(1280, 640, 360)) {
            for (double aspect : new double[]{9.0 / 16, 3, 1}) {
                Document document = ScreenThemeDomTest.page("saves", width, 720);
                try {
                    AisysSavesUi.setPersonaAvatar(document, "test:avatar", aspect);
                    layout(document);
                    Element avatar = document.getElementById("personaAvatar");
                    Element texture = avatar.querySelector("texture");
                    var image = texture.getBoundingClientRect();
                    assertEquals(aspect, image.width / image.height, 0.0001);
                    assertTrue(image.width >= 35.99 || image.height >= 35.99,
                            "the portrait covers the circular avatar well instead of shrinking into it");
                    assertTrue(avatar.getComputedStyle().get("border-radius").contains("50"));
                } finally {
                    document.disposeLifecycle();
                }
            }
        }
    }

    @Test
    void actualPortraitPixelsDetermineTopAlignedCoverPreviewWithoutStretching(@TempDir Path root) throws Exception {
        int[][] sizes = {{90, 160}, {240, 80}, {80, 80}, {30, 300}};
        for (int[] pixels : sizes) {
            Persona persona = persona("image-" + pixels[0] + "-" + pixels[1], "A portrait", "A real example.");
            persona.homeDir = root.resolve(persona.id).toString();
            persona.stillAspect = 0.75f; // Deliberately stale: the actual image is authoritative.
            writePng(Path.of(persona.homeDir, "portraits", "still.png"), pixels[0], pixels[1]);
            double aspect = com.minesystem.avatar.AisysPortrait.chooserAspect(persona);
            assertEquals((double) pixels[0] / pixels[1], aspect, 1e-9);
            for (int width : List.of(1280, 1000, 640, 360)) {
                Document document = ScreenThemeDomTest.page("personas", width, 720);
                try {
                    // Replace only GPU registration; actual file/header selection and production sizing stay real.
                    AisysPersonaUi.render(document, List.of(persona), persona.id, "", p ->
                            new AisysPersonaUi.PreviewArt("test:portrait", com.minesystem.avatar.AisysPortrait.chooserAspect(p)));
                    layout(document);
                    Element card = document.getElementById("cards").querySelector(".persona-card");
                    Element art = card.querySelector(".art");
                    Element texture = art.querySelector("texture");
                    assertNotNull(texture, "a real image is projected rather than a missing-art placeholder");
                    var image = texture.getBoundingClientRect();
                    var frame = art.getBoundingClientRect();
                    assertEquals(aspect, image.width / image.height, 0.0001, "native texture keeps the authored ratio");
                    Element visual = card.querySelector(".persona-card-visual");
                    assertNotNull(visual, "real persona cards use one stable visual wrapper");
                    assertEquals(1, card.querySelectorAll(".persona-card-visual").size());
                    assertEquals(1, visual.querySelectorAll(".bookmark").size());
                    Element placeholder = document.getElementById("cards").querySelector(".placeholder");
                    var placeholderArt = placeholder.querySelector(".art").getBoundingClientRect();
                    assertEquals(placeholderArt.width, frame.width, 0.01, "every candidate shares one art width");
                    assertEquals(placeholderArt.height, frame.height, 0.01, "every candidate shares one art height");
                    assertTrue(card.getBoundingClientRect().width <= 130.01);
                    coveredAtTop(texture, art, aspect, "actual portrait cover");
                    contained(art, card, "aspect-preserving preview");
                    if (width == 1280) {
                        List<Element> cards = document.getElementById("cards").getChildren();
                        assertEquals(2, cards.size(), "one real persona gets one creation placeholder");
                    }
                } finally {
                    document.disposeLifecycle();
                }
            }
        }
    }

    @Test
    void mixedPortraitAspectsShareTheExpandedFrameAndMetadataSpace() throws Exception {
        List<Persona> people = List.of(
                persona("portrait-tall", "A very long tall portrait name that must remain reachable", "A real example."),
                persona("portrait-wide", "Wide portrait", "A real example."),
                persona("portrait-square", "Square portrait", "A real example."));
        Map<String, Double> aspects = Map.of(
                "portrait-tall", 90.0 / 160.0,
                "portrait-wide", 240.0 / 80.0,
                "portrait-square", 1.0);
        Document document = ScreenThemeDomTest.page("personas", 1280, 800);
        try {
            AisysPersonaUi.render(document, people, people.get(0).id, "", p ->
                    new AisysPersonaUi.PreviewArt("test:" + p.id, aspects.get(p.id)));
            layout(document);
            List<Element> cards = document.getElementById("cards").getChildren();
            assertEquals(4, cards.size(), "three real candidates get one creation placeholder");
            var outer = cards.get(0).getBoundingClientRect();
            var art = cards.get(0).querySelector(".art").getBoundingClientRect();
            var meta = cards.get(0).querySelector(".card-meta").getBoundingClientRect();
            for (int i = 0; i < people.size(); i++) {
                Element card = cards.get(i);
                assertEquals(outer.width, card.getBoundingClientRect().width, 0.01);
                assertEquals(outer.height, card.getBoundingClientRect().height, 0.01);
                assertEquals(art.width, card.querySelector(".art").getBoundingClientRect().width, 0.01);
                assertEquals(art.height, card.querySelector(".art").getBoundingClientRect().height, 0.01);
                assertEquals(meta.height, card.querySelector(".card-meta").getBoundingClientRect().height, 0.01);
                Element texture = card.querySelector("texture");
                var image = texture.getBoundingClientRect();
                assertEquals(aspects.get(people.get(i).id), image.width / image.height, 0.0001);
                coveredAtTop(texture, card.querySelector(".art"), aspects.get(people.get(i).id),
                        "mixed-aspect texture fills its art frame");
            }
            assertEquals(outer.width, cards.get(3).getBoundingClientRect().width, 0.01);
            assertEquals(outer.height, cards.get(3).getBoundingClientRect().height, 0.01);
            assertTrue(cards.get(3).querySelector("texture") == null, "placeholder has no synthetic texture");
        } finally {
            document.disposeLifecycle();
        }
    }

    @Test
    void emptyCatalogueGetsOneInertExpandedFrame() throws Exception {
        Document document = ScreenThemeDomTest.page("personas", 640, 720);
        try {
            AisysPersonaUi.render(document, List.of(), "", "");
            layout(document);
            Element cards = document.getElementById("cards");
            assertEquals(1, cards.getChildren().size());
            Element placeholder = cards.querySelector(".placeholder");
            assertNotNull(placeholder);
            assertEquals(200.0, placeholder.getBoundingClientRect().height, 0.01,
                    "the inert frame matches the compact real-card height");
            assertFalse(placeholder.hasAttribute("data-id"));
            assertTrue(placeholder.querySelector("texture") == null);
        } finally {
            document.disposeLifecycle();
        }
    }

    @Test
    void overflowingCardMetadataCanScrollToItsFinalTextWithoutChangingCardBounds() throws Exception {
        for (String locale : LOCALES) for (int width : List.of(360, 520)) {
            useLanguage(locale);
            Persona person = persona("observer", "Long name 长名称 ".repeat(40), "A real example.");
            Document document = ScreenThemeDomTest.page("personas", width, 800);
            try {
                AisysPersonaUi.render(document, List.of(person), person.id, person.id);
                layout(document);
                Element card = document.getElementById("cards").querySelector(".persona-card");
                Element placeholder = document.getElementById("cards").querySelector(".placeholder");
                Element meta = card.querySelector(".card-meta");
                Element last = meta.querySelector(".card-role");
                assertTrue(last.getBoundingClientRect().bottom > meta.getBoundingClientRect().bottom + 1,
                        "the fixture must really overflow the fixed metadata area");
                double beforeHeight = card.getBoundingClientRect().height;
                revealAndCheck(document, last, locale + " metadata last line at " + width);
                assertEquals(beforeHeight, card.getBoundingClientRect().height, 0.01);
                assertEquals(beforeHeight, placeholder.getBoundingClientRect().height, 0.01);
                contained(last, meta, "the last metadata line is visible after native scrolling");
            } finally {
                document.disposeLifecycle();
            }
        }
    }

    @Test
    void knownZeroAndNegativeRadarStatesKeepHighestDimensionAndSignedValues() throws Exception {
        List<Map<String, Integer>> cases = List.of(
                Map.of(Affinity.CLOSENESS, 0, Affinity.REGARD, 0, Affinity.TRUST, 0,
                        Affinity.FAMILIARITY, 0, Affinity.CURIOSITY, 0),
                Map.of(Affinity.CLOSENESS, -10, Affinity.REGARD, -20, Affinity.TRUST, -30,
                        Affinity.FAMILIARITY, -40, Affinity.CURIOSITY, -50));
        for (int caseIndex = 0; caseIndex < cases.size(); caseIndex++) {
            Map<String, Integer> values = cases.get(caseIndex);
            Document document = ScreenThemeDomTest.page("saves", 640, 720);
            try {
                AisysSavesUi.localize(document);
                String unknown = net.minecraft.network.chat.Component.translatable(
                        "minesystem.relationship.unknown").getString();
                Element host = document.getElementById("miniFive");
                Element radarHost = host.querySelector(".mini-radar-slot");
                SlotAffinityRadar.render(document, radarHost == null ? host : radarHost, values);
                AuiDom.childrenChanged(radarHost == null ? host : radarHost);
                layout(document);
                Element radar = host.querySelector(".mini-radar");
                assertNotNull(radar);
                assertNotEquals(unknown, host.querySelector(".radar-top")
                        .getTextContent(), "known zero/negative snapshots retain a highest dimension");
                assertTrue(radar.getAttribute("aria-label").contains(caseIndex == 0 ? "+0" : "-10"),
                        "known signed values remain in the canvas description");
            } finally {
                document.disposeLifecycle();
            }
        }
    }

    @Test
    void chooserAspectUsesTheSameStillAndAvatarFallbackWithoutChangingFiles(@TempDir Path root) throws Exception {
        Persona persona = persona("files", "A portrait", "A real example.");
        persona.homeDir = root.toString();
        Path avatar = root.resolve("portraits/avatar.png");
        writePng(avatar, 120, 60);
        byte[] original = Files.readAllBytes(avatar);
        var modified = Files.getLastModifiedTime(avatar);
        assertEquals(2, com.minesystem.avatar.AisysPortrait.chooserAspect(persona), 1e-9);
        assertArrayEquals(original, Files.readAllBytes(avatar));
        assertEquals(modified, Files.getLastModifiedTime(avatar));
        Path still = root.resolve("portraits/still.png");
        writePng(still, 45, 120);
        assertEquals(0.375, com.minesystem.avatar.AisysPortrait.chooserAspect(persona), 1e-9,
                "the selected still wins over the avatar and declared stillAspect");
        Files.writeString(still, "not an image");
        assertEquals(0, com.minesystem.avatar.AisysPortrait.chooserAspect(persona),
                "an unreadable selected image does not borrow a different image's ratio");
    }

    @Test
    void slotAvatarUsesChibiAspectAndFallsBackToStillInNativeDomWithoutExposingFiles(@TempDir Path root) throws Exception {
        Persona persona = persona("chibi-dom", "A portrait", "A real example.");
        persona.homeDir = root.toString();
        Path avatarFile = root.resolve("portraits/avatar.png");
        Path stillFile = root.resolve("portraits/still.png");
        writePng(avatarFile, 100, 100);
        writePng(stillFile, 45, 120);
        byte[] avatarBefore = Files.readAllBytes(avatarFile), stillBefore = Files.readAllBytes(stillFile);
        Document document = ScreenThemeDomTest.page("saves", 640, 720);
        try {
            double chibiAspect = com.minesystem.avatar.AisysPortrait.avatarAspect(persona);
            assertEquals(1.0, chibiAspect, 1e-9, "avatar file wins over full-height still");
            AisysSavesUi.setPersonaAvatar(document, "test:chibi", chibiAspect);
            layout(document);
            Element avatar = document.getElementById("personaAvatar");
            Element image = avatar.querySelector("texture");
            assertNotNull(image, "native save identity well receives an avatar texture");
            assertEquals(chibiAspect, image.getBoundingClientRect().width / image.getBoundingClientRect().height, 1e-9);
            assertEquals(0.375, com.minesystem.avatar.AisysPortrait.chooserAspect(persona), 1e-9,
                    "chooser still selection remains separate from the save-page chibi");
            assertArrayEquals(avatarBefore, Files.readAllBytes(avatarFile), "preview reads without rewriting persona art");
            Files.delete(avatarFile);
            double fallbackAspect = com.minesystem.avatar.AisysPortrait.avatarAspect(persona);
            assertEquals(0.375, fallbackAspect, 1e-9, "missing avatar falls back to selected still");
            AisysSavesUi.setPersonaAvatar(document, "test:still-fallback", fallbackAspect);
            layout(document);
            image = avatar.querySelector("texture");
            assertNotNull(image);
            var fallbackRect = image.getBoundingClientRect();
            assertEquals(fallbackAspect, fallbackRect.width / fallbackRect.height, 1e-9,
                    "fallback texture preserves its actual ratio in the native DOM");
            assertTrue(avatar.getTextContent().isBlank(), "slot avatar exposes no persona metadata");
            assertFalse(image.getAttribute("src").contains(root.toString()), "local persona path stays private");
            assertArrayEquals(stillBefore, Files.readAllBytes(stillFile), "preview does not modify the still asset");
        } finally {
            document.disposeLifecycle();
        }
    }


    @Test
    void unknownPortraitDimensionsDoNotCreateAStretchedTexture() throws Exception {
        Persona persona = persona("unknown-image", "Unknown portrait", "A real example.");
        for (double aspect : new double[]{0, -1, Double.NaN, Double.POSITIVE_INFINITY}) {
            Document document = ScreenThemeDomTest.page("personas", 1280, 720);
            try {
                AisysPersonaUi.render(document, List.of(persona), persona.id, "",
                        p -> new AisysPersonaUi.PreviewArt("test:unknown", aspect));
                layout(document);
                assertTrue(document.getElementById("cards").querySelectorAll("texture").isEmpty());
                assertNotNull(document.getElementById("cards").querySelector(".persona-card .empty"));
            } finally {
                document.disposeLifecycle();
            }
        }
    }

    private static void writePng(Path file, int width, int height) throws Exception {
        Files.createDirectories(file.getParent());
        assertTrue(javax.imageio.ImageIO.write(new java.awt.image.BufferedImage(width, height,
                java.awt.image.BufferedImage.TYPE_INT_ARGB), "png", file.toFile()));
    }

    private net.minecraft.locale.Language previousLanguage;

    @BeforeEach
    void installLanguage() throws Exception {
        Element.register("input", (document, tag) -> new com.sighs.apricityui.element.Input(document));
        Element.register("texture", (document, tag) -> new com.sighs.apricityui.element.Texture(document));
        Element.register("canvas", (document, tag) -> new com.sighs.apricityui.element.Canvas(document));
        previousLanguage = net.minecraft.locale.Language.getInstance();
        useLanguage("en_us");
    }

    private static void useLanguage(String locale) throws Exception {
        JsonObject translations = language(locale);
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
    private static final List<String> LOCALES = List.of("en_us", "zh_cn");
    private static final List<String> UI_KEYS = List.of(
            "minesystem.ui.theme.day", "minesystem.ui.theme.night", "minesystem.ui.theme.toggle",
            "minesystem.personas.title", "minesystem.personas.close", "minesystem.personas.confirm",
            "minesystem.personas.hint", "minesystem.personas.noArt", "minesystem.personas.step.choose",
            "minesystem.personas.step.slots", "minesystem.personas.voiceLabel",
            "minesystem.personas.stepper.label",
            "minesystem.personas.role.unavailable", "minesystem.personas.description.unavailable",
            "minesystem.personas.exampleUnavailable", "minesystem.personas.observer.role",
            "minesystem.personas.observer.description", "minesystem.personas.observer.tag.verify",
            "minesystem.personas.observer.tag.plan", "minesystem.personas.observer.tag.playerDirection",
            "minesystem.personas.placeholder", "minesystem.personas.placeholderTitle",
            "minesystem.personas.current", "minesystem.saves.title", "minesystem.saves.close", "minesystem.saves.list",
            "minesystem.saves.changePersona", "minesystem.saves.personaNote",
            "minesystem.saves.create", "minesystem.saves.activate", "minesystem.saves.remove",
            "minesystem.saves.field.name",
            "minesystem.saves.current", "minesystem.saves.slotCount",
            "minesystem.saves.neverEntered", "minesystem.saves.lastEntered",
            "minesystem.saves.stat.impression", "minesystem.saves.stat.ongoing",
            "minesystem.saves.stat.goals", "minesystem.saves.stat.messages",
             "minesystem.saves.impression", "minesystem.saves.summary.title",
             "minesystem.saves.summary.title.default",
            "minesystem.saves.summary.viewAll", "minesystem.saves.summary.empty",
            "minesystem.saves.summary.entry", "minesystem.saves.data.title",
            "minesystem.saves.data.path", "minesystem.saves.data.help",
             "minesystem.saves.radar.scale", "minesystem.saves.radar.highest",
             "minesystem.saves.radar.description",
            "minesystem.saves.delete.title", "minesystem.saves.delete.help",
            "minesystem.saves.delete.protected", "minesystem.saves.continue",
            "minesystem.saves.newNamePlaceholder", "minesystem.saves.removeConfirm",
            "minesystem.saves.error.worldChanged", "minesystem.saves.error.unbound",
            "minesystem.saves.error.createFailed", "minesystem.saves.error.emptyName",
            "minesystem.saves.error.renameFailed", "minesystem.saves.status.currentProtected",
            "minesystem.saves.status.removeFailed", "minesystem.saves.status.enterFailed",
            "minesystem.saves.status.confirmDelete", "minesystem.saves.status.noSlots",
            "minesystem.saves.status.pickFirst", "minesystem.saves.status.lastSlot",
            "minesystem.saves.status.ready", "minesystem.saves.status.created",
            "minesystem.saves.status.createdAndEntered",
            "minesystem.saves.status.renamed", "minesystem.saves.status.removed",
            "minesystem.relationship.unknown", "minesystem.affinity.dimension.closeness",
            "minesystem.affinity.dimension.regard", "minesystem.affinity.dimension.trust",
            "minesystem.affinity.dimension.familiarity", "minesystem.affinity.dimension.curiosity");

    @AfterEach
    void clearViewport() {
        Element.register("canvas", Element::new);
        if (previousLanguage != null) net.minecraft.locale.Language.inject(previousLanguage);
        System.clearProperty("aui.test.viewport.width");
        System.clearProperty("aui.test.viewport.height");
    }

    private static JsonObject language(String locale) throws Exception {
        try (var in = PersonaSavesDomTest.class.getResourceAsStream("/assets/minesystem/lang/" + locale + ".json")) {
            assertNotNull(in, locale);
            return JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8)).getAsJsonObject();
        }
    }

    private static void layout(Document document) {
        document.flushPendingStyleUpdates();
        Document.runWithContext(document, () -> {
            document.commitRenderState();
            com.minesystem.client.ui.AuiDom.commitLayout(document);
        });
    }

    private static void set(Element element, String value) {
        assertNotNull(element);
        AuiDom.setText(element, value);
    }

    private static Persona persona(String id, String publicName, String example) {
        Persona persona = new Persona();
        persona.id = id;
        persona.codename = publicName;
        persona.name = publicName;
        persona.realName = "Mira Secret";
        persona.realNameKana = "秘密のミラ";
        persona.speechExamples = new String[]{example};
        return persona;
    }

    private static void contained(Element child, Element parent, String message) {
        var c = child.getBoundingClientRect();
        var p = parent.getBoundingClientRect();
        assertTrue(c.width > 0 && c.height > 0, message + " has measurable geometry");
        assertTrue(c.left >= p.left - 1 && c.top >= p.top - 1
                        && c.right <= p.right + 1 && c.bottom <= p.bottom + 1,
                message + " is inside its containing panel: child=" + geometry(child) + " parent=" + geometry(parent));
    }

    private static void coveredAtTop(Element texture, Element frame, double aspect, String message) {
        var image = texture.getBoundingClientRect();
        var well = frame.getBoundingClientRect();
        assertTrue(image.width >= well.width - .01 && image.height >= well.height - .01,
                message + " covers the complete art well: image=" + geometry(texture)
                        + " frame=" + geometry(frame));
        assertEquals(aspect, image.width / image.height, .0001,
                message + " keeps the authored source ratio");
        assertEquals(well.top, image.top, .15,
                message + " starts at the top edge for the reference crop");
        assertEquals((well.left + well.right) / 2.0, (image.left + image.right) / 2.0, .15,
                message + " is centered horizontally before overflow clipping");
        assertEquals("flex-start", frame.getComputedStyle().get("align-items"),
                message + " uses top alignment");
        assertEquals("center", frame.getComputedStyle().get("justify-content"),
                message + " centers the crop horizontally");
        assertEquals("hidden", frame.getComputedStyle().get("overflow"),
                message + " clips the overscan inside the art well");
    }

    private static void textFits(Element root, String context) {
        if (root.getChildren().isEmpty()) {
            Text text = Text.of(root);
            var rect = root.getBoundingClientRect();
            if (text.content != null && !text.content.isBlank() && rect.width > 0 && rect.height > 0) {
                if ("INPUT".equals(root.tagName)) {
                    assertTrue(text.lineHeight <= rect.height + 1, context + " input " + root.getAttribute("id")
                            + " has a complete text line: " + rect.height + " needed=" + text.lineHeight);
                    return; // Native text controls scroll their value horizontally instead of wrapping it.
                }
                var wrapped = Text.wrap(root, text);
                assertTrue(wrapped.width() <= rect.width + 1,
                        context + " text width " + wrapped.width() + " <= " + rect.width + ": " + text.content);
                assertTrue(wrapped.lines().size() * text.lineHeight <= rect.height + 1,
                        context + " all text lines fit: height=" + rect.height + " needed="
                                + wrapped.lines().size() * text.lineHeight + " tag=" + root.tagName + ": " + text.content);
            }
        }
        for (Element child : root.getChildren()) textFits(child, context);
    }

    @Test
    void bothLocaleFilesHaveUniqueNonemptyKeysForTheTwoNativeSteps() throws Exception {
        Pattern keyLine = Pattern.compile("\\\"([^\\\"]+)\\\"\\s*:");
        for (String locale : LOCALES) {
            String json = Files.readString(Path.of("src/main/resources/assets/minesystem/lang/" + locale + ".json"));
            Set<String> unique = new HashSet<>();
            Matcher matcher = keyLine.matcher(json);
            while (matcher.find()) assertTrue(unique.add(matcher.group(1)), locale + " duplicate key " + matcher.group(1));
            JsonObject language = language(locale);
            for (String key : UI_KEYS) {
                assertTrue(language.has(key), locale + " missing " + key);
                assertFalse(language.get(key).getAsString().isBlank(), locale + " blank " + key);
            }
        }
    }

    @Test
    void personaGalleryWrapsRealCardsAndKeepsSafeAboutAndConfirmReachable() throws Exception {
        String example = "[e:smile] Mira Secret checked the map and found a safe route. "
                + "The player can choose a goal; I can help split it into practical tasks.";
        Persona selected = persona("observer", "记录者 Observer with an intentionally long public codename", example);
        Persona active = persona("active-persona", "A different current companion", "A short real example.");
        String safeExample = PublicPersonaText.example(example, selected);
        assertFalse(safeExample.contains(selected.realName));
        for (String locale : LOCALES) {
            useLanguage(locale);
            JsonObject lang = language(locale);
            for (int width : List.of(1280, 1000, 640, 360)) {
                Document document = ScreenThemeDomTest.page("personas", width, 800);
                AisysPersonaUi.localize(document);
                AisysPersonaUi.render(document, List.of(selected, active), selected.id, active.id);
                set(document.getElementById("description"), lang.get("minesystem.personas.observer.description").getAsString());
                set(document.getElementById("voice"), safeExample);
                set(document.getElementById("aboutName"), PublicPersonaText.name(selected));
                set(document.getElementById("aboutRole"), lang.get("minesystem.personas.observer.role").getAsString());
                set(document.getElementById("aboutNote"), lang.get("minesystem.personas.hint").getAsString());
                set(document.getElementById("confirm"), String.format(Locale.ROOT,
                        lang.get("minesystem.personas.confirm").getAsString(), PublicPersonaText.name(selected)));
                for (int i = 0; i < document.getElementById("tags").querySelectorAll(".tag").size(); i++) {
                    String key = List.of("minesystem.personas.observer.tag.verify", "minesystem.personas.observer.tag.plan",
                            "minesystem.personas.observer.tag.playerDirection").get(i);
                    set(document.getElementById("tags").querySelectorAll(".tag").get(i), lang.get(key).getAsString());
                }
                layout(document);

                Element cards = document.getElementById("cards");
                Element gallery = document.body.querySelector(".gallery");
                Element about = document.getElementById("about");
                List<Element> items = cards.getChildren();
                assertEquals(3, items.size(), "two actual personas plus one creation placeholder");
                assertEquals(1, cards.querySelectorAll(".placeholder").size());
                assertEquals(2, cards.querySelectorAll(".persona-card").size());
                Element selectedCard = cards.querySelector("[data-id=\"observer\"]");
                Element activeCard = cards.querySelector("[data-id=\"active-persona\"]");
                assertTrue(selectedCard.getAttribute("class").contains("selected"));
                assertTrue(selectedCard.querySelectorAll(".badge.current").isEmpty(), "selection is not activation");
                assertEquals(1, activeCard.querySelectorAll(".badge.current").size());
                assertTrue(cards.querySelectorAll(".placeholder[role=button]").isEmpty());
                assertTrue(cards.querySelectorAll(".placeholder[data-id]").isEmpty());
                for (Element card : items) {
                    contained(card, cards, "gallery card within scrollable content");
                    Element art = card.querySelector(".art");
                    contained(art, card, "portrait art");
                    assertTrue(art.getBoundingClientRect().height > art.getBoundingClientRect().width,
                            "portrait art keeps a tall 3:4-like ratio");
                    textFits(card, locale + " card at " + width);
                }
                textFits(about, locale + " selected-persona explanation at " + width);
                assertEquals(safeExample, document.getElementById("voice").getTextContent());
                assertFalse(cards.getTextContent().contains(selected.realName));
                assertFalse(about.getTextContent().contains(selected.realName));
                assertFalse(about.getTextContent().contains(selected.realNameKana));
                AisysPersonaUi.select(document, List.of(selected, active), active.id);
                layout(document);
                assertSame(activeCard, cards.querySelector("[data-id=\"active-persona\"]"),
                        "preview updates do not replace card nodes or discard an immediate double-click target");
                assertTrue(activeCard.getAttribute("class").contains("selected"));
                assertEquals(PublicPersonaText.name(active), document.getElementById("aboutName").getTextContent());
                var frame = selectedCard.getBoundingClientRect();
                var artFrame = selectedCard.querySelector(".art").getBoundingClientRect();
                var metaFrame = selectedCard.querySelector(".card-meta").getBoundingClientRect();
                for (Element card : items) {
                    assertEquals(frame.width, card.getBoundingClientRect().width, 0.01,
                            "candidate outer widths remain equal with a current badge");
                    assertEquals(frame.height, card.getBoundingClientRect().height, 0.01,
                            "candidate outer heights remain equal with long metadata");
                    assertEquals(artFrame.width, card.querySelector(".art").getBoundingClientRect().width, 0.01,
                            "candidate art widths remain equal across image aspects");
                    assertEquals(artFrame.height, card.querySelector(".art").getBoundingClientRect().height, 0.01,
                            "candidate art heights remain equal across image aspects");
                    assertEquals(metaFrame.height, card.querySelector(".card-meta").getBoundingClientRect().height, 0.01,
                            "candidate metadata spaces remain equal");
                }
                AisysPersonaUi.select(document, List.of(selected, active), selected.id);
                layout(document);
                assertEquals(width <= 760 ? "column" : "row",
                        document.body.querySelector(".persona-view").getComputedStyle().get("flex-direction"));
                if (width < 520) assertTrue(activeCard.getBoundingClientRect().top > selectedCard.getBoundingClientRect().top,
                        "narrow cards wrap at " + width + ": first=" + selectedCard.getBoundingClientRect()
                                + " second=" + activeCard.getBoundingClientRect() + " gallery=" + gallery.getBoundingClientRect());
                else assertTrue(activeCard.getBoundingClientRect().left > selectedCard.getBoundingClientRect().left,
                        "cards use responsive wrapped rows rather than a horizontal strip");

                Element app = document.body.querySelector(".app");
                app.setScrollTop(10000);
                about.setScrollTop(10000);
                layout(document);
                contained(document.getElementById("confirm"), about, "persona confirm action");
                document.disposeLifecycle();
            }
        }
    }

    @Test
    void manyPersonasAndSlotActionsRemainReachableThroughCommittedNativeScrolling(@TempDir Path root) throws Exception {
        for (String locale : LOCALES) {
            useLanguage(locale);
            for (int width : List.of(1280, 1000, 640, 360)) {
                Document personas = ScreenThemeDomTest.page("personas", width, 720);
                AisysPersonaUi.localize(personas);
                // Keep enough real cards to force a genuine native overflow at
                // the wide desktop width as well as at narrow widths. The
                // assertion below still verifies the final card after scroll.
                List<Persona> catalogue = java.util.stream.IntStream.range(0, 20)
                        .mapToObj(i -> persona("persona-" + i, "Companion " + i, "A real saved example.")).toList();
                AisysPersonaUi.render(personas, catalogue, catalogue.get(0).id, "");
                layout(personas);
                Element lastCard = personas.getElementById("cards").getChildren().get(catalogue.size() - 1);
                assertEquals(catalogue.size(), personas.getElementById("cards").querySelectorAll(".persona-card").size());
                assertTrue(lastCard.getBoundingClientRect().bottom > 720, "many cards genuinely overflow the viewport at "
                        + width + ": last=" + geometry(lastCard) + " first="
                        + geometry(personas.getElementById("cards").getChildren().get(0))
                        + " cards=" + geometry(personas.getElementById("cards"))
                        + " gallery=" + geometry(personas.body.querySelector(".gallery")));
                revealAndCheck(personas, lastCard, "last real persona at " + width);
                textFits(lastCard, locale + " final persona");
                AisysPersonaUi.select(personas, catalogue, catalogue.get(catalogue.size() - 1).id);
                layout(personas);
                assertEquals(catalogue.get(catalogue.size() - 1).codename,
                        personas.getElementById("aboutName").getTextContent());
                revealAndCheck(personas, personas.getElementById("confirm"), "persona confirmation at " + width);
                personas.disposeLifecycle();

                Document saves = ScreenThemeDomTest.page("saves", width, 720);
                AisysSavesUi.localize(saves);
                Persona persona = catalogue.get(0);
                AisysSavesUi.setPersona(saves, persona);
                AisysSavesUi.setPersonaNote(saves, persona.codename);
                List<CompanionSlot> slots = java.util.stream.IntStream.range(0, 16)
                        .mapToObj(i -> new CompanionSlot("slot-" + i, "Saved route " + i,
                                root.resolve("world/real-persona/" + "long-directory/".repeat(5) + i).toFile(), 0)).toList();
                CompanionSlot selected = slots.get(15);
                AisysSavesUi.renderList(saves, slots, selected.id(), slots.get(0).id());
                AisysSavesUi.showSlot(saves, selected, persona, null, null, null, false, false);
                layout(saves);
                Element enter = saves.getElementById("activate");
                Element detailHead = saves.body.querySelector(".detail-head");
                assertSame(detailHead, enter.parentElement,
                        "the one guarded entry control belongs directly to the detail header");
                assertSame(detailHead, saves.getElementById("currentBadge").parentElement,
                        "the current badge remains in the detail header beside the slot id");
                List<Element> headChildren = detailHead.getChildren();
                assertTrue(headChildren.indexOf(saves.getElementById("slotName"))
                                < headChildren.indexOf(saves.getElementById("slotId"))
                                && headChildren.indexOf(saves.getElementById("slotId"))
                                < headChildren.indexOf(saves.getElementById("currentBadge"))
                                && headChildren.indexOf(saves.getElementById("currentBadge"))
                                < headChildren.indexOf(enter),
                        "name, id, current badge, spacer, and enter stay in reference order");
                assertEquals(1, detailHead.querySelectorAll("#activate").size(),
                        "the detail header owns exactly one guarded entry control");
                assertEquals(1, saves.body.querySelectorAll("#activate").size());
                assertEquals(net.minecraft.network.chat.Component.translatable("minesystem.saves.activate").getString(),
                        enter.getTextContent());
                revealAndCheck(saves, saves.getElementById("slots").getChildren().get(15), "last owned slot at " + width);
                for (String id : List.of("newSlotName", "create", "activate", "impression", "dataPath", "remove")) {
                    revealAndCheck(saves, saves.getElementById(id), id + " at " + width);
                    textFits(saves.getElementById(id), locale + " reachable " + id);
                }
                assertEquals(selected.dir().getAbsolutePath(), saves.getElementById("dataPath").getAttribute("title"));
                assertTrue(saves.getElementById("dataPath").getTextContent().contains(selected.dir().getName()));
                saves.disposeLifecycle();
            }
        }
    }

    private static void revealAndCheck(Document document, Element target, String context) {
        // Use the same ancestor reveal route as local keyboard navigation, then advance the native scroll model.
        Document.runWithContext(document, () -> {
            for (Element parent = target.parentElement; parent != null; parent = parent.parentElement) {
                String overflow = parent.getComputedStyle().get("overflow-y");
                if (!"auto".equals(overflow) && !"scroll".equals(overflow)) continue;
                AuiDom.reveal(parent, target);
                for (int frame = 0; frame < 2048; frame++) if (!document.stepScrollRender()) break;
                layout(document);
            }
        });
        var rect = target.getBoundingClientRect();
        var viewport = document.getViewportSize();
        assertTrue(rect.width > 0 && rect.height > 0 && rect.left >= -1 && rect.right <= viewport.width() + 1
                        && rect.top >= -1 && rect.bottom <= viewport.height() + 1,
                context + " is visible in the actual viewport: " + geometry(target) + " viewport="
                        + viewport.width() + "," + viewport.height() + " body=" + geometry(document.body));
        for (Element parent = target.parentElement; parent != null; parent = parent.parentElement) {
            String overflow = parent.getComputedStyle().get("overflow-y");
            if ("auto".equals(overflow) || "scroll".equals(overflow) || "hidden".equals(overflow))
                contained(target, parent, context + " within " + parent.getAttribute("class"));
        }
    }

    private static String geometry(Element element) {
        var r = element.getBoundingClientRect();
        return r.left + "," + r.top + "," + r.width + "," + r.height;
    }

    @Test
    void singlePersonaGetsOneInertPlaceholderAndSelectionFrameUsesAmber() throws Exception {
        Document document = ScreenThemeDomTest.page("personas", 360, 700);
        Persona selected = persona("observer", "观察者", "Mira Secret can help check the route.");
        AisysPersonaUi.render(document, List.of(selected), selected.id, "");
        layout(document);
        Element cards = document.getElementById("cards");
        assertEquals(2, cards.getChildren().size());
        assertEquals(1, cards.querySelectorAll(".placeholder").size());
        Element selectedVisual = cards.querySelector(".selected .persona-card-visual");
        assertNotNull(selectedVisual);
        assertEquals(0xFFD9A441, Box.of(selectedVisual).getBorderLeftSide().color().getValue());
        assertTrue(cards.querySelectorAll(".placeholder[role=button]").isEmpty());
        assertTrue(cards.querySelectorAll(".placeholder[data-id]").isEmpty());
        document.disposeLifecycle();
    }

    @Test
    void savesProjectionShowsOwnedRowsUnknownStatsReadOnlyImpressionAndDisabledProtection(
            @TempDir Path root) throws Exception {
        for (String locale : LOCALES) {
            useLanguage(locale);
            JsonObject lang = language(locale);
            for (int width : List.of(1280, 640, 360)) {
                Document document = ScreenThemeDomTest.page("saves", width, 800);
                AisysSavesUi.localize(document);
                Persona persona = persona("observer", "Observer", "A real example.");
                AisysSavesUi.setPersona(document, persona);
                AisysSavesUi.setPersonaNote(document, PublicPersonaText.name(persona));
                File firstDir = root.resolve("world-slot-one").toFile();
                File secondDir = root.resolve("world-slot-two").toFile();
                CompanionSlot current = new CompanionSlot("slot-one", "Current slot", firstDir, 1_700_000_000_000L);
                CompanionSlot selected = new CompanionSlot("slot-two", "A deliberately long selected save name", secondDir, 0L);
                AisysSavesUi.renderList(document, List.of(current, selected), selected.id(), current.id());
                AisysSavesUi.showSlot(document, selected, persona, null, null, null, false, false);
                set(document.getElementById("labelOngoing"), lang.get("minesystem.saves.stat.ongoing").getAsString());
                set(document.getElementById("labelGoals"), lang.get("minesystem.saves.stat.goals").getAsString());
                set(document.getElementById("labelMessages"), lang.get("minesystem.saves.stat.messages").getAsString());
                set(document.getElementById("dataTitle"), lang.get("minesystem.saves.data.title").getAsString());
                layout(document);

                Element rows = document.getElementById("slots");
                assertEquals(2, rows.querySelectorAll(".slot-row").size());
                assertEquals(net.minecraft.network.chat.Component.translatable("minesystem.saves.slotCount", 2).getString(),
                        document.getElementById("slotCount").getTextContent());
                Element currentRow = rows.querySelector("[data-id=\"slot-one\"]");
                Element selectedRow = rows.querySelector("[data-id=\"slot-two\"]");
                String never = net.minecraft.network.chat.Component.translatable("minesystem.saves.neverEntered").getString();
                String neverDate = net.minecraft.network.chat.Component.translatable("minesystem.saves.lastEntered", never).getString();
                assertTrue(selectedRow.getTextContent().contains(neverDate), "never-entered state is not fabricated as a date");
                assertEquals(1, currentRow.querySelectorAll(".badge.current").size());
                assertEquals(0, selectedRow.querySelectorAll(".badge.current").size());
                assertTrue(selectedRow.getAttribute("class").contains("selected"));
                assertEquals(secondDir.getAbsolutePath(), document.getElementById("dataPath").getAttribute("title"));
                assertEquals(net.minecraft.network.chat.Component.translatable("minesystem.saves.data.path",
                        secondDir.getName()).getString(), document.getElementById("dataPath").getTextContent());
                assertEquals(selected.name(), AisysSavesUi.readName(document));
                assertEquals(selected.id(), document.getElementById("slotId").getTextContent());
                assertEquals(1, document.body.querySelector(".detail-head").querySelectorAll("#slotName").size(),
                        "the editable name remains the single detail-head control");
                assertTrue(document.getElementById("slotName").getInlineStylePropertyValue("width").endsWith("em"),
                        "the inline name width follows the visible code-point length");
                assertTrue(document.getElementById("summaryTitle").getTextContent()
                                .contains(PublicPersonaText.name(persona)),
                        "the impression summary identifies the selected public persona");
                assertEquals(net.minecraft.network.chat.Component.translatable("minesystem.saves.personaNote",
                        PublicPersonaText.name(persona)).getString(), document.getElementById("personaNote").getTextContent());
                assertFalse(document.getElementById("newSlotName").getAttribute("placeholder").isBlank());
                assertFalse(document.getElementById("impressionSummary").getAttribute("class").contains("summary-line"));
                assertTrue(document.getElementById("impressionSummary").getAttribute("class").contains("empty"));
                assertTrue(document.getElementById("miniFive").querySelectorAll(".mini-dim").isEmpty(),
                        "missing relationship state is unknown, not five fabricated values");
                String unknown = net.minecraft.network.chat.Component.translatable("minesystem.relationship.unknown").getString();
                Element impressionMini = document.getElementById("impressionMini");
                assertTrue(impressionMini.getTextContent().contains(
                                document.getElementById("labelImpression").getTextContent()),
                        "the compact impression stat keeps its visible label");
                assertEquals(unknown, document.getElementById("miniRadarCopy").getTextContent());
                assertTrue(impressionMini.getTextContent().contains(unknown),
                        "the unknown relationship state remains visible in the first stat");
                assertEquals(unknown, document.getElementById("ongoingTasks").getTextContent());
                assertEquals(unknown, document.getElementById("completedGoals").getTextContent());
                assertEquals(unknown, document.getElementById("messages").getTextContent());
                assertEquals(width <= 760 ? "column" : "row",
                        document.body.querySelector(".saves-view").getComputedStyle().get("flex-direction"));
                assertTrue(document.getElementById("detailContent").getBoundingClientRect().height > 0);
                textFits(document.body.querySelector(".saves-view"), locale + " saves at " + width);

                AisysSavesUi.showSlot(document, current, persona, null, null, null, true, true);
                layout(document);
                assertTrue(document.getElementById("remove").hasAttribute("disabled"), "current/last deletion is disabled");
                assertEquals("flex", document.getElementById("currentBadge").getComputedStyle().get("display"));
                assertTrue(document.getElementById("activate").hasAttribute("disabled"),
                        "the slot already in use cannot be switched to again");
                assertTrue(document.getElementById("activate").getTextContent().equals(
                        net.minecraft.network.chat.Component.translatable("minesystem.saves.continue").getString()));

                AisysSavesUi.renderList(document, List.of(), "", "");
                AisysSavesUi.showSlot(document, null, persona, null, null, null, false, true);
                layout(document);
                assertEquals("flex", document.getElementById("emptyDetail").getComputedStyle().get("display"));
                assertEquals("none", document.getElementById("detailContent").getComputedStyle().get("display"));
                assertTrue(document.getElementById("remove").hasAttribute("disabled"));
                assertTrue(document.getElementById("activate").hasAttribute("disabled"));
                document.disposeLifecycle();
            }
        }
    }

    @Test
    void productionRoutesRemainPreviewOnlyUntilExplicitEntryAndProtectStaleMutations() throws Exception {
        String personaScreen = Files.readString(Path.of("src/main/java/com/minesystem/client/AisysPersonaScreen.java"));
        String savesScreen = Files.readString(Path.of("src/main/java/com/minesystem/client/AisysSavesScreen.java"));
        String affinityScreen = Files.readString(Path.of("src/main/java/com/minesystem/client/AisysAffinityScreen.java"));
        assertTrue(personaScreen.contains("openAfterApiVerification()"));
        String reopen = savesScreen.substring(savesScreen.indexOf("public static void reopen()"),
                savesScreen.indexOf("@Override", savesScreen.indexOf("public static void reopen()")));
        assertTrue(reopen.contains("slots.personaOf(slots.active())"),
                "the actual reopen route derives the persisted active owner, not a stale static observer default");
        assertTrue(reopen.contains("personaId = currentOwner == null ? \"observer\" : currentOwner"));
        assertTrue(reopen.contains("new AisysSavesScreen()"));
        assertFalse(reopen.contains("activate("), "reopening is inspection, not runtime activation");
        assertTrue(personaScreen.contains("AisysSavesScreen.openForPersona(id)"), "card preview routes to slot selection");
        assertTrue(personaScreen.contains("AisysSavesScreen.openForPersona(selectedId)"), "confirm routes without activation");
        assertFalse(personaScreen.contains("context.activate("), "step one cannot activate runtime state");
        assertTrue(savesScreen.contains("slots.slotsFor(personaId)"));
        assertTrue(savesScreen.contains("slots.initialSelectionFor(personaId)"));
        assertTrue(savesScreen.contains("CompanionState.loadReadOnly(selected.dir(), selected.id(), personaId)"));
        assertTrue(savesScreen.contains("AisysAffinityScreen.openInspection(selected.dir(), worldKey, selected.id(), personaId)"));
        assertTrue(savesScreen.contains("bindingCurrent(document, context, slots, boundWorldKey)"));
        assertTrue(savesScreen.contains("if (isProtected(slots, selected))"));
        assertTrue(savesScreen.contains("deleteArmExpiresAt = now + 4000L"));
        assertTrue(savesScreen.contains("context.activate(slot.id())"), "activation remains explicit at enter()");
        assertTrue(savesScreen.contains("compositionstart"));
        assertTrue(savesScreen.contains("\"Escape\".equals(key.key)"));
        assertTrue(personaScreen.contains("cards.addEventListener(\"click\""), "single click changes only the preview");
        assertTrue(personaScreen.contains("cards.addEventListener(\"dblclick\""), "double click advances to slots");
        assertTrue(personaScreen.contains("AisysPersonaUi.select(document, personas, selectedId)"),
                "selection refreshes in place without activating the runtime");
        assertTrue(savesScreen.contains("Element back = AisysSavesUi.byId(document, \"back\")"));
        assertTrue(savesScreen.contains("Element change = AisysSavesUi.byId(document, \"changePersona\")"));
        assertTrue(savesScreen.contains("AisysPersonaScreen.openForPersona(personaId)"),
                "back/change keeps the inspected persona without activating it");
        assertTrue(savesScreen.contains("name.addEventListener(\"blur\""));
        assertTrue(savesScreen.contains("slots.rename(slotId, value)"));
        assertTrue(affinityScreen.contains("expectedWorldKey") || affinityScreen.contains("worldKey"),
                "inspection navigation continues to bind its world and slot context");
    }
    @Test
    void readOnlySlotPreviewShowsPersistedStatsAndRedactedImpressionWithoutWrites(@TempDir Path root) throws Exception {
        Path slotDir = root.resolve("slot-projected");
        Files.createDirectories(slotDir);
        Files.writeString(slotDir.resolve("slot.json"), "{\"id\":\"slot-projected\",\"persona\":\"observer\","
                + "\"affinity\":{\"closeness\":10,\"regard\":20,\"trust\":-30,\"familiarity\":40,\"curiosity\":50},"
                + "\"affinityLog\":[{\"dimension\":\"trust\",\"delta\":1,\"reason\":\"Mira Secret helped verify the route\"}]}",
                StandardCharsets.UTF_8);
        Files.writeString(slotDir.resolve("chat.jsonl"), String.join(System.lineSeparator(),
                "{\"role\":\"user\",\"ts\":100,\"content\":\"hello\"}",
                "{\"role\":\"assistant\",\"ts\":200,\"content\":\"reply\"}",
                "{\"role\":\"system\",\"ts\":300,\"content\":\"not a chat message\"}")
                + System.lineSeparator(), StandardCharsets.UTF_8);
        Files.writeString(slotDir.resolve("quests.json"), "[{\"id\":\"active\",\"status\":\"active\",\"steps\":[]},"
                + "{\"id\":\"settled\",\"status\":\"done\",\"doneAt\":10,\"steps\":[]},"
                + "{\"id\":\"abandoned\",\"status\":\"abandoned\",\"abandonedAt\":20,\"steps\":[]}]",
                StandardCharsets.UTF_8);
        Files.writeString(slotDir.resolve("goals.json"), "{\"completed\":[\"g1\",\"g2\"]}", StandardCharsets.UTF_8);
        Map<String, String> before = snapshot(slotDir);
        var slotModifiedAt = Files.getLastModifiedTime(slotDir.resolve("slot.json"));
        var questsModifiedAt = Files.getLastModifiedTime(slotDir.resolve("quests.json"));

        CompanionSlot slot = new CompanionSlot("slot-projected", "Projected slot", slotDir.toFile(), 0L);
        Persona persona = persona("observer", "Observer", "A real speech example.");
        CompanionState state = CompanionState.loadReadOnly(slotDir.toFile(), slot.id(), "observer");
        assertNotNull(state);
        CompanionState.InspectionStats stats = CompanionState.inspectionStatsReadOnly(slotDir.toFile());
        assertEquals(2, stats.messageCount());
        assertEquals(1, stats.completedTasks());
        assertEquals(2, stats.completedGoals());
        assertEquals(1, CompanionState.ongoingTasksReadOnly(slotDir.toFile()));
        for (String locale : LOCALES) for (int width : List.of(360, 520, 640)) {
            useLanguage(locale);
            String unknown = net.minecraft.network.chat.Component.translatable(
                    "minesystem.relationship.unknown").getString();
            Document document = ScreenThemeDomTest.page("saves", width, 800);
            AisysSavesUi.localize(document);
            AisysSavesUi.setPersona(document, persona);
            AisysSavesUi.setPersonaNote(document, PublicPersonaText.name(persona));
            AisysSavesUi.showSlot(document, slot, persona, state, stats,
                    CompanionState.ongoingTasksReadOnly(slotDir.toFile()), false, false);
            layout(document);
            Element radar = document.getElementById("miniFive").querySelector(".mini-radar");
            assertNotNull(radar, "stored affinity is rendered as a native canvas radar");
            var canvas = assertInstanceOf(com.sighs.apricityui.element.Canvas.class, radar);
            var surface = canvas.getSurface();
            assertNotNull(surface, "the production-created canvas owns a real drawn surface");
            int painted = 0;
            for (int y = 0; y < surface.getHeight(); y++)
                for (int x = 0; x < surface.getWidth(); x++)
                    if ((surface.getRGB(x, y) >>> 24) > 16) painted++;
            assertTrue(painted > 100, "the production render path paints the five-axis chart");
            Element host = document.getElementById("miniFive");
            contained(radar, host, locale + " radar at " + width);
            contained(host.querySelector(".radar-copy"), host, locale + " radar copy at " + width);
            contained(host, document.body.querySelector(".impression-stat"), locale + " impression card at " + width);
            revealAndCheck(document, radar, locale + " real radar reachable at " + width);
            assertEquals("closeness=10;regard=20;trust=0;familiarity=40;curiosity=50",
                    radar.getAttribute("data-values"));
            assertTrue(radar.getAttribute("aria-label").contains("Closeness: +10")
                            || radar.getAttribute("aria-label").contains("亲近: +10"),
                    "canvas alt text carries the real first dimension");
            assertFalse(radar.getAttribute("aria-label").contains("-30"),
                    "canvas alt text uses the floored read-only projection, not the persisted legacy negative");
            assertEquals("1", document.getElementById("ongoingTasks").getTextContent());
            assertEquals("2", document.getElementById("completedGoals").getTextContent());
            assertEquals("2", document.getElementById("messages").getTextContent());
            String summary = document.getElementById("impressionSummary").getTextContent();
            assertTrue(summary.contains("[private name]"), "persisted evidence is redacted before display");
            assertFalse(summary.contains(persona.realName));
            assertEquals(before, snapshot(slotDir), "read-only preview preserves every inspected file byte");
            assertEquals(slotModifiedAt, Files.getLastModifiedTime(slotDir.resolve("slot.json")));
            assertEquals(questsModifiedAt, Files.getLastModifiedTime(slotDir.resolve("quests.json")));
            AisysSavesUi.showSlot(document, slot, persona, null, null, null, false, false);
            layout(document);
            assertTrue(document.getElementById("miniFive").querySelector(".mini-radar") == null,
                    "switching to an unknown snapshot clears the previous canvas");
            assertEquals(unknown, document.getElementById("miniRadarCopy").getTextContent());
            assertTrue(document.getElementById("miniFive").getTextContent().contains(unknown),
                    "switching to an unknown snapshot keeps the state visible beside the radar slot");
            document.disposeLifecycle();
        }
    }
    private static Map<String, String> snapshot(Path root) throws Exception {
        Map<String, String> result = new java.util.LinkedHashMap<>();
        try (var paths = Files.walk(root)) {
            for (Path path : paths.filter(Files::isRegularFile).sorted().toList()) {
                result.put(root.relativize(path).toString(),
                        java.util.Base64.getEncoder().encodeToString(Files.readAllBytes(path)));
            }
        }
        return result;
    }
}
