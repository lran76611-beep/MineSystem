package com.minesystem.chat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * When the window overflows, the oldest part is compacted — cut once, summarised by the
 * model, and remembered so it is not summarised twice.
 *
 * <p>Two rules carry the design and are pinned here: the cut takes roughly the oldest 40% of
 * what is left (a fraction, so a long backlog is cut harder than a short one, and a call
 * always makes progress), and the cursor advances even when the summary comes back empty —
 * otherwise the same messages would be summarised on every request forever.
 */
class ContextCompactorTest {

    @Test
    void theCutTakesTheOldestFortyPercent() {
        // 100 messages, nothing compacted: the first 40 go.
        assertEquals(40, ContextCompactor.compactionCut(0, 100));
        // 10 left: 40% of 10 is 4.
        assertEquals(4, ContextCompactor.compactionCut(0, 10));
    }

    @Test
    void aSecondCompactionCutsTheOldestFortyPercentOfWhatIsLeft() {
        // The fraction applies to the remaining tail, not to the whole history — otherwise a
        // later compaction would re-cut ground already summarised.
        assertEquals(64, ContextCompactor.compactionCut(40, 100), "40 + 40% of 60");
    }

    @Test
    void aCompactionAlwaysMakesProgress() {
        // One message left: 40% rounds to zero, which would make the call a no-op and loop.
        assertEquals(1, ContextCompactor.compactionCut(0, 1));
        assertEquals(6, ContextCompactor.compactionCut(5, 6), "one message left");
    }

    @Test
    void theCutNeverGoesPastTheEnd() {
        assertEquals(10, ContextCompactor.compactionCut(10, 10), "nothing left to cut");
        assertEquals(10, ContextCompactor.compactionCut(50, 10), "cursor past the end is clamped");
        // 40% of the three remaining rounds to two, so one message stays uncompacted. Not a
        // problem: a compaction that consumed everything would leave the summary describing
        // the entire conversation with no window around it.
        assertEquals(9, ContextCompactor.compactionCut(7, 10));
        assertTrue(ContextCompactor.compactionCut(7, 10) < 10);
    }

    @Test
    void rollingSummaryReplacesInsteadOfDuplicatingEarlierText() {
        // AgentLoop.renderForSummary sends the previous summary and asks the model to merge it
        // with the new slice; recording must replace rather than append, or earlier summaries
        // multiply on every compaction.
        ContextCompactor c = new ContextCompactor();
        c.record("玩家想建房子。", 40);
        c.record("玩家想建房子，且已经找齐了木头。", 64);

        assertEquals("玩家想建房子，且已经找齐了木头。", c.summary());
        assertEquals(64, c.compactedUpTo());

        // An empty follow-up advances the cursor without erasing the existing summary.
        c.record("", 80);
        assertEquals("玩家想建房子，且已经找齐了木头。", c.summary());
        assertEquals(80, c.compactedUpTo());
    }

    @Test
    void boundaryAwareCutPreservesActiveTurnAndNeverSplitsToolBatches() {
        List<JsonObject> history = new ArrayList<>();
        history.add(Named.of("第一轮用户"));
        history.add(assistantWithCall("call-1"));
        history.add(toolResult("call-1", "结果1"));
        history.add(assistantText("第一轮回复"));
        history.add(Named.of("第二轮用户"));
        history.add(assistantWithCall("call-2"));
        history.add(toolResult("call-2", "结果2"));
        history.add(assistantText("第二轮回复"));
        history.add(Named.of("当前正在进行的用户问题"));
        history.add(assistantWithCall("call-3"));
        history.add(toolResult("call-3", "当前轮工具结果"));

        int cut = ContextCompactor.compactionCut(history, 0);
        assertTrue(cut > 0 && cut <= 8, "must not cut into active user turn at index 8: cut=" + cut);
        assertFalse("tool".equals(ContextManager.roleOf(history.get(cut))),
                "cut must never land on a tool result message: cut=" + cut);

        // Even when remaining history is just one old turn plus active turn, active turn stays intact.
        int cut2 = ContextCompactor.compactionCut(history, 4);
        assertTrue(cut2 > 4 && cut2 <= 8, "active turn still preserved: cut2=" + cut2);
        assertFalse("tool".equals(ContextManager.roleOf(history.get(cut2))));
    }

    private static JsonObject assistantWithCall(String id) {
        JsonObject msg = new JsonObject();
        msg.addProperty("role", "assistant");
        com.google.gson.JsonArray calls = new com.google.gson.JsonArray();
        JsonObject call = new JsonObject();
        call.addProperty("id", id);
        calls.add(call);
        msg.add("tool_calls", calls);
        return msg;
    }

    private static JsonObject toolResult(String id, String content) {
        JsonObject msg = new JsonObject();
        msg.addProperty("role", "tool");
        msg.addProperty("tool_call_id", id);
        msg.addProperty("content", content);
        return msg;
    }

    private static JsonObject assistantText(String content) {
        JsonObject msg = new JsonObject();
        msg.addProperty("role", "assistant");
        msg.addProperty("content", content);
        return msg;
    }

    @Test
    void anEmptySummaryStillAdvancesTheCursor() {
        // The model can legitimately return nothing (nothing worth keeping in that stretch).
        // The messages were consumed all the same, so asking again would repeat the cost.
        ContextCompactor c = new ContextCompactor();
        c.record("", 40);
        assertEquals(40, c.compactedUpTo());
        assertFalse(c.hasSummary(), "nothing to send");

        c.record(null, 50);
        assertEquals(50, c.compactedUpTo());
    }

    @Test
    void theCursorOnlyMovesForward() {
        // A shorter cut arriving late must not rewind and re-summarise.
        ContextCompactor c = new ContextCompactor();
        c.record("一次。", 40);
        c.record("意外的小片。", 10);
        assertEquals(40, c.compactedUpTo());
        assertFalse(c.summary().contains("意外的小片"), c.summary());
    }

    @Test
    void resetForgetsEverything() {
        ContextCompactor c = new ContextCompactor();
        c.record("旧对话。", 30);
        c.reset();
        assertEquals(0, c.compactedUpTo());
        assertFalse(c.hasSummary());
    }

    @Test
    void theSliceIsTheRangeGiven() {
        List<JsonObject> history = new ArrayList<>();
        for (int i = 0; i < 10; i++) history.add(Named.of("m" + i));
        List<JsonObject> slice = ContextCompactor.slice(history, 2, 5);

        assertEquals(3, slice.size());
        assertEquals("m2", slice.get(0).get("content").getAsString());
        assertEquals("m4", slice.get(2).get("content").getAsString());
    }

    @Test
    void theSliceClampsRatherThanThrowing() {
        // A cursor past the end, or a null history, must not break a request.
        assertTrue(ContextCompactor.slice(null, 0, 5).isEmpty());
        List<JsonObject> history = List.of(Named.of("only"));
        assertEquals(1, ContextCompactor.slice(history, 0, 99).size());
        assertTrue(ContextCompactor.slice(history, 5, 9).isEmpty());
        assertTrue(ContextCompactor.slice(history, 3, 1).isEmpty());
    }

    /** Minimal message holder for the slice tests. */
    private static final class Named {
        private Named() {
        }

        static JsonObject of(String name) {
            JsonObject m = new JsonObject();
            m.addProperty("role", "user");
            m.addProperty("content", name);
            return m;
        }
    }
}
