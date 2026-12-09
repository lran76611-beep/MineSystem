package com.minesystem.client.webchat;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.sighs.apricityui.event.Event;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import com.sighs.apricityui.init.Node;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;

/** A text-only projection, not a browser interpreter for model-generated markup. Client thread only. */
public final class WebChatMirror {
    private static final Set<String> TAGS = Set.of("div", "span", "pre", "p", "br", "strong", "em",
            "ul", "ol", "li", "button", "table", "thead", "tbody", "tr", "td", "th", "code");
    private static final Set<String> HEADS = Set.of("tool-head", "tool-group-head", "card-head");
    private final Map<String, Element> actions = new HashMap<>();
    private Element transcript;
    private long mutationVersion = Long.MIN_VALUE;
    private long revision;
    private JsonArray cached;

    public long revision() { return revision; }

    public JsonArray rows(Element messages) {
        long version = messages == null ? 0 : messages.getSubtreeMutationVersion();
        if (messages == transcript && version == mutationVersion && cached != null) return cached;
        actions.clear();
        transcript = messages;
        JsonArray rows = new JsonArray();
        if (messages != null) for (Node child : messages.getChildNodes()) {
            JsonObject row = project(child);
            if (row != null) rows.add(row);
        }
        mutationVersion = version;
        cached = rows;
        revision++;
        return rows;
    }

    private JsonObject project(Node node) {
        if (node.getNodeType() != Node.ELEMENT_NODE && node.getNodeType() != Node.TEXT_NODE) return null;
        String key = node.uuid.toString();
        JsonObject result = new JsonObject();
        result.addProperty("key", key);
        JsonArray children = new JsonArray();
        if (node instanceof Element element) {
            String tag = element.tagName.toLowerCase(java.util.Locale.ROOT);
            result.addProperty("tag", TAGS.contains(tag) ? tag : "span");
            result.addProperty("classes", element.getClassName());
            String display = element.getInlineStylePropertyValue("display");
            result.addProperty("display", "none".equals(display) ? "none" : "");
            // The browser has no access to Minecraft item renderers; retain an honest text label.
            if ("item-icon".equals(tag)) {
                result.addProperty("text", element.getAttribute("src"));
            } else {
                for (Node child : element.getChildNodes()) {
                    JsonObject projected = project(child);
                    if (projected != null) children.add(projected);
                }
                result.addProperty("text", children.isEmpty() ? element.getTextContent() : "");
            }
            if (HEADS.stream().anyMatch(element.getClassList()::contains)) {
                actions.put(key, element);
                result.addProperty("action", key);
            }
        } else {
            result.addProperty("tag", "span");
            result.addProperty("classes", "");
            result.addProperty("display", "");
            result.addProperty("text", node.getTextContent());
        }
        result.add("children", children);
        return result;
    }

    /** Old keys cannot activate another document, removed rows, or arbitrary native controls. */
    public boolean click(String key) {
        Element element = actions.get(key);
        if (element == null || transcript == null || !transcript.contains(element)
                || element.document != transcript.document || element.document.isDisposed()) return false;
        Document.runWithContext(element.document,
                () -> element.dispatchEvent(new Event(element, "click", false)));
        return true;
    }

    public static JsonArray options(Element picker) {
        JsonArray options = new JsonArray();
        if (picker != null) for (Element option : picker.getOptions()) {
            if (option.isOptionEffectivelyDisabled()) continue;
            JsonObject item = new JsonObject();
            item.addProperty("value", option.getOptionValue());
            item.addProperty("label", option.getOptionLabel());
            options.add(item);
        }
        return options;
    }

    /** Selection stays constrained to the same source's offered options as the native picker. */
    public static boolean select(Element picker, String value) {
        if (picker == null || value == null) return false;
        for (Element option : picker.getOptions()) {
            if (!option.isOptionEffectivelyDisabled() && value.equals(option.getOptionValue())) {
                picker.setValue(value);
                Document.runWithContext(picker.document,
                        () -> picker.dispatchEvent(new Event(picker, "change", false)));
                return true;
            }
        }
        return false;
    }
}
