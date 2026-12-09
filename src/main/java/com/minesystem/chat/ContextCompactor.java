package com.minesystem.chat;

import com.google.gson.JsonObject;

import java.util.List;

/**
 * Tracks how far the conversation has been compacted, and what the compaction said.
 *
 * <p>When the window overflows, the oldest part of the conversation is summarised by the
 * model together with any earlier summary into a single rolling replacement. This holds the
 * two pieces of state that need: the rolling summary so far, and the position the compaction
 * has reached. Both are needed together — the summary alone cannot say which messages it
 * already covers, and the position alone would re-summarise from scratch every time.
 *
 * <p>Compaction rolls forward by replacing the previous summary with the newly merged one,
 * keeping the summary bounded in size regardless of how many times a long conversation
 * compacts, instead of repeatedly appending merged summaries onto themselves.
 *
 * <p>The state is deliberately per-conversation and not persisted: the transcript on disk is
 * the durable record, and a summary is a projection of it. Rebuilding it after a restart
 * costs one model call, which is cheaper than keeping a second copy of the conversation in
 * sync with the first.
 */
public final class ContextCompactor {

    /**
     * Fraction of the un-compacted history that one compaction consumes.
     *
     * <p>A fraction rather than a fixed count so the amount removed scales with how much has
     * piled up: a long backlog needs a bigger cut to get under the budget, and a small one
     * should not lose more than it must.
     */
    private static final double COMPACT_FRACTION = 0.4;

    private String summary = "";
    private int compactedUpTo;

    /** The rolling merged summary, or empty when nothing has been compacted. */
    public String summary() {
        return summary;
    }

    /** Index of the first message the summary does not already cover. */
    public int compactedUpTo() {
        return compactedUpTo;
    }

    /**
     * Where a compaction starting now should cut to (pure count fallback).
     *
     * <p>At least one message, so a call always makes progress; never past the end. A cursor
     * already at or beyond the end returns the size, so the caller can compare it directly
     * against the history length to see there is nothing left.
     *
     * @param from index compaction has already reached
     * @param size total messages in the history
     * @return the exclusive end index to compact up to
     */
    public static int compactionCut(int from, int size) {
        if (from >= size) return size;
        int remaining = size - from;
        int cut = from + (int) Math.ceil(remaining * COMPACT_FRACTION);
        return Math.max(from + 1, Math.min(cut, size));
    }

    /**
     * Turn- and tool-batch-aware compaction cut.
     *
     * <p>Takes roughly the oldest 40% of remaining history, while:
     * <ol>
     *   <li>preserving the current active user turn whenever earlier messages exist to compact, and</li>
     *   <li>never landing inside an {@code assistant(tool_calls) -> tool} batch so remaining history
     *       keeps every tool call paired with its results.</li>
     * </ol>
     */
    public static int compactionCut(List<JsonObject> history, int from) {
        if (history == null || history.isEmpty()) return Math.max(0, from);
        int size = history.size();
        int safeFrom = Math.max(0, Math.min(from, size));
        if (safeFrom >= size) return size;

        int activeTurnStart = latestPlayerTurnStart(history);
        int limit = activeTurnStart > safeFrom ? activeTurnStart : size;

        int target = safeFrom + (int) Math.ceil((limit - safeFrom) * COMPACT_FRACTION);
        int cut = Math.max(safeFrom + 1, Math.min(target, limit));

        // Never split a tool result from the assistant tool_calls batch directly above it.
        if (cut < limit && isToolOrMidBatch(history, cut)) {
            int forward = cut;
            while (forward < limit && isToolOrMidBatch(history, forward)) forward++;
            if (forward < limit) {
                cut = forward;
            } else {
                // Walking forward reached limit; try stepping back before the asking assistant row.
                int backward = cut;
                while (backward > safeFrom && isToolOrMidBatch(history, backward)) backward--;
                if (backward > safeFrom && isAssistantToolCall(history.get(backward - 1))) backward--;
                cut = backward > safeFrom ? backward : limit;
            }
        }
        return Math.max(safeFrom + 1, Math.min(cut, limit));
    }

    private static int latestPlayerTurnStart(List<JsonObject> history) {
        for (int i = history.size() - 1; i >= 0; i--) {
            JsonObject message = history.get(i);
            if (message == null || ChatStore.isSituation(message) || ChatStore.isPinned(message)) continue;
            if ("user".equals(ContextManager.roleOf(message))) return i;
        }
        return -1;
    }

    private static boolean isToolOrMidBatch(List<JsonObject> history, int index) {
        JsonObject message = history.get(index);
        if (message == null) return false;
        return "tool".equals(ContextManager.roleOf(message));
    }

    private static boolean isAssistantToolCall(JsonObject message) {
        return message != null
                && "assistant".equals(ContextManager.roleOf(message))
                && message.has("tool_calls")
                && message.get("tool_calls").isJsonArray()
                && !message.getAsJsonArray("tool_calls").isEmpty();
    }

    /**
     * Records a completed rolling compaction.
     *
     * <p>An empty summary is still recorded as progress (advancing the cursor while keeping
     * any earlier summary intact): the messages were consumed, and leaving the cursor behind
     * would ask the model to summarise them again forever.
     *
     * <p>A non-empty summary replaces the previous one because the summarising prompt already
     * supplies {@link #summary()} and asks the model to merge earlier and new spans into one
     * bounded rolling summary.
     *
     * <p>A compaction that does not extend the cursor is ignored entirely, summary included.
     */
    public void record(String mergedSummary, int upTo) {
        if (upTo <= compactedUpTo) return;
        if (mergedSummary != null && !mergedSummary.isBlank()) {
            summary = mergedSummary.trim();
        }
        compactedUpTo = upTo;
    }

    /** Forgets the summary, for when the conversation it describes is gone. */
    public void reset() {
        summary = "";
        compactedUpTo = 0;
    }

    /** True when there is a summary to send. */
    public boolean hasSummary() {
        return !summary.isBlank();
    }

    /**
     * The messages a compaction would consume right now.
     *
     * <p>Returns the raw stored objects, so the caller decides how to render them for the
     * summarising request; a tool exchange that cannot be sent as-is can still be described
     * as text.
     */
    public static List<com.google.gson.JsonObject> slice(List<com.google.gson.JsonObject> history,
                                                         int from, int upTo) {
        if (history == null || history.isEmpty()) return List.of();
        int start = Math.max(0, Math.min(from, history.size()));
        int end = Math.max(start, Math.min(upTo, history.size()));
        return List.copyOf(history.subList(start, end));
    }
}
