package com.minesystem.client;

import com.minesystem.AisysMod;
import com.minesystem.agent.AgentLoop;
import com.minesystem.chat.ChatStore;
import com.minesystem.state.CompanionState;
import com.mojang.logging.LogUtils;
import net.minecraft.client.Minecraft;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import org.slf4j.Logger;

import java.util.List;

/** Runs one conversation-based affinity review per Minecraft day. */
@OnlyIn(Dist.CLIENT)
public final class AffinityReviewController {

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final long NO_DAY = Long.MIN_VALUE;
    private static final long RETRY_DELAY_MILLIS = 30_000L;

    private volatile CompanionState boundState;
    private volatile long claimedDay = NO_DAY;
    private volatile long retryAfterMillis;

    public void tick() {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null || minecraft.player == null || minecraft.level == null) {
            resetBinding();
            return;
        }

        if (AisysMod.companion() == null || !AisysMod.companion().isActivated()) {
            resetBinding();
            return;
        }
        CompanionState state = AisysMod.companion().state();
        AgentLoop loop = AisysMod.getAgentLoop();
        ChatStore store = AisysMod.getChatStore();
        if (state == null || loop == null || store == null) return;

        if (state != boundState) {
            if (boundState != null && loop.isAffinityReviewBusy()) loop.cancel();
            boundState = state;
            claimedDay = NO_DAY;
            retryAfterMillis = 0L;
        }

        long day = minecraft.level.getDayTime() / 24_000L;
        long now = System.currentTimeMillis();
        String evidence = AgentLoop.recentDialogueForReview(store.history());
        String evidenceHash = AgentLoop.reviewEvidenceFingerprint(evidence);
        boolean hasNewEvidence = !evidence.isBlank()
                && !evidenceHash.equals(state.lastAffinityReviewEvidenceHash());
        if (!shouldRun(day, state.lastAffinityReviewDay(), claimedDay,
                hasNewEvidence, loop.isBusy(), now, retryAfterMillis)) {
            return;
        }

        claimedDay = day;
        loop.sendAffinityReview(state, store, day, new AgentLoop.AgentCallback() {
            @Override
            public void onChunk(String delta) {
                // A review is internal and must not produce a player-facing reply.
            }

            @Override
            public void onComplete(String fullText) {
                finish(state, store, day, true, null, evidenceHash);
            }

            @Override
            public void onError(String error) {
                finish(state, store, day, false, error, "");
            }

            @Override
            public void onCancelled(String partial) {
                finish(state, store, day, false, "cancelled", "");
            }

            @Override
            public void onTruncated(String partial) {
                finish(state, store, day, false, "truncated", "");
            }
        });
        LOGGER.info("[minesystem] daily affinity review scheduled for Minecraft day {}", day);
    }

    /** Pure scheduling rule, kept small so day-boundary behavior can be tested without Minecraft. */
    static boolean shouldRun(long day, long completedDay, long claimedDay,
                             boolean hasDialogue, boolean busy,
                             long nowMillis, long retryAfterMillis) {
        return day >= 0
                && completedDay < day
                && claimedDay != day
                && hasDialogue
                && !busy
                && nowMillis >= retryAfterMillis;
    }

    /** True when the log contains a player/companion exchange, not only situation rows. */
    static boolean hasDialogue(List<com.google.gson.JsonObject> history) {
        if (history == null) return false;
        for (com.google.gson.JsonObject message : history) {
            if (message == null || ChatStore.isSituation(message) || ChatStore.isPinned(message)) continue;
            String role;
            try {
                role = message.has("role") && !message.get("role").isJsonNull()
                        ? message.get("role").getAsString() : "";
            } catch (RuntimeException ignored) {
                continue;
            }
            if (!"user".equals(role) && !"assistant".equals(role)) continue;
            if (!message.has("content") || message.get("content").isJsonNull()) continue;
            try {
                if (!message.get("content").getAsString().isBlank()) return true;
            } catch (RuntimeException ignored) {
                // Malformed transcript content is not reliable evidence for a review.
            }
        }
        return false;
    }

    private void finish(CompanionState state, ChatStore store, long day, boolean success,
                        String reason, String evidenceHash) {
        com.minesystem.state.CompanionContext context = AisysMod.companion();
        if (state != boundState || context == null || context.state() != state
                || AisysMod.getChatStore() != store) return;
        if (success && !state.markAffinityReviewDay(day, evidenceHash)) {
            success = false;
            reason = "state persistence failed";
        }
        if (success) {
            claimedDay = day;
            retryAfterMillis = 0L;
            LOGGER.info("[minesystem] daily affinity review completed for Minecraft day {}", day);
        } else {
            claimedDay = NO_DAY;
            retryAfterMillis = System.currentTimeMillis() + RETRY_DELAY_MILLIS;
            LOGGER.warn("[minesystem] daily affinity review failed for Minecraft day {}: {}",
                    day, reason == null || reason.isBlank() ? "unknown error" : reason);
        }
    }

    private void resetBinding() {
        AgentLoop loop = AisysMod.getAgentLoop();
        if (loop != null && loop.isAffinityReviewBusy()) loop.cancel();
        boundState = null;
        claimedDay = NO_DAY;
        retryAfterMillis = 0L;
    }
}
