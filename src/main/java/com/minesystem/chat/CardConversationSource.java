package com.minesystem.chat;

import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;

/** Explicit source lookup scans bounded disk pages, without expanding either live projection. */
public final class CardConversationSource {
    public record Located(ChatStore conversation, ChatStore.DisplayPage page, long epoch) {
        public boolean isCurrent(ChatStore store) {
            return store != null && store == conversation && store.historyEpoch() == epoch;
        }
    }

    private CardConversationSource() { }

    /** Returns null for a missing/cancelled source; caller distinguishes cancellation by its token. */
    public static Located find(ChatStore store, String cardId, BooleanSupplier cancelled) {
        if (store == null || cardId == null || cardId.isBlank()) return null;
        long epoch = store.historyEpoch();
        long before = 0L;
        List<JsonObject> newer = List.of();
        while (!cancelled.getAsBoolean() && store.historyEpoch() == epoch) {
            ChatStore.DisplayPage page = store.readDisplayPage(before);
            if (contains(page.messages(), cardId)) {
                // Keep neighbouring context when a tool/card batch crossed a page boundary.
                ChatStore.DisplayPage older = page.hasOlder()
                        ? store.readDisplayPage(page.beforeOffset()) : null;
                if (cancelled.getAsBoolean() || store.historyEpoch() != epoch) return null;
                List<JsonObject> context = new ArrayList<>();
                if (older != null) context.addAll(older.messages());
                context.addAll(page.messages());
                context.addAll(newer);
                return new Located(store, new ChatStore.DisplayPage(context,
                        older == null ? page.beforeOffset() : older.beforeOffset(),
                        older == null ? page.hasOlder() : older.hasOlder()), epoch);
            }
            if (!page.hasOlder() || page.beforeOffset() <= 0
                    || (before > 0 && page.beforeOffset() >= before)) return null;
            newer = page.messages();
            before = page.beforeOffset();
        }
        return null;
    }

    private static boolean contains(List<JsonObject> rows, String cardId) {
        for (JsonObject row : rows) {
            if (!row.has("role") || !row.has("_card")) continue;
            try {
                if ("card".equals(row.get("role").getAsString())
                        && cardId.equals(row.get("_card").getAsString())) return true;
            } catch (RuntimeException ignored) {
                // A damaged old record cannot become a source merely by naming an id.
            }
        }
        return false;
    }
}
