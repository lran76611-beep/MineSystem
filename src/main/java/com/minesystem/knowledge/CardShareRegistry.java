package com.minesystem.knowledge;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/** Server-session memory only: chat links expire rather than becoming a second card database. */
public final class CardShareRegistry {
    public static final long LIFETIME_MS = 10 * 60_000L;
    public static final long COOLDOWN_MS = 3_000L;
    public static final int MAX_SHARES = 128;
    public static final int MAX_PER_PLAYER = 8;
    private final Map<UUID, Offer> offers = new LinkedHashMap<>();

    public record Offer(UUID token, UUID author, String json, String title, long createdAt) { }

    public Offer publish(UUID author, String json, long now) {
        if (author == null) throw new IllegalArgumentException("Missing player");
        String canonical = CardShareContent.canonical(json);
        KnowledgeCard card = CardShareContent.decode(canonical);
        prune(now);
        long own = offers.values().stream().filter(o -> o.author.equals(author)).count();
        boolean coolingDown = offers.values().stream().anyMatch(o -> o.author.equals(author)
                && now - o.createdAt < COOLDOWN_MS);
        if (own >= MAX_PER_PLAYER || offers.size() >= MAX_SHARES || coolingDown) return null;
        UUID token;
        do { token = UUID.randomUUID(); } while (offers.containsKey(token));
        Offer offer = new Offer(token, author, canonical, card.title, now);
        offers.put(token, offer);
        return offer;
    }

    public Offer find(UUID token, long now) {
        prune(now);
        return token == null ? null : offers.get(token);
    }

    public int size(long now) { prune(now); return offers.size(); }

    private void prune(long now) {
        offers.values().removeIf(o -> now < o.createdAt || now - o.createdAt >= LIFETIME_MS);
    }
}
