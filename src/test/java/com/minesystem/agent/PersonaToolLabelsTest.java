package com.minesystem.agent;

import com.minesystem.affinity.Affinity;
import com.minesystem.chat.ChatStore;
import com.minesystem.llm.LlmClient;
import com.minesystem.llm.ProviderSpec;
import com.minesystem.persona.Persona;
import com.minesystem.persona.PersonaValidator;
import com.minesystem.state.CompanionState;
import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/** Verifies persona-authored player-facing tool labels, placeholders, validation, and zero prompt leakage. */
class PersonaToolLabelsTest {

    @Test
    void customTemplatesSupportAppendPlaceholderActionOverrideAndDefaultFallback() {
        Persona custom = new Persona();
        custom.id = "custom";
        custom.name = "自定义";
        custom.toolLabels.put("find_recipes", "翻翻配方账本");
        custom.toolLabels.put("item_info", "打量{subject}的来历");
        custom.toolLabels.put("mcmod_query", "翻查典籍：{subject}");
        custom.toolLabels.put("pack_route", "查看路线");
        custom.toolLabels.put("pack_route.begin", "开启全包路线整理");
        custom.toolLabels.put("load_skill", "盘算门道");

        // Plain template appends "：<subject>" when subject exists, omits colon when absent
        assertEquals("翻翻配方账本：水车",
                AgentLoop.toolLabel("find_recipes", "{\"output\":\"create:water_wheel\"}",
                        id -> "create:water_wheel".equals(id) ? "水车" : id, custom));
        assertEquals("翻翻配方账本", AgentLoop.toolLabel("find_recipes", "{}", custom));

        // Explicit {subject} placeholder interpolates inline and strips connector when empty
        assertEquals("打量铁锭的来历", AgentLoop.toolLabel("item_info", "{\"item\":\"铁锭\"}", custom));
        assertEquals("翻查典籍：机械动力", AgentLoop.toolLabel("mcmod_query", "{\"mod\":\"机械动力\"}", custom));
        assertEquals("翻查典籍", AgentLoop.toolLabel("mcmod_query", "{\"page\":42}", custom));

        // Action-specific override wins over generic tool key; chapter becomes subject on read
        assertEquals("开启全包路线整理", AgentLoop.toolLabel("pack_route", "{\"action\":\"begin\"}", custom));
        assertEquals("查看路线：第一章", AgentLoop.toolLabel("pack_route", "{\"action\":\"read\",\"chapter\":\"第一章\"}", custom));

        // Skill summary resolves as subject for load_skill
        assertEquals("盘算门道：合成与加工路线查证",
                AgentLoop.toolLabel("load_skill", "{\"name\":\"crafting_lookup\"}", custom));

        // Unlisted tools fall back to neutral built-in labels
        assertEquals("看背包", AgentLoop.toolLabel("list_inventory", "{}", custom));
        assertEquals("查配方：铁锭", AgentLoop.toolLabel("find_recipes", "{\"output\":\"铁锭\"}", (Persona) null));
    }

    @Test
    void shippedPersonasProvideDistinctToolLabelsWithoutEnteringSystemPrompt() throws Exception {
        Gson gson = new Gson();
        Persona demon = loadBundled("demon", gson);
        Persona observer = loadBundled("observer", gson);

        assertEquals("翻翻配方账本：安山合金",
                AgentLoop.toolLabel("find_recipes", "{\"output\":\"安山合金\"}", demon));
        assertEquals("核对配方记录：安山合金",
                AgentLoop.toolLabel("find_recipes", "{\"output\":\"安山合金\"}", observer));
        assertEquals("盘算一下门道：合成与加工路线查证",
                AgentLoop.toolLabel("load_skill", "{\"name\":\"crafting_lookup\"}", demon));
        assertEquals("对照查证步骤：合成与加工路线查证",
                AgentLoop.toolLabel("load_skill", "{\"name\":\"crafting_lookup\"}", observer));
        assertEquals("瞄一眼你眼下的状况", AgentLoop.toolLabel("player_status", "{}", demon));
        assertEquals("观察眼下的处境", AgentLoop.toolLabel("player_status", "{}", observer));

        // Tool labels are strictly player-side presentation and must cost zero prompt tokens
        String demonPrompt = PromptBuilder.build(demon, new Affinity(), null);
        String observerPrompt = PromptBuilder.build(observer, new Affinity(), null);
        assertFalse(demonPrompt.contains("翻翻配方账本"), "toolLabels must not enter system prompt");
        assertFalse(observerPrompt.contains("核对配方记录"), "toolLabels must not enter system prompt");
    }

    @Test
    void liveChatToolRunRecordsPersonaLabelInCurrentToolAndTranscript(@TempDir Path dir) throws Exception {
        CompanionState state = CompanionState.load(dir.resolve("slot").toFile());
        state.setPersonaId("demon");
        Persona demon = loadBundled("demon", new Gson());

        ChatStore store = ChatStore.memoryOnly();
        ToolRegistry registry = new ToolRegistry();
        AtomicReference<String> seenLiveLabel = new AtomicReference<>();
        AtomicReference<AgentLoop> loopRef = new AtomicReference<>();
        registry.register(new Tool() {
            @Override public String name() { return "find_recipes"; }
            @Override public String description() { return "stub"; }
            @Override public JsonObject parametersSchema() { return new JsonObject(); }
            @Override public String execute(JsonObject args) {
                AgentLoop active = loopRef.get();
                if (active != null) seenLiveLabel.set(active.currentToolLabel());
                return "合成表：安山岩 + 铁粒 -> 安山合金";
            }
        });

        AtomicInteger round = new AtomicInteger();
        AgentLoop loop = new AgentLoop(store, registry, new LlmClient() {
            @Override public ChatResult chat(ProviderSpec spec, List<JsonObject> messages, List<JsonObject> tools, StreamCallback stream) {
                if (round.incrementAndGet() == 1) {
                    return new ChatResult("", List.of(new ToolCall("c1", "find_recipes", "{\"output\":\"安山合金\"}")));
                }
                return new ChatResult("", List.of(new ToolCall("s1", SpeakTool.NAME,
                        SpeakCalls.arguments("安山岩配铁粒就能做，很简单嘛。", true))));
            }
        }) {
            @Override protected ProviderSpec providerForTurn() { return ProviderSpec.defaults("custom"); }
            @Override protected CompanionState activeCompanionState() { return state; }
            @Override protected Persona activePersona(String id) { return demon; }
            @Override protected String buildSituation(boolean story) { return ""; }
            @Override protected JsonObject routeMessage() { return null; }
        };
        loopRef.set(loop);

        try {
            CountDownLatch done = new CountDownLatch(1);
            loop.sendUserMessage("安山合金怎么做", new AgentLoop.AgentCallback() {
                @Override public void onChunk(String delta) { }
                @Override public void onComplete(String fullText) { done.countDown(); }
                @Override public void onError(String error) { fail(error); done.countDown(); }
            });
            assertTrue(done.await(10, TimeUnit.SECONDS));
            assertEquals("翻翻配方账本：安山合金", seenLiveLabel.get(),
                    "HUD and chat live tool row must show the persona's custom label");
            String storedLabel = store.history().stream()
                    .filter(m -> "tool".equals(m.get("role").getAsString()) && m.has("_label"))
                    .map(m -> m.get("_label").getAsString())
                    .findFirst().orElse("");
            assertEquals("翻翻配方账本：安山合金", storedLabel,
                    "transcript foldout row must persist the persona's custom label");
        } finally {
            loop.shutdown();
        }
    }

    @Test
    void validatorValidatesAndNormalizesToolLabels() {
        JsonObject valid = JsonParser.parseString("""
                {"schemaVersion":1,"id":"x","toolLabels":{"find_recipes":"翻翻配方","pack_route.read":"看路线"}}
                """).getAsJsonObject();
        assertTrue(PersonaValidator.validate(valid, "valid").isValid());

        JsonObject badType = JsonParser.parseString("""
                {"schemaVersion":1,"id":"x","toolLabels":["not-an-object"]}
                """).getAsJsonObject();
        var badTypeResult = PersonaValidator.validate(badType, "badType");
        assertFalse(badTypeResult.isValid());
        assertTrue(badTypeResult.diagnostics().toString().contains("toolLabels must be an object"));

        JsonObject blankValue = JsonParser.parseString("""
                {"schemaVersion":1,"id":"x","toolLabels":{"find_recipes":"  ","item_info":123}}
                """).getAsJsonObject();
        var blankResult = PersonaValidator.validate(blankValue, "blank");
        assertFalse(blankResult.isValid());
        String diag = blankResult.diagnostics().toString();
        assertTrue(diag.contains("toolLabels.find_recipes"), diag);
        assertTrue(diag.contains("toolLabels.item_info"), diag);

        Persona legacy = new Gson().fromJson("{\"id\":\"old\",\"toolLabels\":null}", Persona.class);
        PersonaValidator.normalize(legacy);
        assertNotNull(legacy.toolLabels);
        assertTrue(legacy.toolLabels.isEmpty());
    }

    private static Persona loadBundled(String id, Gson gson) throws Exception {
        try (var in = PersonaToolLabelsTest.class.getResourceAsStream(
                "/assets/minesystem/personas/" + id + "/persona.json")) {
            assertNotNull(in, id);
            return gson.fromJson(new String(in.readAllBytes(), StandardCharsets.UTF_8), Persona.class);
        }
    }
}
