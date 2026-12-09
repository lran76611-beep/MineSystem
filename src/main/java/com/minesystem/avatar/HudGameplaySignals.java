package com.minesystem.avatar;

/** Presentation-only observations; never evidence for task progress or settlement. */
public final class HudGameplaySignals {
    public static final int COMBAT_QUIET_TICKS = 100;
    public record Frame(boolean hold, boolean lowHealthAlert) { }

    private Object owner;
    private Object player;
    private long epoch;
    private int lastTick;
    private int lastIncoming;
    private int lastOutgoing;
    private float lastHealth;
    private long holdUntil;
    private boolean lowHealth;

    public Frame observe(Object session, long historyEpoch, Object currentPlayer, int tick,
                         int incomingHit, int outgoingHit, float health, float maxHealth, boolean alive) {
        if (session == null || currentPlayer == null || !alive || !Float.isFinite(health)
                || !Float.isFinite(maxHealth) || maxHealth <= 0 || health <= 0) {
            reset();
            return new Frame(false, false);
        }
        boolean low = health <= maxHealth * 0.25f;
        if (owner != session || player != currentPlayer || epoch != historyEpoch || tick < lastTick) {
            owner = session;
            player = currentPlayer;
            epoch = historyEpoch;
            lastTick = tick;
            lastIncoming = incomingHit;
            lastOutgoing = outgoingHit;
            lastHealth = health;
            lowHealth = low;
            holdUntil = 0;
            // Joining or rebinding does not replay a historical fight or danger notice.
            return new Frame(false, false);
        }
        boolean damaged = health < lastHealth;
        boolean hit = freshHit(incomingHit, lastIncoming, tick) || freshHit(outgoingHit, lastOutgoing, tick);
        if (damaged || hit) holdUntil = (long) tick + COMBAT_QUIET_TICKS;
        boolean alert = damaged && low && !lowHealth;
        lastTick = tick;
        lastIncoming = incomingHit;
        lastOutgoing = outgoingHit;
        lastHealth = health;
        lowHealth = low;
        return new Frame(tick < holdUntil, alert);
    }

    private static boolean freshHit(int stamp, int previous, int tick) {
        return stamp != previous && stamp > 0 && stamp <= tick && (long) tick - stamp <= COMBAT_QUIET_TICKS;
    }

    public void reset() {
        owner = null;
        player = null;
        epoch = 0;
        lastTick = lastIncoming = lastOutgoing = 0;
        lastHealth = 0;
        holdUntil = 0;
        lowHealth = false;
    }
}
