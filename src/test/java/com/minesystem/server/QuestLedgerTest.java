package com.minesystem.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import net.minecraft.nbt.CompoundTag;
import org.junit.jupiter.api.Test;

import java.util.UUID;

/**
 * The server's ledger: what a player has done, kept in the world save.
 *
 * <p>This is the end of the line for a claim - "step 3 is done", "this reward was paid" - so its
 * two jobs are to remember across a restart and to keep two players apart. Both are checked here:
 * a save/load round trip, and the fact that one player finishing a quest does not finish it for
 * anybody else. The companion is each player's own, not a team's.
 */
class QuestLedgerTest {

    private static final UUID ALICE = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final UUID BOB = UUID.fromString("22222222-2222-2222-2222-222222222222");

    @Test
    void aFreshLedgerKnowsNothing() {
        QuestLedger ledger = new QuestLedger();
        assertEquals(0L, ledger.progressOf(ALICE, "q1", "s1"));
        assertFalse(ledger.isCompleted(ALICE, "q1"));
        assertFalse(ledger.isPaid(ALICE, "q1", "r1"));
        assertNull(ledger.peek(ALICE), "a player who has done nothing has no record at all");
    }

    @Test
    void recordingSomethingCreatesTheRecord() {
        QuestLedger ledger = new QuestLedger();
        QuestLedger.PlayerRecord record = ledger.record(ALICE);
        assertNotNull(record);
        record.stepProgress.put(QuestAuthority.stepKey("q1", "s1"), 5L);
        record.completed.put("q1", 1700000000000L);
        record.paidRewards.put(QuestAuthority.rewardKey("q1", "r1"), 1700000000001L);

        assertEquals(5L, ledger.progressOf(ALICE, "q1", "s1"));
        assertTrue(ledger.isCompleted(ALICE, "q1"));
        assertEquals(1700000000000L, ledger.completedAt(ALICE, "q1"));
        assertTrue(ledger.isPaid(ALICE, "q1", "r1"));
    }

    @Test
    void twoPlayersKeepSeparateRecords() {
        // The companion is each player's own, so one finishing a quest must not finish it for
        // anybody else - which is what a shared record would do.
        QuestLedger ledger = new QuestLedger();
        ledger.record(ALICE).completed.put("q1", 1L);
        ledger.record(ALICE).stepProgress.put(QuestAuthority.stepKey("q1", "s1"), 8L);

        assertTrue(ledger.isCompleted(ALICE, "q1"));
        assertFalse(ledger.isCompleted(BOB, "q1"), "Bob has his own progress");
        assertEquals(0L, ledger.progressOf(BOB, "q1", "s1"));
        assertFalse(ledger.isPaid(BOB, "q1", "r1"));
    }

    @Test
    void theLedgerSurvivesASaveAndLoad() {
        // Progress that did not survive a restart would let a quest be paid twice, which is the one
        // thing the ledger exists to prevent.
        QuestLedger ledger = new QuestLedger();
        QuestLedger.PlayerRecord record = ledger.record(ALICE);
        record.stepProgress.put(QuestAuthority.stepKey("line:q1", "s2"), 3L);
        record.completed.put("line:q1", 1700000000000L);
        record.completionActors.put("line:q1", "Alice");
        ledger.record(BOB).completionActors.put("line:q2", "Bob");
        record.paidRewards.put(QuestAuthority.rewardKey("line:q1", "r1"), 1700000000001L);
        record.customQuests.put("ai:q9", "{\"id\":\"ai:q9\"}");
        record.archivedQuestDefinitions.put("q-deleted", "{\"id\":\"q-deleted\"}");
        record.archivedQuestDeletedAt.put("q-deleted", 1700000000002L);
        ledger.record(BOB).completed.put("line:q2", 2L);

        CompoundTag saved = ledger.save(new CompoundTag());
        QuestLedger restored = QuestLedger.load(saved);

        assertEquals(3L, restored.progressOf(ALICE, "line:q1", "s2"));
        assertEquals(1700000000000L, restored.completedAt(ALICE, "line:q1"));
        assertTrue(restored.isPaid(ALICE, "line:q1", "r1"));
        assertNotNull(restored.peek(ALICE));
        assertEquals("{\"id\":\"ai:q9\"}", restored.peek(ALICE).customQuests.get("ai:q9"));
        assertEquals("{\"id\":\"q-deleted\"}", restored.peek(ALICE).archivedQuestDefinitions.get("q-deleted"));
        assertEquals(1700000000002L, restored.peek(ALICE).archivedQuestDeletedAt.get("q-deleted"));
        assertTrue(restored.isCompleted(BOB, "line:q2"), "the second player came back too");
        assertEquals("Alice", restored.peek(ALICE).completionActors.get("line:q1"));
        assertEquals("Bob", restored.peek(BOB).completionActors.get("line:q2"));
        assertFalse(restored.isCompleted(BOB, "line:q1"), "and not with the first player's record");
    }

    @Test
    void anEmptyLedgerSavesToNothing() {
        // A player who has never done anything must not be written out at all: otherwise the save
        // accumulates a row for every player who ever joined.
        QuestLedger ledger = new QuestLedger();
        ledger.record(ALICE);
        CompoundTag saved = ledger.save(new CompoundTag());
        assertEquals(0, saved.getList("players", net.minecraft.nbt.Tag.TAG_COMPOUND).size());

        QuestLedger restored = QuestLedger.load(saved);
        assertNull(restored.peek(ALICE));
    }

    @Test
    void aCorruptEntryIsDroppedRatherThanTakenAsAPlayer() {
        // The file is in the world save and can be edited by hand; a uuid that is not one must not
        // become a player, and it must not cost the rest of the file either.
        CompoundTag tag = new CompoundTag();
        net.minecraft.nbt.ListTag list = new net.minecraft.nbt.ListTag();

        CompoundTag broken = new CompoundTag();
        broken.putString("uuid", "not-a-uuid");
        net.minecraft.nbt.CompoundTag values = new CompoundTag();
        values.putLong("completed", 1L);
        broken.put("completed", values);
        list.add(broken);

        CompoundTag good = new CompoundTag();
        good.putString("uuid", ALICE.toString());
        net.minecraft.nbt.CompoundTag goodValues = new CompoundTag();
        goodValues.putLong("line:q1", 5L);
        good.put("completed", goodValues);
        list.add(good);

        tag.put("players", list);
        QuestLedger restored = QuestLedger.load(tag);

        assertNull(restored.peek(ALICE).customQuests.get("not-a-uuid"));
        assertEquals(1, restored.peek(ALICE).completed.size(), "the readable entry survived");
        assertTrue(restored.isCompleted(ALICE, "line:q1"));
    }

    @Test
    void aDirtyLedgerIsMarkedForSaving() {
        QuestLedger ledger = new QuestLedger();
        assertFalse(ledger.isDirty(), "a new ledger has nothing to write");
        ledger.record(ALICE).completed.put("q1", 1L);
        ledger.setDirty();
        assertTrue(ledger.isDirty());
    }

    @Test
    void abandonmentPersistsPerPlayerAndOldSavesDefaultToEmpty() {
        QuestLedger ledger = new QuestLedger();
        ledger.record(ALICE).abandoned.put("q-abandoned", 1700000000000L);
        assertFalse(ledger.record(BOB).abandoned.containsKey("q-abandoned"));

        QuestLedger restored = QuestLedger.load(ledger.save(new CompoundTag()));
        assertEquals(1700000000000L, restored.peek(ALICE).abandoned.get("q-abandoned"));
        assertNull(restored.peek(BOB), "an unchanged empty player record is not persisted");
        assertFalse(restored.record(BOB).abandoned.containsKey("q-abandoned"));

        CompoundTag legacy = new CompoundTag();
        net.minecraft.nbt.ListTag players = new net.minecraft.nbt.ListTag();
        CompoundTag oldPlayer = new CompoundTag();
        oldPlayer.putString("uuid", ALICE.toString());
        oldPlayer.put("completed", new CompoundTag());
        players.add(oldPlayer);
        legacy.put("players", players);
        QuestLedger oldLoaded = QuestLedger.load(legacy);
        assertNotNull(oldLoaded.peek(ALICE));
        assertTrue(oldLoaded.peek(ALICE).abandoned.isEmpty(), "old saves have no abandonment map");
        assertTrue(oldLoaded.peek(ALICE).completionActors.isEmpty(), "legacy completions have no reconstructed actor");
        assertTrue(oldLoaded.peek(ALICE).archivedQuestDefinitions.isEmpty(), "legacy saves have no archive map");
        assertTrue(oldLoaded.peek(ALICE).archivedQuestDeletedAt.isEmpty(), "legacy saves have no archive times");
    }
}