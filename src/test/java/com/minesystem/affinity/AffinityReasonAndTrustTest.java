package com.minesystem.affinity;

import com.minesystem.agent.PromptBuilder;
import com.minesystem.config.PromptSettings;
import com.minesystem.state.CompanionState;
import com.minesystem.tasks.Quest;
import com.minesystem.tasks.QuestStore;
import com.minesystem.tasks.Step;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class AffinityReasonAndTrustTest {

    @Test
    void adjustToolStoresCleanReasonAndDisplayReasonCleansLegacyAiPrefix(@TempDir Path root) {
        CompanionState state = CompanionState.load(root.toFile());
        JsonObject args = new JsonObject();
        args.addProperty("dimension", Affinity.REGARD);
        args.addProperty("delta", 1);
        args.addProperty("reason", "空手开局却把三块铁锭烧出来了，比预期能干。");
        args.addProperty("eventId", "daily-review:3:regard");

        String output = new AffinityTools.Adjust().executeForState(state, args);
        assertTrue(output.startsWith("OK:"), output);
        AffinityLog.Entry stored = state.affinityLog().all().get(0);
        assertEquals("空手开局却把三块铁锭烧出来了，比预期能干。", stored.reason,
                "new AI adjustments must persist clean prose without AI_MARKER or leaked 'ai'");
        assertEquals(1, state.affinityLog().sourceMovementSince(
                AffinityPolicy.SOURCE_AI, Affinity.REGARD, 0),
                "clean AI entries still count toward the AI daily cap");

        // Legacy AffinityEvent callers passing AI_MARKER must strip the marker before trim() can eat NUL.
        AffinityEvent legacyMarked = new AffinityEvent("legacy-ai", "", Affinity.FAMILIARITY, 1,
                AffinityPolicy.AI_MARKER + "看清了对方的习性。");
        assertEquals("看清了对方的习性。", legacyMarked.evidence());
        assertEquals(AffinityPolicy.SOURCE_AI, legacyMarked.source());

        // Legacy persisted saves where String.trim() already stripped NUL leaving bare "ai" before CJK.
        assertEquals("没磨蹭，见面不久就砍回五十四根原木。",
                AffinityLog.displayReason("ai没磨蹭，见面不久就砍回五十四根原木。", AffinityPolicy.SOURCE_AI));
        assertEquals("看清了对方的习性。",
                AffinityLog.displayReason(AffinityPolicy.AI_MARKER + "看清了对方的习性。", AffinityPolicy.SOURCE_LEGACY));
        // Legitimate English prose and non-AI entries must never be altered.
        assertEquals("air support arrived on time",
                AffinityLog.displayReason("air support arrived on time", AffinityPolicy.SOURCE_AI));
        assertEquals("ai测试", AffinityLog.displayReason("ai测试", AffinityPolicy.SOURCE_GAMEPLAY));

        // PromptBuilder and AffinityTools.Query also strip legacy corrupted prefixes.
        state.affinityLog().record(Affinity.FAMILIARITY, 1, "ai看清了对方的习性。",
                AffinityPolicy.SOURCE_AI, "legacy-corrupt", 0, 1);
        String situation = PromptBuilder.situation(null, null, List.of(), state.affinityLog());
        String query = AffinityTools.Query.render(state);
        assertFalse(situation.contains("ai看清了"), situation);
        assertTrue(situation.contains("看清了对方的习性。"), situation);
        assertFalse(query.contains("ai看清了"), query);
        assertTrue(query.contains("看清了对方的习性。"), query);
    }

    @Test
    void conversationAffinityUsesNaturalReasonsPerDimension(@TempDir Path root) {
        CompanionState state = CompanionState.load(root.toFile());
        String owner = state.affinityOwnerKey();
        long t0 = 1_700_000_000_000L;
        assertTrue(state.commitConversationAffinityTurn(owner, "s1", false, true, "你今天打算先做什么？", t0));
        assertTrue(state.commitConversationAffinityTurn(owner, "s1", true, false, "先下矿挖铁吧。", t0 + 10_000L));
        for (int i = 0; i < 9; i++) {
            assertTrue(state.commitConversationAffinityTurn(owner, "s1", true, false, "继续聊第 " + i, t0 + 20_000L + i * 1_000L));
        }

        List<AffinityLog.Entry> entries = state.affinityLog().all();
        assertTrue(entries.stream().anyMatch(e -> Affinity.CLOSENESS.equals(e.dimension)
                && "回应了她的主动搭话".equals(e.reason)), "closeness reason: " + entries);
        assertTrue(entries.stream().anyMatch(e -> Affinity.CURIOSITY.equals(e.dimension)
                && "回答了她主动问起的问题".equals(e.reason)), "curiosity reason: " + entries);
        assertTrue(entries.stream().anyMatch(e -> Affinity.FAMILIARITY.equals(e.dimension)
                && "今天一起聊满了十轮".equals(e.reason)), "familiarity reason: " + entries);
        assertTrue(entries.stream().noneMatch(e -> e.reason.contains("成功完成并发布的一轮对话")));
    }

    @Test
    void plannedQuestPublicationSurvivesReloadIgnoresFtbFlagAndAwardsTrust(@TempDir Path root) {
        CompanionState state = CompanionState.load(root.toFile());
        Quest quest = new Quest("q-plan-1", "铁与钻石：第一趟正经下矿", "", "ai", "");
        quest.goalSetId = "ftb";
        quest.goalId = "ch1_iron";
        quest.steps.add(new Step("s1", Step.COLLECT, "minecraft:iron_ingot", 3, "熔 3 个铁锭"));
        quest.steps.add(new Step("s2", Step.FTB_QUEST, "3D78479048BEBB42", 1, "勾掉 Iron Ingot"));
        quest.createdAt = 1_000L;

        try (var pub = AdvicePublication.beginPlanned(state)) {
            assertTrue(AdvicePublication.questCreated(state, quest));
            assertTrue(pub.hasPendingQuests());
            assertTrue(pub.published(state, 1_005L));
        }

        // Complete right at createdAt (even before published() wall-clock 1005) and toggle provenance flag.
        quest.steps.forEach(s -> s.status = Step.DONE);
        quest.doneAt = 1_002L;
        quest.ftbMirroredCompletion = false;

        CompanionState reloaded = CompanionState.load(root.toFile());
        assertTrue(reloaded.publishedAdviceEvidence().confirmsQuest(reloaded.affinityOwnerKey(), quest),
                "planned quest receipt must survive reload and match definition");
        AffinityPolicy.Result awarded = QuestStore.recordCompletionEvidence(reloaded, quest);
        assertEquals(AffinityPolicy.Status.APPLIED, awarded.status());
        assertEquals(1, reloaded.affinity().get(Affinity.TRUST));

        // Definition hash must remain invariant even if ftbMirroredCompletion toggles on a copy.
        Quest mirroredCopy = new Quest("q-plan-1", "铁与钻石：第一趟正经下矿", "", "ai", "");
        mirroredCopy.goalSetId = "ftb";
        mirroredCopy.goalId = "ch1_iron";
        mirroredCopy.steps.add(new Step("s1", Step.COLLECT, "minecraft:iron_ingot", 3, "熔 3 个铁锭"));
        mirroredCopy.steps.add(new Step("s2", Step.FTB_QUEST, "3D78479048BEBB42", 1, "勾掉 Iron Ingot"));
        mirroredCopy.createdAt = 1_000L;
        mirroredCopy.ftbMirroredCompletion = true;
        assertEquals(PublishedAdviceEvidence.definition(quest), PublishedAdviceEvidence.definition(mirroredCopy));
    }

    @Test
    void promptSettingsMigratesPreviousAffinityReviewWithTrustGuidance(@TempDir Path root) throws Exception {
        Path file = Files.createDirectories(root.resolve("minesystem")).resolve("prompts.json");
        String previousDefault = "这是 Minecraft 第 {day} 天的内部关系复盘。只根据最近的真实对话，判断是否有值得改变的亲近、敬重、信任、熟悉或好奇。"
                + "先确认对话中有具体证据；没有就不调整。不要把普通寒暄或既有游戏事件重复计分。"
                + "如需变化，调用 adjust_affinity，单维幅度要保守，reason 简述对话证据，dimension 只能是 {dimensions}；"
                + "eventId 使用 daily-review:{day}:<dimension>；同维当天最多调用一次。"
                + "最后仅回答“复盘完成”，不要对用户说话。";
        JsonObject json = new JsonObject();
        json.addProperty("affinityReview", previousDefault);
        Files.writeString(file, json.toString(), StandardCharsets.UTF_8);

        var activeField = PromptSettings.class.getDeclaredField("active");
        activeField.setAccessible(true);
        Object prev = activeField.get(null);
        try {
            PromptSettings loaded = PromptSettings.load(root.toFile());
            assertTrue(loaded.affinityReview.contains("认可"), loaded.affinityReview);
            assertFalse(loaded.affinityReview.contains("敬重"), loaded.affinityReview);
            assertTrue(loaded.affinityReview.contains("信任证据"), loaded.affinityReview);
            assertTrue(loaded.affinityReview.contains("不加任何前缀标签"), loaded.affinityReview);
        } finally {
            activeField.set(null, prev);
        }
    }
}
