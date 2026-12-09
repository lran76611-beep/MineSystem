package com.minesystem.client.ui;

import com.minesystem.llm.ProviderSpec;
import com.google.gson.JsonObject;
import com.sighs.apricityui.canvas.CanvasRenderingContext2D;
import com.sighs.apricityui.element.Canvas;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import com.sighs.apricityui.layout.Size;
import com.sighs.apricityui.layout.Box;
import com.sighs.apricityui.ui.Tooltip;
import net.minecraft.network.chat.Component;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.function.Supplier;

/**
 * DOM helpers for the AUI chat page (screens/chat.html). All methods must be
 * called on the client thread; callers coming back from worker threads must hop
 * through Minecraft#execute first.
 */
@OnlyIn(Dist.CLIENT)
public final class AisysChatUi {

    public static final String FORM_ID = "composer";
    public static final String TITLE_ID = "chatTitle";
    public static final String INPUT_ID = "input";
    public static final String MESSAGES_ID = "messages";
    public static final String STATUS_ID = "status";
    public static final String CLOSE_ID = "close";
    public static final String SEND_ID = "send";
    public static final String CTX_RING_ID = "ctxRing";
    public static final String PORTRAIT_ID = "portrait";
    public static final String MODEL_PICKER_ID = "modelPicker";
    public static final String REASONING_PICKER_ID = "reasoningPicker";

    /**
     * Context usage is painted from Java, so the ring carries the composer controls' own tokens: a band of
     * the control fill ({@code --silver}) edged with the control border ({@code --line}), per theme, and the
     * used arc in the message's amber rule. Keep these in step with {@code aisys/amber.css}.
     */
    static final String RING_FILL_NIGHT = "#323a50";
    static final String RING_EDGE_NIGHT = "#3f4862";
    static final String RING_FILL_DAY = "#e7e6ee";
    static final String RING_EDGE_DAY = "#d5d4e0";
    private static final String RING_USED = "#d9a441";
    /** Ring geometry in CSS px on the 18px box: band centre radius, band width, edge width, used-arc width. */
    static final double RING_RADIUS = 6.5;
    static final double RING_BAND = 4.0;
    static final double RING_EDGE = 1.0;
    /** Last values drawn per page, so a day/night switch can repaint without the screen's help. */
    private static final java.util.Map<Document, int[]> RING_LAST = new java.util.WeakHashMap<>();

    private AisysChatUi() {
    }

    public static Element byId(Document document, String id) {
        if (document == null || document.isDisposed()) return null;
        return document.getElementById(id);
    }

    /** Applies localized text to the static page chrome. */
    public static void localize(Document document) {
        Element input = byId(document, INPUT_ID);
        if (input != null) {
            input.setPlaceholder(Component.translatable("minesystem.chat.placeholder").getString());
        }
    }

    /**
     * Resolves the chat header title for a persona: unlocked real name first, then codename, then name.
     * Never exposes a locked real name before it is known to the player.
     */
    public static String personaTitle(com.minesystem.persona.Persona persona, Map<String, Integer> affinity) {
        if (persona == null) return "AI 系统";
        return personaTitle(persona, persona.knownNames(affinity == null ? Map.of() : affinity));
    }

    /** Resolves the chat header title from the player's authoritative known-names list for this persona. */
    public static String personaTitle(com.minesystem.persona.Persona persona, List<String> knownNames) {
        if (persona != null) {
            if (persona.realName != null && !persona.realName.isBlank()
                    && knownNames != null && knownNames.contains(persona.realName.trim())) {
                return persona.realName.trim();
            }
            if (persona.codename != null && !persona.codename.isBlank()) {
                return persona.codename.trim();
            }
            if (persona.name != null && !persona.name.isBlank()) {
                return persona.name.trim();
            }
        }
        return "AI 系统";
    }

    /** Updates the top-left chat header title without disturbing its decorative mark. */
    public static void setTitle(Document document, String title) {
        Element el = byId(document, TITLE_ID);
        if (el == null) return;
        String text = (title == null || title.isBlank()) ? "AI 系统" : title.trim();
        Document.runWithContext(document, () -> AuiDom.setText(el, text));
    }

    /**
     * Shows the companion's portrait in the reserved frame when the art exists,
     * hiding the placeholder silhouette; without art the frame keeps its soft
     * recessed look so the layout does not shift. The art path is shared with the
     * HUD.
     */
    public static void applyPortrait(Document document) {
        Element portrait = byId(document, PORTRAIT_ID);
        if (portrait == null) return;
        // The animated stage owns the frame when a persona has clips; otherwise the
        // static still stands in, so the slot is never an empty placeholder.
        if (com.minesystem.client.ui.AisysPortraitStage.hasArt()) return;

        String src = com.minesystem.avatar.AisysPortrait.available()
                ? com.minesystem.avatar.AisysPortrait.textureSrc()
                : com.minesystem.avatar.AisysPortrait.stillSrc();
        if (src == null) return;
        Element image = AuiDom.create(document, "texture", "portrait-art");
        image.setAttribute("src", src);
        // Linear sampling, as for the animated clips: an <img> scaled here would break
        // up on the line art, and <texture> defaults to nearest-neighbour.
        image.setAttribute("blur", "true");
        Document.runWithContext(document, () -> portrait.insertBefore(image, portrait.getFirstChild()));
        portrait.getClassList().add("has-art");
        AuiDom.inserted(image);
    }

    /**
     * Appends a line saying which tool is being called.
     *
     * <p>Transcript furniture, not a message: it is inserted while a lookup runs and
     * removed by the caller once the reply begins, so the player sees what is
     * happening without it becoming part of the conversation.
     *
     * <p>The in-flight pulse is chosen here, at creation: AUI does not recompute
     * styles when a class is added or removed, so a finished line must not rely on
     * dropping its {@code running} class.
     *
     * @return the entry, to be passed back to {@link #removeEntry}
     */
    public static Element appendToolStatus(Document document, String label, boolean running) {
        return appendToolStatus(document, label, running, null);
    }

    /**
     * As {@link #appendToolStatus(Document, String, boolean)}, but carrying the call's
     * result so the row can expand to show it.
     *
     * <p>Every tool call is one expandable record: the header names the call and the body
     * holds what came back. A call that also produced a card is merged with it instead
     * (the card title names the call), but a plain or failed lookup has nothing else to
     * stand in for it — and "invoked, result unrecoverable" is exactly what the player
     * cannot act on.
     */
    public static Element appendToolStatus(Document document, String label, boolean running,
                                           String output) {
        return appendToolStatus(document, label, running, output, null);
    }

    /**
     * As {@link #appendToolStatus(Document, String, boolean, String)}, but inserted before
     * {@code before} when that is non-null.
     */
    public static Element appendToolStatus(Document document, String label, boolean running,
                                           String output, Element before) {
        Element messages = byId(document, MESSAGES_ID);
        if (messages == null) return null;

        Element entry = buildToolEntry(document, label, output, null,
                running ? "msg tool running" : "msg tool", messages);
        if (entry == null) return null;
        try (Document.ContextScope ignored = Document.withContext(document)) {
            AuiDom.place(messages, entry, before);
            AuiDom.inserted(entry);
            followIfNearBottom(document);
        }
        return entry;
    }

    /** Builds a tool row without placing it, so grouped tools stay inside one transcript entry. */
    private static Element buildToolEntry(Document document, String label, String output,
                                          Long durationMs, String classes, Element messages) {
        boolean hasBody = output != null && !output.isBlank();
        boolean failed = isExplicitToolFailure(output) && !classes.contains("running");
        Element entry = AuiDom.create(document, "div", classes + (failed ? " tool-failed" : "") + (hasBody ? " expandable" : ""));
        Element head = AuiDom.create(document, "div", "tool-head");
        Element star = AuiDom.create(document, "span", failed ? "tool-star tool-failure-mark" : "tool-star");
        star.setTextContent("✦");
        if (failed) star.setAttribute("aria-label", Component.translatable("minesystem.chat.tool.failed").getString());
        Element labelEl = AuiDom.create(document, "span", failed ? "tool-label tool-failure-label" : "tool-label");
        labelEl.setTextContent(label == null ? "" : label);
        Element spacer = AuiDom.create(document, "span", "tool-spacer");
        Element duration = AuiDom.create(document, "span", "tool-duration");
        if (durationMs != null && durationMs >= 0) duration.setTextContent(formatToolDuration(durationMs));
        Document.runWithContext(document, () -> {
            head.appendChild(star);
            head.appendChild(labelEl);
            head.appendChild(spacer);
            if (!duration.getTextContent().isEmpty()) head.appendChild(duration);
        });

        if (!hasBody) {
            Document.runWithContext(document, () -> entry.appendChild(head));
            return entry;
        }

        Element hint = NativeUiIcons.chevron(document, "tool-hint");
        Document.runWithContext(document, () -> head.appendChild(hint));

        Element body = AuiDom.create(document, "div", "tool-body");
        boolean[] bodyLoaded = {false};
        Element clip = AisysDisclosure.wrap(document, head, hint, body, messages, () -> {
            if (!bodyLoaded[0]) {
                body.setTextContent(output);
                bodyLoaded[0] = true;
            }
        });
        Document.runWithContext(document, () -> {
            entry.appendChild(head);
            entry.appendChild(clip);
        });
        return entry;
    }

    /** Only the executor's explicit error prefix is a known failure; other output is unknown/success. */
    static boolean isExplicitToolFailure(String output) {
        return output != null && output.stripLeading().startsWith("Error:");
    }

    private static Long completeToolDuration(List<com.minesystem.chat.TranscriptPlan.Tool> tools) {
        long total = 0;
        for (var tool : tools) {
            if (tool.durationMs() == null || tool.durationMs() < 0) return null;
            try {
                total = Math.addExact(total, tool.durationMs());
            } catch (ArithmeticException overflow) {
                return null;
            }
        }
        return total;
    }

    static String formatToolDuration(long millis) {
        if (millis < 0) return "";
        return millis < 1000 ? millis + "ms" : String.format(java.util.Locale.ROOT, "%.1fs", millis / 1000.0);
    }

    /** Draws consecutive tool records as one collapsible transcript entry. */
    private static Element appendToolGroup(Document document,
                                           List<com.minesystem.chat.TranscriptPlan.Tool> tools,
                                           Element before) {
        Element messages = byId(document, MESSAGES_ID);
        if (messages == null || tools == null || tools.isEmpty()) return null;

        Element group = AuiDom.create(document, "div", "msg tool tool-group");
        Element head = AuiDom.create(document, "div", "tool-group-head");
        Element star = AuiDom.create(document, "span", "tool-star");
        star.setTextContent("✦");
        Element label = AuiDom.create(document, "span", "tool-group-label");
        label.setTextContent("工具过程（" + tools.size() + " 项）");
        long failedCount = tools.stream().filter(tool -> isExplicitToolFailure(tool.output())).count();
        Element failures = AuiDom.create(document, "span", "tool-failure-count");
        if (failedCount > 0) failures.setTextContent(Component.translatable(
                "minesystem.chat.tool.failures", failedCount).getString());
        Element spacer = AuiDom.create(document, "span", "tool-spacer");
        Element duration = AuiDom.create(document, "span", "tool-duration");
        Long totalDuration = completeToolDuration(tools);
        if (totalDuration != null) duration.setTextContent(formatToolDuration(totalDuration));
        Element hint = NativeUiIcons.chevron(document, "tool-hint");
        Document.runWithContext(document, () -> {
            head.appendChild(star);
            head.appendChild(label);
            if (failedCount > 0) head.appendChild(failures);
            head.appendChild(spacer);
            if (!duration.getTextContent().isEmpty()) head.appendChild(duration);
            head.appendChild(hint);
        });

        Element body = AuiDom.create(document, "div", "tool-group-body");
        body.setInlineStyleProperty("display", "none");
        for (com.minesystem.chat.TranscriptPlan.Tool tool : tools) {
            Element row = buildToolEntry(document, tool.label(), tool.output(), tool.durationMs(),
                    "tool-group-item", messages);
            Document.runWithContext(document, () -> body.appendChild(row));
        }
        Element clip = AisysDisclosure.wrap(document, head, hint, body, messages, null);
        Document.runWithContext(document, () -> {
            group.appendChild(head);
            group.appendChild(clip);
        });

        try (Document.ContextScope ignored = Document.withContext(document)) {
            AuiDom.place(messages, group, before);
            AuiDom.inserted(group);
            followIfNearBottom(document);
        }
        return group;
    }



    /** Removes a transient entry, such as a tool status line. */
    public static void removeEntry(Document document, Element entry) {
        if (document == null || document.isDisposed() || entry == null) return;
        Element parent = entry.parentElement;
        if (parent == null) return;
        try (Document.ContextScope ignored = Document.withContext(document)) {
            parent.removeChild(entry);
            AuiDom.childrenChanged(parent);
        }
    }

    /**
     * The live "looking up X" row that tracks a turn while it runs.
     *
     * <p>One row, replaced whenever the lookup changes or its running state does, and always placed
     * above the reply row. Both halves have a reason.
     *
     * <p>Above the reply row, because that row is the thinking placeholder until text arrives: a
     * lookup appended after it pushed the placeholder further up, so on a turn with several lookups
     * it scrolled out of sight. The newest thing on screen was then the last tool's name,
     * motionless, for the whole reasoning gap — the stretch where a thinking model emits nothing for
     * minutes, and precisely when the player needs to see that work is still happening. It is the
     * same anchor the durable records use at finalisation, so the live order and a replayed one agree.
     *
     * <p>Replaced on a running-state change, because the row's pulse means "still running" and only
     * the label used to be compared: a row built while the call was executing went on pulsing after
     * the call returned, claiming work that had stopped.
     *
     * <p>Extracted from the screen so this rule can be driven without a Minecraft client, and because
     * the alternative — three fields on the screen, updated by hand — is what let the two halves drift
     * apart in the first place.
     */
    public static final class LiveToolRow {
        private Element row;
        private String label;
        private boolean running;

        /**
         * Shows {@code label}, or keeps the last one visible when there is nothing named.
         *
         * <p>A null label is not an instruction to clear. The last lookup deliberately stays on
         * screen as the turn's visible record, and the durable row drawn at finalisation supersedes
         * it; removing it here is what used to make the record vanish mid-reply. So a null label
         * keeps the row naming the lookup it last named, and only the running state moves under it
         * — which is what lets the pulse stop when the call returns while the name remains.
         */
        public void update(Document document, String label, boolean running, Element replyRow) {
            String shown = label != null ? label : this.label;
            if (shown == null) return;   // nothing named yet, so there is nothing to put up
            if (shown.equals(this.label) && running == this.running) return;

            // Appended before the old row is removed, so the transcript never has a frame with no
            // lookup line at all - the row is replaced, not briefly taken away and put back.
            Element previous = row;
            this.label = shown;
            this.running = running;
            row = AisysChatUi.appendToolStatus(document, shown, running, null, replyRow);
            if (previous != null) AisysChatUi.removeEntry(document, previous);
        }

        /** Removes the row. Used when the turn's durable records replace it. */
        public void clear(Document document) {
            if (row == null) {
                label = null;
                running = false;
                return;
            }
            AisysChatUi.removeEntry(document, row);
            row = null;
            label = null;
            running = false;
        }

        /** The row on screen, or null when there is none. */
        public Element element() {
            return row;
        }
    }

    /**
     * Appends a reply bubble in its "waiting for the model" state: a label plus
     * pulsing dots. The first {@link #setMessageText} call replaces this content
     * with the real text, so the placeholder clears itself.
     */
    public static Element appendThinkingMessage(Document document, String role) {
        return appendThinkingMessage(document, role,
                Component.translatable("minesystem.chat.thinking").getString());
    }

    /**
     * As {@link #appendThinkingMessage(Document, String)}, with the label passed in.
     *
     * <p>Separated so the row can be built without a language lookup, which is what lets a
     * test drive the real DOM code — the transcript's ordering rule is the thing that broke,
     * and it cannot be checked without building the rows.
     */
    public static Element appendThinkingMessage(Document document, String role, String label) {
        Element messages = byId(document, MESSAGES_ID);
        if (messages == null) return null;
        Element bubble = AuiDom.create(document, "div", "msg " + role + " thinking");

        Element labelEl = AuiDom.create(document, "span", "thinking-label");
        labelEl.setTextContent(label == null ? "" : label);
        Element dots = AuiDom.create(document, "span", "dots");
        dots.appendChild(AuiDom.create(document, "span", "d1"));
        dots.appendChild(AuiDom.create(document, "span", "d2"));
        dots.appendChild(AuiDom.create(document, "span", "d3"));
        bubble.appendChild(labelEl);
        bubble.appendChild(dots);

        try (Document.ContextScope ignored = Document.withContext(document)) {
            messages.appendChild(bubble);
            AuiDom.inserted(bubble);
            followIfNearBottom(document);
        }
        return bubble;
    }

    /**
     * Appends a knowledge card to the transcript as a one-line link.
     *
     * <p>The transcript records that a card was shown — a pointer, not the content. The card
     * library owns the text, so the row no longer expands in place: clicking it opens the card
     * page on this card, and closing that page comes back here. Unread cards carry the same
     * "新"/"更新" tag as the library; seeing the row does not count as reading the card.
     *
     * @return the entry, or null when the card could not be found
     */
    public static Element appendCard(Document document, String cardId) {
        return appendCard(document, cardId, null);
    }

    /**
     * As {@link #appendCard(Document, String)}, but inserted before {@code before} when
     * that is non-null.
     *
     * <p>Needed so a card lands above the reply that references it. In a replayed
     * transcript the lookups precede the final answer because that is the order they
     * happened; inserting keeps the live transcript reading the same way instead of
     * putting the detail after the conclusion.
     */
    public static Element appendCard(Document document, String cardId, Element before) {
        Element messages = byId(document, MESSAGES_ID);
        if (messages == null) return null;
        com.minesystem.knowledge.KnowledgeCard card =
                com.minesystem.knowledge.CardStore.get(cardId);
        if (card == null) return null;

        Element msg = AuiDom.create(document, "div", "msg card");
        msg.setAttribute("data-card-id", cardId);
        msg.setAttribute("role", "link");
        Element head = AuiDom.create(document, "div", "card-head");

        if (card.icon != null && !card.icon.isBlank()) {
            // Drawn by the custom element registered at client setup; it resolves any
            // item id, including one added by another mod.
            Element icon = AuiDom.create(document, "item-icon", null);
            icon.setAttribute("src", card.icon);
            Document.runWithContext(document, () -> head.appendChild(icon));
        }

        Element title = AuiDom.create(document, "span", "card-title");
        title.setTextContent(card.title == null ? "" : card.title);
        Document.runWithContext(document, () -> head.appendChild(title));

        Element flag = AisysCardsUi.unreadFlag(document,
                com.minesystem.knowledge.CardStore.readState(card), "card-flag");
        if (flag != null) Document.runWithContext(document, () -> head.appendChild(flag));

        Element go = AuiDom.create(document, "span", "card-go");
        go.setTextContent(Component.translatable("minesystem.chat.card.open").getString());
        Document.runWithContext(document, () -> head.appendChild(go));

        String label = Component.translatable("minesystem.chat.card.openLabel",
                card.title == null ? "" : card.title).getString();
        msg.setAttribute("aria-label", label);
        msg.setAttribute("title", label);
        msg.addEventListener("click", event -> {
            String origin = Component.translatable("minesystem.cards.origin.chat").getString();
            com.minesystem.client.AisysPanels.card(cardId, origin, true);
        });

        try (Document.ContextScope ignored = Document.withContext(document)) {
            msg.appendChild(head);
            if (before != null && before.parentElement == messages) {
                messages.insertBefore(msg, before);
            } else {
                messages.appendChild(msg);
            }
            // Only the title needs a measured width, and only because it shares a flex row
            // where "flex: 1 1 auto" does nothing in AUI (it does not shrink the title to the
            // row, so a long one measured 679px inside a 336px card).
            applyCardWidth(document, msg, title, flag != null);
            AuiDom.inserted(msg);
            followIfNearBottom(document);
        }
        return msg;
    }

    /**
     * Gives a card its width, and its title a width that leaves room for the row's
     * siblings.
     *
     * <p>AUI lays text out at its natural width and reflows it only against a definite
     * one. The header is a flex row whose children are not shrunk by flex (only the
     * {@code flex} shorthand's numeric form is understood, and it does not constrain the
     * title's measured width), so the title needs an explicit value. The row's own width
     * is a percentage in CSS, which resolves whenever the pane is laid out; this measured
     * value only refines it once the pane has a width.
     */
    private static void applyCardWidth(Document document, Element card, Element title, boolean flagged) {
        if (document == null || document.isDisposed() || card == null) return;
        try (Document.ContextScope ignored = Document.withContext(document)) {
            Element messages = byId(document, MESSAGES_ID);
            if (messages == null) return;
            double available = messages.getBoundingClientRect().width;
            if (available <= 0) return;

            double width = Math.floor(available * 0.6);
            card.setInlineStyleProperty("width", width + "px");
            AuiDom.touch(card);

            if (title != null) {
                // The head's padding, the icon and "查看 ›", plus the unread tag when there is one.
                title.setInlineStyleProperty("width", Math.max(40, width - (flagged ? 120 : 84)) + "px");
                AuiDom.touch(title);
            }
        }
    }

    public static Element appendMessage(Document document, String role, String text) {
        return appendMessage(document, role, text, null);
    }

    /**
     * As {@link #appendMessage(Document, String, String)}, but inserted before
     * {@code before} when that is non-null.
     *
     * <p>Used to rebuild a finished turn's tool rows and cards above the reply that
     * concluded it — the order a replayed transcript produces, since the lookups happened
     * first.
     */
    public static Element appendMessage(Document document, String role, String text, Element before) {
        Element messages = byId(document, MESSAGES_ID);
        if (messages == null) return null;
        Element bubble = AuiDom.create(document, "div", "msg " + role);
        Element content = createMessageContent(document);
        content.setTextContent(text == null ? "" : text);
        try (Document.ContextScope ignored = Document.withContext(document)) {
            bubble.appendChild(content);
            if (before != null && before.parentElement == messages) {
                messages.insertBefore(bubble, before);
            } else {
                messages.appendChild(bubble);
            }
            applyWrapMode(document, bubble, text);
            AuiDom.inserted(bubble);
            followIfNearBottom(document);
        }
        return bubble;
    }

    public static void setMessageText(Document document, Element bubble, String text) {
        if (document == null || document.isDisposed() || bubble == null) return;
        try (Document.ContextScope ignored = Document.withContext(document)) {
            Element content = bubble.querySelector(".message-content");
            if (content == null) {
                // Thinking rows have no text layer; do not fall back to unwrapped outer-box text.
                bubble.setTextContent("");
                content = createMessageContent(document);
                bubble.appendChild(content);
                AuiDom.childrenChanged(bubble);
            }
            content.setTextContent(text == null ? "" : text);
            if (bubble.getClassList().contains("thinking")) {
                bubble.getClassList().remove("thinking");
                // AUI does not reliably recompute class selectors on an already painted placeholder.
                bubble.setInlineStyleProperty("display", "block");
                // Resolve the former placeholder's font and insets before natural-width sizing.
                com.minesystem.client.ui.AuiDom.recomputeStyleSelf(bubble);
                com.minesystem.client.ui.AuiDom.recomputeStyleSelf(content);
            }
            applyWrapMode(document, bubble, text);
            AuiDom.touch(bubble);
            followIfNearBottom(document);
        }
    }

    private static Element createMessageContent(Document document) {
        Element content = AuiDom.create(document, "div", "message-content");
        content.setInlineStyleProperty("width", "100%");
        content.setInlineStyleProperty("box-sizing", "border-box");
        return content;
    }

    /**
     * AUI's natural text measurement does not resolve function widths. Keep the
     * responsive rem cap on the outer box and a numeric percentage on its text
     * child, so layout height and painting wrap against the same inner width.
     * The natural-line cap keeps short messages snug and works before layout.
     */
    private static void applyWrapMode(Document document, Element bubble, String text) {
        if (document == null || bubble == null) return;
        Document.runWithContext(document, () -> {
            String cap = bubble.getClassList().contains("user") ? "34rem" : "46rem";
            bubble.setInlineStyleProperty("width", "min(100%, " + cap + ")");
            bubble.setInlineStyleProperty("box-sizing", "border-box");
            double natural = 0;
            String value = text == null ? "" : text;
            for (String line : value.split("\\R", -1)) {
                Element content = bubble.querySelector(".message-content");
                natural = Math.max(natural, Size.measureText(content == null ? bubble : content, line));
            }
            com.sighs.apricityui.layout.Box box = com.sighs.apricityui.layout.Box.of(bubble);
            double outer = Math.ceil(natural + box.getPaddingHorizontal() + box.getBorderHorizontal());
            bubble.setInlineStyleProperty("max-width", Math.max(1, outer) + "px");
        });
    }
    // ---- context-usage ring ------------------------------------------------

    /**
     * Draws context usage as a circular track and used fraction. Hover text is supplied
     * by {@link #bindContextTooltip}.
     */
    public static void drawContextRing(Document document, int used, int limit) {
        Element element = byId(document, CTX_RING_ID);
        if (!(element instanceof Canvas canvas)) return;
        CanvasRenderingContext2D ctx = canvas.getContext("2d");
        if (ctx == null) return;

        RING_LAST.put(document, new int[]{used, limit});

        double size = Math.min(canvas.getWidth(), canvas.getHeight());
        double scale = size / 18.0;
        double radius = RING_RADIUS * scale;
        if (radius <= 0) return;
        boolean night = AisysPageTheme.isNight(document);
        double core = (RING_BAND - 2 * RING_EDGE) * scale;

        ctx.clearRect(0, 0, canvas.getWidth(), canvas.getHeight());
        // The band's border: a full-width stroke in the edge colour...
        ctx.setLineWidth(RING_BAND * scale);
        ctx.setStrokeStyle(night ? RING_EDGE_NIGHT : RING_EDGE_DAY);
        traceCircle(ctx, size / 2.0, radius, 1.0);
        ctx.stroke();
        // ...then the fill over its middle, leaving a 1px edge inside and out like the pickers' border.
        ctx.setLineWidth(core);
        ctx.setStrokeStyle(night ? RING_FILL_NIGHT : RING_FILL_DAY);
        traceCircle(ctx, size / 2.0, radius, 1.0);
        ctx.stroke();

        // Without a known limit, preserve the existing bounded indication and tooltip.
        double draw = contextRingDrawFraction(used, limit);
        if (draw <= 0) return;
        ctx.setStrokeStyle(RING_USED);
        traceCircle(ctx, size / 2.0, radius, draw);
        ctx.stroke();
    }

    /** Repaints the ring with its last values, e.g. after a day/night switch; a no-op before the first draw. */
    public static void repaintContextRing(Document document) {
        int[] last = document == null ? null : RING_LAST.get(document);
        if (last != null) drawContextRing(document, last[0], last[1]);
    }

    /** Native antialiased arcs on an oversampled bitmap avoid GUI-scale pixel steps. */
    private static void traceCircle(CanvasRenderingContext2D ctx, double center, double radius,
                                    double fraction) {
        ctx.beginPath();
        ctx.arc(center, center, radius, -Math.PI / 2.0,
                -Math.PI / 2.0 + Math.PI * 2.0 * fraction);
    }

    static double contextRingDrawFraction(int used, int limit) {
        if (limit > 0) return Math.max(0.0, Math.min(1.0, (double) used / limit));
        return used > 0 ? 0.35 : 0.0;
    }



    /** Attaches the hover text shown over the usage ring. */
    public static void bindContextTooltip(Document document, Supplier<String> text) {
        Element ring = byId(document, CTX_RING_ID);
        if (ring == null) return;
        Element tip = byId(document, CTX_TIP_ID);
        if (tip == null) {
            // A page without the in-page card keeps AUI's stock tooltip.
            try {
                Tooltip.bind(ring, text);
            } catch (Throwable ignored) {
                // A tooltip is a nicety; never let it break the composer.
            }
            return;
        }
        // The page's own card above the ring, styled with the page tokens. Text is read on every enter,
        // so the numbers are current; pointer-events: none keeps it from stealing the hover.
        ring.addEventListener("mouseenter", event -> showContextTip(document, text));
        ring.addEventListener("mouseleave", event -> hideContextTip(document));
    }

    public static final String CTX_TIP_ID = "ctxTip";

    static void showContextTip(Document document, Supplier<String> text) {
        Element tip = byId(document, CTX_TIP_ID);
        if (tip == null) return;
        String value;
        try {
            value = text == null ? "" : text.get();
        } catch (RuntimeException failure) {
            value = "";
        }
        if (value == null || value.isBlank()) { hideContextTip(document); return; }
        AuiDom.setText(tip, value);
        tip.setInlineStyleProperty("display", "block");
        AuiDom.touch(tip);
    }

    static void hideContextTip(Document document) {
        Element tip = byId(document, CTX_TIP_ID);
        if (tip == null) return;
        tip.setInlineStyleProperty("display", "none");
        AuiDom.touch(tip);
    }

    // ---- composer controls -------------------------------------------------

    /** Fills the model picker from the source's fetched catalog. */
    public static void fillModelPicker(Document document, List<String> models, String selected) {
        Element select = byId(document, MODEL_PICKER_ID);
        if (select == null) return;
        Document.runWithContext(document, () -> {
            select.setTextContent("");
            List<String> options = new ArrayList<>(models == null ? List.of() : models);
            if (selected != null && !selected.isBlank() && !options.contains(selected)) {
                options.add(0, selected);
            }
            if (options.isEmpty()) {
                Element option = AuiDom.create(document, "option", null);
                option.setAttribute("value", "");
                option.setTextContent(Component.translatable("minesystem.chat.noModel").getString());
                select.appendChild(option);
            } else {
                for (String model : options) {
                    Element option = AuiDom.create(document, "option", null);
                    option.setAttribute("value", model);
                    option.setTextContent(model);
                    select.appendChild(option);
                }
            }
            AuiDom.childrenChanged(select);
        });
        selectOption(document, MODEL_PICKER_ID, selected);
    }

    public static String selectedModel(Document document) {
        return selectedValue(document, MODEL_PICKER_ID);
    }

    public static void fillReasoningPicker(Document document, String selected) {
        Element select = byId(document, REASONING_PICKER_ID);
        if (select == null) return;
        Document.runWithContext(document, () -> {
            select.setTextContent("");
            for (String level : ProviderSpec.reasoningLevels()) {
                Element option = AuiDom.create(document, "option", null);
                option.setAttribute("value", level);
                option.setTextContent(Component.translatable("minesystem.reasoning." + level).getString());
                select.appendChild(option);
            }
            AuiDom.childrenChanged(select);
        });
        selectOption(document, REASONING_PICKER_ID,
                selected == null || selected.isBlank() ? ProviderSpec.REASONING_DEFAULT : selected);
    }

    public static String selectedReasoning(Document document) {
        String value = selectedValue(document, REASONING_PICKER_ID);
        return value.isBlank() ? ProviderSpec.REASONING_DEFAULT : value;
    }

    /** Swaps the button between send (arrow) and stop (filled square). */
    public static void setStopping(Document document, boolean stopping) {
        Element send = byId(document, SEND_ID);
        if (send == null) return;
        Element icon = byId(document, "sendIcon");
        if (icon instanceof Canvas canvas) drawSendIcon(canvas, stopping);
        send.getClassList().toggle("stopping", stopping);
        AuiDom.touch(send);
    }

    /** Font glyph bearings vary by fallback font; explicit geometry stays centered. */
    private static void drawSendIcon(Canvas canvas, boolean stopping) {
        CanvasRenderingContext2D ctx = canvas.getContext("2d");
        if (ctx == null) return;
        double width = canvas.getWidth(), height = canvas.getHeight();
        ctx.clearRect(0, 0, width, height);
        ctx.save();
        ctx.scale(width / 12.0, height / 12.0);
        ctx.setFillStyle(stopping ? "#eceef6" : "#2f2b33");
        if (stopping) {
            ctx.fillRect(3, 3, 6, 6);
        } else {
            ctx.beginPath();
            ctx.moveTo(6, 1.5);
            ctx.lineTo(10.5, 6);
            ctx.lineTo(7, 6);
            ctx.lineTo(7, 10.5);
            ctx.lineTo(5, 10.5);
            ctx.lineTo(5, 6);
            ctx.lineTo(1.5, 6);
            ctx.closePath();
            ctx.fill();
        }
        ctx.restore();
    }

    private static String selectedValue(Document document, String id) {
        Element select = byId(document, id);
        if (select == null) return "";
        String value = select.getValue();
        return value == null ? "" : value;
    }

    private static void selectOption(Document document, String id, String value) {
        if (value == null || value.isBlank()) return;
        Element select = byId(document, id);
        if (select == null) return;
        Document.runWithContext(document, () -> select.setValue(value));
    }

    // ---- status / text -----------------------------------------------------

    public static void setStatus(Document document, String text) {
        Element status = byId(document, STATUS_ID);
        AuiDom.setText(status, text);
    }

    public static void markError(Element bubble) {
        if (bubble == null) return;
        bubble.getClassList().add("error");
    }

    public static void setStatusKey(Document document, String translationKey) {
        setStatus(document, Component.translatable(translationKey).getString());
    }

    /**
     * Renders the localized error prefix with the given detail appended.
     *
     * <p>The detail is shortened first. A provider's failure arrives as its whole response body -
     * an HTTP 500 read as {@code {"error":{"message":"upstream error: ...", "type":"new_api_error",
     * "param":"", "code":"do_request_failed"}}; request id ...} - and passing it through verbatim is
     * what put that wall of JSON in front of the player, twice over: once in the bubble and once in
     * the log line above it. The part that helps is the status and the provider's own message.
     */
    public static String formatError(String detail) {
        return Component.translatable("minesystem.chat.error",
                summariseError(detail)).getString();
    }

    /**
     * The sentence a failed turn leaves in its bubble.
     *
     * <p>Here rather than at the call site because getting it wrong is invisible: the bubble on
     * this path is the "thinking" placeholder, and marking it as an error without replacing its
     * text produced a red bubble that still read 思考中 - the failure was on screen and said
     * nothing. A blank detail still has to produce a sentence, so the fallback is the same
     * "unknown error" the summary falls back to.
     */
    public static String failureText(String formattedError) {
        return formattedError == null || formattedError.isBlank()
                ? formatError(null)
                : formattedError;
    }

    /**
     * One readable sentence from a failure, for the transcript.
     *
     * <p>Extracted as a pure function because the shape of the input is the whole problem: it is not
     * a message but a document. Kept in Chinese to match the rest of the chat surface - the wording
     * the model provider returns is not useful to a player either way, but the status is.
     */
    static String summariseError(String detail) {
        if (detail == null || detail.isBlank()) return "未知错误";
        String text = detail.trim();

        // "HTTP 500 from LLM (url): {body}" - the body is the provider's, and only its message survives.
        java.util.regex.Matcher status = STATUS_LINE.matcher(text);
        if (status.find()) {
            String code = status.group(1);
            String providerMessage = providerMessage(text);
            String meaning = switch (code) {
                case "401", "403" -> "密钥被拒绝，检查 API Key";
                case "404" -> "接口地址不对，检查服务地址";
                case "429" -> "请求太频繁或额度用尽";
                case "500", "502", "503", "504" -> "模型服务暂时不可用";
                default -> "请求失败";
            };
            return providerMessage.isEmpty()
                    ? "HTTP " + code + "：" + meaning
                    : "HTTP " + code + "：" + meaning + "（" + providerMessage + "）";
        }

        // A cancelled or refused connection has no status: say what happened instead of the
        // stack's own words, which name Java internals.
        if (text.contains("ConnectException") || text.contains("Connection timed out")) {
            return "连不上模型服务，检查网络或服务地址";
        }
        if (text.contains("UnknownHostException")) return "找不到模型服务的域名，检查服务地址";
        // A connect timeout is a different failure from a slow answer: nothing was ever sent, so
        // saying the service is slow points the player at the wrong end of the connection. The two
        // messages differ by one word - the JDK says "HTTP connect timed out" before the request
        // leaves and a plain timeout after it does - and that word is the whole diagnosis when the
        // machine's own network is what is down, which is what this was found from.
        if (text.contains("connect timed out") || text.contains("Connect timed out")) {
            return "连不上模型服务（连接超时），检查网络";
        }
        if (text.contains("SocketTimeoutException") || text.contains("HttpTimeoutException")) {
            return "模型服务响应超时";
        }
        // The stream dying on us, which the provider never gets to explain: there is no response
        // body to read and no status, only the reader's own words. Had no sentence of its own, so
        // it reached the player as "java.io.IOException: closed" - or, on the path this was found
        // from, as nothing at all.
        if (text.contains("IOException") || text.contains("Connection reset")
                || text.contains("Broken pipe") || text.contains("closed")) {
            return "回复传到一半连接断了，可以重试";
        }
        if (text.contains("JsonSyntaxException") || text.contains("MalformedJson")) {
            return "模型返回的内容无法解析";
        }
        return shorten(text, MAX_ERROR_CHARS);
    }

    private static final java.util.regex.Pattern STATUS_LINE =
            java.util.regex.Pattern.compile("HTTP (\\d{3})");
    private static final java.util.regex.Pattern ERROR_MESSAGE =
            java.util.regex.Pattern.compile("\"message\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"");
    /**
     * A request id the provider embeds in its own message, removed before display.
     *
     * <p>Seen on this project's provider: the message was effectively "upstream error: do request
     * failed (request id: 202609171542198736504868268d9d6k35OAijo)". The id is thirty-odd characters
     * of noise to the player and long enough to push the useful words out of a one-line summary,
     * while a support ticket needs it from the log, not the bubble - and the log keeps the full text.
     */
    private static final java.util.regex.Pattern REQUEST_ID =
            java.util.regex.Pattern.compile("\\(?\\s*request id\\s*:\\s*[0-9A-Za-z-]+\\s*\\)?",
                    java.util.regex.Pattern.CASE_INSENSITIVE);
    private static final int MAX_ERROR_CHARS = 160;

    /** The provider's own {@code message} field, or "" when the body has none. */
    private static String providerMessage(String body) {
        java.util.regex.Matcher matcher = ERROR_MESSAGE.matcher(body);
        if (!matcher.find()) return "";
        // Escapes are collapsed because the JSON is being shown as prose now, not parsed.
        String message = matcher.group(1).replace("\\\"", "\"").replace("\\n", " ");
        message = REQUEST_ID.matcher(message).replaceAll(" ");
        return shorten(message, 80);
    }

    private static String shorten(String text, int max) {
        if (text == null) return "";
        String value = text.replaceAll("\\s+", " ").trim();
        return value.length() <= max ? value : value.substring(0, max) + "…";
    }

    /** Explicit opening/submit command; keeps following through subsequent layout commits. */
    public static void scrollToBottom(Document document) {
        if (document == null || document.isDisposed()) return;
        try (Document.ContextScope ignored = Document.withContext(document)) {
            Element messages = byId(document, MESSAGES_ID);
            if (messages == null) return;
            follower(document).requestBottom();
            keepScrolledToBottom(document);
        }
    }

    /** Scroll-follow state is per DOM document and survives layout settling. */
    private static final Map<Document, ChatScrollFollow> FOLLOWERS = new WeakHashMap<>();

    private static ChatScrollFollow follower(Document document) {
        synchronized (FOLLOWERS) {
            return FOLLOWERS.computeIfAbsent(document, ignored -> new ChatScrollFollow());
        }
    }

    /**
     * The transcript row whose visible position a prepend must not move, per document.
     * Held weakly: see {@link #rememberAnchor(Document, Element)}.
     */
    private static final Map<Document, java.lang.ref.WeakReference<Element>> ANCHOR_ROWS =
            new WeakHashMap<>();

    private static void followIfNearBottom(Document document) {
        if (document == null || document.isDisposed()) return;
        try (Document.ContextScope ignored = Document.withContext(document)) {
            Element messages = byId(document, MESSAGES_ID);
            if (messages == null) return;
            double viewport;
            try {
                viewport = Box.of(messages).innerSize().height();
            } catch (Throwable ignoredBox) {
                return;
            }
            double target = messages.getTargetScrollTop();
            ChatScrollFollow follow = follower(document);
            double bottom = follow.update(messages.scrollHeight, viewport, target);
            if (Double.isFinite(bottom)) {
                messages.setScrollTop(bottom);
                follow.confirmTarget(messages.getTargetScrollTop());
            }
        }
    }

    /** Requests the next older page when the reader reaches the transcript top. */
    public static void bindOlderHistory(Document document, Runnable loader) {
        Element messages = byId(document, MESSAGES_ID);
        if (messages == null || loader == null) return;
        messages.addEventListener("mousedown", event -> releaseScrollAnchor(document));
        messages.addEventListener("wheel", event -> {
            if (!(event instanceof com.sighs.apricityui.event.MouseEvent mouse)) return;
            handleHistoryWheel(document, mouse.deltaY, loader);
        });
    }

    /** Releases a prepend pin on every manual wheel gesture before AUI applies its scroll. */
    static void handleHistoryWheel(Document document, double deltaY, Runnable loader) {
        Element messages = byId(document, MESSAGES_ID);
        if (messages == null || !Double.isFinite(deltaY)) return;
        follower(document).releaseAnchor();
        rememberAnchor(document, null);
        double target = messages.getTargetScrollTop();
        double actual = messages.getScrollTop();
        if (deltaY < 0 && Math.min(target, actual) <= 12.0 && loader != null) loader.run();
    }

    /** Discards a pending prepend anchor when a requested page produced no renderable rows. */
    public static void releaseScrollAnchor(Document document) {
        if (document == null) return;
        follower(document).releaseAnchor();
        rememberAnchor(document, null);
    }

    /**
     * Captures the reader's row and offset before older history is inserted.
     *
     * <p>The row, not the content height, is the anchor. AUI lays a prepended page out
     * over its own commit — and a collapsed tool group inside it can be measured a frame
     * later still — so one height step compensates only the first of them. The row is
     * also what makes the frame right: the height would have to be read from the previous
     * frame's geometry, because AUI commits inside the draw pass, after this screen's
     * pre-draw maintenance has already had its say.
     */
    public static void preserveScrollAnchor(Document document) {
        if (document == null || document.isDisposed()) return;
        try (Document.ContextScope ignored = Document.withContext(document)) {
            Element messages = byId(document, MESSAGES_ID);
            if (messages == null) return;
            settleLayout(document);
            double scroll = Math.max(0.0, messages.getScrollTop());
            // Freeze outstanding easing at the position actually on screen, not its destination.
            applyScrollImmediately(messages, scroll);
            Element anchor = visibleRow(messages);
            rememberAnchor(document, anchor);
            follower(document).requestAnchor(scroll, contentOffset(messages, anchor));
        }
    }

    /** Client rectangles are already scrolled: select the first row crossing the viewport top. */
    private static Element visibleRow(Element messages) {
        List<Element> rows = messages.getChildren();
        if (rows.isEmpty()) return null;
        try {
            double top = messages.getBoundingClientRect().top;
            for (Element row : rows) {
                Element.DOMRect box = row.getBoundingClientRect();
                if (box.height > 0 && box.top - top + box.height > 0.5) return row;
            }
        } catch (Throwable ignored) {
            // No geometry yet: the first row is still the best anchor available, and its
            // baseline is measured on the first correction instead.
        }
        return rows.get(0);
    }

    /**
     * Holds the anchor row weakly: it stays alive through the transcript itself, and a
     * value that referenced the document would keep the whole page (and this entry) alive.
     */
    private static void rememberAnchor(Document document, Element row) {
        synchronized (ANCHOR_ROWS) {
            if (row == null) ANCHOR_ROWS.remove(document);
            else ANCHOR_ROWS.put(document, new java.lang.ref.WeakReference<>(row));
        }
    }

    private static Element anchorRow(Document document) {
        synchronized (ANCHOR_ROWS) {
            java.lang.ref.WeakReference<Element> ref = ANCHOR_ROWS.get(document);
            return ref == null ? null : ref.get();
        }
    }

    /** A row's layout position inside the transcript, in the transcript's own coordinates. */
    private static double contentOffset(Element messages, Element row) {
        if (messages == null || row == null) return Double.NaN;
        try {
            return row.getBoundingClientRect().top - messages.getBoundingClientRect().top
                    + messages.getScrollTop();
        } catch (Throwable ignored) {
            return Double.NaN;
        }
    }

    /**
     * Re-pins the anchored row across layout AUI has not committed yet.
     *
     * <p>{@code flushLayout} is what makes the frame right. AUI runs its own layout commit
     * inside the draw pass, i.e. after this screen's pre-draw maintenance, so geometry read
     * here belongs to the previous frame: the prepended page would be drawn once with the
     * old offset — the visible jump — and corrected only on the frame after. Committing the
     * pending tree first is the same work the draw pass would otherwise do, since its own
     * call then finds nothing dirty.
     */
    private static void correctScrollAnchor(Document document, boolean flushLayout) {
        Element messages = byId(document, MESSAGES_ID);
        if (messages == null) return;
        ChatScrollFollow follow = follower(document);
        if (!follow.anchoring()) return;
        if (flushLayout) settleLayout(document);
        Element anchor = anchorRow(document);
        if (anchor == null || anchor.parentElement != messages) {
            // The row is gone — replaced by its durable record, say — so there is nothing
            // left to keep in place and the reader keeps the offset they have.
            follow.releaseAnchor();
            rememberAnchor(document, null);
            return;
        }
        double offset = contentOffset(messages, anchor);
        double target = follow.anchorTarget(offset, messages.getTargetScrollTop());
        if (!follow.anchoring()) return;
        if (Double.isFinite(target)) {
            applyScrollImmediately(messages, target);
            follow.anchorMoved(offset, messages.getTargetScrollTop());
        }
    }

    /**
     * Commits AUI's pending layout so the anchored row can be measured before the draw.
     *
     * <p>Skipped until the transcript has been laid out once: there is no anchor geometry
     * to read yet, and that first commit is the one AUI slices for its own timing.
     */
    private static void settleLayout(Document document) {
        if (document == null || document.isDisposed()) return;
        try (Document.ContextScope ignored = Document.withContext(document)) {
            Element messages = byId(document, MESSAGES_ID);
            if (messages == null || !(messages.scrollHeight > 0)) return;
            try {
                document.flushPendingStyleUpdates();
                document.commitRenderState();
                com.minesystem.client.ui.AuiDom.commitLayout(document);
            } catch (Throwable ignoredCommit) {
                // Geometry stays as it is and the correction is retried next frame.
            }
        }
    }

    /**
     * Commits pending layout before bottom-following measures {@code scrollHeight}, so newly
     * streamed {@code speak} lines pull the transcript to the true bottom on the same frame.
     */
    private static void settleBottomLayoutIfNeeded(Document document) {
        if (document == null || document.isDisposed()) return;
        if (!follower(document).wantsBottom() || loading(document)) return;
        Element messages = byId(document, MESSAGES_ID);
        if (messages == null || messages.getChildren().isEmpty() || !(messages.scrollHeight > 0.0)) return;
        if (!document.hasPendingRenderState()) return;
        settleLayout(document);
    }

    /**
     * Moves the scroll offset itself, not only the target.
     *
     * <p>AUI eases the painted offset toward the target, so writing the target alone shows
     * the correction as a slide over several frames — the jump again, only slower. Writing
     * both is what AUI's own immediate scroll does; the value in effect is read back
     * because AUI clamps it.
     */
    /** {@link #applyScrollImmediately} for other scrolling lists, such as the HUD's pinned window. */
    public static void scrollImmediately(Element list, double target) {
        if (list != null && Double.isFinite(target)) applyScrollImmediately(list, target);
    }

    private static void applyScrollImmediately(Element messages, double target) {
        Document document = messages == null ? null : messages.document;
        Runnable apply = () -> {
            try {
                messages.setScrollTop(Math.max(0.0, target));
                messages.scrollTop = Math.max(0.0, messages.getTargetScrollTop());
                // AUI bakes ancestor scrolling into committed paint/hit-test rectangles. A raw
                // field assignment bypasses its render-step invalidation and leaves phantom gaps.
                com.minesystem.client.ui.AuiDom.invalidateScrollVersion(messages);
                if (messages.document != null) {
                    messages.document.markDirty(messages,
                            com.sighs.apricityui.render.Drawer.REPAINT | com.sighs.apricityui.render.Drawer.HITTEST);
                    com.minesystem.client.ui.AuiDom.commitLayout(messages.document);
                    messages.document.commitMotionHitTest();
                }
            } catch (Throwable ignored) {
                // An offset that cannot be written is not worth failing a frame over.
            }
        };
        if (document != null && !document.isDisposed()) {
            Document.runWithContext(document, apply);
        } else {
            apply.run();
        }
    }

    /**
     * Follows the transcript during layout and streaming, while preserving an upward
     * scroll chosen by the reader. The screen calls this once a frame, before AUI draws,
     * which is what lets a prepend's deferred layout be settled before it is painted.
     */
    public static void keepScrolledToBottom(Document document) {
        if (document == null || document.isDisposed()) return;
        try (Document.ContextScope ignored = Document.withContext(document)) {
            AisysDisclosure.frame(document);
            correctScrollAnchor(document, true);
            settleBottomLayoutIfNeeded(document);
            followIfNearBottom(document);
            settleTranscript(document);
        }
    }

    /** Inserts a page before the current first row without changing its logical order. */
    public static int prependEntries(Document document,
                                     java.util.List<com.minesystem.chat.TranscriptPlan.Entry> entries) {
        Element messages = byId(document, MESSAGES_ID);
        if (messages == null || entries == null || entries.isEmpty()) return 0;
        return renderEntries(document, entries,
                messages.getFirstChild() instanceof Element first ? first : null);
    }

    /** Pins a real card row while its surrounding source transcript finishes layout. */
    public static boolean focusCard(Document document, String cardId) {
        if (document == null || document.isDisposed() || cardId == null) return false;
        try (Document.ContextScope ignored = Document.withContext(document)) {
            Element messages = byId(document, MESSAGES_ID);
            if (messages == null) return false;
            settleLayout(document);
            for (Element row : messages.getChildren()) {
                if (!cardId.equals(row.getAttribute("data-card-id"))) continue;
                double offset = contentOffset(messages, row);
                if (!Double.isFinite(offset) || row.getBoundingClientRect().height <= 0) return false;
                row.getClassList().add("selected");
                row.setInlineStyleProperty("box-shadow", "0 0 0 1px #d9a441");
                AuiDom.touch(row);
                applyScrollImmediately(messages, offset);
                rememberAnchor(document, row);
                follower(document).requestAnchor(messages.getScrollTop(), contentOffset(messages, row));
                return true;
            }
            return false;
        }
    }

    public static void focusInput(Document document) {
        Element input = byId(document, INPUT_ID);
        if (input != null) input.focus();
    }

    public static String readInput(Document document) {
        Element input = byId(document, INPUT_ID);
        if (input == null) return "";
        String value = input.getValue();
        return value == null ? "" : value.trim();
    }

    /**
     * Collapses a value to a single line by removing newline characters.
     *
     * <p>The composer is meant to be single-line: Enter sends, and a newline left behind in
     * the box is noise. It cannot be prevented — AUI honours {@code preventDefault} only for
     * {@code beforeinput}, and the Enter path inserts through a helper that never raises it —
     * so the text is normalised instead. Line breaks are removed rather than turned into
     * spaces so a stray Enter cannot silently join two words.
     */
    public static String singleLine(String value) {
        if (value == null || value.isEmpty()) return "";
        StringBuilder sb = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c != '\n' && c != '\r') sb.append(c);
        }
        return sb.toString();
    }

    public static void clearInput(Document document) {
        Element input = byId(document, INPUT_ID);
        // Via AuiDom: a bare setValue leaves the caret past the end of the now-empty
        // field, and the next keystroke would throw inside the UI framework.
        if (input != null) AuiDom.setControlValue(input, "");
    }

    /**
     * Replays the persisted conversation so reopening the UI keeps context.
     *
     * <p>The shape of the transcript — including which tool calls collapse into their
     * card — is decided by {@link com.minesystem.chat.TranscriptPlan}, so the rule is
     * testable without a DOM. This method only draws what it is handed.
     */
    public static void replayHistory(Document document, Iterable<JsonObject> history) {
        scrollToBottom(document);
        beginLoading(document);
        renderEntries(document, com.minesystem.chat.TranscriptPlan.of(history), null);
    }

    /** Loading state per document: the transcript stays hidden until its replayed history has settled. */
    private static final Map<Document, TranscriptSettle> SETTLES = new WeakHashMap<>();
    public static final String LOADING_ID = "messagesLoading";

    private static TranscriptSettle settle(Document document) {
        synchronized (SETTLES) {
            return SETTLES.computeIfAbsent(document, ignored -> new TranscriptSettle());
        }
    }

    /**
     * Hides the transcript while a replayed history lays itself out (see {@link TranscriptSettle}); the
     * per-frame {@link #keepScrolledToBottom} shows the loading line after a moment and reveals the list,
     * already at its bottom, once it holds still.
     */
    public static void beginLoading(Document document) {
        Element messages = byId(document, MESSAGES_ID);
        if (messages == null) return;
        settle(document).begin(System.currentTimeMillis());
        messages.setInlineStyleProperty("opacity", "0");
        AuiDom.touch(messages);
        Element loading = byId(document, LOADING_ID);
        if (loading != null) {
            AuiDom.setText(loading, Component.translatable("minesystem.chat.loading").getString());
            loading.setInlineStyleProperty("display", "none");
            AuiDom.touch(loading);
        }
    }

    /** Whether the transcript is still hidden behind its loading state. */
    public static boolean loading(Document document) {
        return document != null && settle(document).active();
    }

    /** Returns true when the transcript viewport is laid out and still shorter than one screenful. */
    public static boolean needsOlderHistoryFill(Document document) {
        if (document == null || document.isDisposed()) return false;
        try (Document.ContextScope ignored = Document.withContext(document)) {
            Element messages = byId(document, MESSAGES_ID);
            if (messages == null) return false;
            double viewport;
            try {
                viewport = Box.of(messages).innerSize().height();
            } catch (Throwable ignoredBox) {
                return false;
            }
            if (!Double.isFinite(viewport) || !(viewport > 0.0)) return false;
            return messages.getChildren().isEmpty()
                    || (messages.scrollHeight > 0.0 && messages.scrollHeight <= viewport + 24.0);
        }
    }

    /**
     * One frame of the loading state: settles the layout, puts the list at its bottom without easing
     * (unless a row is anchored, as when a card's source is opened), and reveals it once it holds still.
     */
    private static void settleTranscript(Document document) {
        TranscriptSettle gate = settle(document);
        if (!gate.active()) return;
        Element messages = byId(document, MESSAGES_ID);
        if (messages == null) {
            gate.finish();
            return;
        }
        long now = System.currentTimeMillis();
        boolean hasChildren = !messages.getChildren().isEmpty();
        if (hasChildren || messages.scrollHeight > 0.0) {
            try {
                Document.runWithContext(document, () -> {
                    document.flushPendingStyleUpdates();
                    document.commitRenderState();
                    com.minesystem.client.ui.AuiDom.commitLayout(document);
                });
            } catch (Throwable ignored) {
                // Geometry stays as it is and the layout commit is retried next frame.
            }
        }
        double viewport;
        try {
            viewport = Box.of(messages).innerSize().height();
        } catch (Throwable ignored) {
            viewport = Double.NaN;
        }
        boolean anchored = follower(document).anchoring();
        double height = messages.scrollHeight;
        boolean waitingForInitialLayout = hasChildren && !(height > 0.0);
        if (!anchored && !waitingForInitialLayout && Double.isFinite(viewport)
                && !TranscriptSettle.atBottom(messages.getScrollTop(), height, viewport))
            applyScrollImmediately(messages, Math.max(0.0, height - viewport));
        double observedHeight = waitingForInitialLayout ? Double.NaN : height;
        boolean observedAtBottom = !waitingForInitialLayout
                && (anchored || TranscriptSettle.atBottom(messages.getScrollTop(), height, viewport));
        boolean settled = gate.observe(observedHeight, observedAtBottom, now);
        Element loading = byId(document, LOADING_ID);
        if (settled) {
            if (!anchored && Double.isFinite(viewport) && height > 0.0) {
                applyScrollImmediately(messages, Math.max(0.0, height - viewport));
            }
            messages.setInlineStyleProperty("opacity", "1");
            AuiDom.touch(messages);
            try {
                document.markDirty(messages,
                        com.sighs.apricityui.render.Drawer.REPAINT | com.sighs.apricityui.render.Drawer.HITTEST);
            } catch (Throwable ignored) {
            }
            if (loading != null) {
                loading.setInlineStyleProperty("display", "none");
                AuiDom.touch(loading);
            }
        } else if (loading != null && gate.showLoader(now)
                && !"flex".equals(loading.getInlineStylePropertyValue("display"))) {
            loading.setInlineStyleProperty("display", "flex");
            AuiDom.touch(loading);
        }
    }

    /**
     * Draws transcript entries, optionally placing them before {@code before}.
     *
     * <p>Shared by the initial replay and by the end of a live turn, so a turn that just
     * finished ends up looking exactly like the same conversation reopened. That equality
     * is the point: rendering the live turn by ad hoc appends is what let a tool record
     * be dropped on screen and reappear only on reload.
     *
     * @param before insert position; null appends in order
     * @return consumed plan entries, including missing cards and hidden text, independently of
     *         grouping; callers may use this to advance through the original plan
     */
    public static int renderEntries(Document document,
                                    java.util.List<com.minesystem.chat.TranscriptPlan.Entry> entries,
                                    Element before) {
        if (document == null || entries == null || byId(document, MESSAGES_ID) == null) return 0;
        int index = 0;
        while (index < entries.size()) {
            com.minesystem.chat.TranscriptPlan.Entry entry = entries.get(index);
            if (entry instanceof com.minesystem.chat.TranscriptPlan.Tool) {
                List<com.minesystem.chat.TranscriptPlan.Tool> tools = new ArrayList<>();
                int end = index;
                while (end < entries.size()
                        && entries.get(end) instanceof com.minesystem.chat.TranscriptPlan.Tool tool) {
                    tools.add(tool);
                    end++;
                }
                appendToolGroup(document, tools, before);
                index = end;
                continue;
            }

            if (entry instanceof com.minesystem.chat.TranscriptPlan.Receipt receipt) {
                Element messages = byId(document, MESSAGES_ID);
                Element row = buildToolEntry(document, receipt.label(), receipt.text(), null, "msg tool planning-receipt", messages);
                try (Document.ContextScope ignored = Document.withContext(document)) {
                    AuiDom.place(messages, row, before);
                    AuiDom.inserted(row);
                    followIfNearBottom(document);
                }
            } else if (entry instanceof com.minesystem.chat.TranscriptPlan.Card card) {
                appendCard(document, card.cardId(), before);
            } else if (entry instanceof com.minesystem.chat.TranscriptPlan.Text text) {
                // Stored replies keep their expression tag — it is how the model sees its
                // own past behaviour — so it is stripped here for display only.
                String shown = "assistant".equals(text.role())
                        ? com.minesystem.client.ui.ExpressionTagStream.stripLeadingTag(text.text())
                        : text.text();
                if (!shown.isBlank() || !text.references().isEmpty()) {
                    Element bubble = appendMessage(document,
                            "assistant".equals(text.role()) ? "ai" : "user", shown, before);
                    ChatReferenceUi.appendToMessage(document, bubble, text.references());
                }
            }
            index++;
        }
        return entries.size();
    }
}
