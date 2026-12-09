package com.minesystem.goals;

import com.minesystem.agent.Tool;
import com.minesystem.affinity.AdvicePublication;
import com.google.gson.*;

/** Explicit advice publication; never selects, completes or otherwise changes a goal. */
public final class RecommendGoalTool implements Tool {
    @Override public String name() { return "recommend_goal"; }
    @Override public String description() {
        return "明确建议玩家接下来推进当前目标线的一个已解锁目标或未选择的分支。先用 query_goals 核实 ID。"
                + "建议会附在本轮最终回复中；只有成功发布才记录。不切换目标、不代替玩家选择，不改变完成进度。"
                + "每轮只保留最后一个建议；不要仅为增加好感而调用。";
    }
    @Override public JsonObject parametersSchema() {
        JsonObject schema = new JsonObject(); schema.addProperty("type","object");
        JsonObject properties = new JsonObject();
        for (String key : new String[]{"goal_set_id","goal_id"}) {
            JsonObject value = new JsonObject(); value.addProperty("type","string"); properties.add(key,value);
        }
        schema.add("properties",properties); JsonArray required = new JsonArray();
        required.add("goal_set_id"); required.add("goal_id"); schema.add("required",required); return schema;
    }
    @Override public String execute(JsonObject args) {
        return AdvicePublication.recommendGoal(text(args,"goal_set_id"),text(args,"goal_id"));
    }
    private static String text(JsonObject args, String key) {
        if (args == null || !args.has(key) || !args.get(key).isJsonPrimitive()
                || !args.getAsJsonPrimitive(key).isString()) return "";
        return args.get(key).getAsString();
    }
}
