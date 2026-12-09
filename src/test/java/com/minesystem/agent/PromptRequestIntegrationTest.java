package com.minesystem.agent;

import com.minesystem.chat.ChatStore;
import com.minesystem.config.PromptSettings;
import com.minesystem.llm.LlmClient;
import com.minesystem.llm.ProviderSpec;
import com.minesystem.persona.Persona;
import com.minesystem.persona.PersonaValidator;
import com.minesystem.affinity.Affinity;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.*;

class PromptRequestIntegrationTest {
    private static AgentLoop loop(ChatStore store, LlmClient client) {
        return new AgentLoop(store, new ToolRegistry(), client) {
            @Override protected JsonObject routeMessage() { return ChatStore.situationMsg("synthetic-route"); }
        };
    }

    @SuppressWarnings("unchecked")
    private static List<JsonObject> assemble(AgentLoop loop, ProviderSpec spec, String instruction,
                                              JsonObject extra) throws Exception {
        Method method = AgentLoop.class.getDeclaredMethod("assembledContext", ProviderSpec.class,
                String.class, JsonObject.class, String.class);
        method.setAccessible(true);
        return (List<JsonObject>) method.invoke(loop, spec, instruction, extra, "synthetic-system");
    }

    private static String text(JsonObject m) {
        return m.has("content") && !m.get("content").isJsonNull() ? m.get("content").getAsString() : "";
    }
    private static int at(List<JsonObject> messages, String needle) {
        for (int i = 0; i < messages.size(); i++) if (text(messages.get(i)).contains(needle)) return i;
        return -1;
    }
    private static ChatStore history() {
        ChatStore store = ChatStore.memoryOnly();
        store.add(LlmClient.userMsg("earlier"));
        store.add(LlmClient.assistantMsg("[e:idle] First, reply."));
        store.add(LlmClient.userMsg("earlier-two"));
        store.add(LlmClient.assistantMsg("[e:idle] Second, reply."));
        store.add(ChatStore.situationMsg("current-situation"));
        JsonObject player = LlmClient.userMsg("current-player");
        player.addProperty("_reference_text", "private-display");
        player.addProperty("_synthetic", "private-metadata");
        store.add(player);
        return store;
    }

    @Test void productionLayoutKeepsRouteBeforeTheTurnAndEphemeraOutOfHistory() throws Exception {
        ChatStore store = history(); String before = store.history().toString();
        AgentLoop loop = loop(store, new LlmClient());
        try {
            List<JsonObject> sent = assemble(loop, ProviderSpec.defaults("custom"), "one-off", null);
            assertEquals(-1, at(sent, "current-situation"),
                    "a situation stored by an earlier version is no longer sent; the turn's own travels with the request");
            assertEquals(at(sent, "current-player") - 1, at(sent, "synthetic-route"));
            JsonObject preTurn = sent.get(at(sent, "synthetic-route"));
            assertTrue(text(preTurn).startsWith(RequestLayout.ROUTE_LABEL));
            assertEquals("user", preTurn.get("role").getAsString());
            assertTrue(text(preTurn).contains("First"), "replyVariety folds into pre-turn context");
            assertTrue(text(preTurn).contains("Second"), "replyVariety folds into pre-turn context");
            assertTrue(at(sent, "one-off") > at(sent, "current-player"));
            assertTrue(sent.stream().flatMap(m -> m.keySet().stream()).noneMatch(k -> k.startsWith("_")));
            assertEquals(before, store.history().toString());
            List<JsonObject> proactive = assemble(loop, ProviderSpec.defaults("custom"), "one-off",
                    LlmClient.userMsg("request-only-player"));
            assertEquals(at(proactive, "request-only-player") - 1, at(proactive, "synthetic-route"));
            assertEquals(before, store.history().toString());
        } finally { loop.shutdown(); }
    }

    @Test void privatePlanningKeepsRouteLastAndHasNoVarietyNote() throws Exception {
        ChatStore store = history(); AgentLoop loop = loop(store, new LlmClient());
        Field field = AgentLoop.class.getDeclaredField("packPlanningBinding"); field.setAccessible(true);
        @SuppressWarnings("unchecked") ThreadLocal<BooleanSupplier> local = (ThreadLocal<BooleanSupplier>) field.get(loop);
        try {
            local.set(() -> true);
            List<JsonObject> sent = assemble(loop, ProviderSpec.defaults("custom"), "one-off", null);
            assertEquals("synthetic-route", text(sent.get(sent.size() - 1)));
            assertFalse(sent.toString().contains("最近几次回复的开头"));
        } finally { local.remove(); loop.shutdown(); }
    }

    @Test void requestOnlyVarietyAndInstructionAreIncludedInTheCompactionBudget() throws Exception {
        PromptSettings settings = PromptSettings.current(); String original = settings.replyVariety;
        try {
            settings.replyVariety = "synthetic-variety-".repeat(600) + "{openings}";
            for (boolean variety : List.of(true, false)) {
                if (!variety) settings.replyVariety = "";
                ChatStore store = history(); String before = store.history().toString();
                AtomicInteger summaries = new AtomicInteger();
                AgentLoop loop = loop(store, new LlmClient() {
                    @Override public ChatResult chat(ProviderSpec spec, List<JsonObject> messages,
                            List<JsonObject> tools, StreamCallback stream) {
                        summaries.incrementAndGet();
                        assertFalse(messages.toString().contains("synthetic-variety-"));
                        return new ChatResult("synthetic-summary", List.of());
                    }
                });
                try {
                    ProviderSpec spec = new ProviderSpec("custom", "", "", "", .7, 4096, "", "openai", "default", 1536);
                    List<JsonObject> sent = assemble(loop, spec, variety ? "" : "one-off-".repeat(600), null);
                    assertEquals(1, summaries.get(), "the request-only tail must count toward the input budget");
                    assertTrue(sent.toString().contains("synthetic-summary"));
                    assertEquals(before, store.history().toString());
                } finally { loop.shutdown(); }
            }
        } finally { settings.replyVariety = original; }
    }

    @Test void actorNoteTitlesCannotLeakTrueNames() {
        Persona persona = new Persona(); persona.actorKnowsBackstory = true;
        persona.realName = "Elinor Ashwell"; persona.realNameKana = "埃莉诺·阿什韦尔";
        Persona.Chapter chapter = new Persona.Chapter(); chapter.id = "name";
        chapter.title = "Elinor Ashwell／埃莉诺"; chapter.text = "synthetic-life";
        persona.backstory.chapters = List.of(chapter);
        String prompt = PromptBuilder.build(persona, new Affinity(), null);
        assertFalse(prompt.contains("Elinor"), prompt);
        assertFalse(prompt.contains("埃莉诺"), prompt);
        persona.realName = "A B"; persona.realNameKana = "";
        assertEquals("（真名）／（真名）／（真名）", PromptBuilder.redactName(persona, "A B／A／B"));
    }

    @Test void laterExpressionTagsAreValidatedAfterADeclaredTag() {
        JsonObject raw = JsonParser.parseString("""
                {"schemaVersion":1,"id":"test","expressions":{"idle":"idle"},
                 "speechScenes":[{"line":"[e:idle] ok [e:missing] not declared"}]}
                """).getAsJsonObject();
        assertFalse(PersonaValidator.validate(raw, "synthetic").isValid());
    }

    @Test void openingClipsCodePointsInsteadOfSplittingSurrogatePairs() {
        String opening = RequestLayout.opening("1234567😀tail");
        assertEquals("1234567😀", opening);
        assertEquals(8, opening.codePointCount(0, opening.length()));
    }

    @Test void existingPromptFileKeepsCustomLengthAndBlankVarietyWhenBackfilling(@TempDir Path temp) throws Exception {
        Path file = temp.resolve("minesystem/prompts.json"); Files.createDirectories(file.getParent());
        String json = "{\"replyLength\":\"custom-length\",\"replyVariety\":\"\"}"; Files.writeString(file, json);
        Field active = PromptSettings.class.getDeclaredField("active"); active.setAccessible(true);
        Object previous = active.get(null);
        try {
            PromptSettings settings = PromptSettings.load(temp.toFile());
            assertEquals("custom-length", settings.replyLength);
            assertEquals("", settings.replyVariety);
            assertFalse(settings.actorFrame.isBlank());
            String persisted = Files.readString(file);
            JsonObject saved = JsonParser.parseString(persisted).getAsJsonObject();
            assertEquals("custom-length", saved.get("replyLength").getAsString());
            assertEquals("", saved.get("replyVariety").getAsString());
            assertEquals(settings.actorFrame, saved.get("actorFrame").getAsString());
            assertEquals(settings.proactivePlayerDeath, saved.get("proactivePlayerDeath").getAsString());
            assertEquals(settings.proactiveGoalInvitation, saved.get("proactiveGoalInvitation").getAsString());
            PromptSettings.load(temp.toFile());
            assertEquals(persisted, Files.readString(file));
        } finally { active.set(null, previous); }
    }
    @Test void routeAndVarietyNeverSplitAToolCallFromItsResult() throws Exception {
        ChatStore store = history();
        store.add(LlmClient.assistantMsgWithTools("", List.of(new LlmClient.ToolCall("pair-id", "synthetic-read", "{}"))));
        store.add(LlmClient.toolMsg("pair-id", "paired-result"));
        String before = store.history().toString();
        AgentLoop loop = loop(store, new LlmClient());
        try {
            List<JsonObject> sent = assemble(loop, ProviderSpec.defaults("custom"), "one-off", null);
            int result = at(sent, "paired-result");
            assertTrue(result > 0);
            assertEquals("pair-id", sent.get(result - 1).getAsJsonArray("tool_calls").get(0)
                    .getAsJsonObject().get("id").getAsString());
            assertEquals("pair-id", sent.get(result).get("tool_call_id").getAsString());
            assertTrue(at(sent, "synthetic-route") < result - 1);
            assertEquals(before, store.history().toString());
        } finally { loop.shutdown(); }
    }
}
