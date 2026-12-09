package com.minesystem.chat;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.logging.LogUtils;
import org.slf4j.Logger;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Decides which stored messages may be sent to the model.
 *
 * <p>Deliberately narrow: this filters and selects, it does not budget or summarise. Fitting
 * the selection into the window is a separate concern, handled where the model is available
 * ({@link ContextCompactor} tracks what has been summarised, and the agent loop performs the
 * compaction) — because summarising a conversation needs a model call, and a pure function
 * cannot make one.
 *
 * <p>Two earlier behaviours were removed here rather than moved. The window used to always
 * keep only the last N messages and drop the rest, which meant a conversation was truncated
 * even when it fit; and the dropped part was condensed by keyword matching, so anything that
 * did not happen to contain a marker like "我喜欢" was lost silently. Compaction is now driven
 * by the actual budget and written by the model, so both had to go.
 *
 * <p>The last step is not a filter but a repair, and it is the one thing here that exists because
 * a request was rejected in the field: see {@link #sendable}.
 */
public final class ContextManager {

    private static final Logger LOGGER = LogUtils.getLogger();

    private ContextManager() {
    }

    /**
     * The messages that may be sent, in a sendable order.
     *
     * <p>Messages stay in their log order. Earlier versions hoisted pinned messages to the front,
     * which made an old row move whenever it was pinned and re-sent the whole conversation. A pin
     * is durable by being exempt from the compaction cut, not by changing position.
     *
     * @param all           full in-memory history
     * @param compactedUpTo index the summary has already covered; 0 sends everything
     */
    public static List<JsonObject> visible(List<JsonObject> all, int compactedUpTo) {
        List<JsonObject> visible = new ArrayList<>();
        if (all != null) {
            int from = Math.max(0, compactedUpTo);
            for (int i = 0; i < all.size(); i++) {
                JsonObject message = all.get(i);
                if (!isChatTurn(message)) continue;
                // Pinned rows are never compacted, but remain where they were written so a new
                // pin appends instead of moving every row that came before it.
                if (ChatStore.isPinned(message) || i >= from) visible.add(message);
            }
        }
        return sendable(visible);
    }

    /**
     * Removes tool traffic a provider would reject, together with the calls it belongs to.
     *
     * <p>Two rules are enforced by every OpenAI-compatible endpoint, and both reject the <em>entire
     * request</em> rather than the offending message: a {@code tool} message must answer a call in
     * the assistant message directly above it, and an assistant message that makes calls must have
     * all of them answered. One damaged record therefore ends the conversation rather than one turn
     * — and the damage is not hypothetical. Reading a log's last lines can open the window in the
     * middle of a tool batch, which is what happened, and the provider's answer was
     * "Messages with role 'tool' must be a response to a preceding message with 'tool_calls'" on
     * every request until the file moved on.
     *
     * <p>Repairing here, after selection and immediately before sending, means no producer of
     * history has to be trusted: what leaves is valid whatever the store holds. Case by case: a
     * batch with every call answered passes through untouched; a batch missing answers loses those
     * calls, since an unanswered call is as invalid as an orphaned result; an assistant message
     * left with no calls is kept only when it still has text, because an empty assistant message is
     * itself a shape providers dislike; and a tool message answering a batch that is no longer
     * there is dropped.
     */
    /**
     * Marks a stored reply the model never sees: the joined lines of a turn whose words it already
     * holds as speak calls. The transcript, the HUD and the summaries read it; a request does not.
     */
    public static final String DISPLAY_ONLY = "_display";

    public static boolean isDisplayOnly(JsonObject message) {
        if (message == null || !message.has(DISPLAY_ONLY)) return false;
        try {
            return message.get(DISPLAY_ONLY).getAsBoolean();
        } catch (RuntimeException e) {
            return false;
        }
    }

    public static List<JsonObject> sendable(List<JsonObject> visible) {
        List<JsonObject> out = new ArrayList<>();
        Set<String> live = new HashSet<>();
        List<JsonObject> deferredPinned = new ArrayList<>();
        int droppedResults = 0;

        for (int i = 0; i < visible.size(); i++) {
            JsonObject message = visible.get(i);
            if (isDisplayOnly(message)) continue;

            // pin_message writes its pinned system row while its own tool call is running, so the
            // row can sit between the assistant tool_calls message and its result in the log. Keep
            // it in chronological history, but defer it until the whole batch is answered: a
            // provider requires tool results to be immediately after the asking assistant row.
            if (ChatStore.isPinned(message)) {
                if (live.isEmpty()) out.add(message);
                else deferredPinned.add(message);
                continue;
            }

            if ("tool".equals(roleOf(message))) {
                String id = stringOf(message, "tool_call_id");
                if (id != null && live.remove(id)) {
                    out.add(message);
                    if (live.isEmpty() && !deferredPinned.isEmpty()) {
                        out.addAll(deferredPinned);
                        deferredPinned.clear();
                    }
                } else {
                    // Answers nothing above it: the call was never made, or was dropped here.
                    droppedResults++;
                }
                continue;
            }

            // Any other message closes the batch before it: a call must be answered immediately.
            if (!live.isEmpty() && !deferredPinned.isEmpty()) {
                out.addAll(deferredPinned);
                deferredPinned.clear();
            }
            live.clear();

            JsonArray calls = callsOf(message);
            if (calls.isEmpty()) {
                out.add(message);
                continue;
            }

            Set<String> answered = answeredBelow(visible, i);
            JsonArray kept = new JsonArray();
            for (JsonElement call : calls) {
                String id = idOf(call);
                if (id != null && answered.contains(id)) kept.add(call);
            }

            if (kept.size() == calls.size()) {
                out.add(message);
            } else if (kept.isEmpty()) {
                JsonObject withoutCalls = message.deepCopy();
                withoutCalls.remove("tool_calls");
                if (hasText(withoutCalls)) {
                    out.add(withoutCalls);
                }
                LOGGER.warn("[minesystem] an assistant message kept {} tool call(s) that no longer "
                        + "have results; dropping the calls so the request is accepted", calls.size());
            } else {
                JsonObject trimmed = message.deepCopy();
                trimmed.add("tool_calls", kept);
                out.add(trimmed);
                LOGGER.warn("[minesystem] {} of {} tool call(s) in one assistant message had no "
                        + "result; dropping those calls so the request is accepted",
                        calls.size() - kept.size(), calls.size());
            }
            for (JsonElement call : kept) {
                String id = idOf(call);
                if (id != null) live.add(id);
            }
        }

        if (!deferredPinned.isEmpty()) out.addAll(deferredPinned);
        if (droppedResults > 0) {
            LOGGER.warn("[minesystem] dropped {} tool result(s) whose call is not in the request; "
                    + "the stored history is damaged and sending it unchanged would be rejected",
                    droppedResults);
        }
        return out;
    }

    public static String roleOf(JsonObject message) {
        if (message == null || !message.has("role") || message.get("role").isJsonNull()) return "";
        try {
            return message.get("role").getAsString();
        } catch (RuntimeException e) {
            return "";
        }
    }

    /**
     * True for the four roles a chat API accepts, which is the set the model may see.
     *
     * <p>Anything else is the transcript's own bookkeeping (a card reference carries
     * role "card"). Sending one is not a cosmetic problem: the provider rejects the
     * entire request, and because the message stays in the history, every subsequent
     * request fails the same way — one bad entry poisons the conversation permanently.
     */
    static boolean isChatTurn(JsonObject message) {
        String role = roleOf(message);
        return "system".equals(role) || "user".equals(role)
                || "assistant".equals(role) || "tool".equals(role);
    }

    /** The tool calls a message makes, or an empty array. */
    private static JsonArray callsOf(JsonObject message) {
        if (message == null || !message.has("tool_calls") || !message.get("tool_calls").isJsonArray()) {
            return new JsonArray();
        }
        return message.getAsJsonArray("tool_calls");
    }

    private static String idOf(JsonElement call) {
        if (call == null || !call.isJsonObject()) return null;
        return stringOf(call.getAsJsonObject(), "id");
    }

    /** A string field, or null when it is absent, null or not a string. */
    private static String stringOf(JsonObject obj, String key) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) return null;
        try {
            return obj.get(key).getAsString();
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** The ids answered by the run of tool messages directly below {@code index}. */
    private static Set<String> answeredBelow(List<JsonObject> visible, int index) {
        Set<String> ids = new HashSet<>();
        for (int j = index + 1; j < visible.size(); j++) {
            JsonObject message = visible.get(j);
            // A pin can be written while a tool is running; it is deferred by sendable(), so it
            // must not make the result run look like it belongs to a different batch here.
            if (ChatStore.isPinned(message)) continue;
            if (!"tool".equals(roleOf(message))) break;
            String id = stringOf(message, "tool_call_id");
            if (id != null) ids.add(id);
        }
        return ids;
    }

    /** True when a message still says something once its calls are gone. */
    private static boolean hasText(JsonObject message) {
        String content = stringOf(message, "content");
        return content != null && !content.isBlank();
    }

}
