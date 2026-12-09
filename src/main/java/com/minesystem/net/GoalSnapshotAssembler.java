package com.minesystem.net;

/** Client-side, bounded reassembly of the latest server snapshot. Apply only complete snapshots. */
public final class GoalSnapshotAssembler {
    private String setId = "";
    private long latestRevision;
    private String[] parts;
    private int received;

    public void reset() {
        setId = "";
        latestRevision = 0;
        parts = null;
        received = 0;
    }

    /** Returns a complete JSON document once, or null while awaiting/ignoring fragments. */
    public String accept(GoalSyncPacket fragment, String expectedSetId) {
        if (expectedSetId == null || expectedSetId.isBlank()) return null;
        if (!expectedSetId.equals(setId)) {
            reset();
            setId = expectedSetId;
        }
        // Old-line replies must not consume the revision space of the selected line.
        if (!expectedSetId.equals(fragment.setId())) return null;
        if (fragment.revision() < latestRevision) return null;
        if (fragment.revision() > latestRevision) {
            latestRevision = fragment.revision();
            parts = new String[fragment.total()];
            received = 0;
        }
        if (parts == null || parts.length != fragment.total()) return null;
        String previous = parts[fragment.index()];
        if (previous != null) {
            if (!previous.equals(fragment.chunk())) {
                // A conflicting duplicate must never form a hybrid state.
                parts = null;
                received = 0;
            }
            return null;
        }
        parts[fragment.index()] = fragment.chunk();
        if (++received != parts.length) return null;
        StringBuilder whole = new StringBuilder();
        for (String part : parts) whole.append(part);
        parts = null;
        received = 0;
        return whole.toString();
    }
}
