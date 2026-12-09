package com.minesystem.goals;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.minesystem.conditions.Checks;
import com.minesystem.conditions.ConditionEngine;
import com.google.gson.JsonObject;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Roadmap progress: which nodes are open, how far their conditions have got, and the one
 * rule that decides whether a node with several prerequisites is reachable.
 *
 * <p>{@code minRequired} was added for imported quest lines. A hand-written line wants all
 * prerequisites; a pack very often wants "any one of these", which FTB Quests writes as
 * {@code one_completed} and as a minimum dependency count. Without it those nodes would be
 * gated more tightly than the pack intended - or, worse, be unreachable.
 */
class GoalProgressTest {

    private static BaseGoal node(String id, String... requires) {
        BaseGoal goal = new BaseGoal();
        goal.id = id;
        goal.title = id;
        for (String required : requires) goal.requires.add(required);
        return goal;
    }

    private static GoalSet setOf(BaseGoal... nodes) {
        GoalSet set = new GoalSet();
        set.id = "test";
        for (BaseGoal goal : nodes) set.nodes.add(goal);
        return set;
    }

    @Test
    void aNodeOpensWhenAllOfItsPrerequisitesAreDone() {
        GoalSet set = setOf(node("a"), node("b", "a"), node("c", "a", "b"));
        GoalProgress progress = new GoalProgress("test");

        assertEquals(1, progress.available(set).size(), "only the root is open at the start");
        assertTrue(progress.available(set).contains(set.node("a")));
        progress.complete("a");
        assertTrue(progress.available(set).contains(set.node("b")));
        assertFalse(progress.available(set).contains(set.node("c")));
        progress.complete("b");
        assertTrue(progress.available(set).contains(set.node("c")));
    }

    @Test
    void oneCompletedOpensOnTheFirstOfThem() {
        // The imported shape: three routes into one node, any of which counts.
        BaseGoal joined = node("joined", "r1", "r2", "r3");
        joined.minRequired = 1;
        GoalSet set = setOf(node("r1"), node("r2"), node("r3"), joined);
        GoalProgress progress = new GoalProgress("test");

        assertFalse(progress.available(set).contains(joined));
        progress.complete("r2");
        assertTrue(progress.available(set).contains(joined), "any single prerequisite is enough");
    }

    @Test
    void aMinimumCountOpensOnExactlyThatMany() {
        BaseGoal joined = node("joined", "r1", "r2", "r3");
        joined.minRequired = 2;
        GoalSet set = setOf(node("r1"), node("r2"), node("r3"), joined);
        GoalProgress progress = new GoalProgress("test");

        progress.complete("r1");
        assertFalse(progress.available(set).contains(joined), "one of two is not enough");
        progress.complete("r3");
        assertTrue(progress.available(set).contains(joined));
    }

    @Test
    void aMinimumBeyondTheListMeansAll() {
        BaseGoal joined = node("joined", "r1", "r2");
        joined.minRequired = 9;
        assertEquals(2, joined.requiredCount());

        GoalSet set = setOf(node("r1"), node("r2"), joined);
        GoalProgress progress = new GoalProgress("test");
        progress.complete("r1");
        assertFalse(progress.available(set).contains(joined));
        progress.complete("r2");
        assertTrue(progress.available(set).contains(joined));
    }

    @Test
    void progressIsRecordedAndDroppedWhenTheNodeCompletes() {
        GoalSet set = setOf(node("a"));
        GoalProgress progress = new GoalProgress("test");

        assertEquals(0, progress.progressOf("a"));
        progress.setProgress("a", 32);
        assertEquals(32, progress.progressOf("a"));
        // A completed node carries no half-finished number: completion is its own state.
        progress.complete("a");
        assertEquals(0, progress.progressOf("a"));
        assertTrue(progress.isCompleted("a"));
        assertEquals(1, progress.completedCount());
    }

    @Test
    void aKillOrPlaceNodeIsRecognisedAsObjective() {
        // The regression: kill and place were declared objective and then always answered
        // false - the comment said "handled by their respective events", and no such event
        // existed. Detection now goes through the engine, so these must be checkable kinds.
        for (String type : new String[]{Checks.KILL, Checks.PLACE, Checks.VISIT,
                Checks.COLLECT, Checks.CRAFT, Checks.SMELT, Checks.ADVANCEMENT}) {
            BaseGoal goal = node("x");
            goal.completion.type = type;
            goal.completion.target = "minecraft:zombie";
            assertTrue(goal.completion.isObjective(), type + " must be objective");
            assertTrue(goal.completion.isManual() == false);
            assertEquals(type, goal.completion.conditionType());
            assertEquals(1, goal.completion.conditionAmount());
        }
        BaseGoal manual = node("y");
        manual.completion.type = "manual";
        assertFalse(manual.completion.isObjective());
        assertTrue(manual.completion.isManual());
    }

    @Test
    void aCounterNodeCanOnlyBeAdvancedByItsEvent() {
        // The end-to-end rule for a kill node, stated where it can be seen: a poll cannot
        // move it, an event can, and the amount decides when it is done.
        BaseGoal goal = node("hunt");
        goal.completion.type = Checks.KILL;
        goal.completion.target = "minecraft:zombie";
        goal.completion.amount = 3;

        assertFalse(ConditionEngine.worthPolling(goal.completion.type));
        assertTrue(ConditionEngine.wantsEvent(goal.completion.type));

        long progress = 0;
        progress = ConditionEngine.merge(Checks.KILL, progress, 500, 1);
        assertEquals(1, progress, "the inventory has nothing to say about kills");
        assertFalse(ConditionEngine.satisfied(Checks.KILL, 3, progress));
        progress = ConditionEngine.merge(Checks.KILL, progress, 0, 2);
        assertTrue(ConditionEngine.satisfied(Checks.KILL, 3, progress));
    }

    @Test
    void rewardClaimStateIsPerSaveAndSurvivesAReload() {
        // A goal set is a shared, read-only file serving every save, so "already paid" cannot
        // live on the node - it is per save, next to the completion it belongs to.
        GoalProgress progress = new GoalProgress("test");
        assertFalse(progress.isRewardClaimed("node", "r1"));
        progress.markRewardClaimed("node", "r1");
        assertTrue(progress.isRewardClaimed("node", "r1"));
        assertFalse(progress.isRewardClaimed("node", "r2"), "another reward is its own debt");
        assertFalse(progress.isRewardClaimed("other_node", "r1"));

        GoalProgress restored = GoalProgress.fromJson(progress.toJson());
        assertTrue(restored.isRewardClaimed("node", "r1"));
        assertFalse(restored.isRewardClaimed("node", "r2"));
    }

    @Test
    void aRewardBelongsToOneNodeOfOneSave() {
        // Two saves of the same pack each have their own GoalProgress, so a payout in one
        // cannot mark the other as paid.
        GoalProgress first = new GoalProgress("test");
        GoalProgress second = new GoalProgress("test");
        first.markRewardClaimed("node", "r1");
        assertTrue(first.isRewardClaimed("node", "r1"));
        assertFalse(second.isRewardClaimed("node", "r1"));
    }

    @Test
    void progressSurvivesAJsonRoundTrip() {
        GoalProgress progress = new GoalProgress("survival");
        progress.setProgress("mine_stone", 32);
        progress.complete("punch_wood");
        progress.recordCompletionActor("punch_wood", "Alice");
        progress.recordCompletionActor("incomplete", "Mallory");
        progress.chooseBranch("tool", "stone_tools");

        JsonObject json = progress.toJson();
        GoalProgress restored = GoalProgress.fromJson(json);
        assertEquals("survival", restored.goalSetId);
        assertEquals(32, restored.progressOf("mine_stone"));
        assertTrue(restored.isCompleted("punch_wood"));
        assertEquals("stone_tools", restored.chosen("tool"));
        assertEquals("Alice", restored.completionActor("punch_wood"));
        assertEquals("", restored.completionActor("incomplete"));
    }


    @Test
    void historicalCompletionWithoutActorStaysUnattributed() {
        JsonObject legacy = new GoalProgress("old").toJson();
        com.google.gson.JsonArray completed = new com.google.gson.JsonArray();
        completed.add("old-node");
        legacy.add("completed", completed);

        GoalProgress restored = GoalProgress.fromJson(legacy);

        assertTrue(restored.isCompleted("old-node"));
        assertEquals("", restored.completionActor("old-node"));
    }

    @Test
    void aMalformedProgressValueDoesNotTakeTheFileDown() {
        // Progress files are hand-editable, and one bad value must not cost the whole
        // roadmap its history.
        JsonObject json = new GoalProgress("test").toJson();
        JsonObject progress = new JsonObject();
        progress.addProperty("good", 5);
        progress.addProperty("bad", "many");
        json.add("progress", progress);

        GoalProgress restored = GoalProgress.fromJson(json);
        assertEquals(5, restored.progressOf("good"));
        assertEquals(0, restored.progressOf("bad"));
    }

    @Test
    void theStateIsSharedButNotConcurrentlyMutated() throws Exception {
        // Detection runs on the render thread and on the server thread, and both reach these sets
        // through GoalTracker.apply. Unsynchronised, that is the same failure that already crashed
        // the game once on a shared map (Targets.passCounts) - it only needs the two threads to
        // touch one node close together.
        //
        // Checked deterministically rather than by racing: hold the monitor, confirm the other
        // thread cannot get in, release it, and confirm it then completes. A test that merely
        // hammered both threads would pass on a fast machine even with the bug present.
        GoalProgress progress = new GoalProgress("test");
        CountDownLatch holding = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(1);

        Thread other = new Thread(() -> {
            holding.countDown();
            progress.complete("node1");
            progress.setProgress("node2", 7);
            progress.markRewardClaimed("node2", "r1");
            done.countDown();
        }, "test-writer");

        synchronized (progress) {
            other.start();
            assertTrue(holding.await(5, TimeUnit.SECONDS), "the other thread must start");
            // While this thread holds the monitor, none of those writes may land.
            assertFalse(done.await(300, TimeUnit.MILLISECONDS),
                    "a writer must not mutate the progress sets while the lock is held");
            assertFalse(progress.isCompleted("node1"), "and nothing is visible yet");
            assertEquals(0, progress.progressOf("node2"));
        }

        assertTrue(done.await(5, TimeUnit.SECONDS), "the writer must finish once the lock is free");
        assertEquals(7, progress.progressOf("node2"));
        assertTrue(progress.isCompleted("node1"));
        assertTrue(progress.isRewardClaimed("node2", "r1"));
    }

    @Test
    void concurrentWritersDoNotCorruptTheSets() throws Exception {
        // Every operation from several threads at once, which is the shape the crash had: a
        // LinkedHashMap rehashing while another thread iterates it throws. The point is less the
        // final numbers than that nothing throws and the maps stay well formed.
        GoalProgress progress = new GoalProgress("test");
        int threads = 4;
        int each = 250;
        CountDownLatch start = new CountDownLatch(1);
        List<Thread> workers = new ArrayList<>();
        java.util.concurrent.atomic.AtomicReference<Throwable> failure =
                new java.util.concurrent.atomic.AtomicReference<>();

        for (int t = 0; t < threads; t++) {
            final int id = t;
            Thread worker = new Thread(() -> {
                try {
                    start.await(5, TimeUnit.SECONDS);
                    for (int i = 0; i < each; i++) {
                        progress.setProgress("n" + id + "_" + i, i);
                        progress.complete("c" + id + "_" + i);
                        progress.toJson();
                        progress.isCompleted("c" + id + "_" + i);
                        progress.completionPercent(new GoalSet());
                    }
                } catch (Throwable thrown) {
                    failure.compareAndSet(null, thrown);
                }
            }, "test-worker-" + t);
            worker.start();
            workers.add(worker);
        }
        start.countDown();
        for (Thread worker : workers) worker.join(15000);

        assertNull(failure.get(), "no operation may throw under concurrent writers: " + failure.get());
        for (int t = 0; t < threads; t++) {
            for (int i = 0; i < each; i++) {
                assertTrue(progress.isCompleted("c" + t + "_" + i), "c" + t + "_" + i);
                assertEquals(i, progress.progressOf("n" + t + "_" + i));
            }
        }
        // Counted without going through the lock-free field directly, so this assertion also
        // exercises the guarded read path.
        int completedSeen = 0;
        for (int t = 0; t < threads; t++) {
            for (int i = 0; i < each; i++) {
                if (progress.isCompleted("c" + t + "_" + i)) completedSeen++;
            }
        }
        assertEquals(threads * each, completedSeen, "every completion must be readable exactly once");
    }
    @Test
    void onlyOneConcurrentCallerWinsTheCompletionTransition() throws Exception {
        GoalProgress progress = new GoalProgress("test");
        CountDownLatch start = new CountDownLatch(1);
        java.util.concurrent.atomic.AtomicInteger winners = new AtomicInteger();
        List<Thread> workers = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            Thread worker = new Thread(() -> {
                try {
                    start.await(5, TimeUnit.SECONDS);
                    if (progress.completeIfFirst("same")) winners.incrementAndGet();
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
            });
            worker.start();
            workers.add(worker);
        }
        start.countDown();
        for (Thread worker : workers) worker.join(5000);

        assertEquals(1, winners.get());
        assertTrue(progress.isCompleted("same"));
    }
}