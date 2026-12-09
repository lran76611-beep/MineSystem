package com.minesystem.chat;

import com.minesystem.chat.reference.ChatReference;
import com.minesystem.chat.reference.ChatReferences;
import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.List;

/**
 * Turns stored history into the list of entries the transcript draws.
 *
 * <p>Separate from the drawing code because the merge rule is the interesting part and
 * it should be testable without a UI: a tool call and the card it produced are one
 * record, not two. Rendering them separately showed the same lookup twice — once as the
 * status line (「查 MC百科：Aether sapling」) and once as the card（「MC百科：Aether
 * sapling」）— and the card title already names the call, so the line is pure repetition.
 *
 * <p><b>A card is stored BEFORE the tool message for its own call.</b> That is the order
 * the writes happen in: the tool's {@code execute} builds the card (which records the
 * reference) and only afterwards does the agent loop store the tool result. The pairing
 * therefore absorbs the tool message that FOLLOWS a card, not the one before it — the
 * reverse silently mis-merges, which is what an earlier version of this class did.
 *
 * <p>Only a card absorbs a line: a tool call that produced no card keeps its status
 * line, or the transcript would silently lose the fact that a lookup happened.
 */
public final class TranscriptPlan {

    /** One thing to draw, in order. */
    public sealed interface Entry {
    }

    /** A spoken turn. {@code role} is the stored role (user/assistant). */
    public record Text(String role, String text, List<ChatReference> references) implements Entry {
        public Text {
            references = ChatReferences.normalize(references);
        }

        public Text(String role, String text) {
            this(role, text, List.of());
        }
    }

    /**
     * A tool call, drawn as a status row that expands to show the tool's result.
     *
     * <p>The merge rule only applies when a CARD was produced: the card's title already
     * names the call, so keeping both would show the same lookup twice. A call that
     * produced no card stays expandable on its own, which is why the result is carried
     * here — without it the player would have no way to see what a failed or plain lookup
     * actually said.
     *
     * @param label  what the call was doing
     * @param output the tool's result, or empty when it was not recorded
     */
    public record Tool(String label, String output, Long durationMs) implements Entry {
        public Tool(String label, String output) {
            this(label, output, null);
        }
    }

    /** What an automatic planning run did: a status row that expands to the full receipt. */
    public record Receipt(String label, String text) implements Entry {
    }

    /** A knowledge card reference, drawn as its own expandable record. */
    public record Card(String cardId) implements Entry {
    }

    private TranscriptPlan() {
    }

    /**
     * Plans the transcript for {@code history}.
     *
     * <p>Underscore-prefixed bookkeeping is read here rather than stripped: it is exactly
     * what these decisions need, and it never leaves this class for the model's copy.
     */
    public static List<Entry> of(Iterable<JsonObject> history) {
        List<Entry> entries = new ArrayList<>();
        if (history == null) return entries;

        // Set by a card, consumed by the tool message that reports the same call. Cleared
        // by a spoken turn, so a card whose tool row never arrived cannot swallow an
        // unrelated lookup later in the conversation.
        boolean cardAbsorbsNextTool = false;
        for (JsonObject message : history) {
            if (message == null || !message.has("role") || message.get("role").isJsonNull()) continue;
            String role = message.get("role").getAsString();

            // Situations and pinned memos are internal model-only records, never drawn as player speech.
            if (ChatStore.isSituation(message) || ChatStore.isPinned(message)) continue;
            if (ChatStore.ROLE_PLANNING.equals(role)) {
                String label = string(message, "_label");
                String text = string(message, "content");
                if (!label.isBlank() || !text.isBlank()) entries.add(new Receipt(label.isBlank() ? "自动规划" : label, text));
                continue;
            }
            if ("card".equals(role)) {
                String cardId = string(message, "_card");
                if (cardId.isEmpty()) continue;
                entries.add(new Card(cardId));
                cardAbsorbsNextTool = true;
                continue;
            }

            if ("tool".equals(role)) {
                if (cardAbsorbsNextTool) {
                    // Its card is already drawn: same record, and the card title says
                    // more than the label did.
                    cardAbsorbsNextTool = false;
                    continue;
                }
                String label = string(message, "_label");
                Long duration = longValue(message, "_duration_ms");
                // Messages written before labels existed have no name for the call;
                // a blank line would be worse than no line.
                if (label.isEmpty()) continue;
                entries.add(new Tool(label, string(message, "_output"), duration));
                continue;
            }

            // A contentless assistant tool_calls turn must not clear a pending card merge.
            if (!"user".equals(role) && !"assistant".equals(role)) continue;
            String content = "user".equals(role)
                    ? ChatReferences.displayText(message)
                    : PseudoToolCallText.unwrapWithExpression(string(message, "content"));
            List<ChatReference> references = "user".equals(role)
                    ? ChatReferences.fromMessage(message) : List.of();
            // Reference-only turns are meaningful even when their player-authored text is empty.
            if (content.isBlank() && references.isEmpty()) continue;

            cardAbsorbsNextTool = false;
            entries.add(new Text(role, content, references));

        }
        return entries;
    }

    private static String string(JsonObject message, String key) {
        if (!message.has(key) || message.get(key).isJsonNull()) return "";
        try {
            return message.get(key).getAsString();
        } catch (RuntimeException e) {
            return "";
        }
    }

    private static Long longValue(JsonObject message, String key) {
        if (!message.has(key) || message.get(key).isJsonNull()) return null;
        try {
            long value = message.get(key).getAsLong();
            return value >= 0 ? value : null;
        } catch (RuntimeException e) {
            return null;
        }
    }

    /**
     * The entries only this plan can draw: tool rows and cards.
     *
     * <p>Spoken turns are excluded because they are already on screen by their own route —
     * the player's message when they sent it, the reply as it streams into its bubble.
     * Drawing them again is what produced a doubled message, so this filter is the rule
     * that keeps the live view in step with a replay: the plan contributes what nothing
     * else renders, and nothing else.
     *
     * <p>Used when finishing a turn; a replay draws everything, since nothing is on screen
     * yet.
     */
    public static List<Entry> recordsOnly(List<Entry> entries) {
        List<Entry> records = new ArrayList<>();
        if (entries == null) return records;
        for (Entry entry : entries) {
            if (entry instanceof Text) continue;
            records.add(entry);
        }
        return records;
    }
}
