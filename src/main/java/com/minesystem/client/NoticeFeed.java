package com.minesystem.client;

import com.minesystem.config.AisysConfig;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;

/**
 * The HUD notice dock's session list: quests and goals that were completed, goals that unlocked, and
 * rewards that could not be handed over. Knowledge cards are not kept here - their unread state is the
 * card store's.
 *
 * <p>Design: docs/DESIGN_HUD_NOTICE_DOCK.html. While the dock is on screen, these events go to it instead
 * of the vanilla chat bar ({@link #routesToHud}); with the dock switched off or the HUD hidden they keep
 * their chat lines. The list lives for the session only: completions are recorded on the quest and goal
 * pages for good, and the dock only says what just happened.
 *
 * <p>Thread-safe: events arrive from the client thread and from the agent thread (a goal completed by a
 * tool call), and the dock reads on the client thread.
 */
public final class NoticeFeed {
    /** What a notice is about. {@code WARN} is a reward that did not arrive. */
    public enum Kind { QUEST, GOAL, WARN }

    /**
     * One notice.
     *
     * @param owner     the panel command of what it is about, used to attach a later reward to it
     * @param unlocked  goals that unlocked along with it (or, for an unlock-only notice, the count)
     * @param lineDone  the goal completed its whole goal line
     * @param unlockOnly an unlock with no completion to ride on
     */
    public record Item(long serial, Kind kind, String owner, String panel, String target, String goalSetId,
                       String title, String detail, List<String> rewards, int unlocked, boolean lineDone,
                       boolean unlockOnly, long at, boolean needsClaim) {
        public Item(long serial, Kind kind, String owner, String panel, String target, String goalSetId,
                    String title, String detail, List<String> rewards, int unlocked, boolean lineDone,
                    boolean unlockOnly, long at) {
            this(serial, kind, owner, panel, target, goalSetId, title, detail, rewards, unlocked, lineDone,
                    unlockOnly, at, false);
        }

        public Item {
            owner = owner == null ? "" : owner;
            panel = panel == null ? "" : panel;
            target = target == null ? "" : target;
            goalSetId = goalSetId == null ? "" : goalSetId;
            title = title == null ? "" : title;
            detail = detail == null ? "" : detail;
            rewards = rewards == null ? List.of() : List.copyOf(rewards);
        }

        Item withReward(String reward) {
            List<String> next = new ArrayList<>(rewards);
            if (reward != null && !reward.isBlank() && !next.contains(reward)) next.add(reward);
            return new Item(serial, kind, owner, panel, target, goalSetId, title, detail, next, unlocked, lineDone,
                    unlockOnly, at, needsClaim);
        }

        Item withUnlocked(int more) {
            return new Item(serial, kind, owner, panel, target, goalSetId, title, detail, rewards,
                    unlocked + Math.max(0, more), lineDone, unlockOnly, at, needsClaim);
        }

        Item withCompletion(String panel, String target, String goalSetId, String title, String detail,
                            boolean lineDone, boolean needsClaim) {
            return new Item(serial, kind, owner,
                    panel != null && !panel.isBlank() ? panel : this.panel,
                    target != null && !target.isBlank() ? target : this.target,
                    goalSetId != null && !goalSetId.isBlank() ? goalSetId : this.goalSetId,
                    title != null && !title.isBlank() ? title : this.title,
                    detail != null && !detail.isBlank() ? detail : this.detail,
                    rewards, unlocked, this.lineDone || lineDone, false, at, this.needsClaim || needsClaim);
        }
    }

    /** Most notices kept; the oldest go first. */
    static final int MAX_ITEMS = 40;
    /** A reward this soon after its quest or goal rides on that notice. */
    static final long REWARD_WINDOW_MS = 60_000L;
    /** Unlocks this soon after a goal completion ride on that notice. */
    static final long UNLOCK_WINDOW_MS = 15_000L;
    /** How long the dock's heartbeat counts as "on screen". */
    static final long HEARTBEAT_MS = 1_500L;

    private static final Object LOCK = new Object();
    private static final List<Item> ITEMS = new ArrayList<>();
    private static final ArrayDeque<Long> ANNOUNCE = new ArrayDeque<>();
    private static long nextSerial = 1L;
    private static long version;
    private static volatile long heartbeatAt;
    private static volatile boolean dockShown;
    /** Overridable clock, for tests. */
    static java.util.function.LongSupplier clock = System::currentTimeMillis;

    private NoticeFeed() { }

    // ---- routing ----------------------------------------------------------------------------------

    /** Called by the HUD each tick: whether the dock can show notices right now. */
    public static void heartbeat(boolean shown) {
        dockShown = shown;
        heartbeatAt = clock.getAsLong();
    }

    /** Whether the dock is switched on and the HUD is alive to show it. */
    public static boolean hudActive() {
        if (!setting(() -> AisysConfig.NOTICE_DOCK.get(), true)) return false;
        return dockShown && clock.getAsLong() - heartbeatAt <= HEARTBEAT_MS;
    }

    /** Whether events of this category go to the dock rather than the chat bar. */
    public static boolean routesToHud(String category) {
        if (!hudActive()) return false;
        return switch (category) {
            case "card" -> setting(() -> AisysConfig.NOTICE_CARDS.get(), true);
            case "quest" -> setting(() -> AisysConfig.NOTICE_QUESTS.get(), true);
            case "goal" -> setting(() -> AisysConfig.NOTICE_GOALS.get(), true);
            case "unlock" -> setting(() -> AisysConfig.NOTICE_UNLOCKS.get(), false);
            case "warn" -> setting(() -> AisysConfig.NOTICE_WARNINGS.get(), true);
            default -> false;
        };
    }

    /** Whether the chat bar should carry the line as well (the "also write to chat" setting). */
    public static boolean alsoChat() {
        return setting(() -> AisysConfig.NOTICE_ALSO_CHAT.get(), false);
    }

    /** Whether new notices play their animation; otherwise only the counts change. */
    public static boolean animate() {
        return setting(() -> AisysConfig.NOTICE_ANIMATE.get(), true);
    }

    private static boolean setting(java.util.function.Supplier<Boolean> value, boolean fallback) {
        try {
            Boolean read = value.get();
            return read == null ? fallback : read;
        } catch (RuntimeException | LinkageError notLoaded) {
            return fallback;
        }
    }

    // ---- events -----------------------------------------------------------------------------------

    /**
     * A quest was completed. Merges into a recent notice for the same owner when a reward packet
     * arrived before the quest sync packet, so one completion never pops two notices.
     *
     * @return true when the dock took it, so the chat line is not needed
     */
    public static boolean quest(String id, String title, String chapter, String owner, String panel) {
        if (!routesToHud("quest")) return false;
        if (mergeCompletion(Kind.QUEST, owner, panel, id, "", title, chapter, false, false)) return true;
        add(Kind.QUEST, owner, panel, id, "", title, chapter, 0, false, false, false);
        return true;
    }

    /** A goal was completed; {@code lineDone} when that finished its whole goal line. */
    public static boolean goal(String id, String title, String chapter, String owner, String panel,
                               String target, String goalSetId, boolean lineDone) {
        return goal(id, title, chapter, owner, panel, target, goalSetId, lineDone, false);
    }

    /**
     * A goal was completed. When {@code needsClaim} is true, viewing the Goals page alone does not
     * clear the notice: it remains until actual reward claim reconciliation confirms all rewards are claimed.
     */
    public static boolean goal(String id, String title, String chapter, String owner, String panel,
                               String target, String goalSetId, boolean lineDone, boolean needsClaim) {
        if (!routesToHud("goal")) return false;
        if (mergeCompletion(Kind.GOAL, owner, panel, target, goalSetId, title, chapter, lineDone, needsClaim)) return true;
        add(Kind.GOAL, owner, panel, target, goalSetId, title, chapter, 0, lineDone, false, needsClaim);
        return true;
    }

    private static boolean mergeCompletion(Kind kind, String owner, String panel, String target, String goalSetId,
                                           String title, String detail, boolean lineDone, boolean needsClaim) {
        if (owner == null || owner.isBlank()) return false;
        long now = clock.getAsLong();
        synchronized (LOCK) {
            for (int i = ITEMS.size() - 1; i >= 0; i--) {
                Item item = ITEMS.get(i);
                boolean targetMatches = target == null || target.isBlank()
                        || item.target().isBlank() || target.equals(item.target());
                if (item.kind() == kind && owner.equals(item.owner()) && targetMatches
                        && now - item.at() <= REWARD_WINDOW_MS) {
                    ITEMS.set(i, item.withCompletion(panel, target, goalSetId, title, detail, lineDone, needsClaim));
                    version++;
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * A reward arrived. It rides on the notice of what paid it when that is recent; otherwise it is a
     * notice of its own under the owner's name.
     */
    public static boolean reward(String owner, String ownerTitle, String reward, boolean goal, String panel,
                                 String target, String goalSetId) {
        if (!routesToHud(goal ? "goal" : "quest")) return false;
        long now = clock.getAsLong();
        synchronized (LOCK) {
            for (int i = ITEMS.size() - 1; i >= 0; i--) {
                Item item = ITEMS.get(i);
                if (item.kind() != Kind.WARN && item.owner().equals(owner) && now - item.at() <= REWARD_WINDOW_MS) {
                    ITEMS.set(i, item.withReward(reward));
                    version++;
                    return true;
                }
            }
        }
        Item added = add(goal ? Kind.GOAL : Kind.QUEST, owner, panel, target, goalSetId, ownerTitle, "", 0, false, false);
        synchronized (LOCK) {
            int at = indexOf(added.serial());
            if (at >= 0) ITEMS.set(at, ITEMS.get(at).withReward(reward));
            version++;
        }
        return true;
    }

    /** A reward could not be handed over: always worth a notice, at the top of the list. */
    public static boolean refused(String owner, String title, String reason, String panel, String target,
                                  String goalSetId) {
        if (!routesToHud("warn")) return false;
        add(Kind.WARN, owner, panel, target, goalSetId, title, reason, 0, false, false);
        return true;
    }

    /**
     * Goals unlocked. Rides on a goal completed moments ago; otherwise a notice of its own when unlocks are
     * switched on, else the chat bar keeps it.
     */
    public static boolean unlocked(int count, String singleTitle, String panel, String target, String goalSetId) {
        if (count <= 0 || !hudActive()) return false;
        long now = clock.getAsLong();
        synchronized (LOCK) {
            for (int i = ITEMS.size() - 1; i >= 0; i--) {
                Item item = ITEMS.get(i);
                if (item.kind() == Kind.GOAL && !item.unlockOnly()
                        && item.goalSetId().equals(goalSetId == null ? "" : goalSetId)
                        && now - item.at() <= UNLOCK_WINDOW_MS) {
                    ITEMS.set(i, item.withUnlocked(count));
                    version++;
                    return true;
                }
            }
        }
        if (!routesToHud("unlock")) return false;
        add(Kind.GOAL, "", panel, count == 1 ? target : "", goalSetId, count == 1 ? singleTitle : "", "",
                count, false, true);
        return true;
    }

    private static Item add(Kind kind, String owner, String panel, String target, String goalSetId, String title,
                            String detail, int unlocked, boolean lineDone, boolean unlockOnly) {
        return add(kind, owner, panel, target, goalSetId, title, detail, unlocked, lineDone, unlockOnly, false);
    }

    private static Item add(Kind kind, String owner, String panel, String target, String goalSetId, String title,
                            String detail, int unlocked, boolean lineDone, boolean unlockOnly, boolean needsClaim) {
        synchronized (LOCK) {
            Item item = new Item(nextSerial++, kind, owner, panel, target, goalSetId, title, detail, List.of(),
                    unlocked, lineDone, unlockOnly, clock.getAsLong(), needsClaim);
            ITEMS.add(item);
            ANNOUNCE.add(item.serial());
            while (ITEMS.size() > MAX_ITEMS) {
                Item removed = ITEMS.remove(0);
                ANNOUNCE.remove(removed.serial());
            }
            version++;
            return item;
        }
    }

    private static int indexOf(long serial) {
        for (int i = 0; i < ITEMS.size(); i++) if (ITEMS.get(i).serial() == serial) return i;
        return -1;
    }

    // ---- reading ----------------------------------------------------------------------------------

    /** Newest first, with notices that need attention ahead of the rest. */
    public static List<Item> items() {
        synchronized (LOCK) {
            List<Item> out = new ArrayList<>(ITEMS);
            java.util.Collections.reverse(out);
            out.sort((a, b) -> Boolean.compare(b.kind() == Kind.WARN, a.kind() == Kind.WARN));
            return out;
        }
    }

    public static Item get(long serial) {
        synchronized (LOCK) {
            int at = indexOf(serial);
            return at < 0 ? null : ITEMS.get(at);
        }
    }

    public static int count(Kind kind) {
        synchronized (LOCK) {
            int n = 0;
            for (Item item : ITEMS) if (item.kind() == kind) n++;
            return n;
        }
    }

    /** Changes whenever the list does, so the dock redraws only then. */
    public static long version() {
        synchronized (LOCK) {
            return version;
        }
    }

    /** Notices not yet announced, oldest first; each is handed out once. */
    public static List<Long> pollAnnouncements() {
        synchronized (LOCK) {
            List<Long> out = new ArrayList<>(ANNOUNCE);
            ANNOUNCE.clear();
            return out;
        }
    }

    // ---- acknowledging ----------------------------------------------------------------------------

    /** The player opened this notice. */
    public static void remove(long serial) {
        synchronized (LOCK) {
            if (ITEMS.removeIf(item -> item.serial() == serial)) version++;
            ANNOUNCE.remove(serial);
        }
    }

    /** "Clear" in the dock: every quest, goal and reward notice (cards keep their own read state). */
    public static void clear() {
        synchronized (LOCK) {
            if (!ITEMS.isEmpty()) version++;
            ITEMS.clear();
            ANNOUNCE.clear();
        }
    }

    /**
     * A page was opened: informational notices on that page have been seen. Notices marked
     * {@link Item#needsClaim()} stay active until actual reward-claim reconciliation retires them.
     */
    public static void seenPanel(String panel) {
        if (panel == null) return;
        synchronized (LOCK) {
            if (ITEMS.removeIf(item -> {
                if (item.needsClaim()) return false;
                boolean matches = panel.equals(item.panel())
                        || (com.minesystem.chat.PanelLink.GOALS.equals(panel)
                        && item.kind() == Kind.GOAL
                        && com.minesystem.chat.PanelLink.FTB.equals(item.panel()));
                if (!matches) return false;
                ANNOUNCE.remove(item.serial());
                return true;
            })) version++;
        }
    }

    /** Atomically retires notices whose underlying state (e.g. all FTB rewards claimed) has settled. */
    public static int retireMatching(Predicate<Item> predicate) {
        if (predicate == null) return 0;
        synchronized (LOCK) {
            int removed = 0;
            for (int i = ITEMS.size() - 1; i >= 0; i--) {
                Item item = ITEMS.get(i);
                if (predicate.test(item)) {
                    ITEMS.remove(i);
                    ANNOUNCE.remove(item.serial());
                    removed++;
                }
            }
            if (removed > 0) version++;
            return removed;
        }
    }

    /** A new world or a dropped connection: the session list starts over. */
    public static void reset() {
        synchronized (LOCK) {
            ITEMS.clear();
            ANNOUNCE.clear();
            version++;
        }
        dockShown = false;
        heartbeatAt = 0L;
    }

    /** For tests: make the dock count as on screen. */
    static void forceActiveForTests(BooleanSupplier active) {
        dockShown = active.getAsBoolean();
        heartbeatAt = clock.getAsLong();
    }
}
