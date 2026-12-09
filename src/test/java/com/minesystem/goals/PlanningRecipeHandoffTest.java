package com.minesystem.goals;

import com.minesystem.agent.AgentLoop;
import com.minesystem.agent.PackAnalysisPolicy;
import com.minesystem.agent.PromptBuilder;
import com.minesystem.agent.SpeakTool;
import com.minesystem.agent.Tool;
import com.minesystem.agent.ToolRegistry;
import com.minesystem.chat.ChatStore;
import com.minesystem.knowledge.ReceiptText;
import com.minesystem.llm.LlmClient;
import com.minesystem.llm.ProviderSpec;
import com.minesystem.persona.Persona;
import com.minesystem.state.CompanionState;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Verifies 0.15.221 planning-to-chat recipe handoff: recipes verified in planning (plus any concrete
 * quest targets missed by the planner or promoted in 0-round queue mode) flow into GoalProgress,
 * PlanningOutcome receipts/observations, and main-thread turn context alongside strict anti-default rules.
 */
class PlanningRecipeHandoffTest {

    private static final String MODDED_CRAFTING_TABLE = """
            橡木工作台 的做法 · 1 种
            【工作台（含 2x2 手工） [minecraft:crafting]】可用方块：橡木工作台
            1. #minecraft:planks x2 + 燧石 x2 → 橡木工作台｜背包差 2 个（共需 4）
            注：78984 条配方读不到产物（...）
            """;

    private static final String ANDESITE_CATEGORIES = """
            安山合金锭 的做法 · 13 种（分 9 种方式，传 category 查看对应配方）
            1. 工作台（含 2x2 手工） [minecraft:crafting]（3 条）｜可用方块：橡木工作台
            2. 熔炉 [minecraft:smelting]（1 条）｜可用方块：熔炉
            3. 自动压缩 [create:automatic_packing]（1 条）｜可用方块：动力冲压机、工作盆
            """;

    private static final String ANDESITE_CRAFTING = """
            安山合金锭 的做法 · 3 种（筛选：minecraft:crafting）
            【工作台（含 2x2 手工） [minecraft:crafting]】可用方块：橡木工作台
            1. #forge:storage_blocks/andesite_alloy → 安山合金锭 x9｜背包差 1 个（共需 1）
            2. 安山合金粒 x9 → 安山合金锭｜背包差 9 个（共需 9）
            3. 铁锭 x5 + 安山岩 x4 → 安山合金锭 x4｜背包差 9 个（共需 9）
            """;

    private static final String FLINT_CRAFTING = """
            燧石 的做法 · 3 种（筛选：minecraft:crafting）
            【工作台（含 2x2 手工） [minecraft:crafting]】可用方块：橡木工作台
            1. 燧石块 → 燧石 x9｜背包差 1 个（共需 1）
            2. #gtceu:tools/crafting_mortars + 沙砾 → 燧石｜背包差 2 个（共需 2）
            3. 沙砾 x3 → 燧石｜背包差 3 个（共需 3）
            """;

    @Test
    void collectParsesStripsStockPrioritizesSynthesisExpandsCategoriesAndBackfillsQuestTargets() {
        List<PlanningOutcome.Call> planningCalls = List.of(
                call("find_recipes", "{\"output\":\"gtceu:andesite_alloy_ingot\"}", ANDESITE_CATEGORIES),
                call("find_recipes", "{\"output\":\"minecraft:flint\",\"category\":\"minecraft:crafting\",\"mode\":\"recipes\"}", FLINT_CRAFTING)
        );
        List<String> readerQueries = new ArrayList<>();
        PlanningBrief.Reader reader = (name, args) -> {
            assertEquals("find_recipes", name);
            String out = args.get("output").getAsString();
            String cat = args.has("category") ? args.get("category").getAsString() : "";
            readerQueries.add(out + (cat.isEmpty() ? "" : ":" + cat));
            if ("minecraft:crafting_table".equals(out)) return MODDED_CRAFTING_TABLE;
            if ("gtceu:andesite_alloy_ingot".equals(out) && "minecraft:crafting".equals(cat)) return ANDESITE_CRAFTING;
            return "未找到 " + out + " 的配方。";
        };

        String notes = PlanningRecipeNotes.collect(
                planningCalls,
                List.of("#minecraft:logs", "minecraft:crafting_table", "gtceu:andesite_alloy_ingot", "5CE79CE60BD5FC4D"),
                reader);

        assertTrue(readerQueries.contains("minecraft:crafting_table"), "missing quest target must be looked up: " + readerQueries);
        assertTrue(readerQueries.contains("gtceu:andesite_alloy_ingot:minecraft:crafting"),
                "category-only entry with minecraft:crafting must expand to concrete crafting recipes: " + readerQueries);
        assertFalse(readerQueries.stream().anyMatch(q -> q.contains("#minecraft:logs") || q.contains("5CE79CE60BD5FC4D")),
                "tags and ftb ids must not be queried as concrete recipes: " + readerQueries);

        assertTrue(notes.contains("橡木工作台 [minecraft:crafting_table]：[工作台] #minecraft:planks x2 + 燧石 x2 → 橡木工作台"), notes);
        assertTrue(notes.contains("安山合金锭 [gtceu:andesite_alloy_ingot]："), notes);
        assertTrue(notes.contains("铁锭 x5 + 安山岩 x4 → 安山合金锭 x4"), notes);
        assertTrue(notes.contains("沙砾 x3 → 燧石"), notes);
        assertFalse(notes.contains("背包差"), "transient inventory shortfalls must not persist: " + notes);
        assertFalse(notes.contains("78984"), "coverage boilerplate must not bloat notes: " + notes);

        // Primary synthesis recipes must be ranked ahead of storage-block unpacking.
        int primaryPos = notes.indexOf("铁锭 x5 + 安山岩 x4 → 安山合金锭 x4");
        int unpackPos = notes.indexOf("#forge:storage_blocks/andesite_alloy → 安山合金锭 x9");
        assertTrue(primaryPos > 0 && unpackPos > primaryPos,
                "primary synthesis recipe should come before storage-block unpacking: " + notes);
    }

    @Test
    void goalProgressAndGoalGuidancePersistClearAndRenderVerifiedRecipes(@TempDir Path dir) throws Exception {
        GoalSet set = new GoalSet();
        set.id = "pack-recipes";
        set.title = "Pack Recipes";
        BaseGoal g1 = new BaseGoal(); g1.id = "g1"; g1.title = "First";
        BaseGoal g2 = new BaseGoal(); g2.id = "g2"; g2.title = "Second";
        set.nodes.add(g1);
        set.nodes.add(g2);
        var cacheField = GoalRegistry.class.getDeclaredField("cache");
        cacheField.setAccessible(true);
        Object previous = cacheField.get(null);
        cacheField.set(null, new java.util.LinkedHashMap<>(java.util.Map.of(set.id, set)));
        try {
            CompanionState state = CompanionState.load(dir.toFile());
            state.setGoals(new GoalProgress(set.id));
            state.goals().routeGoalId = "g1";
            state.goals().routeSummary = "先做工作台";
            state.goals().setRouteRecipes("- 橡木工作台 [minecraft:crafting_table]：[工作台] #minecraft:planks x2 + 燧石 x2 → 橡木工作台");

            GoalProgress reloaded = GoalProgress.fromJson(state.goals().toJson());
            assertEquals(state.goals().routeRecipes, reloaded.routeRecipes);

            String ctx = GoalGuidanceSkill.verifiedRecipesContext(reloaded);
            assertTrue(ctx.contains("当前目标已核实配方"), ctx);
            assertTrue(ctx.contains("勿按原版默认猜"), ctx);
            assertTrue(ctx.contains("find_recipes"), ctx);
            assertTrue(ctx.contains("燧石 x2 → 橡木工作台"), ctx);

            // Saving a plan for the SAME goal preserves verified recipes.
            JsonObject sameGoalSave = new JsonObject();
            sameGoalSave.addProperty("action", "save");
            sameGoalSave.addProperty("goal_id", "g1");
            sameGoalSave.addProperty("route_summary", "更新后的 g1 计划");
            assertTrue(GoalGuidanceSkill.save(state, sameGoalSave).startsWith("路线摘要已保存。"));
            assertFalse(state.goals().routeRecipes.isBlank(), "same-goal plan edit should retain verified recipes");

            // Switching to a DIFFERENT goal clears old recipes so stale recipes never leak.
            JsonObject otherGoalSave = new JsonObject();
            otherGoalSave.addProperty("action", "save");
            otherGoalSave.addProperty("goal_id", "g2");
            otherGoalSave.addProperty("route_summary", "g2 计划");
            assertTrue(GoalGuidanceSkill.save(state, otherGoalSave).startsWith("路线摘要已保存。"));
            assertEquals("", state.goals().routeRecipes, "switching goals must clear prior goal's recipes");
            assertEquals("", GoalGuidanceSkill.verifiedRecipesContext(state.goals()));

            // Releasing current goal also clears routeRecipes.
            state.goals().setRouteRecipes("- test");
            assertTrue(state.goals().releaseCurrentGoal("g2"));
            assertEquals("", state.goals().routeRecipes);
        } finally {
            cacheField.set(null, previous);
        }
    }

    @Test
    void queuedPromotionAndMainChatBothReceiveVerifiedModpackRecipes(@TempDir Path dir) throws Exception {
        GoalSet set = new GoalSet();
        set.id = "handoff-pack";
        set.title = "Handoff Pack";
        BaseGoal g1 = new BaseGoal(); g1.id = "g1"; g1.title = "工作台";
        set.nodes.add(g1);
        var cacheField = GoalRegistry.class.getDeclaredField("cache");
        cacheField.setAccessible(true);
        Object previous = cacheField.get(null);
        cacheField.set(null, new java.util.LinkedHashMap<>(java.util.Map.of(set.id, set)));
        try {
            CompanionState state = CompanionState.load(dir.toFile());
            state.setGoals(new GoalProgress(set.id));
            state.goals().routeSummary = "原木拆木板做工作台";
            state.goals().routeGoalId = "";

            ToolRegistry registry = new ToolRegistry();
            registry.register(new Tool() {
                @Override public String name() { return "find_recipes"; }
                @Override public String description() { return "stub recipes"; }
                @Override public JsonObject parametersSchema() { return new JsonObject(); }
                @Override public String execute(JsonObject args) {
                    String out = args.has("output") ? args.get("output").getAsString() : "";
                    if ("minecraft:crafting_table".equals(out)) return MODDED_CRAFTING_TABLE;
                    return "未找到 " + out + " 的配方。";
                }
            });

            List<List<JsonObject>> capturedRequests = new ArrayList<>();
            LlmClient client = new LlmClient() {
                @Override
                public ChatResult chat(ProviderSpec spec, List<JsonObject> messages, List<JsonObject> tools, StreamCallback stream) {
                    capturedRequests.add(messages.stream().map(JsonObject::deepCopy).toList());
                    return new ChatResult("", List.of(new ToolCall("s1", SpeakTool.NAME,
                            "{\"text\":\"工作台这包改过配方，要两块木板加两颗燧石。\",\"final\":true}")));
                }
            };

            PlanningOutcome promoted = PlanningOutcome.fromQueuedPromotion(
                    "g1", "工作台", "q-1", "制作工作台",
                    List.of("做工作台（collect minecraft:crafting_table）"),
                    List.of("minecraft:crafting_table"),
                    true, List.of());

            ChatStore chat = ChatStore.memoryOnly();
            AgentLoop loop = new AgentLoop(chat, registry, client) {
                @Override protected ProviderSpec providerForTurn() { return ProviderSpec.defaults("custom"); }
                @Override protected CompanionState planningState() { return state; }
                @Override protected CompanionState activeCompanionState() { return state; }
                @Override protected Persona activePersona(String personaId) {
                    Persona p = new Persona(); p.id = "observer"; p.name = "观测者"; return p;
                }
                @Override protected GoalSet planningGoalSet(CompanionState owner) { return set; }
                @Override protected GoalSet activeSituationGoalSet(CompanionState owner) { return set; }
                @Override protected String buildSituation(boolean story) { return ""; }
                @Override protected String savedPlanningRoute(CompanionState owner, GoalSet goalSet) { return "saved route"; }
                @Override protected String executePackPlanningTool(LlmClient.ToolCall call, JsonObject args) {
                    return registry.execute(call.name(), args.toString());
                }
                @Override protected PlanningOutcome promotePlannedGoal(CompanionState owner, GoalSet goalSet, BooleanSupplier current) {
                    owner.goals().routeGoalId = "g1";
                    owner.goals().routeSummary = "先做工作台";
                    return promoted;
                }
            };

            try {
                // 1) 0-round queued promotion triggers recipe verification -> announcePlanning receives modded recipe.
                CountDownLatch announceDone = new CountDownLatch(1);
                AtomicReference<String> status = new AtomicReference<>("");
                assertTrue(loop.sendPackPlanning(() -> true, new AgentLoop.AgentCallback() {
                    @Override public void onChunk(String delta) { }
                    @Override public void onComplete(String text) { status.set("complete"); announceDone.countDown(); }
                    @Override public void onError(String error) { status.set("error:" + error); announceDone.countDown(); }
                    @Override public void onCancelled(String text) { status.set("cancelled"); announceDone.countDown(); }
                }));
                assertTrue(announceDone.await(15, TimeUnit.SECONDS));
                assertEquals("complete", status.get());
                assertEquals(1, capturedRequests.size(), "0-round promotion should run only the 1-round announcement");

                String announceDump = capturedRequests.get(0).toString();
                assertTrue(announceDump.contains("#minecraft:planks x2 + 燧石 x2 → 橡木工作台"),
                        "announcement turn must see verified modded crafting table recipe: " + announceDump);
                assertTrue(announceDump.contains("严禁凭原版经验补全或猜测未列出的合成表"),
                        "announcement instruction must forbid guessing unlisted recipes: " + announceDump);
                assertTrue(state.goals().routeRecipes.contains("燧石 x2 → 橡木工作台"),
                        "verified recipe must persist on GoalProgress: " + state.goals().routeRecipes);
                assertTrue(promoted.receiptText().contains("已核实配方："),
                        "planning transcript receipt should include verified recipes: " + promoted.receiptText());

                // 2) Subsequent ordinary user chat turn also receives the verified recipe in routeMessage + sharp rule.
                CountDownLatch chatDone = new CountDownLatch(1);
                loop.sendUserMessage("工作台怎么合？", new AgentLoop.AgentCallback() {
                    @Override public void onChunk(String delta) { }
                    @Override public void onComplete(String text) { chatDone.countDown(); }
                    @Override public void onError(String error) { chatDone.countDown(); }
                    @Override public void onCancelled(String text) { chatDone.countDown(); }
                });
                assertTrue(chatDone.await(15, TimeUnit.SECONDS));
                assertEquals(2, capturedRequests.size());
                String chatDump = capturedRequests.get(1).toString();
                assertTrue(chatDump.contains("当前目标已核实配方"),
                        "main chat turn must receive verified recipes block: " + chatDump);
                assertTrue(chatDump.contains("#minecraft:planks x2 + 燧石 x2 → 橡木工作台"),
                        "main chat turn must receive exact modded recipe: " + chatDump);
                assertTrue(chatDump.contains("严禁按原版默认直答"),
                        "main chat system prompt must forbid assuming vanilla defaults: " + chatDump);
            } finally {
                loop.shutdown();
            }
        } finally {
            cacheField.set(null, previous);
        }
    }

    @Test
    void promptsExplicitlyForbidAssumingVanillaRecipes() {
        assertTrue(PackAnalysisPolicy.KNOWLEDGE_RULES.contains("严禁按原版默认直答"));
        assertTrue(PackAnalysisPolicy.KNOWLEDGE_RULES.contains("find_recipes"));
        assertTrue(PackPlanningController.ANNOUNCE_INSTRUCTION.contains("严禁凭原版经验补全或猜测未列出的合成表"));
        assertTrue(PackPlanningController.PLANNING_RULES.contains("绝不凭原版默认写"));

        Persona empty = new Persona();
        empty.name = "offline";
        String prompt = PromptBuilder.build(empty, null, null);
        assertTrue(prompt.length() < 1700, "empty-persona system prompt must stay under 1700 chars: " + prompt.length());
    }

    private static PlanningOutcome.Call call(String name, String args, String output) {
        return new PlanningOutcome.Call(name, JsonParser.parseString(args).getAsJsonObject(), output);
    }
}
