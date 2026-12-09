package com.minesystem.tasks;

import com.google.gson.Gson;
import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.List;

/** A quest line: a titled list of steps with an optional reward. */
public class Quest {

    public static final String ACTIVE = "active";
    public static final String DONE = "done";
    public static final String ABANDONED = "abandoned";

    private static final Gson GSON = new Gson();

    /** Explicit relationship origin; absent legacy data remains UNKNOWN. */
    public enum AffinityOrigin { UNKNOWN, PLAYER_DIRECTED, COMPANION_CONFIRMED }

    public String id;
    public String title;
    public String desc = "";
    public String source = "ai";
    /** Only a confirmed published companion suggestion qualifies for completion Trust. */
    public AffinityOrigin affinityOrigin = AffinityOrigin.UNKNOWN;
    /** Guidance belongs to a goal, but completing guidance does not complete that goal. */
    public String goalId = "";
    public String goalSetId = "";
    /** Optional linked knowledge card ids so the player can open referenced cards in 1 click. */
    public List<String> cardIds = new ArrayList<>();
    /**
     * A free-text reward line, kept from before rewards were real.
     *
     * <p>Still shown, and still what an imported quest's reward text becomes; {@link #rewards}
     * is what can actually be handed over.
     */
    public String reward = "";
    /**
     * What finishing this quest gives. Granted once each - see {@code RewardGrant}.
     *
     * <p>Empty is normal for a quest the companion invented: not every piece of work needs a
     * prize, and inventing one out of nothing would be worse than none.
     */
    public List<Reward> rewards = new ArrayList<>();
    public long createdAt;
    /**
     * Other quests that must be finished first, by id.
     *
     * <p>Chains are what make a series of quests read as one piece of work rather than a
     * pile of parallel chores, and they are how an imported quest line keeps its shape. A
     * quest whose prerequisites are unmet is not checked at all - the same rule FTB Quests
     * applies to tasks of a quest whose dependencies are incomplete.
     */
    public List<String> requires = new ArrayList<>();
    /**
     * How many of {@link #requires} must be finished: 0 (or anything at or above the list size)
     * means all of them, 1 means any one.
     *
     * <p>Quest chains want all of it, which is why the default is 0. An imported line often wants
     * "any one of these routes", which is what FTB Quests calls {@code one_completed} - without
     * this the same list would demand every route at once.
     */
    public int minRequired;
    public long doneAt;
    /** Completion actor is snapshot metadata; quest definitions do not own player identity. */
    public transient String completedBy = "";
    /** Server-ledger provenance: at least one settled step mirrors shared FTB team completion. */
    public boolean ftbMirroredCompletion;
    /** Server-set lifecycle timestamp; abandoned quests remain stored for history. */
    public long abandonedAt;
    public List<Step> steps = new ArrayList<>();

    public Quest() {
    }

    public Quest(String id, String title, String desc, String source, String reward) {
        this.id = id;
        this.title = title;
        this.desc = desc == null ? "" : desc;
        this.source = source == null || source.isBlank() ? "ai" : source;
        this.reward = reward == null ? "" : reward;
        this.createdAt = System.currentTimeMillis();
    }

    public boolean isAbandoned() {
        return abandonedAt > 0L;
    }

    public String status() {
        if (isAbandoned()) return ABANDONED;
        if (steps.isEmpty()) return ACTIVE;
        for (Step step : steps) {
            if (!step.isDone()) return ACTIVE;
        }
        return DONE;
    }

    public int doneCount() {
        int done = 0;
        for (Step step : steps) {
            if (step.isDone()) done++;
        }
        return done;
    }

    /** Steps that are not finished yet, in order. */
    public List<Step> pendingSteps() {
        List<Step> pending = new ArrayList<>();
        for (Step step : steps) {
            if (!step.isDone()) pending.add(step);
        }
        return pending;
    }

    /**
     * Takes over the progress recorded for an earlier copy of this quest.
     *
     * <p>A quest line's quests are re-read from their file on every load, so a pack that fixes a
     * typo gets it fixed - but the player's progress must not be re-read with it. Everything the
     * player earned is carried across by id: which steps are done, how far the others got, what
     * has been paid out, and when the quest finished. Anything the new copy no longer defines is
     * simply left behind, which is the correct outcome for a step the pack removed.
     */
    public void carryProgressFrom(Quest previous) {
        if (previous == null) return;
        this.createdAt = previous.createdAt;
        this.doneAt = previous.doneAt;

        for (Step step : steps) {
            Step old = previous.step(step.id);
            if (old == null) continue;
            step.status = old.status;
            step.progress = old.progress;
            step.startedAt = old.startedAt;
            step.completedAt = old.completedAt;
        }
        for (Reward reward : rewards) {
            Reward old = previous.rewardById(reward.id);
            if (old != null) reward.claimedAt = old.claimedAt;
        }
    }

    /** Rewards that have not been handed over yet, in order. */
    public List<Reward> pendingRewards() {
        List<Reward> pending = new ArrayList<>();
        if (isAbandoned()) return pending;
        for (Reward reward : rewards) {
            if (!reward.isClaimed() && !reward.isText()) pending.add(reward);
        }
        return pending;
    }

    public Reward rewardById(String rewardId) {
        if (rewardId == null) return null;
        for (Reward reward : rewards) {
            if (rewardId.equals(reward.id)) return reward;
        }
        return null;
    }

    /**
     * Whether every quest named in {@link #requires} is in the given list as done.
     *
     * <p>Takes the list of quests rather than the store, so the rule can be tested without a
     * store, a world or a client.
     */
    public boolean unlockedBy(List<Quest> all) {
        if (requires == null || requires.isEmpty()) return true;
        int needed = requiredCount();
        int satisfied = 0;
        for (String required : requires) {
            Quest quest = null;
            for (Quest candidate : all) {
                if (required.equals(candidate.id)) {
                    quest = candidate;
                    break;
                }
            }
            // A prerequisite that no longer exists is passed over rather than blocking: a pack
            // that drops a quest must not strand everything that pointed at it.
            if (quest != null && !DONE.equals(quest.status())) continue;
            if (++satisfied >= needed) return true;
        }
        return satisfied >= needed;
    }

    /** How many prerequisites must be finished; at least 1 when there are any. */
    public int requiredCount() {
        if (requires == null || requires.isEmpty()) return 0;
        if (minRequired <= 0) return requires.size();
        return Math.min(minRequired, requires.size());
    }

    public Step step(String stepId) {
        if (stepId == null) return null;
        for (Step step : steps) {
            if (stepId.equals(step.id)) return step;
        }
        return null;
    }

    public JsonObject toJson() {
        JsonObject obj = GSON.toJsonTree(this).getAsJsonObject();
        obj.addProperty("status", status());
        obj.addProperty("done_count", doneCount());
        obj.addProperty("step_count", steps.size());
        return obj;
    }

    /**
     * Renders this quest for the model as lines rather than JSON.
     *
     * <p>{@code toJson} stays for persistence; this is the tool-facing form. Braces,
     * quotes and snake_case keys are noise for a model that only needs to know what the
     * quest now is, and a quest echo is largely redundant anyway - the model just wrote
     * these values - so this is deliberately terse: enough to confirm the write landed
     * and to show the ids needed for the next call.
     *
     * <p>Progress comes from what the detection engine has recorded, not from the inventory
     * as it stands: a kill count only exists there, and a collect count that has since been
     * spent is still progress the player earned.
     *
     * @param progress resolves a tracked step's recorded progress, or a negative number when
     *                 it cannot be resolved; pass null to omit progress
     */
    public String toText(java.util.function.ToIntFunction<Step> progress) {
        StringBuilder sb = new StringBuilder();
        sb.append("任务「").append(title).append("」 (id=").append(id).append(")");
        String lifecycle = status();
        sb.append("，状态 ").append(ABANDONED.equals(lifecycle) ? "已放弃"
                : DONE.equals(lifecycle) ? "已完成" : "进行中");
        sb.append("，").append(doneCount()).append('/').append(steps.size()).append(" 步\n");
        if (requires != null && !requires.isEmpty()) {
            sb.append("前置：").append(String.join(", ", requires)).append('\n');
        }
        if (!desc.isBlank()) sb.append("说明：").append(desc).append('\n');
        if (!reward.isBlank()) sb.append("奖励：").append(reward).append('\n');
        for (Reward r : rewards) {
            // Whether it can actually be handed over depends on the player's permissions,
            // which is the page's business - here it is only granted or not.
            sb.append("奖励 ").append(r.id).append(' ').append(r.describe())
                    .append(r.isClaimed() ? "（已发放）" : "（待领取）").append('\n');
        }
        for (Step step : steps) {
            sb.append("- ").append(step.id).append(' ').append(step.label());
            if (step.isDone()) {
                sb.append(" ✓");
            } else if (progress != null && step.isTracked()) {
                int have = progress.applyAsInt(step);
                if (have >= 0) sb.append("（已有 ").append(have).append('/').append(step.amount).append('）');
            }
            sb.append('\n');
        }
        return sb.toString().trim();
    }
}
