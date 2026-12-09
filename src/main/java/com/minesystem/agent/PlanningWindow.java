package com.minesystem.agent;

import com.minesystem.chat.ChatStore;
import com.minesystem.chat.ContextManager;
import com.minesystem.llm.LlmClient;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.logging.LogUtils;
import org.slf4j.Logger;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The one long-lived planning conversation (0.15.167).
 *
 * <p>Until 0.15.166 every automatic planning run made its own throwaway transcript: the request was a brief
 * that was never stored, the tool traffic lived in memory and vanished with the run, and the next run started
 * from nothing but the code-written brief. Two costs. The planner could not see what the previous run had
 * already looked up, so it looked it up again; and because the brief was re-sent as a request-only line, the
 * prefix the provider had cached for the previous round ended in front of it.
 *
 * <p>Now each save slot has one window - {@code planning-chat.jsonl}, beside {@code chat.jsonl} - holding every
 * planning run's brief, tool traffic and handoff, oldest first. A run appends its brief and goes on appending
 * its rounds, so round two of a run extends round one byte for byte, and the next run starts with everything
 * the last one left. The window is not her chat: the main conversation and the planning receipt are unchanged.
 *
 * <p>What keeps it affordable is the tidy at the end of every run ({@link #tidy}): the brief of a finished run
 * survives as its first 600 characters marked stale, the run's reads survive as their first 300, and what the
 * run decided (pack_route, goal_guidance, create_quest, track_quest, make_card, show_card) survives verbatim,
 * together with every assistant message and its tool-call arguments. Nothing is removed, so a tool result still
 * answers its call; only the text of the long lookups is cut.
 *
 * <p>The window belongs to one saved route: it records the route's revision and fingerprint and the goal set it
 * was written under, in {@code planning-chat.meta.json}. A route rewritten or another goal set selected means the
 * window describes a pack that is no longer the one being played, so the next run clears it.
 */
public final class PlanningWindow {

    private static final Logger LOGGER = LogUtils.getLogger();

    /** The file the window lives in, beside the slot's chat log. */
    public static final String FILE_NAME = "planning-chat.jsonl";
    /** The sidecar saying which saved route the window describes. */
    public static final String META_NAME = "planning-chat.meta.json";

    /** Marks the user line that is a planning brief, so the tidy can find it. */
    public static final String KIND_BRIEF = "_planningBrief";
    /** Marks a user line that says the run above was interrupted by the user's message. */
    public static final String KIND_NOTE = "_planningNote";

    /** How much of a finished run's brief survives, in code points. */
    static final int BRIEF_KEEP = 600;
    /** How much of a finished run's ordinary lookup result survives, in code points. */
    static final int RESULT_KEEP = 300;

    public static final String BRIEF_STALE = "…（旧简报，已过时，已截短）";
    public static final String RESULT_CUT = "…（已截短）";

    /**
     * Results kept verbatim: what the run decided and did. A later run must read the plan it saves over, the
     * task it published and the card it wrote exactly as the receipt said them, or it repeats them.
     */
    static final Set<String> KEPT_TOOLS = Set.of(
            "pack_route", "goal_guidance", "create_quest", "track_quest", "make_card", "show_card");

    private PlanningWindow() {
    }

    /**
     * What the window describes: the goal set, and the saved route's revision and fingerprint. Two identities
     * that differ mean the window was written for another pack state.
     */
    public record Identity(String goalSetId, String revision, String fingerprint) {
        public Identity {
            goalSetId = goalSetId == null ? "" : goalSetId;
            revision = revision == null ? "" : revision;
            fingerprint = fingerprint == null ? "" : fingerprint;
        }
    }

    /** The window's file in a slot directory. */
    public static File fileFor(File slotDir) {
        return new File(slotDir, FILE_NAME);
    }

    /** The sidecar that belongs to a window file. */
    public static File metaFileFor(File windowFile) {
        File parent = windowFile == null ? null : windowFile.getParentFile();
        return parent == null ? new File(META_NAME) : new File(parent, META_NAME);
    }

    /** The brief this run is written under, stored as a user line (the planner's turn, in its own window). */
    public static JsonObject briefMsg(String brief) {
        JsonObject message = LlmClient.userMsg(brief == null ? "" : brief);
        message.addProperty(KIND_BRIEF, true);
        return message;
    }

    /** A user line saying the run above was interrupted: never a second brief. */
    public static JsonObject noteMsg(String note) {
        JsonObject message = LlmClient.userMsg(note == null ? "" : note.strip());
        message.addProperty(KIND_NOTE, true);
        return message;
    }

    public static boolean isBrief(JsonObject message) {
        return message != null && message.has(KIND_BRIEF) && flag(message.get(KIND_BRIEF));
    }

    /** The index of the newest stored brief, or -1 when the window holds none. */
    public static int lastBriefIndex(List<JsonObject> history) {
        if (history == null) return -1;
        for (int i = history.size() - 1; i >= 0; i--) {
            if (isBrief(history.get(i))) return i;
        }
        return -1;
    }

    /**
     * True when this window may be kept for {@code identity}: either nothing is recorded yet, or what is
     * recorded is this same goal set and this same saved route. {@code null} means unknown (no world, no
     * readable route) and never clears a window.
     */
    public static boolean matches(File windowFile, Identity identity) {
        if (identity == null || windowFile == null) return true;
        File meta = metaFileFor(windowFile);
        if (!meta.isFile()) return true;
        try {
            JsonObject root = JsonParser.parseString(Files.readString(meta.toPath(), StandardCharsets.UTF_8))
                    .getAsJsonObject();
            return identity.equals(new Identity(text(root, "goalSetId"), text(root, "revision"),
                    text(root, "fingerprint")));
        } catch (Exception unreadable) {
            // A sidecar that cannot be read proves nothing; keeping the window costs at most a stale prefix.
            LOGGER.warn("[minesystem] planning window meta unreadable: {}", unreadable.toString());
            return true;
        }
    }

    /** Records which saved route the window now describes. Best effort: a failed write only loses the check. */
    public static void writeMeta(File windowFile, Identity identity) {
        if (windowFile == null || identity == null) return;
        try {
            JsonObject root = new JsonObject();
            root.addProperty("goalSetId", identity.goalSetId());
            root.addProperty("revision", identity.revision());
            root.addProperty("fingerprint", identity.fingerprint());
            File meta = metaFileFor(windowFile);
            if (meta.getParentFile() != null && !meta.getParentFile().isDirectory()) meta.getParentFile().mkdirs();
            Files.write(meta.toPath(), root.toString().getBytes(StandardCharsets.UTF_8));
        } catch (Exception failed) {
            LOGGER.warn("[minesystem] planning window meta not written: {}", failed.toString());
        }
    }

    /**
     * The window after a run finished: this run's messages, from {@code from} on, shortened by the rules above,
     * and the run's handoff as an assistant line when the turn did not already store it.
     *
     * <p>Messages before {@code from} are already tidied by their own runs and are copied unchanged. Nothing is
     * dropped, so every tool result still answers the call above it ({@link ContextManager#sendable}).
     */
    public static List<JsonObject> tidy(List<JsonObject> history, int from, String handoff) {
        List<JsonObject> out = new ArrayList<>();
        if (history == null) return out;
        int start = Math.max(0, Math.min(from, history.size()));
        Map<String, String> callNames = callNames(history);
        for (int i = 0; i < history.size(); i++) {
            JsonObject message = history.get(i);
            if (message == null) continue;
            JsonObject copy = message.deepCopy();
            if (i >= start) {
                String role = ContextManager.roleOf(message);
                if ("user".equals(role) && isBrief(message)) {
                    copy.addProperty("content", shorten(text(message, "content"), BRIEF_KEEP, BRIEF_STALE));
                } else if ("tool".equals(role)) {
                    String name = callNames.getOrDefault(text(message, "tool_call_id"), "");
                    if (!KEPT_TOOLS.contains(name)) {
                        copy.addProperty("content", shorten(text(message, "content"), RESULT_KEEP, RESULT_CUT));
                    }
                }
            }
            out.add(copy);
        }
        if (handoff != null && !handoff.isBlank() && !carriesHandoff(out, start, handoff)) {
            out.add(LlmClient.assistantMsg(handoff.strip()));
        }
        return out;
    }

    /** Replay cap for {@code planning-chat.jsonl} so a restart reloads the full cached window. */
    public static final int REPLAY_MESSAGES = 128;
    /** High watermark before compacting/dropping oldest runs (keeps prefix byte-identical between resets). */
    static final int KEEP_TOKENS = 52_000;
    /** Below {@link #REPLAY_MESSAGES}, so a restart reloads the exact same window. */
    static final int KEEP_MESSAGES = 120;
    /** Low watermark after high watermark is exceeded, avoiding per-run front-trimming cache thrash. */
    static final int LOW_WATER_TOKENS = 20_000;
    static final int LOW_WATER_MESSAGES = 48;

    /**
     * Drops the oldest whole runs (each starts at its brief) until the window fits both bounds. The newest run
     * always stays, even alone over a bound. Deterministic and model-free: the compactor's summary lives on one
     * AgentLoop and every planning run has its own child, so a summary would be lost - and re-bought - each run.
     * What older runs decided stays in the brief's planning receipts.
     */
    static List<JsonObject> bound(List<JsonObject> history, int maxTokens, int maxMessages) {
        List<JsonObject> out = new ArrayList<>(history == null ? List.of() : history);
        while (out.size() > maxMessages || com.minesystem.llm.TokenEstimator.estimate(out) > maxTokens) {
            int next = -1;
            for (int i = 1; i < out.size(); i++) {
                if (isBrief(out.get(i))) { next = i; break; }
            }
            if (next <= 0) break;
            out = new ArrayList<>(out.subList(next, out.size()));
        }
        return out;
    }

    /**
     * Finishes one planning run while preserving the provider KV-cache prefix:
     * <ul>
     *   <li>While the window stays within {@link #KEEP_TOKENS} and {@link #KEEP_MESSAGES}, existing
     *       messages are NEVER mutated in-place (append-only!), so every prior brief and full
     *       recipe/goal lookup remains cached by the provider AND readable verbatim by the next run.</li>
     *   <li>Only once the high watermark is crossed does it run {@link #tidy} and {@link #bound} down to
     *       the low watermark in one batch, amortizing the single cache reset across many runs.</li>
     * </ul>
     */
    public static void finish(ChatStore window, int from, String handoff) {
        if (window == null) return;
        try {
            List<JsonObject> history = window.history();
            boolean needHandoff = handoff != null && !handoff.isBlank()
                    && !carriesHandoff(history, from, handoff);
            int projectedMessages = history.size() + (needHandoff ? 1 : 0);
            int projectedTokens = com.minesystem.llm.TokenEstimator.estimate(history)
                    + (needHandoff ? com.minesystem.llm.TokenEstimator.estimate(handoff.strip()) : 0);
            if (projectedMessages <= KEEP_MESSAGES && projectedTokens <= KEEP_TOKENS) {
                if (needHandoff) window.add(LlmClient.assistantMsg(handoff.strip()));
                return;
            }
            List<JsonObject> compacted = tidy(history, 0, handoff);
            if (compacted.size() > LOW_WATER_MESSAGES
                    || com.minesystem.llm.TokenEstimator.estimate(compacted) > LOW_WATER_TOKENS) {
                compacted = bound(compacted, LOW_WATER_TOKENS, LOW_WATER_MESSAGES);
            }
            LOGGER.info("[minesystem] planning window: compacted {} -> {} messages (~{} tokens)",
                    history.size(), compacted.size(), com.minesystem.llm.TokenEstimator.estimate(compacted));
            if (!compacted.equals(history)) window.replaceHistory(compacted);
        } catch (RuntimeException failed) {
            // The window is a cache of past runs: an unreadable or unwritable one must not fail the run.
            LOGGER.warn("[minesystem] planning window not finished: {}", failed.toString());
        }
    }

    /** The tool name of every call in the window, by call id, so a result can be judged by the call it answers. */
    static Map<String, String> callNames(List<JsonObject> history) {
        Map<String, String> names = new HashMap<>();
        for (JsonObject message : history) {
            if (!"assistant".equals(ContextManager.roleOf(message))) continue;
            if (!message.has("tool_calls") || !message.get("tool_calls").isJsonArray()) continue;
            JsonArray calls = message.getAsJsonArray("tool_calls");
            for (JsonElement call : calls) {
                if (call == null || !call.isJsonObject()) continue;
                JsonObject function = call.getAsJsonObject().has("function")
                        && call.getAsJsonObject().get("function").isJsonObject()
                        ? call.getAsJsonObject().getAsJsonObject("function") : call.getAsJsonObject();
                String id = text(call.getAsJsonObject(), "id");
                String name = text(function, "name");
                if (!id.isEmpty()) names.put(id, name);
            }
        }
        return names;
    }

    /** True when the run's own handoff already sits in the window as an assistant line. */
    static boolean carriesHandoff(List<JsonObject> messages, int from, String handoff) {
        String probe = firstName(handoff == null ? "" : handoff.strip(), 24);
        if (probe.isEmpty()) return true;
        for (int i = Math.max(0, from); i < messages.size(); i++) {
            JsonObject message = messages.get(i);
            if (!"assistant".equals(ContextManager.roleOf(message))) continue;
            if (text(message, "content").contains(probe)) return true;
        }
        return false;
    }

    /** {@code value} cut to {@code keep} code points, marked with {@code marker} when it had to be cut. */
    static String shorten(String value, int keep, String marker) {
        if (value == null) return marker;
        if (value.codePointCount(0, value.length()) <= keep) return value;
        return value.substring(0, value.offsetByCodePoints(0, keep)) + marker;
    }

    private static String firstName(String value, int keep) {
        if (value.isEmpty()) return "";
        return value.codePointCount(0, value.length()) <= keep
                ? value : value.substring(0, value.offsetByCodePoints(0, keep));
    }

    private static boolean flag(JsonElement value) {
        try {
            return value != null && !value.isJsonNull() && value.getAsBoolean();
        } catch (RuntimeException notABoolean) {
            return false;
        }
    }

    private static String text(JsonObject object, String key) {
        if (object == null || !object.has(key) || object.get(key).isJsonNull()) return "";
        try {
            return object.get(key).getAsString();
        } catch (RuntimeException notAString) {
            return "";
        }
    }
}
