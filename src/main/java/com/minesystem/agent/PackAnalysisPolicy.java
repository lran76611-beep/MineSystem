package com.minesystem.agent;

import com.google.gson.JsonObject;
import java.util.Set;

/** Planning permissions are narrower than either player-requested work or quest authority. */
public final class PackAnalysisPolicy {
    private PackAnalysisPolicy() {}

    static String continuationInstruction(com.minesystem.goals.PackRouteTool.PrivateContinuation progress) {
        return "这是同一 private analysis 的强制续行，continue the same private analysis；不得等待、结束或另起 analysis_token。"
                + "分析进度 " + progress.inspectedRecords() + "/" + progress.totalRecords()
                + (progress.readyToSave() ? "，所有栏目已填写；" : "，还有栏目未填写；")
                + "下一次 pack_route 调用严格遵循 next_call=" + progress.nextCall()
                + "。读完一章就用 write_chapter 写这一章；所有章节写完后 write_overview；全部栏目都有内容后才 finish，不得略过检查或将未完成的分析当作成功。";
    }

    /**
     * The one pack rule every conversation needs, in the system prompt: in a modded pack the game's own
     * data outranks wiki memory. Kept short; how the route analysis runs is not here (see ROUTE_RULES).
     */
    public static final String KNOWLEDGE_RULES = "这可能是魔改整合包（连工作台/熔炉/工具都可能改配方）：要说具体合成原料或做法时，"
            + "本对话未核实的一律先调 find_recipes，严禁按原版默认直答；Wiki/百科只作线索，查不到不等于不存在。";

    /** Concise route tool rules for ordinary chat (3-step analysis runs in background via PackRouteAnalyzer). */
    public static final String ROUTE_RULES = "整合包发展路线（非人格故事）：action=read 查看已保存路线（加 chapter 查单章）；无有效路线且未暂停时 begin 一次触发后台分析并结束本轮，analysis_running=true 时告知稍候勿轮询。"
            + "用户要求安排/补发新任务、后台规划未出新任务、或放弃旧任务后需要重排时，优先调 action=plan 重新拉起后台规划并告知稍候，勿在主对话手动查全包或手建引导任务。"
            + "仅无当前目标时可用 select 选已解锁未完成目标；已有未完成目标即使暂时锁定也不覆盖。"
            + "pause 后停止自动分析与规划，仅用户明确要求时 resume；edit/delete/pause/resume 需传 read 返回的 revision。";

    private static final Set<String> READS = Set.of("query_goals", "query_quests", "find_recipes",
            "item_info", "list_items", "list_inventory", "pack_info");
    private static final Set<String> PLANNING = Set.of("read", "begin", "inspect", "write_chapter", "write_overview", "finish", "select");

    public static boolean permits(String name, JsonObject args) {
        if (name == null || args == null) return false;
        if (READS.contains(name)) return true;
        if (!"pack_route".equals(name)) return false;
        if (!args.has("action")) return true;
        var value = args.get("action");
        return value.isJsonPrimitive() && value.getAsJsonPrimitive().isString()
                && PLANNING.contains(value.getAsString().trim());
    }

    static final String STALLED = "自动路线分析重复调用同一路线请求且结果未推进，已停止本轮以避免继续消耗请求；未完成的分析未保存。可稍后要求继续分析，已有路线、目标和进度未被重置。";


    static final String NO_PROGRESS = "私有路线分析连续结束但栏目没有推进，已安全停止；已写好的栏目保留，下次从缺的部分接着做。已有路线、目标和进度未被重置。";
    /** Counts identical observations, not total pages, and lives only for one automatic turn. */
    static final class ProgressGuard {
        private record Observation(JsonObject args, String digest) {}
        private final java.util.Map<Observation, Integer> repeats = new java.util.HashMap<>();

        boolean repeated(String name, JsonObject args, String result) {
            if (!"pack_route".equals(name)) return false;
            JsonObject normalized = args == null ? new JsonObject() : args.deepCopy();
            if (args == null) normalized.addProperty("_unreadable", true);
            else if (!normalized.has("action")) normalized.addProperty("action", "read");
            else if (normalized.get("action").isJsonPrimitive()
                    && normalized.getAsJsonPrimitive("action").isString())
                normalized.addProperty("action", normalized.get("action").getAsString().trim());
            try {
                String digest = java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                        .digest((result == null ? "" : result).getBytes(java.nio.charset.StandardCharsets.UTF_8)));
                return repeats.merge(new Observation(normalized, digest), 1, Integer::sum) >= 3;
            } catch (java.security.NoSuchAlgorithmException impossible) {
                throw new IllegalStateException(impossible);
            }
        }
    }
}
