package com.minesystem.goals;

import com.minesystem.knowledge.ReceiptText;
import com.minesystem.llm.LlmClient;
import com.minesystem.llm.ToolArguments;
import com.minesystem.state.CompanionState;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.mojang.logging.LogUtils;
import org.slf4j.Logger;

import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;

/**
 * The pack route analysis, driven by code in three steps (docs/HANDOFF_ROUTE_THREE_STEPS.md).
 *
 * <p>The earlier analysis was a model-driven tool loop: it paged through the goals ten at a time and wrote a
 * section per chapter, which on a 2,272-goal pack meant about 270 requests in a row and half an hour or more.
 * Here code sends the whole graph once, as a compact map, and asks for the route in three small steps in one
 * conversation: the structure, the main line, the notes. Each answer is one forced tool call, validated and
 * saved before the next step is asked for.
 *
 * <p>Every step is far below the output limit, and every step has at most {@link #ATTEMPTS} tries: a reply cut
 * off at the limit, a reply that breaks a rule, or a failed request is retried with the reason, and after the
 * last try the run stops and says why. It never retries on its own beyond that; the caller decides when to
 * run again, and a new run starts at the first missing step.
 *
 * <p>One request at a time, never in parallel: not every provider allows concurrent requests.
 */
public final class PackRouteAnalyzer {
    private static final Logger LOGGER = LogUtils.getLogger();
    public static final int ATTEMPTS = 3;
    static final long NETWORK_RETRY_DELAY_MS = 4_000L;
    static final String[] TOOLS = {"route_structure", "route_main_line", "route_notes"};

    /** What the run is doing; read by the goals page and by the notices. */
    public enum Phase { MAP, STEP, SAVING, DONE, FAILED, CANCELLED }

    /**
     * A snapshot of the run for display. {@code step} is 1-3 while a step is being asked for, {@code attempt}
     * its try; {@code since} is when the current request was sent; {@code failure} is set when it stopped.
     */
    public record Progress(Phase phase, int step, int attempt, int stepsDone, long startedAt, long since,
                           int chapters, int goals, String failure) { }

    /** The outcome for the caller: whether the route was saved, and how the run ended. */
    public record Outcome(Phase phase, boolean saved, String failure) { }

    /** One forced-tool request; the real one wraps {@link LlmClient#chatForcing}. */
    public interface Model {
        LlmClient.ChatResult call(List<JsonObject> messages, List<JsonObject> tools, String toolName) throws Exception;
    }

    private static volatile CompanionState progressOwner;
    private static volatile Progress progress;

    /** The latest run's progress for this state, or null when none ran this session. */
    public static Progress progress(CompanionState state) {
        Progress current = progress;
        return state != null && state == progressOwner ? current : null;
    }

    private final CompanionState state;
    private final GoalSet set;
    private final BooleanSupplier current;
    private final Model model;
    private final Runnable cancelRequest;
    private final java.util.function.Consumer<String> notifier;
    private volatile boolean cancelled;
    private long startedAt;

    public PackRouteAnalyzer(CompanionState state, GoalSet set, BooleanSupplier current, Model model, Runnable cancelRequest,
                             java.util.function.Consumer<String> notifier) {
        this.notifier = notifier == null ? text -> { } : notifier;
        this.state = state;
        this.set = set;
        this.current = current == null ? () -> true : current;
        this.model = model;
        this.cancelRequest = cancelRequest == null ? () -> { } : cancelRequest;
    }

    /** Stops the run: the request in flight is aborted and nothing more is asked for. */
    public void cancel() {
        cancelled = true;
        try { cancelRequest.run(); } catch (RuntimeException ignored) { }
    }

    private boolean live() {
        return !cancelled && !Thread.currentThread().isInterrupted() && current.getAsBoolean();
    }

    private void publish(Phase phase, int step, int attempt, int done, int chapters, int goals, String failure) {
        progressOwner = state;
        progress = new Progress(phase, step, attempt, done, startedAt, System.currentTimeMillis(), chapters, goals, failure);
    }

    /** Runs the analysis to its end on the calling thread. */
    public Outcome run() {
        startedAt = System.currentTimeMillis();
        if (state == null || set == null) return new Outcome(Phase.FAILED, false, t("noGraph"));
        PackRouteSections.Graph graph = PackRouteTool.graphFor(set);
        int chapters = graph.chapterIds().size(), goals = graph.goalTitles().size();
        publish(Phase.MAP, 0, 0, 0, chapters, goals, null);
        try {
            PackRouteStore.Snapshot route = PackRouteTool.store(state).snapshot();
            String fingerprint = PackRouteTool.fingerprint(set);
            PackRouteDraft draft = PackRouteDraft.load(state.worldDir(), fingerprint, graph);
            PackRouteMap map = PackRouteMap.build(set, graph);
            List<JsonObject> messages = new ArrayList<>();
            addUser(messages, RULES + "\n\n" + map.text());
            // Steps already saved are part of the conversation the later ones continue.
            for (int step = 1; step < draft.nextStep() || (draft.nextStep() == 0 && step <= PackRouteDraft.STEPS); step++)
                replaySaved(messages, map, draft, step);
            LOGGER.info("[minesystem] route analysis start: chapters={} goals={} map_chars={} resume_step={}",
                    chapters, goals, map.text().length(), draft.nextStep());
            while (draft.nextStep() != 0) {
                int step = draft.nextStep();
                String failure = runStep(step, messages, map, draft, graph, chapters, goals);
                if (failure != null) {
                    Phase end = cancelled || !current.getAsBoolean() ? Phase.CANCELLED : Phase.FAILED;
                    publish(end, step, ATTEMPTS, draft.stepsDone(), chapters, goals, end == Phase.FAILED ? failure : null);
                    LOGGER.info("[minesystem] route analysis stopped: step={} phase={} reason={}", step, end, failure);
                    return new Outcome(end, false, failure);
                }
            }
            if (!live()) return cancelledOutcome(draft, chapters, goals);
            publish(Phase.SAVING, 0, 0, PackRouteDraft.STEPS, chapters, goals, null);
            String summary = draft.render(graph, PackRouteDraft.MAX_RENDERED_SUMMARY);
            if (state.isReadOnly()) return fail(draft, chapters, goals, t("readOnly"));
            boolean saved = PackRouteTool.store(state).update(route.revision(), summary, fingerprint, false);
            if (!saved) return fail(draft, chapters, goals, t("revisionChanged"));
            // The route is saved: its reasoning has done its job and leaves the slot.
            draft.clearReasoning();
            try { draft.save(state.worldDir()); } catch (Exception ignored) { /* only the reasoning stays behind */ }
            PackRouteTool.notifyRouteSaved(state, set.id, fingerprint, summary);
            publish(Phase.DONE, 0, 0, PackRouteDraft.STEPS, chapters, goals, null);
            LOGGER.info("[minesystem] route analysis saved: chars={} seconds={}", summary.length(),
                    (System.currentTimeMillis() - startedAt) / 1000);
            return new Outcome(Phase.DONE, true, null);
        } catch (Exception failure) {
            String reason = t("unexpected", failure.getClass().getSimpleName());
            LOGGER.warn("[minesystem] route analysis failed: {}", failure.toString());
            publish(Phase.FAILED, 0, 0, 0, chapters, goals, reason);
            return new Outcome(Phase.FAILED, false, reason);
        }
    }

    private Outcome cancelledOutcome(PackRouteDraft draft, int chapters, int goals) {
        publish(Phase.CANCELLED, 0, 0, draft.stepsDone(), chapters, goals, null);
        return new Outcome(Phase.CANCELLED, false, null);
    }

    private Outcome fail(PackRouteDraft draft, int chapters, int goals, String reason) {
        publish(Phase.FAILED, 0, 0, draft.stepsDone(), chapters, goals, reason);
        return new Outcome(Phase.FAILED, false, reason);
    }

    /** One step, with up to {@link #ATTEMPTS} tries. Null when the step was written and saved; else why not. */
    private String runStep(int step, List<JsonObject> messages, PackRouteMap map, PackRouteDraft draft,
                           PackRouteSections.Graph graph, int chapters, int goals) {
        String toolName = TOOLS[step - 1];
        // All three tools are declared in fixed order on every step so steps 2 and 3 keep the cached prefix of the map.
        List<JsonObject> tools = allTools();
        addUser(messages, stepPrompt(step));
        String lastFailure = t("unknown");
        for (int attempt = 1; attempt <= ATTEMPTS; attempt++) {
            if (!live()) return t("cancelled");
            publish(Phase.STEP, step, attempt, draft.stepsDone(), chapters, goals, null);
            long sent = System.currentTimeMillis();
            LlmClient.ChatResult result;
            try {
                result = model.call(messages, tools, toolName);
            } catch (Exception failure) {
                if (!live()) return t("cancelled");
                lastFailure = requestFailure(failure);
                LOGGER.info("[minesystem] route analysis step={} attempt={} request failed after {}ms: {}",
                        step, attempt, System.currentTimeMillis() - sent, failure.getClass().getSimpleName());
                if (attempt < ATTEMPTS) sleep(NETWORK_RETRY_DELAY_MS);
                continue;
            }
            LlmClient.ToolCall call = result == null || result.toolCalls() == null ? null
                    : result.toolCalls().stream().filter(c -> toolName.equals(c.name())).findFirst().orElse(null);
            LOGGER.info("[minesystem] route analysis step={} attempt={} {}ms truncated={} tool_call={} input={} output={}",
                    step, attempt, System.currentTimeMillis() - sent, result != null && result.truncated(), call != null,
                    result == null ? -1 : result.usage().prompt(), result == null ? -1 : result.usage().completion());
            if (result != null && result.truncated()) {
                lastFailure = t("truncated");
                addUser(messages, "上一次的输出超过长度上限被截断了。请重新调用同一个工具，把每一栏写短一些。");
                continue;
            }
            if (call == null) {
                lastFailure = t("noTool");
                String wrongTool = result == null || result.toolCalls() == null ? null
                        : result.toolCalls().stream().map(LlmClient.ToolCall::name)
                                .filter(n -> n != null && !n.isBlank()).findFirst().orElse(null);
                if (wrongTool != null) {
                    addUser(messages, "你刚才调用了 " + wrongTool + "，但现在是第 " + step + " 步。"
                            + "这一步必须调用工具 " + toolName + " 来写，不要调用其他步骤的工具，不要写正文。");
                } else {
                    addUser(messages, "这一步必须调用工具 " + toolName + " 来写，不要写正文。");
                }
                continue;
            }
            JsonObject args = ToolArguments.first(call.arguments());
            List<String> problems = args == null ? List.of(t("badJson")) : draft.write(step, graph, map.toReal(args));
            JsonObject asked = LlmClient.assistantMsgWithTools("", List.of(call));
            // The step's reasoning goes back with its retries, so a correction builds on what was worked out.
            if (result.reasoning() != null && !result.reasoning().isBlank())
                asked.addProperty(LlmClient.REASONING_FIELD, result.reasoning());
            messages.add(asked);
            if (!problems.isEmpty()) {
                List<String> shown = problems.subList(0, Math.min(12, problems.size()));
                lastFailure = t("invalid", map.toAlias(shown.get(0)));
                messages.add(LlmClient.toolMsg(call.id(), "没有保存，请按下面的问题改好后重新调用同一个工具：" + map.toAlias(String.join("；", shown))));
                continue;
            }
            if (!live()) {
                draft.forget(step);
                return t("cancelled");
            }
            draft.setReasoning(step, result.reasoning());
            try {
                draft.save(state.worldDir());
            } catch (Exception failure) {
                draft.forget(step);
                return t("saveFailed");
            }
            messages.add(LlmClient.toolMsg(call.id(), "第 " + step + " 步已保存。"));
            try { notifier.accept(t("notice.step", step, PackRouteDraft.STEPS, t("step" + step))); }
            catch (RuntimeException ignored) { }
            return null;
        }
        return t("stepFailed", step, ATTEMPTS, lastFailure);
    }

    /** A saved step as the exchange that produced it, so a resumed run continues the same conversation. */
    private static void replaySaved(List<JsonObject> messages, PackRouteMap map, PackRouteDraft draft, int step) {
        JsonObject saved = draft.stepJson(step);
        if (saved == null) return;
        // The exchange as it happened - the request, the call with the reasoning behind it, its receipt - so the
        // resumed steps build on what was worked out, not only on what was written down.
        addUser(messages, stepPrompt(step));
        LlmClient.ToolCall call = new LlmClient.ToolCall("saved-step-" + step, TOOLS[step - 1],
                map.toAlias(aliasJson(map, saved).toString()));
        JsonObject asked = LlmClient.assistantMsgWithTools("", List.of(call));
        String thought = draft.reasoning(step);
        if (!thought.isBlank()) asked.addProperty(LlmClient.REASONING_FIELD, thought);
        messages.add(asked);
        messages.add(LlmClient.toolMsg(call.id(), "第 " + step + " 步已保存。"));
    }

    /**
     * Adds user text, folded into the last message when that is already the user's: some providers reject
     * two user turns in a row, and a retry note belongs with the request it amends.
     */
    static void addUser(List<JsonObject> messages, String text) {
        JsonObject last = messages.isEmpty() ? null : messages.get(messages.size() - 1);
        if (last != null && "user".equals(last.has("role") ? last.get("role").getAsString() : "")
                && last.has("content") && last.get("content").isJsonPrimitive()) {
            last.addProperty("content", last.get("content").getAsString() + "\n\n" + text);
        } else {
            messages.add(LlmClient.userMsg(text));
        }
    }

    /** The saved arguments with ids turned back into aliases, as the model would have written them. */
    private static JsonObject aliasJson(PackRouteMap map, JsonObject saved) {
        JsonObject out = saved.deepCopy();
        if (out.has("roles")) {
            JsonObject roles = new JsonObject();
            for (var entry : out.getAsJsonObject("roles").entrySet()) roles.add(map.alias(entry.getKey()), entry.getValue());
            out.add("roles", roles);
        }
        return out;
    }

    private static String requestFailure(Exception failure) {
        String message = failure.getMessage() == null ? "" : failure.getMessage();
        java.util.regex.Matcher status = java.util.regex.Pattern.compile("HTTP (\\d{3})").matcher(message);
        if (status.find()) return t("http", status.group(1));
        if (failure instanceof java.net.http.HttpTimeoutException) return t("timeout");
        if (failure instanceof java.io.IOException) return t("network");
        return t("requestFailed", failure.getClass().getSimpleName());
    }

    private void sleep(long millis) {
        long end = System.currentTimeMillis() + millis;
        while (live() && System.currentTimeMillis() < end) {
            try { Thread.sleep(200); } catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); return; }
        }
    }

    // ---- what the model is told ------------------------------------------------------------------------

    static final String RULES = "你是 Minecraft 整合包的发展路线分析器。用户消息里是整个整合包的目标图（章节、目标、完成条件和前置）。"
            + "你的产出是一条路线：用户应当按什么阶段、什么顺序推进，而不是逐章介绍。三个工具分别对应第 1、2、3 步（route_structure / route_main_line / route_notes），"
            + "每一步只调用当前步对应的那一个工具一次，不要同时调用其他步骤的工具，不写正文。\n"
            + "规则：只用目标图里出现的编号（c1…、g1…）；每个文字栏写具体内容，确实没有时写“无”并说明原因；"
            + "不编造目标图里没有的内容；不确定的写进风险与未知。字数上限要遵守，宁可写短。";

    static final String PROMPT_TRUNCATED = "上一次的输出超过长度上限被截断了，没有保存。请重新调用同一个工具，把每一栏写得更短"
            + "（每栏控制在上限的一半以内），编号照常写全。";

    /**
     * What each role means. Offered bare, "教程" drew the opening chapter - welcome pages first, then the first
     * real goals (flint, a crafting table, the first ingots) - and planning, which reads the roles, skipped it.
     */
    static final String ROLE_MEANINGS = "定位的含义：主线＝推进整包必须经过的章节，开局章节也是主线，即使开头是欢迎页、说明页；"
            + "支线＝不走也能推进主线、但能提供帮助的章节；教程＝只有说明页、勾选页，没有推进所需的实际目标；"
            + "奖励＝兑换、商店、领奖；可选＝挑战或收集，完全不做也不影响推进。";

    static String stepPrompt(int step) {
        return switch (step) {
            case 1 -> "第 1/3 步：结构。先读完每一章的标题和它的目标，再定位。"
                    + ROLE_MEANINGS
                    + "本步只调用 route_structure（不要调用其他步骤的工具）：roles 给每一章一个定位（主线/支线/教程/奖励/可选），一章不漏；"
                    + "stages 按推进顺序划分 1～12 个发展阶段，每个阶段写 name（≤40字）、chapters（章节编号）、end_goal（收尾目标编号）、"
                    + "note（≤300字，这一阶段做什么、为什么在这里）。每个主线章节都要放进某个阶段。";
            case 2 -> "第 2/3 步：主线。本步只调用 route_main_line（不要调用其他步骤的工具）：main_path 按顺序列出 1～40 个贯穿全包的关键目标编号；"
                    + "main_path_note（≤800字）说明这条主线怎么走；opening（≤800字）写开局最先做什么。";
            default -> "第 3/3 步：说明。本步只调用 route_notes（不要调用其他步骤的工具）：overview（≤800字，整合包概况）、bottlenecks（≤800字，关键瓶颈）、"
                    + "optional（≤800字，支线与可选内容怎么安排）、risks（≤800字，风险与未知）。";
        };
    }

    /** Stable full tool list for all three steps so the provider prompt cache covers the map across steps 2 and 3. */
    static List<JsonObject> allTools() {
        return List.of(tool(1), tool(2), tool(3));
    }

    /** The forced tool of one step, in the shared declaration shape the protocols convert. */
    static JsonObject tool(int step) {
        JsonObject properties = new JsonObject();
        JsonArray required = new JsonArray();
        switch (step) {
            case 1 -> {
                JsonObject roles = new JsonObject();
                roles.addProperty("type", "object");
                roles.addProperty("description", "章节编号 → 定位（主线/支线/教程/奖励/可选），覆盖每一章。" + ROLE_MEANINGS);
                JsonObject roleValue = new JsonObject();
                roleValue.addProperty("type", "string");
                JsonArray roleEnum = new JsonArray();
                PackRouteDraft.ROLES.forEach(roleEnum::add);
                roleValue.add("enum", roleEnum);
                roles.add("additionalProperties", roleValue);
                properties.add("roles", roles);
                JsonObject stage = new JsonObject();
                stage.addProperty("type", "object");
                JsonObject stageProps = new JsonObject();
                stageProps.add("name", string("阶段名，≤40字"));
                stageProps.add("chapters", stringArray("这一阶段包含的章节编号"));
                stageProps.add("end_goal", string("收尾目标编号"));
                stageProps.add("note", string("这一阶段做什么、为什么在这里，≤300字"));
                stage.add("properties", stageProps);
                JsonArray stageRequired = new JsonArray();
                for (String key : List.of("name", "chapters", "end_goal", "note")) stageRequired.add(key);
                stage.add("required", stageRequired);
                JsonObject stages = new JsonObject();
                stages.addProperty("type", "array");
                stages.addProperty("description", "按推进顺序的 1～12 个阶段");
                stages.add("items", stage);
                properties.add("stages", stages);
                required.add("roles");
                required.add("stages");
            }
            case 2 -> {
                properties.add("main_path", stringArray("按顺序的 1～40 个关键目标编号"));
                properties.add("main_path_note", string("这条主线怎么走，≤800字"));
                properties.add("opening", string("开局最先做什么，≤800字"));
                for (String key : List.of("main_path", "main_path_note", "opening")) required.add(key);
            }
            default -> {
                properties.add("overview", string("整合包概况，≤800字"));
                properties.add("bottlenecks", string("关键瓶颈，≤800字"));
                properties.add("optional", string("支线与可选内容怎么安排，≤800字"));
                properties.add("risks", string("风险与未知，≤800字"));
                for (String key : List.of("overview", "bottlenecks", "optional", "risks")) required.add(key);
            }
        }
        JsonObject parameters = new JsonObject();
        parameters.addProperty("type", "object");
        parameters.add("properties", properties);
        parameters.add("required", required);
        JsonObject function = new JsonObject();
        function.addProperty("name", TOOLS[step - 1]);
        function.addProperty("description", "写入整合包路线的第 " + step + " 步。");
        function.add("parameters", parameters);
        JsonObject wrapper = new JsonObject();
        wrapper.addProperty("type", "function");
        wrapper.add("function", function);
        return wrapper;
    }

    private static JsonObject string(String description) {
        JsonObject out = new JsonObject();
        out.addProperty("type", "string");
        out.addProperty("description", description);
        return out;
    }

    private static JsonObject stringArray(String description) {
        JsonObject out = new JsonObject();
        out.addProperty("type", "array");
        out.addProperty("description", description);
        JsonObject items = new JsonObject();
        items.addProperty("type", "string");
        out.add("items", items);
        return out;
    }

    // ---- words for the player --------------------------------------------------------------------------

    static final String K = "minesystem.route.analysis.";

    static String t(String key, Object... args) {
        return ReceiptText.t(K + key, args);
    }

    /** One line for the goals page and the notices: where the run is, or why it stopped. */
    public static String describe(Progress progress, long now) {
        if (progress == null) return "";
        long waited = Math.max(0, (now - progress.since()) / 1000);
        long total = Math.max(0, (now - progress.startedAt()) / 1000);
        return switch (progress.phase()) {
            case MAP -> t("progress.map", progress.chapters(), progress.goals());
            case STEP -> t("progress.step", progress.step(), PackRouteDraft.STEPS, t("step" + progress.step()),
                    waited, progress.attempt() > 1 ? t("progress.retry", progress.attempt(), ATTEMPTS) : "");
            case SAVING -> t("progress.saving");
            case DONE -> t("progress.done", total);
            case CANCELLED -> t("progress.cancelled", progress.stepsDone(), PackRouteDraft.STEPS);
            case FAILED -> t("progress.failed", progress.failure() == null ? "" : progress.failure(),
                    progress.stepsDone(), PackRouteDraft.STEPS);
        };
    }
}
