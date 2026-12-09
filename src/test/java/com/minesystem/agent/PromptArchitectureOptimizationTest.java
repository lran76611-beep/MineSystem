package com.minesystem.agent;

import com.minesystem.affinity.Affinity;
import com.minesystem.affinity.AffinityTools;
import com.minesystem.avatar.HudPinData;
import com.minesystem.chat.ChatStore;
import com.minesystem.chat.ChatTools;
import com.minesystem.chat.TranscriptPlan;
import com.minesystem.config.PromptSettings;
import com.minesystem.goals.BaseGoal;
import com.minesystem.goals.GoalGuidanceSkill;
import com.minesystem.goals.GoalProgress;
import com.minesystem.goals.GoalSet;
import com.minesystem.goals.PackPlanningController;
import com.minesystem.goals.PackRouteTool;
import com.minesystem.goals.PlanningBrief;
import com.minesystem.knowledge.Cards;
import com.minesystem.knowledge.ItemInfoTool;
import com.minesystem.knowledge.ItemListTool;
import com.minesystem.knowledge.McModTool;
import com.minesystem.llm.AnthropicMessagesProtocol;
import com.minesystem.llm.ChatProtocol;
import com.minesystem.llm.GeminiProtocol;
import com.minesystem.llm.LlmClient;
import com.minesystem.llm.OpenAiResponsesProtocol;
import com.minesystem.llm.ProviderSpec;
import com.minesystem.llm.TokenEstimator;
import com.minesystem.persona.Persona;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Method;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Verifies the P0 + P1 prompt architecture optimizations (0.15.216):
 * - Per-turn instruction & pinned memos never pollute top-level system on Responses/Anthropic/Gemini
 * - AnthropicMessagesProtocol emits ephemeral cache_control breakpoints and LlmClient self-heals 400s
 * - Slimmed chat tool schemas drop dead pack_route analysis fields and 104-key GLFW dump
 * - PlanningBrief deduplicates candidate descriptions, collapses old completed nodes, and trims receipts
 * - Daily affinity review uses compact persona core + single adjust_affinity tool
 * - Compaction budget accounts for tool schema tokens
 */
class PromptArchitectureOptimizationTest {

    private static ProviderSpec spec(String protocol, String url, String model) {
        return new ProviderSpec("custom", "test-key", url, model, 0.7, 4096, "", protocol);
    }

    @Test
    void perTurnInstructionAndPinnedMemosNeverMutateTopLevelSystemAcrossProtocols() throws Exception {
        ChatStore store = ChatStore.memoryOnly();
        store.add(LlmClient.userMsg("你好"));
        store.add(LlmClient.assistantMsg("你好呀。"));
        JsonObject pin = LlmClient.userMsg(ChatTools.PIN_PREFIX + "用户不喜欢剧透");
        store.add(pin, ChatStore.TIER_PINNED);
        store.add(LlmClient.userMsg("聊聊别的"));

        // Pinned user-role memo must remain invisible to transcript, HUD pin, and review evidence.
        assertEquals(3, TranscriptPlan.of(store.history()).size(), "pinned memo must not draw as chat bubble");
        assertEquals(3, HudPinData.recentMessages(store.history()).size(), "pinned memo must not show in HUD pin");
        assertFalse(AgentLoop.recentDialogueForReview(store.history()).contains("不喜欢剧透"));
        assertFalse(AgentLoop.renderForSummary(store.history(), "").contains("不喜欢剧透"));
        assertEquals("用户不喜欢剧透", ChatTools.stripPinPrefix(pin.get("content").getAsString()));
        assertEquals("旧格式备忘", ChatTools.stripPinPrefix("（需长期记住）旧格式备忘"));

        AgentLoop loop = new AgentLoop(store, new ToolRegistry(), new LlmClient()) {
            @Override protected JsonObject routeMessage() { return ChatStore.situationMsg("route-ctx"); }
        };
        try {
            Method assemble = AgentLoop.class.getDeclaredMethod("assembledContext", ProviderSpec.class,
                    String.class, JsonObject.class, String.class);
            assemble.setAccessible(true);
            @SuppressWarnings("unchecked")
            List<JsonObject> msgs = (List<JsonObject>) assemble.invoke(loop,
                    ProviderSpec.defaults("custom"), "per-turn-dynamic-instruction", null, "STABLE_SYSTEM_ONLY");

            // Only index 0 is role="system"; dynamic instruction is a labelled user message at the tail.
            long systemCount = msgs.stream().filter(m -> "system".equals(m.get("role").getAsString())).count();
            assertEquals(1, systemCount, "only stable system prompt should carry role=system: " + msgs);
            assertEquals("STABLE_SYSTEM_ONLY", msgs.get(0).get("content").getAsString());

            // Route must sit right before player's "聊聊别的" (not shifted by the pinned memo before it).
            int routeIdx = -1, playerIdx = -1, instrIdx = -1;
            for (int i = 0; i < msgs.size(); i++) {
                String c = msgs.get(i).get("content").getAsString();
                if (c.contains("route-ctx")) routeIdx = i;
                if ("聊聊别的".equals(c)) playerIdx = i;
                if (c.contains("per-turn-dynamic-instruction")) instrIdx = i;
            }
            assertEquals(playerIdx - 1, routeIdx, "pinned memo must not offset route placement");
            assertTrue(instrIdx > playerIdx);
            assertEquals("user", msgs.get(instrIdx).get("role").getAsString());

            // Verify top-level system field stays pure across OpenAI Responses, Anthropic, and Gemini.
            JsonObject resp = new OpenAiResponsesProtocol().buildBody(
                    spec(ChatProtocol.OPENAI_RESPONSES, "https://example.invalid", "gpt-4o"), msgs, List.of());
            assertEquals("STABLE_SYSTEM_ONLY", resp.get("instructions").getAsString());

            JsonObject anth = new AnthropicMessagesProtocol().buildBody(
                    spec(ChatProtocol.ANTHROPIC_MESSAGES, "https://example.invalid", "claude-sonnet-4-5"), msgs, List.of());
            assertEquals("STABLE_SYSTEM_ONLY",
                    anth.getAsJsonArray("system").get(0).getAsJsonObject().get("text").getAsString());

            JsonObject gem = new GeminiProtocol().buildBody(
                    spec(ChatProtocol.GEMINI, "https://example.invalid", "gemini-2.5-flash"), msgs, List.of());
            JsonArray gemParts = gem.getAsJsonObject("systemInstruction").getAsJsonArray("parts");
            assertEquals(1, gemParts.size());
            assertEquals("STABLE_SYSTEM_ONLY", gemParts.get(0).getAsJsonObject().get("text").getAsString());
        } finally {
            loop.shutdown();
        }
    }

    @Test
    void anthropicEmitsEphemeralCacheBreakpointsAndSelfHeals400OnUnsupportedRelay() throws Exception {
        AnthropicMessagesProtocol protocol = new AnthropicMessagesProtocol();
        JsonObject sys = new JsonObject();
        sys.addProperty("role", "system");
        sys.addProperty("content", "stable persona");
        List<JsonObject> msgs = List.of(
                sys,
                LlmClient.userMsg("turn 1"),
                LlmClient.assistantMsg("reply 1"),
                LlmClient.userMsg("turn 2")
        );
        ToolRegistry reg = new ToolRegistry();
        reg.register(new AffinityTools.Adjust());
        List<JsonObject> tools = reg.toOpenAiTools();

        JsonObject body = protocol.buildBody(
                spec(ChatProtocol.ANTHROPIC_MESSAGES, "https://api.anthropic.com/v1", "claude-sonnet-4-5"),
                msgs, tools);

        // 1. system is block array with ephemeral cache_control
        JsonArray sysArr = body.getAsJsonArray("system");
        assertEquals(1, sysArr.size());
        assertEquals("ephemeral", sysArr.get(0).getAsJsonObject()
                .getAsJsonObject("cache_control").get("type").getAsString());

        // 2. last tool has ephemeral cache_control
        JsonArray wireTools = body.getAsJsonArray("tools");
        assertEquals("ephemeral", wireTools.get(wireTools.size() - 1).getAsJsonObject()
                .getAsJsonObject("cache_control").get("type").getAsString());

        // 3. last 2 messages have ephemeral cache_control on their last cacheable block (4 total)
        JsonArray wireMsgs = body.getAsJsonArray("messages");
        assertEquals(3, wireMsgs.size());
        assertFalse(wireMsgs.get(0).getAsJsonObject().getAsJsonArray("content")
                .get(0).getAsJsonObject().has("cache_control"));
        assertEquals("ephemeral", wireMsgs.get(1).getAsJsonObject().getAsJsonArray("content")
                .get(0).getAsJsonObject().getAsJsonObject("cache_control").get("type").getAsString());
        assertEquals("ephemeral", wireMsgs.get(2).getAsJsonObject().getAsJsonArray("content")
                .get(0).getAsJsonObject().getAsJsonObject("cache_control").get("type").getAsString());

        // 4. HTTP 400 rejecting cache_control self-heals, strips breakpoints, and remembers per endpoint
        AtomicInteger hits = new AtomicInteger();
        AtomicReference<JsonObject> healedReq = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/messages", exchange -> {
            hits.incrementAndGet();
            JsonObject req = JsonParser.parseString(
                    new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)).getAsJsonObject();
            if (req.toString().contains("cache_control")) {
                byte[] err = "{\"error\":{\"message\":\"Extra inputs are not permitted: cache_control\"}}"
                        .getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(400, err.length);
                exchange.getResponseBody().write(err);
            } else {
                healedReq.set(req);
                byte[] ok = ("data: {\"type\":\"content_block_delta\",\"index\":0,\"delta\":{\"type\":\"text_delta\",\"text\":\"ok\"}}\n\n"
                        + "data: {\"type\":\"message_delta\",\"delta\":{\"stop_reason\":\"end_turn\"}}\n\n")
                        .getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, ok.length);
                exchange.getResponseBody().write(ok);
            }
            exchange.close();
        });
        server.start();
        try {
            ProviderSpec relay = spec(ChatProtocol.ANTHROPIC_MESSAGES,
                    "http://127.0.0.1:" + server.getAddress().getPort() + "/v1", "claude-relay-no-cache");
            LlmClient client = new LlmClient();
            assertEquals("ok", client.chat(relay, msgs, tools, null).content());
            assertEquals(2, hits.get());
            assertNotNull(healedReq.get());
            assertFalse(healedReq.get().toString().contains("cache_control"));
            assertTrue(healedReq.get().get("system").isJsonPrimitive(), "fallback flattens system array to string");

            // Next call skips the 400 probe immediately
            assertEquals("ok", client.chat(relay, msgs, tools, null).content());
            assertEquals(3, hits.get());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void slimmedToolSchemasDropLegacyPackRouteFieldsAndTrimVerboseDescriptions() {
        JsonObject packRoute = ToolRegistry.toOpenAiTool(new PackRouteTool());
        JsonObject packProps = packRoute.getAsJsonObject("function")
                .getAsJsonObject("parameters").getAsJsonObject("properties");
        assertFalse(packProps.has("analysis_token"), "legacy analysis_token must not ship in chat schema");
        assertFalse(packProps.has("milestones"), "legacy write_chapter fields must not ship in chat schema");
        assertFalse(packProps.has("stages"), "legacy write_overview fields must not ship in chat schema");
        assertTrue(packProps.has("action") && packProps.has("goal_id") && packProps.has("revision"));
        assertTrue(packRoute.toString().length() < 1100, "pack_route schema should be compact: " + packRoute.toString().length());

        JsonObject itemInfo = ToolRegistry.toOpenAiTool(new ItemInfoTool());
        assertFalse(itemInfo.toString().contains("kp_decimal"), "104-key GLFW table must not bloat every turn");
        assertTrue(itemInfo.toString().length() < 1400, "item_info schema should be compact: " + itemInfo.toString().length());

        JsonObject makeCard = ToolRegistry.toOpenAiTool(new Cards.Make());
        assertTrue(makeCard.toString().length() < 2000, "make_card schema should be compact: " + makeCard.toString().length());

        JsonObject mcmod = ToolRegistry.toOpenAiTool(new McModTool());
        assertTrue(mcmod.toString().length() < 1200, "mcmod_query schema should be compact: " + mcmod.toString().length());

        JsonObject listItems = ToolRegistry.toOpenAiTool(new ItemListTool());
        assertTrue(listItems.toString().length() < 1100, "list_items schema should be compact: " + listItems.toString().length());

        // Concise environmentContext & GoalGuidanceSkill.context
        String env = PackPlanningController.environmentContext(null, false);
        assertFalse(env.contains("每轮核实此状态"), "imperative chatter removed: " + env);
        GoalProgress longPlan = new GoalProgress("test");
        longPlan.routeGoalId = "g1";
        longPlan.routeSummary = "计划内容".repeat(400);
        String ctx = GoalGuidanceSkill.context(longPlan);
        assertTrue(ctx.length() < 800, "ordinary chat route context must cap long legacy plans: " + ctx.length());
    }

    @Test
    void planningBriefDeduplicatesCandidateDescriptionsCollapsesCompletedNodesAndTrimsWindowReceipts(@TempDir Path dir) {
        GoalSet set = new GoalSet();
        set.id = "dedup-pack";
        set.title = "Dedup Pack";
        set.chapters.add(new GoalSet.Chapter("c1", "第一章", 0));
        GoalProgress progress = new GoalProgress(set.id);

        for (int i = 1; i <= 12; i++) {
            BaseGoal done = new BaseGoal();
            done.id = "done-" + i;
            done.title = "已完成节点" + i;
            done.chapter = "c1";
            set.nodes.add(done);
            progress.complete(done.id);
        }
        BaseGoal open = new BaseGoal();
        open.id = "open-1";
        open.title = "当前可做节点";
        open.chapter = "c1";
        open.desc = "UNIQUE_CANDIDATE_DESC_MARKER_12345";
        set.nodes.add(open);

        com.minesystem.state.CompanionState state = com.minesystem.state.CompanionState.load(dir.toFile());
        state.setGoals(progress);

        List<String> receipts = new ArrayList<>();
        for (int i = 1; i <= 8; i++) receipts.add("历史回执 #" + i + "：" + "甲".repeat(300));

        // Build with cold window vs warm window
        String cold = PlanningBrief.build(state, set, List.of(), List.of(), receipts, false, (n, a) -> "");
        String warm = PlanningBrief.build(state, set, List.of(), List.of(), receipts, true, (n, a) -> "");
        assertTrue(cold.contains("历史回执 #1"), "cold window keeps full receipt history");
        assertFalse(warm.contains("历史回执 #1"), "warm window omits older receipts already in planning-chat.jsonl");
        assertTrue(warm.contains("历史回执 #8"), "warm window still keeps newest receipts");

        // Verify bearings deduplication & completed-node collapsing inside full built brief
        assertTrue(cold.contains("已省略较早完成的 8 个前置节点"), cold);
        assertFalse(cold.contains("[done-1]"), "old completed nodes collapsed: " + cold);
        assertTrue(cold.contains("[done-12]"), "recent completed nodes kept: " + cold);
        assertTrue(cold.contains("详情见下方候选链"), cold);
        int firstDesc = cold.indexOf("UNIQUE_CANDIDATE_DESC_MARKER_12345");
        int lastDesc = cold.lastIndexOf("UNIQUE_CANDIDATE_DESC_MARKER_12345");
        assertTrue(firstDesc > 0 && firstDesc == lastDesc,
                "candidate node description must appear only once (in candidate chain, not duplicated in full node list)");
    }

    @Test
    void affinityReviewPromptIsCompactAndToolsBudgetTriggersCompaction(@TempDir Path dir) throws Exception {
        Persona persona = new Persona();
        persona.id = "demon";
        persona.name = "恶魔";
        persona.identity = "我是恶魔。";
        persona.coreTension = "嘴硬心软";
        persona.values = new String[]{"自由", "诚实"};
        persona.relationship = "搭档";
        persona.speechStyle = "说话带刺".repeat(80);
        persona.actorKnowsBackstory = true;
        Persona.Chapter ch = new Persona.Chapter();
        ch.id = "c1"; ch.title = "往事"; ch.text = "很长的演员笔记。".repeat(200);
        persona.backstory.chapters = List.of(ch);

        String full = PromptBuilder.build(persona, new Affinity(), null);
        String review = PromptBuilder.buildForAffinityReview(persona, new Affinity());
        assertTrue(review.contains("我是恶魔"));
        assertTrue(review.contains("嘴硬心软"));
        assertFalse(review.contains("演员笔记"), "review prompt must omit actorNotes");
        assertFalse(review.contains("speak"), "review prompt must omit speak mechanics");
        assertTrue(review.length() < full.length() / 2, "review prompt should be much smaller than full prompt");

        // Compaction budget must include tool schema tokens
        ToolRegistry reg = new ToolRegistry();
        reg.register(new Tool() {
            @Override public String name() { return "big_tool"; }
            @Override public String description() { return "工具说明".repeat(500); }
            @Override public JsonObject parametersSchema() { return new JsonObject(); }
            @Override public String execute(JsonObject args) { return "ok"; }
        });
        List<JsonObject> bigTools = reg.toOpenAiTools();
        assertTrue(TokenEstimator.estimateTools(bigTools) >= 1500);

        ChatStore store = ChatStore.memoryOnly();
        store.add(LlmClient.userMsg("老问题1"));
        store.add(LlmClient.assistantMsg("老回复1"));
        store.add(LlmClient.userMsg("当前问题"));
        AtomicInteger compactions = new AtomicInteger();
        AgentLoop loop = new AgentLoop(store, reg, new LlmClient() {
            @Override public ChatResult chat(ProviderSpec s, List<JsonObject> messages, List<JsonObject> t, StreamCallback cb) {
                compactions.incrementAndGet();
                return new ChatResult("紧凑摘要", List.of());
            }
        });
        try {
            Method assembleWithTools = AgentLoop.class.getDeclaredMethod("assembledContext",
                    ProviderSpec.class, String.class, JsonObject.class, String.class, JsonObject.class, List.class);
            assembleWithTools.setAccessible(true);
            // contextLength=2048 -> contextBudget=1024; messages alone are tiny (~50 tok), but tools are ~2000 tok!
            ProviderSpec smallWindow = new ProviderSpec("custom", "", "", "", 0.7, 512, "", "openai_chat", "default", 2048);
            assembleWithTools.invoke(loop, smallWindow, null, null, "sys", null, bigTools);
            assertEquals(1, compactions.get(), "tool schema tokens must count toward compaction budget");
        } finally {
            loop.shutdown();
        }
    }

    @Test
    void retiredCompactionAndAffinityReviewDefaultsMigrateCleanly(@TempDir Path root) throws Exception {
        java.nio.file.Path file = java.nio.file.Files.createDirectories(root.resolve("minesystem")).resolve("prompts.json");
        String oldCompaction = "把下面这段对话压缩成中文摘要，供你自己之后回忆。"
                + "保留：用户说过的事实与偏好、做过什么、查到了什么结论、承诺过什么，以及目标线的重要进度、使命和已作出的选择。"
                + "保留已经解锁并实际谈过的故事记忆，以及仍未解锁的记忆边界；内部世界状态、目标进度和关系/故事状态不是用户原话，要标明为系统记录。"
                + "丢掉寒暄与重复。不要编造，只写这段里真实出现的内容。直接输出摘要正文，不要加标题或客套。";
        JsonObject json = new JsonObject();
        json.addProperty("compaction", oldCompaction);
        java.nio.file.Files.writeString(file, json.toString(), StandardCharsets.UTF_8);
        java.lang.reflect.Field active = PromptSettings.class.getDeclaredField("active");
        active.setAccessible(true);
        Object prev = active.get(null);
        try {
            PromptSettings loaded = PromptSettings.load(root.toFile());
            assertTrue(loaded.compaction.contains("1000 字以内"), loaded.compaction);
            assertFalse(loaded.affinityReview.contains("协议完整性"), loaded.affinityReview);
        } finally {
            active.set(null, prev);
        }
    }

    @Test
    void replyVarietyFoldsIntoSinglePreTurnContextAndFreezesAcrossToolRounds() throws Exception {
        ChatStore store = ChatStore.memoryOnly();
        store.add(LlmClient.userMsg("你好"));
        store.add(LlmClient.assistantMsg("[e:idle] 哟，来了。"));
        store.add(LlmClient.userMsg("天黑了"));
        store.add(LlmClient.assistantMsg("[e:idle] 门关好。"));
        store.add(LlmClient.userMsg("帮我查个配方"));

        AgentLoop loop = new AgentLoop(store, new ToolRegistry(), new LlmClient()) {
            @Override protected JsonObject routeMessage() { return ChatStore.situationMsg("synthetic-route"); }
        };
        try {
            Method assemble = AgentLoop.class.getDeclaredMethod("assembledContext",
                    ProviderSpec.class, String.class, JsonObject.class, String.class, JsonObject.class, List.class);
            assemble.setAccessible(true);
            JsonObject activity = AgentLoop.turnContextMessage("## 待办与奖励\n商店积分：10", "");
            @SuppressWarnings("unchecked")
            List<JsonObject> round1 = (List<JsonObject>) assemble.invoke(
                    loop, ProviderSpec.defaults("custom"), "", null, "sys", activity, List.of());

            // Pre-turn context merges activity + labelledRoute + replyVariety into ONE user block before current player turn.
            int playerIdx = -1;
            for (int i = 0; i < round1.size(); i++) {
                if ("帮我查个配方".equals(round1.get(i).get("content").getAsString())) playerIdx = i;
            }
            assertTrue(playerIdx > 1);
            assertEquals(round1.size() - 1, playerIdx, "player message must be last in round 1 (no trailing variety user row)");
            String preTurn1 = round1.get(playerIdx - 1).get("content").getAsString();
            assertTrue(preTurn1.startsWith(AgentLoop.TURN_CONTEXT_LABEL), preTurn1);
            assertTrue(preTurn1.contains("synthetic-route"), preTurn1);
            assertTrue(preTurn1.contains("「哟」「门关好」"), preTurn1);

            // Simulate Round 1 calling speak(final=false) + a lookup tool -> Round 2 must freeze preTurn and end with role="tool".
            LlmClient.ToolCall speak = new LlmClient.ToolCall("sp1", "speak",
                    "{\"expression\":\"idle\",\"text\":\"等我查一下。\",\"final\":false}");
            LlmClient.ToolCall lookup = new LlmClient.ToolCall("lk1", "find_recipes", "{\"item\":\"stone\"}");
            store.add(LlmClient.assistantMsgWithTools(null, List.of(speak, lookup)));
            store.add(LlmClient.toolMsg("sp1", "ok"));
            store.add(LlmClient.toolMsg("lk1", "recipe-result"));

            @SuppressWarnings("unchecked")
            List<JsonObject> round2 = (List<JsonObject>) assemble.invoke(
                    loop, ProviderSpec.defaults("custom"), "", null, "sys", activity, List.of());
            assertEquals("tool", round2.get(round2.size() - 1).get("role").getAsString(),
                    "tool round must end with tool result, never a trailing user(variety) message");
            String preTurn2 = round2.get(playerIdx - 1).get("content").getAsString();
            assertEquals(preTurn1, preTurn2, "pre-turn context including replyVariety must stay frozen across tool rounds");
        } finally {
            loop.shutdown();
        }
    }

    @Test
    void p2DeduplicatesSystemRulesAndRetiresSecondFirstMeetingPromise(@TempDir Path root) throws Exception {
        assertTrue(PromptBuilder.TASK_CHANGE_RULES.length() < 180,
                "TASK_CHANGE_RULES should stay concise: " + PromptBuilder.TASK_CHANGE_RULES.length());
        assertTrue(SpeakTool.promptSection(5).length() < 120,
                "SpeakTool.promptSection should avoid repeating expression/tool docs: " + SpeakTool.promptSection(5).length());
        String abandonDesc = new com.minesystem.tasks.QuestTools.AbandonQuest().description();
        assertTrue(abandonDesc.contains("skipped") && abandonDesc.contains("query_goals"), abandonDesc);

        PromptSettings fresh = new PromptSettings();
        assertFalse(fresh.firstMeeting.contains("第二条消息"), fresh.firstMeeting);
        assertTrue(fresh.firstMeeting.contains("初次问候聚焦身份与联络方式"), fresh.firstMeeting);

        Path file = java.nio.file.Files.createDirectories(root.resolve("minesystem")).resolve("prompts.json");
        String retiredFirstMeeting = "这是你和用户第一次见面，此前没有任何相处记录。\n"
                + "【向用户说明的内容】\n"
                + "身份与称呼：介绍当前人格的公开代号，让用户清楚你是其认知中称为系统的存在，也是这个 Minecraft 世界中的系统陪伴者。"
                + "绑定关系：说明你已经与用户建立绑定关系，用户是你的宿主。"
                + "大致职责：概括你会引导并协助用户完成这个世界中目标线的所有目标，也能为用户查阅资料和发布任务。"
                + "分工：用户负责选择方向，你负责观察、判断和协助，决定权属于用户。"
                + "联络与界面：自然告知用户三件事——随时在聊天栏输入 @ 补全你的代号即可呼出快捷对话、按住 K 键可打开功能轮盘查看全部面板与使用指南、屏幕上的常驻悬浮窗会显示当前任务与未读通知。"
                + "个性化收尾：完成上述介绍后，最后用一句符合当前人格身份与个性的自然话语，表达你对用户的选择、共同旅程或未来经历的兴趣、期待或态度。\n"
                + "【内部约束，不是介绍内容】\n"
                + "介绍简短些，职责只说大概，不逐项展开功能、工作流程或工具用法；代号、系统身份、宿主绑定、联络方式与大致使命说清楚即可。"
                + "当前环境、用户状态、具体进度和眼前建议留到问候完成后的第二条消息。"
                + "初见不主动介绍生前经历、记忆状态、死亡条件或系统转化；目标和未解锁的生前经历不可虚构。";
        JsonObject oldJson = new JsonObject();
        oldJson.addProperty("firstMeeting", retiredFirstMeeting);
        java.nio.file.Files.writeString(file, oldJson.toString(), StandardCharsets.UTF_8);

        java.lang.reflect.Field active = PromptSettings.class.getDeclaredField("active");
        active.setAccessible(true);
        Object prev = active.get(null);
        try {
            PromptSettings migrated = PromptSettings.load(root.toFile());
            assertEquals(fresh.firstMeeting, migrated.firstMeeting);
            assertFalse(migrated.firstMeeting.contains("第二条消息"));
        } finally {
            active.set(null, prev);
        }
    }

    @Test
    void shippedObserverEnablesActorNotesWithRedactedName() throws Exception {
        try (var in = PromptArchitectureOptimizationTest.class.getResourceAsStream(
                "/assets/minesystem/personas/observer/persona.json")) {
            assertNotNull(in);
            String raw = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            Persona observer = new com.google.gson.Gson().fromJson(raw, Persona.class);
            assertTrue(observer.actorKnowsBackstory, "observer must enable actorKnowsBackstory");
            String prompt = PromptBuilder.build(observer, new Affinity(), null);
            assertTrue(prompt.contains("# 演员笔记：你完整的一生"), prompt);
            assertTrue(prompt.contains("【书页之间】") && prompt.contains("【下一段路】"), prompt);
            for (String secret : List.of("埃莉诺", "阿什韦尔", "Elinor", "Ashwell")) {
                assertFalse(prompt.contains(secret), "observer actor notes leaked " + secret);
            }
        }
    }

    @Test
    void personaAuditFixesCoverStoryIntroVoiceFallbackSceneExpressionsAndBoundaryDedup() throws Exception {
        com.google.gson.Gson gson = new com.google.gson.Gson();
        Method sampleVoice = com.minesystem.client.ui.AisysPersonaUi.class.getDeclaredMethod("sampleVoice", Persona.class);
        sampleVoice.setAccessible(true);

        for (String id : List.of("demon", "observer")) {
            try (var in = PromptArchitectureOptimizationTest.class.getResourceAsStream(
                    "/assets/minesystem/personas/" + id + "/persona.json")) {
                assertNotNull(in, id);
                Persona persona = gson.fromJson(new String(in.readAllBytes(), StandardCharsets.UTF_8), Persona.class);
                assertFalse(persona.backstory.intro == null || persona.backstory.intro.isBlank(),
                        id + " must provide a player-facing backstory.intro");
                String voice = (String) sampleVoice.invoke(null, persona);
                assertFalse(voice.isBlank(), id + " persona UI must fall back to speechScenes when speechExamples is empty");
                assertFalse(voice.contains("[e:"), id + " persona UI voice sample must strip expression tags");

                String prompt = PromptBuilder.build(persona, new Affinity(), null);
                assertTrue(prompt.contains("｜表情："), id + " speechScenes must preserve expression hints in prompt");
                assertFalse(prompt.contains("[e:"), id + " prompt must never emit inline [e:...] syntax");
                assertFalse(prompt.contains("# 生前经历与记忆边界"),
                        id + " must not duplicate generic memoryBoundary when actorNotes and guard are present");
                assertTrue(prompt.contains("提示中「你」指本人格、「用户」指玩家"),
                        "shared pronoun rule belongs once under system role");
            }
        }

        // External personas without actorNotes or custom guard still receive the shared memoryBoundary safety net.
        Persona minimal = new Persona();
        minimal.id = "custom";
        minimal.name = "自定义";
        String minimalPrompt = PromptBuilder.build(minimal, new Affinity(), null);
        assertTrue(minimalPrompt.contains("# 生前经历与记忆边界"), minimalPrompt);
    }
}
