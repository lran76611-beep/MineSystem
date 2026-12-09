package com.minesystem.goals;

import com.minesystem.client.NoticeFeed;
import com.minesystem.knowledge.CardStore;
import com.minesystem.knowledge.KnowledgeCard;
import com.minesystem.knowledge.ReceiptText;
import com.minesystem.state.CompanionState;
import com.minesystem.tasks.Quest;
import com.minesystem.tasks.QuestStore;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Verifies background planning and 0-turn queue promotion carry, record, and auto-resurface reused knowledge cards. */
class PlanningCardReuseTest {

    @AfterEach
    void cleanup() {
        NoticeFeed.reset();
    }

    @Test
    void planningOutcomeTracksCreatedUpdatedAndShownCardsWithIds() {
        String created = ReceiptText.t("minesystem.receipt.card.created", "card-make-1", "安山机壳", "物品");
        String updated = ReceiptText.t("minesystem.receipt.card.updated", "card-upd-2", "神化「塔」", "结构");
        String shown = ReceiptText.t("minesystem.receipt.card.shown", "card-show-3", "安山合金锭") + "\n摘要：铁锭+安山岩";

        PlanningOutcome outcome = PlanningOutcome.from(List.of(
                new PlanningOutcome.Call("make_card", JsonParser.parseString("{\"title\":\"安山机壳\"}").getAsJsonObject(), created),
                new PlanningOutcome.Call("make_card", JsonParser.parseString("{\"id\":\"card-upd-2\",\"title\":\"神化「塔」\"}").getAsJsonObject(), updated),
                new PlanningOutcome.Call("show_card", JsonParser.parseString("{\"id\":\"card-show-3\"}").getAsJsonObject(), shown)
        ), null);

        assertTrue(outcome.hasAction());
        assertEquals(List.of("card-make-1", "card-upd-2", "card-show-3"), outcome.cardIds());
        String obs = outcome.observation(null);
        assertTrue(obs.contains("写了知识卡「安山机壳」"), obs);
        assertTrue(obs.contains("更新了知识卡「神化「塔」」"), obs);
        assertTrue(obs.contains("提及了知识卡「安山合金锭」"), obs);
        String receipt = outcome.receiptText();
        assertTrue(receipt.contains("提及了知识卡「安山合金锭」[card-show-3]"), receipt);
        assertTrue(receipt.contains("更新了知识卡「神化「塔」」[card-upd-2]"), receipt);
    }

    @Test
    void queuedStagePromotionPassesCardIdsAndAutoResurfacesLinkedCards(@TempDir Path root) throws Exception {
        CardStore.init(root.resolve("cards").toFile());
        KnowledgeCard card = new KnowledgeCard();
        card.id = "card-andesite-1";
        card.kind = KnowledgeCard.KIND_ITEM;
        card.title = "安山合金锭与安山机壳";
        card.summary = "铁锭×5 + 安山岩×4 → 安山合金锭×4";
        CardStore.save(card);
        CardStore.markRead(card.id);

        NoticeFeed.reset();
        NoticeFeed.heartbeat(true);

        GoalSet set = new GoalSet();
        set.id = "cnh";
        set.title = "CNH";
        GoalSet.Chapter ch = new GoalSet.Chapter();
        ch.id = "ch1";
        ch.title = "机械起步";
        set.chapters.add(ch);
        BaseGoal g1 = new BaseGoal();
        g1.id = "g1";
        g1.title = "安山合金锭";
        g1.chapter = "ch1";
        set.nodes.add(g1);

        CompanionState state = CompanionState.load(root.resolve("state").toFile());
        GoalProgress progress = new GoalProgress("cnh");
        progress.replacePlannedQueue(List.of(new GoalProgress.PlannedSegment(
                "g1",
                "按知识卡准备安山合金锭。",
                "制作第一批安山合金锭",
                "详见知识卡「安山合金锭与安山机壳」",
                "",
                true,
                List.of(new GoalProgress.PlannedStep("collect", "gtceu:andesite_alloy_ingot", 4, false, "合成安山合金锭")),
                List.of("card-andesite-1"))));
        state.setGoals(progress);

        String fp = PackRouteTool.fingerprint(set);
        PackRouteStore routeStore = PackRouteTool.store(state);
        assertTrue(routeStore.update(routeStore.snapshot().revision(), "阶段一：机械起步", fp, false));

        QuestStore store = QuestStore.load(root.resolve("quests").toFile());
        List<JsonObject> capturedCreateArgs = new ArrayList<>();
        PlanningOutcome promoted = PackPlanningController.tryPromotePlannedQueueOnClient(
                state, set, () -> true, () -> true, store,
                args -> {
                    capturedCreateArgs.add(args.deepCopy());
                    Quest q = new Quest("q_promoted_1", args.get("title").getAsString(), "", "ai", "");
                    q.goalId = args.get("goal_id").getAsString();
                    q.goalSetId = "cnh";
                    store.put(q);
                    return ReceiptText.t("minesystem.receipt.quest.created")
                            + "\n任务「" + q.title + "」 (id=" + q.id + ")\ntracked_created=" + q.id;
                });

        assertNotNull(promoted);
        assertEquals(1, capturedCreateArgs.size());
        JsonArray sentCardIds = capturedCreateArgs.get(0).getAsJsonArray("card_ids");
        assertNotNull(sentCardIds, "promoted quest creation must receive linked card_ids");
        assertEquals("card-andesite-1", sentCardIds.get(0).getAsString());
        assertEquals(List.of("card-andesite-1"), state.goals().routeCardIdsSnapshot());
        assertEquals(List.of("card-andesite-1"), promoted.cardIds());
        assertTrue(promoted.observation("").contains("提及了知识卡「安山合金锭与安山机壳」"), promoted.observation(""));
        assertEquals(CardStore.ReadState.MENTIONED, CardStore.readState("card-andesite-1"),
                "0-turn queue promotion must automatically mark the stage's linked card as MENTIONED");
        assertEquals(1, CardStore.unreadCount());
        assertEquals(1, CardStore.mentionedCount());
    }
}
