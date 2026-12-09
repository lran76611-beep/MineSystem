package com.minesystem.agent;

import com.minesystem.affinity.Affinity;
import com.minesystem.chat.ChatStore;
import com.minesystem.llm.LlmClient;
import com.minesystem.llm.ProviderSpec;
import com.minesystem.persona.Persona;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/** Verifies dual-track SkillStore seeding, hot-reload, load_skill tool, and proactive 1-round observation. */
class SkillSystemTest {

    @AfterEach
    void restoreBuiltins() {
        SkillStore.resetToBuiltins();
    }

    @Test
    void seedsBuiltInSkillsPreservesEditsAndHotReloadsCustomMarkdown(@TempDir Path configDir) throws Exception {
        int seeded = SkillStore.load(configDir.toFile());
        assertEquals(4, seeded, "four built-in markdown skills should seed on first load");
        Path skillsDir = configDir.resolve("minesystem/skills");
        for (String id : List.of("crafting_lookup", "mod_concept_lookup", "goal_and_quest_ops", "proactive_chat")) {
            assertTrue(Files.isRegularFile(skillsDir.resolve(id + ".md")), id + ".md must exist");
        }

        // User edit is never overwritten on re-load
        Path crafting = skillsDir.resolve("crafting_lookup.md");
        String customCrafting = """
                ---
                id: crafting_lookup
                summary: 自定义合成指南
                trigger: 查配方时用
                mode: on_demand
                ---
                我的自定义合成查证步骤。
                """;
        Files.writeString(crafting, customCrafting, StandardCharsets.UTF_8);
        assertEquals(0, SkillStore.load(configDir.toFile()), "existing files must never be overwritten");
        assertEquals("我的自定义合成查证步骤。", SkillStore.get("crafting_lookup").body());

        // Custom plain Markdown file (without frontmatter) is automatically picked up
        Path customPlain = skillsDir.resolve("redstone_tips.md");
        Files.writeString(customPlain, "# 红石排查\n先看红石信号强度与充能方块。", StandardCharsets.UTF_8);
        SkillStore.reloadNow();
        SkillStore.Skill added = SkillStore.get("redstone_tips");
        assertNotNull(added, "custom .md skill must load");
        assertEquals("红石排查", added.summary());
        assertTrue(added.body().contains("先看红石信号强度"));
        assertTrue(SkillStore.onDemandIds().contains("redstone_tips"));
    }

    @Test
    void catalogIncludesOnDemandSkillsExcludesProactiveSceneAndReviewOmitsCatalog(@TempDir Path configDir) throws Exception {
        SkillStore.load(configDir.toFile());
        // Disable one skill to confirm mode: disabled removes it from catalog and lookup
        Files.writeString(configDir.resolve("minesystem/skills/goal_and_quest_ops.md"), """
                ---
                id: goal_and_quest_ops
                summary: 已停用
                trigger: 停用
                mode: disabled
                ---
                hidden
                """, StandardCharsets.UTF_8);
        SkillStore.reloadNow();

        Persona persona = new Persona();
        persona.id = "observer";
        persona.name = "观测者";
        persona.identity = "你是观测者。";

        String fullPrompt = PromptBuilder.build(persona, new Affinity(), null);
        assertTrue(fullPrompt.contains("# 按需行动指南（load_skill）"), fullPrompt);
        assertTrue(fullPrompt.contains("crafting_lookup"), fullPrompt);
        assertTrue(fullPrompt.contains("mod_concept_lookup"), fullPrompt);
        assertFalse(fullPrompt.contains("goal_and_quest_ops"), "disabled skill must stay out of catalog");
        assertFalse(fullPrompt.contains("proactive_chat"), "scene_proactive skill must stay out of main catalog");
        assertNull(SkillStore.get("goal_and_quest_ops"));

        String reviewPrompt = PromptBuilder.buildForAffinityReview(persona, new Affinity());
        assertFalse(reviewPrompt.contains("load_skill"), "daily affinity review must stay lean");
    }

    @Test
    void skillToolDeclaresEnumReturnsBodyAndFormatsTranscriptLabel() {
        SkillTool tool = new SkillTool();
        assertEquals("load_skill", tool.name());
        JsonArray enumValues = tool.parametersSchema()
                .getAsJsonObject("properties")
                .getAsJsonObject("name")
                .getAsJsonArray("enum");
        List<String> names = new ArrayList<>();
        enumValues.forEach(e -> names.add(e.getAsString()));
        assertEquals(List.of("crafting_lookup", "mod_concept_lookup", "goal_and_quest_ops"), names);

        JsonObject args = new JsonObject();
        args.addProperty("name", "mod_concept_lookup");
        String result = tool.execute(args);
        assertTrue(result.contains("mcmod_query") && result.contains("page=<id>"), result);
        assertTrue(result.contains("find_recipes") && result.contains("item_info"), result);

        JsonObject missing = new JsonObject();
        missing.addProperty("name", "nonexistent");
        assertTrue(tool.execute(missing).startsWith("Error:"));

        assertEquals("翻阅指南：合成与加工路线查证",
                AgentLoop.toolLabel("load_skill", "{\"name\":\"crafting_lookup\"}"));
    }

    @Test
    void ordinaryProactiveInjectsProactiveSkillAllowsOneReadOnlyObserveRoundAndKeepsItEphemeral() throws Exception {
        ChatStore store = ChatStore.memoryOnly();
        ToolRegistry registry = new ToolRegistry();
        AtomicInteger itemInfoCalls = new AtomicInteger();
        registry.register(stubTool("item_info", () -> {
            itemInfoCalls.incrementAndGet();
            return "机械手（create:deployer）：可模拟玩家右键。";
        }));

        List<List<JsonObject>> wireRequests = new ArrayList<>();
        AtomicInteger rounds = new AtomicInteger();
        AgentLoop loop = new AgentLoop(store, registry, new LlmClient() {
            @Override
            public ChatResult chat(ProviderSpec spec, List<JsonObject> messages, List<JsonObject> tools,
                                   StreamCallback stream) {
                wireRequests.add(messages.stream().map(JsonObject::deepCopy).toList());
                int r = rounds.incrementAndGet();
                if (r == 1) {
                    return new ChatResult("", List.of(
                            new ToolCall("obs-1", "item_info", "{\"slot\":\"mainhand\"}")));
                }
                return new ChatResult("", List.of(
                        new ToolCall("sp-1", SpeakTool.NAME,
                                SpeakCalls.arguments("手里拿着机械手呢，打算搭新产线？", true))));
            }
        }) {
            @Override protected ProviderSpec providerForTurn() { return ProviderSpec.defaults("custom"); }
            @Override protected String buildSituation(boolean story) { return "## 现在\n白天"; }
            @Override protected JsonObject routeMessage() { return null; }
        };

        try {
            Callback cb = new Callback();
            assertTrue(loop.sendProactive("玩家拿着未知物品", "顺口搭一句话", false, cb));
            cb.await();
            assertEquals("complete", cb.status, cb.text);
            assertEquals(2, rounds.get(), "round 1 observes, round 2 speaks");
            assertEquals(1, itemInfoCalls.get());
            assertTrue(cb.text.contains("机械手"), cb.text);

            // Round 1 wire carries the auto-injected proactive_chat skill
            String round1Wire = wireRequests.get(0).toString();
            assertTrue(round1Wire.contains("主动聊天行动指南"), round1Wire);

            // Round 2 wire preserves the exact Round 1 prefix (100% cache hit) and appends ephemeral tool result
            List<JsonObject> r1 = wireRequests.get(0);
            List<JsonObject> r2 = wireRequests.get(1);
            assertEquals(r1.size() + 2, r2.size());
            for (int i = 0; i < r1.size(); i++) {
                assertEquals(r1.get(i).toString(), r2.get(i).toString(),
                        "round 2 must keep round 1 prefix byte-for-byte at index " + i);
            }
            assertEquals("tool", r2.get(r2.size() - 1).get("role").getAsString());
            assertTrue(r2.get(r2.size() - 1).get("content").getAsString().contains("本地观察结果已就绪"));

            // Chat history stores ONLY the spoken reply, never the ephemeral observation tool call/result
            String stored = store.history().toString();
            assertTrue(stored.contains("机械手"), stored);
            assertFalse(stored.contains("\"obs-1\""), "ephemeral proactive observe call must not clutter chat history");
            assertFalse(stored.contains("可模拟玩家右键"), "ephemeral proactive observe result must not persist");
        } finally {
            loop.shutdown();
        }
    }

    @Test
    void proactiveEnforcesMaxOneObserveRoundWhitelistAndStrictFirstMeeting() throws Exception {
        // 1. Second observation round is rejected
        {
            ChatStore store = ChatStore.memoryOnly();
            ToolRegistry registry = new ToolRegistry();
            AtomicInteger calls = new AtomicInteger();
            registry.register(stubTool("item_info", () -> {
                calls.incrementAndGet();
                return "铁锭";
            }));
            AgentLoop loop = new AgentLoop(store, registry, new LlmClient() {
                @Override public ChatResult chat(ProviderSpec s, List<JsonObject> m, List<JsonObject> t, StreamCallback cb) {
                    return new ChatResult("", List.of(new ToolCall("obs-" + calls.get(), "item_info", "{}")));
                }
            }) {
                @Override protected ProviderSpec providerForTurn() { return ProviderSpec.defaults("custom"); }
                @Override protected String buildSituation(boolean story) { return ""; }
                @Override protected JsonObject routeMessage() { return null; }
            };
            try {
                Callback cb = new Callback();
                loop.sendProactive("观察", "说一句", false, cb);
                cb.await();
                assertEquals("error", cb.status);
                assertEquals(1, calls.get(), "at most one proactive observation round may execute");
            } finally { loop.shutdown(); }
        }

        // 2. Network / write tools remain strictly blocked on proactive turns
        {
            ChatStore store = ChatStore.memoryOnly();
            ToolRegistry registry = new ToolRegistry();
            AtomicInteger calls = new AtomicInteger();
            registry.register(stubTool("mcmod_query", () -> {
                calls.incrementAndGet();
                return "wiki";
            }));
            AgentLoop loop = new AgentLoop(store, registry, new LlmClient() {
                @Override public ChatResult chat(ProviderSpec s, List<JsonObject> m, List<JsonObject> t, StreamCallback cb) {
                    return new ChatResult("", List.of(new ToolCall("net-1", "mcmod_query", "{}")));
                }
            }) {
                @Override protected ProviderSpec providerForTurn() { return ProviderSpec.defaults("custom"); }
                @Override protected String buildSituation(boolean story) { return ""; }
                @Override protected JsonObject routeMessage() { return null; }
            };
            try {
                Callback cb = new Callback();
                loop.sendProactive("观察", "说一句", false, cb);
                cb.await();
                assertEquals("error", cb.status);
                assertEquals(0, calls.get(), "network encyclopedia tools must stay blocked in proactive chat");
            } finally { loop.shutdown(); }
        }

        // 3. First meeting rejects even read-only observation tools and does not inject proactive_chat
        {
            ChatStore store = ChatStore.memoryOnly();
            ToolRegistry registry = new ToolRegistry();
            AtomicInteger calls = new AtomicInteger();
            registry.register(stubTool("item_info", () -> {
                calls.incrementAndGet();
                return "铁锭";
            }));
            List<String> firstMeetingWire = new ArrayList<>();
            AgentLoop loop = new AgentLoop(store, registry, new LlmClient() {
                @Override public ChatResult chat(ProviderSpec s, List<JsonObject> m, List<JsonObject> t, StreamCallback cb) {
                    firstMeetingWire.add(m.toString());
                    return new ChatResult("", List.of(new ToolCall("fm-1", "item_info", "{}")));
                }
            }) {
                @Override protected ProviderSpec providerForTurn() { return ProviderSpec.defaults("custom"); }
                @Override protected String buildSituation(boolean story) { return ""; }
                @Override protected JsonObject routeMessage() { return null; }
            };
            try {
                Callback cb = new Callback();
                loop.sendProactive("第一次见面", "自我介绍", true, cb);
                cb.await();
                assertEquals("error", cb.status);
                assertEquals(0, calls.get(), "firstMeeting must never execute non-speak tools");
                assertFalse(firstMeetingWire.isEmpty());
                assertFalse(firstMeetingWire.get(0).contains("主动聊天行动指南"),
                        "firstMeeting must not inject ordinary proactive_chat guide");
            } finally { loop.shutdown(); }
        }
    }

    private static Tool stubTool(String name, java.util.function.Supplier<String> body) {
        return new Tool() {
            @Override public String name() { return name; }
            @Override public String description() { return "test stub"; }
            @Override public JsonObject parametersSchema() { return new JsonObject(); }
            @Override public String execute(JsonObject args) { return body.get(); }
        };
    }

    private static final class Callback implements AgentLoop.AgentCallback {
        final CountDownLatch done = new CountDownLatch(1);
        volatile String status = "";
        volatile String text = "";

        @Override public void onChunk(String delta) { }
        @Override public void onComplete(String fullText) { status = "complete"; text = fullText; done.countDown(); }
        @Override public void onError(String error) { status = "error"; text = error; done.countDown(); }
        @Override public void onCancelled(String partial) { status = "cancelled"; text = partial; done.countDown(); }
        @Override public void onTruncated(String partial) { status = "truncated"; text = partial; done.countDown(); }

        void await() throws Exception {
            assertTrue(done.await(10, TimeUnit.SECONDS), "callback timed out");
        }
    }
}
