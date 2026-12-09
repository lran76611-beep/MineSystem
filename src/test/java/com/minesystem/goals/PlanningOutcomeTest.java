package com.minesystem.goals;

import com.minesystem.knowledge.ReceiptText;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class PlanningOutcomeTest {

    @Test void retainedSelectionReportsTheReceiptGoalNotTheRequestedGoal() {
        PlanningOutcome outcome = PlanningOutcome.from(List.of(call("pack_route",
                "{\"action\":\"select\",\"goal_id\":\"G2\"}",
                "A current goal is already selected (G1); it was preserved.\nplanning_selection=preserved; goal_id=G1")),
                id -> "G1".equals(id) ? "Goal One" : "Goal Two");

        String observation = outcome.observation("Select Goal Two and tell the player it worked.");
        assertTrue(observation.contains("保留当前目标「Goal One」"), observation);
        assertFalse(observation.contains("Goal Two"), observation);
        assertFalse(observation.contains("Select Goal Two"), observation);
    }

    @Test void successfulSelectionReportsTheActualSelectedGoalFromItsReceipt() {
        PlanningOutcome outcome = PlanningOutcome.from(List.of(call("pack_route",
                "{\"action\":\"select\",\"goal_id\":\"G1\"}",
                "Selected unlocked goal G2 using the saved pack route; no branch, completion, quest, or reward state was changed."
                        + "\nplanning_selection=selected; goal_id=G2")),
                id -> "G2".equals(id) ? "Goal Two" : "Goal One");

        String observation = outcome.observation(null);
        assertTrue(observation.contains("选定目标「Goal Two」"), observation);
        assertFalse(observation.contains("Goal One"), observation);
    }

    @Test void unreceiptedRejectedAndNoChangeResultsDoNotClaimSelectionOrPlanWrites() {
        PlanningOutcome outcome = PlanningOutcome.from(List.of(
                call("pack_route", "{\"action\":\"select\",\"goal_id\":\"G2\"}", "Selected unlocked goal G2."),
                call("pack_route", "{\"action\":\"select\",\"goal_id\":\"G2\"}", "Rejected: goal is locked."),
                call("goal_guidance", "{\"action\":\"save\",\"goal_id\":\"G2\"}", "No change: plan was not saved.")),
                id -> id);

        assertFalse(outcome.hasAction());
        assertFalse(String.join("；", outcome.facts()).contains("执行计划"));
    }

    @Test void localAndPendingTaskReceiptsAreNeverReportedAsPublishedOrConfirmed() {
        String receipt = ReceiptText.t("minesystem.receipt.quest.created") + "\nTask description and tracking hint";
        PlanningOutcome outcome = PlanningOutcome.from(List.of(call("create_quest",
                "{\"title\":\"Smelt iron\"}", receipt)), null);

        String observation = outcome.observation("任务已发布并获服务端确认。");
        assertTrue(observation.contains("本地保存了任务「Smelt iron」"), observation);
        assertTrue(observation.contains("服务端尚未确认"), observation);
        assertFalse(observation.contains("发布"), observation);
        assertFalse(observation.contains("确认。") , observation);
    }

    @Test void savingOnlyTheExecutionPlanIsAnActionWithoutClaimingTaskCreation() {
        PlanningOutcome outcome = PlanningOutcome.from(List.of(call("goal_guidance",
                "{\"action\":\"save\",\"goal_id\":\"G1\"}",
                "路线摘要已保存。请检查已有任务，再按路线发布可验证的小步骤；不要重复发布。")), null);

        assertTrue(outcome.hasAction());
        assertTrue(outcome.template().contains("保存了这个目标的执行计划"));
        assertFalse(outcome.template().contains("本地保存了任务"));
    }

    @Test void changingOnlyTrackingIsAnActionWithoutClaimingTaskCreation() {
        PlanningOutcome outcome = PlanningOutcome.from(List.of(call("track_quest",
                "{\"id\":\"existing-task\"}",
                ReceiptText.t("minesystem.receipt.quest.tracked", "existing-task"))), null);

        assertTrue(outcome.hasAction());
        assertTrue(outcome.template().contains("调整了追踪的任务"));
        assertFalse(outcome.template().contains("本地保存了任务"));
    }

    @Test void trackingAnotherTaskIsNotReportedAsTrackingTheNewOne() {
        String created = ReceiptText.t("minesystem.receipt.quest.created") + "\n任务「燧石到木镐」 (id=q_new)";
        PlanningOutcome other = PlanningOutcome.from(List.of(
                call("create_quest", "{\"title\":\"燧石到木镐\",\"goal_id\":\"G1\"}", created),
                call("track_quest", "{\"id\":\"q_old\"}", ReceiptText.t("minesystem.receipt.quest.tracked", "q_old"))), null);
        assertFalse(other.receiptText().contains("已设为追踪"), other.receiptText());
        assertTrue(other.receiptText().contains("调整了追踪的任务（id=q_old）"), other.receiptText());
        assertFalse(other.template().contains("已设为追踪任务"), other.template());

        PlanningOutcome same = PlanningOutcome.from(List.of(
                call("create_quest", "{\"title\":\"燧石到木镐\",\"goal_id\":\"G1\"}", created),
                call("track_quest", "{\"id\":\"q_new\"}", ReceiptText.t("minesystem.receipt.quest.tracked", "q_new"))), null);
        assertTrue(same.receiptText().contains("，已设为追踪") && same.template().contains("已设为追踪任务"));
    }

    @Test void aRunThatKeptItsGoalStillNamesItInTheReceipt() {
        PlanningOutcome outcome = PlanningOutcome.from(List.of(
                call("goal_guidance", "{\"action\":\"save\",\"goal_id\":\"G1\"}", "路线摘要已保存。"),
                call("create_quest", "{\"title\":\"燧石\",\"goal_id\":\"G1\"}",
                        ReceiptText.t("minesystem.receipt.quest.created") + "\nquest")),
                id -> "G1".equals(id) ? "燧石 ×4" : null);
        assertTrue(outcome.receiptText().startsWith("沿用目标「燧石 ×4」[G1]"), outcome.receiptText());
    }

    private static PlanningOutcome.Call call(String name, String args, String output) {
        return new PlanningOutcome.Call(name, JsonParser.parseString(args).getAsJsonObject(), output);
    }
}
