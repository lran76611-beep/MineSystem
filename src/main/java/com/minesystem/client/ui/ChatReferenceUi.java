package com.minesystem.client.ui;

import com.minesystem.chat.reference.ChatReference;
import com.minesystem.chat.reference.ChatReferences;
import com.minesystem.chat.reference.ReferenceDrafts;
import com.minesystem.client.reference.ReferenceCatalog;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import com.sighs.apricityui.layout.Size;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.BooleanSupplier;

/**
 * Native reference picker, draft chips and sent-message reference list (Opus Amber design, 0.15.100).
 *
 * <p>Search and capture inputs share the same draft boundary ({@link #add}). Every selected, added or
 * disabled look is written inline: this engine does not recompute style when a class changes.
 */
public final class ChatReferenceUi {
    public static final String ADD = "referenceAdd";
    public static final String PANEL = "referencePanel";
    public static final String DRAFT = "referenceDraft";
    public static final String TYPE = "referenceType";
    public static final String SEARCH = "referenceSearch";
    public static final String RESULTS = "referenceResults";
    public static final String STATUS = "referenceStatus";
    public static final String ENGINE = "referenceEngine";
    public static final String RANGE = "referenceRange";
    public static final String PAGES = "referencePages";
    public static final String COUNT = "referenceCount";
    public static final String PREVIOUS = "referencePrevious";
    public static final String NEXT = "referenceNext";
    public static final String CLOSE = "referenceClose";
    /** Composer text field that gets focus back when the picker closes. */
    static final String CHAT_INPUT = "input";
    /** A draft chip's label is clipped to this width (document px); the full label is in its title. */
    static final int DRAFT_LABEL_WIDTH = 96;
    private static final long DEBOUNCE_NANOS = 180_000_000L;

    /** The segmented kind buttons, in the order of the select they stand for. */
    static final String[][] KIND_BUTTONS = {
            {"referenceKindItem", "item"}, {"referenceKindBlock", "block"}, {"referenceKindFluid", "fluid"},
            {"referenceKindCard", "card"}, {"referenceKindQuest", "quest"}, {"referenceKindGoal", "goal"},
    };

    @FunctionalInterface
    public interface Search {
        ReferenceCatalog.Page find(ChatReference.Kind kind, String query, int offset);
    }

    private final Document document;
    private final Object conversation;
    private final long epoch;
    private final BooleanSupplier current;
    private final Search search;
    private ChatReference.Kind kind = ChatReference.Kind.ITEM;
    private ReferenceCatalog.Page page;
    private int offset;
    private boolean open;
    private boolean pending;
    private boolean composing;
    private long changedAt;
    /** Result rows and the reference each stands for, so the "added" mark can follow the draft. */
    private final List<Element> resultRows = new ArrayList<>();
    private final List<ChatReference> resultReferences = new ArrayList<>();

    public ChatReferenceUi(Document document, Object conversation, long epoch, BooleanSupplier current) {
        this(document, conversation, epoch, current, ReferenceCatalog::search);
    }

    /** Injectable search keeps DOM tests independent of registries and optional mods. */
    public ChatReferenceUi(Document document, Object conversation, long epoch,
                           BooleanSupplier current, Search search) {
        this.document = document;
        this.conversation = conversation;
        this.epoch = epoch;
        this.current = current;
        this.search = search;
        bind();
        paintKinds();
        refreshDraft();
    }

    private boolean live() {
        return document != null && !document.isDisposed() && conversation != null && current.getAsBoolean();
    }

    private void bind() {
        click(ADD, () -> { if (open) closeAndReturnFocus(); else open(); });
        click(CLOSE, this::closeAndReturnFocus);
        click(PREVIOUS, () -> {
            if (page == null || page.offset() <= 0) return;
            offset = Math.max(0, offset - page.limit());
            searchNow();
        });
        click(NEXT, () -> {
            if (page != null && page.offset() + page.items().size() < page.total()) {
                offset = page.offset() + page.limit();
                searchNow();
            }
        });
        Element type = element(TYPE);
        if (type != null) type.addEventListener("change", event -> chooseKind(type.getValue()));
        for (String[] pair : KIND_BUTTONS) {
            String key = pair[1];
            click(pair[0], () -> chooseKind(key));
        }
        Element field = element(SEARCH);
        if (field != null) {
            field.addEventListener("compositionstart", event -> composing = true);
            field.addEventListener("compositionend", event -> { composing = false; requestSearch(); });
            field.addEventListener("input", event -> requestSearch());
            field.addEventListener("keydown", event -> {
                if (event instanceof com.sighs.apricityui.event.KeyEvent key && "Enter".equals(key.key)) {
                    // Enter searches; it never reaches the chat form, so it cannot send the message.
                    event.preventDefault();
                    event.stopPropagation();
                    if (!composing) searchNow();
                }
            });
        }
    }

    private void click(String id, Runnable action) {
        Element control = element(id);
        if (control != null) control.addEventListener("click", event -> {
            // Panel buttons are type=button and also cancel the event, so none of them submits the chat.
            event.preventDefault();
            if (live()) action.run();
        });
    }

    private Element element(String id) { return AuiDom.byId(document, id); }

    public boolean isOpen() { return open; }

    /** The kind being searched. */
    public ChatReference.Kind kind() { return kind; }

    public void open() {
        if (!live()) return;
        offset = 0;
        open = true;
        Element panel = element(PANEL);
        if (panel != null) {
            panel.getClassList().remove("is-closing");
            panel.getClassList().add("open");
            boolean reduced = document != null && document.documentElement != null
                    && document.documentElement.getClassList().contains("motion-reduced");
            panel.setInlineStyleProperty("animation",
                    reduced ? "none" : "aisys-unfold 240ms cubic-bezier(0.22, 1, 0.36, 1) both");
        }
        show(panel, true);
        paintKinds();
        updateCount();
        searchNow();
        focus(element(SEARCH));
    }

    public void close() {
        open = false;
        pending = false;
        // A hidden input may never deliver compositionend after focus is lost.
        composing = false;
        Element panel = element(PANEL);
        if (panel != null) {
            panel.getClassList().remove("open");
            panel.getClassList().remove("is-closing");
            panel.setInlineStyleProperty("animation", "");
        }
        show(panel, false);
    }

    /** Closing from the panel hands the keyboard back to the message field. */
    private void closeAndReturnFocus() {
        close();
        focus(element(CHAT_INPUT));
    }

    private static void focus(Element element) {
        if (element == null) return;
        try { element.focus(); }
        catch (RuntimeException ignored) { /* focus is a convenience; never fail a click over it */ }
    }

    /** A kind button or the select: switch the search to that kind, from its first page. */
    public void chooseKind(String key) {
        ChatReference.Kind chosen;
        try { chosen = ChatReference.Kind.valueOf(key == null ? "" : key.toUpperCase(Locale.ROOT)); }
        catch (RuntimeException ignored) { chosen = ChatReference.Kind.ITEM; }
        kind = chosen;
        Element type = element(TYPE);
        if (type != null && !kind.key().equals(type.getValue())) {
            Document.runWithContext(document, () -> type.setValue(kind.key()));
        }
        paintKinds();
        Element field = element(SEARCH);
        if (field != null) field.setPlaceholder(placeholder(kind));
        offset = 0;
        searchNow();
    }

    static String placeholder(ChatReference.Kind kind) {
        return switch (kind) {
            case ITEM -> "搜索物品名称或 ID…";
            case BLOCK -> "搜索方块名称或 ID…";
            case FLUID -> "搜索流体名称或 ID…";
            case CARD -> "搜索知识卡标题或内容…";
            case QUEST -> "搜索任务名称…";
            case GOAL -> "搜索当前目标线里的目标…";
        };
    }

    private void paintKinds() {
        if (document == null || document.isDisposed()) return;
        boolean dark = AisysPageTheme.isNight(document);
        for (String[] pair : KIND_BUTTONS) {
            AisysSettingsUi.paintPill(element(pair[0]), pair[1].equals(kind.key()), dark);
        }
    }

    private void requestSearch() {
        offset = 0;
        pending = true;
        changedAt = System.nanoTime();
    }

    /** Called on the client thread; never query JEI or registries on a worker. */
    public void tick() {
        if (!live()) {
            close();
            show(element(DRAFT), false);
            return;
        }
        if (open && pending && !composing && System.nanoTime() - changedAt >= DEBOUNCE_NANOS) searchNow();
    }

    public void searchNow() {
        if (!open || !live() || composing) return;
        pending = false;
        Element field = element(SEARCH);
        String query = field == null || field.getValue() == null ? "" : field.getValue();
        if (query.indexOf('\n') >= 0 || query.indexOf('\r') >= 0) {
            query = query.replace('\n', ' ').replace('\r', ' ');
            AuiDom.setControlValue(field, query);
        }
        if (query.codePointCount(0, query.length()) > 128) {
            clearResults();
            meta("", "");
            status("搜索词最多128个字符，请缩短后重试。");
            return;
        }
        try {
            page = search.find(kind, query, offset);
            if (page == null || !live()) { clearResults(); return; }
            offset = page.offset();
            renderResults(true);
        } catch (RuntimeException | LinkageError failure) {
            clearResults();
            meta("", "");
            status("引用搜索暂不可用；未修改聊天草稿或游戏数据。");
        }
    }

    private void clearResults() {
        page = null;
        resultRows.clear();
        resultReferences.clear();
        Element results = element(RESULTS);
        if (results != null) {
            results.setTextContent("");
            AuiDom.childrenChanged(results);
        }
        paintPager();
    }

    /**
     * One row per object: icon (or a drawn mark for tasks and goals), the literal name, and a muted second
     * line with the registry id and, once it is in this message's draft, "已引用". Rows are the only
     * buttons in the list.
     */
    private void renderResults(boolean newPage) {
        Element results = element(RESULTS);
        if (results == null || page == null) return;
        Set<String> drafted = draftedIdentities();
        if (!newPage && resultRows.size() == page.items().size() && !resultRows.isEmpty()) {
            Document.runWithContext(document, () -> {
                for (int i = 0; i < resultRows.size(); i++) {
                    updateRowDraftState(resultRows.get(i), resultReferences.get(i),
                            drafted.contains(resultReferences.get(i).identity()));
                }
            });
            paintPager();
            return;
        }
        results.setTextContent("");
        resultRows.clear();
        resultReferences.clear();
        if (newPage) resetScroll(results);
        Document.runWithContext(document, () -> {
            if (page.items().isEmpty()) {
                Element empty = AuiDom.create(document, "div", "ref-empty");
                empty.setTextContent(page.notice() == null || page.notice().isBlank() ? "没有匹配的对象。" : page.notice());
                results.appendChild(empty);
            }
            for (ChatReference reference : page.items()) {
                Element row = AuiDom.create(document, "button", "reference-result");
                row.setAttribute("type", "button");
                row.setAttribute("title", reference.id());
                appendGlyph(document, row, reference);
                Element text = AuiDom.create(document, "span", "ref-text");
                Element name = AuiDom.create(document, "span", "ref-name");
                name.setTextContent(reference.label() + (reference.truncated() ? "（摘要）" : ""));
                text.appendChild(name);
                Element sub = AuiDom.create(document, "span", "ref-sub");
                // Own text plus child text is not a safe inline run in AUI; give both a real column.
                Element id = AuiDom.create(document, "span", "ref-id");
                id.setTextContent(reference.id());
                id.setInlineStyleProperty("width", drafted.contains(reference.identity()) ? "calc(100% - 42px)" : "100%");
                sub.appendChild(id);
                if (drafted.contains(reference.identity())) {
                    Element added = AuiDom.create(document, "span", "ref-added");
                    added.setTextContent("  · 已引用");
                    sub.appendChild(added);
                    paintAdded(row, true);
                }
                text.appendChild(sub);
                row.appendChild(text);
                row.addEventListener("click", event -> {
                    event.preventDefault();
                    if (live()) add(reference);
                });
                results.appendChild(row);
                resultRows.add(row);
                resultReferences.add(reference);
            }
        });
        AuiDom.childrenChanged(results);
        meta(engineLabel(page.engine()), page.total() == 0 ? "无匹配结果"
                : "第 " + (page.offset() + 1) + "–" + (page.offset() + page.items().size()) + " 项，共 " + page.total() + " 项");
        if (newPage) status(page.notice() == null || page.notice().isBlank() ? "点击一行加入本条消息。" : page.notice());
        paintPager();
    }

    static String engineLabel(String engine) {
        if ("jei".equals(engine)) return "JEI 搜索";
        if ("registry".equals(engine)) return "基础注册表搜索 · 仅名称与 ID";
        return "本地资料搜索";
    }

    /** Page counter and the two page buttons' enabled look. */
    private void paintPager() {
        Element previous = element(PREVIOUS);
        Element next = element(NEXT);
        Element pages = element(PAGES);
        boolean hasPrevious = page != null && page.offset() > 0;
        boolean hasNext = page != null && page.offset() + page.items().size() < page.total();
        dim(previous, !hasPrevious);
        dim(next, !hasNext);
        if (pages != null) {
            int limit = page == null ? ReferenceCatalog.PAGE_SIZE : Math.max(1, page.limit());
            String text = page == null || page.total() <= limit ? ""
                    : (page.offset() / limit + 1) + " / " + ((page.total() + limit - 1) / limit);
            if (!text.equals(pages.getTextContent())) AuiDom.setText(pages, text);
        }
    }

    private void dim(Element element, boolean disabled) {
        if (element == null) return;
        String currentDisabled = element.getAttribute("aria-disabled");
        if (Boolean.toString(disabled).equals(currentDisabled)) return;
        if (disabled) {
            boolean dark = AisysPageTheme.isNight(document);
            element.setAttribute("disabled", "true");
            element.setInlineStyleProperty("background-color", dark ? "#2A3044" : "#EEEDF2");
            element.setInlineStyleProperty("color", dark ? "#69718A" : "#A9A7B8");
            element.setInlineStyleProperty("border-color", dark ? "#323A50" : "#E4E3EA");
        } else {
            element.removeAttribute("disabled");
            element.setInlineStyleProperty("background-color", "");
            element.setInlineStyleProperty("color", "");
            element.setInlineStyleProperty("border-color", "");
        }
        element.setAttribute("aria-disabled", Boolean.toString(disabled));
        AuiDom.touch(element);
    }

    private void updateRowDraftState(Element row, ChatReference reference, boolean added) {
        Element sub = row.querySelector(".ref-sub");
        Element id = row.querySelector(".ref-id");
        if (id != null) {
            id.setInlineStyleProperty("width", added ? "calc(100% - 42px)" : "100%");
            AuiDom.touch(id);
        }
        Element existingAdded = row.querySelector(".ref-added");
        if (added && existingAdded == null && sub != null) {
            Element addedEl = AuiDom.create(document, "span", "ref-added");
            addedEl.setTextContent("  · 已引用");
            sub.appendChild(addedEl);
            AuiDom.childrenChanged(sub);
        } else if (!added && existingAdded != null && sub != null) {
            sub.removeChild(existingAdded);
            AuiDom.childrenChanged(sub);
        }
        paintAdded(row, added);
    }

    private void paintAdded(Element row, boolean added) {
        if (added) row.getClassList().add("selected");
        else row.getClassList().remove("selected");
        row.setInlineStyleProperty("border-left-color", added ? "#D9A441" : "transparent");
        AuiDom.touch(row);
    }

    private Set<String> draftedIdentities() {
        Set<String> ids = new HashSet<>();
        for (ChatReference reference : references()) ids.add(reference.identity());
        return ids;
    }

    /** Future inventory-hover and crosshair adapters call this same validated draft entry. */
    public ReferenceDrafts.AddResult add(ChatReference reference) {
        if (!live()) throw new IllegalStateException("引用草稿所属对话已变化，请重新打开聊天。");
        ReferenceDrafts.AddResult result = ReferenceDrafts.add(conversation, epoch, reference);
        refreshDraft();
        status(switch (result) {
            case ADDED -> "已加入「" + reference.label() + "」；发送前可点标签移除。";
            case DUPLICATE -> "「" + reference.label() + "」已经在这条消息里了。";
            case FULL -> "每条消息最多引用" + ChatReferences.MAX_REFERENCES + "个对象，请先移除部分引用。";
        });
        return result;
    }

    public List<ChatReference> references() {
        return live() ? ReferenceDrafts.recall(conversation, epoch) : List.of();
    }

    public void accepted() {
        ReferenceDrafts.clear(conversation, epoch);
        refreshDraft();
        close();
    }

    /**
     * Draft chips inside the composer: a "引用 n/8" caption, then one single-line chip per object with its
     * icon or mark, a bounded label (full label in the title), a 摘要 tag when the snapshot was cut, and ×.
     * Also keeps the picker's count and the result rows' "已引用" marks in step with the draft.
     */
    public void refreshDraft() {
        Element draft = element(DRAFT);
        if (draft == null) return;
        draft.setTextContent("");
        List<ChatReference> references = references();
        Document.runWithContext(document, () -> {
            if (!references.isEmpty()) {
                Element caption = AuiDom.create(document, "span", "ref-draft-caption");
                caption.setTextContent("引用 " + references.size() + "/" + ChatReferences.MAX_REFERENCES);
                draft.appendChild(caption);
            }
            for (ChatReference reference : references) {
                Element chip = AuiDom.create(document, "button", "reference-chip reference-remove");
                chip.setAttribute("type", "button");
                chip.setAttribute("aria-label", "移除引用：" + reference.label());
                chip.setAttribute("title", label(reference) + "\n" + reference.id() + "\n点击移除");
                appendGlyph(document, chip, reference);
                // The whole literal label stays in the DOM; a long one is clipped to a fixed width and
                // followed by "…", so the chip stays on one line and the cut is visible.
                Element text = AuiDom.create(document, "span", "reference-label");
                text.setTextContent(reference.label());
                chip.appendChild(text);
                if (measure(draft, reference.label()) > DRAFT_LABEL_WIDTH) {
                    text.setInlineStyleProperty("width", DRAFT_LABEL_WIDTH + "px");
                    text.setInlineStyleProperty("overflow", "hidden");
                    Element more = AuiDom.create(document, "span", "ref-chip-more");
                    more.setTextContent("…");
                    chip.appendChild(more);
                }
                if (reference.truncated()) {
                    Element digest = AuiDom.create(document, "span", "ref-digest");
                    digest.setTextContent("摘要");
                    chip.appendChild(digest);
                }
                Element x = AuiDom.create(document, "span", "ref-chip-x");
                x.setTextContent("×");
                chip.appendChild(x);
                chip.addEventListener("click", event -> {
                    event.preventDefault();
                    if (!live()) return;
                    ReferenceDrafts.remove(conversation, epoch, reference.identity());
                    refreshDraft();
                    status("已移除「" + reference.label() + "」。");
                });
                draft.appendChild(chip);
            }
        });
        show(draft, !references.isEmpty());
        AuiDom.childrenChanged(draft);
        updateCount();
        if (open && page != null) renderResults(false);
    }

    private void updateCount() {
        Element count = element(COUNT);
        if (count == null) return;
        String text = references().size() + " / " + ChatReferences.MAX_REFERENCES;
        if (!text.equals(count.getTextContent())) AuiDom.setText(count, text);
    }

    /** The text form used where a single string is needed (composer labels, web mirror, titles). */
    public static String label(ChatReference reference) {
        return "[" + reference.kind().label() + "] " + reference.label()
                + (reference.truncated() ? "（摘要）" : "");
    }

    /** Cuts by code points, never inside a surrogate pair. */
    static String bounded(String text, int codePoints) {
        if (text == null) return "";
        if (text.codePointCount(0, text.length()) <= codePoints) return text;
        return text.substring(0, text.offsetByCodePoints(0, codePoints)) + "…";
    }

    /**
     * Adds the read-only reference list to a sent or replayed bubble.
     *
     * <p>The bubble's text and its references are two stacked blocks of the content column: the text
     * moves into its own {@code .message-text} block first, because a text node set directly on the
     * content box is painted at the box's origin and the appended list was drawn over it (the 0.15.99
     * overlap). Each reference is a full-width row whose text column has a definite width, so a long or
     * multi-line title wraps inside its border. Only literal labels are rendered; serialized model data
     * never becomes markup, and the snapshot's detail is kept to the row's title.
     */
    public static void appendToMessage(Document document, Element bubble, List<ChatReference> references) {
        if (document == null || bubble == null || references == null || references.isEmpty()) return;
        Element content = bubble.querySelector(".message-content");
        if (content == null) return;
        Document.runWithContext(document, () -> {
            String text = ownText(content);
            content.setTextContent("");
            boolean hasText = !text.isBlank();
            if (hasText) {
                Element body = AuiDom.create(document, "div", "message-text");
                body.setTextContent(text);
                content.appendChild(body);
            }
            Element row = AuiDom.create(document, "div", hasText ? "message-references with-text" : "message-references");
            for (ChatReference reference : references) {
                Element chip = AuiDom.create(document, "span", "reference-chip");
                chip.setAttribute("title", reference.id() + "\n" + reference.detail());
                appendGlyph(document, chip, reference);
                Element column = AuiDom.create(document, "span", "ref-text");
                Element kindTag = AuiDom.create(document, "span", "ref-kind-tag");
                kindTag.setTextContent(reference.kind().label());
                column.appendChild(kindTag);
                Element name = AuiDom.create(document, "span", "reference-label ref-name");
                name.setTextContent(reference.label() + (reference.truncated() ? "（摘要）" : ""));
                column.appendChild(name);
                chip.appendChild(column);
                row.appendChild(chip);
            }
            content.appendChild(row);
            bubble.setInlineStyleProperty("max-width", Math.max(1, Math.ceil(snugWidth(content, text, references))) + "px");
        });
        AuiDom.childrenChanged(content);
        AuiDom.childrenChanged(bubble);
    }

    /** Text that was set directly on the content box (before any child blocks were added). */
    private static String ownText(Element content) {
        if (!content.getChildren().isEmpty()) {
            for (Element child : content.getChildren()) {
                if (child.getClassList().contains("message-text")) return child.getTextContent();
            }
            return "";
        }
        String value = content.getTextContent();
        return value == null ? "" : value;
    }

    /**
     * A snug outer width for the bubble: the longest text line, or the longest reference title plus the
     * icon column and row insets, whichever is wider, never under a readable minimum. The outer box still
     * keeps its percentage cap, so this only stops short messages from stretching to full width.
     */
    static double snugWidth(Element content, String text, List<ChatReference> references) {
        double natural = 0;
        for (String line : (text == null ? "" : text).split("\\R", -1)) {
            natural = Math.max(natural, measure(content, line));
        }
        for (ChatReference reference : references) {
            natural = Math.max(natural, measure(content, reference.label()) * 0.95 + 36);
        }
        return Math.max(150, natural + 26);
    }

    private static double measure(Element element, String text) {
        try { return Size.measureText(element, text == null ? "" : text); }
        catch (RuntimeException failure) { return (text == null ? 0 : text.codePointCount(0, text.length())) * 9.0; }
    }

    /** The 16px icon for registry and card references, a drawn mark for tasks and goals. */
    private static void appendGlyph(Document document, Element parent, ChatReference reference) {
        if (ReferenceIcons.describe(reference) != null) {
            ReferenceIcons.append(document, parent, reference);
            return;
        }
        Element mark = AuiDom.create(document, "span", "reference-mark " + reference.kind().key());
        mark.setAttribute("aria-hidden", "true");
        mark.appendChild(AuiDom.create(document, "span", null));
        parent.appendChild(mark);
    }

    private static void resetScroll(Element results) {
        // Replacement pages own a new origin; do not ease from the removed page's offset.
        results.setScrollTop(0);
        results.setScrollLeft(0);
        results.scrollTop = 0;
        results.scrollLeft = 0;
    }

    private void meta(String engine, String range) {
        Element engineElement = element(ENGINE);
        if (engineElement != null && !engine.equals(engineElement.getTextContent())) AuiDom.setText(engineElement, engine);
        if (engineElement != null) {
            engineElement.setInlineStyleProperty("display", engine.isEmpty() ? "none" : "block");
            AuiDom.touch(engineElement);
        }
        Element rangeElement = element(RANGE);
        if (rangeElement != null && !range.equals(rangeElement.getTextContent())) AuiDom.setText(rangeElement, range);
    }

    private void status(String text) {
        Element status = element(STATUS);
        if (status != null) status.setAttribute("title", text);
        AuiDom.setText(status, text);
    }

    private static void show(Element element, boolean visible) {
        if (element == null) return;
        element.setInlineStyleProperty("display", visible ? "flex" : "none");
        AuiDom.touch(element);
    }
}
