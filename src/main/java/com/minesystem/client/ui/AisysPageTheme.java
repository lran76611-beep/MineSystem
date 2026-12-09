package com.minesystem.client.ui;

import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Map;
import java.util.WeakHashMap;

/** Session-local page presentation; never reloads a document or writes player options. */
public final class AisysPageTheme {
    private static boolean night = true;
    private static final Map<Document, Boolean> BOUND = new WeakHashMap<>();

    private AisysPageTheme() { }

    public static void install(Document document) {
        if (!usable(document)) return;
        Element button = document.getElementById("themeToggle");
        if (button != null && BOUND.put(document, Boolean.TRUE) == null) {
            button.addEventListener("click", event -> {
                if (!usable(document)) return;
                night = !isNight(document);
                apply(document, night);
            });
        }
        apply(document, night);
    }

    public static boolean isNight() {
        return night;
    }

    public static boolean isNight(Document document) {
        return usable(document) && Arrays.asList(rootClasses(document)
                .split("\\s+")).contains("theme-dark");
    }

    public static void apply(Document document, boolean dark) {
        if (!usable(document)) return;
        Document.runWithContext(document, () -> {
            Element root = document.documentElement;
            var classes = new ArrayList<>(Arrays.asList(rootClasses(document).split("\\s+")));
            classes.removeIf(value -> value.isBlank() || value.equals("theme-dark") || value.equals("theme-light"));
            classes.add(dark ? "theme-dark" : "theme-light");
            // AUI 1.2.7 normalizes complete templates to body markup, dropping
            // html attributes. Recover this page-only flag from the retained DOM.
            if (document.body != null && document.body.querySelector(".chat-page") != null
                    && !classes.contains("chat-sky")) classes.add("chat-sky");
            if (document.body != null && document.body.querySelector(".app") != null
                    && !classes.contains("native-sky")) classes.add("native-sky");
            root.setAttribute("class", String.join(" ", classes));
            // Root variables and already-computed descendants must be recalculated,
            // not just have their paint caches cleared. This does not rebuild DOM.
            root.invalidateStyle();
            document.requestStyleRecalc(root);
            document.flushPendingStyleUpdates();
            Element button = document.getElementById("themeToggle");
            if (button != null) {
                Element day = button.querySelector(".theme-day"), moon = button.querySelector(".theme-night");
                if (day != null) {
                    day.setInlineStyleProperty("display", dark ? "none" : "block");
                    day.setInlineStyleProperty("color", "#9a681c");
                    AuiDom.touch(day);
                }
                if (moon != null) {
                    moon.setInlineStyleProperty("display", dark ? "block" : "none");
                    moon.setInlineStyleProperty("color", "#f0c66d");
                    AuiDom.touch(moon);
                }
                String current = Component.translatableWithFallback("minesystem.ui.theme."
                        + (dark ? "night" : "day"), dark ? "Night" : "Day").getString();
                String accessible = Component.translatable("minesystem.ui.theme.toggle").getString() + " (" + current + ")";
                button.setAttribute("aria-label", accessible);
                button.setAttribute("title", accessible);
                button.setAttribute("aria-pressed", Boolean.toString(dark));
                AuiDom.touch(button);
            }
            AmberSkyControls.refresh(document);
            // The chat's usage ring is canvas-painted from theme colours, so it is repainted, not restyled.
            AisysChatUi.repaintContextRing(document);
            for (var tab : AisysSettingsUi.Tab.values()) {
                Element selected = document.getElementById(AisysSettingsUi.tabButtonId(tab));
                if (selected != null && "true".equals(selected.getAttribute("aria-pressed"))) {
                    AisysSettingsUi.markActiveTab(document, tab);
                    break;
                }
            }
            AuiDom.touch(root);
        });
    }

    private static String rootClasses(Document document) {
        String classes = document.documentElement.getAttribute("class");
        return classes == null ? "" : classes;
    }


    private static boolean usable(Document document) {
        return document != null && !document.isDisposed() && document.documentElement != null;
    }
}
