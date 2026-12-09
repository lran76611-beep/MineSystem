package com.minesystem.knowledge;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.logging.LogUtils;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import org.slf4j.Logger;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
/**
 * The player's card library: one JSON file per card, newest first.
 *
 * <p>Stored apart from the conversation on purpose. A card is a reference the player
 * keeps — it stays useful long after the exchange that produced it has been trimmed
 * out of context, and keeping them separate is what lets the library be searched,
 * browsed and pruned without touching the chat history.
 *
 * <p>One file per card rather than a single index: deleting a card is then deleting a
 * file, and a corrupted card costs only itself.
 */
@OnlyIn(Dist.CLIENT)
public final class CardStore {

    private static final Logger LOGGER = LogUtils.getLogger();

    private static final String READ_WATERMARK_FILE = ".read-watermark";
    private static File directory;
    /**
     * Everything that changed at or before this time counts as read. It is the old library-wide
     * watermark, kept so a library from before per-card reading upgrades with nothing marked new.
     */
    private static long readThrough;
    /** Per card: when the player last read it. A later change makes the card unread again. */

    @FunctionalInterface
    interface AtomicWriter {
        void write(Path target, String content) throws IOException;
    }

    private static final AtomicWriter DEFAULT_WRITER = CardStore::atomicWrite;
    private static AtomicWriter writer = DEFAULT_WRITER;

    static synchronized void setWriterForTests(AtomicWriter replacement) {
        writer = replacement == null ? DEFAULT_WRITER : replacement;
    }

    private static void atomicWrite(Path target, String content) throws IOException {
        Path parent = target.getParent();
        Path temporary = Files.createTempFile(parent, ".card-write-", ".tmp");
        try {
            Files.writeString(temporary, content, StandardCharsets.UTF_8);
            try {
                Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (java.nio.file.AtomicMoveNotSupportedException unsupported) {
                Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private static long after(long value) {
        return value == Long.MAX_VALUE ? Long.MAX_VALUE : value + 1L;
    }
    private static final Map<String, Long> readAt = new LinkedHashMap<>();
    private static final Map<String, Long> mentionedAt = new LinkedHashMap<>();
    private static boolean readWatermarkLoaded;
    private static volatile long mutationVersion;

    /** Monotonic counter incremented when cards are saved, mentioned, or deleted. */
    public static long revision() {
        return mutationVersion;
    }

    /** A card's state for the player: never read, changed since it was read, recently mentioned, or read. */
    public enum ReadState { READ, NEW, UPDATED, MENTIONED }

    /** A card became unread, was read, or was deleted ({@code state} null). */
    public record Change(String cardId, ReadState state) { }

    private static final List<java.util.function.Consumer<Change>> LISTENERS =
            new java.util.concurrent.CopyOnWriteArrayList<>();

    /**
     * Listens for read-state changes. Called on whichever thread changed the library (a card can be
     * made on the agent thread), inside this class's lock, so a listener must only record the change.
     */
    public static void addListener(java.util.function.Consumer<Change> listener) {
        if (listener != null && !LISTENERS.contains(listener)) LISTENERS.add(listener);
    }

    public static void removeListener(java.util.function.Consumer<Change> listener) {
        LISTENERS.remove(listener);
    }

    private static void fire(String cardId, ReadState state) {
        Change change = new Change(cardId, state);
        for (java.util.function.Consumer<Change> listener : LISTENERS) {
            try {
                listener.accept(change);
            } catch (RuntimeException failure) {
                LOGGER.warn("[minesystem] card listener failed: {}", failure.toString());
            }
        }
    }

    /**
     * The read rule, free of storage so it can be checked directly.
     *
     * @param readThrough the library-wide watermark
     * @param cardReadAt when this card was last read, or null if never on its own
     */
    public static ReadState stateOf(KnowledgeCard card, long readThrough, Long cardReadAt) {
        return stateOf(card, readThrough, cardReadAt, null);
    }

    /**
     * The read rule including companion mentions, free of storage so it can be checked directly.
     *
     * <p>A card that is already {@link ReadState#NEW} or {@link ReadState#UPDATED} keeps that
     * stronger state; a previously read card mentioned after it was last read becomes
     * {@link ReadState#MENTIONED}.
     */
    public static ReadState stateOf(KnowledgeCard card, long readThrough, Long cardReadAt, Long cardMentionedAt) {
        if (card == null) return ReadState.READ;
        long changed = Math.max(card.createdAt, card.updatedAt);
        ReadState base;
        if (cardReadAt != null) {
            base = changed > cardReadAt ? ReadState.UPDATED : ReadState.READ;
        } else if (card.createdAt > readThrough) {
            base = ReadState.NEW;
        } else {
            base = card.updatedAt > readThrough ? ReadState.UPDATED : ReadState.READ;
        }
        if (base != ReadState.READ) return base;
        if (cardMentionedAt != null) {
            long seenFloor = Math.max(readThrough, cardReadAt == null ? 0L : cardReadAt);
            if (cardMentionedAt > seenFloor) return ReadState.MENTIONED;
        }
        return ReadState.READ;
    }

    private CardStore() {
    }

    /**
     * Records that a card was handed to the player.
     *
     * <p>Nothing needs to consume this. The transcript is built from the chat history, and
     * each card already writes a reference there ({@link #recordReference}), so the plan
     * finds it without a side channel. The queue that used to sit here was drained only
     * when the page happened to finalise a reply — a reply addressed from the chat box
     * never did — so it grew without bound; noting the fact in the log is enough.
     */
    public static void post(String cardId) {
        if (cardId == null || cardId.isBlank()) return;
        LOGGER.debug("[minesystem] card posted to the transcript: {}", cardId);
    }

    /**
     * Records a card reference in the conversation log.
     *
     * <p>The transcript keeps the pointer, not the card — the library owns the text.
     * The role is {@code "card"}, which is deliberately not a chat role: it marks the
     * entry as transcript furniture so {@code ContextManager} drops it before the
     * payload reaches a provider. It must be filtered, not merely assumed to be ignored
     * — a chat API rejects an unknown role outright, and since the message stays in the
     * history, one such entry fails every later request too.
     *
     * <p>It is filed under the tool tier so context pressure drops it early, and the id
     * rides in an underscore-prefixed field that {@code ChatStore.forModel} strips.
     */
    public static void recordReference(com.minesystem.chat.ChatStore store, String cardId) {
        if (store == null || cardId == null || cardId.isBlank()) return;
        JsonObject marker = new JsonObject();
        marker.addProperty("role", "card");
        marker.addProperty("_card", cardId);
        store.add(marker, com.minesystem.chat.ChatStore.TIER_TOOL);
    }

    /** Points the store at a directory. Called once when the config dir is known. */
    public static synchronized void init(File dir) {
        directory = dir;
        readThrough = 0L;
        readAt.clear();
        mentionedAt.clear();
        readWatermarkLoaded = false;
        if (dir != null && !dir.exists() && !dir.mkdirs()) {
            LOGGER.warn("[minesystem] cannot create the card directory {}", dir);
        }
        ensureReadWatermark();
    }

    private static File dir() {
        if (directory == null) {
            try {
                directory = net.minecraftforge.fml.loading.FMLPaths.CONFIGDIR.get()
                        .resolve("minesystem/cards").toFile();
                if (!directory.exists()) directory.mkdirs();
            } catch (Throwable t) {
                LOGGER.warn("[minesystem] cannot resolve the card directory: {}", t.toString());
                return null;
            }
        }
        return directory;
    }

    /**
     * Saves a card, replacing any card with the same id. Returns the stored card.
     *
     * <p>A new id is a new card. Saving over an existing id keeps its creation time; when the content
     * actually differs the card is stamped {@code updatedAt}, which makes it unread again if the player
     * had read it. Re-saving identical content changes nothing and announces nothing.
     */
    public static synchronized KnowledgeCard save(KnowledgeCard card) {
        File folder = dir();
        if (folder == null || card == null || card.id == null || card.id.isBlank()) return null;
        ensureReadWatermark();
        KnowledgeCard existing = get(card.id);
        KnowledgeCard stored = KnowledgeCard.fromJson(card.toJson());
        if (stored == null) return existing;
        if (existing == null) {
            stored.createdAt = Math.max(stored.createdAt == 0L ? System.currentTimeMillis() : stored.createdAt,
                    after(readThrough));
            stored.updatedAt = 0L;
        } else {
            stored.createdAt = existing.createdAt;
            if (sameContent(existing, stored)) {
                copyTimestamps(existing, card);
                return card;
            }
            long floor = Math.max(Math.max(existing.createdAt, existing.updatedAt),
                    Math.max(Math.max(readThrough, readAt.getOrDefault(card.id, 0L)),
                            mentionedAt.getOrDefault(card.id, 0L)));
            stored.updatedAt = Math.max(System.currentTimeMillis(), after(floor));
        }
        try {
            writer.write(cardFile(stored.id).toPath(), stored.toJson());
        } catch (Exception failure) {
            LOGGER.warn("[minesystem] cannot save card {}: {}", card.id, failure.toString());
            return existing;
        }
        copyTimestamps(stored, card);
        mutationVersion++;
        ReadState state = stateOf(stored, readThrough, readAt.get(stored.id), mentionedAt.get(stored.id));
        if (state != ReadState.READ) fire(stored.id, state);
        return card;
    }

    private static void copyTimestamps(KnowledgeCard source, KnowledgeCard target) {
        target.createdAt = source.createdAt;
        target.updatedAt = source.updatedAt;
    }

    /** Same card apart from its timestamps. */
    static boolean sameContent(KnowledgeCard a, KnowledgeCard b) {
        KnowledgeCard left = KnowledgeCard.fromJson(a.toJson()), right = KnowledgeCard.fromJson(b.toJson());
        if (left == null || right == null) return false;
        left.createdAt = right.createdAt = 0L;
        left.updatedAt = right.updatedAt = 0L;
        return left.toJson().equals(right.toJson());
    }

    public enum ReceiveResult { SAVED, ALREADY_SAVED, FAILED }

    /** Explicit receipt only. Never overwrite, and never report a failed write as saved. */
    public static synchronized ReceiveResult receiveShared(String json) {
        try {
            KnowledgeCard card = CardShareContent.decode(json);
            CardTags.normalize(card);
            String canonical = CardShareContent.encode(card);
            card.id = CardShareContent.localId(canonical);
            File folder = dir();
            if (folder == null) return ReceiveResult.FAILED;
            Path target = cardFile(card.id).toPath();
            if (Files.exists(target)) return existingShared(card.id, canonical);
            ensureReadWatermark();
            card.createdAt = Math.max(System.currentTimeMillis(), after(readThrough));
            writer.write(target, card.toJson());
            fire(card.id, ReadState.NEW);
            return ReceiveResult.SAVED;
        } catch (Exception failure) {
            LOGGER.warn("[minesystem] cannot receive a shared card: {}", failure.getClass().getSimpleName());
            return ReceiveResult.FAILED;
        }
    }

    private static ReceiveResult existingShared(String id, String canonical) {
        KnowledgeCard existing = get(id);
        return existing != null && CardShareContent.encode(existing).equals(canonical)
                ? ReceiveResult.ALREADY_SAVED : ReceiveResult.FAILED;
    }

    /** One card by id, or null. */
    public static synchronized KnowledgeCard get(String id) {
        if (id == null || id.isBlank()) return null;
        File file = cardFile(id);
        if (!file.isFile()) return null;
        try {
            return KnowledgeCard.fromJson(Files.readString(file.toPath(), StandardCharsets.UTF_8));
        } catch (Exception e) {
            LOGGER.warn("[minesystem] cannot read card {}: {}", id, e.toString());
            return null;
        }
    }

    /** Deletes a card. Returns true when a file was removed. */
    public static synchronized boolean delete(String id) {
        if (id == null || id.isBlank()) return false;
        try {
            boolean removed = Files.deleteIfExists(cardFile(id).toPath());
            if (removed) {
                ensureReadWatermark();
                boolean watermarkChanged = readAt.remove(id) != null;
                if (mentionedAt.remove(id) != null) watermarkChanged = true;
                if (watermarkChanged) saveReadWatermark();
                mutationVersion++;
                fire(id, null);
            }
            return removed;
        } catch (Exception e) {
            LOGGER.warn("[minesystem] cannot delete card {}: {}", id, e.toString());
            return false;
        }
    }

    /** Every card, newest first. */
    public static synchronized List<KnowledgeCard> all() {
        List<KnowledgeCard> cards = new ArrayList<>();
        File folder = dir();
        if (folder == null) return cards;
        File[] files = folder.listFiles((d, name) -> name.toLowerCase().endsWith(".json"));
        if (files == null) return cards;

        for (File file : files) {
            try {
                KnowledgeCard card = KnowledgeCard.fromJson(
                        Files.readString(file.toPath(), StandardCharsets.UTF_8));
                if (card != null) cards.add(card);
            } catch (Exception e) {
                // One unreadable card must not empty the library.
                LOGGER.warn("[minesystem] skipping card file {}: {}", file.getName(), e.toString());
            }
        }
        cards.sort(Comparator.comparingLong((KnowledgeCard c) -> c.createdAt).reversed());
        return cards;
    }

    /** Reads only an already-bound library, without lazy initialization or read-marker changes. */
    public static synchronized List<KnowledgeCard> referenceSnapshot() {
        File folder = directory;
        if (folder == null) throw new IllegalStateException("Card reference catalogue is not bound");
        if (!folder.exists()) return List.of();
        File[] files = folder.listFiles((d, name) -> name.toLowerCase(java.util.Locale.ROOT).endsWith(".json"));
        if (files == null) throw new IllegalStateException("Card reference catalogue is unavailable");
        List<KnowledgeCard> cards = new ArrayList<>();
        for (File file : files) {
            try {
                KnowledgeCard card = KnowledgeCard.fromJson(Files.readString(file.toPath(), StandardCharsets.UTF_8));
                if (card != null && card.id != null && !card.id.isBlank()) cards.add(card);
            } catch (Exception malformed) { /* A damaged card is unavailable, never repaired on read. */ }
        }
        cards.sort(Comparator.comparingLong((KnowledgeCard card) -> card.createdAt).reversed());
        return List.copyOf(cards);
    }

    /** Number of cards needing player attention (new, updated, or recently mentioned). */
    public static synchronized int unreadCount() {
        return unreadCards().size();
    }

    /** Number of cards currently in the {@link ReadState#MENTIONED} state. */
    public static synchronized int mentionedCount() {
        ensureReadWatermark();
        int count = 0;
        for (KnowledgeCard card : all()) {
            if (stateOf(card, readThrough, readAt.get(card.id), mentionedAt.get(card.id)) == ReadState.MENTIONED) {
                count++;
            }
        }
        return count;
    }

    /** Latest player-facing activity timestamp for a card (created, updated, or last mentioned). */
    public static synchronized long activityAt(KnowledgeCard card) {
        if (card == null) return 0L;
        ensureReadWatermark();
        long base = Math.max(card.createdAt, card.updatedAt);
        Long mentioned = card.id == null ? null : mentionedAt.get(card.id);
        return mentioned == null ? base : Math.max(base, mentioned);
    }

    /** One card's state, READ for an unknown id. */
    public static synchronized ReadState readState(String id) {
        KnowledgeCard card = get(id);
        if (card == null) return ReadState.READ;
        ensureReadWatermark();
        return stateOf(card, readThrough, readAt.get(id), mentionedAt.get(id));
    }

    public static synchronized ReadState readState(KnowledgeCard card) {
        if (card == null || card.id == null) return ReadState.READ;
        ensureReadWatermark();
        return stateOf(card, readThrough, readAt.get(card.id), mentionedAt.get(card.id));
    }

    /** Unread or recently mentioned cards, most recently active first. */
    public static synchronized List<KnowledgeCard> unreadCards() {
        ensureReadWatermark();
        List<KnowledgeCard> unread = new ArrayList<>();
        for (KnowledgeCard card : all()) {
            if (stateOf(card, readThrough, readAt.get(card.id), mentionedAt.get(card.id)) != ReadState.READ) {
                unread.add(card);
            }
        }
        unread.sort(Comparator.comparingLong(CardStore::activityAt).reversed());
        return unread;
    }

    /**
     * Marks an existing card as recently mentioned by the companion. A previously read card enters
     * {@link ReadState#MENTIONED}; an already {@link ReadState#NEW} or {@link ReadState#UPDATED}
     * card keeps its stronger state while rising to the top by activity time.
     *
     * @return true when the card exists and the marker write succeeded
     */
    public static synchronized boolean markMentioned(String id) {
        if (id == null || id.isBlank()) return false;
        String cleanId = id.strip();
        KnowledgeCard card = get(cleanId);
        if (card == null) return false;
        ensureReadWatermark();
        Long previous = mentionedAt.get(cleanId);
        long floor = Math.max(Math.max(card.createdAt, card.updatedAt),
                Math.max(Math.max(readThrough, readAt.getOrDefault(cleanId, 0L)),
                        previous == null ? 0L : previous));
        long stamped = Math.max(System.currentTimeMillis(), after(floor));
        mentionedAt.put(cleanId, stamped);
        if (!saveReadWatermark()) {
            if (previous == null) mentionedAt.remove(cleanId); else mentionedAt.put(cleanId, previous);
            return false;
        }
        mutationVersion++;
        ReadState state = stateOf(card, readThrough, readAt.get(cleanId), mentionedAt.get(cleanId));
        fire(cleanId, state);
        return true;
    }

    /** Marks one card read. Returns true when it had been unread/mentioned and the marker was durable. */
    public static synchronized boolean markRead(String id) {
        KnowledgeCard card = get(id);
        if (card == null) return false;
        ensureReadWatermark();
        boolean wasUnread = stateOf(card, readThrough, readAt.get(id), mentionedAt.get(id)) != ReadState.READ;
        Long previousRead = readAt.get(id);
        Long previousMentioned = mentionedAt.get(id);
        long activity = activityAt(card);
        readAt.put(id, Math.max(System.currentTimeMillis(), activity));
        mentionedAt.remove(id);
        if (!saveReadWatermark()) {
            if (previousRead == null) readAt.remove(id); else readAt.put(id, previousRead);
            if (previousMentioned != null) mentionedAt.put(id, previousMentioned);
            return false;
        }
        if (wasUnread) {
            mutationVersion++;
            fire(id, ReadState.READ);
        }
        return wasUnread;
    }

    /** Marks every card currently in the library as read. */
    public static synchronized void markAllRead() {
        ensureReadWatermark();
        List<KnowledgeCard> unread = unreadCards();
        long previousThrough = readThrough;
        Map<String, Long> previousAt = new LinkedHashMap<>(readAt);
        Map<String, Long> previousMentioned = new LinkedHashMap<>(mentionedAt);
        readThrough = Math.max(readThrough, Math.max(System.currentTimeMillis(), newestActivity()));
        readAt.clear();
        mentionedAt.clear();
        if (!saveReadWatermark()) {
            readThrough = previousThrough;
            readAt.putAll(previousAt);
            mentionedAt.putAll(previousMentioned);
            return;
        }
        if (!unread.isEmpty()) mutationVersion++;
        for (KnowledgeCard card : unread) fire(card.id, ReadState.READ);
    }

    /** Compatibility for callers that explicitly acknowledge the whole library. */
    @Deprecated
    public static synchronized void markRead() {
        markAllRead();
    }

    /**
     * Cards whose title, summary or body mentions the query, case-insensitively.
     * Empty query returns everything, so the library UI can share this with its search
     * box.
     */
    public static synchronized List<KnowledgeCard> search(String query) {
        return search(query, List.of());
    }

    /** Selected tags are intersected with each other and with the text query. */
    public static synchronized List<KnowledgeCard> search(String query, java.util.Collection<String> tags) {
        String needle = query == null ? "" : query.strip().toLowerCase(java.util.Locale.ROOT);
        List<KnowledgeCard> candidates = new ArrayList<>();
        for (KnowledgeCard card : all()) {
            if (CardTags.matches(card, tags)) candidates.add(card);
        }
        if (needle.isEmpty()) return candidates;

        List<String> terms = tokenizeQuery(needle);
        if (terms.size() <= 1) {
            List<KnowledgeCard> matches = new ArrayList<>();
            for (KnowledgeCard card : candidates) {
                if (haystack(card).contains(needle)) matches.add(card);
            }
            return matches;
        }

        // Multi-term queries (e.g. "安山合金 机壳 机械动力"): prefer cards matching all terms first;
        // if none matches every term, fall back to partial-term coverage ranked by field relevance.
        record Scored(KnowledgeCard card, int matchedTerms, int score, int order) {}
        List<Scored> allTermHits = new ArrayList<>();
        List<Scored> partialHits = new ArrayList<>();
        int minPartialTerms = terms.size() >= 3 ? 2 : 1;
        for (int i = 0; i < candidates.size(); i++) {
            KnowledgeCard card = candidates.get(i);
            String title = lower(card.title);
            String summary = lower(card.summary);
            CardTags.normalize(card);
            String joinedTags = String.join("\n", card.tags).toLowerCase(java.util.Locale.ROOT);
            String body = bodyText(card);
            String full = title + "\n" + summary + "\n" + joinedTags + "\n" + body;

            int matched = 0;
            int score = full.contains(needle) ? (title.contains(needle) ? 120 : 80) : 0;
            for (String term : terms) {
                int termScore = 0;
                if (title.contains(term)) termScore += 30;
                if (joinedTags.contains(term)) termScore += 20;
                if (summary.contains(term)) termScore += 15;
                if (body.contains(term)) termScore += 8;
                if (termScore > 0) {
                    matched++;
                    score += termScore;
                }
            }
            if (matched == terms.size()) {
                allTermHits.add(new Scored(card, matched, score, i));
            } else if (matched >= minPartialTerms) {
                partialHits.add(new Scored(card, matched, score, i));
            }
        }
        List<Scored> chosen = !allTermHits.isEmpty() ? allTermHits : partialHits;
        chosen.sort((a, b) -> {
            int cmp = Integer.compare(b.matchedTerms(), a.matchedTerms());
            if (cmp != 0) return cmp;
            cmp = Integer.compare(b.score(), a.score());
            if (cmp != 0) return cmp;
            return Integer.compare(a.order(), b.order());
        });
        List<KnowledgeCard> out = new ArrayList<>(chosen.size());
        for (Scored hit : chosen) out.add(hit.card());
        return out;
    }

    private static List<String> tokenizeQuery(String needle) {
        if (needle == null || needle.isBlank()) return List.of();
        String[] raw = needle.split("[\\s,，、/|;；+]+");
        java.util.LinkedHashSet<String> unique = new java.util.LinkedHashSet<>();
        for (String part : raw) {
            String t = part == null ? "" : part.strip();
            if (!t.isEmpty()) unique.add(t);
        }
        return new ArrayList<>(unique);
    }

    private static String lower(String text) {
        return text == null ? "" : text.toLowerCase(java.util.Locale.ROOT);
    }

    private static String bodyText(KnowledgeCard card) {
        StringBuilder sb = new StringBuilder();
        if (card.sections != null) {
            for (KnowledgeCard.Section section : card.sections) {
                if (section == null) continue;
                if (section.heading != null) sb.append(section.heading).append('\n');
                if (section.text != null) sb.append(section.text).append('\n');
                if (section.items != null) {
                    for (String item : section.items) {
                        if (item != null) sb.append(item).append('\n');
                    }
                }
            }
        }
        return sb.toString().toLowerCase(java.util.Locale.ROOT);
    }

    private static String haystack(KnowledgeCard card) {
        StringBuilder sb = new StringBuilder();
        sb.append(card.title).append('\n').append(card.summary).append('\n');
        CardTags.normalize(card);
        sb.append(String.join("\n", card.tags)).append('\n');
        sb.append(bodyText(card));
        return sb.toString().toLowerCase(java.util.Locale.ROOT);
    }

    /** Compact id -> title map, for the tool that lets the model re-post a card. */
    public static synchronized Map<String, String> index() {
        Map<String, String> index = new LinkedHashMap<>();
        for (KnowledgeCard card : all()) index.put(card.id, card.title);
        return index;
    }

    private static void ensureReadWatermark() {
        if (readWatermarkLoaded) return;
        File marker = readMarker();
        boolean malformed = false;
        if (marker != null && marker.isFile()) {
            try {
                JsonObject root = JsonParser.parseString(Files.readString(marker.toPath(), StandardCharsets.UTF_8)).getAsJsonObject();
                readThrough = root.has("readThrough") ? root.get("readThrough").getAsLong() : 0L;
                readAt.clear();
                if (root.has("read") && root.get("read").isJsonObject()) {
                    for (Map.Entry<String, com.google.gson.JsonElement> entry : root.getAsJsonObject("read").entrySet()) {
                        try { readAt.put(entry.getKey(), entry.getValue().getAsLong()); }
                        catch (RuntimeException skipped) { /* one invalid entry costs only itself */ }
                    }
                }
                mentionedAt.clear();
                if (root.has("mentioned") && root.get("mentioned").isJsonObject()) {
                    for (Map.Entry<String, com.google.gson.JsonElement> entry : root.getAsJsonObject("mentioned").entrySet()) {
                        try { mentionedAt.put(entry.getKey(), entry.getValue().getAsLong()); }
                        catch (RuntimeException skipped) { /* one invalid entry costs only itself */ }
                    }
                }
                readWatermarkLoaded = true;
                return;
            } catch (Exception damaged) {
                malformed = true;
            }
        }
        // Existing cards are treated as read on upgrade. A damaged marker is left untouched
        // until an explicit read-state change can replace it atomically.
        readThrough = newestChange();
        readAt.clear();
        mentionedAt.clear();
        readWatermarkLoaded = true;
        if (!malformed && marker != null && !saveReadWatermark()) {
            LOGGER.warn("[minesystem] cannot initialize card read watermark");
        }
    }

    private static long newestChange() {
        long newest = 0L;
        for (KnowledgeCard card : all()) newest = Math.max(newest, Math.max(card.createdAt, card.updatedAt));
        return newest;
    }

    private static long newestActivity() {
        long newest = newestChange();
        for (Long at : mentionedAt.values()) {
            if (at != null) newest = Math.max(newest, at);
        }
        return newest;
    }

    private static File readMarker() {
        File folder = dir();
        if (folder == null) return null;
        File parent = folder.getParentFile();
        return parent == null ? new File(folder, READ_WATERMARK_FILE)
                : new File(parent, folder.getName() + READ_WATERMARK_FILE);
    }

    private static boolean saveReadWatermark() {
        File marker = readMarker();
        if (marker == null) return false;
        try {
            JsonObject root = new JsonObject();
            root.addProperty("readThrough", readThrough);
            JsonObject read = new JsonObject();
            for (Map.Entry<String, Long> entry : readAt.entrySet()) read.addProperty(entry.getKey(), entry.getValue());
            root.add("read", read);
            if (!mentionedAt.isEmpty()) {
                JsonObject mentioned = new JsonObject();
                for (Map.Entry<String, Long> entry : mentionedAt.entrySet()) {
                    mentioned.addProperty(entry.getKey(), entry.getValue());
                }
                root.add("mentioned", mentioned);
            }
            writer.write(marker.toPath(), root.toString());
            return true;
        } catch (Exception e) {
            LOGGER.warn("[minesystem] cannot save card read watermark: {}", e.toString());
            return false;
        }
    }

    private static File cardFile(String id) {
        // The id is generated by this mod, but it is used as a filename, so anything
        // outside a safe set is folded to an underscore rather than trusted.
        String safe = id.replaceAll("[^A-Za-z0-9._-]", "_");
        return new File(dir(), safe + ".json");
    }
}
