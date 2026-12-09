package com.minesystem.client.ui;

import com.minesystem.client.AmberChatBackdrop.Mode;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import net.minecraft.network.chat.Component;
import java.util.Locale;
import java.util.function.Consumer;

/** Presentation-only switches: they never touch the transcript or provider configuration. */
public final class AmberSkyControls {
    private AmberSkyControls() {}
    public static String id(Mode mode) { return "sky" + mode.name(); }
    public static void bind(Document document, Mode initial, Consumer<Mode> onChange) {
        if (document == null || document.isDisposed()) return;
        for (Mode mode : Mode.values()) {
            Element button = document.getElementById(id(mode));
            if (button == null) continue;
            Element text = button.querySelector(".sky-mode-label");
            String translated = Component.translatable("minesystem.chat.sky."
                    + mode.name().toLowerCase(Locale.ROOT)).getString();
            (text == null ? button : text).setTextContent(translated);
            button.setAttribute("aria-label", translated);
            button.addEventListener("click", event -> {
                if (document.isDisposed()) return;
                select(document, mode);
                onChange.accept(mode);
            });
            if (!"true".equals(button.getAttribute("data-feedback-bound"))) {
                button.setAttribute("data-feedback-bound", "true");
                button.addEventListener("mouseenter", event -> feedback(document, button, "data-hover", true));
                button.addEventListener("mouseleave", event -> {
                    button.setAttribute("data-down", "false");
                    feedback(document, button, "data-hover", false);
                });
                button.addEventListener("mousedown", event -> feedback(document, button, "data-down", true));
                button.addEventListener("mouseup", event -> feedback(document, button, "data-down", false));
                button.addEventListener("focus", event -> feedback(document, button, "data-focus", true));
                button.addEventListener("blur", event -> {
                    button.setAttribute("data-down", "false");
                    feedback(document, button, "data-focus", false);
                });
            }
        }
        Element label = document.getElementById("skyLabel");
        if (label != null) label.setTextContent(Component.translatable("minesystem.chat.sky.label").getString());
        select(document, initial);
    }
    /** Repaint cached pills after a page-theme change without rebinding events. */
    public static void refresh(Document document) {
        if (document == null || document.isDisposed()) return;
        for (Mode mode : Mode.values()) {
            Element button = document.getElementById(id(mode));
            if (button != null) paint(document, button);
        }
    }
    private static void select(Document document, Mode selected) {
        for (Mode mode : Mode.values()) {
            Element button = document.getElementById(id(mode));
            if (button == null) continue;
            button.setAttribute("class", "sky-mode" + (mode == selected ? " active" : ""));
            button.setAttribute("aria-pressed", Boolean.toString(mode == selected));
            paint(document, button);
        }
    }
    private static void feedback(Document document, Element button, String attribute, boolean value) {
        if (document.isDisposed()) return;
        button.setAttribute(attribute, Boolean.toString(value));
        paint(document, button);
    }
    private static void paint(Document document, Element button) {
        boolean dark = AisysPageTheme.isNight(document);
        boolean selected = "true".equals(button.getAttribute("aria-pressed"));
        boolean highlighted = "true".equals(button.getAttribute("data-hover"))
                || "true".equals(button.getAttribute("data-focus"));
        boolean down = "true".equals(button.getAttribute("data-down"));
        String background = down ? (dark ? "#614a23" : "#edd49d")
                : highlighted ? (dark ? "#4a3d24" : "#f5e6c4")
                : selected ? (dark ? "#242a3c" : "#fcfbfa") : "transparent";
        String ink = highlighted || down ? (dark ? "#f0c66d" : "#795016")
                : selected ? (dark ? "#eceef6" : "#2f2b33") : (dark ? "#a3aac2" : "#76748a");
        // The selected fill used to override :hover. Paint all states together,
        // including the child's cached ink, rather than fighting inline specificity.
        button.setInlineStyleProperty("background-color", background);
        button.setInlineStyleProperty("color", ink);
        button.setInlineStyleProperty("border-color", selected || highlighted || down ? "#d9a441" : "transparent");
        Element label = button.querySelector(".sky-mode-label");
        if (label != null) {
            label.setInlineStyleProperty("color", ink);
            AuiDom.touch(label);
        }
        AuiDom.touch(button);
    }
}
