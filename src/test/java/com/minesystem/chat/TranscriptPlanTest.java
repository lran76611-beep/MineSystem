package com.minesystem.chat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import com.google.gson.JsonObject;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * The transcript shows a tool call and the card it produced as one record.
 *
 * <p>Drawing them separately showed the same lookup twice: the status line
 * (「查 MC百科：Aether sapling」) and then the card（「MC百科：Aether sapling」），whose
 * title already names the call.
 *
 * <p><b>The fixtures mimic real storage order, which is the point.</b> A card is written
 * while the tool runs and the tool message is written afterwards, so a card PRECEDES the
 * tool message for its own call. An earlier version of this class assumed the opposite
 * and mis-merged on live data while its tests passed, because those tests used the same
 * wrong order. The assistant's tool_calls turns are included for the same reason: they
 * carry no content and sit between the rows being paired.
 */
class TranscriptPlanTest {

    @Test
    void aPlanningReceiptIsDrawnButNeverSentToTheModel() {
        JsonObject receipt = ChatStore.planningReceiptMsg("自动规划：发布了任务「燧石到木镐」", "发布了任务「燧石到木镐」\n  1. 收集燧石（collect minecraft:flint×4）");
        List<TranscriptPlan.Entry> plan = TranscriptPlan.of(List.of(user("你好"), receipt, assistant("去挖沙砾吧")));
        assertEquals(3, plan.size());
        TranscriptPlan.Receipt drawn = assertInstanceOf(TranscriptPlan.Receipt.class, plan.get(1));
        assertEquals("自动规划：发布了任务「燧石到木镐」", drawn.label());
        assertEquals(2, ContextManager.visible(List.of(user("你好"), receipt, assistant("去挖沙砾吧")), 0).size(),
                "a receipt is not a chat role and is never sent");
    }

    private static JsonObject role(String role, String content) {
        JsonObject m = new JsonObject();
        m.addProperty("role", role);
        if (content != null) m.addProperty("content", content);
        return m;
    }

    private static JsonObject user(String text) {
        return role("user", text);
    }

    private static JsonObject assistant(String text) {
        return role("assistant", text);
    }

    /** The contentless turn that carries a tool_calls array; present in real history. */
    private static JsonObject toolCallTurn() {
        JsonObject m = new JsonObject();
        m.addProperty("role", "assistant");
        m.addProperty("content", "");
        m.add("tool_calls", new com.google.gson.JsonArray());
        return m;
    }

    private static JsonObject tool(String label) {
        return tool(label, "Recipes (1): ...");
    }

    private static JsonObject tool(String label, String output) {
        JsonObject m = role("tool", "the result the model saw");
        m.addProperty("tool_call_id", "call_1");
        if (label != null) m.addProperty("_label", label);
        if (output != null) m.addProperty("_output", output);
        return m;
    }

    private static JsonObject card(String id) {
        JsonObject m = new JsonObject();
        m.addProperty("role", "card");
        m.addProperty("_card", id);
        return m;
    }

    @Test
    void aCardAbsorbsTheToolMessageThatFollowsIt() {
        // Exactly the shape the live log had: the card row is written first.
        List<TranscriptPlan.Entry> plan = TranscriptPlan.of(List.of(
                user("天境有哪些树苗"),
                toolCallTurn(),
                card("card-1"),
                tool("查 MC百科：Aether sapling"),
                assistant("查到两种。")));

        assertEquals(3, plan.size(), "card + its tool must be one record: " + plan);
        assertInstanceOf(TranscriptPlan.Text.class, plan.get(0));
        assertEquals("card-1", assertInstanceOf(TranscriptPlan.Card.class, plan.get(1)).cardId());
        assertInstanceOf(TranscriptPlan.Text.class, plan.get(2));
    }

    @Test
    void theLiveLogShapePlansTheRightEntriesInTheRightOrder() {
        // The real sequence, including a first lookup that produced no card.
        List<TranscriptPlan.Entry> plan = TranscriptPlan.of(List.of(
                user("整理一下"),
                toolCallTurn(), tool("列物品清单：sapling"),
                toolCallTurn(), card("card-a"), tool("查 MC百科：以太 树苗"),
                toolCallTurn(), card("card-b"), tool("查 MC百科：Aether sapling"),
                assistant("查到了。")));

        assertEquals(5, plan.size(), plan.toString());
        assertEquals("列物品清单：sapling",
                assertInstanceOf(TranscriptPlan.Tool.class, plan.get(1)).label());
        assertEquals("card-a", assertInstanceOf(TranscriptPlan.Card.class, plan.get(2)).cardId());
        assertEquals("card-b", assertInstanceOf(TranscriptPlan.Card.class, plan.get(3)).cardId());
        assertInstanceOf(TranscriptPlan.Text.class, plan.get(4));
    }

    @Test
    void aToolCallWithNoCardKeepsItsLine() {
        // Not every lookup yields a card, and dropping the line would hide that it ran.
        List<TranscriptPlan.Entry> plan = TranscriptPlan.of(List.of(
                user("铁锭能做什么"),
                toolCallTurn(), tool("查配方：铁锭"),
                assistant("很多。")));

        assertEquals(3, plan.size(), plan.toString());
        assertEquals("查配方：铁锭",
                assertInstanceOf(TranscriptPlan.Tool.class, plan.get(1)).label());
    }

    @Test
    void aCardAbsorbsOnlyOneToolMessage() {
        // Two lookups, one card: the second is a lookup in its own right.
        List<TranscriptPlan.Entry> plan = TranscriptPlan.of(List.of(
                user("q"), card("card-1"), tool("查 MC百科：A"),
                toolCallTurn(), tool("查配方：B"), assistant("答")));

        assertEquals(4, plan.size(), plan.toString());
        assertEquals("card-1", assertInstanceOf(TranscriptPlan.Card.class, plan.get(1)).cardId());
        assertEquals("查配方：B", assertInstanceOf(TranscriptPlan.Tool.class, plan.get(2)).label());
    }

    @Test
    void aSpokenTurnStopsAbsorptionSoALaterLookupIsNotSwallowed() {
        // A card whose tool row never arrived must not eat an unrelated later lookup.
        List<TranscriptPlan.Entry> plan = TranscriptPlan.of(List.of(
                user("q"), card("card-1"), assistant("答"),
                toolCallTurn(), tool("查配方：B"), assistant("再答")));

        assertEquals(5, plan.size(), plan.toString());
        assertEquals("查配方：B", assertInstanceOf(TranscriptPlan.Tool.class, plan.get(3)).label());
    }

    @Test
    void aLabelLessToolMessageIsSkippedRatherThanDrawnBlank() {
        // Written before labels existed: there is no name for the call.
        List<TranscriptPlan.Entry> plan = TranscriptPlan.of(List.of(
                user("hi"), toolCallTurn(), tool(null), assistant("hello")));

        assertEquals(2, plan.size(), plan.toString());
    }

    @Test
    void anAssistantToolCallTurnIsNotDrawnAsSpeech() {
        List<TranscriptPlan.Entry> plan = TranscriptPlan.of(List.of(
                user("q"), toolCallTurn(), assistant("答")));

        assertEquals(2, plan.size(), plan.toString());
        assertInstanceOf(TranscriptPlan.Text.class, plan.get(1));
    }

    @Test
    void emptyAndMalformedHistoryIsSafe() {
        assertEquals(0, TranscriptPlan.of(null).size());
        assertEquals(0, TranscriptPlan.of(List.of()).size());
        assertEquals(0, TranscriptPlan.of(List.of(new JsonObject())).size());
    }

    @Test
    void aToolRowKeepsItsResultSoItCanBeExpanded() {
        // A lookup that produced no card had nothing to expand: the row showed only the
        // label, and the result was unrecoverable from the UI. It is carried now.
        List<TranscriptPlan.Entry> plan = TranscriptPlan.of(List.of(
                user("aether 里有哪些树苗"),
                toolCallTurn(),
                tool("列物品清单：aether", "No items from mod 'aether'. Check the namespace."),
                assistant("没查到。")));

        TranscriptPlan.Tool row = assertInstanceOf(TranscriptPlan.Tool.class, plan.get(1));
        assertEquals("列物品清单：aether", row.label());
        assertEquals("No items from mod 'aether'. Check the namespace.", row.output());
    }

    @Test
    void aMergedToolRowDoesNotSurviveSoTheCardIsTheOnlyRecord() {
        // The card's title names the call, so the row is dropped entirely rather than
        // drawn as a second, identical entry.
        List<TranscriptPlan.Entry> plan = TranscriptPlan.of(List.of(
                user("q"), card("card-1"), tool("查 MC百科：X", "some results"), assistant("答")));

        assertEquals(3, plan.size(), plan.toString());
        assertEquals("card-1", assertInstanceOf(TranscriptPlan.Card.class, plan.get(1)).cardId());
    }

    @Test
    void poisonedPseudoSpeakAssistantMessageIsUnwrappedForTranscript() {
        List<TranscriptPlan.Entry> plan = TranscriptPlan.of(List.of(
                user("做好了吗？"),
                assistant("[调用工具 speak({\"expression\":\"idle\",\"final\":true,\"text\":\"熔炉做好了。背包里还有不少木头，能拿来烧刚才打到的肉。\"})]")));

        assertEquals(2, plan.size());
        TranscriptPlan.Text reply = assertInstanceOf(TranscriptPlan.Text.class, plan.get(1));
        assertEquals("[e:idle] 熔炉做好了。背包里还有不少木头，能拿来烧刚才打到的肉。", reply.text());
    }
}
