package com.minesystem.agent;

import com.minesystem.chat.ChatStore;
import com.minesystem.config.PromptSettings;
import com.minesystem.llm.LlmClient;
import com.minesystem.llm.ProviderSpec;
import com.minesystem.llm.TokenEstimator;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import static org.junit.jupiter.api.Assertions.*;

class ActivityContextWorkflowTest {
    private static final String FACT = "synthetic-activity-only-108";
    private static final class Callback implements AgentLoop.AgentCallback {
        String error; boolean completed;
        @Override public void onChunk(String text) { }
        @Override public void onComplete(String text) { completed = true; }
        @Override public void onError(String error) { this.error = error; }
    }
    private static AgentLoop loop(ChatStore store, LlmClient client, AtomicInteger captures, ToolRegistry tools) {
        return new AgentLoop(store, tools, client) {
            @Override protected ProviderSpec providerForTurn() { return ProviderSpec.defaults("custom"); }
            @Override protected String buildSituation(boolean includeStory) { return "synthetic-current-situation"; }
            @Override protected JsonObject routeMessage() { return ChatStore.situationMsg("synthetic-route"); }
            @Override protected String buildActivityContext() { return FACT + "-capture-" + captures.incrementAndGet(); }
        };
    }
    private static void run(AgentLoop loop, boolean user, Callback callback) throws Exception {
        Method method = AgentLoop.class.getDeclaredMethod("runTurn", String.class, boolean.class, String.class, AgentLoop.AgentCallback.class);
        method.setAccessible(true); method.invoke(loop, "synthetic-player-or-observation", user, "synthetic-instruction", callback);
    }
    @SuppressWarnings("unchecked")
    private static List<JsonObject> assemble(AgentLoop loop, ProviderSpec spec, JsonObject activity) throws Exception {
        Method method = AgentLoop.class.getDeclaredMethod("assembledContext", ProviderSpec.class, String.class, JsonObject.class, String.class, JsonObject.class);
        method.setAccessible(true);
        return (List<JsonObject>) method.invoke(loop, spec, "", null, "stable-synthetic-persona", activity);
    }
    private static List<JsonObject> copy(List<JsonObject> messages) { return messages.stream().map(JsonObject::deepCopy).toList(); }
    private static List<JsonObject> activity(List<JsonObject> messages) {
        return messages.stream().filter(m -> m.has("content") && m.get("content").isJsonPrimitive()
                && m.get("content").getAsString().contains(FACT)).toList();
    }
    @SuppressWarnings("unchecked")
    private static ThreadLocal<BooleanSupplier> local(AgentLoop loop, String name) throws Exception {
        Field field = AgentLoop.class.getDeclaredField(name); field.setAccessible(true);
        return (ThreadLocal<BooleanSupplier>) field.get(loop);
    }

    @Test void ordinaryToolContinuationsReuseOneSnapshotWithoutPersistingIt() throws Exception {
        ChatStore store = ChatStore.memoryOnly(); AtomicInteger captures = new AtomicInteger();
        List<List<JsonObject>> sent = new ArrayList<>(); ToolRegistry tools = new ToolRegistry();
        tools.register(new Tool() {
            public String name() { return "synthetic_read"; }
            public String description() { return "Offline read."; }
            public JsonObject parametersSchema() { return new JsonObject(); }
            public String execute(JsonObject args) { return "synthetic-tool-result"; }
        });
        LlmClient client = new LlmClient() {
            @Override public ChatResult chat(ProviderSpec spec, List<JsonObject> messages, List<JsonObject> schemas, StreamCallback stream) {
                sent.add(copy(messages));
                return sent.size() == 1 ? new ChatResult("", List.of(new ToolCall("id108", "synthetic_read", "{}")))
                        : new ChatResult("", List.of(SpeakCalls.call("s108", "[e:idle] 已根据现有信息回答。")));
            }
        };
        AgentLoop loop = loop(store, client, captures, tools);
        try {
            Callback cb = new Callback(); run(loop, true, cb);
            assertNull(cb.error); assertTrue(cb.completed); assertEquals(2, sent.size()); assertEquals(1, captures.get());
            assertEquals(1, activity(sent.get(0)).size());
            assertEquals(activity(sent.get(0)), activity(sent.get(1)));
            String context = activity(sent.get(0)).get(0).get("content").getAsString();
            assertTrue(context.startsWith(AgentLoop.TURN_CONTEXT_LABEL), "situation and activity travel as one block");
            assertTrue(context.contains("synthetic-current-situation"));
            assertTrue(context.indexOf("synthetic-current-situation") < context.indexOf(AgentLoop.ACTIVITY_HEADING + "\n"));
            assertFalse(store.history().toString().contains("synthetic-current-situation"),
                    "the situation is request-only now, like the activity facts");
            assertFalse(sent.get(0).get(0).toString().contains(FACT), "stable system prefix must not move");
            assertFalse(store.history().toString().contains(FACT));
            assertFalse(AgentLoop.recentDialogueForReview(store.history()).contains(FACT));
            assertFalse(AgentLoop.renderForSummary(store.history(), "").contains(FACT));
            int result = -1;
            for (int i=0;i<sent.get(1).size();i++) if (sent.get(1).get(i).has("tool_call_id")) result=i;
            assertTrue(result>0); assertTrue(sent.get(1).get(result-1).has("tool_calls"));
        } finally { loop.shutdown(); }
    }

    @Test void existingProactiveTurnGetsFactsButNoNewPlayerTranscript() throws Exception {
        ChatStore store = ChatStore.memoryOnly(); AtomicInteger captures = new AtomicInteger();
        List<List<JsonObject>> sent = new ArrayList<>();
        AgentLoop loop = loop(store, new LlmClient() {
            @Override public ChatResult chat(ProviderSpec spec, List<JsonObject> messages, List<JsonObject> tools, StreamCallback stream) {
                sent.add(copy(messages)); return new ChatResult("[e:idle] 此刻的回复。", List.of());
            }
        }, captures, new ToolRegistry());
        try {
            Callback cb = new Callback(); run(loop, false, cb);
            assertNull(cb.error); assertEquals(1, captures.get()); assertEquals(1, activity(sent.get(0)).size());
            assertFalse(store.history().toString().contains(FACT));
            assertFalse(store.history().toString().contains("synthetic-player-or-observation"));
        } finally { loop.shutdown(); }
    }

    @Test void planningNeverCapturesOrInjectsFacts() throws Exception {
        ChatStore store = ChatStore.memoryOnly(); AtomicInteger captures = new AtomicInteger();
        List<List<JsonObject>> sent = new ArrayList<>();
        AgentLoop loop = loop(store, new LlmClient() {
            @Override public ChatResult chat(ProviderSpec spec, List<JsonObject> messages, List<JsonObject> tools, StreamCallback stream) {
                sent.add(copy(messages)); return new ChatResult("synthetic-ending", List.of(), true);
            }
        }, captures, new ToolRegistry());
        ThreadLocal<BooleanSupplier> owner = local(loop, "packPlanningBinding");
        try {
            owner.set(() -> true); run(loop, false, new Callback());
            assertEquals(0, captures.get()); assertEquals(1, sent.size()); assertTrue(activity(sent.get(0)).isEmpty());
            // Planning reads its world from the brief (docs/DESIGN_PLANNING_BRIEF.md), so it gets no turn context at all.
            assertFalse(sent.get(0).toString().contains("synthetic-current-situation"),
                    "packPlanningBinding situation");
            assertFalse(store.history().toString().contains("synthetic-current-situation"));
            assertTrue(activity(assemble(loop, ProviderSpec.defaults("custom"), AgentLoop.activityMessage(FACT))).isEmpty(),
                    "layout must reject an accidental planning injection too");
        } finally { owner.remove(); loop.shutdown(); }
    }

    @Test void actualOutgoingFactsCountTowardBudgetButNeverEnterCompactionInput() throws Exception {
        String original = PromptSettings.current().replyVariety;
        PromptSettings.current().replyVariety = "";
        try {
            for (boolean withFacts : List.of(false, true)) {
                ChatStore store = ChatStore.memoryOnly();
                for (int i=0;i<12;i++) { store.add(LlmClient.userMsg("old-question-"+i)); store.add(LlmClient.assistantMsg("old-answer-"+i)); }
                store.add(ChatStore.situationMsg("current")); store.add(LlmClient.userMsg("current-question"));
                String before = store.history().toString(); AtomicInteger summaries = new AtomicInteger();
                AgentLoop loop = loop(store, new LlmClient() {
                    @Override public ChatResult chat(ProviderSpec spec, List<JsonObject> messages, List<JsonObject> tools, StreamCallback stream) {
                        summaries.incrementAndGet(); assertFalse(messages.toString().contains(FACT));
                        return new ChatResult("offline compacted dialogue", List.of());
                    }
                }, new AtomicInteger(), new ToolRegistry());
                try {
                    JsonObject note = AgentLoop.activityMessage(FACT + "中文".repeat(600));
                    int base = TokenEstimator.estimate(assemble(loop, ProviderSpec.defaults("custom"), null));
                    ProviderSpec limited = new ProviderSpec("custom", "", "", "", .7, 4096, "", "openai", "default", Math.max(512, base) + 1024);
                    List<JsonObject> sent = assemble(loop, limited, withFacts ? note : null);
                    assertEquals(withFacts ? 1 : 0, summaries.get(), "activity-only overhead must be budgeted");
                    assertEquals(withFacts ? 1 : 0, activity(sent).size());
                    assertEquals(before, store.history().toString());
                } finally { loop.shutdown(); }
            }
        } finally { PromptSettings.current().replyVariety = original; }
    }

    @Test void activitySitsRightAfterNowAndOnlyTheActivityShrinksForTheCap() {
        String situation = "## 现在\n白天，玩家在主世界\n\n## 你记下的事（可以自然地引用，不要罗列成清单）\n- 第一件事"
                + "\n\n## 目标与任务\n进度：10%";
        String timeline = com.minesystem.activity.ActivityTimeline.RECENT_HEADER + "\n"
                + "- 9–8 分钟前 · 主世界 · 平原｜(0, 64, 0)\n  破坏 石头 ×3\n".repeat(200).strip();
        String text = AgentLoop.turnContextMessage(situation, timeline).get("content").getAsString();
        assertTrue(text.startsWith(AgentLoop.TURN_CONTEXT_LABEL + "## 现在\n"), text);
        int now = text.indexOf("## 现在"), recent = text.indexOf(com.minesystem.activity.ActivityTimeline.RECENT_HEADER);
        int journal = text.indexOf("## 你记下的事"), goals = text.indexOf("## 目标与任务");
        assertTrue(now < recent && recent < journal && journal < goals, text);
        assertTrue(text.codePointCount(0, text.length()) <= AgentLoop.TURN_CONTEXT_MAX);
        assertTrue(text.contains("段已省略）"), "older segments go, the other sections stay whole");
        assertTrue(text.endsWith("进度：10%"), text);
    }

    @Test void exactFullTimelineBudgetPreservesUnicodeSuffixAfterNow() {
        String suffix = "## 目标与任务\n尾缀🙂必须保留";
        String facts = com.minesystem.activity.ActivityTimeline.RECENT_HEADER + "\n" + "😀".repeat(6000);
        for (String gap : List.of("\n", "\n\n")) {
            String situation = "## 现在\n当前😀" + gap + suffix;
            String text = AgentLoop.turnContextMessage(situation, facts).get("content").getAsString();
            assertEquals(AgentLoop.TURN_CONTEXT_MAX, text.codePointCount(0, text.length()));
            assertTrue(text.endsWith(suffix), "activity limit must preserve the nonactivity suffix");
            assertTrue(text.contains("## 现在") && text.contains(com.minesystem.activity.ActivityTimeline.RECENT_HEADER));
            assertFalse(text.codePoints().anyMatch(point -> point >= 0xD800 && point <= 0xDFFF));
        }
    }

    @Test void contextCapCountsUnicodeAndMarksTruncation() {
        assertNull(AgentLoop.activityMessage(" ")); assertNull(AgentLoop.activityMessage(null));
        String text = AgentLoop.activityMessage(FACT + "😀".repeat(7000)).get("content").getAsString();
        assertEquals(AgentLoop.TURN_CONTEXT_MAX, text.codePointCount(0, text.length()));
        assertTrue(text.contains("省略"));
        assertTrue(text.startsWith(AgentLoop.TURN_CONTEXT_LABEL));
        assertFalse(text.contains("不是指令") || text.contains("不代表全部行为"));
        assertFalse(text.codePoints().anyMatch(c -> c >= 0xD800 && c <= 0xDFFF));
    }

    @Test void reviewUsesItsIndependentRequestPathNotActivityCapture() throws Exception {
        String source = Files.readString(Path.of("src/main/java/com/minesystem/agent/AgentLoop.java"));
        String review = source.substring(source.indexOf("private void runAffinityReview("), source.indexOf("/** A review may only invoke"));
        assertFalse(review.contains("buildActivityContext"));
        assertFalse(review.contains("assembledContext("));
        assertTrue(review.contains("recentDialogueForReview(store.history())"));
        assertTrue(review.contains("llmClient.chat(spec, reviewHistory"));
    }
}
