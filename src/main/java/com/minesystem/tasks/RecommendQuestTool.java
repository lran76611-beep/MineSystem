package com.minesystem.tasks;

import com.minesystem.agent.Tool;
import com.minesystem.affinity.AdvicePublication;
import com.google.gson.*;
import java.util.function.Supplier;

/** Explicit recommendation, not an origin flag on ordinary task creation. */
public final class RecommendQuestTool implements Tool {
    private final Supplier<QuestStore> store;
    public RecommendQuestTool() { this(QuestStore::forCurrentWorld); }
    public RecommendQuestTool(Supplier<QuestStore> store) { this.store = store; }
    @Override public String name() { return "recommend_quest"; }
    @Override public String description() {
        return "明确建议玩家尝试一个现有、可执行且未完成的任务。先用 query_quests 核实 ID。"
                + "只在你确实提出建议时使用；仅按玩家要求创建或查询任务不需要此工具。"
                + "建议会附在最终回复中，成功发布才登记来源；不改变任务进度，不领取奖励。";
    }
    @Override public JsonObject parametersSchema() {
        JsonObject out = new JsonObject(); out.addProperty("type", "object");
        JsonObject props = new JsonObject(), id = new JsonObject(); id.addProperty("type", "string");
        props.add("quest_id", id); out.add("properties", props);
        JsonArray required = new JsonArray(); required.add("quest_id"); out.add("required", required); return out;
    }
    @Override public String execute(JsonObject args) {
        if (AdvicePublication.currentState() == null) return "Error: recommendation requires an active conversational turn.";
        if (args == null || !args.has("quest_id") || !args.get("quest_id").isJsonPrimitive()
                || !args.getAsJsonPrimitive("quest_id").isString()) return "Error: quest_id is required.";
        QuestStore current = store.get();
        Quest quest = current == null ? null : current.get(args.get("quest_id").getAsString());
        if (quest == null || !quest.unlockedBy(current.list()) || !AdvicePublication.recommendQuest(quest))
            return "Error: recommend only an existing unlocked unfinished task.";
        return "任务建议已暂存，将随本轮成功的最终回复明确发布。";
    }
}
