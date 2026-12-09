package com.minesystem.affinity;

import com.minesystem.config.PromptSettings;
import com.minesystem.recognize.Recognition;
import com.minesystem.recognize.RecognitionRegistry;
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
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class NonPlanningTrustPathsTest {

    @Test
    void proactiveWarningsAwardTrustWhenHeededAndCancelOnDeathOrExpiry(@TempDir Path root) {
        CompanionState state = CompanionState.load(root.toFile());
        WarningFollowThrough tracker = new WarningFollowThrough();
        LocalDate day = LocalDate.of(2026, 12, 5);
        long t0 = 1_800_000_000_000L;

        // 1. Low health warning heeded -> TRUST +1
        assertEquals(WarningFollowThrough.Kind.LOW_HEALTH,
                WarningFollowThrough.Kind.fromObservation("environment", "玩家的血量很低"));
        tracker.recordPublishedWarning(WarningFollowThrough.Kind.LOW_HEALTH,
                new WarningFollowThrough.Snapshot(true, 4f, 20f, 18, "", 0, 0, false, false, false, 10), t0);
        // Still hurt -> no reward yet
        assertTrue(tracker.pollFollowThrough(
                new WarningFollowThrough.Snapshot(true, 5f, 20f, 18, "", 0, 0, false, false, false, 10),
                t0 + 10_000L, day).isEmpty());
        // Healed up -> TRUST +1
        List<AffinityEvent> healed = tracker.pollFollowThrough(
                new WarningFollowThrough.Snapshot(true, 16f, 20f, 18, "", 0, 0, false, false, false, 10),
                t0 + 30_000L, day);
        assertEquals(1, healed.size());
        assertEquals(AffinityPolicy.Status.APPLIED, AffinityPolicy.apply(state, healed.get(0)).status());
        assertEquals(1, state.affinity().get(Affinity.TRUST));

        // Same warning kind on same day dedupes cleanly
        tracker.recordPublishedWarning(WarningFollowThrough.Kind.LOW_HEALTH,
                new WarningFollowThrough.Snapshot(true, 4f, 20f, 18, "", 0, 0, false, false, false, 10), t0 + 60_000L);
        List<AffinityEvent> secondHealth = tracker.pollFollowThrough(
                new WarningFollowThrough.Snapshot(true, 18f, 20f, 18, "", 0, 0, false, false, false, 10),
                t0 + 90_000L, day);
        assertEquals(1, secondHealth.size());
        assertEquals(AffinityPolicy.Status.DUPLICATE, AffinityPolicy.apply(state, secondHealth.get(0)).status());
        assertEquals(1, state.affinity().get(Affinity.TRUST));

        // 2. Hunger + low durability + dark nightfall heeded
        tracker.recordPublishedWarning(WarningFollowThrough.Kind.LOW_HUNGER,
                new WarningFollowThrough.Snapshot(true, 20f, 20f, 4, "", 0, 0, false, false, false, 10), t0 + 100_000L);
        tracker.recordPublishedWarning(WarningFollowThrough.Kind.LOW_DURABILITY,
                new WarningFollowThrough.Snapshot(true, 20f, 20f, 16, "minecraft:iron_pickaxe", 245, 250, true, false, false, 10), t0 + 100_000L);
        tracker.recordPublishedWarning(WarningFollowThrough.Kind.NIGHTFALL,
                new WarningFollowThrough.Snapshot(true, 20f, 20f, 16, "", 0, 0, false, false, false, 2), t0 + 100_000L);
        List<AffinityEvent> threeHeeded = tracker.pollFollowThrough(
                new WarningFollowThrough.Snapshot(true, 20f, 20f, 18, "", 0, 0, false, true, false, 12),
                t0 + 130_000L, day);
        assertEquals(3, threeHeeded.size());
        for (AffinityEvent ev : threeHeeded) {
            assertEquals(AffinityPolicy.Status.APPLIED, AffinityPolicy.apply(state, ev).status());
        }
        assertEquals(4, state.affinity().get(Affinity.TRUST));

        // 3. Nightfall while already in bright light is NOT tracked
        tracker.recordPublishedWarning(WarningFollowThrough.Kind.NIGHTFALL,
                new WarningFollowThrough.Snapshot(true, 20f, 20f, 20, "", 0, 0, false, false, false, 14), t0 + 200_000L);
        assertFalse(tracker.hasPending());

        // 4. Death cancels all pending warnings without reward
        tracker.recordPublishedWarning(WarningFollowThrough.Kind.LOW_HUNGER,
                new WarningFollowThrough.Snapshot(true, 20f, 20f, 4, "", 0, 0, false, false, false, 10), t0 + 210_000L);
        assertTrue(tracker.hasPending());
        assertTrue(tracker.pollFollowThrough(
                new WarningFollowThrough.Snapshot(false, 0f, 20f, 20, "", 0, 0, false, false, false, 10),
                t0 + 220_000L, day.plusDays(1)).isEmpty());
        assertFalse(tracker.hasPending());

        // 5. Window expiry (> 5 minutes) clears without reward
        tracker.recordPublishedWarning(WarningFollowThrough.Kind.LOW_HUNGER,
                new WarningFollowThrough.Snapshot(true, 20f, 20f, 4, "", 0, 0, false, false, false, 10), t0 + 300_000L);
        assertTrue(tracker.pollFollowThrough(
                new WarningFollowThrough.Snapshot(true, 20f, 20f, 20, "", 0, 0, false, false, false, 10),
                t0 + 300_000L + WarningFollowThrough.WINDOW_MS + 1L, day.plusDays(1)).isEmpty());
    }

    @Test
    void recipeAndCardItemAdviceFollowThroughAwardsTrustAcrossCraftAndInventory(@TempDir Path root) {
        CompanionState state = CompanionState.load(root.toFile());
        long t0 = System.currentTimeMillis() - 60_000L;

        // Advise two items during a real user turn: one player has 0 of, one player already has 2 of.
        try (var pub = AdvicePublication.begin(state, false)) {
            assertTrue(AdvicePublication.itemAdvised("mekanism:metallurgic_infuser", 0));
            assertTrue(AdvicePublication.itemAdvised("minecraft:blast_furnace", 2));
            assertEquals("配方我已经帮你查好了。", pub.appendTo("配方我已经帮你查好了。"),
                    "item advice must not inject boilerplate text into chat");
            assertTrue(pub.published(state, t0));
        }

        // Reload and verify text-free persistence
        CompanionState reloaded = CompanionState.load(root.toFile());
        assertTrue(reloaded.publishedAdviceEvidence().hasPendingItems(reloaded.affinityOwnerKey()));

        // Existing inventory <= baseline (2 <= 2) must NOT trigger Trust
        assertFalse(PublishedAdviceEvidence.settleItemInventory(
                reloaded, "minecraft:blast_furnace", 2, "高炉", t0 + 5_000L));
        assertEquals(0, reloaded.affinity().get(Affinity.TRUST));

        // Acquiring a 3rd blast furnace (> baseline 2) settles TRUST +1
        assertTrue(PublishedAdviceEvidence.settleItemInventory(
                reloaded, "minecraft:blast_furnace", 3, "高炉", t0 + 10_000L));
        assertEquals(1, reloaded.affinity().get(Affinity.TRUST));
        assertTrue(reloaded.affinityLog().all().stream()
                .anyMatch(e -> "advice:item:minecraft:blast_furnace".equals(e.eventId)
                        && e.reason.contains("高炉")));

        // Crafting the metallurgic infuser via RecognitionRegistry settles TRUST +1 even when ordinary craft has empty affinity
        Recognition craft = Recognition.note("first_craft", "mekanism:metallurgic_infuser",
                "冶金灌注机", "第一次合成 冶金灌注机");
        RecognitionRegistry.applyRemote(craft, reloaded);
        assertEquals(2, reloaded.affinity().get(Affinity.TRUST));
        assertTrue(reloaded.affinityLog().all().stream()
                .anyMatch(e -> "advice:item:mekanism:metallurgic_infuser".equals(e.eventId)
                        && e.reason.contains("冶金灌注机")));

        // Re-advising and re-crafting the same item later dedupes cleanly by stable eventId
        try (var pub = AdvicePublication.begin(reloaded, false)) {
            assertTrue(AdvicePublication.itemAdvised("mekanism:metallurgic_infuser", 1));
            assertTrue(pub.published(reloaded, t0 + 20_000L));
        }
        assertFalse(PublishedAdviceEvidence.settleItemInventory(
                reloaded, "mekanism:metallurgic_infuser", 2, "冶金灌注机", t0 + 25_000L));
        assertEquals(2, reloaded.affinity().get(Affinity.TRUST));

        // Read-only state rolls back item receipt on persistence failure
        assertTrue(reloaded.saveMeta());
        CompanionState readOnly = CompanionState.loadReadOnly(root.toFile(), root.getFileName().toString(), "observer");
        assertNotNull(readOnly);
        readOnly.publishedAdviceEvidence().itemPublished(readOnly.affinityOwnerKey(), "minecraft:anvil", 0, "p-ro", t0);
        assertFalse(PublishedAdviceEvidence.settleItemInventory(readOnly, "minecraft:anvil", 1, "铁砧", t0 + 1_000L));
        assertTrue(readOnly.publishedAdviceEvidence().hasPendingItems(readOnly.affinityOwnerKey()));
    }

    @Test
    void collaboratedPlayerRequestedQuestAwardsTrustAtMostOncePerDayAndRequiresCheckableSteps(@TempDir Path root) {
        CompanionState state = CompanionState.load(root.toFile());
        long t0 = 1_800_000_000_000L;

        Quest checkable1 = new Quest("q-collab-1", "挖一组铁矿", "", "ai", "");
        checkable1.steps.add(new Step("s1", Step.COLLECT, "minecraft:raw_iron", 16, "采集粗铁"));
        checkable1.createdAt = t0;

        Quest checkable2 = new Quest("q-collab-2", "再挖一组铜矿", "", "ai", "");
        checkable2.steps.add(new Step("s1", Step.COLLECT, "minecraft:raw_copper", 16, "采集粗铜"));
        checkable2.createdAt = t0;

        Quest manualOnly = new Quest("q-manual", "口头约定", "", "ai", "");
        manualOnly.steps.add(new Step("s1", Step.CUSTOM, "", 1, "随便点一下"));
        manualOnly.createdAt = t0;

        try (var pub = AdvicePublication.begin(state, false)) {
            assertFalse(AdvicePublication.questCreated(state, checkable1),
                    "ordinary user turn must still keep questCreated false");
            assertTrue(AdvicePublication.questCollaborated(state, checkable1));
            assertTrue(AdvicePublication.questCollaborated(state, checkable2));
            assertFalse(AdvicePublication.questCollaborated(state, manualOnly),
                    "manual-only custom steps cannot qualify for collaborative trust");
            assertEquals("好，记下了。", pub.appendTo("好，记下了。"));
            assertTrue(pub.published(state, t0 + 10L));
        }

        CompanionState reloaded = CompanionState.load(root.toFile());

        // Manual-only never confirms
        manualOnly.steps.get(0).status = Step.DONE;
        manualOnly.doneAt = t0 + 1_000L;
        assertEquals(AffinityPolicy.Status.NO_CHANGE, QuestStore.recordCompletionEvidence(reloaded, manualOnly).status());
        assertEquals(0, reloaded.affinity().get(Affinity.TRUST));

        // First collaborated quest on day -> TRUST +1 (still not in confirmsQuest)
        checkable1.steps.get(0).status = Step.DONE;
        checkable1.doneAt = t0 + 2_000L;
        assertFalse(reloaded.publishedAdviceEvidence().confirmsQuest(reloaded.affinityOwnerKey(), checkable1));
        assertTrue(reloaded.publishedAdviceEvidence().confirmsCollaboratedQuest(reloaded.affinityOwnerKey(), checkable1));
        assertEquals(AffinityPolicy.Status.APPLIED, QuestStore.recordCompletionEvidence(reloaded, checkable1).status());
        assertEquals(1, reloaded.affinity().get(Affinity.TRUST));

        // Second collaborated quest on SAME calendar day -> DUPLICATE (strict 1/day cap!)
        checkable2.steps.get(0).status = Step.DONE;
        checkable2.doneAt = t0 + 3_000L;
        assertEquals(AffinityPolicy.Status.DUPLICATE, QuestStore.recordCompletionEvidence(reloaded, checkable2).status());
        assertEquals(1, reloaded.affinity().get(Affinity.TRUST));

        // Shared FTB mirrored completion is still blocked
        Quest mirrored = new Quest("q-collab-3", "共享任务", "", "ai", "");
        mirrored.steps.add(new Step("s1", Step.FTB_TASK, "B2", 1, "FTB"));
        mirrored.createdAt = t0;
        reloaded.publishedAdviceEvidence().collaboratedQuestPublished(reloaded.affinityOwnerKey(), mirrored, "p3", t0);
        mirrored.steps.get(0).status = Step.DONE;
        mirrored.doneAt = t0 + 90_000_000L;
        mirrored.ftbMirroredCompletion = true;
        assertEquals(AffinityPolicy.Status.NO_CHANGE, QuestStore.recordCompletionEvidence(reloaded, mirrored).status());
        assertEquals(1, reloaded.affinity().get(Affinity.TRUST));
    }

    @Test
    void promptSettingsMigrates237AffinityReviewToIncludeGameplayFactCrossCheck(@TempDir Path root) throws Exception {
        Path file = Files.createDirectories(root.resolve("minesystem")).resolve("prompts.json");
        String prev237 = "这是 Minecraft 第 {day} 天的内部关系复盘。只根据最近的真实对话，判断是否有值得改变的亲近、认可、信任、熟悉或好奇。"
                + "先确认对话中有具体证据；没有就不调整。不要把普通寒暄或既有游戏事件重复计分。"
                + "其中：听从提醒、采纳建议、兑现约定或坦诚沟通可作为信任证据；展现判断与执行力归认可；分享个人想法与偏好归好奇。"
                + "如需变化，调用 adjust_affinity，单维幅度要保守，reason 用简洁自然的中文短句写清对话证据（不加任何前缀标签），dimension 只能是 {dimensions}；"
                + "eventId 使用 daily-review:{day}:<dimension>；同维当天最多调用一次。"
                + "最后仅回答“复盘完成”，不要对用户说话。";
        JsonObject json = new JsonObject();
        json.addProperty("affinityReview", prev237);
        Files.writeString(file, json.toString(), StandardCharsets.UTF_8);

        var activeField = PromptSettings.class.getDeclaredField("active");
        activeField.setAccessible(true);
        Object prev = activeField.get(null);
        try {
            PromptSettings loaded = PromptSettings.load(root.toFile());
            assertTrue(loaded.affinityReview.contains("近 24 小时客观游戏记录"), loaded.affinityReview);
            assertTrue(loaded.affinityReview.contains("信任证据"), loaded.affinityReview);
        } finally {
            activeField.set(null, prev);
        }
    }
}
