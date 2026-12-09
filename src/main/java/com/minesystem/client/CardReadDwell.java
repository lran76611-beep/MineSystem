package com.minesystem.client;

import java.util.Objects;

/** Reading belongs to a displayed revision, not merely to a selected library id. */
final class CardReadDwell {
    private String id;
    private long revision;
    private long since;

    void observe(String displayedId, long displayedRevision, long now) {
        if (displayedId == null || !Objects.equals(id, displayedId) || revision != displayedRevision
                || now < since) {
            id = displayedId;
            revision = displayedRevision;
            since = now;
        }
    }

    boolean ready(String currentId, long currentRevision, long now) {
        return id != null && id.equals(currentId) && revision == currentRevision
                && now >= since && now - since >= AisysCardsScreen.READ_DWELL_MS;
    }

    void reset() {
        id = null;
        revision = 0L;
        since = 0L;
    }
}
