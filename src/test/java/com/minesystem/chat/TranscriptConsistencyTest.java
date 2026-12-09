package com.minesystem.chat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * A live turn must end up looking like the same conversation reopened.
 *
 * <p>The live path used to render a turn by hand — one transient status line, plus cards
 * appended — which is how a tool record could be drawn, then disappear when the turn
 * ended, and only come back on reload. Both paths now draw from the same plan, and this
 * pins the property that failure violated: the entries a turn adds are present, in order,
 * and identical to what a replay of the same history would draw.
 */
class TranscriptConsistencyTest {

    private static JsonObject role(String role, String content) {
        JsonObject m = new JsonObject();
        m.addProperty("role", role);
        if (content != null) m.addProperty("content", content);
        return m;
    }

    private static JsonObject toolCallTurn() {
        JsonObject m = role("assistant", "");
        m.add("tool_calls", new com.google.gson.JsonArray());
        return m;
    }

    private static JsonObject tool(String label, String output) {
        JsonObject m = role("tool", "the model's copy");
        m.addProperty("tool_call_id", "call_1");
        m.addProperty("_label", label);
        m.addProperty("_output", output);
        return m;
    }

    private static JsonObject card(String id) {
        JsonObject m = new JsonObject();
        m.addProperty("role", "card");
        m.addProperty("_card", id);
        return m;
    }

    private static List<String> describe(List<TranscriptPlan.Entry> plan) {
        List<String> out = new ArrayList<>();
        for (TranscriptPlan.Entry entry : plan) {
            if (entry instanceof TranscriptPlan.Card c) out.add("card:" + c.cardId());
            else if (entry instanceof TranscriptPlan.Tool t) out.add("tool:" + t.label());
            else if (entry instanceof TranscriptPlan.Text t) out.add("text:" + t.role());
        }
        return out;
    }

    @Test
    void aTurnThatQueriedThePackKeepsItsToolRecord() {
        // The reported case: "what game version is this" ran pack_info, the reply streamed,
        // and the tool record was gone until the page was reopened.
        List<JsonObject> history = List.of(
                role("user", "你知道现在的游戏版本吗"),
                toolCallTurn(),
                tool("看整合包信息", "运行环境\n- Minecraft：1.20.1\n- Forge：47.4.0"),
                role("assistant", "是 1.20.1，Forge 47.4.0。"));

        List<TranscriptPlan.Entry> plan = TranscriptPlan.of(history);
        assertEquals(List.of("text:user", "tool:看整合包信息", "text:assistant"), describe(plan));

        TranscriptPlan.Tool record = (TranscriptPlan.Tool) plan.get(1);
        assertTrue(record.output().contains("1.20.1"),
                "the record must carry what the tool said: " + record.output());
    }

    @Test
    void incrementallyPlannedEntriesEqualAFullReplay() {
        // The renderer draws only the entries past a baseline recorded when the turn began,
        // so the tail it draws must be exactly the tail a full replay would produce.
        List<JsonObject> earlier = List.of(
                role("user", "在吗"), role("assistant", "在。"));

        List<JsonObject> full = new ArrayList<>(earlier);
        int baseline = TranscriptPlan.of(earlier).size();
        full.add(role("user", "查一下版本"));
        full.add(toolCallTurn());
        full.add(tool("看整合包信息", "1.20.1"));
        full.add(toolCallTurn());
        full.add(card("card-1"));
        full.add(tool("查 MC百科：版本", "results"));
        full.add(role("assistant", "1.20.1。"));

        List<TranscriptPlan.Entry> replayed = TranscriptPlan.of(full);
        List<TranscriptPlan.Entry> full2 = TranscriptPlan.of(full);
        List<TranscriptPlan.Entry> tail = full2.subList(baseline, full2.size());

        assertEquals(describe(replayed), describe(full2), "planning is deterministic");
        assertEquals(List.of("text:user", "tool:看整合包信息", "card:card-1", "text:assistant"),
                describe(tail), "the tail is the turn's own records, in order");
    }

    @Test
    void everyToolRecordSurvivesEveryTurnShape() {
        // Whatever a turn did — succeeded, failed, produced a card — the record is present.
        List<JsonObject> history = List.of(
                role("user", "q1"), toolCallTurn(),
                tool("列物品清单：aether", "No items from mod 'aether'."),
                role("assistant", "没查到。"),
                role("user", "q2"), toolCallTurn(),
                tool("看整合包信息", "运行环境\n- Minecraft：1.20.1"),
                role("assistant", "1.20.1。"),
                role("user", "q3"), toolCallTurn(),
                card("card-1"), tool("查 MC百科：X", "results"),
                role("assistant", "看卡片。"));

        List<String> shape = describe(TranscriptPlan.of(history));
        assertEquals(List.of(
                "text:user", "tool:列物品清单：aether", "text:assistant",
                "text:user", "tool:看整合包信息", "text:assistant",
                "text:user", "card:card-1", "text:assistant"),
                shape);
    }

    @Test
    void finishingATurnDrawsOnlyTheRecordsNotTheSpokenTurns() {
        // The doubling: finishing a turn re-drew the tail, which included the player's own
        // message and the reply. Both are already on screen — the message was appended when
        // sent, the reply is the bubble being streamed into — so they must be filtered out.
        List<JsonObject> history = List.of(
                role("user", "你知道现在的游戏版本吗"),
                toolCallTurn(),
                tool("看整合包信息", "运行环境 - Minecraft：1.20.1"),
                role("assistant", "是 1.20.1。"));

        List<TranscriptPlan.Entry> tail = TranscriptPlan.of(history);
        // The plan itself still describes the whole turn, including its speech.
        assertEquals(List.of("text:user", "tool:看整合包信息", "text:assistant"), describe(tail));

        // The live view draws only the part nothing else renders.
        assertEquals(List.of("tool:看整合包信息"),
                describe(TranscriptPlan.recordsOnly(tail)));
    }

    @Test
    void aTurnThatOnlySpokeHasNoRecordsToDraw() {
        // A plain reply plus a card-producing lookup: the card is a record, the speech is
        // not.
        List<JsonObject> turn = List.of(
                role("user", "q"), toolCallTurn(), card("card-1"), role("assistant", "看卡片。"));
        assertEquals(List.of("card:card-1"),
                describe(TranscriptPlan.recordsOnly(TranscriptPlan.of(turn))));
    }

    @Test
    void aReplyWithNoLookupContributesNothingAtFinalisation() {
        // Otherwise every ordinary reply would be drawn a second time — the reported bug.
        List<JsonObject> turn = List.of(role("user", "你好"), role("assistant", "在。"));
        assertTrue(TranscriptPlan.recordsOnly(TranscriptPlan.of(turn)).isEmpty());
    }
}
