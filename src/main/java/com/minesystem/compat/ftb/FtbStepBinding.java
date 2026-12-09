package com.minesystem.compat.ftb;

import com.minesystem.goals.BaseGoal;
import com.minesystem.goals.GoalRegistry;
import com.minesystem.goals.GoalSet;
import com.minesystem.tasks.Quest;
import com.minesystem.tasks.Step;

/** Strict identity and ownership checks for steps mirrored from FTB Quests. */
public final class FtbStepBinding {
    public enum Kind { TASK, QUEST }

    /** A validated binding; a null task id denotes whole-quest completion. */
    public record Binding(String questId, String taskId, Kind kind, boolean legacy) {}

    private FtbStepBinding() {}

    /** Strict unsigned hexadecimal FTB id, normalized without leading zero padding. */
    public static String normalizeId(String raw) {
        if (raw == null || raw.length() < 1 || raw.length() > 16) return null;
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (!((c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F')))
                return null;
        }
        try {
            long value = Long.parseUnsignedLong(raw, 16);
            if (value == 0L) return null;
            return Long.toUnsignedString(value, 16).toUpperCase(java.util.Locale.ROOT);
        } catch (NumberFormatException invalid) {
            return null;
        }
    }

    /** Resolves only the exact linked set and node, never GoalRegistry's convenience fallback. */
    public static BaseGoal resolveGoal(Quest quest) {
        if (quest == null || quest.goalSetId == null || quest.goalSetId.isBlank()) return null;
        GoalSet set = GoalRegistry.find(quest.goalSetId);
        return set == null ? null : resolveGoal(quest, set);
    }

    /** Package-level pure seam for exact identity checks and isolated fixture tests. */
    public static BaseGoal resolveGoal(Quest quest, GoalSet set) {
        if (quest == null || set == null || quest.goalSetId == null || quest.goalSetId.isBlank()
                || quest.goalId == null || quest.goalId.isBlank()
                || !quest.goalSetId.equals(set.id) || !GoalRegistry.modsPresent(set.requiresMod)) return null;
        BaseGoal goal = set.node(quest.goalId);
        if (goal == null || !quest.goalId.equals(goal.id)
                || !GoalRegistry.modsPresent(goal.requiresMod)
                || normalizeId(goal.ftbQuestId) == null) return null;
        return goal;
    }

    /** Returns a binding only for a precisely declared native task or quest. */
    public static Binding binding(Quest quest, Step step) {
        if (quest == null || quest.goalSetId == null || quest.goalSetId.isBlank()) return null;
        return binding(quest, step, GoalRegistry.find(quest.goalSetId));
    }

    /** Identity-equivalent binding against the exact set supplied by the trusted server snapshot. */
    public static Binding binding(Quest quest, Step step, GoalSet set) {
        if (step == null || step.amount != 1 || step.consume) return null;
        BaseGoal primary = resolveGoal(quest, set);
        if (primary == null) return null;
        String primaryQuestId = normalizeId(primary.ftbQuestId);
        String type = normalizedType(step);
        if (Step.FTB_QUEST.equals(type)) {
            String target = normalizeId(step.target);
            if (target == null) return null;
            if (target.equals(primaryQuestId)) return new Binding(primaryQuestId, null, Kind.QUEST, false);
            if (set.nodes != null) {
                for (BaseGoal candidate : set.nodes) {
                    if (candidate == null || !GoalRegistry.modsPresent(candidate.requiresMod)) continue;
                    if (target.equals(normalizeId(candidate.ftbQuestId))) {
                        return new Binding(target, null, Kind.QUEST, false);
                    }
                }
            }
            return null;
        }
        if (Step.FTB_TASK.equals(type)) {
            String taskId = normalizeId(step.target);
            if (taskId == null) return null;
            if (hasCheckmark(primary, taskId)) return new Binding(primaryQuestId, taskId, Kind.TASK, false);
            if (set.nodes != null) {
                for (BaseGoal candidate : set.nodes) {
                    if (candidate == null || !GoalRegistry.modsPresent(candidate.requiresMod)) continue;
                    String candidateQuestId = normalizeId(candidate.ftbQuestId);
                    if (candidateQuestId != null && hasCheckmark(candidate, taskId)) {
                        return new Binding(candidateQuestId, taskId, Kind.TASK, false);
                    }
                }
            }
            return null;
        }
        if (isManualAlias(type) && step.sourceId != null && !step.sourceId.isBlank()) {
            String taskId = normalizeId(step.sourceId);
            return taskId != null && hasCheckmark(primary, taskId)
                    ? new Binding(primaryQuestId, taskId, Kind.TASK, true) : null;
        }
        return null;
    }

    /** Resolves the exact imported goal node inside {@code set} that owns {@code binding.questId()}. */
    public static BaseGoal resolveGoalForBinding(GoalSet set, Binding binding) {
        if (set == null || binding == null || binding.questId() == null || set.nodes == null) return null;
        for (BaseGoal candidate : set.nodes) {
            if (candidate == null || !GoalRegistry.modsPresent(candidate.requiresMod)) continue;
            if (binding.questId().equals(normalizeId(candidate.ftbQuestId))) return candidate;
        }
        return null;
    }

    /** New explicit FTB types are invalid unless their complete exact binding is valid. */
    public static boolean validNewBinding(Quest quest, Step step) {
        return !isNewFtbType(step) || binding(quest, step) != null;
    }

    /** Refuses malformed bindings before save, including sourceId-bound legacy aliases. */
    public static String validationRefusal(Quest quest) {
        if (quest == null || quest.steps == null) return null;
        for (Step step : quest.steps) {
            boolean malformedLegacy = step != null && (step.amount != 1 || step.consume)
                    && legacySourceIdMatches(quest, step, quest.goalSetId == null
                            ? null : GoalRegistry.all().get(quest.goalSetId));
            if (malformedLegacy || (isNewFtbType(step) && binding(quest, step) == null))
                return com.minesystem.knowledge.ReceiptText.t(
                        "minesystem.receipt.quest.error.ftbBinding");
        }
        return null;
    }

    /** True when a quest contains a newly declared FTB binding. */
    public static boolean hasNewFtbSteps(Quest quest) {
        return quest != null && quest.steps != null && quest.steps.stream().anyMatch(FtbStepBinding::isNewFtbType);
    }


    /** Bound aliases and explicit types are externally owned and cannot be manually confirmed. */
    public static boolean isExternallyOwned(Quest quest, Step step) {
        if (isNewFtbType(step) || binding(quest, step) != null) return true;
        GoalSet set = quest == null || quest.goalSetId == null ? null : GoalRegistry.all().get(quest.goalSetId);
        return legacySourceIdOwned(quest, step, set);
    }

    /** Testable exact-set variant used by reconciliation and isolated authority checks. */
    public static boolean isExternallyOwned(Quest quest, Step step, GoalSet set) {
        return isNewFtbType(step) || binding(quest, step, set) != null
                || legacySourceIdOwned(quest, step, set);
    }

    private static boolean legacySourceIdOwned(Quest quest, Step step, GoalSet set) {
        return step != null && step.amount == 1 && !step.consume && legacySourceIdMatches(quest, step, set);
    }

    /** Keep identity separate from shape so invalid aliases are refused rather than stranded. */
    private static boolean legacySourceIdMatches(Quest quest, Step step, GoalSet set) {
        if (step == null || !isManualAlias(step.type) || step.sourceId == null || step.sourceId.isBlank()
                || quest == null || set == null || quest.goalSetId == null || !quest.goalSetId.equals(set.id)
                || quest.goalId == null || quest.goalId.isBlank()) return false;
        String taskId = normalizeId(step.sourceId);
        BaseGoal goal = set.node(quest.goalId);
        return taskId != null && goal != null && quest.goalId.equals(goal.id)
                && normalizeId(goal.ftbQuestId) != null && hasCheckmark(goal, taskId);
    }

    public static boolean isNewFtbType(Step step) {
        String type = normalizedType(step);
        return Step.FTB_TASK.equals(type) || Step.FTB_QUEST.equals(type);
    }

    /** True when the step requires confirmation in the FTB quest book (native binding or legacy sourceId alias). */
    public static boolean isConfirmationStep(Step step) {
        if (step == null) return false;
        if (isNewFtbType(step)) return true;
        return isManualAlias(step.type) && step.sourceId != null && !step.sourceId.isBlank()
                && normalizeId(step.sourceId) != null;
    }

    /**
     * Resolves the specific goal node a confirmation step points to within {@code set}: matches by FTB
     * quest/task id across the set first (covering merged multi-node tasks), then falls back to
     * {@code quest.goalId}.
     */
    public static BaseGoal resolveGoalForStep(Quest quest, Step step, GoalSet set) {
        if (set == null || step == null) return null;
        String type = normalizedType(step);
        String wanted = Step.FTB_QUEST.equals(type) || Step.FTB_TASK.equals(type)
                ? normalizeId(step.target)
                : (isManualAlias(type) ? normalizeId(step.sourceId) : null);
        if (wanted != null && set.nodes != null) {
            for (BaseGoal candidate : set.nodes) {
                if (candidate == null) continue;
                if (Step.FTB_QUEST.equals(type)) {
                    if (wanted.equals(normalizeId(candidate.ftbQuestId))) return candidate;
                } else if (hasFtbTask(candidate, wanted)) {
                    return candidate;
                }
            }
        }
        BaseGoal linked = resolveGoal(quest, set);
        if (linked != null) return linked;
        return quest != null && quest.goalId != null && !quest.goalId.isBlank() ? set.node(quest.goalId) : null;
    }

    private static boolean hasFtbTask(BaseGoal goal, String wanted) {
        if (goal == null || wanted == null) return false;
        for (BaseGoal.Completion completion : goal.conditions()) {
            if (completion == null || !Step.FTB_TASK.equals(completion.type)) continue;
            if (wanted.equals(normalizeId(completion.target))) return true;
        }
        return false;
    }

    private static String normalizedType(Step step) {
        return step == null || step.type == null ? ""
                : step.type.trim().toLowerCase(java.util.Locale.ROOT);
    }



    private static boolean isManualAlias(String type) {
        if (type == null) return false;
        return switch (type.trim().toLowerCase(java.util.Locale.ROOT)) {
            case Step.CUSTOM, Step.CHAT, "manual" -> true;
            default -> false;
        };
    }

    private static boolean hasCheckmark(BaseGoal goal, String wanted) {
        if (goal.completions == null) return false;
        for (BaseGoal.Completion completion : goal.completions) {
            if (completion == null || !Step.FTB_TASK.equals(completion.type)
                    || !"checkmark".equalsIgnoreCase(completion.originalType)) continue;
            String id = normalizeId(completion.target);
            if (wanted.equals(id)) return true;
        }
        return false;
    }
}
