package com.minesystem.goals;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import java.util.List;

/** Valid pack_route arguments for the sectioned analysis protocol, shared by route tests. */
public final class PackRouteSectionArgs {
    private PackRouteSectionArgs() { }

    public static JsonObject routeArgs(String action, String token) {
        JsonObject args = new JsonObject();
        args.addProperty("action", action);
        if (token != null) args.addProperty("analysis_token", token);
        return args;
    }

    public static JsonObject inspectArgs(String token, String chapter, int offset, int limit) {
        JsonObject args = routeArgs("inspect", token);
        args.addProperty("chapter", chapter);
        args.addProperty("offset", offset);
        args.addProperty("limit", limit);
        return args;
    }

    public static JsonObject chapterArgs(String token, String chapter, List<String> milestones) {
        JsonObject args = routeArgs("write_chapter", token);
        args.addProperty("chapter", chapter);
        args.addProperty("role", "主线");
        args.addProperty("role_reason", "合成测试：本章承担主要推进");
        args.add("prerequisite_ids", new JsonArray());
        args.addProperty("prerequisites", "无前置：这是合成测试的起点章节");
        JsonArray ids = new JsonArray();
        for (String id : milestones) ids.add(id);
        args.add("milestones", ids);
        args.addProperty("unlocks", "合成测试：完成后解锁下一阶段");
        args.addProperty("difficulties", "无：合成测试章节没有难点");
        return args;
    }

    public static JsonObject overviewArgs(String token, List<String> chapters, String goal) {
        JsonObject args = routeArgs("write_overview", token);
        args.addProperty("overview", "synthetic complete route based on the full graph");
        JsonArray stages = new JsonArray();
        JsonObject stage = new JsonObject();
        stage.addProperty("name", "合成阶段");
        JsonArray ids = new JsonArray();
        for (String id : chapters) ids.add(id);
        stage.add("chapters", ids);
        stage.addProperty("end_goal", goal);
        stage.addProperty("note", "合成测试阶段说明");
        stages.add(stage);
        args.add("stages", stages);
        JsonArray path = new JsonArray();
        path.add(goal);
        args.add("main_path", path);
        for (String field : List.of("main_path_note", "opening", "bottlenecks", "optional", "risks"))
            args.addProperty(field, "合成测试：" + field + " 的具体内容");
        return args;
    }
}
