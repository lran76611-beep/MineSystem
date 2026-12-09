package com.minesystem.knowledge;

import com.minesystem.client.NoticeFeed;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** End-to-end verification of knowledge card search, show_card delivery, in-place update, and mention fallback. */
class KnowledgeCardReuseTest {

    @AfterEach
    void cleanup() {
        NoticeFeed.reset();
    }

    private static KnowledgeCard saveCard(String id, String title, String summary, List<String> tags,
                                          String heading, String body) {
        KnowledgeCard card = new KnowledgeCard();
        card.id = id;
        card.kind = KnowledgeCard.KIND_ITEM;
        card.title = title;
        card.summary = summary;
        card.tags.addAll(tags);
        card.sections.add(KnowledgeCard.Section.prose(heading, body));
        return CardStore.save(card);
    }

    @Test
    void multiTermSearchFindsAndRanksExistingCardsLikeAndesiteAlloyAndCasing(@TempDir Path dir) {
        CardStore.init(dir.toFile());
        saveCard("card-a1", "安山合金锭：本包合成配方", "铁锭×5 + 安山岩×4",
                List.of("mod:Create", "机械动力"), "获取方式", "工作台合成安山合金锭");
        saveCard("card-a2", "安山机壳制作方法", "安山合金锭右键去皮原木",
                List.of("mod:Create", "机械动力"), "获取方式", "手持安山合金锭右键去皮原木");
        saveCard("card-a3", "安山合金与安山机壳完整路线", "覆盖安山合金与安山机壳",
                List.of("mod:Create", "机械动力"), "获取方式", "先做安山合金再右键去皮原木做机壳");
        saveCard("card-other", "焦炉搭建", "3x3 中空焦炉砖",
                List.of("mod:GregTech", "炼焦"), "获取方式", "动力合成器合成焦炉砖");

        // All-terms match ranks the most specific title hit first cleanly.
        List<KnowledgeCard> exact = CardStore.search("安山合金 机壳 机械动力");
        assertFalse(exact.isEmpty());
        assertEquals("card-a3", exact.get(0).id,
                "a card matching all three terms in title/summary ranks first cleanly: " + exact.stream().map(c -> c.id).toList());

        // When no single card covers all three terms, partial-term fallback still finds the matching cards.
        assertTrue(CardStore.delete("card-a3"));
        KnowledgeCard casingOnly = saveCard("card-a4", "安山机壳制作方法", "去皮原木直接加工",
                List.of("mod:Create", "机械动力"), "获取方式", "用去皮原木加工得到安山机壳");
        assertTrue(CardStore.delete("card-a2"));
        List<KnowledgeCard> partial = CardStore.search("安山合金 机壳 机械动力");
        assertEquals(2, partial.size(), "must not return empty when 2 of 3 terms match existing cards");
        assertTrue(partial.stream().map(c -> c.id).toList().containsAll(List.of("card-a1", casingOnly.id)));
        assertFalse(partial.stream().anyMatch(c -> "card-other".equals(c.id)));

        // Non-matching multi-term query still returns empty.
        assertTrue(CardStore.search("不存在词一 不存在词二").isEmpty());
    }

    @Test
    void showCardMarksAlreadyReadCardAsMentionedReturnsBodyAndPersists(@TempDir Path dir) throws Exception {
        CardStore.init(dir.toFile());
        KnowledgeCard card = saveCard("card-show-1", "安山合金锭与安山机壳",
                "工作台铁锭+安山岩出安山合金，右键去皮原木出机壳",
                List.of("mod:Create", "机械动力"),
                "获取方式", "安山合金锭：铁锭×5 + 安山岩×4 → 安山合金锭×4");
        assertTrue(CardStore.markRead(card.id));
        assertEquals(CardStore.ReadState.READ, CardStore.readState(card.id));
        assertEquals(0, CardStore.unreadCount());
        assertEquals(0, CardStore.mentionedCount());

        String receipt = new Cards.Show().execute(JsonParser.parseString("{\"id\":\"card-show-1\"}").getAsJsonObject());

        assertTrue(receipt.contains("card-show-1") && receipt.contains("安山合金锭与安山机壳"), receipt);
        assertTrue(receipt.contains("铁锭×5 + 安山岩×4"),
                "show_card must return the card body so the model can cite verified facts: " + receipt);
        assertEquals(CardStore.ReadState.MENTIONED, CardStore.readState(card.id),
                "re-showing an already-read card must enter ReadState.MENTIONED");
        assertEquals(1, CardStore.unreadCount(), "mentioned card must count toward the radial wheel badge");
        assertEquals(1, CardStore.mentionedCount());
        assertEquals("card-show-1", CardStore.unreadCards().get(0).id);

        // Reloading the store preserves MENTIONED state without modifying card content timestamps.
        CardStore.init(dir.toFile());
        assertEquals(CardStore.ReadState.MENTIONED, CardStore.readState(card.id));
        assertEquals(1, CardStore.mentionedCount());

        // Reading the card clears MENTIONED -> READ and clears the radial wheel badge.
        assertTrue(CardStore.markRead(card.id));
        assertEquals(CardStore.ReadState.READ, CardStore.readState(card.id));
        assertEquals(0, CardStore.unreadCount());
        assertEquals(0, CardStore.mentionedCount());
    }

    @Test
    void mentionedStateRulePreservesNewAndUpdatedPrecedenceAndRollsBackOnWriteFailure(@TempDir Path dir) {
        KnowledgeCard synthetic = new KnowledgeCard();
        synthetic.id = "c-rule";
        synthetic.createdAt = 100L;
        assertEquals(CardStore.ReadState.NEW, CardStore.stateOf(synthetic, 50L, null, 200L),
                "NEW takes precedence over MENTIONED");
        assertEquals(CardStore.ReadState.MENTIONED, CardStore.stateOf(synthetic, 100L, null, 200L));
        assertEquals(CardStore.ReadState.READ, CardStore.stateOf(synthetic, 250L, null, 200L));
        assertEquals(CardStore.ReadState.MENTIONED, CardStore.stateOf(synthetic, 50L, 150L, 200L));
        assertEquals(CardStore.ReadState.READ, CardStore.stateOf(synthetic, 50L, 200L, 200L));

        CardStore.init(dir.toFile());
        KnowledgeCard stored = saveCard("card-rollback-1", "焦炉搭建", "3x3 中空焦炉砖",
                List.of("mod:GregTech"), "获取方式", "26 块焦炉砖");
        assertTrue(CardStore.markRead(stored.id));
        CardStore.setWriterForTests((target, content) -> { throw new java.io.IOException("disk full"); });
        try {
            assertFalse(CardStore.markMentioned(stored.id));
            assertEquals(CardStore.ReadState.READ, CardStore.readState(stored.id),
                    "failed watermark write must roll back MENTIONED in memory");
        } finally {
            CardStore.setWriterForTests(null);
        }
    }

    @Test
    void makeCardWithIdUpdatesExistingCardInPlaceWithoutCreatingDuplicate(@TempDir Path dir) {
        CardStore.init(dir.toFile());
        String firstReceipt = new Cards.Make().execute(JsonParser.parseString("""
                {"kind":"structure","title":"神化「塔」","summary":"箱子下压着 TNT",
                 "mods":["Apotheosis"],"tags":["结构","陷阱"],
                 "fields":[{"key":"inside","value":"箱子是陷阱箱"},{"key":"danger","value":"下面压着3个TNT"}]}
                """).getAsJsonObject());
        assertEquals(1, CardStore.all().size(), firstReceipt);
        KnowledgeCard original = CardStore.all().get(0);
        long originalCreatedAt = original.createdAt;
        assertTrue(CardStore.markRead(original.id));

        String updateReceipt = new Cards.Make().execute(JsonParser.parseString("""
                {"id":"%s","kind":"structure","title":"神化「塔」（实机核对）",
                 "summary":"本包箱子在书架下且没有 TNT",
                 "mods":["Apotheosis"],"tags":["结构","实机核对"],
                 "fields":[{"key":"inside","value":"箱子放在书架下面"},{"key":"danger","value":"实机核对没有 TNT"}]}
                """.formatted(original.id)).getAsJsonObject());

        assertEquals(1, CardStore.all().size(), "must update in place instead of creating a duplicate card");
        KnowledgeCard updated = CardStore.get(original.id);
        assertNotNull(updated);
        assertEquals(originalCreatedAt, updated.createdAt, "in-place update preserves original createdAt");
        assertTrue(updated.updatedAt > 0L);
        assertEquals("神化「塔」（实机核对）", updated.title);
        assertEquals(CardStore.ReadState.UPDATED, CardStore.readState(original.id));
        assertTrue(updateReceipt.contains(original.id), updateReceipt);
        assertTrue(ReceiptText.startsWithPhrase(updateReceipt, "minesystem.receipt.card.updated"), updateReceipt);
    }

    @Test
    void verbalMentionSafeguardSurfacesUnpostedCardAndSkipsAlreadyDelivered(@TempDir Path dir) {
        CardStore.init(dir.toFile());
        KnowledgeCard card = saveCard("card-verbal-1", "开局起步流程（原始人，起洞！！）",
                "勾主线起点并做工作台木镐", List.of("mod:Minecraft", "开局"), "获取方式", "先撸树再挖砂砾");
        CardStore.markRead(card.id);
        NoticeFeed.reset();
        NoticeFeed.heartbeat(true);

        // Plain prose without card context cue must never false-positive.
        assertTrue(Cards.surfaceMentionedCards("记得先做「开局起步流程（原始人，起洞！！）」", List.of()).isEmpty());
        assertEquals(CardStore.ReadState.READ, CardStore.readState(card.id));

        // Already delivered in this turn -> must not double-post.
        assertTrue(Cards.surfaceMentionedCards("具体步骤详见知识卡「开局起步流程（原始人，起洞！！）」。",
                List.of(card.id)).isEmpty());
        assertEquals(CardStore.ReadState.READ, CardStore.readState(card.id));

        // Verbal-only mention without prior delivery -> auto-marked MENTIONED!
        List<KnowledgeCard> surfaced = Cards.surfaceMentionedCards(
                "具体步骤详见知识卡「开局起步流程（原始人，起洞！！）」，照着做就行。", List.of());
        assertEquals(1, surfaced.size());
        assertEquals(card.id, surfaced.get(0).id);
        assertEquals(CardStore.ReadState.MENTIONED, CardStore.readState(card.id));
        assertEquals(1, CardStore.mentionedCount());
    }
}
