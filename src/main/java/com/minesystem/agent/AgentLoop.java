package com.minesystem.agent;

import com.google.gson.JsonObject;
import com.minesystem.AisysMod;
import com.minesystem.config.PromptSettings;
import com.minesystem.chat.ChatStore;
import com.minesystem.chat.ContextManager;
import com.minesystem.llm.TokenEstimator;
import com.minesystem.goals.GoalRegistry;
import com.minesystem.goals.GoalSet;
import com.minesystem.persona.Persona;
import com.minesystem.persona.StoryProgress;
import com.minesystem.persona.PersonaRegistry;
import com.minesystem.state.CompanionContext;
import com.minesystem.state.CompanionState;
import com.minesystem.config.AisysConfig;
import com.minesystem.llm.LlmClient;
import com.minesystem.llm.ProviderSpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.UUID;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class AgentLoop {
    private static final org.slf4j.Logger LOGGER = com.mojang.logging.LogUtils.getLogger();
    private static final String FALLBACK_SYSTEM_PROMPT =
            "你是一个正在等待人格设定加载的系统。保持简短、诚实，不要编造身份或事实。";

    private volatile ChatStore chatStore;
    private final ThreadLocal<ChatStore> turnStore = new ThreadLocal<>();
    private volatile String conversationAffinitySession = UUID.randomUUID().toString();
    private final ThreadLocal<java.util.function.BooleanSupplier> packPlanningBinding = new ThreadLocal<>();
    /** Tracks whether the active runTurn was initiated by the player (can call tools) vs unprompted/internal. */
    private final ThreadLocal<Boolean> userInitiatedTurn = new ThreadLocal<>();
    /** Unlike planner mode, this binding also protects the companion's announcement. */
    private final ThreadLocal<java.util.function.BooleanSupplier> planningEventBinding = new ThreadLocal<>();
    private volatile long planningCancellationGeneration;
    private record ReferencedTurn(JsonObject message, ChatStore conversation, long epoch) {
        boolean current(ChatStore store) { return store == conversation && store.historyEpoch() == epoch; }
    }
    private final ThreadLocal<ReferencedTurn> referencedTurn = new ThreadLocal<>();
    private PackAnalysisDiagnostics analysisDiagnostics;

    /** Diagnostics must never affect requests, tool pairing, terminal delivery or cleanup. */
    private void analysisDiagnostic(java.util.function.Consumer<PackAnalysisDiagnostics> observation) {
        if (analysisDiagnostics == null) return;
        try { observation.accept(analysisDiagnostics); }
        catch (RuntimeException | LinkageError ignored) { /* Optional metadata is fail-open. */ }
    }

    private boolean packPlanningTurn() { return packPlanningBinding.get() != null; }
    protected boolean isUserInitiatedTurn() { return Boolean.TRUE.equals(userInitiatedTurn.get()); }

    /** Temporary planning content must not escape through application diagnostics. */
    private String diagnosticText(String value) {
        return packPlanningTurn() ? "(automatic planning content omitted)" : value;
    }
    private static final String PACK_ANALYSIS_FAILURE = "独立路线分析未完成，过程上下文已丢弃；请稍后重试。";

    private static boolean sameConversation(ChatStore first, ChatStore second) {
        if (first == second) return true;
        if (first == null || second == null || first.file() == null || second.file() == null) return false;
        return first.file().toPath().toAbsolutePath().normalize()
                .equals(second.file().toPath().toAbsolutePath().normalize());
    }

    private ChatStore conversationStore() {
        ChatStore captured = turnStore.get();
        ChatStore current = chatStore;
        return captured == null || sameConversation(captured, current) ? current : captured;
    }

    private boolean turnBindingCurrent() {
        return (turnStore.get() == null || sameConversation(turnStore.get(), chatStore))
                && (!packPlanningTurn() || packPlanningBinding.get().getAsBoolean())
                && (planningEventBinding.get() == null || planningEventBinding.get().getAsBoolean())
                && (referencedTurn.get() == null || referencedTurn.get().current(chatStore));
    }
    private final ToolRegistry toolRegistry;
    private final LlmClient llmClient;
    /** Logs where each request stops repeating the previous one (diagnostic for cache misses). */
    private final RequestPrefixTracker prefixTracker = new RequestPrefixTracker();
    private final ExecutorService executor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "Aisys-AgentLoop");
        t.setDaemon(true);
        return t;
    });

    public interface AgentCallback {
        void onChunk(String delta);
        void onComplete(String fullText);
        void onError(String error);

        /**
         * A line she said is finished and already stored as its own reply - its expression tag,
         * then its words. Sent as soon as its speak call has run, which may be long before the
         * turn ends (she can say a line, then look something up). Not sent for a turn that is
         * published only once it is complete, such as a first meeting that must pass its check.
         */
        default void onLineEnd(String line) {
        }

        /**
         * What streams next is a new line she says, with this expression (empty when she chose
         * none). The chunks still carry the turn as one text, the lines joined by a newline, so a
         * caller that shows a turn as one reply needs nothing here; a caller that shows one
         * bubble per line starts the next bubble.
         */
        default void onLineBreak(String expression) {
        }

        /** Called when the user aborted the reply; {@code partial} is what arrived. */
        default void onCancelled(String partial) {
            onComplete(partial);
        }

        /**
         * Called when the provider reports an incomplete response; the exact stop reason may be unknown.
         *
         * <p>Deliberately distinct from {@link #onComplete}: the text is real but the
         * thought is unfinished, and the difference is visible to the player. Keeping
         * it separate also means a caller can choose to continue the answer instead
         * of presenting the fragment as whole.
         */
        default void onTruncated(String partial) {
            onComplete(partial);
        }

        /** One status-only result, after all temporary analysis state has been discarded. */
        default void onPackAnalysisFinished(TurnStatus status, boolean savedThisSession) {
            switch (status) {
                case COMPLETE -> onComplete("");
                case CANCELLED -> onCancelled("");
                case TRUNCATED -> onTruncated("");
                default -> onError(PACK_ANALYSIS_FAILURE);
            }
        }
    }

    /**
     * A short phrase describing what a tool call is doing, for the player-facing
     * status line. Built from the tool name and its most meaningful argument, so it
     * says "查询 铁锭 的配方" rather than "find_recipes".
     *
     * <p>Never throws: a malformed argument should cost the label, not the call.
     */
    static String toolLabel(String tool, String arguments) {
        return toolLabel(tool, arguments, AgentLoop::readableSubject, null);
    }

    /** Resolves a player-facing tool label using optional custom wording from the active persona. */
    static String toolLabel(String tool, String arguments, Persona persona) {
        return toolLabel(tool, arguments, AgentLoop::readableSubject, persona);
    }

    /** The resolver seam keeps localized-id and literal-tag/search behavior testable without game bootstrap. */
    static String toolLabel(String tool, String arguments, java.util.function.Function<String, String> localizedItem) {
        return toolLabel(tool, arguments, localizedItem, null);
    }

    static String toolLabel(String tool, String arguments,
                            java.util.function.Function<String, String> localizedItem,
                            Persona persona) {
        JsonObject parsedArgs = null;
        String actionKey = "";
        String subject = "";
        try {
            parsedArgs = com.google.gson.JsonParser.parseString(arguments).getAsJsonObject();
            if ("pack_route".equals(tool)) {
                actionKey = parsedArgs.has("action") && parsedArgs.get("action").isJsonPrimitive()
                        ? parsedArgs.get("action").getAsString().trim() : "read";
                if (parsedArgs.has("chapter") && parsedArgs.get("chapter").isJsonPrimitive()) {
                    String chapter = parsedArgs.get("chapter").getAsString().trim();
                    if (!chapter.isBlank()) subject = chapter;
                }
            } else if ("goal_guidance".equals(tool)) {
                actionKey = parsedArgs.has("action") && parsedArgs.get("action").isJsonPrimitive()
                        ? parsedArgs.get("action").getAsString().trim() : "read";
            } else if (SkillTool.NAME.equals(tool)) {
                if (parsedArgs.has("name") && parsedArgs.get("name").isJsonPrimitive()) {
                    String id = parsedArgs.get("name").getAsString().trim();
                    SkillStore.Skill skill = SkillStore.get(id);
                    subject = skill != null ? skill.summary() : id;
                }
            } else {
                // Ordered by how much the value identifies the query. 'mod' and 'tag' come
                // before 'search' because a call like list_items(mod=aether, search=sapling)
                // is about the mod; showing only "sapling" named the wrong subject.
                for (String key : new String[]{"item", "output", "ingredient", "query", "topic",
                        "tag", "mod", "search", "title", "objective", "id"}) {
                    if (parsedArgs.has(key) && !parsedArgs.get(key).isJsonNull()) {
                        String value = parsedArgs.get(key).getAsString();
                        if (!value.isBlank()) {
                            subject = switch (key) {
                                case "item", "output", "ingredient" -> toolItemSubject(value, localizedItem);
                                default -> value;
                            };
                            break;
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
            // No parsable arguments; the tool name alone is still a label.
        }
        String custom = persona == null ? "" : persona.toolLabelTemplate(tool, actionKey);
        if (!custom.isEmpty()) {
            return formatPersonaToolLabel(custom, subject);
        }
        if ("pack_route".equals(tool) && parsedArgs != null) return packRouteLabel(parsedArgs);
        if (SkillTool.NAME.equals(tool)) {
            return subject.isBlank() ? "翻阅行动指南" : "翻阅指南：" + subject;
        }
        String action = switch (tool == null ? "" : tool) {
            case "item_info" -> "查询物品";
            case "list_items" -> "列物品清单";
            case "pack_info" -> "看整合包信息";
            case "list_inventory" -> "看背包";
            case "player_status" -> "查看玩家状态";
            case "load_skill" -> "翻阅行动指南";
            case "find_recipes" -> "查配方";
            case "wiki_query" -> "查 Wiki";
            case "mcmod_query" -> "查 MC百科";
            case "make_card" -> "整理知识卡";
            case "find_cards" -> "翻找知识卡";
            case "show_card" -> "提及知识卡";
            case "query_goals" -> "看目标";
            case "confirm_goal" -> "记下目标";
            case "query_affinity" -> "看关系";
            case "adjust_affinity" -> "调整好感";
            case "pin_message" -> "记下这句话";
            case "list_pinned" -> "翻看备忘";
            case "create_quest" -> "订立任务";
            case "query_quests" -> "看任务";
            case "update_quest" -> "改任务";
            case "complete_step" -> "完成任务步骤";
            case "aisys_time" -> "看时间";
            case "aisys_echo" -> "复述";
            default -> "调用 " + tool;
        };
        return subject.isBlank() ? action : action + "：" + subject;
    }

    /** Renders a persona-authored tool label, supporting an optional {@code {subject}} placeholder. */
    private static String formatPersonaToolLabel(String template, String subject) {
        String cleanTemplate = template.replaceAll("\\s*\\R\\s*", " ").strip();
        String cleanSubject = subject == null ? "" : subject.replaceAll("\\s*\\R\\s*", " ").strip();
        if (cleanTemplate.contains("{subject}")) {
            if (!cleanSubject.isEmpty()) {
                return cleanTemplate.replace("{subject}", cleanSubject).strip();
            }
            return cleanTemplate
                    .replaceAll("[：:]\\s*\\{subject\\}", "")
                    .replace("{subject}", "")
                    .replaceAll("\\s{2,}", " ")
                    .strip();
        }
        return cleanSubject.isEmpty() ? cleanTemplate : cleanTemplate + "：" + cleanSubject;
    }

    private static String toolItemSubject(String value, java.util.function.Function<String, String> localizedItem) {
        String lookup = value;
        boolean explicitItem = value.regionMatches(true, 0, "item:", 0, 5);
        if (explicitItem) lookup = value.substring(5).trim();
        try {
            String localized = localizedItem.apply(lookup);
            if (localized != null && !localized.isBlank()) {
                if (!explicitItem || !localized.equals(lookup)) return localized;
            }
        } catch (Throwable ignored) {
            // Keep the literal id when the game registry or language is unavailable.
        }
        return value;
    }

    /**
     * The subject as the player reads it: an item id ("create:water_wheel") becomes the item's name in the
     * game language; anything else (a name, a tag, a search) is shown as given. Never throws.
     */
    static String readableSubject(String subject) {
        String original = subject == null ? "" : subject.strip();
        String value = original;
        if (value.regionMatches(true, 0, "item:", 0, 5)) value = value.substring(5).trim();
        if (!value.matches("[a-z0-9_.-]+:[a-z0-9_./-]+")) return original;
        try {
            net.minecraft.resources.ResourceLocation key = net.minecraft.resources.ResourceLocation.tryParse(value);
            if (key == null || !net.minecraft.core.registries.BuiltInRegistries.ITEM.containsKey(key)) return original;
            return hoverName(new net.minecraft.world.item.ItemStack(
                    net.minecraft.core.registries.BuiltInRegistries.ITEM.get(key)), original);
        } catch (Throwable unavailable) {
            return original;
        }
    }

    /** Reads the actual stack hover name so dynamic material names and language overrides are preserved. */
    static String hoverName(net.minecraft.world.item.ItemStack stack, String fallback) {
        try {
            String name = stack.getHoverName().getString();
            return name == null || name.isBlank() ? fallback : name;
        } catch (Throwable unavailable) {
            return fallback;
        }
    }

    private static String packRouteLabel(JsonObject args) {
        if (args.has("action") && (!args.get("action").isJsonPrimitive()
                || !args.get("action").getAsJsonPrimitive().isString())) {
            return "整合包路线请求";
        }
        String action = args.has("action") ? args.get("action").getAsString().trim() : "read";
        return switch (action) {
            case "read" -> "查看整合包路线";
            case "begin" -> "开始整合包路线分析";
            case "plan" -> "重新拉起后台规划";
            case "inspect" -> {
                long offset = -1;
                try {
                    if (args.has("offset") && args.get("offset").isJsonPrimitive()) {
                        offset = args.get("offset").getAsBigDecimal().longValueExact();
                    }
                } catch (RuntimeException ignored) { }
                yield offset >= 0 && offset < Long.MAX_VALUE
                        ? "读取路线定义（第 " + (offset + 1) + " 项起）" : "读取路线定义";
            }
            case "write_chapter" -> "整理路线章节";
            case "write_overview" -> "整理整合包全局路线";
            case "finish" -> "完成路线分析";
            case "save" -> "保存整合包路线";
            case "edit" -> "修改整合包路线";
            case "delete" -> "删除整合包路线";
            case "pause" -> "暂停自动路线分析";
            case "resume" -> "恢复自动路线分析";
            case "select" -> "选择路线推进目标";
            default -> "整合包路线请求";
        };
    }

    /** Latched when the user aborts, so the tool loop stops before the next round. */
    private volatile boolean cancelled;

    /**
     * Cap on a tool result kept for the transcript.
     *
     * <p>This copy is never sent to the model — it exists so the player can expand a tool
     * call — but it is stored per call and replayed into the DOM, so an unbounded copy
     * would bloat the log and the transcript for no benefit. A page of a result is enough
     * to see what came back.
     */
    private static final int TRANSCRIPT_OUTPUT_LIMIT = 4000;

    private static String clipForTranscript(String output) {
        if (output.length() <= TRANSCRIPT_OUTPUT_LIMIT) return output;
        return output.substring(0, TRANSCRIPT_OUTPUT_LIMIT).trim() + "\n…（已截断）";
    }

    /** A short log excerpt, so a failing tool's answer is visible in the console. */
    private static String clip(String value) {
        if (value == null) return "(null)";
        String oneLine = value.replaceAll("\\s+", " ").trim();
        return oneLine.length() > 300 ? oneLine.substring(0, 300) + "…" : oneLine;
    }

    /**
     * What the companion is doing right now, for any surface that wants to show it.
     *
     * <p>Live state on the loop rather than a callback, because the loop is the only
     * thing that knows and the surfaces are not the same thing as the caller. A reply
     * addressed from the ordinary chat box has no chat page open, so a push callback
     * carrying tool activity reaches nobody; polling this does, no matter which screen
     * (or none) happens to be up.
     *
     * <p>Two fields rather than one nullable string: {@link #currentTool} deliberately
     * outlives the call so the last lookup stays named until the answer replaces it,
     * while {@link #toolRunning} is true only while the call is actually executing.
     */
    private volatile String currentTool;
    private volatile boolean toolRunning;

    /**
     * The reply as it streams, for surfaces that did not start the request.
     *
     * <p>Same reasoning as {@link #currentTool}: a reply begun from the ordinary chat box
     * delivers its chunks to that caller's callback, so a chat page opened while it runs
     * has nothing to render and would sit empty until the message landed in the store —
     * visible only after reopening. Publishing the text here lets any surface attach to a
     * reply in flight.
     */
    private volatile String streamingText = "";

    /**
     * The last request's failure message, cleared when a new one starts.
     *
     * <p>A surface that attached to a reply mid-flight learns the turn ended by the loop
     * going idle, which is indistinguishable from success. Without this it would settle
     * on an empty bubble and a ready status after a request that actually failed.
     */
    private volatile String lastError;

    public enum TurnStatus { RUNNING, COMPLETE, CANCELLED, TRUNCATED, ERROR }
    public record TurnOutcome(TurnStatus status, String text, String reason) {}
    private volatile TurnOutcome turnOutcome = new TurnOutcome(TurnStatus.COMPLETE, "", null);
    /**
     * @param streamingText   the turn so far: its lines, each on its own line of text, the first
     *                        opening with its expression tag
     * @param lineExpressions the expression of each line after the first, in order; empty strings
     *                        where a line chose none
     */
    public record TurnSnapshot(long id, String streamingText, TurnOutcome outcome, List<String> lineExpressions) {
        public TurnSnapshot {
            lineExpressions = lineExpressions == null ? List.of() : List.copyOf(lineExpressions);
        }

        public TurnSnapshot(long id, String streamingText, TurnOutcome outcome) {
            this(id, streamingText, outcome, List.of());
        }
    }
    private static final int RETAINED_TURN_SNAPSHOTS = 8;
    private final java.util.LinkedHashMap<Long, MutableTurnSnapshot> turnSnapshots = new java.util.LinkedHashMap<>();
    private volatile long activeTurnId;
    private long nextTurnId;
    private volatile long snapshotBindingGeneration;
    private static final class MutableTurnSnapshot {
        final long id;
        volatile String text = "";
        volatile TurnOutcome outcome = new TurnOutcome(TurnStatus.RUNNING, "", null);
        volatile boolean exposed;
        volatile List<String> lineExpressions = List.of();
        MutableTurnSnapshot(long id) { this.id = id; }
        TurnSnapshot snapshot() { return new TurnSnapshot(id, text, outcome, lineExpressions); }
    }
    public static final class TurnHandle {
        private final MutableTurnSnapshot state;
        private final AgentLoop owner;
        private final long bindingGeneration;
        private TurnHandle(AgentLoop owner, MutableTurnSnapshot state) {
            this.owner = owner;
            this.state = state;
            this.bindingGeneration = owner.snapshotBindingGeneration;
        }
        public TurnSnapshot snapshot() {
            return bindingGeneration == owner.snapshotBindingGeneration && state.exposed ? state.snapshot() : null;
        }
    }
    public TurnHandle currentTurnHandle() {
        TurnSnapshot current = currentTurnSnapshot();
        return current == null ? null : turnHandle(current.id());
    }
    public TurnHandle turnHandle(long id) {
        synchronized (requestGate) {
            MutableTurnSnapshot value = turnSnapshots.get(id);
            return value == null || !value.exposed ? null : new TurnHandle(this, value);
        }
    }
    public TurnSnapshot currentTurnSnapshot() {
        TurnSnapshot snapshot = turnSnapshot(activeTurnId);
        return snapshot != null && snapshot.outcome().status() == TurnStatus.RUNNING ? snapshot : null;
    }
    public TurnSnapshot turnSnapshot(long id) {
        synchronized (requestGate) {
            MutableTurnSnapshot value = turnSnapshots.get(id);
            return value == null || !value.exposed ? null : value.snapshot();
        }
    }
    private MutableTurnSnapshot newTurnSnapshot() {
        synchronized (requestGate) {
            MutableTurnSnapshot value = new MutableTurnSnapshot(++nextTurnId);
            turnSnapshots.put(value.id, value);
            activeTurnId = value.id;
            while (turnSnapshots.size() > RETAINED_TURN_SNAPSHOTS) {
                turnSnapshots.remove(turnSnapshots.keySet().iterator().next());
            }
            return value;
        }
    }


    public TurnOutcome turnOutcome() { return turnOutcome; }

    private AgentCallback observeTerminal(AgentCallback downstream, MutableTurnSnapshot snapshot) {
        return new AgentCallback() {
            private boolean ended;
            private void end(TurnStatus status, String text, String reason) {
                if (ended) return;
                ended = true;
                synchronized (requestGate) {
                    if (turnBindingCurrent()) {
                        TurnOutcome terminal = new TurnOutcome(status, text == null ? "" : text, reason);
                        turnOutcome = terminal;
                        snapshot.outcome = terminal;
                        activeOrdinaryTerminal = true;
                        if (status == TurnStatus.ERROR) lastError = reason;
                    }
                }
                LOGGER.info("[minesystem] turn terminal: {} ({} chars): {}", status,
                        text == null ? 0 : text.length(), diagnosticText(reason == null ? "" : reason));
                if (downstream == null) return;
                switch (status) {
                    case COMPLETE -> downstream.onComplete(text);
                    case CANCELLED -> downstream.onCancelled(text);
                    case TRUNCATED -> downstream.onTruncated(text);
                    case ERROR -> downstream.onError(reason);
                    default -> throw new IllegalArgumentException("not a terminal status");
                }
            }
            @Override public void onChunk(String delta) { if (downstream != null) downstream.onChunk(delta); }
            @Override public void onLineBreak(String expression) {
                if (downstream != null && !ended) downstream.onLineBreak(expression);
            }
            @Override public void onLineEnd(String line) {
                if (downstream != null && !ended) downstream.onLineEnd(line);
            }
            @Override public void onComplete(String text) { end(TurnStatus.COMPLETE, text, null); }
            @Override public void onCancelled(String text) {
                end(TurnStatus.CANCELLED, text, "回复已停止，尚未完成。");
            }
            @Override public void onTruncated(String text) {
                end(TurnStatus.TRUNCATED, text, "回复达到模型输出上限，尚未完成。");
            }
            @Override public void onError(String reason) { end(TurnStatus.ERROR, "", reason); }
        };
    }

    /** The tool being run or most recently run in this turn, or null when none has. */
    public String currentToolLabel() {
        return currentTool;
    }

    /** What automatic planning is doing, for the HUD: its round and its latest tool (null before the first). */
    public record PlanningActivity(int round, String tool) { }

    /** Null unless an automatic planning request is running. */
    public PlanningActivity planningActivity() {
        AgentLoop child = activePlanningChild;
        if (child == null) return null;
        // The latest tool, not only the one running: a lookup takes a tenth of a second and the thinking
        // around it tens of seconds, so "running now" flickered past unseen and the label kept changing
        // length, which moved the pinned window.
        return new PlanningActivity(Math.max(1, child.planningRoundNow), child.currentTool);
    }

    /** On a planning child: the round now running. */
    private volatile int planningRoundNow;

    /** On a planning child: whether the plan is saved and the task published, so the turn can end. */
    protected boolean planningWorkDone() { return false; }

    /** On a planning child: whether at least one real planning action (select/save/quest/card/track) succeeded. */
    protected boolean planningHasAction() { return false; }

    /** True only while a tool call is executing. */
    public boolean toolRunning() {
        return toolRunning;
    }

    /** The in-flight reply's text so far; empty when nothing is streaming. */
    public String streamingText() {
        return streamingText;
    }

    /** The previous request's failure, or null when it succeeded or none has run. */
    public String lastError() {
        return lastError;
    }

    /**
     * Compaction state for the bound conversation: what has been summarised, and how far.
     *
     * <p>Reset when the conversation changes, since the summary describes one log.
     */
    private final com.minesystem.chat.ContextCompactor compactor =
            new com.minesystem.chat.ContextCompactor();

    /**
     * What the provider's cache has done for this conversation, read by the chat screen's hover.
     *
     * <p>Kept here because this is the only place that sees a request's accounting; the screen only
     * reads it. Cleared with the conversation, since the number describes one prompt in one log.
     */
    private final com.minesystem.llm.CacheStats cacheStats =
            new com.minesystem.llm.CacheStats();

    /** Source/model whose rounds are currently folded into {@link #cacheStats}. */
    private String cacheStatsSourceKey;

    /** Last successful stable prompt, reused if world state is briefly unavailable. */
    private String lastSystemPrompt;
    /** Story delivery selected at the start of the current turn; committed only after a full reply. */
    private String activeStoryPersonaId;
    private String activeStoryChapterId;

    /** The live cache accounting for this conversation, never null. */
    public com.minesystem.llm.CacheStats cacheStats() {
        return cacheStats;
    }

    /**
     * Forgets everything derived from the conversation: the summary and the cache accounting.
     *
     * <p>For {@code /minesystem clear}, which deletes the log. Without this the next request would still
     * carry "（更早对话的摘要…）" - a summary of the very conversation the player asked to forget -
     * and the hover would still report the cleared conversation's cache rate. The store is the
     * record; these two are readings taken from it, and a reading outlives its subject unless it is
     * cleared with it.
     */
    public void forgetConversation() {
        conversationAffinitySession = UUID.randomUUID().toString();
        compactor.reset();
        cacheStats.reset();
        cacheStatsSourceKey = null;
        synchronized (requestGate) {
            for (MutableTurnSnapshot snapshot : turnSnapshots.values()) {
                snapshot.exposed = false;
                snapshot.text = "";
            }
            turnSnapshots.clear();
            snapshotBindingGeneration++;
            activeTurnId = 0L;
        }
    }

    public AgentLoop(ChatStore chatStore, ToolRegistry toolRegistry, LlmClient llmClient) {
        this.chatStore = chatStore;
        this.toolRegistry = toolRegistry;
        this.llmClient = llmClient;
    }

    /** Separates provider resolution from the turn so publication paths can be tested offline. */
    protected ProviderSpec providerForTurn() {
        return AisysConfig.resolved();
    }

    /** Creates a client dedicated to one isolated analysis child. */
    protected LlmClient createPackAnalysisClient() {
        return new LlmClient();
    }

    /** Creates an isolated client for background task planning; test subclasses keep their injected client. */
    protected LlmClient createPlanningClient() {
        return llmClient != null && llmClient.getClass() == LlmClient.class ? new LlmClient() : llmClient;
    }

    /** The smallest output limit an automatic planning request is sent with, as route analysis has. */
    static final int PLANNING_MIN_OUTPUT_TOKENS = 16_384;

    /** {@code spec} with its output limit raised to {@link #PLANNING_MIN_OUTPUT_TOKENS}; a larger one is kept. */
    static ProviderSpec withPlanningOutputFloor(ProviderSpec spec) {
        if (spec == null || spec.maxTokens() >= PLANNING_MIN_OUTPUT_TOKENS) return spec;
        return new ProviderSpec(spec.provider(), spec.apiKey(), spec.baseUrl(), spec.model(), spec.temperature(),
                PLANNING_MIN_OUTPUT_TOKENS, spec.extraJson(), spec.protocol(), spec.reasoningEffort(),
                spec.contextLength());
    }

    /**
     * The context the planning window is kept within, in the same units as {@link TokenEstimator}. The window
     * grows by one run's tool traffic every time, so it is bounded where a chat window is: past this, the loop's
     * own compaction summarises the older runs into the summary line above the window.
     */
    static final int PLANNING_CONTEXT_BUDGET = 60_000;

    /** {@code spec} asking for {@link #PLANNING_CONTEXT_BUDGET}: a window of 4/3 the budget leaves exactly it. */
    static ProviderSpec withPlanningContextBudget(ProviderSpec spec) {
        if (spec == null) return null;
        int window = (int) Math.ceil(PLANNING_CONTEXT_BUDGET * 4.0 / 3.0);
        if (spec.contextLength() == window) return spec;
        return new ProviderSpec(spec.provider(), spec.apiKey(), spec.baseUrl(), spec.model(), spec.temperature(),
                spec.maxTokens(), spec.extraJson(), spec.protocol(), spec.reasoningEffort(), window);
    }
    /** Points the loop at another world's conversation log. */
    public void rebindChatStore(ChatStore store) {
        if (store == null) return;
        synchronized (requestGate) {
            if (store != this.chatStore) {
                boolean changed = !sameConversation(store, this.chatStore);
                if (changed || isAffinityReviewBusy()) cancel();
                if (changed) cancelPackAnalysis();
                compactor.reset();
                cacheStats.reset();
                cacheStatsSourceKey = null;
                lastSystemPrompt = null;
                if (changed) {
                    for (MutableTurnSnapshot snapshot : turnSnapshots.values()) {
                        snapshot.exposed = false;
                        snapshot.text = "";
                    }
                    turnSnapshots.clear();
                    snapshotBindingGeneration++;
                    activeTurnId = 0L;
                    streamingText = "";
                    lastError = null;
                    turnOutcome = new TurnOutcome(TurnStatus.COMPLETE, "", null);
                }
            }
            if (!sameConversation(store, this.chatStore)) conversationAffinitySession = UUID.randomUUID().toString();
            this.chatStore = store;
        }
    }

    /** Aborts the in-flight reply. Safe to call from any thread. */
    public void cancel() {
        synchronized (requestGate) {
            cancelled = true;
            planningCancellationGeneration++;
            if (affinityReviewReserved || affinityReviewBusy) affinityReviewCancelRequested = true;
        }
        AgentLoop planning = activePlanningChild;
        if (planning != null) planning.cancel();
        llmClient.cancel();
    }

    /** Aborts any in-flight automatic planning run without cancelling ordinary user chat. */
    public void cancelActivePlanning() {
        synchronized (requestGate) {
            planningCancellationGeneration++;
        }
        AgentLoop planning = activePlanningChild;
        if (planning != null) planning.cancel();
    }

    public boolean isBusy() {
        return !executor.isShutdown() && !executor.isTerminated()
                && (busy || affinityReviewReserved || ordinaryRequestsQueued > 0);
    }
    private volatile boolean busy;
    private volatile boolean affinityReviewBusy;
    private volatile boolean affinityReviewReserved;
    private final Object requestGate = new Object();
    private volatile int ordinaryRequestsQueued;
    private volatile int ordinaryRequestsActive;
    private volatile boolean activeOrdinaryTerminal;
    private volatile boolean affinityReviewCancelRequested;
    /** Invalidates an admitted proactive turn when an explicit user message arrives. */
    private volatile boolean proactiveSuperseded;
    private final Object packAnalysisGate = new Object();
    private volatile com.minesystem.goals.PackRouteAnalyzer activePackAnalysis;
    private final Object packPlanningGate = new Object();
    private volatile boolean packPlanningAdmitted;
    private volatile boolean packPlanningRunning;
    private ExecutorService packPlanningExecutor;

    private synchronized ExecutorService packPlanningExecutor() {
        if (packPlanningExecutor == null || packPlanningExecutor.isShutdown()) {
            packPlanningExecutor = Executors.newSingleThreadExecutor(r -> {
                Thread thread = new Thread(r, "Aisys-PackPlanning");
                thread.setDaemon(true);
                return thread;
            });
        }
        return packPlanningExecutor;
    }

    /** True while background task planning is running (separate from main chat {@link #isBusy()}). */
    public boolean isPackPlanningBusy() {
        return packPlanningRunning || activePlanningChild != null;
    }

    private void finishPackPlanningAdmitted() {
        synchronized (packPlanningGate) {
            packPlanningRunning = false;
            packPlanningAdmitted = false;
        }
    }

    /** True from review submission through completion, including the executor queueing window. */
    public boolean isAffinityReviewBusy() {
        return affinityReviewBusy || affinityReviewReserved;
    }

    private boolean ordinaryRequestBlocked() {
        return affinityReviewBusy || affinityReviewReserved;
    }
    /** Nullable only before activation or in a headless loop fixture. */
    protected CompanionState planningState() {
        try {
            CompanionContext context = AisysMod.companion();
            return context != null && context.isActivated() ? context.state() : null;
        } catch (LinkageError unavailable) { return null; }
    }

    /** Keeps queued ordinary work visible until it has fully finished. */
    private void submitOrdinary(Runnable task) {
        ordinaryRequestsQueued++;
        ChatStore submittedStore = chatStore;
        CompanionState submittedState = planningState();
        try {
            executor.submit(() -> {
                synchronized (requestGate) {
                    ordinaryRequestsActive++;
                    activeOrdinaryTerminal = false;
                }
                try {
                    turnStore.set(submittedStore);
                    com.minesystem.goals.PackRouteTool.withTurnState(submittedState,
                            () -> planningState() == submittedState && turnBindingCurrent(),
                            () -> { task.run(); return null; });
                } finally {
                    turnStore.remove();
                    synchronized (requestGate) {
                        ordinaryRequestsActive--;
                        if (ordinaryRequestsActive == 0) activeOrdinaryTerminal = false;
                        ordinaryRequestsQueued--;
                    }
                }
            });
        } catch (RuntimeException e) {
            ordinaryRequestsQueued--;
            throw e;
        }
    }

    public void sendUserMessage(String text, AgentCallback cb) {
        com.minesystem.proactive.ProactiveReadyGate.shared().openForSession();
        synchronized (requestGate) {
            proactiveSuperseded = true;
            if (ordinaryRequestBlocked()) {
                if (cb != null) cb.onError("daily affinity review is still running");
                return;
            }
            submitOrdinary(() -> runTurn(text, true, null, cb));
        }
    }

    /** Accepts one exact conversation/epoch; rejected submissions do not consume the UI draft. */
    public boolean sendReferencedMessage(String text,
            java.util.List<com.minesystem.chat.reference.ChatReference> references,
            ChatStore expectedConversation, long expectedEpoch, AgentCallback cb) {
        JsonObject message = com.minesystem.chat.reference.ChatReferences.userMessage(text, references);
        com.minesystem.proactive.ProactiveReadyGate.shared().openForSession();
        synchronized (requestGate) {
            if (expectedConversation == null || chatStore != expectedConversation
                    || expectedConversation.historyEpoch() != expectedEpoch || executor.isShutdown()
                    || ordinaryRequestBlocked() || isBusy()) return false;
            ReferencedTurn submitted = new ReferencedTurn(message, expectedConversation, expectedEpoch);
            try {
                submitOrdinary(() -> {
                    referencedTurn.set(submitted);
                    try { runTurn(text, true, null, cb); }
                    finally { referencedTurn.remove(); }
                });
                return true;
            } catch (java.util.concurrent.RejectedExecutionException rejected) {
                return false;
            }
        }
    }

    /**
     * A background task-planning run: executes on its own worker with an isolated LLM client so it
     * never blocks main chat or shows bottom subtitles, and only hands a short receipt announcement
     * back to the main conversation once its work is saved.
     */
    public boolean sendPackPlanning(java.util.function.BooleanSupplier binding, AgentCallback cb) {
        java.util.Objects.requireNonNull(binding);
        CompanionState owner;
        ChatStore conversation;
        long cancellationGeneration;
        synchronized (packPlanningGate) {
            if (executor.isShutdown() || packPlanningAdmitted || !binding.getAsBoolean()) return false;
            owner = planningState();
            conversation = chatStore;
            // Reset only at admission: a stop issued while this event is queued must survive startup.
            cancellationGeneration = planningCancellationGeneration;
            packPlanningAdmitted = true;
            packPlanningRunning = true;
        }
        java.util.function.BooleanSupplier guard = () -> !executor.isShutdown() && planningState() == owner
                && sameConversation(conversation, chatStore) && binding.getAsBoolean();
        try {
            packPlanningExecutor().submit(() -> {
                boolean handedOff = false;
                try {
                    turnStore.set(conversation);
                    handedOff = Boolean.TRUE.equals(com.minesystem.goals.PackRouteTool.withTurnState(owner,
                            () -> planningState() == owner && guard.getAsBoolean(),
                            () -> runPlanningFollowup(owner, conversation, guard, cancellationGeneration, cb)));
                } finally {
                    turnStore.remove();
                    packPlanningRunning = false;
                    if (!handedOff) finishPackPlanningAdmitted();
                }
            });
            return true;
        } catch (RuntimeException rejected) {
            finishPackPlanningAdmitted();
            throw rejected;
        }
    }

    /** The planning request in flight, so {@link #cancel()} reaches it. */
    private volatile AgentLoop activePlanningChild;

    /**
     * Automatic planning gives way to the user (docs/HANDOFF_PLANNING_YIELD.md): when a message arrives while
     * planning is the only work, the planning request in flight is stopped so the message is answered next.
     * What planning had already done is kept and handed to the next planning request, which the controller
     * starts again once the reply is over. Never two requests at once. Call under {@code requestGate}.
     */
    private boolean yieldPlanningLocked() {
        AgentLoop child = activePlanningChild;
        if (child == null || ordinaryRequestsQueued > 1) return false;
        planningYieldRequested = true;
        child.cancel();
        return true;
    }

    private volatile boolean planningYieldRequested;
    private volatile CompanionState planningYieldedOwner;
    /**
     * Planning that stepped aside: what it did, the window it was writing in, and its reasoning, so the next
     * planning request continues it rather than starting over. Dropped once that work is done.
     */
    private record InterruptedPlanning(CompanionState owner, List<com.minesystem.goals.PlanningOutcome.Call> calls,
                                       ChatStore window, java.util.Map<String, String> reasoning) { }
    /** On a planning child: reasoning carried in from interrupted work. */
    private java.util.Map<String, String> planningReasoningSeed;
    /** The last turn's reasoning by call id, read after the turn by the planning that ran it. */
    private volatile java.util.Map<String, String> lastTurnReasoning = java.util.Map.of();
    private volatile InterruptedPlanning interruptedPlanning;

    /** True once for a planning request of this owner that stopped to let the user's message through. */
    public boolean takePlanningYield(CompanionState owner) {
        if (owner == null || planningYieldedOwner != owner) return false;
        planningYieldedOwner = null;
        return true;
    }

    static final String INTERRUPTED_PLANNING_RESUMED = "\n\n（这次规划之前被用户的消息打断过。打断前的调用和结果都在上面，"
            + "仍然有效：不要重复，接着把没做完的部分做完。）";

    /** What an interrupted planning request did, for the request that picks it up; newest kept within the bound. */
    static String interruptedPlanningNote(List<com.minesystem.goals.PlanningOutcome.Call> calls) {
        if (calls == null || calls.isEmpty()) return "";
        List<String> lines = new ArrayList<>();
        int total = 0;
        for (int i = calls.size() - 1; i >= 0; i--) {
            var call = calls.get(i);
            String args = call.args() == null ? "{}" : call.args().toString();
            String output = call.output() == null ? "" : call.output();
            String line = "- " + call.name() + " " + clipNote(args, 240) + " → " + clipNote(output, 900);
            if (total + line.length() > 9000) break;
            lines.add(0, line);
            total += line.length();
        }
        return "\n\n（这次规划之前被用户的消息打断过。打断前已经做过下面这些调用，结果仍然有效："
                + "不要重复同样的查询，已经保存或发布的不要再做一遍，接着把没做完的部分做完。）\n" + String.join("\n", lines);
    }

    private static String clipNote(String text, int max) {
        String flat = text.replace('\n', ' ').strip();
        return flat.codePointCount(0, flat.length()) <= max ? flat : flat.substring(0, flat.offsetByCodePoints(0, max)) + "…";
    }
    /** Defaults if the Forge client config is not yet loaded; runtime values are read per request. */
    static final int PLANNING_WRAP_UP_ROUND = 20;
    static final int PLANNING_MAX_ROUNDS = 30;
    static final String PLANNING_WRAP_UP = "本次规划的查询轮数已经用完：不要再调用任何查询工具。"
            + "现在就用已有信息在同一次回复里完成剩下的写入（pack_route select、goal_guidance 保存执行计划（尽量在 next_goals 中预排 1～4 个后续阶段目标，连同当前阶段共最多 5 个连续目标点）、create_quest(..., track=true) 发布首个阶段任务），调用完系统会自动收尾，不要只写文字代替调用工具；"
            + "没有查清的地方在计划里如实写明未知，不要编造。";
    static final int MAX_PLANNING_NO_ACTION_RETRIES = 2;
    static final String PLANNING_NO_ACTION_CORRECTION = "你刚才只输出了文字，没有调用任何规划写入工具，因此目标、执行计划和任务均未保存！"
            + "绝不要用文字或手写交接说明代替工具调用；请现在立刻调用 pack_route(action=select)（如尚未选定目标）、"
            + "goal_guidance(action=save) 和 create_quest(..., track=true) 把结果真正写入系统。";
    static final String PLANNING_ROUNDS_EXHAUSTED = "automatic planning used all its rounds without finishing";

    /** Zero disables a bound; use the default while Forge has not loaded the client config. */
    static int planningLimit(java.util.function.IntSupplier configured, int fallback) {
        try { return Math.max(0, configured.getAsInt()); }
        catch (RuntimeException | LinkageError notLoaded) { return Math.max(0, fallback); }
    }

    static boolean planningWrapUp(int round, int from) { return from > 0 && round >= from; }
    static boolean planningRoundsExhausted(int round, int max) { return max > 0 && round > max; }

    /** A continuation plans one short chain, so its bounds are shorter than an ordinary planning run's. */
    static final int CONTINUATION_WRAP_UP_ROUND = 6;
    static final int CONTINUATION_MAX_ROUNDS = 10;

    /** A configured bound of zero means "no bound": a continuation then uses its own, shorter cap. */
    static int continuationBound(int configured, int cap) {
        return configured <= 0 ? cap : Math.min(configured, cap);
    }

    /** On a planning child only: the saved route its system prompt ends with. */
    private String planningRoute = "";

    /**
     * On a planning child only: this run's brief is already stored in the window, so its turn must not also send
     * the brief as a request-only line (0.15.167).
     */
    private boolean planningBriefStored;

    /**
     * On a planning child only: the previous segment just finished, so this run plans one short chain and keeps
     * the shorter round bounds. Its rules and its route are the same as any other run's (0.15.167).
     */
    private boolean planningContinuation;

    /**
     * The window this slot's planning runs share: one durable conversation beside {@code chat.jsonl}, so a run
     * reads what the runs before it looked up and every round extends the previous request.
     *
     * <p>Memory-only when there is no slot to write to (no world bound, headless fixture) - which is how every
     * run behaved before 0.15.167. Overridable so the window can be exercised without a game.
     */
    protected ChatStore planningWindow(CompanionState owner) {
        try {
            java.io.File slotDir = owner == null ? null : owner.worldDir();
            if (slotDir == null || !slotDir.isDirectory()) return ChatStore.memoryOnly();
            return new ChatStore(PlanningWindow.fileFor(slotDir), PlanningWindow.REPLAY_MESSAGES);
        } catch (RuntimeException | LinkageError unavailable) {
            return ChatStore.memoryOnly();
        }
    }

    /**
     * What the window is written for: the goal set, and the saved route's revision and fingerprint. Null when
     * there is nothing to compare with, which keeps whatever the window holds rather than throwing it away.
     */
    protected PlanningWindow.Identity planningWindowIdentity(CompanionState owner, GoalSet set) {
        try {
            if (owner == null) return null;
            com.minesystem.goals.PackRouteStore.Snapshot saved =
                    com.minesystem.goals.PackRouteTool.store(owner).snapshot();
            return new PlanningWindow.Identity(set == null ? "" : set.id, saved.revision(), saved.fingerprint());
        } catch (Exception | LinkageError unavailable) {
            return null;
        }
    }

    /**
     * The window this run writes in, and the log line saying what became of it: kept, cleared because the saved
     * route or the goal set is no longer the one it was written for, or memory-only when there is no slot.
     */
    private ChatStore planningWindowFor(CompanionState owner, GoalSet set, InterruptedPlanning resumed) {
        ChatStore window = resumed != null && resumed.window() != null ? resumed.window() : planningWindow(owner);
        String state;
        if (window.file() == null) {
            state = "memory-only";
        } else if (resumed != null) {
            // The work this resumes was written in this very window, under the route it was admitted for.
            state = "kept";
        } else {
            PlanningWindow.Identity identity = planningWindowIdentity(owner, set);
            if (PlanningWindow.matches(window.file(), identity)) {
                state = "kept";
            } else {
                window.clearAll();
                state = "cleared (route changed)";
            }
            PlanningWindow.writeMeta(window.file(), identity);
        }
        List<JsonObject> held = window.history();
        LOGGER.info("[minesystem] planning window: {} messages, ~{} tokens, {}", held.size(),
                TokenEstimator.estimate(held), state);
        return window;
    }

    /**
     * The planning follow-up (docs/DESIGN_PLANNING_BRIEF.md). Without a current saved route there is
     * nothing to plan: she says in one line that the route is being worked out. Otherwise the brief is
     * read in code, a lean planning request - no persona, no chat, only the planning tools - makes the
     * decisions in a throwaway conversation, and she announces what was actually done in her own turn.
     * All of it runs on this loop's worker, one step after another.
     */
    protected com.minesystem.goals.PlanningOutcome promotePlannedGoal(
            CompanionState owner, GoalSet set, java.util.function.BooleanSupplier current) {
        return com.minesystem.goals.PackPlanningController.tryPromotePlannedQueue(owner, set, current);
    }

    private boolean runPlanningFollowup(CompanionState owner, ChatStore conversation,
                                        java.util.function.BooleanSupplier guard,
                                        long cancellationGeneration, AgentCallback cb) {
        java.util.function.BooleanSupplier current = () -> cancellationGeneration == planningCancellationGeneration
                && guard.getAsBoolean();
        planningEventBinding.set(guard);
        try {
            if (!current.getAsBoolean()) { planningCancelled(guard, cb, false); return false; }
            GoalSet set = planningGoalSet(owner);
            String route = savedPlanningRoute(owner, set);
            if (route == null || route.isBlank()) {
                packPlanningRunning = false;
                enqueuePlanningAnnouncement(com.minesystem.goals.PackPlanningController.WAITING_OBSERVATION,
                        null, owner, conversation, guard, cancellationGeneration, cb);
                return true;
            }
            List<com.minesystem.goals.PlanningOutcome.Call> calls = new java.util.concurrent.CopyOnWriteArrayList<>();
            InterruptedPlanning resumed = interruptedPlanning;
            interruptedPlanning = null;
            if (resumed != null && resumed.owner() != owner) resumed = null;
            if (resumed == null && owner != null && set != null
                    && !com.minesystem.goals.PackRouteTool.hasCurrentGoal(set, owner.goals())) {
                var promoted = promotePlannedGoal(owner, set, current);
                if (promoted != null && promoted.workDone()) {
                    LOGGER.info("[minesystem] planning mode: queued-continuation (promoted goal, 0 planning rounds)");
                    attachPlanningRecipes(owner, guard, current, List.of(), promoted);
                    ChatStore window = planningWindowFor(owner, set, null);
                    int runStart = Math.max(0, window.history().size());
                    window.add(PlanningWindow.noteMsg("【队列自动衔接】" + promoted.observation("")));
                    window.add(LlmClient.assistantMsg(promoted.receiptText()));
                    PlanningWindow.finish(window, runStart, promoted.receiptText());
                    if (guard.getAsBoolean()) {
                        try {
                            conversationStore().add(
                                    ChatStore.planningReceiptMsg(promoted.receiptLabel(), promoted.receiptText()),
                                    ChatStore.TIER_TOOL);
                        } catch (RuntimeException unavailable) {
                            LOGGER.warn("[minesystem] planning receipt not stored: {}", unavailable.toString());
                        }
                    }
                    if (!current.getAsBoolean()) {
                        if (guard.getAsBoolean()) planningResultNotice(promoted.template(), guard);
                        planningCancelled(guard, cb, false);
                        return false;
                    }
                    packPlanningRunning = false;
                    enqueuePlanningAnnouncement(promoted.observation(""), promoted.template(),
                            promoted.cardIds(), owner, conversation, guard, cancellationGeneration, cb);
                    return true;
                }
            }
            // A finished segment whose plan is still saved continues from that plan: the brief already says what
            // comes next, so the whole route and the chapter tables would only re-read a decided stretch. Field
            // measurement (0.15.166): about 245k prompt tokens over seven rounds for one guiding task ticked.
            boolean continuation = com.minesystem.goals.PlanningContinuation.applies(set,
                    owner == null ? null : owner.goals());
            LOGGER.info("[minesystem] planning mode: {} (goal set {}, saved route {} chars)",
                    continuation ? "continuation" : "full", set == null ? "none" : set.id,
                    route.length());
            if (resumed != null) calls.addAll(resumed.calls());
            ChatStore window = planningWindowFor(owner, set, resumed);
            // The window already holds the calls and their results; the note only says the work above is still valid.
            String resumeNote = resumed == null ? ""
                    : resumed.window() != null ? INTERRUPTED_PLANNING_RESUMED : interruptedPlanningNote(resumed.calls());
            AgentLoop[] ran = {null};
            PlanningTerminal terminal = new PlanningTerminal();
            AgentLoop parent = this;
            int runStart = 0;
            List<com.minesystem.goals.PlanningOutcome.Call> briefRecipeCalls = new java.util.concurrent.CopyOnWriteArrayList<>();
            packPlanningBinding.set(current);
            try {
                com.minesystem.goals.PlanningBrief.Reader reads = (name, args) -> {
                    String out = executePackPlanningTool(new LlmClient.ToolCall("brief-" + name, name, args.toString()), args);
                    if ("find_recipes".equals(name)) {
                        briefRecipeCalls.add(new com.minesystem.goals.PlanningOutcome.Call(name, args.deepCopy(), out));
                    }
                    return out;
                };
                List<String> receipts = com.minesystem.goals.PlanningBrief.planningReceipts(conversation.transcriptHistory());
                com.minesystem.goals.PlanningWindowFacts windowFacts =
                        com.minesystem.goals.PlanningWindowFacts.scan(window.history());
                String brief = continuation
                        ? com.minesystem.goals.PlanningBrief.buildContinuation(owner, set, conversation.pinned(),
                                conversation.history(), receipts, windowFacts, reads)
                        : com.minesystem.goals.PlanningBrief.build(owner, set, conversation.pinned(),
                                conversation.history(), receipts, windowFacts, reads);
                windowFacts.recordBrief(brief);
                if (!current.getAsBoolean()) { planningCancelled(guard, cb, false); return false; }
                // This run's own turn in the window is its brief, stored like any other message: the request ends
                // with it, and every later round extends that request rather than re-sending the brief (0.15.167).
                runStart = resumed == null ? -1 : PlanningWindow.lastBriefIndex(window.history());
                if (resumed == null) {
                    window.add(PlanningWindow.briefMsg(brief));
                    runStart = PlanningWindow.lastBriefIndex(window.history());
                } else if (!resumeNote.isBlank()) {
                    // Never a second brief: the window's brief already is this run's own, and the note says so.
                    window.add(PlanningWindow.noteMsg(resumeNote));
                }
                if (runStart < 0) runStart = Math.max(0, window.history().size() - 1);
                LlmClient planningClient = createPlanningClient();
                AgentLoop child = new AgentLoop(window, toolRegistry, planningClient) {
                    // Its own request floor, as route analysis has: DeepSeek counts reasoning against max_tokens,
                    // and with the player's 4096 a planning round over large lookups thought its whole budget away
                    // and ended truncated with no answer (field report 2026-11-14 23:36). Ordinary chat is untouched.
                    // The window is bounded like a chat window, so the loop's own compaction trims the older runs.
                    @Override protected ProviderSpec providerForTurn() {
                        return withPlanningContextBudget(withPlanningOutputFloor(parent.providerForTurn()));
                    }
                    @Override protected CompanionState planningState() { return parent.planningState(); }
                    @Override protected String buildSituation(boolean story) { return ""; }
                    @Override protected JsonObject routeMessage() { return null; }
                    @Override protected String executePackPlanningTool(LlmClient.ToolCall call, JsonObject args) {
                        String duplicate = windowFacts.checkDuplicate(call.name(), args,
                                owner == null ? null : owner.goals());
                        if (duplicate != null) {
                            LOGGER.info("[minesystem] planning dedup hit: {}", call.name());
                            return duplicate;
                        }
                        String output = parent.executePackPlanningTool(call, args);
                        windowFacts.recordCall(call.name(), args, output);
                        calls.add(new com.minesystem.goals.PlanningOutcome.Call(call.name(), args.deepCopy(), output));
                        return output;
                    }
                    @Override protected boolean planningWorkDone() {
                        return com.minesystem.goals.PlanningOutcome.from(calls, null).workDone();
                    }
                    @Override protected boolean planningHasAction() {
                        return com.minesystem.goals.PlanningOutcome.from(calls, null).hasAction();
                    }
                };
                // The whole route and the same rules on every run, a continuation included: the system prompt is the
                // prefix the provider caches, so it must not change shape between modes (0.15.167). What a
                // continuation saves is the brief, which comes from the finished segment's own plan and chapter.
                child.planningRoute = route;
                child.planningContinuation = continuation;
                child.planningBriefStored = true;
                if (resumed != null && resumed.reasoning() != null) child.planningReasoningSeed = resumed.reasoning();
                ran[0] = child;
                activePlanningChild = child;
                child.packPlanningBinding.set(current);
                try {
                    child.runTurn(brief, false, null, terminal);
                } finally {
                    child.packPlanningBinding.remove();
                    activePlanningChild = null;
                    child.executor.shutdownNow();
                }
            } finally {
                packPlanningBinding.remove();
            }
            boolean yielded = planningYieldRequested;
            planningYieldRequested = false;
            if (yielded && terminal.status == TurnStatus.CANCELLED && current.getAsBoolean()) {
                // Not a stop: the user's message goes first, and this work is picked up afterwards.
                interruptedPlanning = new InterruptedPlanning(owner, List.copyOf(calls), window,
                        ran[0] == null ? java.util.Map.of() : java.util.Map.copyOf(ran[0].lastTurnReasoning));
                planningYieldedOwner = owner;
                LOGGER.info("[minesystem] automatic planning paused for the user's message ({} calls kept)", calls.size());
                cb.onCancelled("");
                return false;
            }
            // The run is over - finished, failed, truncated or stopped - so what it left in the window is tidied
            // now: decisions in full, the lookups as their gist. A run that stepped aside keeps its window as it
            // is, because the work in it is not finished and the next request continues it.
            var outcome = com.minesystem.goals.PlanningOutcome.from(calls, id -> {
                var goal = set == null ? null : set.node(id);
                return goal == null ? null : goal.title;
            });
            // When planningWorkDone() short-circuited right after tool results, terminal.text is empty; append a
            // compact factual closing assistant message so the next planning wave never starts at a tool->user
            // boundary (which induced DeepSeek into hallucinating a text-only handoff without calling any tools).
            String windowHandoff = terminal.text != null && !terminal.text.isBlank()
                    ? terminal.text
                    : (outcome.hasAction() ? "本轮规划已完成：" + outcome.receiptLabel() : "");
            PlanningWindow.finish(window, runStart, windowHandoff);
            writePlanningTrace(calls, terminal);
            if (outcome.hasAction()) {
                List<com.minesystem.goals.PlanningOutcome.Call> recipeCalls = new ArrayList<>(briefRecipeCalls);
                recipeCalls.addAll(calls);
                attachPlanningRecipes(owner, guard, current, recipeCalls, outcome);
            }
            // What was done stays in the transcript, whatever happens next; later planning runs read it back.
            if (outcome.hasAction() && guard.getAsBoolean()) {
                try {
                    conversationStore().add(ChatStore.planningReceiptMsg(outcome.receiptLabel(), outcome.receiptText()),
                            ChatStore.TIER_TOOL);
                } catch (RuntimeException unavailable) {
                    LOGGER.warn("[minesystem] planning receipt not stored: {}", unavailable.toString());
                }
            }
            if (!current.getAsBoolean() || terminal.status == TurnStatus.CANCELLED) {
                // A stop cannot undo completed effects or authorize another model request.
                if (outcome.hasAction() && guard.getAsBoolean()) planningResultNotice(outcome.template(), guard);
                planningCancelled(guard, cb, false);
                return false;
            }
            if (outcome.hasAction()) {
                packPlanningRunning = false;
                enqueuePlanningAnnouncement(outcome.observation(terminal.text), outcome.template(),
                        outcome.cardIds(), owner, conversation, guard, cancellationGeneration, cb);
                return true;
            }
            TurnStatus status = terminal.status == null ? TurnStatus.ERROR : terminal.status;
            switch (status) {
                case COMPLETE -> cb.onComplete("");
                case CANCELLED -> planningCancelled(guard, cb, false);
                case TRUNCATED -> cb.onTruncated("");
                default -> cb.onError(terminal.reason.isBlank() ? "automatic planning did not finish" : terminal.reason);
            }
            return false;
        } finally {
            planningEventBinding.remove();
        }
    }

    /** Collects verified modpack recipe notes for the planned segment and persists them for main-thread replies. */
    private void attachPlanningRecipes(CompanionState owner,
                                       java.util.function.BooleanSupplier guard,
                                       java.util.function.BooleanSupplier current,
                                       List<com.minesystem.goals.PlanningOutcome.Call> recipeCalls,
                                       com.minesystem.goals.PlanningOutcome outcome) {
        if (outcome == null) return;
        com.minesystem.goals.PlanningBrief.Reader reader = null;
        boolean canLookup = current != null && current.getAsBoolean()
                && toolRegistry != null && !toolRegistry.toOpenAiTools("find_recipes").isEmpty();
        if (canLookup) {
            reader = (name, args) -> {
                if (!current.getAsBoolean()) return "";
                java.util.function.BooleanSupplier prev = packPlanningBinding.get();
                packPlanningBinding.set(current);
                try {
                    return executePackPlanningTool(
                            new LlmClient.ToolCall("recipe-note-" + name, name, args.toString()), args);
                } finally {
                    if (prev == null) packPlanningBinding.remove();
                    else packPlanningBinding.set(prev);
                }
            };
        }
        String verified = com.minesystem.goals.PlanningRecipeNotes.collect(
                recipeCalls, outcome.questTargetItems(), reader);
        outcome.withVerifiedRecipes(verified);
        if (owner != null && !owner.isReadOnly() && owner.goals() != null
                && (guard == null || guard.getAsBoolean())
                && (!verified.isEmpty() || outcome.workDone() || !outcome.cardIds().isEmpty())) {
            owner.goals().setRouteRecipes(verified);
            java.util.LinkedHashSet<String> cardIds = new java.util.LinkedHashSet<>(outcome.cardIds());
            if (cardIds.isEmpty() && owner.goals().routeSummary != null && !owner.goals().routeSummary.isBlank()) {
                try {
                    for (var card : com.minesystem.knowledge.Cards.resolveMentionedCards(owner.goals().routeSummary)) {
                        if (card != null && card.id != null && !card.id.isBlank()) cardIds.add(card.id);
                    }
                } catch (RuntimeException | LinkageError unavailable) {
                    // CardStore unavailable in headless tests.
                }
            }
            if (!cardIds.isEmpty()) {
                owner.goals().setRouteCardIds(cardIds);
                attachPlanningCardsToQuest(outcome.createdQuestId(), cardIds);
            }
            try {
                owner.saveWorld();
            } catch (RuntimeException unavailable) {
                LOGGER.debug("[minesystem] verified planning recipes not persisted: {}", unavailable.toString());
            }
        }
    }

    private static void attachPlanningCardsToQuest(String questId, java.util.Collection<String> cardIds) {
        if (questId == null || questId.isBlank() || cardIds == null || cardIds.isEmpty()) return;
        try {
            var store = com.minesystem.tasks.QuestStore.forCurrentWorld();
            if (store == null) return;
            var quest = store.get(questId);
            if (quest == null) return;
            java.util.LinkedHashSet<String> merged = new java.util.LinkedHashSet<>();
            if (quest.cardIds != null) merged.addAll(quest.cardIds);
            int before = merged.size();
            for (String id : cardIds) {
                if (id != null && !id.isBlank() && merged.size() < 6) merged.add(id.strip());
            }
            if (merged.size() == before) return;
            quest.cardIds = new ArrayList<>(merged);
            store.put(quest);
            store.save();
            com.minesystem.client.ClientQuestAuthority.saveQuest(quest);
        } catch (RuntimeException | LinkageError unavailable) {
            // Headless tests may run without a client world or QuestStore.
        }
    }

    private final ThreadLocal<java.util.Set<String>> preDeliveredTurnCards = new ThreadLocal<>();

    /** Queues the 1-round main-conversation receipt announcement after background planning finishes. */
    private void enqueuePlanningAnnouncement(String observation, String template, CompanionState owner,
                                             ChatStore conversation, java.util.function.BooleanSupplier guard,
                                             long cancellationGeneration, AgentCallback cb) {
        enqueuePlanningAnnouncement(observation, template, List.of(), owner, conversation, guard, cancellationGeneration, cb);
    }

    private void enqueuePlanningAnnouncement(String observation, String template, List<String> deliveredCardIds,
                                             CompanionState owner, ChatStore conversation,
                                             java.util.function.BooleanSupplier guard,
                                             long cancellationGeneration, AgentCallback cb) {
        synchronized (requestGate) {
            if (executor.isShutdown() || ordinaryRequestBlocked()
                    || cancellationGeneration != planningCancellationGeneration || !guard.getAsBoolean()) {
                if (guard.getAsBoolean() && template != null && !template.isBlank()) {
                    planningResultNotice(template, guard);
                }
                finishPackPlanningAdmitted();
                planningCancelled(guard, cb, false);
                return;
            }
            if (!isBusy()) {
                cancelled = false;
                llmClient.resetCancel();
            }
            try {
                submitOrdinary(() -> {
                    planningEventBinding.set(guard);
                    try {
                        if (cancellationGeneration != planningCancellationGeneration || !guard.getAsBoolean()) {
                            if (guard.getAsBoolean() && template != null && !template.isBlank()) {
                                planningResultNotice(template, guard);
                            }
                            planningCancelled(guard, cb, true);
                            return;
                        }
                        cancelled = false;
                        llmClient.resetCancel();
                        notifyProactivePlanningSpoken(owner);
                        announcePlanning(observation, template, deliveredCardIds, cb);
                    } finally {
                        planningEventBinding.remove();
                        finishPackPlanningAdmitted();
                    }
                });
            } catch (RuntimeException rejected) {
                finishPackPlanningAdmitted();
                throw rejected;
            }
        }
    }

    /** Tells ProactiveController a planning handoff just spoke so it does not repeat the same completion. */
    private static void notifyProactivePlanningSpoken(CompanionState owner) {
        try {
            var proactive = com.minesystem.AisysMod.getProactive();
            if (proactive == null) return;
            var mc = net.minecraft.client.Minecraft.getInstance();
            if (mc != null && !mc.isSameThread()) mc.execute(() -> proactive.onPlanningSpoken(owner));
            else proactive.onPlanningSpoken(owner);
        } catch (RuntimeException | LinkageError unavailable) {
            // Headless tests have no Minecraft client or proactive controller.
        }
    }

    /**
     * The last planning request's calls, in order, with their arguments and receipts, and how it ended:
     * config/minesystem/planning-trace.txt, replaced every run. The log leaves this content out; the
     * trace is what shows why a run went the way it did.
     */
    private static void writePlanningTrace(List<com.minesystem.goals.PlanningOutcome.Call> calls, PlanningTerminal terminal) {
        try {
            StringBuilder out = new StringBuilder("planning run ").append(java.time.LocalDateTime.now())
                    .append(" status=").append(terminal.status).append('\n');
            int index = 0;
            for (var call : calls) {
                out.append("\n#").append(++index).append(' ').append(call.name()).append(' ')
                        .append(call.args() == null ? "{}" : call.args().toString()).append("\n→ ")
                        .append(call.output() == null ? "" : clipNote(call.output(), 2000)).append('\n');
            }
            if (!terminal.text.isBlank()) out.append("\nhandoff: ").append(terminal.text).append('\n');
            if (!terminal.reason.isBlank()) out.append("\nreason: ").append(terminal.reason).append('\n');
            java.nio.file.Path file = java.nio.file.Path.of("config", "minesystem", "planning-trace.txt");
            java.nio.file.Files.createDirectories(file.getParent());
            java.nio.file.Files.writeString(file, out.toString(), StandardCharsets.UTF_8);
        } catch (Exception unavailable) {
            LOGGER.debug("[minesystem] planning trace not written: {}", unavailable.toString());
        }
    }

    private void planningCancelled(java.util.function.BooleanSupplier guard, AgentCallback cb) {
        planningCancelled(guard, cb, true);
    }

    private void planningCancelled(java.util.function.BooleanSupplier guard, AgentCallback cb, boolean onMainThread) {
        synchronized (requestGate) {
            if (guard.getAsBoolean() && (onMainThread || !isBusy())) {
                turnOutcome = new TurnOutcome(TurnStatus.CANCELLED, "", "规划已停止，已完成的操作不会撤销。");
                activeOrdinaryTerminal = true;
            }
        }
        cb.onCancelled("");
    }

    /** Recheck on the actual client-thread publication, not just when the notice is scheduled. */
    protected void planningResultNotice(String text, java.util.function.BooleanSupplier guard) {
        var mc = net.minecraft.client.Minecraft.getInstance();
        if (mc != null && !mc.isSameThread()) {
            awaitProactiveGate(com.minesystem.proactive.ProactiveReadyGate.shared(), () -> guard.getAsBoolean() && !executor.isShutdown(), ANNOUNCE_WAIT_CAP_MS);
        }
        if (mc == null || text == null || text.isBlank()) return;
        mc.execute(() -> {
            if (guard.getAsBoolean()) {
                LOGGER.info("[minesystem] planning result: {}", text);
            }
        });
    }

    /** The current saved route to plan from, or empty; a seam for fixtures without a world. */
    protected String savedPlanningRoute(CompanionState owner, GoalSet set) {
        return com.minesystem.goals.PackPlanningController.savedRouteSummary(owner, set);
    }

    private static final long ANNOUNCE_WAIT_CAP_MS = 60_000L;

    private boolean planningAnnouncementWanted() {
        java.util.function.BooleanSupplier binding = planningEventBinding.get();
        return !cancelled && !executor.isShutdown() && (binding == null || binding.getAsBoolean());
    }

    /**
     * Parks the calling worker (not the client thread) until the proactive gate is open, the
     * announcement is no longer wanted, or {@code capMs} passes. Returns whether the gate is open.
     * A player message opens the gate, so it never waits behind this.
     */
    public static boolean awaitProactiveGate(com.minesystem.proactive.ProactiveReadyGate gate,
                                      java.util.function.BooleanSupplier wanted, long capMs) {
        long start = System.currentTimeMillis();
        while (!gate.ready(System.currentTimeMillis())) {
            if (!wanted.getAsBoolean() || System.currentTimeMillis() - start >= capMs) return false;
            try { Thread.sleep(100L); }
            catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); return false; }
        }
        return true;
    }

    /** Her one speak-only turn about the planning; a failed turn falls back to {@code template} when given. */
    private void announcePlanning(String observation, String template, List<String> deliveredCardIds, AgentCallback cb) {
        // Planning itself has finished; only her unprompted telling waits until the client has settled.
        awaitProactiveGate(com.minesystem.proactive.ProactiveReadyGate.shared(), this::planningAnnouncementWanted, ANNOUNCE_WAIT_CAP_MS);
        AgentCallback delivery = new AnnouncementFallback(cb, template, planningEventBinding.get());
        java.util.Set<String> prevCards = preDeliveredTurnCards.get();
        if (deliveredCardIds != null && !deliveredCardIds.isEmpty()) {
            preDeliveredTurnCards.set(new java.util.LinkedHashSet<>(deliveredCardIds));
        }
        try {
            runTurn(proactivePrompt(observation), false, com.minesystem.goals.PackPlanningController.ANNOUNCE_INSTRUCTION,
                    false, false, false, delivery);
        } finally {
            if (prevCards == null) preDeliveredTurnCards.remove();
            else preDeliveredTurnCards.set(prevCards);
        }
    }

    private static final java.util.regex.Pattern TURN_CARD_ID = java.util.regex.Pattern.compile(
            "\\b(card-[a-z0-9]{4,24}-[a-f0-9]{1,8})\\b", java.util.regex.Pattern.CASE_INSENSITIVE);

    private static void recordDeliveredCardIfAny(String toolName, JsonObject args, String output,
                                                 java.util.Set<String> delivered) {
        if (delivered == null || (!"make_card".equals(toolName) && !"show_card".equals(toolName))) return;
        if (output == null || output.isBlank() || output.startsWith("Error")) return;
        java.util.regex.Matcher m = TURN_CARD_ID.matcher(output.split("\\R", 2)[0]);
        if (m.find()) {
            delivered.add(m.group(1));
        } else if (args != null && args.has("id") && args.get("id").isJsonPrimitive()) {
            String id = args.get("id").getAsString().strip();
            if (!id.isEmpty()) delivered.add(id);
        }
    }

    private static void surfaceMentionedCardsInTurn(String spoken, java.util.Set<String> alreadyDelivered) {
        if (spoken == null || spoken.isBlank()) return;
        try {
            com.minesystem.knowledge.Cards.surfaceMentionedCards(spoken, alreadyDelivered);
        } catch (Throwable unavailable) {
            // Headless tests may run without a card directory.
        }
    }

    /**
     * The planning request's system prompt: its rules and the whole saved route, on every run.
     *
     * <p>0.15.166 switched a continuation to shorter rules without the route. That made the two modes share no
     * cached prefix at all, and the window (0.15.167) is worth nothing if the one thing in front of it changes
     * shape between runs: the prompt is now the same bytes whenever the route is, so a run re-reads only what the
     * last one added. What a continuation saves is the brief - its own plan and chapter, no pack tables.
     */
    private String planningSystemPrompt() {
        String route = planningRoute == null ? "" : planningRoute.strip();
        return com.minesystem.goals.PackPlanningController.PLANNING_RULES
                + (route.isEmpty() ? "" : "\n\n# 整合包路线（整份，用来认章节、判断方向）\n" + route);
    }

    /**
     * This planning request's round bound: a continuation plans one short chain, so it keeps a shorter one.
     *
     * <p>Only the bounds are shortened (0.15.167): the system prompt and the whole route are the same in both
     * modes, because that prompt is the cached prefix the window extends.
     */
    private int planningMaxRounds() {
        int configured = planningLimit(() -> com.minesystem.config.AisysConfig.PLANNING_MAX_ROUNDS.get(),
                PLANNING_MAX_ROUNDS);
        return planningContinuation ? continuationBound(configured, CONTINUATION_MAX_ROUNDS) : configured;
    }

    /** The round a planning request is told to stop looking and write: shorter again for a continuation. */
    private int planningWrapUpRound() {
        int configured = planningLimit(() -> com.minesystem.config.AisysConfig.PLANNING_WRAP_UP_ROUND.get(),
                PLANNING_WRAP_UP_ROUND);
        return planningContinuation ? continuationBound(configured, CONTINUATION_WRAP_UP_ROUND) : configured;
    }

    /** The planning request's end, kept for the follow-up; nothing of it reaches the player directly. */
    private static final class PlanningTerminal implements AgentCallback {
        private volatile TurnStatus status;
        private volatile String text = "";
        private volatile String reason = "";
        @Override public void onChunk(String delta) { }
        @Override public void onComplete(String value) { status = TurnStatus.COMPLETE; text = value == null ? "" : value; }
        @Override public void onCancelled(String partial) { status = TurnStatus.CANCELLED; }
        @Override public void onTruncated(String partial) { status = TurnStatus.TRUNCATED; text = partial == null ? "" : partial; }
        @Override public void onError(String error) { status = TurnStatus.ERROR; reason = error == null ? "" : error; }
    }

    /** Completed effects survive a failed announcement, but never escape their original binding. */
    private final class AnnouncementFallback implements AgentCallback {
        private final AgentCallback delegate;
        private final String template;
        private final java.util.function.BooleanSupplier guard;
        AnnouncementFallback(AgentCallback delegate, String template, java.util.function.BooleanSupplier guard) {
            this.delegate = delegate; this.template = template; this.guard = guard;
        }
        private boolean current() { return guard != null && guard.getAsBoolean(); }
        private boolean hasTemplate() { return template != null && !template.isBlank(); }
        private void notice() { if (current() && hasTemplate()) planningResultNotice(template, guard); }
        @Override public void onChunk(String delta) { if (current() && !cancelled) delegate.onChunk(delta); }
        @Override public void onComplete(String fullText) {
            if (!current() || cancelled) { onCancelled(""); return; }
            delegate.onComplete(fullText);
        }
        @Override public void onLineEnd(String line) { if (current() && !cancelled) delegate.onLineEnd(line); }
        @Override public void onLineBreak(String expression) { if (current() && !cancelled) delegate.onLineBreak(expression); }
        @Override public void onCancelled(String partial) { notice(); planningCancelled(guard, delegate); }
        @Override public void onTruncated(String partial) {
            if (!current() || cancelled) { onCancelled(""); return; }
            if (hasTemplate()) { notice(); delegate.onComplete(""); }
            else delegate.onTruncated(partial);
        }
        @Override public void onError(String error) {
            if (!current() || cancelled) { onCancelled(""); return; }
            if (hasTemplate()) { notice(); delegate.onComplete(""); }
            else delegate.onError(error);
        }
    }

    /**
     * Runs the pack route analysis in the background (docs/HANDOFF_ROUTE_THREE_STEPS.md): code sends the whole
     * goal graph once and asks for the route in three small forced-tool steps, one request at a time, on a
     * client dedicated to the analysis. Separate from ordinary chat requests and history; the callback gets one
     * status-only result.
     */
    public boolean sendPackAnalysis(java.util.function.BooleanSupplier binding, AgentCallback cb) {
        java.util.Objects.requireNonNull(binding);
        CompanionState capturedState = planningState();
        ChatStore capturedConversation = chatStore;
        try {
            if (executor.isShutdown() || !binding.getAsBoolean()) return false;
            synchronized (packAnalysisGate) {
                if (activePackAnalysis != null) return false;
                ProviderSpec capturedProvider = providerForTurn();
                LlmClient analysisClient = createPackAnalysisClient();
                // Each step's answer is small; the floor only keeps reasoning from crowding it out.
                analysisClient.requireMinimumOutputTokens(16_384);
                java.util.function.BooleanSupplier ownerGuard =
                        () -> !executor.isShutdown() && sameConversation(capturedConversation, chatStore)
                                && planningState() == capturedState && binding.getAsBoolean();
                com.minesystem.goals.GoalSet set = planningGoalSet(capturedState);
                com.minesystem.goals.PackRouteAnalyzer analyzer = new com.minesystem.goals.PackRouteAnalyzer(
                        capturedState, set, ownerGuard,
                        (messages, tools, toolName) -> {
                            int step = "route_structure".equals(toolName) ? 1
                                    : "route_main_line".equals(toolName) ? 2
                                    : "route_notes".equals(toolName) ? 3 : 0;
                            try (var ignoredScope = com.minesystem.llm.LlmUsageTracker.scope("pack_analysis", step)) {
                                return analysisClient.chatForcing(capturedProvider, messages, tools, toolName, chunk -> { });
                            }
                        },
                        analysisClient::cancel, com.minesystem.goals.PackPlanningController::planningNotice);
                activePackAnalysis = analyzer;
                try {
                    packAnalysisExecutor().submit(() -> runPackAnalysis(analyzer, cb));
                } catch (RuntimeException rejected) {
                    activePackAnalysis = null;
                    throw rejected;
                }
                return true;
            }
        } catch (Throwable failure) {
            if (failure instanceof VirtualMachineError || failure instanceof ThreadDeath) throw (Error) failure;
            if (cb != null) cb.onError(PACK_ANALYSIS_FAILURE);
            return false;
        }
    }

    /** The goal graph the route analysis reads; tests replace it. */
    protected com.minesystem.goals.GoalSet planningGoalSet(CompanionState state) {
        return state == null || state.goals() == null ? null
                : com.minesystem.goals.GoalRegistry.find(state.goals().goalSetId);
    }

    private void runPackAnalysis(com.minesystem.goals.PackRouteAnalyzer analyzer, AgentCallback cb) {
        TurnStatus status = TurnStatus.ERROR;
        boolean saved = false;
        try {
            com.minesystem.goals.PackRouteAnalyzer.Outcome outcome = analyzer.run();
            saved = outcome.saved();
            status = switch (outcome.phase()) {
                case DONE -> TurnStatus.COMPLETE;
                case CANCELLED -> TurnStatus.CANCELLED;
                default -> TurnStatus.ERROR;
            };
        } catch (Throwable failure) {
            LOGGER.warn("[minesystem] route analysis worker failed ({})", failure.getClass().getSimpleName());
            if (failure instanceof VirtualMachineError || failure instanceof ThreadDeath) throw (Error) failure;
        } finally {
            synchronized (packAnalysisGate) {
                if (activePackAnalysis == analyzer) activePackAnalysis = null;
            }
        }
        if (cb != null) cb.onPackAnalysisFinished(status, saved);
    }

    private java.util.concurrent.ExecutorService packAnalysisExecutor;

    private synchronized java.util.concurrent.ExecutorService packAnalysisExecutor() {
        if (packAnalysisExecutor == null) {
            packAnalysisExecutor = java.util.concurrent.Executors.newSingleThreadExecutor(runnable -> {
                Thread thread = new Thread(runnable, "Aisys-RouteAnalysis");
                thread.setDaemon(true);
                return thread;
            });
        }
        return packAnalysisExecutor;
    }

    /** True from submission until the analysis has ended. */
    public boolean isPackAnalysisBusy() {
        return activePackAnalysis != null;
    }

    /** Cancels only the analysis request in flight; {@link #cancel()} remains main-chat-only. */
    public void cancelPackAnalysis() {
        com.minesystem.goals.PackRouteAnalyzer analyzer = activePackAnalysis;
        if (analyzer != null) analyzer.cancel();
    }

    /**
     * A turn the companion starts itself: same machinery as a reply, but it never executes tools.
     * The complete stable tool schema is still sent so provider cache prefixes do not change.
     *
     * <p>{@code instruction} is sent as a one-off system note and never stored, so
     * the persona's own wording for speaking up reaches the model without becoming
     * part of the conversation.
     *
     * <p>The request does carry a user message - a synthetic one, also unstored.
     * Not every endpoint accepts a conversation without a user turn: the gateway in
     * use answers such a request with HTTP 400 "Request contains an invalid
     * argument", which is why an unprompted line could never be produced. The
     * placeholder keeps the request well-formed without putting words in the
     * player's mouth in the transcript.
     */
    public void sendProactive(String observation, String instruction, AgentCallback cb) {
        sendProactive(observation, instruction, false, cb);
    }

    /** First meetings are held back until the complete reply passes the dialogue guard. */
    public boolean sendProactive(String observation, String instruction, boolean firstMeeting, AgentCallback cb) {
        synchronized (requestGate) {
            // Defensive: the controller already refuses while the client settles; never start unprompted speech then.
            if (!com.minesystem.proactive.ProactiveReadyGate.shared().ready(System.currentTimeMillis())) return false;
            boolean completedActiveTurn = ordinaryRequestsActive > 0 && activeOrdinaryTerminal;
            if (executor.isShutdown() || busy || ordinaryRequestBlocked()
                    || ordinaryRequestsQueued > ordinaryRequestsActive
                    || (ordinaryRequestsActive > 0 && !completedActiveTurn)) return false;
            proactiveSuperseded = false;
            submitOrdinary(() -> runTurn(proactivePrompt(observation), false, instruction,
                    firstMeeting, firstMeeting, true, cb));
            return true;
        }
    }
    public void sendFirstMeetingSituation(String observation, String instruction, AgentCallback cb) {
        synchronized (requestGate) {
            if (ordinaryRequestBlocked()) {
                if (cb != null) cb.onError("daily affinity review is still running");
                return;
            }
            submitOrdinary(() -> runTurn(proactivePrompt(observation), false, instruction, true, false, cb));
        }
    }

    /** Runs an internal, non-transcript daily relationship review against a captured save. */
    public void sendAffinityReview(CompanionState state, ChatStore store, long minecraftDay, AgentCallback cb) {
        synchronized (requestGate) {
            if (busy || ordinaryRequestsQueued > 0 || affinityReviewReserved || affinityReviewBusy) {
                if (cb != null) cb.onError("agent loop is already busy");
                return;
            }
            affinityReviewCancelRequested = false;
            affinityReviewReserved = true;
            try {
                executor.submit(() -> runAffinityReview(state, store, minecraftDay, cb));
            } catch (RuntimeException e) {
                affinityReviewReserved = false;
                if (cb != null) cb.onError(e.getMessage() == null ? e.toString() : e.getMessage());
            }
        }
    }

    /** Compatibility seam for callers that only have the currently bound save. */
    public void sendAffinityReview(long minecraftDay, AgentCallback cb) {
        CompanionContext companion = AisysMod.companion();
        CompanionState state = companion == null ? null : companion.state();
        sendAffinityReview(state, chatStore, minecraftDay, cb);
    }

    /**
     * Executes a private review turn. It intentionally does not use {@link #runTurn}: a review must
     * not write a situation, synthetic user message, assistant reply, tool result, story reveal or
     * any other row to the player's conversation.
     */
    private void runAffinityReview(CompanionState state, ChatStore store, long minecraftDay,
                                   AgentCallback cb) {
        busy = true;
        affinityReviewBusy = true;
        int round = 0;
        StringBuilder streamed = new StringBuilder();
        try {
            cancelled = false;
            llmClient.resetCancel();
            if (affinityReviewCancelRequested) {
                cb.onCancelled("");
                return;
            }
            if (state == null || store == null || !isCurrentReviewBinding(state, store)) {
                cb.onError("companion binding changed before affinity review");
                return;
            }

            String evidence = recentDialogueForReview(store.history());
            if (evidence.isBlank()) {
                cb.onComplete("");
                return;
            }

            ProviderSpec spec = AisysConfig.resolved();
            String systemPrompt = buildAffinityReviewSystemPrompt(state);
            List<JsonObject> reviewHistory = new ArrayList<>();
            if (systemPrompt != null && !systemPrompt.isBlank()) {
                JsonObject system = new JsonObject();
                system.addProperty("role", "system");
                system.addProperty("content", systemPrompt);
                reviewHistory.add(system);
            }

            // Evidence and review instruction travel together as one request-only user message so
            // protocols that hoist role="system" never rewrite byte 0, and only adjust_affinity is declared.
            String gameplayFacts = recentGameplayFactsForReview(state, System.currentTimeMillis());
            String reviewEvidence = gameplayFacts.isBlank() ? evidence : evidence + "\n\n" + gameplayFacts;
            reviewHistory.add(LlmClient.userMsg(reviewEvidence + "\n\n" + INSTRUCTION_LABEL + affinityReviewPrompt(minecraftDay)));
            java.util.Set<String> reviewedDimensions = new java.util.HashSet<>();
            List<JsonObject> tools = reviewTools();

            while (true) {
                if (cancelled || affinityReviewCancelRequested) {
                    cb.onCancelled(streamed.toString());
                    return;
                }
                round++;
                if (round > 16) {
                    throw new IllegalStateException("affinity review exceeded the tool-call limit");
                }
                LlmClient.ChatResult result;
                try (var ignoredScope = com.minesystem.llm.LlmUsageTracker.scope("affinity_review", round)) {
                    result = llmClient.chat(spec, reviewHistory, tools, delta -> {
                        if (delta != null) streamed.append(delta);
                    });
                }
                if (cancelled || affinityReviewCancelRequested) {
                    cb.onCancelled(streamed.toString());
                    return;
                }
                if (result.truncated()) {
                    cb.onTruncated(streamed.toString());
                    return;
                }
                if (result.toolCalls() != null && !result.toolCalls().isEmpty()) {
                    List<LlmClient.ToolCall> calls = expandCalls(result.toolCalls());
                    reviewHistory.add(LlmClient.assistantMsgWithTools(null, calls));
                    if (!isCurrentReviewBinding(state, store)) {
                        throw new IllegalStateException("companion binding changed during affinity review");
                    }
                    for (LlmClient.ToolCall call : calls) {
                        JsonObject args = com.minesystem.llm.ToolArguments.first(call.arguments());
                        String output;
                        if (args == null) {
                            output = "Rejected: review tool arguments must be one JSON object.";
                        } else {
                            output = executeReviewTool(state, minecraftDay, reviewedDimensions,
                                    call.name(), args);
                        }
                        // Keep the provider's call/result contract in the ephemeral context, but
                        // never persist either row to ChatStore.
                        reviewHistory.add(LlmClient.toolMsg(call.id(), output));
                    }
                    continue;
                }
                if (cancelled || affinityReviewCancelRequested) {
                    cb.onCancelled(streamed.toString());
                    return;
                }
                if (!isCurrentReviewBinding(state, store)) {
                    cb.onError("companion binding changed before affinity review completion");
                    return;
                }
                cb.onComplete(result.content() == null ? "" : result.content());
                return;
            }
        } catch (LlmClient.CancelledException e) {
            cb.onCancelled(streamed.toString());
        } catch (Exception e) {
            if (cancelled || affinityReviewCancelRequested) {
                cb.onCancelled(streamed.toString());
            } else {
                String message = e.getMessage() == null ? e.toString() : e.getMessage();
                LOGGER.warn("[minesystem] daily affinity review failed after {} rounds: {}",
                        round, message);
                cb.onError(message);
            }
        } finally {
            synchronized (requestGate) {
                affinityReviewBusy = false;
                affinityReviewReserved = false;
                affinityReviewCancelRequested = false;
                busy = false;
            }
            llmClient.resetCancel();
        }
    }

    /** A review may only invoke the relationship adjustment tool. */
    private String executeReviewTool(CompanionState state, long day,
                                     java.util.Set<String> reviewedDimensions,
                                     String toolName, JsonObject args) {
        if (!"adjust_affinity".equals(toolName)) {
            return "Rejected: daily affinity review may only call adjust_affinity.";
        }
        String dimension = affinityDimension(args);
        if (dimension.isBlank()) {
            return "Rejected: dimension is required.";
        }
        if (reviewedDimensions.contains(dimension)) {
            return "Rejected: this dimension was already reviewed today.";
        }
        JsonObject normalized = args.deepCopy();
        normalized.addProperty("dimension", dimension);
        normalized.addProperty("eventId", affinityReviewEventId(day, dimension));
        String output = new com.minesystem.affinity.AffinityTools.Adjust()
                .executeForState(state, normalized);
        if (output.startsWith("Error:")) {
            throw new IllegalStateException(output);
        }
        // Only a policy-accepted result consumes this dimension for the review.
        if (output.startsWith("OK:") || output.startsWith("No change")) {
            reviewedDimensions.add(dimension);
        }
        return output;
    }

    private static String affinityDimension(JsonObject args) {
        if (args == null || !args.has("dimension") || args.get("dimension").isJsonNull()) return "";
        try {
            return args.get("dimension").getAsString().trim();
        } catch (RuntimeException e) {
            return "";
        }
    }

    private boolean isCurrentReviewBinding(CompanionState state, ChatStore store) {
        CompanionContext companion = AisysMod.companion();
        return companion != null && companion.state() == state && chatStore == store;
    }

    /** Returns only recent, concrete player/companion speech; situation and tool rows are excluded. */
    public static String recentDialogueForReview(List<JsonObject> history) {
        if (history == null || history.isEmpty()) return "";
        final int maxMessages = 24;
        final int maxChars = 12000;
        List<String> lines = new ArrayList<>();
        int chars = 0;
        for (int i = history.size() - 1; i >= 0 && lines.size() < maxMessages; i--) {
            JsonObject message = history.get(i);
            if (ChatStore.isSituation(message) || ChatStore.isPinned(message)) continue;
            String role = com.minesystem.chat.ContextManager.roleOf(message);
            if (!"user".equals(role) && !"assistant".equals(role)) continue;
            if (!message.has("content") || message.get("content").isJsonNull()) continue;
            String content;
            try {
                content = message.get("content").getAsString().trim();
            } catch (RuntimeException e) {
                continue;
            }
            if (content.isBlank()) continue;
            String line = ("user".equals(role) ? "用户：" : "你：") + content;
            if (chars + line.length() > maxChars && !lines.isEmpty()) break;
            lines.add(line);
            chars += line.length();
        }
        java.util.Collections.reverse(lines);
        if (lines.isEmpty()) return "";
        return "以下是最近真实对话的原文摘录。它只用于本次内部关系复盘，不要把复盘任务或摘录内容当作用户的新话题。\n"
                + String.join("\n", lines);
    }

    /**
     * Compact objective gameplay summary (last 24h, up to 6 entries) appended only inside private
     * daily affinity reviews so the companion can verify whether spoken promises or advice were
     * followed through without counting standalone gameplay events twice.
     */
    static String recentGameplayFactsForReview(CompanionState state, long nowMillis) {
        if (state == null || state.journal() == null || nowMillis <= 0L) return "";
        long cutoff = nowMillis - com.minesystem.affinity.AffinityPolicy.AI_DAY_MILLIS;
        List<com.minesystem.journal.JournalEntry> recent = state.journal().recent(12);
        List<String> lines = new ArrayList<>();
        for (int i = recent.size() - 1; i >= 0 && lines.size() < 6; i--) {
            com.minesystem.journal.JournalEntry entry = recent.get(i);
            if (entry == null || entry.at < cutoff || entry.at > nowMillis) continue;
            String line = entry.describe(nowMillis);
            if (line != null && !line.isBlank()) lines.add("- " + line);
        }
        if (lines.isEmpty()) return "";
        java.util.Collections.reverse(lines);
        return "【近 24 小时客观游戏记录（系统记录，非玩家原话；仅用于核对对话里的约定、计划或提醒是否兑现，不要脱离对话单独给游戏事件重复计分）】\n"
                + String.join("\n", lines);
    }

    private List<JsonObject> reviewTools() {
        List<JsonObject> registered = toolRegistry.toOpenAiTools("adjust_affinity");
        if (!registered.isEmpty()) return registered;
        return List.of(ToolRegistry.toOpenAiTool(new com.minesystem.affinity.AffinityTools.Adjust()));
    }

    private String buildAffinityReviewSystemPrompt(CompanionState state) {
        if (state == null) return stablePromptFallback();
        try {
            Persona persona = activePersona(state.personaId());
            String built = PromptBuilder.buildForAffinityReview(persona, state.effectiveAffinity());
            return built == null || built.isBlank() ? stablePromptFallback() : built;
        } catch (Throwable t) {
            LOGGER.warn("[minesystem] review prompt assembly failed: {}", t.toString());
            return stablePromptFallback();
        }
    }

    private static JsonObject reviewInstruction(long day) {
        return LlmClient.userMsg(INSTRUCTION_LABEL + affinityReviewPrompt(day));
    }
    public static String reviewEvidenceFingerprint(String evidence) {
        if (evidence == null || evidence.isBlank()) return "";
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(evidence.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(digest.length * 2);
            for (byte value : digest) hex.append(String.format("%02x", value & 0xff));
            return hex.toString();
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    /**
     * The daily event id is stable for retries of one day and dimension. A new evidence
     * fingerprint is required before a later day can review the same transcript again.
     */
    static String affinityReviewEventId(long day, String dimension) {
        return "daily-review:" + day + ":" + (dimension == null ? "" : dimension.trim());
    }

    private static String affinityDimensionDescription() {
        return String.join(", ", com.minesystem.affinity.Affinity.DIMENSIONS);
    }
    /**
     * The request-only user line for an unprompted turn: the situation, and nothing
     * else.
     *
     * <p>Wording that explains the task - "now it is your turn to speak", "the goal is
     * to ..." - invites the model to answer the instructions rather than speak as the
     * character, and what came back was a planning paragraph (often in English) with
     * the actual line after it. That is the difference from an ordinary turn, which
     * has something said TO it and comes back clean: in the same session, with the
     * same model, an ordinary reply was well formed while two unprompted ones were
     * not. What to do with the situation is the persona's business and is already in
     * its system prompt.
     */
    private static String proactivePrompt(String observation) {
        return "（" + (observation == null || observation.isBlank() ? "此刻没有什么特别的事" : observation) + "）";
    }

    /** Test seam for the line above: it is the shape the endpoint requires. */
    public static String proactivePromptForTest(String observation) {
        return proactivePrompt(observation);
    }

    /** Kept at the tail of the request; no review instructions enter the conversation log. */
    static String affinityReviewPrompt(long day) {
        String template = PromptSettings.current().affinityReview;
        return template.replace("{day}", Long.toString(day))
                .replace("{dimensions}", affinityDimensionDescription());
    }

    /** One user or proactive turn; the internal review uses a separate, ephemeral path. */
    private void runTurn(String text, boolean userInitiated, String instruction, AgentCallback cb) {
        runTurn(text, userInitiated, instruction, false, cb);
    }

    private void completeConversationAffinityTurn(CompanionState state, String expectedOwner, String expectedSession,
                                                   boolean userInitiated, boolean proactiveOpening,
                                                   String publishedText, com.minesystem.affinity.AdvicePublication advice) {
        if (state == null || !java.util.Objects.equals(expectedOwner, state.affinityOwnerKey())
                || !java.util.Objects.equals(expectedSession, conversationAffinitySession)
                || conversationAffinityState() != state || publishedText == null || publishedText.isBlank()
                || (!userInitiated && !proactiveOpening)) return;
        long evidenceAt = System.currentTimeMillis();
        if (!state.commitConversationAffinityTurn(expectedOwner, expectedSession,
                userInitiated, proactiveOpening, publishedText, evidenceAt, advice))
            LOGGER.warn("[minesystem] conversation affinity transaction was not committed");
    }

    /** State binding seam for deterministic publication tests; production reads active context. */
    protected CompanionState conversationAffinityState() {
        try {
            var companion = AisysMod.companion();
            return companion == null ? null : companion.state();
        } catch (LinkageError | RuntimeException unavailable) {
            return null;
        }
    }


    private void runTurn(String text, boolean userInitiated, String instruction,
                         boolean firstMeeting, AgentCallback cb) {
        runTurn(text, userInitiated, instruction, firstMeeting, firstMeeting, false, cb);
    }


    private void runTurn(String text, boolean userInitiated, String instruction,
                         boolean firstMeeting, boolean introductionOnly, AgentCallback downstream) {
        runTurn(text, userInitiated, instruction, firstMeeting, introductionOnly, false, downstream);
    }

    private void runTurn(String text, boolean userInitiated, String instruction,
                         boolean firstMeeting, boolean introductionOnly, boolean proactiveOpening, AgentCallback downstream) {
        Boolean previousUserInitiated = userInitiatedTurn.get();
        userInitiatedTurn.set(userInitiated);
        CompanionState affinityTurnState = conversationAffinityState();
        String affinityTurnOwner = affinityTurnState == null ? "" : affinityTurnState.affinityOwnerKey();
        String affinityTurnSession = conversationAffinitySession;
        MutableTurnSnapshot snapshot = newTurnSnapshot();
        AgentCallback cb = observeTerminal(downstream, snapshot);
        synchronized (requestGate) {
            if (turnBindingCurrent()) {
                TurnOutcome running = new TurnOutcome(TurnStatus.RUNNING, "", null);
                turnOutcome = running;
                snapshot.outcome = running;
                if (!packPlanningTurn() && planningEventBinding.get() == null) {
                    cancelled = false;
                    llmClient.resetCancel();
                }
                currentTool = null;
                toolRunning = false;
                streamingText = "";
                lastError = null;
                snapshot.exposed = !packPlanningTurn();
                activeStoryPersonaId = null;
                activeStoryChapterId = null;
            }
        }
        StringBuilder streamed = new StringBuilder();
        JsonObject requestOnlyUser = null;
        // Declared out here so the catch can say which request failed: the first one failing means
        // the endpoint or the key, and a later one means the conversation or a tool round.
        int round = 0;
        // Each tool request's reasoning, by its first call id, sent back with the rest of this turn's requests
        // and never stored: what a thinking model worked out stays with it until the turn ends.
        java.util.Map<String, String> turnReasoning = new java.util.HashMap<>();
        // A planning request picking up interrupted work starts with that work's reasoning.
        if (planningReasoningSeed != null) turnReasoning.putAll(planningReasoningSeed);
        lastTurnReasoning = turnReasoning;
        boolean emptyRetried = false;
        int planningNoActionRetries = 0;
        boolean planningNoActionNudge = false;
        java.util.Set<String> turnDeliveredCards = new java.util.LinkedHashSet<>();
        java.util.Set<String> seededCards = preDeliveredTurnCards.get();
        if (seededCards != null) turnDeliveredCards.addAll(seededCards);
        PlanningLookupGuard planningLookupGuard = packPlanningTurn() ? new PlanningLookupGuard() : null;
        // She speaks through speak on every conversational turn; background planning
        // is not conversation and keeps its plain final answer.
        final boolean speaking = !packPlanningTurn();
        // Background planning is its own request with its own prompts and tools and never
        // speaks (she announces planning in a separate turn).
        final boolean speakDeclared = !packPlanningTurn();
        final java.util.Map<String, String> speakExpressions = speakDeclared ? speakExpressions() : null;
        final int speakLimit = SpeakTool.limit();
        List<SpeakTool.Line> spokenLines = new ArrayList<>();
        // The turn has said everything it will: the next pass publishes without asking the model again.
        boolean speakDone = false;
        // A turn that ended without speaking gets one forced request; what it wrote is kept as the fallback.
        boolean forceSpeakNext = false;
        boolean speakForced = false;
        String speakDraft = null;
        // An unprompted turn normally only speaks; ordinary proactive openings may run at most one
        // local read-only observation round (item_info/list_inventory/query_quests/player_status)
        // before speaking, kept ephemeral and never written into chat history.
        final boolean unprompted = speaking && !mayExecuteTools(userInitiated);
        final boolean canProactiveObserve = unprompted && proactiveOpening
                && !firstMeeting && !introductionOnly
                && (instruction == null || !instruction.contains("不调用工具"));
        boolean proactiveObserveUsed = false;
        List<JsonObject> pendingProactiveObserveRecords = new ArrayList<>();
        List<JsonObject> pendingSpeakRecords = new ArrayList<>();
        // A line said in a prompted turn is stored and shown the moment its call has run, not when
        // the turn ends: she may go on to look something up, and what she already said is said.
        final String turnId = UUID.randomUUID().toString();
        int[] publishedLines = {0};
        try (var advice = !packPlanningTurn() && (userInitiated || proactiveOpening || firstMeeting)
                ? com.minesystem.affinity.AdvicePublication.begin(affinityTurnState, proactiveOpening || firstMeeting) : null) {
            if (cancelled || !turnBindingCurrent()) {
                cb.onCancelled("");
                return;
            }
            // The turn's context - the situation and the activity facts, as one block - is built once
            // here and reused for every round of the turn, and it is never stored: what is true now
            // is sent with the request it belongs to and replaced by the next turn's, so the history
            // carries no stale positions or progress. It sits where the stored situation used to sit
            // (just before this turn), so dropping it costs at most the previous turn's tail in the
            // provider cache - the same price the request-only activity facts already paid.
            // Planning reads its world from the brief (PlanningBrief), not from the turn context.
            String activityFacts = !introductionOnly && !packPlanningTurn() && com.minesystem.activity.ActivityContextPolicy.allowed(
                    packPlanningTurn(), false, false) ? buildActivityContext() : null;
            if (!firstMeeting && !packPlanningTurn()) prepareStoryTurn();
            // Background planning must not reveal or consume a pending story.
            String situation = introductionOnly || packPlanningTurn() ? "" : turnSituation(!firstMeeting);
            JsonObject activity = turnContextMessage(situation, activityFacts);

            if (userInitiated) {
                ReferencedTurn submitted = referencedTurn.get();
                JsonObject userMsg = submitted == null ? LlmClient.userMsg(text) : submitted.message().deepCopy();
                ChatStore destination = conversationStore();
                synchronized (destination) {
                    if (!turnBindingCurrent()) { cb.onCancelled(""); return; }
                    destination.add(userMsg);
                }
            } else {
                // Request-only: appended to the context below, never stored, so the
                // transcript does not record a turn the player did not take. A planning run's brief is
                // already its window's last user line (0.15.167), so it is not sent twice.
                requestOnlyUser = packPlanningTurn() && planningBriefStored ? null : LlmClient.userMsg(text);
            }

            ProviderSpec spec = providerForTurn();

            resetCacheStatsIfSourceChanged(spec);

            // Built ONCE per turn and reused for every round. It used to be rebuilt each round so
            // that a tool result moving affinity or goal progress showed up immediately - but the
            // system prompt is the first thing in the request, so rebuilding it mid-turn changes
            // byte 0 and re-charges the entire conversation behind it. A tier crossed by a tool
            // call now lands on the next turn, which is where every other moving fact already
            // lands: the turn context carries them, sent with the request rather than rewritten into it.
            String systemPrompt = packPlanningTurn() ? planningSystemPrompt() : buildSystemPrompt();

            // The one-off instruction is last in the request, so it is the one place a per-turn
            // rule can be added without moving anything. Ordinary proactive turns attach the
            // editable proactive_chat skill; other unprompted turns attach proactiveNoTools.
            String turnInstruction = userInitiated || packPlanningTurn()
                    ? instruction : proactiveInstruction(instruction, canProactiveObserve);

            // No round limit: a turn ends when the model answers rather than when a counter runs
            // out. It had one, and a real question - eleven recipe lookups about Botania - was cut
            // off at eight and answered with "Reached max tool rounds (8)." while every result it
            // needed was already in the transcript. A limit that ends the turn mid-investigation
            // throws away work the player paid for, and a companion that cannot finish a multi-step
            // question is worse than one that spends another request.
            //
            // What actually stops a turn is unchanged and is not a counter: the player can stop it,
            // the provider can refuse, and the network can fail. If a runaway loop ever needs
            // stopping, it wants a bound that knows what it is counting (rounds, tokens, wall clock)
            // rather than a number that happens to be a round count.
                while (true) {
                    if (cancelled || !turnBindingCurrent()) {
                        cb.onCancelled(firstMeeting ? "" : streamed.toString());
                        return;
                    }
                    round++;
                    if (packPlanningTurn()) {
                        planningRoundNow = round;
                        // The plan is saved and the task published: that is what planning is for, and the turn ends
                        // here. It used to wait for the model to stop by itself, which it did not: a task published
                        // in round 11 was followed by seven more rounds of lookups and an error at the round limit.
                        // One more request was allowed for a while, and was spent selecting the goal again (50 s).
                        // An untracked new task is picked up by the server's tracking fill-in.
                        // Checked before the first request too: planning that stepped aside after publishing its
                        // task resumes with that work already done and must not ask the model anything more.
                        if (planningWorkDone()) {
                            LOGGER.info("[minesystem] automatic planning finished: plan saved and task published after {} rounds",
                                    round - 1);
                            cb.onComplete("");
                            return;
                        }
                    }
                    if (packPlanningTurn() && planningRoundsExhausted(round, planningMaxRounds())) {
                        LOGGER.warn("[minesystem] automatic planning stopped: {} rounds without finishing", round - 1);
                        cb.onError(PLANNING_ROUNDS_EXHAUSTED);
                        return;
                    }
                    int diagnosticRound = round;
                    analysisDiagnostic(d -> d.beginRound(diagnosticRound, spec));
                    String requestInstruction = emptyRetried
                            ? (turnInstruction == null ? "" : turnInstruction) + "\n上次未生成可见回复。请根据已有结果直接回答，不要再次调用工具。"
                            : turnInstruction;
                    if (forceSpeakNext) {
                        requestInstruction = (requestInstruction == null || requestInstruction.isBlank()
                                ? "" : requestInstruction + "\n") + SpeakTool.FORCE_INSTRUCTION;
                    }
                    if (packPlanningTurn() && planningWrapUp(round, planningWrapUpRound())) {
                        requestInstruction = (requestInstruction == null || requestInstruction.isBlank()
                                ? "" : requestInstruction + "\n") + PLANNING_WRAP_UP;
                    }
                    if (packPlanningTurn() && planningNoActionNudge) {
                        requestInstruction = (requestInstruction == null || requestInstruction.isBlank()
                                ? "" : requestInstruction + "\n") + PLANNING_NO_ACTION_CORRECTION;
                        planningNoActionNudge = false;
                    }
                    // Always the full list, including on an unprompted turn. The tools array is
                    // part of the cached prefix and its contents are compared, not ignored.
                    // Planning is offered only its own tools: its request shares no cached prefix with the
                    // conversation any more, and a shorter tools array is a cheaper one (PackPlanningController.MODEL_TOOLS).
                    List<JsonObject> tools = new ArrayList<>(packPlanningTurn()
                            ? com.minesystem.goals.PackPlanningController.modelTools(toolRegistry.toOpenAiTools())
                            : toolRegistry.toOpenAiTools());
                    // Last, so the registry's tools keep the same prefix they always had.
                    if (speakDeclared) tools.add(SpeakTool.declaration(speakExpressions, speakLimit));
                    List<JsonObject> rawHistory = assembledContext(spec, requestInstruction, requestOnlyUser, systemPrompt, activity, tools);
                    if (!pendingProactiveObserveRecords.isEmpty()) rawHistory.addAll(modelView(pendingProactiveObserveRecords));
                    if (!pendingSpeakRecords.isEmpty()) rawHistory.addAll(modelView(pendingSpeakRecords));
                    List<JsonObject> history = LlmClient.withReasoning(rawHistory, turnReasoning);
                    if (speaking && !speakDone) captureRequest(round, spec, history, tools);

                    // A model that reasons before answering emits nothing for minutes, and from
                    // the outside that is indistinguishable from a tool that never returned: both
                    // are a silent agent thread. Measured against a real answer that stalled for
                    // five minutes between two tool calls - the log showed a completed tool, then
                    // nothing, and the gap belonged to the model, which no line said. These two
                    // lines split every gap into "waiting on the model" and "running a tool".
                    long roundStartedAt = System.currentTimeMillis();
                    long[] firstTokenAt = {0L};
                    boolean forcedRound = false;
                    boolean skipForcingCache = false;
                    boolean explicitForcingRefusal = false;
                    LlmClient.ChatResult res;
                    if (speakDone) {
                        // Everything was said by the last batch; publishing needs no further request.
                        res = new LlmClient.ChatResult("", List.of());
                    } else {
                        LOGGER.info("[minesystem] model round {}: sending {} messages, {} tools; prefix: {}",
                                round, history.size(), tools.size(), prefixTracker.observe(history, tools));
                        analysisDiagnostic(d -> d.request(history.size(), tools.size(),
                                com.minesystem.goals.PackRouteTool.diagnosticProgress(planningState())));
                        // What the player sees while the request runs. In a speaking turn that is only what
                        // speak says; the model's own text is a draft and is never streamed.
                        java.util.Map<String, SpeakStream> speakStreams = new java.util.HashMap<>();
                        int[] streamedLines = {spokenLines.size()};
                        java.util.function.Consumer<String> show = delta -> {
                            if (cancelled || !turnBindingCurrent() || (proactiveOpening && proactiveSuperseded)) return;
                            // The answer is arriving, so whatever lookup preceded it is no
                            // longer what the player should be reading. Cleared here rather
                            // than after the call so the label goes the moment text starts.
                            currentTool = null;
                            if (firstTokenAt[0] == 0L) firstTokenAt[0] = System.currentTimeMillis();
                            streamed.append(delta);
                            // A first-meeting leak must not briefly reach the UI before final validation.
                            if (!firstMeeting) {
                                streamingText = streamed.toString();
                                snapshot.text = streamingText;
                                cb.onChunk(delta);
                            }
                        };
                        LlmClient.StreamCallback onStream = new LlmClient.StreamCallback() {
                            @Override public void onChunk(String delta) {
                                if (speaking) {
                                    if (firstTokenAt[0] == 0L) firstTokenAt[0] = System.currentTimeMillis();
                                    return;
                                }
                                show.accept(delta);
                            }

                            @Override public void onToolDelta(String key, String name, String delta) {
                                if (firstTokenAt[0] == 0L) firstTokenAt[0] = System.currentTimeMillis();
                                if (!speaking || !SpeakTool.NAME.equals(name)) return;
                                SpeakStream stream = speakStreams.get(key);
                                if (stream == null) {
                                    // Lines past the limit will be refused, so they are not shown either.
                                    if (streamedLines[0] >= speakLimit) return;
                                    streamedLines[0]++;
                                    String[] expression = {""};
                                    boolean[] begun = {false};
                                    stream = new SpeakStream(new SpeakStream.Listener() {
                                        @Override public void onExpression(String value) {
                                            if (speakExpressions == null || speakExpressions.isEmpty()
                                                    || speakExpressions.containsKey(value)) expression[0] = value;
                                        }

                                        @Override public void onText(String text) {
                                            if (!begun[0]) {
                                                begun[0] = true;
                                                boolean first = streamed.length() == 0;
                                                // The turn as one text opens with the first line's expression tag,
                                                // and each later line starts on a new line; a caller drawing one
                                                // bubble per line is told where, and with which expression.
                                                if (!first && !firstMeeting && !cancelled && turnBindingCurrent()) {
                                                    List<String> expressions = new ArrayList<>(snapshot.lineExpressions);
                                                    expressions.add(expression[0]);
                                                    snapshot.lineExpressions = List.copyOf(expressions);
                                                    cb.onLineBreak(expression[0]);
                                                }
                                                String lead = !first ? "\n"
                                                        : expression[0].isBlank() ? "" : "[e:" + expression[0] + "] ";
                                                text = lead + text.stripLeading();
                                            }
                                            show.accept(text);
                                        }
                                    });
                                    speakStreams.put(key, stream);
                                }
                                stream.feed(delta);
                            }
                        };
                        final String usageScene = packPlanningTurn() ? "planning"
                                : firstMeeting ? "first_meeting"
                                : planningEventBinding.get() != null ? "planning_announce"
                                : introductionOnly ? "goal_invite"
                                : proactiveOpening ? "proactive"
                                : userInitiated ? "chat" : "proactive";
                        try (var ignoredScope = com.minesystem.llm.LlmUsageTracker.scope(usageScene, round)) {
                            if (forceSpeakNext) {
                                forceSpeakNext = false;
                                speakForced = true;
                                forcedRound = true;
                                LlmClient.ChatResult forced;
                                try {
                                    forced = llmClient.chatForcing(spec, history, tools, SpeakTool.NAME, onStream);
                                } catch (LlmClient.CancelledException e) {
                                    throw e;
                                } catch (Exception forcingFailure) {
                                    skipForcingCache = true;
                                    if (isSpeakForcingCapabilityRefusal(forcingFailure)) {
                                        explicitForcingRefusal = true;
                                        LOGGER.warn("[minesystem] forcing speak was refused ({}); using the draft",
                                                diagnosticText(String.valueOf(forcingFailure.getMessage())));
                                    } else {
                                        LOGGER.warn("[minesystem] forcing speak failed ({}); using the draft",
                                                diagnosticText(String.valueOf(forcingFailure.getMessage())));
                                    }
                                    forced = new LlmClient.ChatResult(speakDraft == null ? "" : speakDraft, List.of());
                                }
                                res = forced;
                            } else {
                                res = llmClient.chat(spec, history, tools, onStream);
                            }
                        }

                        long roundTook = System.currentTimeMillis() - roundStartedAt;
                        // Time to the first token is the number that separates thinking from transfer:
                        // a reasoning model answers late and then fast, a slow connection starts fast
                        // and crawls. Reported even when the round produced only tool calls, since a
                        // thinking model emits nothing at all until it has finished reasoning.
                        LOGGER.info("[minesystem] model round {}: {} (first token after {})",
                                round,
                                res.toolCalls() != null && !res.toolCalls().isEmpty()
                                        ? "asked for " + res.toolCalls().size() + " tool call(s)"
                                        : "answered " + (res.content() == null ? 0 : res.content().length()) + " chars",
                                firstTokenAt[0] == 0L ? "never - no text streamed"
                                        : elapsed(firstTokenAt[0] - roundStartedAt) + " of " + elapsed(roundTook));

                        // What the request cost, in the provider's own numbers.
                        recordUsage(round, res.usage(), res.diagnostics());
                        if (res.reasoning() != null && !res.reasoning().isEmpty())
                            LOGGER.info("[minesystem] model round {}: reasoning {} chars", round, res.reasoning().length());
                        LlmClient.ChatResult answered = res;
                        analysisDiagnostic(d -> d.response(answered));
                    }
                    if (cancelled || !turnBindingCurrent() || (proactiveOpening && proactiveSuperseded)) {
                        if (!firstMeeting) keepPartial(unpublished(streamed.toString(), publishedLines[0]));
                        cb.onCancelled(firstMeeting ? "" : streamed.toString());
                        return;
                    }

                    // A truncated provider response is incomplete even when it also contains
                    // parsed tool calls; do not execute side effects from an unfinished turn.
                    if (res.truncated()) {
                        boolean responseHasSpeakText = res.toolCalls() != null && res.toolCalls().stream()
                                .anyMatch(call -> SpeakTool.NAME.equals(call.name())
                                        && SpeakTool.read(com.minesystem.llm.ToolArguments.first(call.arguments()),
                                                speakExpressions) != null);
                        if (forcedRound && speaking && spokenLines.isEmpty() && streamed.toString().isBlank()
                                && !responseHasSpeakText && speakDraft != null && !speakDraft.isBlank()) {
                            // The forced response was cut off before saying anything; publish the saved draft
                            // normally, without executing any calls from the incomplete response.
                            skipForcingCache = true;
                            res = new LlmClient.ChatResult(speakDraft, List.of());
                        } else {
                            // In a speaking turn the model's text is a draft; what the player saw is the streamed lines.
                            String partial = speaking ? streamed.toString() : res.content();
                            if (!firstMeeting) keepPartial(unpublished(partial, publishedLines[0]));
                            cb.onTruncated(firstMeeting ? "" : partial);
                            return;
                        }
                    }
                    List<LlmClient.ToolCall> roundCalls = res.toolCalls() == null ? List.of() : res.toolCalls();
                    if (forcedRound) {
                        // The forced request asked for speech, and that is all it may do: a lookup or a
                        // side effect it adds instead was not asked for and is not run.
                        roundCalls = roundCalls.stream().filter(c -> SpeakTool.NAME.equals(c.name())).toList();
                    }
                    if (!roundCalls.isEmpty()) {
                        // A model may glue several argument objects into one call when it means
                        // several calls - verified against a real answer that failed this way. The
                        // split happens HERE, before the assistant message is stored, because the
                        // record has to be one the provider will accept back: a result names its
                        // call by id, and running one stored call twice wrote results under id-0
                        // and id-1 that no stored call carried. ContextManager.sendable then threw
                        // away every one of them as answering nothing, and threw away the call with
                        // them - so the lookups vanished from the next request, and the model,
                        // seeing no answer to what it had asked, asked again.
                        //
                        // Content dropped: a tool-call turn is not a spoken turn (the
                        // transcript's own rule), and whatever a model writes here is its
                        // thinking rather than speech - a reasoning-flavoured model writes
                        // pages of it, and storing it made the thinking part of the record.
                        List<LlmClient.ToolCall> calls = expandCalls(roundCalls);
                        boolean proactiveObserveRound = false;
                        if (unprompted) {
                            List<LlmClient.ToolCall> speakCalls = calls.stream()
                                    .filter(c -> SpeakTool.NAME.equals(c.name())).toList();
                            if (!speakCalls.isEmpty()) {
                                if (speakCalls.size() < calls.size()) {
                                    LOGGER.warn("[minesystem] dropped {} non-speak call(s) from an unprompted turn",
                                            calls.size() - speakCalls.size());
                                }
                                calls = speakCalls;
                            } else if (canProactiveObserve && !proactiveObserveUsed) {
                                List<LlmClient.ToolCall> observeCalls = calls.stream()
                                        .filter(c -> isProactiveObserveTool(c.name())).toList();
                                if (observeCalls.isEmpty()) {
                                    LOGGER.warn("[minesystem] rejected {} tool call(s) from proactive turn", calls.size());
                                    cb.onError("主动发言不能调用工具");
                                    return;
                                }
                                if (observeCalls.size() < calls.size()) {
                                    LOGGER.warn("[minesystem] dropped {} disallowed tool call(s) from proactive observation round",
                                            calls.size() - observeCalls.size());
                                }
                                calls = observeCalls;
                                proactiveObserveRound = true;
                                proactiveObserveUsed = true;
                            } else {
                                LOGGER.warn("[minesystem] rejected {} tool call(s) from proactive turn", calls.size());
                                cb.onError("主动发言不能调用工具");
                                return;
                            }
                        }
                        if (emptyRetried) {
                            cb.onError("模型重试仍未生成正文，请稍后再试。");
                            return;
                        }
                        if (!speaking && !mayExecuteTools(userInitiated) && !packPlanningTurn()) {
                            LOGGER.warn("[minesystem] rejected {} tool call(s) from proactive turn",
                                    calls.size());
                            cb.onError("主动发言不能调用工具");
                            return;
                        }
                        JsonObject asstMsg = LlmClient.assistantMsgWithTools(null, calls);
                        if (!calls.isEmpty() && res.reasoning() != null && !res.reasoning().isBlank())
                            turnReasoning.put(calls.get(0).id(), res.reasoning());
                        if (proactiveObserveRound) pendingProactiveObserveRecords.add(asstMsg);
                        else if (unprompted) pendingSpeakRecords.add(asstMsg);
                        else conversationStore().add(asstMsg);

                        boolean planningRound = packPlanningTurn();
                        List<LlmClient.ToolCall> executionCalls = planningRound ? planningExecutionOrder(calls) : calls;
                        java.util.Map<LlmClient.ToolCall, JsonObject> deferredPlanningMsgs = planningRound
                                ? new java.util.IdentityHashMap<>() : null;
                        for (int callIdx = 0; callIdx < executionCalls.size(); callIdx++) {
                            LlmClient.ToolCall call = executionCalls.get(callIdx);
                            boolean lastProactiveObserveCall = proactiveObserveRound && callIdx == executionCalls.size() - 1;
                            if (cancelled || !turnBindingCurrent()) {
                                cb.onCancelled("");
                                return;
                            }
                            JsonObject args =
                                    com.minesystem.llm.ToolArguments.first(call.arguments());
                            if (!speaking && SpeakTool.NAME.equals(call.name())) {
                                JsonObject receipt = LlmClient.toolMsg(call.id(), SpeakTool.backgroundReceipt());
                                receipt.addProperty("_speak", true);
                                if (deferredPlanningMsgs != null) deferredPlanningMsgs.put(call, receipt);
                                else conversationStore().add(receipt);
                                continue;
                            }
                            if (speaking && SpeakTool.NAME.equals(call.name())) {
                                // Speaking is the loop's own business: counted, streamed and published here.
                                String said;
                                SpeakTool.Line toPublish = null;
                                if (spokenLines.size() >= speakLimit) {
                                    said = SpeakTool.limitReceipt(speakLimit);
                                } else {
                                    SpeakTool.Line line = SpeakTool.read(args, speakExpressions);
                                    if (line == null) {
                                        said = SpeakTool.emptyReceipt();
                                    } else {
                                        spokenLines.add(line);
                                        said = SpeakTool.spokenReceipt(spokenLines.size(), speakLimit);
                                        if (!unprompted) toPublish = line;
                                    }
                                }
                                JsonObject receipt = LlmClient.toolMsg(call.id(), said);
                                // No _label, so the transcript draws no row for it; _speak tells the summary to skip it.
                                receipt.addProperty("_speak", true);
                                if (unprompted) pendingSpeakRecords.add(receipt);
                                else if (deferredPlanningMsgs != null) deferredPlanningMsgs.put(call, receipt);
                                else conversationStore().add(receipt);
                                // After the call's own result, so the call and its result stay adjacent.
                                if (toPublish != null) publishLine(toPublish, turnId, cb, publishedLines);
                                continue;
                            }
                            analysisDiagnostic(d -> d.toolStart(call.name(), args));
                            java.util.function.Consumer<JsonObject> msgSink = proactiveObserveRound
                                    ? msg -> {
                                        if (lastProactiveObserveCall && msg.has("content") && msg.get("content").isJsonPrimitive()) {
                                            msg.addProperty("content", msg.get("content").getAsString()
                                                    + "\n（本地观察结果已就绪；请直接调用 speak 自然说一两句，不要再调用其他工具。）");
                                        }
                                        pendingProactiveObserveRecords.add(msg);
                                    }
                                    : deferredPlanningMsgs != null
                                    ? msg -> deferredPlanningMsgs.put(call, msg)
                                    : conversationStore()::add;
                            String output;
                            if (args == null) {
                                output = storeUnreadableArguments(call, msgSink);
                                if (planningLookupGuard != null) planningLookupGuard.invalid(call.name());
                            } else {
                                output = runToolCall(call, args, planningLookupGuard, msgSink);
                                recordDeliveredCardIfAny(call.name(), args, output, turnDeliveredCards);
                            }
                            analysisDiagnostic(d -> d.toolEnd(output == null ? 0 : output.length(),
                                    com.minesystem.goals.PackRouteTool.diagnosticProgress(planningState())));
                        }
                        if (deferredPlanningMsgs != null) {
                            // Append tool result messages in the exact original assistant.tool_calls order.
                            for (LlmClient.ToolCall original : calls) {
                                JsonObject msg = deferredPlanningMsgs.get(original);
                                if (msg != null) conversationStore().add(msg);
                            }
                        }
                        if (planningLookupGuard != null && planningLookupGuard.stopped()) {
                            cb.onError(PlanningLookupGuard.terminationMessage());
                            return;
                        }
                        if (speaking && !spokenLines.isEmpty()) {
                            // A batch of nothing but speak ending on a final line closes the turn without
                            // another request; so does the last line the limit allows. Ordinary unprompted
                            // asides still stop after their first batch, while firstMeeting honors final=false
                            // so the persona can finish multi-line introductions (including UI guidance).
                            boolean onlySpeak = calls.stream().allMatch(c -> SpeakTool.NAME.equals(c.name()));
                            LlmClient.ToolCall lastCall = calls.get(calls.size() - 1);
                            SpeakTool.Line lastLine = SpeakTool.read(
                                    com.minesystem.llm.ToolArguments.first(lastCall.arguments()), speakExpressions);
                            boolean finalLine = lastLine == null || lastLine.last();
                            if ((unprompted && !firstMeeting) || spokenLines.size() >= speakLimit || (onlySpeak && finalLine)) speakDone = true;
                        }
                    } else {
                        String raw = res.content();
                        if (packPlanningTurn() && !tools.isEmpty() && !planningWorkDone() && !planningHasAction()) {
                            if (planningNoActionRetries < MAX_PLANNING_NO_ACTION_RETRIES) {
                                planningNoActionRetries++;
                                planningNoActionNudge = true;
                                streamed.setLength(0);
                                streamingText = "";
                                LOGGER.warn("[minesystem] automatic planning round {} returned text without calling any planning write tool (retry {}/{}); nudging model to execute tools",
                                        round, planningNoActionRetries, MAX_PLANNING_NO_ACTION_RETRIES);
                                continue;
                            }
                            LOGGER.warn("[minesystem] automatic planning ended without executing any planning write tool after {} retries; discarding text-only reply",
                                    planningNoActionRetries);
                            cb.onComplete("");
                            return;
                        }
                        boolean displayOnly = false;
                        if (speaking) {
                            if (!spokenLines.isEmpty()) {
                                // Whatever the model wrote after speaking is its own note; the reply is what it said.
                                raw = SpeakTool.reply(spokenLines);
                                displayOnly = true;
                            } else if (!speakForced && !speakForcingRefused.contains(forcingKey(spec))) {
                                speakDraft = raw;
                                forceSpeakNext = true;
                                streamed.setLength(0);
                                streamingText = "";
                                snapshot.lineExpressions = List.of();
                                LOGGER.info("[minesystem] round {} ended without speaking; asking once more with speak required", round);
                                continue;
                            } else {
                                if (speakForced && (!skipForcingCache || explicitForcingRefusal))
                                    speakForcingRefused.add(forcingKey(spec));
                                if (speakForced && speakDraft != null && !speakDraft.isBlank()) raw = speakDraft;
                                else if ((raw == null || raw.isBlank()) && speakDraft != null) raw = speakDraft;
                                // The forced request already was this turn's second chance; an empty answer
                                // after it is not retried a third time.
                                if (speakForced) emptyRetried = true;
                                LOGGER.warn("[minesystem] no speak call this turn; publishing the model's text as her line");
                            }
                        }
                        if (!firstMeeting && !hasVisibleReply(storeReply(raw))) {
                            if (!emptyRetried) {
                                emptyRetried = true;
                                streamed.setLength(0);
                                streamingText = "";
                                LOGGER.warn("[minesystem] empty final answer in round {}; retrying once without replaying tools", round);
                                continue;
                            }
                            cb.onError("模型没有生成可见回复，请稍后再试。");
                            return;
                        }
                        // Validate the raw response too: structural cleaning must not hide a rule leak.
                        if (firstMeeting && !com.minesystem.chat.FirstMeetingReplyGuard.accepts(
                                raw, systemPrompt, turnInstruction)) {
                            lastError = "初见回复未通过内容检查，稍后重试。";
                            LOGGER.warn("[minesystem] rejected first-meeting reply before publication");
                            cb.onError(lastError);
                            return;
                        }
                        // Paragraph breaks in an introduction are not evidence of leaked planning.
                        String spoken = firstMeeting && !displayOnly
                                ? com.minesystem.chat.ReplySanitizer.cleanFirstMeeting(
                                        com.minesystem.chat.PseudoToolCallText.unwrapWithExpression(raw))
                                // Lines said through speak are hers as written: the sanitizer exists for
                                // planning leaked into free text, and would keep only the last of several lines.
                                : displayOnly ? raw.strip() : storeReply(raw);
                        if (firstMeeting && !com.minesystem.chat.FirstMeetingReplyGuard.accepts(
                                spoken, systemPrompt, turnInstruction)) {
                            lastError = "初见回复未通过内容检查，稍后重试。";
                            cb.onError(lastError);
                            return;
                        }
                        // One stored reply per line she said, so each is its own bubble and its own
                        // expression; the advice, if any, follows the last one.
                        List<String> lineReplies = displayOnly ? new ArrayList<>(SpeakTool.lineReplies(spokenLines)) : null;
                        if (advice != null) {
                            if (lineReplies != null && !lineReplies.isEmpty()) {
                                // The advice is said after her lines, each sentence of it a line of its own.
                                String last = lineReplies.get(lineReplies.size() - 1);
                                String added = advice.appendTo(last).substring(last.length());
                                for (String paragraph : added.split("\\n+")) {
                                    if (!paragraph.isBlank()) lineReplies.add(paragraph.strip());
                                }
                                spoken = SpeakTool.join(lineReplies);
                            } else {
                                spoken = advice.appendTo(spoken);
                            }
                        }
                        synchronized (requestGate) {
                            if (planningEventBinding.get() != null && (cancelled || !turnBindingCurrent())) {
                                cb.onCancelled("");
                                return;
                            }
                            if (proactiveOpening && proactiveSuperseded) {
                                cb.onCancelled("");
                                return;
                            }
                            // An unprompted turn's speak calls enter the history only now, with the reply.
                            for (JsonObject record : pendingSpeakRecords) conversationStore().add(record);
                            if (lineReplies != null && !lineReplies.isEmpty()) {
                                // The model already has these lines as its speak calls; these copies are what
                                // the transcript, the HUD, the voice and the summaries read, never sent back.
                                // One turn id ties them, so reading the last marks the whole turn read.
                                // Lines a prompted turn published as they were said are already stored.
                                for (int i = publishedLines[0]; i < lineReplies.size(); i++) {
                                    JsonObject lineMsg = LlmClient.assistantMsg(lineReplies.get(i));
                                    lineMsg.addProperty(ContextManager.DISPLAY_ONLY, true);
                                    lineMsg.addProperty(ChatStore.TURN_KEY, turnId);
                                    conversationStore().add(lineMsg);
                                }
                            } else {
                                conversationStore().add(LlmClient.assistantMsg(spoken));
                            }
                            if (!firstMeeting && !spoken.isBlank()) commitStoryReveal();
                            if (!packPlanningTurn() && !spoken.isBlank()) {
                                surfaceMentionedCardsInTurn(spoken, turnDeliveredCards);
                            }
                            cb.onComplete(spoken);
                            if (downstream != null && !packPlanningTurn())
                                completeConversationAffinityTurn(affinityTurnState, affinityTurnOwner, affinityTurnSession,
                                        userInitiated, proactiveOpening || firstMeeting, spoken, advice);
                        }
                        return;
                    }
                }
        } catch (LlmClient.CancelledException e) {
                // Cancelling closes the stream, so this is the normal abort path.
                if (!firstMeeting) keepPartial(unpublished(streamed.toString(), publishedLines[0]));
                cb.onCancelled(firstMeeting ? "" : streamed.toString());
            } catch (Throwable e) {
                if (e instanceof VirtualMachineError || e instanceof ThreadDeath) throw (Error) e;
                analysisDiagnostic(d -> d.failure(e));
                if (cancelled) {
                    if (!firstMeeting) keepPartial(unpublished(streamed.toString(), publishedLines[0]));
                    cb.onCancelled(firstMeeting ? "" : streamed.toString());
                    return;
                }
                String message = firstMeeting ? "初见生成未完成，稍后重试。"
                        : e.getMessage() != null ? e.getMessage() : e.toString();
                // Logged here and nowhere else, which is the point: the transcript stores no error
                // record and the page replaces its bubble, so a failure the player reports is
                // otherwise unattributable after the fact. That is exactly what happened when a
                // turn died and left a red "thinking" bubble, a status reading 出错, and no line
                // in any file saying why.
                LOGGER.warn("[minesystem] turn failed in round {} after {} chars streamed: {}",
                        round, streamed.length(), diagnosticText(message));
                cb.onError(message);
        } finally {
            if (previousUserInitiated == null) userInitiatedTurn.remove();
            else userInitiatedTurn.set(previousUserInitiated);
            try {
                cb.onError("回复意外中断，请稍后再试。");
            } finally {
                toolRunning = false;
                llmClient.resetCancel();
                busy = false;
            }
        }
    }

    /**
     * One call per argument object, so that a stored call and its result always share an id.
     *
     * <p>A model that means two lookups sometimes sends one call whose arguments are two JSON
     * objects glued together. Each object is run separately - that part has always been true - but
     * the calls were stored as the model sent them, one call under one id, while the results were
     * written under {@code id-0} and {@code id-1} so the transcript could pair them. Nothing in the
     * stored conversation then carried those ids: {@code ContextManager.sendable} dropped both
     * results as answering nothing, dropped the call for having no result, and the next request
     * showed the model no trace of a lookup it had just asked for - so it asked again, with nothing
     * to stop it repeating. Splitting before the record is written makes the record one the provider
     * will take back unchanged.
     *
     * <p>A call whose arguments cannot be read as any object at all is passed through untouched. It
     * is still a call that was made, and it is answered with an explanation rather than dropped, for
     * the same reason: an unanswered call disappears, and what disappears gets repeated.
     */
    static List<LlmClient.ToolCall> expandCalls(List<LlmClient.ToolCall> calls) {
        List<LlmClient.ToolCall> out = new ArrayList<>();
        if (calls == null) return out;
        for (LlmClient.ToolCall tc : calls) {
            List<JsonObject> argumentSets = com.minesystem.llm.ToolArguments.all(tc.arguments());
            if (argumentSets.isEmpty()) {
                out.add(tc);
                continue;
            }
            for (int set = 0; set < argumentSets.size(); set++) {
                out.add(new LlmClient.ToolCall(tc.resultId(set, argumentSets.size()), tc.name(),
                        argumentSets.get(set).toString(), tc.geminiPart()));
            }
        }
        return out;
    }

    /** Orders planning-round tool calls so reads/cards run first, then pack_route -> goal_guidance -> create_quest -> track_quest. */
    static List<LlmClient.ToolCall> planningExecutionOrder(List<LlmClient.ToolCall> calls) {
        if (calls == null || calls.size() <= 1) return calls == null ? List.of() : calls;
        List<LlmClient.ToolCall> ordered = new ArrayList<>(calls);
        ordered.sort(java.util.Comparator.comparingInt(c -> planningExecutionPriority(c == null ? null : c.name())));
        return ordered;
    }

    private static int planningExecutionPriority(String name) {
        if ("pack_route".equals(name)) return 1;
        if ("goal_guidance".equals(name)) return 2;
        if ("create_quest".equals(name)) return 3;
        if ("track_quest".equals(name)) return 4;
        return 0;
    }

    /** Active persona for player-facing tool labels (null for background planning so HUD status stays compact). */
    private Persona activeToolLabelPersona() {
        if (packPlanningTurn()) return null;
        try {
            CompanionState state = activeCompanionState();
            return state == null ? null : activePersona(state.personaId());
        } catch (Throwable unavailable) {
            return null;
        }
    }

    private String runToolCall(LlmClient.ToolCall tc, com.google.gson.JsonObject args,
                               PlanningLookupGuard planningLookupGuard,
                               java.util.function.Consumer<JsonObject> toolMsgSink) {
        String label = toolLabel(tc.name(), args.toString(), activeToolLabelPersona());
        currentTool = label;
        toolRunning = true;
        // Logged BEFORE the call, not only after. A tool that never returns used to leave no trace at
        // all - the completion line was the only one - so a turn that fell silent mid-tool could not be
        // told from a turn that never started, and the last completed line was whatever tool happened
        // to finish first. The start line is what makes a hang visible.
        // The game-thread handoff below captures its guard before leaving this worker thread.
        long startedAt = System.nanoTime();
        // A planning call's arguments stay out of the log, but its tool name does not: without it a slow planning
        // round could not be told apart from a stuck one.
        LOGGER.info("[minesystem] tool call: {} ({})", packPlanningTurn() ? tc.name() : diagnosticText(tc.name()),
                diagnosticText(label));
        try {
            String toolOutput;
            if (planningLookupGuard != null && planningLookupGuard.stopped()) {
                toolOutput = planningLookupGuard.stoppedResult();
            } else if (planningLookupGuard != null && PlanningLookupGuard.isLookup(tc.name())) {
                PlanningLookupGuard.Decision decision = planningLookupGuard.before(tc.name(), args);
                if (!decision.allowed()) {
                    toolOutput = decision.message();
                } else {
                    toolOutput = executeAuthorizedToolCall(tc, args);
                    planningLookupGuard.after(tc.name(), toolOutput);
                }
            } else {
                toolOutput = executeAuthorizedToolCall(tc, args);
            }
            long took = Math.max(0L, (System.nanoTime() - startedAt) / 1_000_000L);
            // A tool may legitimately return nothing; the transcript row must still say so, or the
            // player sees a call with an empty body and cannot tell that from a failure.
            String shown = toolOutput == null || toolOutput.isBlank()
                    ? "（这个工具没有返回内容）" : toolOutput;
            JsonObject toolMsg = LlmClient.toolMsg(tc.id(),
                    forModel(toolOutput));
            // Bookkeeping for the transcript, under "_" so forModel strips it before the model sees it:
            // the label names the call, and the output is kept so the player can expand any tool call -
            // including one that produced no card, whose result would otherwise be unrecoverable.
            toolMsg.addProperty("_label", label);
            toolMsg.addProperty("_output", clipForTranscript(shown));
            toolMsg.addProperty("_duration_ms", Math.max(0L, took));
            toolMsgSink.accept(toolMsg);

            // Logged because "why did that call do nothing" is otherwise answerable only by reading the
            // raw chat log.
            if (toolOutput == null || toolOutput.isBlank() || toolOutput.startsWith("Error")) {
                LOGGER.warn("[minesystem] tool '{}' ({}) -> {} ({})",
                        diagnosticText(tc.name()), diagnosticText(label), diagnosticText(clip(shown)), elapsed(took));
            } else {
                // The duration is part of the line because a slow tool and a slow model look the same
                // from the outside, and this is what tells them apart.
                LOGGER.info("[minesystem] tool '{}' ({}) -> {} chars ({})",
                        diagnosticText(tc.name()), diagnosticText(label), toolOutput.length(), elapsed(took));
            }
            return toolOutput;
        } finally {
            toolRunning = false;
        }
    }


    protected String executePackPlanningTool(LlmClient.ToolCall call, JsonObject args) {
        var guard = packPlanningBinding.get();
        CompanionState owner = planningState();
        java.util.function.Supplier<String> execute = () -> toolRegistry.execute(call.name(), args.toString());
        // Lookups and recipe queries run here on the worker, between client-thread checks: run inside the
        // client-thread hop below, a recipe query in a large pack held the render thread for seconds.
        if (com.minesystem.goals.PackPlanningController.WORKER_READS.contains(call.name()))
            return com.minesystem.goals.PackPlanningController.executePlanningLookup(owner, guard,
                    call.name(), args, execute);
        return com.minesystem.goals.PackPlanningController.executePlanningTool(owner, guard,
                call.name(), args, execute);
    }
    private String executeAuthorizedToolCall(LlmClient.ToolCall tc, JsonObject args) {
        return packPlanningTurn() && !com.minesystem.goals.PackPlanningController.permitsPlanningTool(tc.name(), args)
                ? "Error: 自动路线跟进只允许读取信息、选择目标、保存执行计划和创建首个任务；禁止完成、奖励、放弃、删除或其他状态变更。"
                : packPlanningTurn() ? executePackPlanningTool(tc, args)
                : toolRegistry.execute(tc.name(), args.toString());
    }
    /**
     * Answers a call whose arguments could not be read at all, instead of leaving it unanswered.
     *
     * <p>An unanswered call is not merely untidy: the request repair drops it, so the model sees no
     * trace of what it asked and asks again - the same malformed call, forever. A result saying the
     * arguments were unreadable is something it can correct itself from.
     *
     * <p>The reason describes the payload rather than quoting it. Quoting malformed JSON back into
     * the context is what turned one parse error into an HTTP 500 once already.
     */
    private String storeUnreadableArguments(LlmClient.ToolCall tc, java.util.function.Consumer<JsonObject> toolMsgSink) {
        String reason = "参数无法解析，请重新调用并只传一个 JSON 对象。"
                + com.minesystem.llm.ToolArguments.describe(tc.arguments());
        String label = toolLabel(tc.name(), "", activeToolLabelPersona());
        JsonObject toolMsg = LlmClient.toolMsg(tc.id(), reason);
        toolMsg.addProperty("_label", label);
        toolMsg.addProperty("_output", reason);
        toolMsgSink.accept(toolMsg);
        LOGGER.warn("[minesystem] tool '{}' ({}) had unreadable arguments: {}",
                diagnosticText(tc.name()), diagnosticText(label), diagnosticText(com.minesystem.llm.ToolArguments.describe(tc.arguments())));
        return reason;
    }

    /** A duration as a short readable form, for the tool log lines. */
    private static String elapsed(long millis) {
        return millis < 1000L ? millis + "ms" : String.format("%.1fs", millis / 1000.0);
    }

    /**
     * The unprompted turn's instruction, with the rule that used to be enforced by withholding the
     * tools array.
     *
     * <p>Asked for in words because the array itself cannot move: it is part of the cached prefix,
     * so a turn that sends no tools makes both itself and the player's next message full price. A
     * sentence is weaker than an empty array - she may still look something up - but a lookup on an
     * aside costs one extra round, while the array appearing and disappearing costs the whole
     * conversation twice every few minutes.
     */
    /** Local, instant read-only tools allowed for at most one observation round during ordinary proactive chat. */
    static final java.util.Set<String> PROACTIVE_OBSERVE_TOOLS =
            java.util.Set.of("item_info", "list_inventory", "query_quests", "player_status");

    static boolean isProactiveObserveTool(String name) {
        return name != null && PROACTIVE_OBSERVE_TOOLS.contains(name);
    }

    private static String proactiveInstruction(String instruction, boolean canObserve) {
        if (canObserve) {
            String guide = SkillStore.proactiveGuide();
            if (!guide.isBlank()) {
                return instruction == null || instruction.isBlank() ? guide : instruction + "\n\n" + guide;
            }
        }
        return withoutLookups(instruction);
    }

    private static String withoutLookups(String instruction) {
        String rule = PromptSettings.current().proactiveNoTools;
        return instruction == null || instruction.isBlank() ? rule : instruction + "\n" + rule;
    }

    /** Tool schemas stay in the request for cache stability; general tool execution is user-turn only. */
    static boolean mayExecuteTools(boolean userInitiated) {
        return userInitiated;
    }

    /**
     * Full message list for one model call: the system prompt, the trimmed conversation window,
     * and (when older turns were condensed) a note of what was set aside. The stored history is
     * never mutated by this - trimming affects only what the model sees.
     */
    private List<JsonObject> assembledContext(ProviderSpec spec) {
        return assembledContext(spec, null);
    }

    private List<JsonObject> assembledContext(ProviderSpec spec, String instruction) {
        return assembledContext(spec, instruction, null);
    }

    private List<JsonObject> assembledContext(ProviderSpec spec, String instruction, JsonObject extraUser) {
        return assembledContext(spec, instruction, extraUser, buildSystemPrompt());
    }

    /**
     * @param system the system prompt, passed in rather than built here so that every round of one
     *               turn sends the same bytes at the front of the request
     */
    private List<JsonObject> assembledContext(ProviderSpec spec, String instruction,
                                              JsonObject extraUser, String system) {
        return assembledContext(spec, instruction, extraUser, system, null);
    }

    private List<JsonObject> assembledContext(ProviderSpec spec, String instruction,
                                              JsonObject extraUser, String system, JsonObject activity) {
        return assembledContext(spec, instruction, extraUser, system, activity, List.of());
    }

    private List<JsonObject> assembledContext(ProviderSpec spec, String instruction,
                                              JsonObject extraUser, String system, JsonObject activity,
                                              List<JsonObject> tools) {
        JsonObject route = ChatStore.forModel(routeMessage());
        int budget = spec.contextBudget();
        int toolsTokens = TokenEstimator.estimateTools(tools);
        List<JsonObject> visible = ContextManager.visible(conversationStore().history(), compactor.compactedUpTo());
        List<JsonObject> prepared = requestMessages(visible, instruction, extraUser, system, route, activity);
        // Budget the actual wire projection, including labels, summary, request-only notes and tool schemas.
        // A failed compaction keeps the established fail-open behavior rather than losing a turn.
        if (budget > 0 && TokenEstimator.estimate(prepared) + toolsTokens > budget) {
            compact(spec, visible);
            visible = ContextManager.visible(conversationStore().history(), compactor.compactedUpTo());
            prepared = requestMessages(visible, instruction, extraUser, system, route, activity);
        }
        return prepared;
    }

    private List<JsonObject> requestMessages(List<JsonObject> visible, String instruction,
                                              JsonObject extraUser, String system, JsonObject route, JsonObject activity) {
        List<JsonObject> prepared = new ArrayList<>();
        List<JsonObject> modelVisible = modelView(visible);
        if (system != null && !system.isBlank()) {
            JsonObject systemMsg = new JsonObject();
            systemMsg.addProperty("role", "system");
            systemMsg.addProperty("content", system);
            prepared.add(systemMsg);
        }

        if (compactor.hasSummary()) {
            JsonObject summaryMsg = new JsonObject();
            summaryMsg.addProperty("role", "system");
            summaryMsg.addProperty("content", "（更早对话的摘要，由你自己整理）\n" + compactor.summary());
            prepared.add(summaryMsg);
        }

        // Planning turns are about the route, so the route stays their last word. In an ordinary
        // turn all request-only context (situation/activity, route, and reply-variety reminder) is
        // merged into one pre-turn user block right before the current turn, using openings frozen
        // before the turn began — eliminating multi-user stacks, intra-turn jitter, and trailing
        // tool -> user role sequences on tool continuation rounds.
        boolean planning = packPlanningTurn();
        JsonObject labelledRoute = planning ? null : RequestLayout.labelledRoute(route);
        int turnStart = extraUser != null ? -1 : RequestLayout.currentTurnStart(visible,
                message -> !ChatStore.isSituation(message) && ChatStore.forModel(message) != null,
                ChatStore::isSituation);
        String variety = "";
        if (!planning) {
            List<JsonObject> priorHistory = extraUser != null
                    ? modelVisible
                    : (turnStart >= 0 && turnStart <= modelVisible.size()
                            ? modelVisible.subList(0, turnStart) : modelVisible);
            variety = RequestLayout.varietyNote(PromptSettings.current().replyVariety,
                    RequestLayout.recentOpenings(priorHistory, 3));
        }
        List<JsonObject> turnContext = new ArrayList<>();
        if (planning) {
            // Planning turns get the situation (if any) without activity facts.
            if (activity != null && !carriesActivityFacts(activity)) turnContext.add(activity.deepCopy());
        } else {
            JsonObject merged = mergeTurnContext(activity, labelledRoute, variety);
            if (merged != null) turnContext.add(merged);
        }
        // A planning turn's brief is fixed for the whole turn while its transcript (the tool calls) grows
        // every round, so the brief goes in front of the transcript. Behind it, each round re-billed the
        // whole brief - 7k-11k prompt tokens a round in the field log of 2026-11-16 10:31-10:41.
        boolean briefFirst = planning && extraUser != null;
        if (briefFirst) {
            prepared.addAll(turnContext);
            prepared.add(extraUser);
        }
        int historyStart = prepared.size();
        prepared.addAll(modelVisible);
        if (briefFirst) {
            // already placed
        } else if (extraUser != null) {
            prepared.addAll(turnContext);
            prepared.add(extraUser);
        } else if (!turnContext.isEmpty()) {
            prepared.addAll(turnStart >= 0 ? historyStart + turnStart : prepared.size(), turnContext);
        }

        if (instruction != null && !instruction.isBlank()) {
            // Sent as a labelled request-only user message at the tail, NOT role="system": OpenAI Responses,
            // Anthropic and Gemini hoist every system message into the top-level system field, where a per-turn
            // changing instruction would rewrite byte 0 and invalidate the entire conversation cache prefix.
            prepared.add(LlmClient.userMsg(INSTRUCTION_LABEL + instruction));
        }
        if (planning && route != null) prepared.add(route);
        return prepared;
    }

    /** Merges non-empty pre-turn context blocks (situation/activity, route, variety) into one user message. */
    private static JsonObject mergeTurnContext(JsonObject activity, JsonObject labelledRoute, String variety) {
        StringBuilder merged = new StringBuilder();
        appendContextPart(merged, messageText(activity));
        appendContextPart(merged, messageText(labelledRoute));
        appendContextPart(merged, variety);
        return merged.isEmpty() ? null : LlmClient.userMsg(merged.toString());
    }

    private static void appendContextPart(StringBuilder merged, String part) {
        if (part == null || part.isBlank()) return;
        if (!merged.isEmpty()) merged.append("\n\n");
        merged.append(part.strip());
    }

    private static String messageText(JsonObject message) {
        if (message == null || !message.has("content") || !message.get("content").isJsonPrimitive()) return "";
        return message.get("content").getAsString();
    }

    /** A request-only local snapshot, separate from stable persona and stored situations. */
    protected String buildActivityContext() {
        if (isUserInitiatedTurn() || packPlanningTurn()) return "";
        try { return rawActivityCapture(); }
        catch (RuntimeException | LinkageError unavailable) { return ""; }
    }

    protected String rawActivityCapture() {
        return com.minesystem.activity.ActivityHistoryController.capture();
    }

    /** Opens a request-only per-turn instruction: system rule for this turn, never player speech. */
    static final String INSTRUCTION_LABEL = "【当轮指令｜系统规则，不是用户说的话，只作用于本轮】\n";
    /** Opens the turn's context block: system data for this request only, not something the player said. */
    static final String TURN_CONTEXT_LABEL = "【当轮处境｜系统数据，不是玩家说的话，只随这一轮发送】\n";
    /** Heading for activity facts that do not bring their own (the timeline starts with its own header). */
    static final String ACTIVITY_HEADING = "## 最近的活动";
    /** The whole turn context, label included, in code points. */
    static final int TURN_CONTEXT_MAX = 4000;

    /**
     * The turn's context as one request-only user line: "right now", then the activity timeline, then
     * what she recorded, goals and quests, and what is between the two of them. The activity gets what
     * the rest leaves of {@link #TURN_CONTEXT_MAX} (it is the part that can be shortened without losing
     * a whole kind of fact); the whole block is cut only as a last resort. Null when both are empty.
     */
    static JsonObject turnContextMessage(String situation, String facts) {
        String rest = situation == null ? "" : situation.strip();
        String activity = activitySection(facts);
        if (rest.isEmpty() && activity.isEmpty()) return null;
        int after = rest.isEmpty() ? -1 : nowSectionEnd(rest);
        String prefix = after < 0 ? rest : rest.substring(0, after).strip();
        String suffix = after < 0 ? "" : rest.substring(after).strip();
        // Budget the exact strings used below, including normalized section separators.
        int reserved = codePoints(prefix) + codePoints(suffix)
                + (prefix.isEmpty() ? 0 : 2) + (suffix.isEmpty() ? 0 : 2);
        int budget = TURN_CONTEXT_MAX - codePoints(TURN_CONTEXT_LABEL) - reserved;
        activity = com.minesystem.activity.ActivityTimeline.fit(activity, budget);

        String body = activity.isEmpty() ? rest
                : (prefix.isEmpty() ? "" : prefix + "\n\n") + activity
                + (suffix.isEmpty() ? "" : "\n\n" + suffix);
        String content = TURN_CONTEXT_LABEL + body.strip();
        if (codePoints(content) > TURN_CONTEXT_MAX) {
            String mark = "\n…（超出篇幅，后续省略）";
            content = content.substring(0, content.offsetByCodePoints(0, TURN_CONTEXT_MAX - codePoints(mark))) + mark;
        }
        // User-shaped context avoids protocols hoisting a moving system row above the cached prefix.
        return LlmClient.userMsg(content);
    }

    /** Where the "right now" section ends (the start of the next section), or -1 without one. */
    private static int nowSectionEnd(String situation) {
        int now = situation.startsWith(PromptBuilder.NOW_HEADER) ? 0 : situation.indexOf("\n" + PromptBuilder.NOW_HEADER);
        if (now < 0) return -1;
        int next = situation.indexOf("\n## ", now + 1);
        return next < 0 ? situation.length() : next + 1;
    }

    private static String activitySection(String facts) {
        if (facts == null || facts.isBlank()) return "";
        String text = facts.strip();
        return text.startsWith("## ") ? text : ACTIVITY_HEADING + "\n" + text;
    }

    private static boolean carriesActivityFacts(JsonObject context) {
        if (!context.has("content") || !context.get("content").isJsonPrimitive()) return false;
        String text = context.get("content").getAsString();
        return text.contains(com.minesystem.activity.ActivityTimeline.RECENT_HEADER) || text.contains(ACTIVITY_HEADING);
    }

    /** Activity facts alone as the turn context (no situation this turn), capped the same way. */
    static JsonObject activityMessage(String facts) {
        return turnContextMessage("", facts);
    }

    private static int codePoints(String value) { return value.codePointCount(0, value.length()); }

    /** What the model is sent for the visible history: bookkeeping fields stripped, nulls dropped. */
    private static List<JsonObject> modelView(List<JsonObject> visible) {
        List<JsonObject> view = new ArrayList<>(visible.size());
        for (JsonObject message : visible) {
            // Situations stored by earlier versions describe a moment long gone; the current one
            // travels with the request instead (turnContextMessage), so the old ones are not sent.
            if (ChatStore.isSituation(message)) continue;
            JsonObject sent = ChatStore.forModel(message);
            if (sent != null) view.add(sent);
        }
        return java.util.Collections.unmodifiableList(view);
    }

    protected JsonObject routeMessage() {
        try {
            var state = activeCompanionState();
            if (state == null) return null;
            GoalSet set = planningGoalSet(state);
            if (packPlanningTurn()) {
                return ChatStore.situationMsg(com.minesystem.goals.GoalGuidanceSkill.context(state.goals())
                        + com.minesystem.goals.PackRouteTool.context(state, set));
            }
            return ChatStore.situationMsg(com.minesystem.goals.GoalGuidanceSkill.context(state.goals())
                    + com.minesystem.goals.GoalGuidanceSkill.verifiedRecipesContext(state.goals())
                    + compactRouteHint(state, set));
        } catch (LinkageError unavailable) {
            return null;
        }
    }

    /** Compact 1-line route status hint for ordinary chat/proactive turns instead of dumping the full saved route. */
    private String compactRouteHint(CompanionState state, GoalSet set) {
        if (state == null || state.goals() == null) return "";
        try {
            var snap = com.minesystem.goals.PackRouteTool.store(state).snapshot();
            boolean graphAvailable = set != null && set.id != null && set.id.equals(state.goals().goalSetId);
            if (snap.paused()) {
                return "\n整包路线分析：已暂停。\n";
            }
            if (graphAvailable && !snap.summary().isBlank()
                    && com.minesystem.goals.PackRouteTool.matchesSaved(set, snap.fingerprint())) {
                return "\n整包路线分析：已就绪（如需查看跨章节宏观路线或阶段规划，请调用 pack_route(action=\"read\")）。\n";
            }
            if (isPackAnalysisBusy() || com.minesystem.goals.PackPlanningController.isAnalysisRunning(state)) {
                return "\n整包路线分析：后台分析进行中。\n";
            }
            if (!graphAvailable) {
                return "";
            }
            return "\n整包路线分析：尚未生成有效路线（如需读取状态或启动后台整理，请调用 pack_route(action=\"read\")）。\n";
        } catch (java.io.IOException | RuntimeException | LinkageError unavailable) {
            return "";
        }
    }

    /**
     * Summarises the oldest part of the conversation so the rest fits.
     *
     * <p>Written by the model rather than by keyword rules, because only a model can keep the
     * gist of a conversation: the previous approach kept the messages that happened to contain
     * a marker like "我喜欢" and dropped everything else, which quietly lost most of it.
     *
     * <p>Tool traffic is rendered into the summarising request as text rather than sent as
     * tool messages. A tool result is only valid immediately after the request that asked for
     * it, so a batch of them with no matching call would be rejected — and what matters for
     * the summary is what was looked up, which is the label plus the result.
     *
     * <p>Failure is not fatal. If the summarising call fails the window stays as it is, which
     * is over budget but valid; a request that is too long is better than no answer.
     */
    private void compact(ProviderSpec spec, List<JsonObject> visible) {
        List<JsonObject> history = conversationStore().history();
        int from = compactor.compactedUpTo();
        int upTo = com.minesystem.chat.ContextCompactor.compactionCut(history, from);
        if (upTo <= from) return;

        List<JsonObject> slice =
                com.minesystem.chat.ContextCompactor.slice(history, from, upTo);
        if (slice.isEmpty()) return;

        try {
            List<JsonObject> request = new ArrayList<>();
            JsonObject instruction = new JsonObject();
            instruction.addProperty("role", "system");
            instruction.addProperty("content", PromptSettings.current().compaction);
            request.add(instruction);

            JsonObject body = new JsonObject();
            body.addProperty("role", "user");
            body.addProperty("content", renderForSummary(slice, compactor.summary()));
            request.add(body);

            analysisDiagnostic(PackAnalysisDiagnostics::compactionStart);
            LlmClient.ChatResult result;
            try (var ignoredScope = com.minesystem.llm.LlmUsageTracker.scope("compaction", 1)) {
                result = llmClient.chat(spec, request, List.of(), delta -> { });
            }
            String text = result == null ? "" : result.content();
            boolean recorded = !cancelled && turnBindingCurrent() && text != null && !text.isBlank();
            if (recorded) {
                compactor.record(text, upTo);
                LOGGER.info("[minesystem] compacted {} messages into {} chars",
                        upTo - from, compactor.summary().length());
            }
            analysisDiagnostic(d -> d.compactionEnd(result, recorded));
        } catch (Exception e) {
            analysisDiagnostic(d -> d.compactionFailure(e));
            // Not fatal: the window is over budget but still valid, and will be tried again
            // on the next request. A failed compaction must not cost the player an answer.
            LOGGER.warn("[minesystem] compaction failed: {}", diagnosticText(e.toString()));
        }
    }

    /**
     * Renders messages as plain text for the summarising request.
     *
     * <p>Includes any earlier summary so the new one is an extension of it rather than a
     * replacement for a different span — without it, each compaction would describe only its
     * own slice and the earliest conversation would drop out of the summary entirely.
     */
    static String renderForSummary(List<JsonObject> messages, String previousSummary) {
        StringBuilder sb = new StringBuilder();
        if (previousSummary != null && !previousSummary.isBlank()) {
            sb.append("（更早的摘要，请合并进新摘要）\n").append(previousSummary).append("\n\n");
        }
        for (JsonObject message : messages) {
            if (ChatStore.isPinned(message)) continue;
            String content = message.has("content") && !message.get("content").isJsonNull()
                    ? message.get("content").getAsString() : "";
            if (ChatStore.isSituation(message)) {
                sb.append("系统记录（内部世界状态、目标进度、关系或故事状态，不是用户原话）：")
                        .append(ChatStore.compactLegacySituation(content)).append('\n');
                continue;
            }
            String role = ContextManager.roleOf(message);
            if ("user".equals(role)) {
                sb.append("用户：").append(content).append('\n');
            } else if ("assistant".equals(role)) {
                if (content.isBlank()) content = SpeakTool.spokenText(message);
                if (!content.isBlank()) sb.append("你：").append(content).append('\n');
            } else if ("tool".equals(role)) {
                // A speak receipt says only that a line was said; the line itself is above.
                if (message.has("_speak")) continue;
                // The label names what was looked up; the result is what was learned. Both
                // matter for "查到了什么结论".
                String label = message.has("_label") && !message.get("_label").isJsonNull()
                        ? message.get("_label").getAsString() : "查询";
                sb.append("（查询：").append(label).append("）").append(clip(content)).append('\n');
            }
        }
        return sb.toString().trim();
    }
    /**
     * The prompt that does not change while the conversation lasts.
     *
     * <p>Everything that moves - the situation, the journal, the progress, the reasons behind the
     * standing - is sent per turn by {@link #turnContextMessage} instead, so the request a provider
     * sees is the last one plus an extension rather than a rewrite of the middle. That is the only
     * shape its prompt cache can match.
     */
    private String buildSystemPrompt() {
        try {
            CompanionState state = activeCompanionState();
            if (state == null) return stablePromptFallback();

            String built = buildStablePromptForState(state);
            if (built == null || built.isBlank()) return stablePromptFallback();
            lastSystemPrompt = built;
            return built;
        } catch (Throwable t) {
            // A broken prompt must not take down the whole conversation.
            LOGGER.warn("[minesystem] prompt assembly failed: {}", t.toString());
            return stablePromptFallback();
        }
    }

    /** Builds a prompt from the explicitly captured save used by an internal review. */
    private String buildStablePromptForState(CompanionState state) {
        if (state == null || state.goals() == null) return stablePromptFallback();
        try {
            Persona persona = activePersona(state.personaId());
            GoalSet set = activeSituationGoalSet(state);
            String built = PromptBuilder.build(persona, state.effectiveAffinity(), set);
            return built == null || built.isBlank() ? stablePromptFallback() : built;
        } catch (Throwable t) {
            LOGGER.warn("[minesystem] captured prompt assembly failed: {}", t.toString());
            return stablePromptFallback();
        }
    }
    private String stablePromptFallback() {
        return lastSystemPrompt == null || lastSystemPrompt.isBlank()
                ? FALLBACK_SYSTEM_PROMPT : lastSystemPrompt;
    }

    protected CompanionState activeCompanionState() {
        CompanionContext companion = AisysMod.companion();
        return companion == null ? null : companion.state();
    }

    protected Persona activePersona(String personaId) {
        return PersonaRegistry.get(personaId);
    }

    protected GoalSet activeSituationGoalSet(CompanionState state) {
        return state == null || state.goals() == null ? null : GoalRegistry.get(state.goals().goalSetId);
    }

    protected String pendingRewardAndShopLine() {
        return com.minesystem.tasks.QuestStore.forCurrentWorld().pendingRewardContext() + shopLine();
    }

    /** Selects the first waiting story before the situation is written to history. */
    private void prepareStoryTurn() {
        try {
            CompanionState state = activeCompanionState();
            if (state == null) return;
            Persona persona = activePersona(state.personaId());
            StoryProgress progress = state.storyProgress();
            if (progress.refresh(persona, state.effectiveAffinity())) state.saveMeta();
            Persona.Chapter pending = progress.firstPending(persona);
            if (pending != null) {
                activeStoryPersonaId = persona.id;
                activeStoryChapterId = pending.id;
            }
        } catch (Throwable t) {
            LOGGER.warn("[minesystem] story preparation failed: {}", t.toString());
        }
    }

    /** What is true right now, as the text of this turn's situation message. */
    protected String buildSituation(boolean includeStory) {
        try {
            CompanionState state = activeCompanionState();
            if (state == null) return "";

            Persona persona = activePersona(state.personaId());
            String rewards = pendingRewardAndShopLine();
            if (isUserInitiatedTurn() && !packPlanningTurn()) {
                return PromptBuilder.chatSituation(persona, state.effectiveAffinity(),
                        includeStory ? state.storyProgress() : null,
                        state.goals(), state.affinityLog(), rewards);
            }

            GoalSet set = activeSituationGoalSet(state);
            List<String> journal = state.journal() == null
                    ? List.of() : state.journal().recentLines(8);
            String tracked = trackedQuestLine();
            String proactiveGoals = tracked.isEmpty() ? rewards
                    : (rewards == null || rewards.isBlank() ? tracked : tracked + "\n" + rewards.strip());

            return PromptBuilder.situation(persona, state.effectiveAffinity(), includeStory ? state.storyProgress() : null,
                    set, state.goals(), journal, state.affinityLog(),
                    proactiveGoals);
        } catch (Throwable t) {
            LOGGER.warn("[minesystem] situation assembly failed: {}", t.toString());
            return "";
        }
    }

    /** Compact one-line summary of the currently tracked active quest for proactive awareness. */
    static String trackedQuestLine() {
        try {
            com.minesystem.tasks.Quest tracked = com.minesystem.tasks.QuestStore.forCurrentWorld().trackedTask();
            if (tracked == null || tracked.isAbandoned() || com.minesystem.tasks.Quest.DONE.equals(tracked.status())) {
                return "";
            }
            String title = tracked.title == null ? "" : tracked.title.strip();
            if (title.isEmpty()) return "";
            int total = tracked.steps == null ? 0 : tracked.steps.size();
            int done = 0;
            String nextDesc = "";
            if (tracked.steps != null) {
                for (com.minesystem.tasks.Step step : tracked.steps) {
                    if (step == null) continue;
                    if (com.minesystem.tasks.Step.DONE.equals(step.status)) done++;
                    else if (nextDesc.isEmpty() && step.desc != null && !step.desc.isBlank()) {
                        nextDesc = step.desc.strip();
                    }
                }
            }
            StringBuilder sb = new StringBuilder("当前追踪任务：").append(title);
            if (total > 0) {
                sb.append("（").append(done).append('/').append(total).append("步");
                if (!nextDesc.isEmpty()) sb.append("，当前步骤：").append(nextDesc);
                sb.append('）');
            }
            return sb.toString();
        } catch (Throwable unavailable) {
            return "";
        }
    }

    /** The player's shop balance as one fact for the goals section, or nothing without a shop or points. */
    private static String shopLine() {
        try {
            if (!com.minesystem.client.ClientShop.available()) return "";
            long balance = com.minesystem.client.ClientShop.balance();
            return balance <= 0 ? "" : "\n" + com.minesystem.client.ClientShop.currencyName() + "：" + balance + "（可在商店兑换）";
        } catch (Throwable unavailable) {
            return "";
        }
    }

    /** Commits a story only after the provider returned a complete spoken reply. */
    private void commitStoryReveal() {
        if (activeStoryPersonaId == null || activeStoryChapterId == null) return;
        try {
            CompanionState state = activeCompanionState();
            if (state == null || !activeStoryPersonaId.equals(state.personaId())) return;
            if (state.storyProgress().markPresented(activeStoryPersonaId, activeStoryChapterId)) {
                state.saveMeta();
            }
        } catch (Throwable t) {
            LOGGER.warn("[minesystem] story progress write failed: {}", t.toString());
        } finally {
            activeStoryPersonaId = null;
            activeStoryChapterId = null;
        }
    }

    /**
     * The situation text of this turn, with the planning environment flags for ordinary and planning
     * turns. Sent as part of the request-only turn context ({@link #turnContextMessage}); no longer
     * stored in the conversation.
     */
    private String turnSituation(boolean includeStory) {
        String situation = buildSituation(includeStory);
        situation += com.minesystem.goals.PackPlanningController.environmentContext(planningState(), isPackAnalysisBusy());
        return situation == null ? "" : situation;
    }

    /** Resets cache accounting when a different source or model starts producing rounds. */
    private void resetCacheStatsIfSourceChanged(ProviderSpec spec) {
        String key = String.valueOf(spec.provider()) + "\u0000"
                + String.valueOf(spec.baseUrl()) + "\u0000"
                + String.valueOf(spec.model()) + "\u0000"
                + String.valueOf(spec.protocol()) + "\u0000"
                + String.valueOf(spec.extraJson());
        if (!key.equals(cacheStatsSourceKey)) {
            cacheStats.reset();
            cacheStatsSourceKey = key;
        }
    }

    /**
     * One line per round saying what the prompt cost and how much of it came from the provider's
     * cache.
     *
     * <p>Worth its own line because the cache is invisible otherwise: both the bill and the latency
     * move with it, and neither says why. A source that reports no cache at all says so, rather than
     * being printed as a 0% hit - those are different facts and only one of them is a problem.
     */
    private void recordUsage(int round, LlmClient.Usage usage, com.minesystem.llm.ResponseDiagnostics diagnostics) {
        // Recorded even when the round has nothing to say about the cache, because the token counts
        // are worth keeping regardless; CacheStats decides what is unknown.
        cacheStats.record(usage);
        if (usage == null || !usage.reported()) return;
        int reasoning = diagnostics == null ? -1 : diagnostics.reasoningTokens();
        String outputPart = reasoning >= 0
                ? String.format(java.util.Locale.ROOT, ", output %d tokens (reasoning %d)", usage.completion(), reasoning)
                : String.format(java.util.Locale.ROOT, ", output %d tokens", usage.completion());
        if (!usage.cacheReported()) {
            LOGGER.info("[minesystem] model round {}: prompt {} tokens{}, cache not reported by this source",
                    round, usage.prompt(), outputPart);
            return;
        }
        LOGGER.info("[minesystem] model round {}: prompt {} tokens (cache {} hit / {} miss, {}%){}",
                round, usage.prompt(), usage.cached(), usage.miss(),
                Math.round(usage.hitRate() * 100), outputPart);
    }

    static boolean hasVisibleReply(String text) {
        return !com.minesystem.client.ui.ExpressionTagStream.stripLeadingTag(text).isBlank();
    }

    /**
     * Records the aborted reply so the conversation stays coherent: the model
     * should see what it had already said when the user speaks next.
     */
    private void keepPartial(String partial) {
        // A planning announcement has a complete factual template; never persist its stale/partial speech.
        if (planningEventBinding.get() != null) return;
        // Lines already said were stored as they were said; what is kept here is the line that
        // was cut off, which the model never had as a call and so is stored where it can see it.
        String spoken = storeReply(partial);
        if (!hasVisibleReply(spoken)) return;
        conversationStore().add(LlmClient.assistantMsg(spoken));
    }

    /** JVM flag that records conversation requests for {@code tools/dialogue_compare}. Off by default. */
    static final String CAPTURE_PROPERTY = "minesystem.captureRequests";

    /**
     * Writes one request - the messages and tools exactly as sent, never the source or its key - to
     * {@code config/minesystem/captures}, when the game was started with
     * {@code -Dminesystem.captureRequests=true}. Captures are what the offline comparison replays,
     * so it judges the real prompt rather than a reconstruction of it.
     */
    private void captureRequest(int round, ProviderSpec spec, List<JsonObject> messages, List<JsonObject> tools) {
        if (!Boolean.getBoolean(CAPTURE_PROPERTY)) return;
        try {
            JsonObject capture = new JsonObject();
            capture.addProperty("capturedAt", java.time.Instant.now().toString());
            capture.addProperty("round", round);
            capture.addProperty("protocol", spec == null ? "" : spec.dialect().id());
            capture.addProperty("model", spec == null ? "" : spec.model());
            com.google.gson.JsonArray sentMessages = new com.google.gson.JsonArray();
            for (JsonObject message : messages) sentMessages.add(message.deepCopy());
            capture.add("messages", sentMessages);
            com.google.gson.JsonArray sentTools = new com.google.gson.JsonArray();
            for (JsonObject tool : tools) sentTools.add(tool.deepCopy());
            capture.add("tools", sentTools);
            java.nio.file.Path dir = java.nio.file.Path.of("config", "minesystem", "captures");
            java.nio.file.Files.createDirectories(dir);
            String name = java.time.LocalDateTime.now().format(
                    java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS")) + "-r" + round + ".json";
            java.nio.file.Files.writeString(dir.resolve(name),
                    new com.google.gson.GsonBuilder().setPrettyPrinting().create().toJson(capture), StandardCharsets.UTF_8);
        } catch (Exception e) {
            LOGGER.warn("[minesystem] could not capture request: {}", e.toString());
        }
    }

    /**
     * Stores a line the moment its speak call has run and tells the callbacks, so it is shown
     * while the turn goes on. Agent thread.
     */
    private void publishLine(SpeakTool.Line line, String turnId, AgentCallback cb, int[] published) {
        String reply = SpeakTool.lineReplies(List.of(line)).get(0);
        synchronized (requestGate) {
            if (!turnBindingCurrent()) return;
            JsonObject message = LlmClient.assistantMsg(reply);
            message.addProperty(ContextManager.DISPLAY_ONLY, true);
            message.addProperty(ChatStore.TURN_KEY, turnId);
            conversationStore().add(message);
            published[0]++;
        }
        cb.onLineEnd(reply);
    }

    /** The part of a turn's streamed text after the lines already stored on their own. */
    static String unpublished(String streamed, int publishedLines) {
        if (streamed == null || publishedLines <= 0) return streamed;
        int at = 0;
        for (int i = 0; i < publishedLines; i++) {
            int next = streamed.indexOf('\n', at);
            if (next < 0) return "";
            at = next + 1;
        }
        return streamed.substring(at);
    }

    /** Sources that would not be told to call speak, so later turns go straight to the fallback. */
    private final java.util.Set<String> speakForcingRefused = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /** Only an explicit HTTP 400 tool-choice refusal is a session-wide capability limitation. */
    private static boolean isSpeakForcingCapabilityRefusal(Exception failure) {
        if (!(failure instanceof java.io.IOException)) return false;
        String message = failure.getMessage();
        if (message == null || !message.regionMatches(true, 0, "HTTP 400 ", 0, 9)) return false;
        String lower = message.toLowerCase(java.util.Locale.ROOT);
        return lower.contains("tool_choice") || lower.contains("tool choice")
                || (lower.contains("extended thinking") && lower.contains("tool"));
    }

    private static String forcingKey(ProviderSpec spec) {
        return spec == null ? "" : spec.dialect().id() + "|" + spec.baseUrl() + "|" + spec.model();
    }

    /** The active persona's expressions, which become speak's choices; null when none is loaded. */
    protected java.util.Map<String, String> speakExpressions() {
        try {
            CompanionContext companion = AisysMod.companion();
            CompanionState state = companion == null ? null : companion.state();
            if (state == null) return null;
            Persona persona = PersonaRegistry.get(state.personaId());
            return persona == null ? null : persona.expressions;
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * The reply as it should be recorded: a model that emits its planning as answer
     * text gets that planning removed here, once, so the bubble, the speech queue and
     * the stored log all see the same words.
     *
     * <p>One place on purpose. The streaming callbacks carry fragments, and whether a
     * fragment is planning cannot be known until the reply is complete, so the
     * cleaning has to happen at the end of a turn - and doing it at every end-of-turn
     * site separately is how one of them ends up forgotten.
     */
    static String storeReply(String raw) {
        String unwrapped = com.minesystem.chat.PseudoToolCallText.unwrapWithExpression(raw);
        if (com.minesystem.chat.PseudoToolCallText.containsPseudoToolCall(raw)
                && !unwrapped.equals(raw == null ? "" : raw)) {
            LOGGER.warn("[minesystem] unwrapped literal pseudo-tool-call reply ({} chars -> {})",
                    raw == null ? 0 : raw.length(), unwrapped.length());
        }
        String cleaned = com.minesystem.chat.ReplySanitizer.clean(unwrapped);
        if (com.minesystem.chat.ReplySanitizer.looksLeaked(unwrapped)) {
            // Worth knowing: repeated lines mean the chosen model leaks its thinking and
            // a model without that habit would be a better choice than this repair.
            LOGGER.warn("[minesystem] dropped leaked planning from a reply ({} chars -> {})",
                    unwrapped.length(), cleaned.length());
        }
        return cleaned;
    }

    /**
     * The tool result as the model should see it: blank lines collapsed.
     *
     * <p>The model mirrors the formatting of whatever sits immediately before
     * its turn, and a tool result is exactly that - so a tool that puts a blank
     * line between its rows and its footnote teaches the reply to break into
     * paragraphs, which the voice then reads as pauses. One place covers every
     * tool, including ones a mod registers later.
     */
    private static String forModel(String toolOutput) {
        if (toolOutput == null) return "";
        return toolOutput.replaceAll("\\n{2,}", "\n").strip();
    }

    public void shutdown() {
        com.minesystem.llm.LlmUsageTracker.shared().logSummary("session-end");
        cancelPackAnalysis();
        cancelActivePlanning();
        synchronized (this) {
            if (packPlanningExecutor != null) packPlanningExecutor.shutdownNow();
            if (packAnalysisExecutor != null) packAnalysisExecutor.shutdownNow();
        }
        executor.shutdownNow();
    }
}
