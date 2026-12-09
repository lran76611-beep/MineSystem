package com.minesystem.agent;

import com.minesystem.chat.ChatStore;
import com.minesystem.goals.GoalSet;
import com.minesystem.knowledge.Cards;
import com.minesystem.knowledge.ReceiptText;
import com.minesystem.llm.LlmClient;
import com.minesystem.llm.ProviderSpec;
import com.minesystem.state.CompanionState;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.*;

class PlanningFollowupLifecycleTest {
    private static final String CARD = "完成的卡片";
    private static final class Callback implements AgentLoop.AgentCallback {
        final CountDownLatch done = new CountDownLatch(1);
        final List<String> chunks = new CopyOnWriteArrayList<>();
        volatile String status;
        public void onChunk(String text) { chunks.add(text); }
        public void onComplete(String text) { status = "complete"; done.countDown(); }
        public void onCancelled(String text) { status = "cancelled"; done.countDown(); }
        public void onTruncated(String text) { status = "truncated"; done.countDown(); }
        public void onError(String text) { status = "error: " + text; done.countDown(); }
        void await() throws InterruptedException { assertTrue(done.await(15, TimeUnit.SECONDS)); }
    }

    private static class Fixture extends AgentLoop {
        final List<String> executed = new CopyOnWriteArrayList<>();
        final List<String> notices = new CopyOnWriteArrayList<>();
        final List<Runnable> pendingNotices = new CopyOnWriteArrayList<>();
        boolean deferNotices;
        String route = "synthetic saved route";
        Fixture(ChatStore store, LlmClient client) { super(store, registry(), client); }
        private static ToolRegistry registry() {
            ToolRegistry registry = new ToolRegistry();
            registry.register(new Cards.Make());
            return registry;
        }
        @Override protected ProviderSpec providerForTurn() { return ProviderSpec.defaults("custom"); }
        @Override protected CompanionState planningState() { return null; }
        @Override protected String buildSituation(boolean story) { return "synthetic situation"; }
        @Override protected JsonObject routeMessage() { return null; }
        @Override protected String savedPlanningRoute(CompanionState owner, GoalSet set) { return route; }
        @Override protected String executePackPlanningTool(LlmClient.ToolCall call, JsonObject args) {
            executed.add(call.name());
            return "make_card".equals(call.name())
                    ? ReceiptText.t("minesystem.receipt.card.created", "card-1", CARD, "知识") : "synthetic read";
        }
        @Override protected void planningResultNotice(String text, BooleanSupplier guard) {
            Runnable publish = () -> { if (guard.getAsBoolean()) notices.add(text); };
            if (deferNotices) pendingNotices.add(publish); else publish.run();
        }
    }

    private static void waitFor(CountDownLatch latch) {
        try { assertTrue(latch.await(15, TimeUnit.SECONDS)); }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new AssertionError(e); }
    }
    private static boolean announcement(List<JsonObject> tools) {
        return tools.stream().anyMatch(t -> SpeakTool.NAME.equals(t.getAsJsonObject("function").get("name").getAsString()));
    }
    private static LlmClient.ChatResult makeCard() {
        return new LlmClient.ChatResult("", List.of(new LlmClient.ToolCall("made", "make_card", "{\"title\":\"" + CARD + "\"}")));
    }
    private static LlmClient.ChatResult planned() { return new LlmClient.ChatResult("unsupported planner claim", List.of()); }

    @Test void cancellingAnAdmittedQueuedEventNeverReadsOrRequestsAnything() throws Exception {
        AtomicInteger requests = new AtomicInteger();
        Fixture loop = new Fixture(ChatStore.memoryOnly(), new LlmClient() {
            @Override public ChatResult chat(ProviderSpec spec, List<JsonObject> messages, List<JsonObject> tools, StreamCallback stream) {
                requests.incrementAndGet(); return makeCard();
            }
        });
        CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        var method = AgentLoop.class.getDeclaredMethod("packPlanningExecutor"); method.setAccessible(true);
        ((ExecutorService) method.invoke(loop)).submit(() -> { entered.countDown(); waitFor(release); });
        try {
            waitFor(entered);
            Callback cb = new Callback(); assertTrue(loop.sendPackPlanning(() -> true, cb));
            loop.cancel(); release.countDown(); cb.await();
            assertEquals("cancelled", cb.status);
            assertEquals(AgentLoop.TurnStatus.CANCELLED, loop.turnOutcome().status());
            assertEquals(0, requests.get()); assertTrue(loop.executed.isEmpty()); assertTrue(loop.notices.isEmpty());
        } finally { release.countDown(); loop.shutdown(); }
    }

    @Test void aStopFromBeforeAdmissionDoesNotCancelANewEvent() throws Exception {
        AtomicInteger requests = new AtomicInteger();
        Fixture loop = new Fixture(ChatStore.memoryOnly(), new LlmClient() {
            @Override public ChatResult chat(ProviderSpec spec, List<JsonObject> messages, List<JsonObject> tools, StreamCallback stream) {
                requests.incrementAndGet(); return SpeakCalls.answer(stream, "waiting", "路线仍在整理。");
            }
        });
        loop.route = "";
        try {
            loop.cancel(); Callback cb = new Callback(); assertTrue(loop.sendPackPlanning(() -> true, cb)); cb.await();
            assertEquals("complete", cb.status); assertEquals(1, requests.get());
        } finally { loop.shutdown(); }
    }

    /** Nothing of hers was stored; the planning receipt (role "planning") records effects that did happen. */
    private static boolean noChatRows(ChatStore store) {
        return store.history().stream().allMatch(ChatStore::isPlanningReceipt);
    }

    @Test void staleBindingDuringEitherAnnouncementPathPublishesNothing() throws Exception {
        for (boolean hasRoute : List.of(false, true)) {
            ChatStore store = ChatStore.memoryOnly(); AtomicBoolean current = new AtomicBoolean(true);
            AtomicInteger rounds = new AtomicInteger(); CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
            Fixture loop = new Fixture(store, new LlmClient() {
                @Override public ChatResult chat(ProviderSpec spec, List<JsonObject> messages, List<JsonObject> tools, StreamCallback stream) {
                    if (!announcement(tools)) return rounds.incrementAndGet() == 1 ? makeCard() : planned();
                    entered.countDown(); waitFor(release);
                    return SpeakCalls.answer(stream, "stale", "过期的播报不能出现。");
                }
            });
            if (!hasRoute) loop.route = "";
            try {
                Callback cb = new Callback(); assertTrue(loop.sendPackPlanning(current::get, cb)); waitFor(entered);
                current.set(false); release.countDown(); cb.await();
                assertEquals("cancelled", cb.status); assertTrue(noChatRows(store), store.history().toString());
                assertTrue(cb.chunks.isEmpty()); assertTrue(loop.notices.isEmpty());
            } finally { release.countDown(); loop.shutdown(); }
        }
    }

    @Test void cancellationAfterAnEffectReportsOnlyThatEffectWithoutAnotherModelRequest() throws Exception {
        ChatStore store = ChatStore.memoryOnly(); AtomicInteger requests = new AtomicInteger();
        CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        Fixture loop = new Fixture(store, new LlmClient() {
            @Override public ChatResult chat(ProviderSpec spec, List<JsonObject> messages, List<JsonObject> tools, StreamCallback stream) {
                if (requests.incrementAndGet() == 1) return makeCard();
                assertFalse(announcement(tools)); entered.countDown(); waitFor(release);
                return new ChatResult("", List.of(new ToolCall("not-run", "make_card", "{\"title\":\"未执行卡片\"}")));
            }
        });
        try {
            Callback cb = new Callback(); assertTrue(loop.sendPackPlanning(() -> true, cb)); waitFor(entered);
            loop.cancel(); release.countDown(); cb.await();
            assertEquals("cancelled", cb.status); assertEquals(AgentLoop.TurnStatus.CANCELLED, loop.turnOutcome().status());
            assertEquals(2, requests.get()); assertEquals(1, loop.executed.stream().filter("make_card"::equals).count());
            assertEquals(1, loop.notices.size()); assertTrue(loop.notices.get(0).contains(CARD));
            assertFalse(loop.notices.get(0).contains("未执行")); assertTrue(noChatRows(store));
        } finally { release.countDown(); loop.shutdown(); }
    }

    /** Field report 2026-11-14 23:36: a planning round with the player's 4096 limit reasoned its budget away. */
    @Test void planningRequestsCarryTheOutputFloorWhileTheLoopsOwnProviderIsUntouched() throws Exception {
        List<Integer> planner = new CopyOnWriteArrayList<>();
        CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        Fixture loop = new Fixture(ChatStore.memoryOnly(), new LlmClient() {
            @Override public ChatResult chat(ProviderSpec spec, List<JsonObject> messages, List<JsonObject> tools, StreamCallback stream) {
                if (!announcement(tools)) planner.add(spec.maxTokens());
                if (planner.size() == 1) return makeCard();
                entered.countDown(); waitFor(release); return planned();
            }
        });
        try {
            assertEquals(4096, loop.providerForTurn().maxTokens(), "fixture: the player's ordinary limit");
            Callback cb = new Callback(); assertTrue(loop.sendPackPlanning(() -> true, cb)); waitFor(entered);
            loop.cancel(); release.countDown(); cb.await();
            assertEquals(2, planner.size());
            assertTrue(planner.stream().allMatch(n -> n >= 16_384), "planner rounds: " + planner);
            assertEquals(4096, loop.providerForTurn().maxTokens(), "ordinary requests keep the player's limit");
        } finally { release.countDown(); loop.shutdown(); }
        ProviderSpec big = new ProviderSpec("custom", "", "", "", 0.7, 32_000, "", null);
        assertSame(big, AgentLoop.withPlanningOutputFloor(big), "a larger limit is kept");
        assertNull(AgentLoop.withPlanningOutputFloor(null));
    }

    @Test void cancellationDuringAnnouncementUsesTemplateButKeepsCancellation() throws Exception {
        AtomicInteger requests = new AtomicInteger(); CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        ChatStore store = ChatStore.memoryOnly();
        Fixture loop = new Fixture(store, new LlmClient() {
            @Override public ChatResult chat(ProviderSpec spec, List<JsonObject> messages, List<JsonObject> tools, StreamCallback stream) {
                int round = requests.incrementAndGet();
                if (!announcement(tools)) return round == 1 ? makeCard() : planned();
                entered.countDown(); waitFor(release); return SpeakCalls.answer(stream, "late", "不该保存。");
            }
        });
        try {
            Callback cb = new Callback(); assertTrue(loop.sendPackPlanning(() -> true, cb)); waitFor(entered);
            loop.cancel(); release.countDown(); cb.await();
            assertEquals("cancelled", cb.status); assertEquals(AgentLoop.TurnStatus.CANCELLED, loop.turnOutcome().status());
            assertEquals(3, requests.get()); assertEquals(1, loop.notices.size()); assertTrue(noChatRows(store));
        } finally { release.countDown(); loop.shutdown(); }
    }

    @Test void truncatedAndFailedAnnouncementsFallBackOnceToActualEffects() throws Exception {
        for (boolean truncated : List.of(false, true)) {
            AtomicInteger requests = new AtomicInteger(); ChatStore store = ChatStore.memoryOnly();
            Fixture loop = new Fixture(store, new LlmClient() {
                @Override public ChatResult chat(ProviderSpec spec, List<JsonObject> messages, List<JsonObject> tools, StreamCallback stream) {
                    int round = requests.incrementAndGet();
                    if (!announcement(tools)) return round == 1 ? makeCard() : planned();
                    if (!truncated) throw new IllegalStateException("synthetic announcement failure");
                    String args = SpeakCalls.arguments("尚未说完", true); stream.onToolDelta("partial", SpeakTool.NAME, args);
                    return new ChatResult("", List.of(new ToolCall("partial", SpeakTool.NAME, args)), true);
                }
            });
            try {
                Callback cb = new Callback(); assertTrue(loop.sendPackPlanning(() -> true, cb)); cb.await();
                assertEquals("complete", cb.status); assertEquals(3, requests.get()); assertEquals(1, loop.notices.size());
                assertTrue(loop.notices.get(0).contains(CARD)); assertFalse(loop.notices.get(0).contains("unsupported"));
                assertTrue(noChatRows(store), "partial announcements must not become history");
            } finally { loop.shutdown(); }
        }
    }

    @Test void queuedTemplateRetainsItsBindingUntilActualNoticeDelivery() throws Exception {
        AtomicBoolean current = new AtomicBoolean(true); AtomicInteger requests = new AtomicInteger();
        Fixture loop = new Fixture(ChatStore.memoryOnly(), new LlmClient() {
            @Override public ChatResult chat(ProviderSpec spec, List<JsonObject> messages, List<JsonObject> tools, StreamCallback stream) {
                int round = requests.incrementAndGet();
                if (!announcement(tools)) return round == 1 ? makeCard() : planned();
                throw new IllegalStateException("synthetic failure");
            }
        });
        loop.deferNotices = true;
        try {
            Callback cb = new Callback(); assertTrue(loop.sendPackPlanning(current::get, cb)); cb.await();
            assertEquals("complete", cb.status); assertEquals(1, loop.pendingNotices.size());
            current.set(false); loop.pendingNotices.forEach(Runnable::run); assertTrue(loop.notices.isEmpty());
        } finally { loop.shutdown(); }
    }
}
