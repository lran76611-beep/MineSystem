package com.minesystem.affinity;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Pure session tracker for checking whether the player heeded an actual delivered proactive
 * survival warning within a short window, without relying on automatic task planning.
 */
public final class WarningFollowThrough {

    /** Follow-through window after a proactive warning is delivered (5 minutes). */
    public static final long WINDOW_MS = 5 * 60_000L;

    public enum Kind {
        LOW_HEALTH("low_health", "听从了低血量提醒，及时把状态补回来了"),
        LOW_HUNGER("low_hunger", "听从了饥饿提醒，及时吃东西补上了体力"),
        LOW_DURABILITY("low_durability", "听从了工具耐久提醒，及时换下或修好了工具"),
        NIGHTFALL("nightfall", "听从了入夜提醒，及时回到了安全照明处或休息");

        private final String key;
        private final String reason;

        Kind(String key, String reason) {
            this.key = key;
            this.reason = reason;
        }

        public String key() { return key; }
        public String reason() { return reason; }

        /** Maps an environment proactive observation back to its trackable warning kind, or null. */
        public static Kind fromObservation(String trigger, String observation) {
            if (!"environment".equals(trigger) || observation == null) return null;
            return switch (observation) {
                case "玩家的血量很低" -> LOW_HEALTH;
                case "玩家有些饿了" -> LOW_HUNGER;
                case "玩家手里正在用的工具快坏了" -> LOW_DURABILITY;
                case "天黑了" -> NIGHTFALL;
                default -> null;
            };
        }
    }

    /** Lightweight client-sampled player survival state; zero Minecraft class dependencies. */
    public record Snapshot(
            boolean alive,
            float health,
            float maxHealth,
            int foodLevel,
            String mainHandItemId,
            int mainHandDamage,
            int mainHandMaxDamage,
            boolean mainHandDamageable,
            boolean warnedToolSafelyStowed,
            boolean sleeping,
            int blockLight) {
        public Snapshot {
            mainHandItemId = mainHandItemId == null ? "" : mainHandItemId;
        }
    }

    private record PendingWarning(
            Kind kind,
            long at,
            float healthAtWarning,
            int foodAtWarning,
            String toolItemId,
            int toolDamageAtWarning,
            int toolMaxDamageAtWarning) { }

    private final Map<Kind, PendingWarning> pending = new LinkedHashMap<>();

    /** Records a delivered survival warning; ignores warnings whose risk was already resolved. */
    public synchronized void recordPublishedWarning(Kind kind, Snapshot atWarning, long now) {
        if (kind == null || atWarning == null || !atWarning.alive() || now <= 0L) return;
        prune(now);
        if (kind == Kind.NIGHTFALL && (atWarning.sleeping() || atWarning.blockLight() >= 8)) {
            return;
        }
        if (kind == Kind.LOW_DURABILITY
                && (!atWarning.mainHandDamageable() || atWarning.mainHandItemId().isBlank()
                || atWarning.mainHandMaxDamage() <= 0)) {
            return;
        }
        pending.put(kind, new PendingWarning(
                kind,
                now,
                atWarning.health(),
                atWarning.foodLevel(),
                atWarning.mainHandItemId(),
                atWarning.mainHandDamage(),
                atWarning.mainHandMaxDamage()));
    }

    /** Returns the item ID of an active low-durability warning so the caller can check if stowed safely. */
    public synchronized String pendingDurabilityItemId() {
        PendingWarning warning = pending.get(Kind.LOW_DURABILITY);
        return warning == null ? "" : warning.toolItemId();
    }

    /** Returns the recorded damage of an active low-durability warning, or -1 if none. */
    public synchronized int pendingDurabilityDamage() {
        PendingWarning warning = pending.get(Kind.LOW_DURABILITY);
        return warning == null ? -1 : warning.toolDamageAtWarning();
    }

    public synchronized boolean hasPending() {
        return !pending.isEmpty();
    }

    /**
     * Evaluates active warnings against the player's current snapshot. Dying clears all pending
     * warnings without reward; heeding a warning consumes it and returns one TRUST +1 event.
     */
    public synchronized List<AffinityEvent> pollFollowThrough(Snapshot current, long now, LocalDate day) {
        if (pending.isEmpty() || current == null || day == null || now <= 0L) return List.of();
        if (!current.alive()) {
            pending.clear();
            return List.of();
        }
        prune(now);
        if (pending.isEmpty()) return List.of();
        List<AffinityEvent> events = new ArrayList<>();
        List<Kind> completed = new ArrayList<>();
        for (PendingWarning warning : pending.values()) {
            if (isHeeded(warning, current)) {
                completed.add(warning.kind());
                events.add(new AffinityEvent(
                        "warning-heeded:" + warning.kind().key() + ":" + day,
                        AffinityPolicy.SOURCE_GAMEPLAY,
                        Affinity.TRUST,
                        1,
                        warning.kind().reason()));
            }
        }
        for (Kind kind : completed) pending.remove(kind);
        return events;
    }

    public synchronized void reset() {
        pending.clear();
    }

    private void prune(long now) {
        pending.values().removeIf(w -> w == null || now < w.at() || now - w.at() > WINDOW_MS);
    }

    private static boolean isHeeded(PendingWarning warning, Snapshot current) {
        return switch (warning.kind()) {
            case LOW_HEALTH -> current.maxHealth() > 0f
                    && (current.health() >= Math.min(current.maxHealth(),
                            warning.healthAtWarning() + Math.max(4.0f, current.maxHealth() * 0.25f))
                    || current.health() >= current.maxHealth() * 0.70f);
            case LOW_HUNGER -> current.foodLevel() >= Math.min(20, warning.foodAtWarning() + 6)
                    || current.foodLevel() >= 16;
            case LOW_DURABILITY -> isDurabilityHeeded(warning, current);
            case NIGHTFALL -> current.sleeping() || current.blockLight() >= 8;
        };
    }

    private static boolean isDurabilityHeeded(PendingWarning warning, Snapshot current) {
        boolean sameToolHeld = current.mainHandDamageable()
                && warning.toolItemId().equals(current.mainHandItemId())
                && current.mainHandMaxDamage() > 0;
        if (sameToolHeld) {
            int repairedBy = warning.toolDamageAtWarning() - current.mainHandDamage();
            int remaining = current.mainHandMaxDamage() - current.mainHandDamage();
            return repairedBy >= Math.max(5, current.mainHandMaxDamage() / 5)
                    || remaining > Math.max(10, current.mainHandMaxDamage() / 4);
        }
        if (current.mainHandDamageable() && current.mainHandMaxDamage() > 0) {
            int remaining = current.mainHandMaxDamage() - current.mainHandDamage();
            if (remaining > Math.max(10, current.mainHandMaxDamage() / 4)) return true;
        }
        return current.warnedToolSafelyStowed();
    }
}
