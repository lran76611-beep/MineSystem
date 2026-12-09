package com.minesystem.chat.reference;

import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Session-only, weakly held reference drafts scoped to conversation identity and history epoch. */
public final class ReferenceDrafts {
    public enum AddResult { ADDED, DUPLICATE, FULL }

    private static final ReferenceQueue<Object> STALE_OWNERS = new ReferenceQueue<>();
    private static final Map<IdentityReference, Draft> DRAFTS = new HashMap<>();

    private ReferenceDrafts() { }

    public static synchronized List<ChatReference> recall(Object conversation, long epoch) {
        if (conversation == null) return List.of();
        expungeStaleOwners();
        Draft draft = DRAFTS.get(new IdentityReference(conversation, null));
        if (draft == null) return List.of();
        if (draft.epoch != epoch) {
            DRAFTS.put(new IdentityReference(conversation, STALE_OWNERS), new Draft(epoch));
            return List.of();
        }
        return List.copyOf(draft.references);
    }

    public static synchronized AddResult add(Object conversation, long epoch, ChatReference reference) {
        Objects.requireNonNull(conversation, "conversation");
        Objects.requireNonNull(reference, "reference");
        expungeStaleOwners();
        IdentityReference lookup = new IdentityReference(conversation, null);
        Draft draft = DRAFTS.get(lookup);
        if (draft == null || draft.epoch != epoch) {
            draft = new Draft(epoch);
            DRAFTS.put(new IdentityReference(conversation, STALE_OWNERS), draft);
        }
        for (ChatReference current : draft.references) {
            if (current.identity().equals(reference.identity())) return AddResult.DUPLICATE;
        }
        if (draft.references.size() >= ChatReferences.MAX_REFERENCES) return AddResult.FULL;
        draft.references.add(reference);
        return AddResult.ADDED;
    }

    public static synchronized boolean remove(Object conversation, long epoch, String identity) {
        if (conversation == null || identity == null) return false;
        expungeStaleOwners();
        Draft draft = DRAFTS.get(new IdentityReference(conversation, null));
        if (draft == null) return false;
        if (draft.epoch != epoch) {
            DRAFTS.put(new IdentityReference(conversation, STALE_OWNERS), new Draft(epoch));
            return false;
        }
        return draft.references.removeIf(reference -> reference.identity().equals(identity));
    }

    public static synchronized void clear(Object conversation, long epoch) {
        if (conversation == null) return;
        expungeStaleOwners();
        IdentityReference lookup = new IdentityReference(conversation, null);
        Draft draft = DRAFTS.get(lookup);
        if (draft == null || draft.epoch != epoch) {
            DRAFTS.put(new IdentityReference(conversation, STALE_OWNERS), new Draft(epoch));
        } else {
            draft.references.clear();
        }
    }

    private static void expungeStaleOwners() {
        IdentityReference stale;
        while ((stale = (IdentityReference) STALE_OWNERS.poll()) != null) DRAFTS.remove(stale);
    }

    private static final class Draft {
        private final long epoch;
        private final List<ChatReference> references = new ArrayList<>();

        private Draft(long epoch) { this.epoch = epoch; }
    }

    /** Weak key whose equality is based on the referent's object identity, never equals(). */
    private static final class IdentityReference extends WeakReference<Object> {
        private final int hash;

        private IdentityReference(Object referent, ReferenceQueue<Object> queue) {
            super(referent, queue);
            hash = System.identityHashCode(referent);
        }

        @Override public int hashCode() { return hash; }

        @Override public boolean equals(Object other) {
            if (this == other) return true;
            if (!(other instanceof IdentityReference reference) || hash != reference.hash) return false;
            Object left = get();
            return left != null && left == reference.get();
        }
    }
}
