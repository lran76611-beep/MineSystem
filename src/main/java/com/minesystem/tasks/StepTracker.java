package com.minesystem.tasks;

import com.minesystem.conditions.ConditionEngine;
import com.minesystem.net.AisysNetwork;
import com.mojang.logging.LogUtils;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.player.Player;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import org.slf4j.Logger;

import java.util.ArrayList;
import java.util.List;

/**
 * Checks quest steps, the same way {@code GoalTracker} checks goal nodes.
 *
 * <p>Both go through the condition engine, so a step and a goal with the same condition
 * behave identically - which is the point of having one engine. What differs is what
 * completing means: a goal advances a roadmap, a step closes part of a quest and can finish
 * the quest.
 *
 * <p>The gate is the quest, not the step: a quest whose prerequisites are unmet is skipped
 * entirely, and a finished quest is skipped too. FTB Quests gates its task checks the same
 * way ({@code TeamData.canStartTasks}), and for the same reason - work must not be credited
 * to a quest the player has not reached yet, and nothing should be walked per tick that
 * cannot possibly change.
 *
 * <p>Two entry points, matching the two ways a condition is learned: {@link #tickSecond} for
 * states and facts, {@link #onGameplayEvent} for counts.
 */
@OnlyIn(Dist.CLIENT)
public final class StepTracker {

    private static final Logger LOGGER = LogUtils.getLogger();

    private StepTracker() {
    }

    /** Polls the steps whose conditions are state-like. Called about once a second. */
    public static List<String> tickSecond() {
        return pass(null);
    }

    /** Credits a gameplay event to every step that could be waiting for it. */
    public static List<String> onGameplayEvent(Object event) {
        return pass(event);
    }

    private static boolean toldAboutAbsentServer;

    /** Says once per session that there is nowhere to report to. */
    private static void noteServerAbsent() {
        if (toldAboutAbsentServer) return;
        toldAboutAbsentServer = true;
        LOGGER.info("[minesystem] no quest authority on this server; progress is not recorded");
    }

    /**
     * One detection pass.
     *
     * @param event the gameplay event being credited, or null for a timed poll
     * @return "questId/stepId" for each step finished by this pass
     */
    private static List<String> pass(Object event) {
        List<String> finished = new ArrayList<>();
        if (com.minesystem.AisysMod.companion() == null) return finished;
        if (!com.minesystem.AisysMod.companion().isActivated()) return finished;
        com.minesystem.state.CompanionState state = com.minesystem.AisysMod.companion().state();

        Minecraft minecraft = Minecraft.getInstance();
        Player player = minecraft == null ? null : minecraft.player;
        if (player == null) return finished;

        QuestStore store = QuestStore.forCurrentWorld();
        List<Quest> all = store.list();
        if (all.isEmpty()) return finished;

        ConditionEngine.beginPass();
        for (Quest quest : all) {
            if (Quest.DONE.equals(quest.status()) || quest.isAbandoned()) continue;
            if (!quest.unlockedBy(all)) continue;
            for (Step step : quest.pendingSteps()) {
                if (!step.isTracked()) continue;
                boolean credited = event != null;
                if (credited && !ConditionEngine.wantsEvent(step.type)) continue;
                // Server gameplay hooks own these event credits when a server authority is present.
                if (credited && com.minesystem.client.ClientQuestAuthority.canReachServer()) continue;
                if (!credited && !ConditionEngine.worthPolling(step.type)) continue;

                long observed = credited ? 0 : ConditionEngine.observed(step.type, step.target, player);
                long credit = credited ? ConditionEngine.credited(step.type, step.target, event, player) : 0;
                if (credited && credit <= 0) continue;

                // The rules are the engine's own, so this side and the server agree on what a
                // number means - but the deciding is the server's, because it is the side that
                // owns the inventory and pays. What is sent is the OBSERVATION, not a verdict:
                // counting the event here and letting the merge happen there would mean two
                // merges of the same fact, and the counter kinds would double-count.
                long merged = ConditionEngine.merge(step.type, step.progress, observed, credit);
                if (merged <= step.progress) continue;

                if (!com.minesystem.client.ClientQuestAuthority.canReachServer()) {
                    // No server half to report to, so nothing is recorded: a local record would be
                    // a claim the server never agreed to, and it would be overwritten by the next
                    // snapshot anyway. Said once per session rather than per poll.
                    noteServerAbsent();
                    continue;
                }
                // One report, carrying the observation itself. What the number MEANS is the
                // condition kind's business, and both sides read it from the same registry: a state
                // is a count of what the player has, a counter is what one event was worth. So the
                // server merges it the same way this side just did - and because a counter's report
                // is its credit rather than a running total, the two merges cannot double-count.
                AisysNetwork.CHANNEL_INSTANCE.sendToServer(
                        new com.minesystem.net.StepProgressPacket(
                                quest.id, step.id, credited ? credit : observed));
                finished.add(quest.id + "/" + step.id);
                LOGGER.debug("[minesystem] reported progress {}/{} ({})", quest.id, step.id, observed + credit);
            }
        }
        return finished;
    }
}