package com.minesystem.recognize;

import com.minesystem.affinity.Affinity;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The recognizer contract, which the gameplay hooks depend on but cannot easily be
 * exercised through Forge events in a unit test.
 *
 * <p>The cases here are the ones that would be silent in production: a recognizer
 * throwing would take out every later recognizer, and a recognition after the first
 * would be dropped without anyone noticing.
 */
class RecognitionRegistryTest {

    @AfterEach
    void tearDown() {
        RecognitionRegistry.reset();
    }

    @Test
    void firstMatchWins() {
        AtomicInteger secondCalled = new AtomicInteger();
        RecognitionRegistry.register("a", event -> Recognition.note("t", "a", "", "a"));
        RecognitionRegistry.register("b", event -> {
            secondCalled.incrementAndGet();
            return Recognition.note("t", "b", "", "b");
        });

        // No companion state is bound in a test, so the recognition cannot be
        // applied; what matters is that the first match ends the search.
        RecognitionRegistry.handle(new Object());
        assertEquals(0, secondCalled.get(),
                "once a recognizer matches, later ones must not be consulted");
    }

    @Test
    void aThrowingRecognizerDoesNotStopTheOthers() {
        AtomicInteger reachedSecond = new AtomicInteger();
        RecognitionRegistry.register("broken", event -> {
            throw new IllegalStateException("boom");
        });
        RecognitionRegistry.register("healthy", event -> {
            reachedSecond.incrementAndGet();
            return null;
        });

        RecognitionRegistry.handle(new Object());
        assertEquals(1, reachedSecond.get(),
                "a broken recognizer must not prevent later ones from being consulted");
    }

    @Test
    void duplicateIdsAreRejected() {
        // size() loads the built-ins first, so measure the delta rather than a total.
        int before = RecognitionRegistry.size();
        RecognitionRegistry.register("same", event -> null);
        RecognitionRegistry.register("same", event -> Recognition.note("t", "s", "", "n"));
        assertEquals(before + 1, RecognitionRegistry.size(),
                "registering the same id twice must keep only the first");
    }

    @Test
    void recognitionCarriesAffinityAndExpression() {
        Recognition recognition = Recognition
                .note("first_craft", "minecraft:diamond", "钻石", "第一次合成 钻石")
                .withRegard(3)
                .withExpression("smile");

        assertEquals(3, recognition.affinity().get(Affinity.REGARD));
        assertEquals("smile", recognition.expression());
        assertEquals("first_craft", recognition.type());
        assertNotNull(recognition.narration());
        // A note with no affinity is legal and common.
        assertTrue(Recognition.note("death", "now", "creeper", "死了").affinity().isEmpty());
    }

    @Test
    void onceSurvivesFluentChaining() {
        // withOnce is applied last in real recognizers, so the earlier fluent calls
        // must not quietly drop the flag.
        Recognition recognition = Recognition
                .note("milestone", "minecraft:ender_dragon", "击败 末影龙", "击败了末影龙")
                .withRegard(8)
                .withOnce();
        assertTrue(recognition.once());
        assertEquals(8, recognition.affinity().get(Affinity.REGARD));

        // And a chain that sets it first must keep it through later calls.
        assertTrue(Recognition.note("milestone", "s", "", "n").withOnce().withExpression("smile").once());
    }
    @Test
    void firstFactKindsUseStableIdsEvenWhenRecognitionIsNotMarkedOnce() {
        Recognition craft = Recognition.note("first_craft", "minecraft:stick", "木棍", "第一次合成")
                .withRegard(1);
        Recognition dimension = Recognition.note("first_dimension", "minecraft:the_nether", "下界", "第一次进入")
                .withAffinity(Affinity.CURIOSITY, 4);
        Recognition boss = Recognition.note("milestone", "minecraft:ender_dragon", "", "击败龙")
                .withRegard(8).withOnce();

        assertTrue(RecognitionRegistry.isFirstFact(craft));
        assertTrue(RecognitionRegistry.isFirstFact(dimension));
        assertTrue(RecognitionRegistry.isFirstFact(boss));
        assertEquals(RecognitionRegistry.eventIdFor(craft), RecognitionRegistry.eventIdFor(craft));
        assertEquals(RecognitionRegistry.eventIdFor(dimension), RecognitionRegistry.eventIdFor(dimension));
        assertEquals(RecognitionRegistry.eventIdFor(boss), RecognitionRegistry.eventIdFor(boss));
    }
}
