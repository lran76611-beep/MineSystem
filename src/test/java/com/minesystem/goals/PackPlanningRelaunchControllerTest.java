package com.minesystem.goals;

import com.minesystem.agent.PackAnalysisPolicy;
import com.minesystem.state.CompanionState;
import com.minesystem.tasks.Quest;
import com.minesystem.tasks.Step;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Verifies 0.15.227 main-chat {@code pack_route(action="plan")} relaunch decisions,
 * shorter followup retry cooldown, schema/policy separation, and workflow guidance.
 */
class PackPlanningRelaunchControllerTest {

    private static GoalSet goalSet() {
        GoalSet set = new GoalSet();
        set.id = "cnh-test";
        BaseGoal g1 = new BaseGoal();
        g1.id = "g1";
        g1.title = "燧石起步";
        set.nodes.add(g1);
        BaseGoal g2 = new BaseGoal();
        g2.id = "g2";
        g2.title = "机械动力";
        g2.requires.add("g1");
        set.nodes.add(g2);
        return set;
    }

    private static PackRouteStore.Snapshot currentRoute(GoalSet set, boolean paused) {
        return new PackRouteStore.Snapshot("主线路线摘要", PackRouteTool.fingerprint(set), "rev-1", paused);
    }

    private static Quest aiQuest(String setId, String goalId, boolean done) {
        Quest q = new Quest("q_" + goalId, "阶段任务-" + goalId, "", "ai", "");
        q.goalSetId = setId;
        q.goalId = goalId;
        Step s = new Step("s1", "collect", "minecraft:flint", 4, "");
        if (done) {
            s.progress = 4;
            s.status = Step.DONE;
        }
        q.steps.add(s);
        if (done) q.doneAt = 100L;
        return q;
    }

    @Test
    void requestPlanningDecisionCoversAllGuardsAndHappyPath(@TempDir Path dir) throws Exception {
        CompanionState state = CompanionState.load(dir.resolve("slot").toFile());
        GoalSet set = goalSet();
        state.goals().goalSetId = set.id;
        PackRouteStore.Snapshot saved = currentRoute(set, false);

        // 1. Paused route refuses relaunch and reminds to ask user before resume
        String pausedRes = PackPlanningController.requestPlanning(
                state, set, currentRoute(set, true), List.of(), true, false, false, false, () -> {}, () -> true);
        assertTrue(pausedRes.contains("已暂停") && pausedRes.contains("resume"), pausedRes);

        // 2. Missing route triggers route analysis automatically when not running
        AtomicBoolean startedAnalysis = new AtomicBoolean();
        PackRouteStore.Snapshot emptyRoute = new PackRouteStore.Snapshot("", "", "rev-0", false);
        String missingRes = PackPlanningController.requestPlanning(
                state, set, emptyRoute, List.of(), true, false, false, false,
                () -> startedAnalysis.set(true), () -> true);
        assertTrue(startedAnalysis.get());
        assertTrue(missingRes.contains("已自动启动后台路线分析"), missingRes);

        // 3. Planning already busy returns concise busy notice
        String busyRes = PackPlanningController.requestPlanning(
                state, set, saved, List.of(), true, false, true, false, () -> {}, () -> true);
        assertTrue(busyRes.contains("后台规划轮已在运行中"), busyRes);

        // 4. Active incomplete AI guidance task refuses duplicate planning and instructs abandon first
        Quest active = aiQuest(set.id, "g1", false);
        String activeRes = PackPlanningController.requestPlanning(
                state, set, saved, List.of(active), true, false, false, false, () -> {}, () -> true);
        assertTrue(activeRes.contains(active.title) && activeRes.contains(active.id) && activeRes.contains("abandon_quest"), activeRes);

        // 5. Happy path when no active task exists (e.g. previous planning stalled or task was abandoned)
        AtomicBoolean startedPlanning = new AtomicBoolean();
        String okRes = PackPlanningController.requestPlanning(
                state, set, saved, List.of(), true, false, false, false, () -> {},
                () -> { startedPlanning.set(true); return true; });
        assertTrue(startedPlanning.get());
        assertTrue(okRes.contains("已重新拉起后台规划轮"), okRes);

        // 6. Model unavailable returns error
        String noModel = PackPlanningController.requestPlanning(
                state, set, saved, List.of(), false, false, false, false, () -> {}, () -> true);
        assertTrue(noModel.startsWith("Error:"), noModel);

        // 7. Done guidance task on current selected goal whose FTB node is not yet completed explains clearly
        state.goals().routeGoalId = "g1";
        Quest done = aiQuest(set.id, "g1", true);
        String doneWaiting = PackPlanningController.requestPlanning(
                state, set, saved, List.of(done), true, false, false, false, () -> {}, () -> true);
        assertTrue(doneWaiting.contains("已完成") && doneWaiting.contains("FTB"), doneWaiting);
    }

    @Test
    void followupRetryGateUsesShortCooldownWhileDefaultGateKeepsFiveMinutes() {
        var defaultGate = new PackPlanningController.Gate();
        assertTrue(defaultGate.claim("k", true, false, false, 100));
        defaultGate.finish("k", 100, false);
        assertFalse(defaultGate.claim("k", true, false, false, 300_099));
        assertTrue(defaultGate.claim("k", true, false, false, 300_100));

        var followupGate = new PackPlanningController.Gate(PackPlanningController.FOLLOWUPS_RETRY_MS);
        assertEquals(20_000L, PackPlanningController.FOLLOWUPS_RETRY_MS);
        assertTrue(followupGate.claim("k", true, false, false, 100));
        followupGate.finish("k", 100, false);
        assertFalse(followupGate.claim("k", true, false, false, 20_099));
        assertTrue(followupGate.claim("k", true, false, false, 20_100));
    }

    @Test
    void packRouteSchemaExposesPlanWhilePrivateAnalysisPolicyStaysClosed(@TempDir Path dir) throws Exception {
        JsonObject schema = new PackRouteTool().parametersSchema();
        JsonArray actions = schema.getAsJsonObject("properties").getAsJsonObject("action").getAsJsonArray("enum");
        assertTrue(actions.toString().contains("\"plan\""), actions.toString());

        JsonObject planArgs = new JsonObject();
        planArgs.addProperty("action", "plan");
        assertFalse(PackAnalysisPolicy.permits("pack_route", planArgs),
                "private route analysis must not permit action=plan");
        assertFalse(PackPlanningController.permitsPlanningTool("pack_route", planArgs),
                "background planning itself must not permit action=plan");

        CompanionState state = CompanionState.load(dir.resolve("slot").toFile());
        GoalSet set = goalSet();
        String insideAnalysis = PackRouteTool.withAnalysisSession(() -> PackRouteTool.execute(state, set, planArgs));
        assertTrue(insideAnalysis.startsWith("Error:") && insideAnalysis.contains("main chat"), insideAnalysis);

        assertTrue(GoalGuidanceSkill.WORKFLOW.contains("pack_route(action=plan)"), GoalGuidanceSkill.WORKFLOW);
    }
}
