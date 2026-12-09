package com.minesystem.chat.reference;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ReferenceDraftsTest {
    private static ChatReference reference(int index) {
        return ChatReference.of(ChatReference.Kind.CARD, "card-" + index, "library", "卡片 " + index, "");
    }

    @Test
    void draftsAreIsolatedByObjectIdentityEvenWhenOwnersCompareEqual() {
        EqualOwner first = new EqualOwner();
        EqualOwner second = new EqualOwner();
        assertEquals(ReferenceDrafts.AddResult.ADDED, ReferenceDrafts.add(first, 3, reference(1)));
        assertEquals(ReferenceDrafts.AddResult.ADDED, ReferenceDrafts.add(second, 3, reference(2)));
        assertEquals(List.of(reference(1)), ReferenceDrafts.recall(first, 3));
        assertEquals(List.of(reference(2)), ReferenceDrafts.recall(second, 3));
        ReferenceDrafts.clear(first, 3);
        ReferenceDrafts.clear(second, 3);
    }

    @Test
    void epochChangeDeduplicatesAndReturnsDefensiveCopies() {
        Object owner = new Object();
        ChatReference ref = reference(10);
        assertEquals(ReferenceDrafts.AddResult.ADDED, ReferenceDrafts.add(owner, 1, ref));
        assertEquals(ReferenceDrafts.AddResult.DUPLICATE, ReferenceDrafts.add(owner, 1, ref));
        List<ChatReference> remembered = ReferenceDrafts.recall(owner, 1);
        assertThrows(UnsupportedOperationException.class, () -> remembered.add(reference(11)));
        assertTrue(ReferenceDrafts.recall(owner, 2).isEmpty(), "a new epoch discards previous drafts");
        assertTrue(ReferenceDrafts.recall(owner, 2).isEmpty());
        assertEquals(ReferenceDrafts.AddResult.ADDED, ReferenceDrafts.add(owner, 2, reference(11)));
        assertEquals(List.of(reference(11)), ReferenceDrafts.recall(owner, 2));
        ReferenceDrafts.clear(owner, 2);
    }

    @Test
    void enforcesLimitAndSupportsRemoveClearAndNullOwner() {
        Object owner = new Object();
        ReferenceDrafts.clear(owner, 9);
        for (int i = 0; i < ChatReferences.MAX_REFERENCES; i++)
            assertEquals(ReferenceDrafts.AddResult.ADDED, ReferenceDrafts.add(owner, 9, reference(i)));
        assertEquals(ReferenceDrafts.AddResult.FULL,
                ReferenceDrafts.add(owner, 9, reference(ChatReferences.MAX_REFERENCES)));
        assertTrue(ReferenceDrafts.remove(owner, 9, reference(3).identity()));
        assertEquals(ReferenceDrafts.AddResult.ADDED,
                ReferenceDrafts.add(owner, 9, reference(ChatReferences.MAX_REFERENCES)));
        assertEquals(ChatReferences.MAX_REFERENCES, ReferenceDrafts.recall(owner, 9).size());
        ReferenceDrafts.clear(owner, 9);
        assertTrue(ReferenceDrafts.recall(owner, 9).isEmpty());

        assertTrue(ReferenceDrafts.recall(null, 9).isEmpty());
        ReferenceDrafts.clear(null, 9);
        assertThrows(NullPointerException.class, () -> ReferenceDrafts.add(null, 9, reference(90)));
        assertFalse(ReferenceDrafts.remove(null, 9, reference(90).identity()));
    }

    private static final class EqualOwner {
        @Override public boolean equals(Object other) { return other instanceof EqualOwner; }
        @Override public int hashCode() { return 1; }
    }
}
