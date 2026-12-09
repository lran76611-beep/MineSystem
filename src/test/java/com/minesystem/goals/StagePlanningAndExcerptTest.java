package com.minesystem.goals;

import com.minesystem.state.CompanionState;
import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class StagePlanningAndExcerptTest {
    @TempDir
    Path temp;

    @AfterEach
    void cleanupRegistry() {
        GoalRegistry.clearInjected();
    }

    private static BaseGoal goal(GoalSet set, String id, String title, String chapter, String... requires) {
        BaseGoal g = new BaseGoal();
        g.id = id;
        g.title = title;
        g.chapter = chapter;
        g.requires = new ArrayList<>(List.of(requires));
        set.nodes.add(g);
        return g;
    }

    private static JsonObject step(String type, String target, int amount, boolean consume, String desc) {
        JsonObject s = new JsonObject();
        s.addProperty("type", type);
        s.addProperty("target", target);
        s.addProperty("amount", amount);
        s.addProperty("consume", consume);
        s.addProperty("desc", desc);
        return s;
    }

    private static JsonObject nextGoalEntry(String goalId, String summary, String title, JsonArray steps) {
        JsonObject entry = new JsonObject();
        entry.addProperty("goal_id", goalId);
        entry.addProperty("route_summary", summary);
        entry.addProperty("title", title);
        entry.add("steps", steps);
        return entry;
    }

    private CompanionState stateWithPackAndDraft(String dirName, GoalSet set, PackRouteDraft.Structure structure,
                                                 PackRouteDraft.MainLine mainLine, PackRouteDraft.Notes notes) throws Exception {
        GoalRegistry.inject(Map.of(set.id, new Gson().toJson(set)));
        CompanionState state = CompanionState.load(temp.resolve(dirName).toFile());
        state.setGoals(new GoalProgress(set.id));
        state.saveWorld();
        String fp = PackRouteTool.fingerprint(set);
        String rev = PackRouteTool.store(state).snapshot().revision();
        assertTrue(PackRouteTool.store(state).update(rev, "1. 路线", fp, false));

        PackRouteSections.Graph graph = PackRouteTool.graphFor(set);
        PackRouteDraft draft = new PackRouteDraft(fp);
        PackRouteMap map = PackRouteMap.build(set, graph);
        if (structure != null && mainLine != null && notes != null) {
            JsonObject sArgs = new JsonObject();
            JsonObject roles = new JsonObject();
            structure.roles().forEach(roles::addProperty);
            sArgs.add("roles", roles);
            JsonArray stages = new JsonArray();
            for (PackRouteDraft.Stage stage : structure.stages()) {
                JsonObject st = new JsonObject();
                st.addProperty("name", stage.name());
                JsonArray chs = new JsonArray();
                stage.chapters().forEach(chs::add);
                st.add("chapters", chs);
                st.addProperty("end_goal", stage.endGoal());
                st.addProperty("note", stage.note());
                stages.add(st);
            }
            sArgs.add("stages", stages);
            assertEquals(List.of(), draft.write(1, graph, sArgs));

            JsonObject mArgs = new JsonObject();
            JsonArray mp = new JsonArray();
            mainLine.mainPath().forEach(mp::add);
            mArgs.add("main_path", mp);
            mArgs.addProperty("main_path_note", mainLine.note());
            mArgs.addProperty("opening", mainLine.opening());
            assertEquals(List.of(), draft.write(2, graph, mArgs));

            JsonObject nArgs = new JsonObject();
            nArgs.addProperty("overview", notes.overview());
            nArgs.addProperty("bottlenecks", notes.bottlenecks());
            nArgs.addProperty("optional", notes.optional());
            nArgs.addProperty("risks", notes.risks());
            assertEquals(List.of(), draft.write(3, graph, nArgs));

            draft.save(state.worldDir());
        } else {
            // Use RouteFixture-compatible draft helper if not provided
            assertNotNull(map);
        }
        return state;
    }

    @Test
    void goalGuidanceAcceptsFourNextGoalsAndRejectsFive() throws Exception {
        GoalSet set = new GoalSet();
        set.id = "five-point-pack";
        set.title = "Five Point Pack";
        set.chapters.add(new GoalSet.Chapter("c1", "开局", 0));
        goal(set, "g1", "目标1", "c1");
        goal(set, "g2", "目标2", "c1", "g1");
        goal(set, "g3", "目标3", "c1", "g2");
        goal(set, "g4", "目标4", "c1", "g3");
        goal(set, "g5", "目标5", "c1", "g4");
        goal(set, "g6", "目标6", "c1", "g5");

        CompanionState state = stateWithPackAndDraft("five-point", set, null, null, null);

        JsonArray nextFour = new JsonArray();
        for (int i = 2; i <= 5; i++) {
            JsonArray steps = new JsonArray();
            steps.add(step("collect", "minecraft:oak_planks", i, false, "步骤" + i));
            nextFour.add(nextGoalEntry("g" + i, "计划" + i, "任务" + i, steps));
        }

        JsonObject saveFour = new JsonObject();
        saveFour.addProperty("action", "save");
        saveFour.addProperty("goal_id", "g1");
        saveFour.addProperty("route_summary", "先做目标1");
        saveFour.add("next_goals", nextFour);

        String okReceipt = GoalGuidanceSkill.save(state, saveFour);
        assertTrue(okReceipt.startsWith("路线摘要已保存。"), okReceipt);
        assertTrue(okReceipt.contains("queued_goals=g2,g3,g4,g5"), okReceipt);
        assertEquals(4, state.goals().plannedQueueSnapshot().size());
        assertEquals(4, GoalProgress.MAX_PLANNED_QUEUE);

        JsonArray nextFive = new JsonArray();
        for (int i = 2; i <= 6; i++) {
            JsonArray steps = new JsonArray();
            steps.add(step("collect", "minecraft:oak_planks", i, false, "步骤" + i));
            nextFive.add(nextGoalEntry("g" + i, "计划" + i, "任务" + i, steps));
        }
        JsonObject saveFive = new JsonObject();
        saveFive.addProperty("action", "save");
        saveFive.addProperty("goal_id", "g1");
        saveFive.addProperty("route_summary", "先做目标1");
        saveFive.add("next_goals", nextFive);

        String errReceipt = GoalGuidanceSkill.save(state, saveFive);
        assertTrue(errReceipt.startsWith("Error: next_goals supports at most 4"), errReceipt);
        assertEquals(4, state.goals().plannedQueueSnapshot().size(), "rejected save must not mutate queue");
    }

    @Test
    void planningBriefAndContinuationInjectTopRouteExcerptWhenDraftSaved() throws Exception {
        RouteFixture fixture = new RouteFixture(temp.resolve("route-excerpt"));
        GoalRegistry.inject(Map.of(fixture.set.id, new Gson().toJson(fixture.set)));
        fixture.state.saveWorld();
        String fp = PackRouteTool.fingerprint(fixture.set);
        String rev = PackRouteTool.store(fixture.state).snapshot().revision();
        assertTrue(PackRouteTool.store(fixture.state).update(rev, "1. 路线", fp, false));

        PackRouteSections.Graph graph = fixture.graph();
        PackRouteMap map = PackRouteMap.build(fixture.set, graph);
        PackRouteDraft draft = new PackRouteDraft(fp);
        assertEquals(List.of(), draft.write(1, graph, map.toReal(RouteFixture.structureAliases())));
        assertEquals(List.of(), draft.write(2, graph, map.toReal(RouteFixture.mainLineAliases())));
        assertEquals(List.of(), draft.write(3, graph, RouteFixture.notesArgs()));
        draft.save(fixture.state.worldDir());

        PlanningBrief.Reader reader = (name, args) -> "ok:" + name;

        String brief = PlanningBrief.build(fixture.state, fixture.set, List.of(), List.of(), reader);
        String heading = "## 首轮路线导航（当前阶段、主线关键点与开局指引，规划以它为骨架）";
        assertTrue(brief.contains(heading), brief);
        assertTrue(brief.contains("【当前阶段】开局起步"), brief);
        assertTrue(brief.contains("【主线接下来】"), brief);
        assertTrue(brief.contains("【开局指引】"), brief);
        assertTrue(brief.indexOf("## 进度") < brief.indexOf(heading), "route excerpt should follow 进度");
        assertTrue(brief.indexOf(heading) < brief.indexOf("## 现有任务与追踪状态"), "route excerpt should be near the top");

        // Continuation brief with previous goal G1 completed
        fixture.state.goals().routeGoalId = RouteFixture.G1;
        fixture.state.goals().routeSummary = "先砍树";
        fixture.state.goals().completeIfFirst(RouteFixture.G1);

        String contBrief = PlanningBrief.buildContinuation(fixture.state, fixture.set, List.of(), List.of(), reader);
        assertTrue(contBrief.contains(heading), contBrief);
        assertTrue(contBrief.contains("【当前阶段】开局起步"), contBrief);
        assertTrue(contBrief.contains("【主线接下来】"), contBrief);
        assertTrue(contBrief.contains("【开局指引】"), contBrief);
        assertTrue(contBrief.indexOf("## 进度") < contBrief.indexOf(heading));
        assertTrue(contBrief.indexOf(heading) < contBrief.indexOf("## 上一段（已完成）"));
    }

    @Test
    void routeExcerptKeepsOpeningGuidanceVisibleThroughoutStageZeroEvenAtStartFour() {
        GoalSet set = new GoalSet();
        set.id = "opening-visibility";
        set.chapters.add(new GoalSet.Chapter("c1", "开局章", 0));
        set.chapters.add(new GoalSet.Chapter("c2", "进阶章", 1));
        goal(set, "g1", "目标1", "c1");
        goal(set, "g2", "目标2", "c1", "g1");
        goal(set, "g3", "目标3", "c1", "g2");
        goal(set, "g4", "目标4", "c1", "g3");
        goal(set, "g5", "目标5", "c1", "g4");
        goal(set, "g6", "目标6", "c2", "g5");

        PackRouteSections.Graph graph = PackRouteTool.graphFor(set);
        PackRouteDraft draft = new PackRouteDraft("fp");
        JsonObject sArgs = new JsonObject();
        JsonObject roles = new JsonObject();
        roles.addProperty("c1", "主线");
        roles.addProperty("c2", "主线");
        sArgs.add("roles", roles);
        JsonArray stages = new JsonArray();
        JsonObject st1 = new JsonObject();
        st1.addProperty("name", "第一阶段");
        JsonArray ch1 = new JsonArray();
        ch1.add("c1");
        st1.add("chapters", ch1);
        st1.addProperty("end_goal", "g5");
        st1.addProperty("note", "开局阶段说明，需要足够长才能通过字段校验。");
        stages.add(st1);
        JsonObject st2 = new JsonObject();
        st2.addProperty("name", "第二阶段");
        JsonArray ch2 = new JsonArray();
        ch2.add("c2");
        st2.add("chapters", ch2);
        st2.addProperty("end_goal", "g6");
        st2.addProperty("note", "进阶阶段说明，需要足够长才能通过字段校验。");
        stages.add(st2);
        sArgs.add("stages", stages);
        assertEquals(List.of(), draft.write(1, graph, sArgs));

        JsonObject mArgs = new JsonObject();
        JsonArray mp = new JsonArray();
        for (String id : List.of("g1", "g2", "g3", "g4", "g5", "g6")) mp.add(id);
        mArgs.add("main_path", mp);
        mArgs.addProperty("main_path_note", "从目标1一路推进到目标6，形成完整的测试主线路径。");
        mArgs.addProperty("opening", "开局先完成前五个起步目标，再进入进阶章节。");
        assertEquals(List.of(), draft.write(2, graph, mArgs));

        JsonObject nArgs = new JsonObject();
        nArgs.addProperty("overview", "这是一个用于测试开局指引可见性的六节点测试整合包，包含两个章节。");
        nArgs.addProperty("bottlenecks", "目标5是进入进阶章节前的主要过渡节点，需要提前准备材料。");
        nArgs.addProperty("optional", "无可选支线，这个测试整合包里的所有章节都在主线上。");
        nArgs.addProperty("risks", "无额外风险，目标图里没有隐藏的战斗或时间限制。");
        assertEquals(List.of(), draft.write(3, graph, nArgs));

        String excerptAtStart4 = draft.excerpt(graph, "g5", id -> List.of("g1", "g2", "g3", "g4").contains(id), 8);
        assertNotNull(excerptAtStart4);
        assertTrue(excerptAtStart4.contains("【开局指引】"), excerptAtStart4);
        assertTrue(excerptAtStart4.contains("【当前阶段】第一阶段"), excerptAtStart4);
    }

    @Test
    void candidateChainWalksFiveHopsAndBridgesIntoNextMainLineChapter() throws Exception {
        GoalSet set = new GoalSet();
        set.id = "chain-and-bridge";
        set.chapters.add(new GoalSet.Chapter("c1", "第一章", 0));
        set.chapters.add(new GoalSet.Chapter("c_opt", "支线章", 1));
        set.chapters.add(new GoalSet.Chapter("c2", "第二章", 2));
        goal(set, "g1", "节点1", "c1");
        goal(set, "g2", "节点2", "c1", "g1");
        goal(set, "g3", "节点3", "c1", "g2");
        goal(set, "g4", "节点4", "c1", "g3");
        goal(set, "g5", "节点5", "c1", "g4");
        goal(set, "g6", "节点6", "c1", "g5");
        goal(set, "opt1", "支线节点", "c_opt", "g6");
        goal(set, "c2_entry", "二章入口", "c2", "g6");
        goal(set, "c2_next", "二章第二步", "c2", "c2_entry");
        goal(set, "c2_third", "二章第三步", "c2", "c2_next");

        GoalProgress progress = new GoalProgress(set.id);
        List<BaseGoal> fiveHops = PlanningBrief.candidateChain(set, progress, "c1");
        assertEquals(List.of("g1", "g2", "g3", "g4", "g5", "g6"),
                fiveHops.stream().map(g -> g.id).toList(),
                "3-arg candidateChain should walk 5 hops from g1 through g6");

        // Now complete g1..g5 so c1 only has 1 node left (g6), and bridge across c_opt (支线) into c2 (主线)
        for (String done : List.of("g1", "g2", "g3", "g4", "g5")) {
            progress.completeIfFirst(done);
        }
        PackRouteDraft.Structure structure = new PackRouteDraft.Structure(
                Map.of("c1", "主线", "c_opt", "支线", "c2", "主线"),
                List.of(
                        new PackRouteDraft.Stage("阶段一", List.of("c1", "c_opt"), "g6", "第一阶段说明"),
                        new PackRouteDraft.Stage("阶段二", List.of("c2"), "c2_third", "第二阶段说明")
                ));
        List<BaseGoal> bridged = PlanningBrief.candidateChain(set, progress, "c1", structure);
        assertEquals(List.of("g6", "c2_entry", "c2_next", "c2_third"),
                bridged.stream().map(g -> g.id).toList(),
                "4-arg candidateChain should bridge from c1 into the next 主线 chapter c2, skipping 支线 c_opt");
    }
}
