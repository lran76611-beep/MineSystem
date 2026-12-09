package com.minesystem.goals;

import com.minesystem.state.CompanionState;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import java.nio.file.Path;
import java.util.List;

/** A two-chapter pack shared by the three-step route analysis tests. */
final class RouteFixture {
    static final String C1 = "CHAPTER_START_0001", C2 = "CHAPTER_LATE_0002";
    static final String G1 = "GOAL_WOOD_000000001", G2 = "GOAL_IRON_000000002", G3 = "GOAL_BOSS_000000003";

    final CompanionState state;
    final GoalSet set;

    RouteFixture(Path dir) {
        state = CompanionState.load(dir.toFile());
        set = new GoalSet();
        set.id = "ROUTE_FIXTURE";
        set.chapters.add(new GoalSet.Chapter(C1, "开局", 0));
        set.chapters.add(new GoalSet.Chapter(C2, "后期", 1));
        set.nodes.add(goal(G1, "砍树", C1));
        set.nodes.add(goal(G2, "铁器时代", C1, G1));
        set.nodes.add(goal(G3, "击败首领", C2, G2));
        state.setGoals(new GoalProgress(set.id));
    }

    private static BaseGoal goal(String id, String title, String chapter, String... requires) {
        BaseGoal goal = new BaseGoal();
        goal.id = id;
        goal.title = title;
        goal.chapter = chapter;
        goal.requires.addAll(List.of(requires));
        return goal;
    }

    PackRouteSections.Graph graph() { return PackRouteTool.graphFor(set); }

    static JsonArray array(String... values) {
        JsonArray out = new JsonArray();
        for (String value : values) out.add(value);
        return out;
    }

    /** Step 1 in the model's aliases: c1 is the start chapter, c2 the late one, g1..g3 in order. */
    static JsonObject structureAliases() {
        JsonObject roles = new JsonObject();
        roles.addProperty("c1", "主线");
        roles.addProperty("c2", "主线");
        JsonObject first = new JsonObject();
        first.addProperty("name", "开局起步");
        first.add("chapters", array("c1"));
        first.addProperty("end_goal", "g2");
        first.addProperty("note", "先砍树做工具，再进入铁器时代，为后面的首领战准备装备。");
        JsonObject second = new JsonObject();
        second.addProperty("name", "首领");
        second.add("chapters", array("c2"));
        second.addProperty("end_goal", "g3");
        second.addProperty("note", "带着铁器装备去击败首领，这是整条路线的收尾。");
        JsonObject args = new JsonObject();
        args.add("roles", roles);
        JsonArray stages = new JsonArray();
        stages.add(first);
        stages.add(second);
        args.add("stages", stages);
        return args;
    }

    static JsonObject mainLineAliases() {
        JsonObject args = new JsonObject();
        args.add("main_path", array("g1", "g2", "g3"));
        args.addProperty("main_path_note", "砍树之后做铁器，最后挑战首领，三步一条线。");
        args.addProperty("opening", "进入世界先砍树，做出木镐和工作台，然后找铁矿。");
        return args;
    }

    static JsonObject notesArgs() {
        JsonObject args = new JsonObject();
        args.addProperty("overview", "一个很小的测试整合包，两章三个目标，从生存起步到击败首领。");
        args.addProperty("bottlenecks", "铁器是唯一的瓶颈，找不到铁矿就无法继续推进。");
        args.addProperty("optional", "无，这个整合包没有支线，所有章节都在主线上。");
        args.addProperty("risks", "首领的难度未知，目标图里没有写装备要求。");
        return args;
    }
}
