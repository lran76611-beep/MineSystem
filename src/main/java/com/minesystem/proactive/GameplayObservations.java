package com.minesystem.proactive;

import java.util.Objects;

/** Client observations are transient facts, never goal or reward evidence. */
final class GameplayObservations {
    static final long TTL_MS = 60_000;
    private Object session;
    private boolean dead;
    private String pending;
    private long observedAt;

    void observe(Object identity, boolean isDead, String location, long now) {
        if (!Objects.equals(session, identity)) {
            reset();
            session = identity;
        }
        if (identity == null) return;
        if (isDead && !dead) {
            pending = "当前玩家刚刚死亡，位置：" + location
                    + "。死因与物品掉落情况尚未确认；这不是目标完成或奖励领取证据。";
            observedAt = now;
        }
        dead = isDead;
    }

    String take(long now) {
        String result = pending;
        pending = null;
        return now - observedAt <= TTL_MS ? result : null;
    }

    long remainingTtl(long now) { return Math.max(0, TTL_MS - (now - observedAt)); }

    void reset() {
        session = null;
        dead = false;
        pending = null;
        observedAt = 0;
    }
}
