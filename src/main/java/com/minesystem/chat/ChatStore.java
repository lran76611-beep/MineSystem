package com.minesystem.chat;

import com.google.gson.*;
import com.mojang.logging.LogUtils;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import org.slf4j.Logger;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

/**
 * Conversation history, scoped to one world.
 *
 * <p>The JSONL file is the complete durable record. The model window and the display pages are
 * bounded projections of that record and are intentionally kept independent.
 */
@OnlyIn(Dist.CLIENT)
public final class ChatStore {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final Gson GSON = new Gson();

    public static final String TIER_PINNED = "pinned";
    public static final String TIER_NORMAL = "normal";
    public static final String TIER_TOOL = "tool";
    private static final String TIER_KEY = "_tier";

    /** The current model/context projection, never the display transcript. */
    private final List<JsonObject> messages = new ArrayList<>();
    /** Explicitly requested complete transcript; loaded lazily from disk. */
    private final List<JsonObject> transcript = new ArrayList<>();
    /** Display rows currently loaded by the page, newest page first load, older pages prepended. */
    private final List<JsonObject> displayMessages = new ArrayList<>();
    private final File logFile;
    private boolean transcriptLoaded;
    private long displayBeforeOffset;
    private boolean displayHasOlder;

    /** A bounded page of durable display history. The cursor is a UTF-8 byte offset. */
    public record DisplayPage(List<JsonObject> messages, long beforeOffset, boolean hasOlder) {
        public DisplayPage {
            List<JsonObject> copy = new ArrayList<>();
            if (messages != null) {
                for (JsonObject message : messages) {
                    if (message != null) copy.add(message.deepCopy());
                }
            }
            messages = List.copyOf(copy);
        }
    }

    private record RawLine(long start, String text) {
    }

    private record RawRecord(long start, JsonObject message) {
    }

    private record RawPage(List<RawRecord> records, long beforeOffset, boolean hasOlder) {
    }

    /** Display paging is deliberately independent from the model's context window. */
    public static final int DISPLAY_PAGE_SIZE = 40;
    /** Number of recent durable records restored into the model projection on world load. */
    private static final int MAX_REPLAY = 60;
    private final int maxReplay;

    private int readUpTo;
    private final Set<JsonObject> spokenRead = Collections.newSetFromMap(new IdentityHashMap<>());
    private boolean beingRead;

    public interface Listener {
        void onMessage(JsonObject message);
    }

    private final List<Listener> listeners = new java.util.concurrent.CopyOnWriteArrayList<>();

    public void addListener(Listener listener) {
        if (listener != null) listeners.add(listener);
    }

    public void removeListener(Listener listener) {
        if (listener != null) listeners.remove(listener);
    }

    public ChatStore(File logFile) {
        this(logFile, MAX_REPLAY);
    }

    /** Creates a durable store with a caller-chosen replay window (e.g. long-lived planning cache). */
    public ChatStore(File logFile, int maxReplay) {
        this.logFile = logFile;
        this.maxReplay = Math.max(1, maxReplay);
        File parent = logFile == null ? null : logFile.getParentFile();
        if (parent != null && !parent.exists()) parent.mkdirs();
        replayLog();
        if (logFile == null) transcriptLoaded = true;
        readUpTo = messages.size();
    }
    /** Creates a complete in-memory conversation with no durable log. */
    public static ChatStore memoryOnly() {
        return new ChatStore(null);
    }

    /** Restores only the bounded recent model window and bounded initial display page. */
    private void replayLog() {
        messages.clear();
        transcript.clear();
        displayMessages.clear();
        transcriptLoaded = false;
        if (logFile == null || !logFile.isFile()) {
            displayBeforeOffset = 0L;
            displayHasOlder = false;
            return;
        }

        // The model and display projections intentionally have different bounds. The model
        // needs enough adjacent records for provider tool-batch repair; the page only needs
        // the rows that fit the first screen. Neither scan expands to the full durable log.
        RawPage modelPage = readRawPage(0L, maxReplay);
        RawPage displayPage = readRawPage(0L, DISPLAY_PAGE_SIZE);
        displayBeforeOffset = displayPage.beforeOffset();
        displayHasOlder = displayPage.hasOlder();
        for (RawRecord record : displayPage.records()) {
            displayMessages.add(record.message().deepCopy());
        }
        for (RawRecord record : modelPage.records()) {
            messages.add(record.message().deepCopy());
        }
    }

    /** Reads the newest display page without changing the loaded display snapshot. */
    public synchronized DisplayPage latestDisplayPage() {
        return displayPage(0L, DISPLAY_PAGE_SIZE);
    }

    public synchronized DisplayPage displayPage() {
        return displayPage(0L, DISPLAY_PAGE_SIZE);
    }

    /** Reads the page immediately before {@code beforeOffset}; zero means the newest page. */
    public synchronized DisplayPage readDisplayPage(long beforeOffset) {
        return displayPage(beforeOffset, DISPLAY_PAGE_SIZE);
    }

    /** Reads a bounded page from disk. The page size never changes the model window. */
    public synchronized DisplayPage displayPage(long beforeOffset, int pageSize) {
        if (logFile == null) return new DisplayPage(displayMessages, 0L, false);
        RawPage page = readRawPage(beforeOffset, pageSize);
        List<JsonObject> result = new ArrayList<>();
        for (RawRecord record : page.records()) result.add(record.message());
        return new DisplayPage(result, page.beforeOffset(), page.hasOlder());
    }

    /** Loads an older page into the display snapshot and returns it for DOM insertion. */
    public synchronized DisplayPage loadOlderDisplayPage(long beforeOffset) {
        if (!displayHasOlder || beforeOffset <= 0L) {
            return new DisplayPage(List.of(), displayBeforeOffset, displayHasOlder);
        }
        RawPage page = readRawPage(beforeOffset, DISPLAY_PAGE_SIZE);
        if (!page.records().isEmpty()) {
            List<JsonObject> older = new ArrayList<>();
            for (RawRecord record : page.records()) older.add(record.message().deepCopy());
            displayMessages.addAll(0, older);
        }
        displayBeforeOffset = page.beforeOffset();
        displayHasOlder = page.hasOlder();
        return new DisplayPage(page.records().stream().map(RawRecord::message).toList(),
                page.beforeOffset(), page.hasOlder());
    }

    /** Messages currently loaded for the display, including only pages the player requested. */
    public synchronized List<JsonObject> displayHistory() {
        List<JsonObject> result = new ArrayList<>();
        for (JsonObject message : displayMessages) result.add(message.deepCopy());
        return result;
    }

    /** Current bounded display snapshot, including pages loaded before a DOM rebuild. */
    public synchronized DisplayPage loadedDisplayPage() {
        return new DisplayPage(displayMessages, displayBeforeOffset, displayHasOlder);
    }

    /** Starts a display session from the newest bounded page, discarding an older session snapshot. */
    public synchronized DisplayPage openLatestDisplayPage() {
        DisplayPage page = latestDisplayPage();
        displayMessages.clear();
        for (JsonObject message : page.messages()) displayMessages.add(message.deepCopy());
        displayBeforeOffset = page.beforeOffset();
        displayHasOlder = page.hasOlder();
        return loadedDisplayPage();
    }

    /** Loads the complete durable transcript only for explicit non-display callers and tests. */
    private void loadFullTranscript() {
        if (transcriptLoaded) return;
        transcript.clear();
        if (logFile != null && logFile.isFile()) {
            try (BufferedReader reader = Files.newBufferedReader(logFile.toPath(), StandardCharsets.UTF_8)) {
                String line;
                while ((line = reader.readLine()) != null) {
                    JsonObject message = parseLine(line);
                    if (message != null) transcript.add(message);
                }
            } catch (Exception e) {
                LOGGER.warn("[minesystem] full transcript unreadable ({}): {}", logFile, e.toString());
            }
        }
        transcriptLoaded = true;
    }

    /**
     * Reads one page by walking UTF-8 line boundaries from the end of the file.
     * Damaged rows are skipped individually, including a truncated final row.
     */
    private RawPage readRawPage(long beforeOffset, int requestedSize) {
        int size = Math.max(1, requestedSize);
        if (logFile == null || !logFile.isFile()) return new RawPage(List.of(), 0L, false);

        try (RandomAccessFile file = new RandomAccessFile(logFile, "r")) {
            long cursor = beforeOffset <= 0L ? file.length() : Math.min(beforeOffset, file.length());
            List<RawRecord> reverse = new ArrayList<>();
            while (cursor > 0L && reverse.size() < size) {
                RawLine line = previousLine(file, cursor);
                if (line == null) break;
                cursor = line.start();
                JsonObject message = parseLine(line.text());
                if (message != null) reverse.add(new RawRecord(line.start(), message));
            }

            // Do not begin a page with a tool result. Pull the preceding tool batch, including
            // its assistant call/card marker, across the boundary so TranscriptPlan can pair it.
            while (!reverse.isEmpty() && "tool".equals(roleOf(reverse.get(reverse.size() - 1).message()))
                    && cursor > 0L) {
                RawLine line = previousLine(file, cursor);
                if (line == null) break;
                cursor = line.start();
                JsonObject message = parseLine(line.text());
                if (message != null) reverse.add(new RawRecord(line.start(), message));
                if (message != null && !"tool".equals(roleOf(message))) break;
            }
            Collections.reverse(reverse);
            return new RawPage(reverse, cursor, cursor > 0L);
        } catch (Exception e) {
            LOGGER.warn("[minesystem] chat page unreadable ({}): {}", logFile, e.toString());
            return new RawPage(List.of(), 0L, false);
        }
    }

    private static RawLine previousLine(RandomAccessFile file, long end) throws IOException {
        long lineEnd = end;
        if (lineEnd > 0L) {
            file.seek(lineEnd - 1L);
            if (file.read() == '\n') lineEnd--;
        }
        long start = lineEnd;
        while (start > 0L) {
            file.seek(start - 1L);
            if (file.read() == '\n') break;
            start--;
        }
        long length = lineEnd - start;
        if (length > Integer.MAX_VALUE) throw new IOException("chat log line is too large");
        byte[] bytes = new byte[(int) length];
        file.seek(start);
        file.readFully(bytes);
        return new RawLine(start, new String(bytes, StandardCharsets.UTF_8));
    }

    private static JsonObject parseLine(String line) {
        if (line == null || line.trim().isEmpty()) return null;
        try {
            JsonObject object = JsonParser.parseString(line.trim()).getAsJsonObject();
            object.remove("ts");
            return object.has("role") ? object : null;
        } catch (Exception ignored) {
            return null;
        }
    }

    public synchronized List<JsonObject> history() {
        return new ArrayList<>(messages);
    }

    /** Full durable history, independent of display pagination and model-window trimming. */
    public synchronized List<JsonObject> transcriptHistory() {
        loadFullTranscript();
        List<JsonObject> result = new ArrayList<>();
        for (JsonObject message : transcript) result.add(message.deepCopy());
        return result;
    }

    public synchronized List<JsonObject> unread() {
        List<JsonObject> result = new ArrayList<>();
        for (int i = Math.max(0, Math.min(readUpTo, messages.size())); i < messages.size(); i++) {
            JsonObject message = messages.get(i);
            if (isSpokenReply(message) && !spokenRead.contains(message)) result.add(message);
        }
        return result;
    }

    public static boolean isSpokenReply(JsonObject message) {
        return "assistant".equals(roleOf(message)) && hasText(message);
    }

    public synchronized int unreadCount() {
        return unread().size();
    }

    public synchronized void markRead() {
        readUpTo = messages.size();
    }

    /** Identity receipts cannot accidentally acknowledge a later or identical reply. */
    public synchronized JsonObject latestSpokenReply() {
        for (int i = messages.size() - 1; i >= 0; i--) {
            if (isSpokenReply(messages.get(i))) return messages.get(i);
        }
        return null;
    }

    /**
     * Ties the lines of one turn: she may say several, each stored as its own reply, and reading
     * the turn (the HUD acknowledges its last line) reads all of them.
     */
    public static final String TURN_KEY = "_turn";

    public synchronized void markReplyRead(JsonObject receipt) {
        if (receipt == null) return;
        for (JsonObject message : messages) {
            if (message == receipt) {
                spokenRead.add(message);
                String turn = turnOf(message);
                if (turn != null) {
                    for (JsonObject other : messages) if (turn.equals(turnOf(other))) spokenRead.add(other);
                }
                return;
            }
        }
    }

    /** Marks up to {@code count} newest distinct spoken-reply turns read by identity. */
    public synchronized void markRecentSpokenRepliesRead(int count) {
        if (count <= 0) return;
        int remaining = count;
        java.util.HashSet<String> seenTurns = new java.util.HashSet<>();
        for (int i = messages.size() - 1; i >= 0 && remaining > 0; i--) {
            JsonObject message = messages.get(i);
            if (!isSpokenReply(message)) continue;
            String turn = turnOf(message);
            if (turn != null && !seenTurns.add(turn)) continue;
            markReplyRead(message);
            remaining--;
        }
    }

    /** The turn a stored reply belongs to, or null for a reply that is a turn by itself. */
    public static String turnOf(JsonObject message) {
        if (message == null || !message.has(TURN_KEY) || message.get(TURN_KEY).isJsonNull()) return null;
        try {
            return message.get(TURN_KEY).getAsString();
        } catch (RuntimeException e) {
            return null;
        }
    }

    public synchronized void setBeingRead(boolean value) {
        beingRead = value;
    }

    public synchronized boolean isBeingRead() {
        return beingRead;
    }

    private static String roleOf(JsonObject message) {
        if (message == null || !message.has("role") || message.get("role").isJsonNull()) return "";
        try {
            return message.get("role").getAsString();
        } catch (RuntimeException e) {
            return "";
        }
    }

    private static boolean hasText(JsonObject message) {
        if (message == null || !message.has("content") || message.get("content").isJsonNull()) return false;
        try {
            return !message.get("content").getAsString().isBlank();
        } catch (RuntimeException e) {
            return false;
        }
    }

    public synchronized void add(JsonObject msg) {
        add(msg, defaultTier(msg));
    }

    /** Stores a message with an explicit retention tier. */
    public synchronized void add(JsonObject msg, String tier) {
        if (msg == null) return;
        if (tier != null && !tier.isBlank()) msg.addProperty(TIER_KEY, tier);
        messages.add(msg);
        if (transcriptLoaded) transcript.add(msg.deepCopy());
        displayMessages.add(msg.deepCopy());

        for (Listener listener : listeners) {
            try {
                listener.onMessage(msg);
            } catch (Exception ignored) {
                // A misbehaving listener must not break message storage.
            }
        }
        if (logFile == null) return;

        try {
            JsonObject record = msg.deepCopy();
            record.addProperty("ts", System.currentTimeMillis());
            appendToLog(GSON.toJson(record) + "\n");
        } catch (Exception e) {
            LOGGER.warn("[minesystem] chat log append failed: {}", e.toString());
        }
    }

    public synchronized boolean pin(JsonObject msg) {
        if (msg == null) return false;
        msg.addProperty(TIER_KEY, TIER_PINNED);
        return true;
    }

    public synchronized List<JsonObject> pinned() {
        List<JsonObject> result = new ArrayList<>();
        for (JsonObject message : messages) {
            if (TIER_PINNED.equals(tierOf(message))) result.add(message);
        }
        return result;
    }

    /** Removes messages from the live model window; the durable and display records stay intact. */
    public synchronized void dropFromWindow(Collection<JsonObject> toDrop) {
        if (toDrop == null || toDrop.isEmpty()) return;
        Set<JsonObject> drop = Collections.newSetFromMap(new IdentityHashMap<>());
        drop.addAll(toDrop);
        int removedRead = 0;
        for (int i = 0; i < Math.min(readUpTo, messages.size()); i++) {
            if (drop.contains(messages.get(i))) removedRead++;
        }
        messages.removeIf(drop::contains);
        spokenRead.removeAll(drop);
        readUpTo = Math.max(0, readUpTo - removedRead);
    }

    public synchronized void clearWindow() {
        messages.clear();
        readUpTo = 0;
        spokenRead.clear();
    }

    /**
     * Replaces the whole stored history and rewrites the durable log to match.
     *
     * <p>For a conversation the store itself composes rather than grows - the planning window, which is tidied
     * at the end of every run - rewriting the file is the only honest way to keep the two in step: the log is
     * the record, and an edit that only reached memory would come back unchanged after a restart.
     */
    public synchronized void replaceHistory(List<JsonObject> replacement) {
        messages.clear();
        displayMessages.clear();
        transcript.clear();
        transcriptLoaded = false;
        spokenRead.clear();
        if (replacement != null) {
            for (JsonObject message : replacement) {
                if (message == null) continue;
                messages.add(message);
                displayMessages.add(message.deepCopy());
                if (transcriptLoaded) transcript.add(message.deepCopy());
            }
        }
        readUpTo = messages.size();
        if (logFile == null) { transcriptLoaded = true; return; }
        try {
            StringBuilder out = new StringBuilder();
            for (JsonObject message : messages) {
                JsonObject record = message.deepCopy();
                record.addProperty("ts", System.currentTimeMillis());
                out.append(GSON.toJson(record)).append('\n');
            }
            Files.write(logFile.toPath(), out.toString().getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            LOGGER.warn("[minesystem] chat log rewrite failed: {}", e.toString());
        }
    }

    private long historyEpoch;

    /** Lets asynchronous readers reject a result from before an explicit clear. */
    public synchronized long historyEpoch() {
        return historyEpoch;
    }

    /** Forgets the whole conversation, including the durable file. */
    public synchronized boolean clearAll() {
        historyEpoch++;
        messages.clear();
        readUpTo = 0;
        spokenRead.clear();
        transcript.clear();
        displayMessages.clear();
        transcriptLoaded = true;
        displayBeforeOffset = 0L;
        displayHasOlder = false;
        try {
            if (logFile == null || !logFile.exists()) return true;
            return Files.deleteIfExists(logFile.toPath());
        } catch (Exception e) {
            LOGGER.warn("[minesystem] cannot clear the chat log: {}", e.toString());
            return false;
        }
    }

    public static String tierOf(JsonObject message) {
        if (message == null || !message.has(TIER_KEY) || message.get(TIER_KEY).isJsonNull()) return TIER_NORMAL;
        return message.get(TIER_KEY).getAsString();
    }

    public static boolean isPinned(JsonObject message) {
        return TIER_PINNED.equals(tierOf(message));
    }

    public static JsonObject situationMsg(String situation) {
        JsonObject msg = new JsonObject();
        msg.addProperty("role", "user");
        msg.addProperty("content", situation);
        msg.addProperty("_kind", KIND_SITUATION);
        return msg;
    }

    public static final String KIND_SITUATION = "situation";

    /**
     * What an automatic planning run did. Kept in the transcript and shown there, never sent to the chat model
     * (not a chat role, see ContextManager.isChatTurn); every later planning run reads them back.
     */
    public static final String ROLE_PLANNING = "planning";

    public static JsonObject planningReceiptMsg(String label, String text) {
        JsonObject msg = new JsonObject();
        msg.addProperty("role", ROLE_PLANNING);
        msg.addProperty("content", text == null ? "" : text);
        msg.addProperty("_label", label == null ? "" : label);
        msg.addProperty("_at", System.currentTimeMillis());
        return msg;
    }

    public static boolean isPlanningReceipt(JsonObject message) {
        return ROLE_PLANNING.equals(roleOf(message));
    }

    public static boolean isSituation(JsonObject message) {
        if (message == null || !message.has("_kind") || message.get("_kind").isJsonNull()) return false;
        try {
            return KIND_SITUATION.equals(message.get("_kind").getAsString());
        } catch (RuntimeException e) {
            return false;
        }
    }

    public static String compactLegacySituation(String content) {
        if (content == null || content.isEmpty()) return content;
        String header = "# 到此刻为止的进展\n";
        int start = content.indexOf(header);
        if (start < 0) return content;
        int end = content.indexOf("\n# ", start + header.length());
        if (end < 0) end = content.length();
        if (end - start <= 2048) return content;
        return content.substring(0, start) + header
                + "旧版目标目录已省略；请通过 query_goals 查询当前已解锁目标。\n"
                + content.substring(end);
    }

    public static JsonObject forModel(JsonObject message) {
        if (message == null) return null;
        JsonObject copy = message.deepCopy();
        if (isSituation(message) && copy.has("content") && !copy.get("content").isJsonNull()) {
            copy.addProperty("content", compactLegacySituation(copy.get("content").getAsString()));
        } else if ("assistant".equals(roleOf(copy)) && copy.has("content") && copy.get("content").isJsonPrimitive()) {
            String content = copy.get("content").getAsString();
            if (PseudoToolCallText.containsToolMarkup(content)) {
                copy.addProperty("content", PseudoToolCallText.unwrapWithExpression(content));
            }
        }
        for (String key : copy.keySet().toArray(new String[0])) {
            if (key.startsWith("_")) copy.remove(key);
        }
        return copy;
    }

    private static String defaultTier(JsonObject msg) {
        String role = msg.has("role") && !msg.get("role").isJsonNull() ? msg.get("role").getAsString() : "";
        if ("tool".equals(role)) return TIER_TOOL;
        if ("system".equals(role)) return TIER_PINNED;
        return TIER_NORMAL;
    }

    public static File logFileFor(File worldDir) {
        return new File(worldDir, "chat.jsonl");
    }

    public File file() {
        return logFile;
    }

    private void appendToLog(String line) throws IOException {
        if (logFile == null) return;
        File parent = logFile.getParentFile();
        if (parent != null && !parent.isDirectory()) parent.mkdirs();
        try (OutputStream out = new FileOutputStream(logFile, true)) {
            out.write(line.getBytes(StandardCharsets.UTF_8));
            out.flush();
        }
    }
}
