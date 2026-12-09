package com.minesystem.client.ui;

import com.minesystem.knowledge.CardStore;
import com.minesystem.knowledge.CardText;
import com.minesystem.knowledge.CardTags;
import com.minesystem.knowledge.KnowledgeCard;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import net.minecraft.network.chat.Component;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Date;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/**
 * Renders the card library: a list on the left, the selected card on the right.
 *
 * <p>Search and selection share one render pass so the two can never disagree — the
 * list is always exactly the result of the current query, and the detail pane always
 * shows a card that is in that list.
 */
@OnlyIn(Dist.CLIENT)
public final class AisysCardsUi {

    public static final String TITLE_ID = "pageTitle";
    public static final String STATUS_ID = "status";
    public static final String SEARCH_ID = "search";
    public static final String CARDS_ID = "cards";
    public static final String DETAIL_ID = "detail";
    public static final String DELETE_ID = "delete";
    public static final String CLOSE_ID = "close";
    public static final String TAGS_ID = "tags";
    public static final String TAGS_TITLE_ID = "tagsTitle";
    public static final String CLEAR_TAGS_ID = "clearTags";

    public static final String ASK_ID = "askCard";
    public static final String SHARE_ID = "shareKnowledgeCard";
    public static final String ACTION_STATUS_ID = "cardActionStatus";
    public static final String UNREAD_COUNT_ID = "unreadCount";
    public static final String UNREAD_FILTER_ID = "unreadFilter";
    public static final String MARK_ALL_READ_ID = "markAllRead";

    /** Only unread cards are listed; set when the page is opened from the HUD's "view all". */
    private static boolean unreadOnly;
    /** Where the page was opened from ("聊天记录", "HUD"), shown above the card; null when opened directly. */
    private static String origin;

    public static void setUnreadOnly(boolean value) {
        unreadOnly = value;
    }

    public static boolean unreadOnly() {
        return unreadOnly;
    }

    public static void setOrigin(String label) {
        origin = label == null || label.isBlank() ? null : label;
    }

    /** Forgets the per-visit entry state; the next visit opens on the whole library. */
    public static void resetVisit() {
        unreadOnly = false;
        origin = null;
    }

    /** Unread or mentioned cards first (most recently active first), then the rest in their existing order. */
    static List<KnowledgeCard> unreadFirst(List<KnowledgeCard> cards, Map<String, CardStore.ReadState> states) {
        List<KnowledgeCard> unread = new ArrayList<>(), rest = new ArrayList<>();
        for (KnowledgeCard card : cards) {
            CardStore.ReadState state = states.get(card.id);
            (state != null && state != CardStore.ReadState.READ ? unread : rest).add(card);
        }
        unread.sort(Comparator.comparingLong(CardStore::activityAt).reversed());
        unread.addAll(rest);
        return unread;
    }
    private static final long DELETE_CONFIRM_MILLIS = 3_000L;
    private static final double DETAIL_REVEAL_INTERVAL_MILLIS = 35.0;
    private static final double DETAIL_REVEAL_GLIDE_MILLIS = 240.0;
    private static final double DETAIL_REVEAL_OFFSET_PX = 6.0;
    private static final long REVEAL_NOT_STARTED = Long.MIN_VALUE;

    private static final long SHARE_SUCCESS_HOLD_MILLIS = 1_000L;
    private static final double SHARE_SUCCESS_FADE_MILLIS = 120.0;

    public interface Actions {
        boolean ask(KnowledgeCard card);
        boolean share(KnowledgeCard card, Consumer<Boolean> completion);
        boolean delete(String cardId);
    }
    private static final class DetailReveal {
        final Document document;
        final String cardId;
        final String content;
        long startedAt = REVEAL_NOT_STARTED;
        long lastNow = REVEAL_NOT_STARTED;
        List<Element> elements = List.of();
        double[] offsetY = new double[0];

        DetailReveal(Document document, KnowledgeCard card, String content) {
            this.document = document;
            this.cardId = card.id;
            this.content = content;
        }
    }

    private static final class ShareRequest {
        final long generation;
        final Document document;
        final String cardId;
        final String content;
        volatile boolean responseReady;
        volatile boolean responseSuccess;
        boolean accepted;
        boolean responseHandled;

        ShareRequest(long generation, Document document, KnowledgeCard card, String content) {
            this.generation = generation;
            this.document = document;
            this.cardId = card.id;
            this.content = content;
        }
    }

    private static final class ShareFeedback {
        final long generation;
        final Document document;
        final String cardId;
        final String content;
        final long startedAt;
        long lastNow;
        double opacity = Double.NaN;

        ShareFeedback(long generation, Document document, String cardId, String content, long startedAt) {
            this.generation = generation;
            this.document = document;
            this.cardId = cardId;
            this.content = content;
            this.startedAt = startedAt;
            this.lastNow = startedAt;
        }
    }

    private static long shareGeneration;
    private static ShareRequest pendingShare;
    private static ShareFeedback shareFeedback;
    private static DetailReveal detailReveal;

    /** Columns highlighted while the list is showing this card. */
    private static final String ACTIVE_CLASS = "active";

    /** Currently selected card id, held here because the page is rebuilt on search. */
    private static volatile String selected;
    private static final Map<String, String> selectedTags = new LinkedHashMap<>();
    private static final Set<String> expandedTagGroups = new HashSet<>();
    private static Actions actions;
    private static String deleteConfirmId;
    private static long deleteConfirmUntil;
    private static String actionStatusKey;
    private static boolean escapeClearPending;
    private static boolean searchComposing;
    public static List<String> selectedTags() {
        return List.copyOf(selectedTags.values());
    }

    public static void setTagSelected(String tag, boolean checked) {
        String key = CardTags.key(tag);
        if (key.isEmpty()) return;
        if (checked) selectedTags.putIfAbsent(key, tag.strip());
        else selectedTags.remove(key);
    }

    public static void clearTags() {
        selectedTags.clear();
    }

    static void resetTagExpansion() {
        expandedTagGroups.clear();
    }

    /** Restore controls from shared state before wiring events on a rebuilt page. */
    public static void bindControls(Document document) {
        Element search = AuiDom.byId(document, SEARCH_ID);
        if (search != null) {
            search.setPlaceholder(Component.translatable("minesystem.cards.search").getString());
            Document.runWithContext(document, () -> AuiDom.setControlValue(search, query));
            searchComposing = false;
            search.addEventListener("compositionstart", event -> searchComposing = true);
            search.addEventListener("compositionend", event -> searchComposing = false);
            search.addEventListener("input", event -> {
                setQuery(search.getValue());
                requestRepaint();
            });
            search.addEventListener("keydown", event -> {
                if (!(event instanceof com.sighs.apricityui.event.KeyEvent key)
                        || event.target != search || searchComposing) return;
                String value = search.getValue() == null ? "" : search.getValue();
                if ("Escape".equals(key.key) && !value.isEmpty()) {
                    clearSearch(search);
                    escapeClearPending = true;
                } else if ("Enter".equals(key.key)) {
                    List<TagFacet> suggestions = matchingSuggestions(CardStore.all(), value);
                    if (!suggestions.isEmpty()) addSuggestion(suggestions.get(0), search);
                } else if ("Backspace".equals(key.key) && value.isEmpty() && !selectedTags.isEmpty()) {
                    String last = null;
                    for (String selectedKey : selectedTags.keySet()) last = selectedKey;
                    if (last != null) selectedTags.remove(last);
                    requestRepaint();
                }
            });
        }
        escapeClearPending = false;
        AuiDom.setText(AuiDom.byId(document, TAGS_TITLE_ID),
                Component.translatable("minesystem.cards.tags").getString());
        Element clear = AuiDom.byId(document, CLEAR_TAGS_ID);
        if (clear != null) {
            AuiDom.setText(clear, Component.translatable("minesystem.cards.clearTags").getString());
            clear.addEventListener("click", event -> clearAll(search));
        }
        bindUnreadControls(document);
        Element delete = AuiDom.byId(document, DELETE_ID);
        if (delete != null) {
            refreshDeleteControl(delete);
            delete.addEventListener("click", event -> {
                String cardId = selected;
                if (cardId == null || cardId.isBlank()) return;
                long now = System.currentTimeMillis();
                if (!cardId.equals(deleteConfirmId) || now >= deleteConfirmUntil) {
                    deleteConfirmId = cardId;
                    deleteConfirmUntil = now + DELETE_CONFIRM_MILLIS;
                    actionStatusKey = null;
                    requestRepaint();
                    return;
                }
                if (!cardId.equals(selected) || !cardId.equals(deleteConfirmId)) return;
                Actions handler = actions;
                boolean deleted = false;
                try {
                    deleted = handler != null && handler.delete(cardId);
                } catch (RuntimeException ignored) {
                    // The visible failure state is the same whether persistence returns false or throws.
                }
                deleteConfirmId = null;
                deleteConfirmUntil = 0L;
                if (deleted) selected = null;
                else actionStatusKey = "minesystem.cards.delete.failed";
                requestRepaint();
            });
        }
    }

    /** Clears both filter dimensions and the real native input control. */
    public static void clearAll(Element search) {
        clearTags();
        clearSearch(search);
        requestRepaint();
    }

    /** Used by the screen's native Escape path to stop vanilla screen-close handling. */
    public static boolean consumeEscapeClear() {
        boolean pending = escapeClearPending;
        escapeClearPending = false;
        return pending;
    }

    public static boolean isSearchComposing() {
        return searchComposing;
    }

    public static void clearSearch(Element search) {
        setQuery("");
        if (search != null) Document.runWithContext(search.document, () -> AuiDom.setControlValue(search, ""));
        requestRepaint();
    }

    private static void addSuggestion(TagFacet suggestion, Element search) {
        setTagSelected(suggestion.tag, true);
        clearSearch(search);
        if (search != null) search.focus();
    }

    private AisysCardsUi() {
    }

    public static String selected() {
        return selected;
    }

    public static void select(String id) {
        if (!java.util.Objects.equals(selected, id)) {
            resetSelectionActions();
            clearShareState(null);
        }
        selected = id;
    }

    private static void resetSelectionActions() {
        deleteConfirmId = null;
        deleteConfirmUntil = 0L;
        actionStatusKey = null;
    }

    private static void refreshDeleteControl(Element button) {
        if (deleteConfirmId != null && !deleteConfirmId.equals(selected)) resetSelectionActions();
        boolean confirming = selected != null && selected.equals(deleteConfirmId)
                && System.currentTimeMillis() < deleteConfirmUntil;
        AuiDom.setText(button, Component.translatable(confirming
                ? "minesystem.cards.delete.confirm" : "minesystem.cards.delete").getString());
        if (confirming) button.getClassList().add("confirm-delete");
        else button.getClassList().remove("confirm-delete");
    }

    private static void showActionFailure(String key) {
        actionStatusKey = key;
        requestRepaint();
    }

    private static ShareRequest beginShareRequest(Document document, KnowledgeCard card) {
        String content = card.toJson();
        ShareRequest request = new ShareRequest(++shareGeneration, document, card, content);
        pendingShare = request;
        return request;
    }

    private static void receiveShareResponse(ShareRequest request, Boolean success) {
        synchronized (request) {
            if (request.responseReady || request.responseHandled) return;
            request.responseSuccess = Boolean.TRUE.equals(success);
            request.responseReady = true;
        }
    }

    private static void finishShareRequest(ShareRequest request, boolean accepted) {
        if (pendingShare != request) return;
        if (!accepted) {
            pendingShare = null;
            shareGeneration++;
            if (isShareIdentityCurrent(request.document, request.cardId, request.content)) {
                showActionFailure("minesystem.cards.action.failed");
            }
            return;
        }
        request.accepted = true;
    }

    private static boolean isShareIdentityCurrent(Document document, String cardId, String content) {
        if (document == null || document.isDisposed() || !java.util.Objects.equals(selected, cardId)) return false;
        DetailReveal reveal = detailReveal;
        if (reveal == null || reveal.document != document || !reveal.cardId.equals(cardId)
                || !reveal.content.equals(content)) return false;
        KnowledgeCard live = CardStore.get(cardId);
        return live != null && content.equals(live.toJson());
    }

    private static void reconcileShareIdentity(Document document, KnowledgeCard card) {
        String content = card.toJson();
        if (pendingShare != null && (pendingShare.document != document || !pendingShare.cardId.equals(card.id)
                || !pendingShare.content.equals(content))) {
            pendingShare = null;
            shareGeneration++;
        }
        ShareFeedback feedback = shareFeedback;
        if (feedback != null && (feedback.document != document || !feedback.cardId.equals(card.id)
                || !feedback.content.equals(content))) {
            restoreShareButton(feedback.document);
            shareFeedback = null;
        }
    }

    private static void clearShareState(Document document) {
        if (pendingShare != null && (document == null || pendingShare.document == document)) {
            pendingShare = null;
            shareGeneration++;
        }
        if (shareFeedback != null && (document == null || shareFeedback.document == document)) {
            restoreShareButton(shareFeedback.document);
            shareFeedback = null;
        }
    }

    private static void restoreShareButton(Document document) {
        if (document == null || document.isDisposed()) return;
        Element button = AuiDom.byId(document, SHARE_ID);
        if (button == null) return;
        AuiDom.setText(button, Component.translatable("minesystem.cards.share").getString());
        button.getClassList().remove("share-success");
        button.removeInlineStyleProperty("opacity");
    }

    private static void bindShareFeedback(Document document, Element button) {
        ShareFeedback feedback = shareFeedback;
        if (feedback == null || feedback.document != document) return;
        AuiDom.setText(button, Component.translatable("minesystem.cards.share.success").getString());
        button.getClassList().add("share-success");
        double elapsed = Math.max(0.0, feedback.lastNow - feedback.startedAt);
        double opacity = 0.45 + 0.55 * Math.min(1.0, elapsed / SHARE_SUCCESS_FADE_MILLIS);
        feedback.opacity = opacity;
        button.setInlineStyleProperty("opacity", String.format(Locale.ROOT, "%.3f", opacity));
    }

    private static void advanceShareFeedback(Document document, long now) {
        ShareRequest request = pendingShare;
        if (request != null) {
            if (request.document != document || request.generation != shareGeneration
                    || !isShareIdentityCurrent(document, request.cardId, request.content)) {
                pendingShare = null;
                shareGeneration++;
            } else if (request.accepted && request.responseReady && !request.responseHandled) {
                request.responseHandled = true;
                pendingShare = null;
                if (request.responseSuccess) {
                    actionStatusKey = null;
                    shareFeedback = new ShareFeedback(request.generation, document, request.cardId,
                            request.content, now);
                    requestRepaint();
                } else {
                    showActionFailure("minesystem.cards.action.failed");
                }
            }
        }
        ShareFeedback feedback = shareFeedback;
        if (feedback == null) return;
        if (feedback.document != document || !isShareIdentityCurrent(document, feedback.cardId, feedback.content)) {
            restoreShareButton(feedback.document);
            shareFeedback = null;
            return;
        }
        feedback.lastNow = Math.max(feedback.lastNow, now);
        double elapsed = Math.max(0.0, feedback.lastNow - feedback.startedAt);
        Element button = AuiDom.byId(document, SHARE_ID);
        if (elapsed >= SHARE_SUCCESS_HOLD_MILLIS) {
            restoreShareButton(document);
            if (shareFeedback == feedback) shareFeedback = null;
            return;
        }
        if (button == null) return;
        AuiDom.setText(button, Component.translatable("minesystem.cards.share.success").getString());
        button.getClassList().add("share-success");
        double progress = Math.min(1.0, elapsed / SHARE_SUCCESS_FADE_MILLIS);
        double opacity = 0.45 + 0.55 * progress;
        if (Double.isNaN(feedback.opacity) || Math.abs(feedback.opacity - opacity) >= 0.001) {
            feedback.opacity = opacity;
            button.setInlineStyleProperty("opacity", String.format(Locale.ROOT, "%.3f", opacity));
        }
    }

    public static void setActions(Actions value) {
        actions = value;
    }

    public static void resetActions() {
        actions = null;
    }


    /** Drafts only real card context; the host chat remains responsible for explicit sending. */
    public static String askQuestion(KnowledgeCard card) {
        if (card == null) return "";
        String title = card.title == null ? "" : card.title.strip();
        String summary = card.summary == null ? "" : card.summary.strip();
        return Component.translatable("minesystem.cards.ask.draft", title, card.id, summary).getString();
    }

    public static void tickDeleteConfirmation(long now) {
        if (deleteConfirmId == null || now < deleteConfirmUntil) return;
        deleteConfirmId = null;
        deleteConfirmUntil = 0L;
        requestRepaint();
    }

    /**
     * Picks the card whose detail should be shown.
     *
     * <p>Pure so the rule is testable without a DOM: the interesting cases are the ones
     * deletion produces. When the selected id is no longer in the results — because the card
     * was deleted, or the query changed — the selection falls back to the first result, and
     * to nothing at all when there are none. Returning null for the empty case is what tells
     * the renderer to clear the detail pane, so it must not silently keep the old id.
     *
     * @param selected the id currently selected, or null
     * @return the id to show, or null when there is nothing to show
     */
    static String resolveSelection(String selected, List<KnowledgeCard> cards) {
        if (cards == null || cards.isEmpty()) return null;
        for (KnowledgeCard card : cards) {
            if (card != null && card.id != null && card.id.equals(selected)) return selected;
        }
        return cards.get(0).id;
    }

    /** Rebuilds both panes and the all-library tag options for the current filters. */
    public static void render(Document document, String query) {
        setQuery(query);
        Element list = AuiDom.byId(document, CARDS_ID);
        Element detail = AuiDom.byId(document, DETAIL_ID);
        if (list == null || detail == null) return;

        List<KnowledgeCard> library = CardStore.all();
        Map<String, CardStore.ReadState> states = new java.util.HashMap<>();
        int unreadTotal = 0;
        for (KnowledgeCard card : library) {
            CardStore.ReadState state = CardStore.readState(card);
            states.put(card.id, state);
            if (state != CardStore.ReadState.READ) unreadTotal++;
        }
        if (unreadTotal == 0) unreadOnly = false;
        List<KnowledgeCard> filtered = filterCards(library, query, selectedTags());
        if (unreadOnly) filtered.removeIf(card -> states.get(card.id) == CardStore.ReadState.READ);
        List<KnowledgeCard> cards = unreadFirst(filtered, states);
        renderUnreadControls(document, unreadTotal);
        renderTags(document, library, query);
        String previousSelection = selected;
        String resolvedSelection = resolveSelection(selected, cards);
        if (!java.util.Objects.equals(previousSelection, resolvedSelection)) {
            resetSelectionActions();
            clearShareState(null);
        }
        selected = resolvedSelection;

        boolean sameRows = !cards.isEmpty() && matchesExistingRows(list, cards);
        Document.runWithContext(document, () -> {
            detail.setTextContent("");
            detail.setAttribute("data-card-id", "");
            detail.setAttribute("data-card-revision", "0");

            if (cards.isEmpty()) {
                list.setTextContent("");
                stopDetailReveal(document);
                Element empty = AuiDom.create(document, "div", "hint empty-state");
                empty.setTextContent(Component.translatable(unreadOnly ? "minesystem.cards.unread.none"
                        : (query == null || query.isBlank()) && selectedTags.isEmpty()
                                ? "minesystem.cards.empty"
                                : "minesystem.cards.noMatch").getString());
                list.appendChild(empty);
                Element clear = AuiDom.create(document, "button", "empty-clear");
                clear.setAttribute("id", "emptyClearAll");
                clear.setAttribute("type", "button");
                clear.setTextContent(Component.translatable("minesystem.cards.clearTags").getString());
                clear.addEventListener("click", event -> clearAll(AuiDom.byId(document, SEARCH_ID)));
                list.appendChild(clear);
                Element hint = AuiDom.create(document, "div", "hint");
                hint.setTextContent(Component.translatable("minesystem.cards.select").getString());
                detail.appendChild(hint);
                return;
            }

            if (sameRows) {
                List<Element> existing = list.getChildren();
                for (int i = 0; i < cards.size(); i++) {
                    KnowledgeCard card = cards.get(i);
                    updateRowInPlace(document, existing.get(i), card, states.get(card.id));
                }
            } else {
                list.setTextContent("");
                for (KnowledgeCard card : cards) list.appendChild(row(document, card, states.get(card.id)));
            }

            KnowledgeCard current = null;
            for (KnowledgeCard card : cards) {
                if (card.id.equals(selected)) {
                    current = card;
                    break;
                }
            }
            if (current == null) return;
            DetailReveal reveal = prepareDetailReveal(document, current);
            reconcileShareIdentity(document, current);
            Element pane = detailPane(document, current, states.get(current.id));
            detail.appendChild(pane);
            bindDetailReveal(reveal, pane);
            detail.setAttribute("data-card-id", current.id);
            detail.setAttribute("data-card-revision", Long.toString(CardStore.activityAt(current)));
        });

        Element status = AuiDom.byId(document, STATUS_ID);
        if (status != null) {
            status.setTextContent(Component.translatable(
                    "minesystem.cards.summary", cards.size()).getString());
        }
        Element delete = AuiDom.byId(document, DELETE_ID);
        if (delete != null) {
            // Nothing to delete when nothing is selected.
            delete.setInlineStyleProperty("display", selected == null ? "none" : "block");
            refreshDeleteControl(delete);
        }

        // One incremental rebuild per subtree, rather than marking the page.
        if (!sameRows) AuiDom.childrenChanged(list);
        AuiDom.childrenChanged(detail);
    }

    private static final int DEFAULT_TAG_LIMIT = 6;
    private static final String[] TAG_GROUP_ORDER = {"category", "mod", "other"};
    private record TagFacet(String key, String tag, String groupId, String groupLabel, String value, int count) {}

    private static List<KnowledgeCard> filterCards(List<KnowledgeCard> library, String query,
                                                    List<String> selected) {
        List<KnowledgeCard> result = new ArrayList<>();
        for (KnowledgeCard card : library) {
            if (card != null && CardTags.matches(card, selected) && matchesText(card, query)) result.add(card);
        }
        return result;
    }

    private static boolean matchesText(KnowledgeCard card, String query) {
        String needle = query == null ? "" : query.strip().toLowerCase(Locale.ROOT);
        if (needle.isEmpty()) return true;
        StringBuilder text = new StringBuilder();
        appendSearchText(text, card.title);
        appendSearchText(text, card.summary);
        CardTags.normalize(card);
        for (String tag : card.tags) {
            TagFacet facet = facet(tag, 0);
            appendSearchText(text, tag);
            appendSearchText(text, facet.groupLabel);
            appendSearchText(text, facet.value);
        }
        if (card.sections != null) for (KnowledgeCard.Section section : card.sections) {
            if (section == null) continue;
            appendSearchText(text, section.heading);
            appendSearchText(text, section.text);
            if (section.items != null) for (String item : section.items) appendSearchText(text, item);
        }
        return text.toString().toLowerCase(Locale.ROOT).contains(needle);
    }

    private static void appendSearchText(StringBuilder text, String value) {
        if (value != null) text.append(value).append('\n');
    }

    private static List<TagFacet> tagFacets(List<KnowledgeCard> library) {
        Map<String, String> names = new LinkedHashMap<>();
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (KnowledgeCard card : library) {
            if (card == null) continue;
            CardTags.normalize(card);
            Set<String> once = new HashSet<>();
            for (String tag : card.tags) {
                String key = CardTags.key(tag);
                if (key.isEmpty() || !once.add(key)) continue;
                names.putIfAbsent(key, tag);
                counts.merge(key, 1, Integer::sum);
            }
        }
        List<TagFacet> facets = new ArrayList<>();
        names.forEach((key, tag) -> facets.add(facet(tag, counts.getOrDefault(key, 0))));
        facets.sort(facetOrder());
        return facets;
    }

    private static Comparator<TagFacet> facetOrder() {
        return Comparator.comparingInt(TagFacet::count).reversed()
                .thenComparingInt(f -> groupOrder(f.groupId))
                .thenComparing(f -> f.value.toLowerCase(Locale.ROOT))
                .thenComparing(TagFacet::key);
    }

    private static int groupOrder(String group) {
        return switch (group) { case "category" -> 0; case "mod" -> 1; default -> 2; };
    }

    private static TagFacet facet(String tag, int count) {
        String key = CardTags.key(tag);
        String groupId;
        String value;
        if (key.startsWith(CardTags.CATEGORY)) {
            groupId = "category";
            value = Component.translatable("minesystem.cards.category."
                    + key.substring(CardTags.CATEGORY.length())).getString();
        } else if (key.startsWith(CardTags.MOD)) {
            groupId = "mod";
            value = key.equals(CardTags.UNKNOWN_MOD)
                    ? Component.translatable("minesystem.cards.unknownMod").getString()
                    : tag.substring(Math.min(tag.length(), CardTags.MOD.length())).strip();
        } else {
            groupId = "other";
            value = tag == null ? "" : tag.strip();
        }
        String groupLabel = Component.translatable("minesystem.cards.group." + groupId).getString();
        return new TagFacet(key, tag, groupId, groupLabel, value, count);
    }

    private static List<TagFacet> matchingSuggestions(List<KnowledgeCard> library, String query) {
        String needle = query == null ? "" : query.strip().toLowerCase(Locale.ROOT);
        if (needle.isEmpty()) return List.of();
        return tagFacets(library).stream()
                .filter(f -> !selectedTags.containsKey(f.key))
                .filter(f -> f.groupLabel.toLowerCase(Locale.ROOT).contains(needle)
                        || f.value.toLowerCase(Locale.ROOT).contains(needle))
                .sorted(Comparator.comparingInt(TagFacet::count).reversed()
                        .thenComparingInt(f -> groupOrder(f.groupId))
                        .thenComparing(f -> f.value.toLowerCase(Locale.ROOT))
                        .thenComparing(TagFacet::key))
                .limit(8).toList();
    }

    private static void renderTags(Document document, List<KnowledgeCard> library, String query) {
        Element tags = AuiDom.byId(document, TAGS_ID);
        Element selected = AuiDom.byId(document, "selectedTags");
        if (tags == null) return;
        List<TagFacet> facets = tagFacets(library);
        Map<String, TagFacet> byKey = new LinkedHashMap<>();
        for (TagFacet facet : facets) byKey.put(facet.key, facet);

        Document.runWithContext(document, () -> {
            if (selected != null) {
                selected.setTextContent("");
                selected.setInlineStyleProperty("display", selectedTags.isEmpty() ? "none" : "flex");
                if (!selectedTags.isEmpty()) {
                    Element label = AuiDom.create(document, "span", "selected-label");
                    label.setTextContent(Component.translatable("minesystem.cards.selected").getString());
                    selected.appendChild(label);
                    for (Map.Entry<String, String> entry : selectedTags.entrySet()) {
                        TagFacet facet = byKey.getOrDefault(entry.getKey(), facet(entry.getValue(), 0));
                        Element chip = AuiDom.create(document, "div", "selected-chip");
                        chip.setAttribute("data-tag", facet.key);
                        Element group = AuiDom.create(document, "span", "tag-chip-group");
                        group.setTextContent(facet.groupLabel);
                        Element value = AuiDom.create(document, "span", "tag-chip-value");
                        value.setTextContent(facet.value);
                        Element count = AuiDom.create(document, "span", "tag-count");
                        count.setTextContent(Integer.toString(facet.count));
                        Element remove = AuiDom.create(document, "button", "selected-remove");
                        remove.setAttribute("type", "button");
                        remove.setAttribute("aria-label", Component.translatable(
                                "minesystem.cards.removeTag", facet.value).getString());
                        remove.setTextContent("×");
                        remove.addEventListener("click", event -> {
                            setTagSelected(facet.tag, false);
                            requestRepaint();
                        });
                        chip.appendChild(group);
                        chip.appendChild(value);
                        chip.appendChild(count);
                        chip.appendChild(remove);
                        selected.appendChild(chip);
                    }
                }
            }
            tags.setTextContent("");
            String needle = query == null ? "" : query.strip();
            if (!needle.isEmpty()) {
                List<TagFacet> suggestions = matchingSuggestions(library, needle);
                if (!suggestions.isEmpty()) {
                    Element row = AuiDom.create(document, "div", "tag-group-row suggestion-row");
                    Element label = AuiDom.create(document, "span", "group-label");
                    label.setTextContent(Component.translatable("minesystem.cards.suggestions").getString());
                    Element list = AuiDom.create(document, "div", "tag-chip-list");
                    for (TagFacet facet : suggestions) list.appendChild(tagChip(document, facet, needle, true));
                    row.appendChild(label);
                    row.appendChild(list);
                    tags.appendChild(row);
                }
            } else {
                Map<String, List<TagFacet>> groups = new LinkedHashMap<>();
                for (String group : TAG_GROUP_ORDER) groups.put(group, new ArrayList<>());
                for (TagFacet facet : facets) groups.computeIfAbsent(facet.groupId, ignored -> new ArrayList<>()).add(facet);
                for (String groupId : TAG_GROUP_ORDER) {
                    List<TagFacet> groupFacets = groups.getOrDefault(groupId, List.of());
                    if (groupFacets.isEmpty()) continue;
                    boolean expanded = expandedTagGroups.contains(groupId);
                    List<TagFacet> shown = new ArrayList<>();
                    for (int i = 0; i < groupFacets.size(); i++) {
                        TagFacet facet = groupFacets.get(i);
                        if (expanded || i < DEFAULT_TAG_LIMIT || selectedTags.containsKey(facet.key)) shown.add(facet);
                    }
                    int hidden = groupFacets.size() - shown.size();
                    Element row = AuiDom.create(document, "div", "tag-group-row"
                            + (expanded ? " expanded" : ""));
                    Element label = AuiDom.create(document, "span", "group-label");
                    label.setTextContent(Component.translatable("minesystem.cards.group." + groupId).getString());
                    Element stack = AuiDom.create(document, "div", "tag-group-stack");
                    Element chipList = AuiDom.create(document, "div", "tag-chip-list");
                    for (TagFacet facet : shown) chipList.appendChild(tagChip(document, facet, "", false));
                    stack.appendChild(chipList);
                    if (hidden > 0 || (expanded && groupFacets.size() > DEFAULT_TAG_LIMIT)) {
                        Element more = AuiDom.create(document, "button", "group-more");
                        more.setAttribute("type", "button");
                        more.setAttribute("data-group", groupId);
                        more.setTextContent(Component.translatable(expanded
                                ? "minesystem.cards.collapseTags"
                                : "minesystem.cards.moreTags", hidden).getString());
                        more.addEventListener("click", event -> {
                            if (!expandedTagGroups.add(groupId)) expandedTagGroups.remove(groupId);
                            requestRepaint();
                        });
                        stack.appendChild(more);
                    }
                    row.appendChild(label);
                    row.appendChild(stack);
                    tags.appendChild(row);
                }
            }
        });
        if (selected != null) AuiDom.childrenChanged(selected);
        AuiDom.childrenChanged(tags);
    }

    private static Element tagChip(Document document, TagFacet facet, String query, boolean suggestion) {
        Element chip = AuiDom.create(document, "button", "tag-chip"
                + (selectedTags.containsKey(facet.key) ? " selected" : "")
                + (suggestion ? " suggestion" : ""));
        chip.setAttribute("type", "button");
        chip.setAttribute("data-tag", facet.key);
        chip.setAttribute("aria-pressed", Boolean.toString(selectedTags.containsKey(facet.key)));
        if (suggestion) {
            Element group = AuiDom.create(document, "span", "tag-chip-group");
            appendHighlight(document, group, facet.groupLabel, query);
            chip.appendChild(group);
        }
        Element value = AuiDom.create(document, "span", "tag-chip-value");
        appendHighlight(document, value, facet.value, query);
        chip.appendChild(value);
        Element count = AuiDom.create(document, "span", "tag-count");
        count.setTextContent(Integer.toString(facet.count));
        chip.appendChild(count);
        chip.addEventListener("click", event -> {
            if (suggestion) addSuggestion(facet, AuiDom.byId(document, SEARCH_ID));
            else {
                setTagSelected(facet.tag, !selectedTags.containsKey(facet.key));
                requestRepaint();
            }
        });
        return chip;
    }

    private static void appendHighlight(Document document, Element parent, String value, String query) {
        String text = value == null ? "" : value;
        String needle = query == null ? "" : query.strip().toLowerCase(Locale.ROOT);
        int match = needle.isEmpty() ? -1 : text.toLowerCase(Locale.ROOT).indexOf(needle);
        int start = -1;
        int end = -1;
        // Unicode lowercasing can expand a code point (for example İ -> i + dot).
        // Folded offsets must never be applied directly to the original label.
        if (match >= 0) {
            int foldedOffset = 0;
            for (int offset = 0; offset < text.length();) {
                int next = offset + Character.charCount(text.codePointAt(offset));
                int foldedNext = foldedOffset + text.substring(offset, next).toLowerCase(Locale.ROOT).length();
                if (foldedOffset <= match && match < foldedNext) start = offset;
                if (foldedOffset < match + needle.length() && match + needle.length() <= foldedNext) end = next;
                foldedOffset = foldedNext;
                offset = next;
            }
        }
        if (start < 0 || end < start) {
            parent.setTextContent(text);
            return;
        }
        if (start > 0) {
            Element before = AuiDom.create(document, "span", null);
            before.setTextContent(text.substring(0, start));
            parent.appendChild(before);
        }
        Element marked = AuiDom.create(document, "span", "tag-match");
        marked.setTextContent(text.substring(start, end));
        parent.appendChild(marked);
        if (end < text.length()) {
            Element after = AuiDom.create(document, "span", null);
            after.setTextContent(text.substring(end));
            parent.appendChild(after);
        }
    }

    static String tagLabel(String tag) {
        TagFacet facet = facet(tag, 0);
        return facet.groupLabel + ": " + facet.value;
    }

    private static String rowMetadata(KnowledgeCard card) {
        List<String> values = new ArrayList<>();
        for (String tag : card.tags) {
            String key = CardTags.key(tag);
            if (key.startsWith(CardTags.CATEGORY) || key.startsWith(CardTags.MOD)) {
                values.add(facet(tag, 0).value);
            }
        }
        return String.join(" · ", values);
    }

    /**
     * The unread count, the "unread" filter and "mark all read" in the top bar. Visibility and the
     * filter's pressed look are written inline: a class change does not recompute an element here.
     */
    private static void renderUnreadControls(Document document, int unreadTotal) {
        boolean any = unreadTotal > 0;
        Element count = AuiDom.byId(document, UNREAD_COUNT_ID);
        if (count != null) {
            AuiDom.setText(count, any ? Component.translatable("minesystem.cards.unread.count", unreadTotal).getString() : "");
            count.setInlineStyleProperty("display", any ? "flex" : "none");
            AuiDom.touch(count);
        }
        Element filter = AuiDom.byId(document, UNREAD_FILTER_ID);
        if (filter != null) {
            AuiDom.setText(filter, Component.translatable("minesystem.cards.unread.filter", unreadTotal).getString());
            filter.setInlineStyleProperty("display", any ? "flex" : "none");
            filter.setAttribute("aria-pressed", Boolean.toString(unreadOnly));
            filter.setInlineStyleProperty("background", unreadOnly ? UNREAD_FILL : "transparent");
            filter.setInlineStyleProperty("color", unreadOnly ? UNREAD_INK : "");
            filter.setInlineStyleProperty("border-color", unreadOnly ? UNREAD_FILL : "");
            AuiDom.touch(filter);
        }
        Element markAll = AuiDom.byId(document, MARK_ALL_READ_ID);
        if (markAll != null) {
            AuiDom.setText(markAll, Component.translatable("minesystem.cards.unread.markAll").getString());
            markAll.setInlineStyleProperty("display", any ? "flex" : "none");
            AuiDom.touch(markAll);
        }
    }

    /** The amber the HUD and the chat use for "new", with dark ink on it. */
    static final String UNREAD_FILL = "#d9a441";
    static final String UNREAD_INK = "#2f2b33";
    static final String UPDATED_INK = "#6f8fbf";
    static final String MENTIONED_INK = "#5fa886";
    static final String MENTIONED_BG = "rgba(95, 168, 134, 0.14)";

    private static String unreadAttr(CardStore.ReadState state) {
        if (state == null || state == CardStore.ReadState.READ) return null;
        return switch (state) {
            case NEW -> "new";
            case UPDATED -> "updated";
            case MENTIONED -> "mentioned";
            case READ -> null;
        };
    }

    /** The "新" / "更新" / "提及" tag for an attention-needing card, styled at creation; null for a read card. */
    static Element unreadFlag(Document document, CardStore.ReadState state, String classes) {
        if (state == null || state == CardStore.ReadState.READ) return null;
        Element flag = AuiDom.create(document, "span", classes);
        flag.setAttribute("data-unread", unreadAttr(state));
        if (state == CardStore.ReadState.MENTIONED) {
            flag.setTextContent(Component.translatable("minesystem.cards.unread.mentioned").getString());
            flag.setInlineStyleProperty("background", MENTIONED_BG);
            flag.setInlineStyleProperty("color", MENTIONED_INK);
            flag.setInlineStyleProperty("border", "1px solid " + MENTIONED_INK);
            return flag;
        }
        boolean updated = state == CardStore.ReadState.UPDATED;
        flag.setTextContent(Component.translatable(updated
                ? "minesystem.cards.unread.updated" : "minesystem.cards.unread.new").getString());
        flag.setInlineStyleProperty("background", updated ? "transparent" : UNREAD_FILL);
        flag.setInlineStyleProperty("color", updated ? UPDATED_INK : UNREAD_INK);
        flag.setInlineStyleProperty("border", "1px solid " + (updated ? UPDATED_INK : UNREAD_FILL));
        return flag;
    }

    /** Binds the bar's unread controls once per page. */
    static void bindUnreadControls(Document document) {
        Element filter = AuiDom.byId(document, UNREAD_FILTER_ID);
        if (filter != null) filter.addEventListener("click", event -> {
            unreadOnly = !unreadOnly;
            requestRepaint();
        });
        Element markAll = AuiDom.byId(document, MARK_ALL_READ_ID);
        if (markAll != null) markAll.addEventListener("click", event -> {
            CardStore.markAllRead();
            unreadOnly = false;
            requestRepaint();
        });
    }

    /** One clickable row in the list. Unread rows have a bold title and a "新"/"更新" tag in place of the date. */
    private static boolean matchesExistingRows(Element list, List<KnowledgeCard> cards) {
        List<Element> children = list.getChildren();
        if (children.size() != cards.size()) return false;
        for (int i = 0; i < cards.size(); i++) {
            Element row = children.get(i);
            if (!row.getClassList().contains("card-row")) return false;
            if (!java.util.Objects.equals(cards.get(i).id, row.getAttribute("data-card-id"))) return false;
        }
        return true;
    }

    private static void updateRowInPlace(Document document, Element row, KnowledgeCard card,
                                         CardStore.ReadState state) {
        if (card.id.equals(selected)) row.getClassList().add(ACTIVE_CLASS);
        else row.getClassList().remove(ACTIVE_CLASS);

        String unreadKind = unreadAttr(state);
        boolean unread = unreadKind != null;
        if (unread) row.setAttribute("data-unread", unreadKind);
        else row.removeAttribute("data-unread");

        Element title = row.querySelector(".row-title");
        if (title != null) {
            title.setTextContent(card.title);
            title.setInlineStyleProperty("font-weight", unread ? "bold" : "");
            AuiDom.touch(title);
        }
        Element existingFlag = row.querySelector(".row-flag");
        Element existingDate = row.querySelector(".row-date");
        Element newFlag = unreadFlag(document, state, "row-flag");
        if (newFlag != null) {
            if (existingDate != null) row.removeChild(existingDate);
            if (existingFlag != null) row.removeChild(existingFlag);
            row.appendChild(newFlag);
            AuiDom.childrenChanged(row);
        } else {
            if (existingFlag != null) {
                row.removeChild(existingFlag);
                Element date = AuiDom.create(document, "span", "row-date");
                date.setTextContent(shortDate(card.createdAt));
                row.appendChild(date);
                AuiDom.childrenChanged(row);
            } else if (existingDate != null) {
                existingDate.setTextContent(shortDate(card.createdAt));
                AuiDom.touch(existingDate);
            }
        }
        AuiDom.touch(row);
    }

    private static Element row(Document document, KnowledgeCard card, CardStore.ReadState state) {
        Element row = AuiDom.create(document, "div", "card-row");
        row.setAttribute("data-card-id", card.id);
        if (card.id.equals(selected)) row.getClassList().add(ACTIVE_CLASS);
        String unreadKind = unreadAttr(state);
        boolean unread = unreadKind != null;
        if (unread) row.setAttribute("data-unread", unreadKind);

        appendIcon(document, row, card.icon);
        Element copy = AuiDom.create(document, "div", "row-copy");
        Element title = AuiDom.create(document, "div", "row-title");
        title.setTextContent(card.title);
        if (unread) title.setInlineStyleProperty("font-weight", "bold");
        copy.appendChild(title);
        CardTags.normalize(card);
        Element tags = AuiDom.create(document, "div", "row-tags");
        tags.setTextContent(rowMetadata(card));
        copy.appendChild(tags);
        row.appendChild(copy);
        Element flag = unreadFlag(document, state, "row-flag");
        if (flag != null) {
            row.appendChild(flag);
        } else {
            Element date = AuiDom.create(document, "span", "row-date");
            date.setTextContent(shortDate(card.createdAt));
            row.appendChild(date);
        }

        row.addEventListener("click", event -> {
            select(card.id);
            // Re-render rather than toggling classes by hand: the highlight and the
            // detail pane are both derived from the selection, and one pass keeps them
            // consistent.
            requestRepaint();
        });
        return row;
    }

    /** The selected card in full. */
    private static Element detailPane(Document document, KnowledgeCard card, CardStore.ReadState state) {
        Element pane = AuiDom.create(document, "div", "detail-content");
        if (origin != null) {
            Element from = AuiDom.create(document, "div", "detail-origin");
            from.setAttribute("id", "detailOrigin");
            from.setTextContent(Component.translatable("minesystem.cards.origin", origin).getString());
            pane.appendChild(from);
        }

        Element head = AuiDom.create(document, "div", "detail-head");
        appendIcon(document, head, card.icon);
        Element headCopy = AuiDom.create(document, "div", "detail-head-copy");
        Element title = reveal(AuiDom.create(document, "span", "detail-title"));
        title.setTextContent(card.title);
        headCopy.appendChild(title);
        CardTags.normalize(card);
        Element tags = reveal(AuiDom.create(document, "div", "detail-tags"));
        for (String tag : card.tags) {
            TagFacet facet = facet(tag, 0);
            Element button = AuiDom.create(document, "button", "detail-tag");
            button.setAttribute("type", "button");
            button.setAttribute("data-tag", facet.key);
            Element group = AuiDom.create(document, "span", "detail-tag-group");
            group.setTextContent(facet.groupLabel);
            Element value = AuiDom.create(document, "span", "detail-tag-value");
            value.setTextContent(facet.value);
            button.appendChild(group);
            button.appendChild(value);
            button.addEventListener("click", event -> {
                setTagSelected(tag, true);
                requestRepaint();
            });
            tags.appendChild(button);
        }
        headCopy.appendChild(tags);
        head.appendChild(headCopy);
        Element flag = unreadFlag(document, state, "detail-flag");
        if (flag != null) head.appendChild(flag);
        pane.appendChild(head);
        if (state == CardStore.ReadState.UPDATED) {
            Element note = AuiDom.create(document, "div", "detail-updated");
            note.setAttribute("id", "detailUpdated");
            note.setTextContent(Component.translatable("minesystem.cards.unread.updatedNote").getString());
            pane.appendChild(note);
        } else if (state == CardStore.ReadState.MENTIONED) {
            Element note = AuiDom.create(document, "div", "detail-mentioned");
            note.setAttribute("id", "detailMentioned");
            note.setTextContent(Component.translatable("minesystem.cards.unread.mentionedNote").getString());
            pane.appendChild(note);
        }

        Element actionsRow = AuiDom.create(document, "div", "opus-card-actions");
        Element ask = AuiDom.create(document, "button", "opus-card-action primary");
        ask.setAttribute("type", "button");
        ask.setAttribute("id", ASK_ID);
        ask.setTextContent(Component.translatable("minesystem.cards.ask").getString());
        ask.addEventListener("click", event -> {
            if (!card.id.equals(selected)) return;
            Actions handler = actions;
            try {
                if (handler == null || !handler.ask(card)) showActionFailure("minesystem.cards.action.failed");
            } catch (RuntimeException failure) {
                showActionFailure("minesystem.cards.action.failed");
            }
        });
        actionsRow.appendChild(ask);
        Element share = AuiDom.create(document, "button", "opus-card-action share-action");
        share.setAttribute("type", "button");
        share.setAttribute("id", SHARE_ID);
        AuiDom.setText(share, Component.translatable("minesystem.cards.share").getString());
        bindShareFeedback(document, share);
        share.addEventListener("click", event -> {
            if (!isShareIdentityCurrent(document, card.id, card.toJson())) return;
            // Keep the original acknowledgement owner while its transport slot is occupied.
            if (pendingShare != null) return;
            Actions handler = actions;
            ShareRequest request = beginShareRequest(document, card);
            boolean accepted = false;
            try {
                accepted = handler != null && handler.share(card, success -> receiveShareResponse(request, success));
            } catch (RuntimeException failure) {
                accepted = false;
            }
            finishShareRequest(request, accepted);
        });
        actionsRow.appendChild(share);
        pane.appendChild(actionsRow);


        if (card.summary != null && !card.summary.isBlank()) {
            Element summary = reveal(AuiDom.create(document, "div", "detail-summary"));
            summary.setTextContent(card.summary);
            pane.appendChild(summary);
        }

        for (KnowledgeCard.Section section : card.sections) {
            if (section == null || section.isEmpty()) continue;
            if (section.heading != null && !section.heading.isBlank()) {
                Element heading = reveal(AuiDom.create(document, "div", "section-heading"));
                heading.setTextContent(section.heading);
                pane.appendChild(heading);
            }
            if (section.text != null && !section.text.isBlank()) {
                appendProse(document, pane, section.text);
            }
            if (section.items != null && !section.items.isEmpty()) {
                boolean ordered = KnowledgeCard.Section.KIND_STEPS.equals(section.kind);
                Element list = AuiDom.create(document, ordered ? "ol" : "ul",
                        ordered ? "opus-card-steps" : "opus-card-list");
                for (String item : section.items) {
                    if (item == null || item.isBlank()) continue;
                    Element li = reveal(AuiDom.create(document, "li", null));
                    // A bullet goes through the same colouring as prose: an id inside one is still
                    // the word the player copies out.
                    appendRuns(document, li, CardText.runs(item));
                    list.appendChild(li);
                }
                pane.appendChild(list);
            }
        }

        if (card.source != null && !card.source.isBlank()) {
            Element source = reveal(AuiDom.create(document, "div", "detail-source"));
            source.setTextContent(Component.translatable(
                    "minesystem.chat.card.source", card.source).getString());
            pane.appendChild(source);
        }
        if (actionStatusKey != null) {
            Element actionStatus = AuiDom.create(document, "div", "opus-card-action-status");
            actionStatus.setAttribute("id", ACTION_STATUS_ID);
            actionStatus.setTextContent(Component.translatable(actionStatusKey).getString());
            pane.appendChild(actionStatus);
        }
        return pane;
    }
    private static void appendProse(Document document, Element pane, String text) {
        Element list = null;
        for (CardText.Line line : CardText.lines(text)) {
            if (line.bullet()) {
                if (list == null) {
                    list = AuiDom.create(document, "ul", null);
                    pane.appendChild(list);
                }
                Element li = reveal(AuiDom.create(document, "li", null));
                appendRuns(document, li, line.runs());
                list.appendChild(li);
                continue;
            }
            list = null;
            Element block = reveal(AuiDom.create(document, "div", "card-line"));
            appendRuns(document, block, line.runs());
            pane.appendChild(block);
        }
    }

    /** Appends one line's runs as spans, each carrying the class its kind draws in. */
    private static void appendRuns(Document document, Element parent, List<CardText.Run> runs) {
        for (CardText.Run run : runs) {
            Element span = AuiDom.create(document, "span", classNameFor(run.kind()));
            span.setTextContent(run.text());
            parent.appendChild(span);
        }
    }

    /** {@code null} for ordinary text, so most of a card keeps the body style. */
    private static String classNameFor(CardText.Kind kind) {
        return switch (kind) {
            case LABEL -> "card-label";
            case CODE -> "card-code";
            case NUMBER -> "card-number";
            case PLAIN -> null;
        };
    }

    /** An item icon, when the card names one that still resolves. */
    private static void appendIcon(Document document, Element parent, String iconId) {
        if (iconId == null || iconId.isBlank()) return;
        Element icon = AuiDom.create(document, "item-icon", null);
        icon.setAttribute("src", iconId);
        parent.appendChild(icon);
    }

    private static Element reveal(Element element) {
        element.getClassList().add("detail-reveal");
        element.setInlineStyleProperty("transform", String.format(Locale.ROOT, "translateY(%.3fpx)", DETAIL_REVEAL_OFFSET_PX));
        return element;
    }

    private static DetailReveal prepareDetailReveal(Document document, KnowledgeCard card) {
        String content = card.toJson();
        DetailReveal current = detailReveal;
        if (current == null || current.document != document || !current.cardId.equals(card.id)
                || !current.content.equals(content)) {
            current = new DetailReveal(document, card, content);
            detailReveal = current;
        }
        return current;
    }

    private static void bindDetailReveal(DetailReveal state, Element pane) {
        state.elements = pane.querySelectorAll(".detail-reveal");
        state.offsetY = new double[state.elements.size()];
        java.util.Arrays.fill(state.offsetY, Double.NaN);
        double elapsed = state.startedAt == REVEAL_NOT_STARTED
                ? 0.0 : Math.max(0.0, state.lastNow - state.startedAt);
        boolean reduced = isMotionReduced(state.document);
        for (int i = 0; i < state.elements.size(); i++) {
            applyRevealTransform(state, i, reduced ? 0.0 : revealOffsetY(i, elapsed));
        }
    }

    /** Advances Zero-FBO transform glide on each logical content block; no DOM work runs off-thread. */
    public static void advanceDetailReveal(Document document, long monotonicMillis) {
        if (document == null || document.isDisposed()) return;
        DetailReveal state = detailReveal;
        if (state == null || state.document != document) {
            clearShareState(document);
            return;
        }
        if (state.startedAt == REVEAL_NOT_STARTED) state.startedAt = monotonicMillis;
        state.lastNow = state.lastNow == REVEAL_NOT_STARTED
                ? monotonicMillis : Math.max(state.lastNow, monotonicMillis);
        double elapsed = Math.max(0.0, state.lastNow - state.startedAt);
        boolean reduced = isMotionReduced(document);
        for (int i = 0; i < state.elements.size(); i++) {
            Element element = state.elements.get(i);
            if (element == null || element.document != document) continue;
            applyRevealTransform(state, i, reduced ? 0.0 : revealOffsetY(i, elapsed));
        }
        advanceShareFeedback(document, state.lastNow);
    }

    private static boolean isMotionReduced(Document document) {
        return document != null && document.documentElement != null
                && document.documentElement.getClassList().contains("motion-reduced");
    }

    private static double revealOffsetY(int index, double elapsedMillis) {
        double progress = (elapsedMillis - index * DETAIL_REVEAL_INTERVAL_MILLIS) / DETAIL_REVEAL_GLIDE_MILLIS;
        if (progress <= 0.0) return DETAIL_REVEAL_OFFSET_PX;
        if (progress >= 1.0) return 0.0;
        double inv = 1.0 - progress;
        double eased = 1.0 - inv * inv * inv;
        return DETAIL_REVEAL_OFFSET_PX * (1.0 - eased);
    }

    private static void applyRevealTransform(DetailReveal state, int index, double offsetY) {
        if (index < 0 || index >= state.elements.size() || Math.abs(state.offsetY[index] - offsetY) < 0.001) return;
        state.offsetY[index] = offsetY;
        state.elements.get(index).setInlineStyleProperty("transform",
                offsetY <= 0.001 ? "translateY(0px)" : String.format(Locale.ROOT, "translateY(%.3fpx)", offsetY));
    }

    /** Drops frame state when the hosting screen is removed or its document is replaced. */
    public static void stopDetailReveal(Document document) {
        clearShareState(document);
        if (detailReveal != null && (document == null || detailReveal.document == document)) detailReveal = null;
    }

    private static final SimpleDateFormat DATE = new SimpleDateFormat("MM-dd");

    private static String shortDate(long millis) {
        if (millis <= 0L) return "";
        try {
            return DATE.format(new Date(millis));
        } catch (RuntimeException e) {
            return "";
        }
    }

    private static String query = "";

    /** Called by the screen when the search box changes. */
    public static void setQuery(String value) {
        query = value == null ? "" : value;
    }

    public static String query() {
        return query;
    }

    /**
     * How a row click asks for a re-render.
     *
     * <p>A callback rather than the screen instance: this class is static and the
     * screen is not, and all the click needs is "draw the current state again".
     */
    private static Runnable repaint;

    public static void onRepaint(Runnable action) {
        repaint = action;
    }

    private static void requestRepaint() {
        Runnable action = repaint;
        if (action != null) action.run();
    }
}
