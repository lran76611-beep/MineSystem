package com.minesystem.goals;

import com.minesystem.knowledge.ReceiptText;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** The planning brief and outcome (docs/DESIGN_PLANNING_BRIEF.md, sections B and D). */
class PlanningBriefTest {

    @Test
    void withoutACurrentGoalTheBriefListsCandidatesTasksAndInventoryAndThePlayersOwnWords() {
        List<String> reads = new ArrayList<>();
        List<JsonObject> history = List.of(message("user", "我不想打 Boss，先建个家"), message("assistant", "她的回复"),
                message("user", "铁不够用"));
        List<JsonObject> pinned = List.of(message("user", "玩家怕高"));
        String brief = PlanningBrief.build(null, null, pinned, history, (name, args) -> {
            reads.add(name + args);
            return "result of " + name;
        });
        assertEquals(List.of("query_quests{}", "list_inventory{}"), reads);
        assertTrue(brief.startsWith(PlanningBrief.HEADER), brief);
        assertTrue(brief.contains("记住的：玩家怕高") && brief.contains("用户说：我不想打 Boss") && brief.contains("用户说：铁不够用"), brief);
        assertFalse(brief.contains("她的回复"), "her words are not the player's intent");
    }

    @Test
    void earlierPlanningReceiptsAreHandedToTheNextRunNewestLast() {
        List<JsonObject> transcript = new ArrayList<>();
        for (int i = 1; i <= 12; i++)
            transcript.add(com.minesystem.chat.ChatStore.planningReceiptMsg("自动规划", "发布了任务「第" + i + "段」"));
        transcript.add(message("user", "继续"));
        List<String> receipts = PlanningBrief.planningReceipts(transcript);
        assertEquals(12, receipts.size());
        String brief = PlanningBrief.build(null, null, List.of(), List.of(), receipts, (name, args) -> "");
        assertTrue(brief.contains("以往的规划回执") && brief.contains("发布了任务「第12段」"), brief);
        assertFalse(brief.contains("「第2段」"), "only the newest ten: " + brief);
        assertTrue(brief.indexOf("「第11段」") < brief.indexOf("「第12段」"));
    }

    @Test
    void receiptsLongerThanTheSectionKeepTheNewestOne() {
        List<String> receipts = new ArrayList<>();
        for (int i = 1; i <= 4; i++) receipts.add("回执" + i + "：" + "x".repeat(2500));
        String kept = PlanningBrief.newestReceipts(receipts);
        assertTrue(kept.contains("回执4") && kept.contains("回执3"), "the newest survive");
        assertFalse(kept.contains("回执1"), "the oldest give way");
        assertTrue(kept.length() <= PlanningBrief.RECEIPTS_LIMIT, String.valueOf(kept.length()));
        assertTrue(PlanningBrief.newestReceipts(List.of("新" + "y".repeat(9000))).startsWith("新"), "one oversized receipt is cut, not dropped");
    }

    @Test
    void recipeTargetsAreConcreteItemsFromTheGoalsConditionsAndRequirements() {
        BaseGoal goal = new BaseGoal();
        BaseGoal.Completion craft = new BaseGoal.Completion();
        craft.type = "craft"; craft.target = "minecraft:iron_pickaxe";
        BaseGoal.Completion kill = new BaseGoal.Completion();
        kill.type = "kill"; kill.target = "minecraft:zombie";
        BaseGoal.Completion tag = new BaseGoal.Completion();
        tag.type = "collect"; tag.target = "#forge:ingots/iron";
        goal.completions = new ArrayList<>(List.of(craft, kill, tag));
        goal.requirementItems = new ArrayList<>(List.of("minecraft:furnace", "minecraft:iron_pickaxe", "stick"));
        assertEquals(List.of("minecraft:iron_pickaxe", "minecraft:furnace"), PlanningBrief.recipeTargets(goal));
    }

    @Test
    void longSectionsAreClippedWithAPointerToTheTools() {
        String clipped = PlanningBrief.clip("x".repeat(50), 10);
        assertTrue(clipped.startsWith("xxxxxxxxxx") && clipped.contains("已截断"), clipped);
        assertEquals("short", PlanningBrief.clip("short", 10));
    }

    @Test
    void theOutcomeIsReadFromSuccessfulResultsOnly() {
        List<PlanningOutcome.Call> calls = List.of(
                call("pack_route", "{\"action\":\"select\",\"goal_id\":\"g1\"}", "Selected.\nplanning_selection=selected; goal_id=g1"),
                call("goal_guidance", "{\"action\":\"save\",\"goal_id\":\"g1\"}", "路线摘要已保存。"),
                call("make_card", "{\"title\":\"铁器入门\"}", ReceiptText.t("minesystem.receipt.card.created", "card-1", "铁器入门", "知识")),
                call("make_card", "{\"title\":\"失败的卡\"}", "Error: no"),
                call("create_quest", "{\"title\":\"熔炼铁锭\"}", ReceiptText.t("minesystem.receipt.quest.created") + "\nquest"),
                call("track_quest", "{\"id\":\"q\"}", "Error: stale"));
        PlanningOutcome outcome = PlanningOutcome.from(calls, id -> "g1".equals(id) ? "开局准备" : null);
        assertTrue(outcome.hasAction());
        String observation = outcome.observation("下一步熔炼铁锭");
        assertTrue(observation.contains("选定目标「开局准备」") && observation.contains("写了知识卡「铁器入门」"), observation);
        assertTrue(observation.contains("本地保存了任务「熔炼铁锭」（服务端尚未确认），没有改动当前追踪的任务"), observation);
        assertFalse(observation.contains("失败的卡"), observation);
        assertFalse(observation.contains("规划备注") || observation.contains("下一步熔炼铁锭"), observation);
        assertTrue(observation.contains("保存了这个目标的执行计划"), observation);
        String receipt = outcome.receiptText();
        assertTrue(receipt.contains("选定目标「开局准备」[g1]") && receipt.contains("创建了任务「熔炼铁锭」（本地创建，当时服务端尚未确认）")
                && receipt.contains("写了知识卡「铁器入门」") && !receipt.contains("失败的卡"), receipt);
        assertEquals("自动规划：创建了任务「熔炼铁锭」", outcome.receiptLabel());
        assertFalse(receipt.contains("发布"), "a task only saved locally is not called published: " + receipt);
        assertTrue(outcome.template().startsWith("已为你安排下一步："), outcome.template());

        assertFalse(PlanningOutcome.from(List.of(call("query_goals", "{}", "goals")), null).hasAction(),
                "reading alone is nothing to announce");
    }

    private static PlanningOutcome.Call call(String name, String args, String output) {
        return new PlanningOutcome.Call(name, com.google.gson.JsonParser.parseString(args).getAsJsonObject(), output);
    }

    private static JsonObject message(String role, String content) {
        JsonObject message = new JsonObject();
        message.addProperty("role", role);
        message.addProperty("content", content);
        return message;
    }
}
