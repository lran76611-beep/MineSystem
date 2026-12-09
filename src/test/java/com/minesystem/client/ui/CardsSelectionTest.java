package com.minesystem.client.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.minesystem.knowledge.KnowledgeCard;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Which card the library shows in its detail pane, across the cases deletion creates.
 *
 * <p>The reported fault: deleting a card left the removed card's details on the right. The
 * cause was control flow — the detail pane was cleared only after the "no cards left" branch
 * had already returned — so the rule that matters is "an empty result means nothing is
 * selected", and it is pinned here rather than left to the renderer's branch order.
 *
 * <p>Returning null for an empty result is the signal to clear; keeping the old id would
 * leave a deleted card on screen.
 */
class CardsSelectionTest {

    private static KnowledgeCard card(String id) {
        KnowledgeCard c = new KnowledgeCard();
        c.id = id;
        c.title = id;
        return c;
    }

    @Test
    void deletingTheLastCardSelectsNothing() {
        // The reported case: the list is now empty, so nothing may stay selected.
        assertNull(AisysCardsUi.resolveSelection("card-1", List.of()),
                "an emptied library must select nothing, or the deleted card stays on screen");
    }

    @Test
    void deletingAMiddleCardFallsBackToTheFirstRemaining() {
        // The deleted id is gone from the results, so the pane must move to a live card
        // rather than show a card that no longer exists.
        assertEquals("card-2",
                AisysCardsUi.resolveSelection("card-1", List.of(card("card-2"), card("card-3"))));
    }

    @Test
    void anExistingSelectionIsKept() {
        // Re-rendering (typing in the search box, deleting something else) must not move the
        // pane off what the player is reading.
        assertEquals("card-2",
                AisysCardsUi.resolveSelection("card-2",
                        List.of(card("card-1"), card("card-2"), card("card-3"))));
    }

    @Test
    void aFreshListWithNoSelectionPicksTheFirst() {
        assertEquals("card-1", AisysCardsUi.resolveSelection(null, List.of(card("card-1"))));
    }

    @Test
    void anEmptySelectionOnAnEmptyListStaysNull() {
        assertNull(AisysCardsUi.resolveSelection(null, List.of()));
        assertNull(AisysCardsUi.resolveSelection("card-1", null));
    }

    @Test
    void aSelectionThatSurvivesAFilterIsKept() {
        // A search narrows the list; if the shown card still matches, stay on it.
        assertEquals("card-7",
                AisysCardsUi.resolveSelection("card-7", List.of(card("card-7"))));
    }
}
