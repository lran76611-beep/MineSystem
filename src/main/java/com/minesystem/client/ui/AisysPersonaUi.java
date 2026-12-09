package com.minesystem.client.ui;

import com.minesystem.avatar.AisysPortrait;
import com.minesystem.persona.Persona;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import net.minecraft.network.chat.Component;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;

import java.util.List;

/** Safe, display-only projection for the native persona selection step. */
@OnlyIn(Dist.CLIENT)
public final class AisysPersonaUi {
    // The Opus reference is compact at GUI scale 2: about 130 CSS px wide by
    // 200 CSS px tall. Keep the art frame and metadata fixed so every card,
    // including the inert N+1 position, remains the same size.
    private static final int CARD_BORDER = 1;
    private static final int CARD_PADDING = 4;
    private static final int CARD_META_HEIGHT = 35;
    private static final int ART_MAX_HEIGHT = 155;
    public static final String CARDS_ID = "cards";
    public static final String HINT_ID = "aboutNote";
    public static final String ERROR_ID = "error";
    public static final String ABOUT_NAME_ID = "aboutName";
    public static final String ABOUT_ROLE_ID = "aboutRole";
    public static final String DESCRIPTION_ID = "description";
    public static final String VOICE_ID = "voice";
    public static final String TAGS_ID = "tags";

    private AisysPersonaUi() { }

    public static Element byId(Document document, String id) {
        if (document == null || document.isDisposed()) return null;
        return document.getElementById(id);
    }

    public static void localize(Document document) {
        installKeyboardNavigation(document);
        setTranslated(document, "pageTitle", "minesystem.personas.title");
        setTranslated(document, "stepOneText", "minesystem.personas.step.choose");
        setTranslated(document, "stepTwoText", "minesystem.personas.step.slots");
        setTranslated(document, "voiceLabel", "minesystem.personas.voiceLabel");
        setTranslated(document, "aboutNote", "minesystem.personas.hint");
        setAriaTranslated(document, "close", "minesystem.personas.close");
        setAriaTranslated(document, "stepper", "minesystem.personas.stepper.label");
    }

    private static void setTranslated(Document document, String id, String key, Object... args) {
        Element element = byId(document, id);
        if (element != null) AuiDom.setText(element, Component.translatable(key, args).getString());
    }
    private static void setAriaTranslated(Document document, String id, String key) {
        Element element = byId(document, id);
        if (element != null) element.setAttribute("aria-label", Component.translatable(key).getString());
    }

    private static void setLiteral(Document document, String id, String value) {
        Element element = byId(document, id);
        if (element != null) AuiDom.setText(element, value);
    }

    /** Existing callers that only need card names remain source-compatible. */
    public static void render(Document document, List<Persona> personas, String selectedId) {
        render(document, personas, selectedId, "");
    }

    public static void render(Document document, List<Persona> personas, String selectedId,
                              String currentPersonaId) {
        render(document, personas, selectedId, currentPersonaId, persona -> {
            String source = AisysPortrait.textureSrcFor(persona);
            return source == null ? null : new PreviewArt(source, AisysPortrait.chooserAspect(persona));
        });
    }

    record PreviewArt(String source, double aspect) { }

    /** The geometry path is shared with headless tests; only the GPU upload is replaced there. */
    static void render(Document document, List<Persona> personas, String selectedId,
                       String currentPersonaId, java.util.function.Function<Persona, PreviewArt> portraits) {
        Element cards = byId(document, CARDS_ID);
        if (cards == null) return;
        List<Persona> safePersonas = personas == null ? List.of() : personas.stream()
                .filter(persona -> persona != null && persona.id != null).toList();
        int width = cardWidth(document);
        int artWidth = Math.max(1, width - 2 * (CARD_BORDER + CARD_PADDING));
        // The common area keeps one compact portrait frame for every source.
        // Opus fills that frame with a top-aligned cover crop: the source ratio
        // remains untouched while the art well clips only the excess sides or
        // bottom.  This also keeps tall, wide, square, and extreme portraits
        // visually comparable instead of shrinking wide images to a sliver.
        int artHeight = ART_MAX_HEIGHT;
        int cardHeight = artHeight + CARD_META_HEIGHT + (CARD_BORDER + CARD_PADDING) * 2;
        Document.runWithContext(document, () -> {
            cards.setTextContent("");
            for (Persona persona : safePersonas) {
                if (persona == null || persona.id == null) continue;
                boolean selected = persona.id.equals(selectedId);
                Element card = AuiDom.create(document, "button", "card persona-card" + (selected ? " selected" : ""));
                card.setAttribute("type", "button");
                card.setAttribute("tabindex", "0");
                card.setAttribute("data-id", persona.id);
                card.setAttribute("role", "button");
                card.setAttribute("aria-pressed", Boolean.toString(selected));
                card.setInlineStyleProperty("width", width + "px");
                card.setInlineStyleProperty("height", cardHeight + "px");
                // The button is a stable hit box. The visual wrapper below owns
                // the painted frame and is the only node lifted by feedback.
                card.setInlineStyleProperty("border-width", "0px");
                card.setInlineStyleProperty("border-color", "transparent");
                card.setInlineStyleProperty("box-shadow", "none");

                Element visual = AuiDom.create(document, "div", "persona-card-visual");
                visual.setInlineStyleProperty("width", width + "px");
                visual.setInlineStyleProperty("height", cardHeight + "px");
                visual.setInlineStyleProperty("border-width", CARD_BORDER + "px");
                visual.setInlineStyleProperty("border-color", selected ? "var(--amber)" : "var(--aisys-edge)");

                Element bookmark = AuiDom.create(document, "span", "bookmark");
                bookmark.setAttribute("aria-hidden", "true");
                Element art = AuiDom.create(document, "div", "art");
                art.setInlineStyleProperty("width", artWidth + "px");
                art.setInlineStyleProperty("height", artHeight + "px");
                PreviewArt preview = portraits.apply(persona);
                if (preview == null || preview.source() == null || !Double.isFinite(preview.aspect())
                        || preview.aspect() <= 0) {
                    Element noArt = AuiDom.create(document, "span", "empty");
                    noArt.setTextContent(Component.translatable("minesystem.personas.noArt").getString());
                    art.appendChild(noArt);
                } else {
                    // Fill the common art area without stretching.  The flex
                    // rule for persona art places this larger texture at the
                    // top and centers it horizontally; .art clips the excess.
                    double previewWidth = Math.max(artWidth, artHeight * preview.aspect());
                    double previewHeight = Math.max(artHeight, artWidth / preview.aspect());
                    Element texture = AuiDom.create(document, "texture", null);
                    texture.setAttribute("src", preview.source());
                    texture.setInlineStyleProperty("width", previewWidth + "px");
                    texture.setInlineStyleProperty("height", previewHeight + "px");
                    art.appendChild(texture);
                }
                Element meta = AuiDom.create(document, "div", "card-meta");
                Element nameLine = AuiDom.create(document, "div", "card-name-line");
                Element name = AuiDom.create(document, "span", "card-name");
                name.setTextContent(PublicPersonaText.name(persona));
                nameLine.appendChild(name);
                if (persona.id.equals(currentPersonaId)) {
                    Element badge = AuiDom.create(document, "span", "badge current");
                    AisysSavesUi.currentBadge(document, badge,
                            Component.translatable("minesystem.personas.current").getString());
                    nameLine.appendChild(badge);
                }
                Element roleLabel = AuiDom.create(document, "span", "card-role");
                roleLabel.setTextContent(role(persona));
                meta.appendChild(nameLine);
                meta.appendChild(roleLabel);
                meta.setInlineStyleProperty("height", CARD_META_HEIGHT + "px");
                visual.appendChild(bookmark);
                visual.appendChild(art);
                visual.appendChild(meta);
                card.appendChild(visual);
                cards.appendChild(card);
                PersonaCardFeedback.bind(document, card);
            }
            // Keep one creation affordance after the real catalogue; do not manufacture four positions.
            for (int i = safePersonas.size(); i < safePersonas.size() + 1; i++) {
                Element placeholder = AuiDom.create(document, "div", "card placeholder");
                placeholder.setAttribute("aria-hidden", "true");
                placeholder.setInlineStyleProperty("width", width + "px");
                placeholder.setInlineStyleProperty("height", cardHeight + "px");
                placeholder.setInlineStyleProperty("border-width", CARD_BORDER + "px");
                Element art = AuiDom.create(document, "div", "art");
                art.setInlineStyleProperty("width", artWidth + "px");
                art.setInlineStyleProperty("height", artHeight + "px");
                Element empty = AuiDom.create(document, "span", "empty");
                empty.setTextContent(Component.translatable("minesystem.personas.placeholder").getString());
                art.appendChild(empty);
                Element meta = AuiDom.create(document, "div", "card-meta");
                Element name = AuiDom.create(document, "span", "card-name");
                name.setTextContent(Component.translatable("minesystem.personas.placeholderTitle").getString());
                Element roleLabel = AuiDom.create(document, "span", "card-role");
                roleLabel.setTextContent(" ");
                meta.appendChild(name);
                meta.appendChild(roleLabel);
                meta.setInlineStyleProperty("height", CARD_META_HEIGHT + "px");
                placeholder.appendChild(art);
                placeholder.appendChild(meta);
                cards.appendChild(placeholder);
            }
            AuiDom.childrenChanged(cards);
        });
        renderAbout(document, safePersonas.stream().filter(p -> p != null && p.id != null
                && p.id.equals(selectedId)).findFirst().orElse(null));
    }

    /** Update the current preview without replacing card nodes, preserving native double-clicks. */
    public static void select(Document document, List<Persona> personas, String selectedId) {
        Element cards = byId(document, CARDS_ID);
        if (cards != null) {
            for (Element card : cards.getChildren()) {
                if (!card.hasAttribute("data-id")) continue;
                boolean selected = java.util.Objects.equals(selectedId, card.getAttribute("data-id"));
                card.setAttribute("class", "card persona-card" + (selected ? " selected" : ""));
                card.setAttribute("aria-pressed", Boolean.toString(selected));
                card.setInlineStyleProperty("border-width", "0px");
                card.setInlineStyleProperty("border-color", "transparent");
                card.setInlineStyleProperty("box-shadow", "none");
                Element visual = card.querySelector(".persona-card-visual");
                if (visual != null) {
                    visual.setInlineStyleProperty("border-width", CARD_BORDER + "px");
                    visual.setInlineStyleProperty("border-color", selected ? "var(--amber)" : "var(--aisys-edge)");
                }
                PersonaCardFeedback.refresh(document, card);
            }
        }
        Persona selected = personas == null ? null : personas.stream()
                .filter(persona -> persona != null && java.util.Objects.equals(selectedId, persona.id))
                .findFirst().orElse(null);
        renderAbout(document, selected);
    }

    private static int cardWidth(Document document) {
        double viewport = 0;
        try {
            var size = document.getViewportSize();
            if (size != null) viewport = size.width();
        } catch (Throwable ignored) { }
        if (viewport <= 0) return 130;
        double available = viewport * (viewport <= 760 ? 1 : .68) - 48;
        // Keep the reference card width stable while allowing the flex gallery
        // to wrap naturally at narrow viewports.
        int columns = viewport >= 1120 ? 5 : viewport > 760 ? 4 : viewport >= 520 ? 3 : 2;
        int candidate = (int) Math.floor((available - (columns - 1) * 10) / columns);
        return Math.max(120, Math.min(130, candidate));
    }

    private static String role(Persona persona) {
        return Component.translatable(personaKey(persona, "role", "minesystem.personas.role.unavailable")).getString();
    }

    /**
     * A built-in persona's own language key, {@code minesystem.personas.<id>.<suffix>}, when
     * the language files have it; otherwise {@code fallback}. Player-written personas have no
     * such key and get the generic text.
     */
    public static String personaKey(Persona persona, String suffix, String fallback) {
        if (persona == null || persona.id == null || !persona.id.matches("[a-z0-9_]+")) return fallback;
        String key = "minesystem.personas." + persona.id + "." + suffix;
        return com.minesystem.knowledge.ReceiptText.t(key).equals(key) ? fallback : key;
    }

    /** The tag keys a built-in persona ships: the observer's named ones, or numbered tag.1..tag.6. */
    static List<String> tagKeys(Persona persona) {
        if (persona == null || persona.id == null) return List.of();
        if ("observer".equals(persona.id)) return List.of("minesystem.personas.observer.tag.verify",
                "minesystem.personas.observer.tag.plan", "minesystem.personas.observer.tag.playerDirection");
        java.util.ArrayList<String> keys = new java.util.ArrayList<>();
        for (int i = 1; i <= 6; i++) {
            String key = personaKey(persona, "tag." + i, null);
            if (key == null) break;
            keys.add(key);
        }
        return keys;
    }

    /** Public voice line for the persona detail card: prefers speechExamples, falling back to speechScenes. */
    static String sampleVoice(Persona persona) {
        if (persona == null) return "";
        if (persona.speechExamples != null) {
            for (String raw : persona.speechExamples) {
                String clean = PublicPersonaText.example(raw, persona);
                if (!clean.isBlank()) return clean;
            }
        }
        if (persona.speechScenes != null) {
            for (Persona.SpeechScene scene : persona.speechScenes) {
                if (scene == null || scene.line == null || scene.line.isBlank()) continue;
                String clean = PublicPersonaText.example(scene.line, persona);
                if (!clean.isBlank()) return clean;
            }
        }
        return "";
    }

    private static void renderAbout(Document document, Persona persona) {
        String name = PublicPersonaText.name(persona);
        setLiteral(document, ABOUT_NAME_ID, name);
        setTranslated(document, ABOUT_ROLE_ID, personaKey(persona, "role", "minesystem.personas.role.unavailable"));
        String example = sampleVoice(persona);
        setLiteral(document, VOICE_ID, example.isBlank()
                ? Component.translatable("minesystem.personas.exampleUnavailable").getString() : example);
        setTranslated(document, DESCRIPTION_ID, personaKey(persona, "description",
                "minesystem.personas.description.unavailable"));
        setTranslated(document, HINT_ID, "minesystem.personas.hint");
        setTranslated(document, "confirm", "minesystem.personas.confirm", name);
        Element tags = byId(document, TAGS_ID);
        if (tags != null) {
            Document.runWithContext(document, () -> {
                tags.setTextContent("");
                for (String key : tagKeys(persona)) {
                    Element tag = AuiDom.create(document, "span", "tag");
                    tag.setTextContent(Component.translatable(key).getString());
                    tags.appendChild(tag);
                }
                AuiDom.childrenChanged(tags);
            });
        }
    }

    /** AUI's native host has no tab traversal; keep keyboard navigation local to these two pages. */
    public static void installKeyboardNavigation(Document document) {
        if (document == null || document.body == null || document.body.hasAttribute("data-persona-keys")) return;
        document.body.setAttribute("data-persona-keys", "true");
        document.addEventListener("keydown", event -> {
            if (document.isDisposed() || !(event instanceof com.sighs.apricityui.event.KeyEvent key)
                    || key.repeat || event.defaultPrevented) return;
            Element focused = document.getFocusedElement();
            if ("Tab".equals(key.key)) {
                List<Element> choices = document.body.querySelectorAll("button, input").stream()
                        .filter(AisysPersonaUi::keyboardVisible).toList();
                if (choices.isEmpty()) return;
                int index = choices.indexOf(focused);
                int next = index < 0 ? (key.shiftKey ? choices.size() - 1 : 0)
                        : Math.floorMod(index + (key.shiftKey ? -1 : 1), choices.size());
                Element target = choices.get(next);
                target.focus();
                for (Element parent = target.parentElement; parent != null; parent = parent.parentElement) {
                    String overflow = parent.getComputedStyle().get("overflow-y");
                    if ("auto".equals(overflow) || "scroll".equals(overflow)) AuiDom.reveal(parent, target);
                }
                event.preventDefault();
                event.stopPropagation();
            } else if (focused != null && "BUTTON".equals(focused.tagName) && keyboardVisible(focused)
                    && ("Enter".equals(key.key) || " ".equals(key.key))) {
                event.preventDefault();
                event.stopPropagation();
                focused.click();
            }
        });
    }

    private static boolean keyboardVisible(Element element) {
        if (element.isDisabled() || !element.isConnected()) return false;
        for (Element current = element; current != null; current = current.parentElement) {
            if (current.hasAttribute("hidden") || "none".equals(current.getComputedStyle().get("display"))
                    || "hidden".equals(current.getComputedStyle().get("visibility"))) return false;
        }
        return true;
    }

    public static void setError(Document document, String text) {
        Element error = byId(document, ERROR_ID);
        if (error != null) {
            String value = text == null ? "" : text.startsWith("minesystem.")
                    ? Component.translatable(text).getString() : text;
            AuiDom.setText(error, value);
        }
    }
}
