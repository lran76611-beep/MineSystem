package com.minesystem.proactive;

import com.minesystem.AisysMod;
import com.minesystem.affinity.Affinity;
import com.minesystem.agent.AgentLoop;
import com.minesystem.config.PromptSettings;
import com.minesystem.chat.ChatStore;
import com.minesystem.journal.JournalEntry;
import com.minesystem.persona.Persona;
import com.minesystem.persona.PersonaRegistry;
import com.minesystem.state.CompanionContext;
import com.minesystem.state.CompanionState;
import com.minesystem.voice.VoiceController;
import com.mojang.logging.LogUtils;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import org.slf4j.Logger;

import java.util.List;
import java.util.Objects;

/**
 * Decides when the companion may speak without being spoken to.
 *
 * <p>Two ideas keep this honest. First, triggers produce <em>candidates</em> rather
 * than speaking: the moment one fires the player may be reading a menu, and an
 * unprompted line heard through a hidden HUD bubble is a line wasted. A candidate
 * waits, briefly, for the moment it can actually be heard.
 *
 * <p>Second, every refusal names its reason. "It never talks" is otherwise
 * indistinguishable between a switched-off feature, an affinity gate, a cooldown
 * and an author's silence, and that is a question the player will ask.
 *
 * <p>Who may speak and in what voice is the persona's business
 * ({@link Persona.Proactive}); how often is the player's ({@link ProactiveSettings}).
 *
 * <p>Only timing gates the speaking itself. Rules like "not while a screen is
 * open" sound cautious but read as a broken feature: they hold for reasons the
 * player cannot see, and the model always produces a line regardless of whether
 * the moment is good - so the judgement they pretend to make is not one the model
 * would act on anyway.
 */
@OnlyIn(Dist.CLIENT)
public final class ProactiveController {

    private static final Logger LOGGER = LogUtils.getLogger();

    /** How long a candidate for a passing event stays relevant. */
    private static final long EVENT_CANDIDATE_TTL_MS = 60_000L;

    private final ProactiveSettings settings;

    /** A trigger's output, waiting for a moment it may be spoken. */
    private static final class Candidate {
        final String trigger;
        final String observation;
        final long created;
        /** null = no expiry (the first-meeting line waits however long it takes). */
        final Long ttlMs;
        /** Journal timestamp this stands for, advanced only once it is spoken. */
        final long journalAt;

        Candidate(String trigger, String observation, Long ttlMs) {
            this(trigger, observation, ttlMs, 0L);
        }

        Candidate(String trigger, String observation, Long ttlMs, long journalAt) {
            this.trigger = trigger;
            this.observation = observation;
            this.created = System.currentTimeMillis();
            this.ttlMs = ttlMs;
            this.journalAt = journalAt;
        }

        boolean expired(long now) {
            return ttlMs != null && now - created > ttlMs;
        }
    }

    private Candidate pending;
    private final FirstMeetingFollowup firstMeetingFollowup = new FirstMeetingFollowup();
    private final GameplayObservations gameplayObservations = new GameplayObservations();
    private long sessionGeneration;
    private String completedGreeting;
    /** Journal event already allowed to expire; do not enqueue it again this session. */
    private long skippedJournalAt;
    private long lastSpokeAt;
    /**
     * Consecutive failed lines, and the moment a retry may be attempted.
     *
     * <p>Failures are retried, because a refusal to speak is usually transient and the moment was
     * never used - but not immediately, which is what {@code onError} did. It returned the trigger
     * and cleared the cooldown, so the very next poll (one second later) tried again: against a
     * provider that was down, that became a tight loop. Measured in a real session, it retried for
     * seven minutes straight, one request every nine seconds, each one carrying the whole prompt.
     * The wait grows with each consecutive failure and is reset by a success, so a brief outage
     * costs one quick retry and a lasting one settles down to a slow poll.
     */
    private int consecutiveFailures;
    private long retryNotBefore;
    /** Last interaction with the player (their message or a reply), for the silence trigger. */
    private long lastInteractionAt = System.currentTimeMillis();
    /** Watched conversation, so interactions can be timed without touching storage. */
    private ChatStore boundStore;
    private Object boundIdentity;

    static Object bindingIdentity(CompanionState state) {
        return state == null ? null : state.worldDir().getAbsoluteFile().toPath().normalize();
    }
    private ChatStore.Listener storeListener;
    private int lastHistorySize;
    /** Environment bookkeeping. */
    private String lastBiome = "";
    private Boolean lastDay;
    private Boolean lastRain;
    private Boolean lastLowHealth;
    private Boolean lastLowFood;
    private Boolean lastLowDurability;
    private long lastEnvironmentAt;
    private final com.minesystem.affinity.WarningFollowThrough warningFollowThrough =
            new com.minesystem.affinity.WarningFollowThrough();
    /** Last refusal, for the settings page to show. */
    private String lastRefusal = "";
    /** What was written to the log last, so a steady state is not logged per tick. */
    private String loggedRefusal = "";
    private String loggedCandidate = "";

    public ProactiveController(ProactiveSettings settings) {
        this.settings = settings;
    }

    /** The reason the last candidate was not spoken, or "" when none was waiting. */
    public String lastRefusal() {
        return lastRefusal;
    }

    /** True while a trigger's output is waiting for a moment it may be spoken. */
    /**
     * Whole seconds until the shortest interval allows another remark, for the settings page's countdown;
     * 0 when it already does. Only the ordinary interval: triggers that skip it (a death, the situation
     * report) and the retry back-off after a failure are not counted.
     */
    public long secondsUntilInterval() {
        if (lastSpokeAt <= 0 || settings.minIntervalSeconds <= 0) return 0;
        long left = settings.minIntervalSeconds * 1000L - (System.currentTimeMillis() - lastSpokeAt);
        return left <= 0 ? 0 : (left + 999) / 1000;
    }

    public boolean hasCandidate() {
        return pending != null || completedGreeting != null;
    }

    static final String WAITING_FOR_STABLE_FRAMES = "waiting for stable framerate";

    /**
     * Speaks now, for the settings page's test button: gathers a candidate if none
     * is waiting, then skips the cooldown. The mechanical
     * checks still apply (a turn cannot start while another is running), so a
     * refusal here is returned to be shown.
     *
     * @return null when the line was started, otherwise why it was not
     */
    public String tryNow() {
        Minecraft minecraft = Minecraft.getInstance();
        Player player = minecraft == null ? null : minecraft.player;
        // The settings test button is the player asking for it: it counts as player-initiated.
        ProactiveReadyGate.shared().openForSession();
        if (pending == null) collect(player);
        if (pending == null) {
            // Nothing to react to: say so with a line that still exercises the chain.
            pending = new Candidate("manual", "玩家想看看你主动开口的样子", EVENT_CANDIDATE_TTL_MS);
        }
        // The cooldown is what this button exists to bypass; everything else is
        // checked through the same path.
        String refusal = refuseIgnoringLimits(player);
        if (refusal != null) {
            lastRefusal = refusal;
            return refusal;
        }
        speak(player);
        return null;
    }

    /** As {@link #refuse} but without the cooldown, which is what the test button skips. */
    private String refuseIgnoringLimits(Player player) {
        long savedLastSpoke = lastSpokeAt;
        long savedRetry = retryNotBefore;
        lastSpokeAt = 0;                 // far enough in the past to pass the cooldown
        retryNotBefore = 0;              // and past a failure backoff: the player asked for it
        try {
            return refuse(player);
        } finally {
            lastSpokeAt = savedLastSpoke;
            retryNotBefore = savedRetry;
            // speak() stamps it again; this only restores the value if it did not run.
        }
    }

    /**
     * How long to wait after {@code consecutiveFailures} failed attempts.
     *
     * <p>Starts short, because most failures are a blip and the moment is still worth catching; then
     * doubles to a ceiling, so an outage settles into a slow poll instead of a hot loop. The ceiling
     * is longer than the ordinary minimum interval, which is the point: something that has failed
     * ten times is not worth another attempt as soon as one that has never failed.
     *
     * <p>A pure function so the growth is checkable without a client.
     */
    static long retryDelayMs(int consecutiveFailures) {
        if (consecutiveFailures <= 0) return 0L;
        int shift = Math.min(consecutiveFailures - 1, 10);
        return Math.min(RETRY_BASE_MS << shift, RETRY_CAP_MS);
    }

    private static final long RETRY_BASE_MS = 30_000L;
    private static final long RETRY_CAP_MS = 600_000L;

    /**
     * Points the silence timer at a conversation: any new message means the two of
     * them interacted, which is all the "player has gone quiet" trigger needs.
     */
    public void attachTo(ChatStore store) {
        CompanionContext context = AisysMod.companion();
        Object identity = bindingIdentity(context == null ? null : context.state());
        if (identity == null) identity = store;
        if (store == boundStore && Objects.equals(identity, boundIdentity)) return;
        if (!Objects.equals(identity, boundIdentity)) {
            LOGGER.info("[minesystem] proactive binding changed; discarding old first-meeting handoff");
            resetSession();
        }
        boundIdentity = identity;
        if (boundStore != null && storeListener != null) boundStore.removeListener(storeListener);
        boundStore = store;
        if (store == null) return;
        lastHistorySize = store.history().size();
        storeListener = message -> lastInteractionAt = System.currentTimeMillis();
        store.addListener(storeListener);
    }

    /** Forgets session-scoped state; called when the save changes. */
    public void resetSession() {
        pending = null;
        firstMeetingFollowup.reset();
        gameplayObservations.reset();
        completedGreeting = null;
        sessionGeneration++;
        lastSpokeAt = 0;
        // A different world is a fresh start, so a backoff earned in the old one does not hold the
        // companion quiet in the new one.
        consecutiveFailures = 0;
        retryNotBefore = 0L;
        lastBiome = "";
        lastDay = null;
        skippedJournalAt = 0L;
        lastRain = null;
        lastLowHealth = null;
        lastLowFood = null;
        lastLowDurability = null;
        warningFollowThrough.reset();
        lastInteractionAt = System.currentTimeMillis();
        if (boundStore != null) lastHistorySize = boundStore.history().size();
    }

    /**
     * Planning just handed off a line of its own in the companion's voice: reset the ordinary
     * proactive cooldown, advance past journal events already covered by that handoff, and drop
     * any queued ordinary chatter so she does not repeat the same task completion seconds later.
     */
    public void onPlanningSpoken(CompanionState state) {
        long now = System.currentTimeMillis();
        lastSpokeAt = now;
        lastInteractionAt = now;
        if (state != null && state.journal() != null) {
            long latest = state.lastProactiveJournalAt();
            for (JournalEntry entry : state.journal().recent(8)) {
                if (entry != null && entry.at > latest) latest = entry.at;
            }
            if (latest > state.lastProactiveJournalAt()) {
                state.setLastProactiveJournalAt(latest);
            }
            skippedJournalAt = Math.max(skippedJournalAt, latest);
        }
        if (pending != null && isOrdinaryChatterTrigger(pending.trigger)) {
            pending = null;
        }
    }

    private static boolean isOrdinaryChatterTrigger(String trigger) {
        return "journalEvent".equals(trigger) || "silence".equals(trigger) || "environment".equals(trigger);
    }

    /** Sample the local player each client tick, including remote-server death screens. */
    public void observeGameplay() {
        Minecraft minecraft = Minecraft.getInstance();
        Player player = minecraft == null ? null : minecraft.player;
        CompanionContext context = AisysMod.companion();
        if (settings.enabled && settings.triggers.journalEvent && player != null
                && context != null && context.isActivated()) {
            gameplayObservations.observe(minecraft.getConnection(), !player.isAlive(),
                    player.level().dimension().location() + " " + player.blockPosition().toShortString(),
                    System.currentTimeMillis());
        } else {
            gameplayObservations.reset();
        }
    }

    /** One poll per second from the client tick. */
    public void tick() {
        Minecraft minecraft = Minecraft.getInstance();
        Player player = minecraft == null ? null : minecraft.player;
        observeGameplay();
        settleNonPlanningFollowThrough(player);

        collect(player);

        if (pending == null) {
            // "Nothing is being considered" is itself worth saying once: without it,
            // silence could be a gate, an empty trigger, or a controller that is not
            // running at all, and the log cannot tell them apart.
            logOnce("candidate", describeQuiet(player));
            return;
        }
        logOnce("candidate", "waiting: " + pending.trigger + " (" + pending.observation + ")");

        if (discardExpiredCandidate(System.currentTimeMillis())) return;

        String refusal = refuse(player);
        if (refusal != null) {
            lastRefusal = refusal;
            logOnce("refusal", refusal);
            return;
        }
        loggedRefusal = "";
        speak(player);
    }

    /** An expired journal observation must not starve newer environment observations. */
    boolean discardExpiredCandidate(long now) {
        if (pending == null || !pending.expired(now)) return false;
        if (pending.journalAt > 0) skippedJournalAt = Math.max(skippedJournalAt, pending.journalAt);
        LOGGER.info("[minesystem] dropping expired candidate ({})", pending.trigger);
        pending = null;
        return true;
    }

    /** Logs a distinct state once, so a steady condition does not fill the log. */
    private void logOnce(String kind, String detail) {
        if (detail == null) return;
        boolean changed = "refusal".equals(kind)
                ? !detail.equals(loggedRefusal)
                : !detail.equals(loggedCandidate);
        if (!changed) return;
        if ("refusal".equals(kind)) loggedRefusal = detail; else loggedCandidate = detail;
        LOGGER.info("[minesystem] proactive {}: {}", kind, detail);
    }

    /** Why nothing is being considered, as one line for the log. */
    private String describeQuiet(Player player) {
        if (!settings.enabled) return "switched off in proactive.json";
        Persona persona = PersonaRegistry.active();
        if (persona == null) return "no active persona";
        if (persona.proactive == null || !persona.proactive.usable()) {
            return "persona '" + persona.id + "' does not declare usable proactive speech";
        }
        CompanionState state = AisysMod.companion() == null
                ? null : AisysMod.companion().state();
        if (state == null) return "no bound companion state";
        if (state.firstMeetingDone()) {
            return "nothing triggered (first meeting already done)";
        }
        return "nothing triggered yet";
    }

    // ---- triggers ----------------------------------------------------------

    /** Asks every enabled trigger whether something is worth saying; keeps the first. */
    private void collect(Player player) {
        CompanionContext context = AisysMod.companion();
        CompanionState state = context == null ? null : context.state();
        Persona persona = PersonaRegistry.active();
        boolean followupReady = firstMeetingFollowup.pending(bindingIdentity(state), persona == null ? null : persona.id);
        if (state == null || !firstMeetingFollowup.isCurrent(firstMeetingFollowup.ticket())) {
            completedGreeting = null;
            if (pending != null && "firstMeetingSituation".equals(pending.trigger)) pending = null;
        }
        if (state == null) return;
        if (followupReady) {
            if (pending == null || !"firstMeetingSituation".equals(pending.trigger)) {
                pending = new Candidate("firstMeetingSituation", "初次问候之后，眼前的情况", null);
            }
            return;
        }
        // Do not collect ordinary chatter while the greeting is still being delivered.
        if (firstMeetingFollowup.isCurrent(firstMeetingFollowup.ticket()) || pending != null) return;
        long now = System.currentTimeMillis();

        if (settings.triggers.firstMeeting && !state.firstMeetingDone()) {
            // Stated as the situation, not as a brief. Instruction-shaped wording
            // ("the aim is to introduce yourself, so that...") was echoed back by the
            // model as reply text, which is how a planning paragraph ended up in the
            // transcript; who the character is and how it speaks are the persona's
            // business, and both are already in the system prompt.
            pending = new Candidate("firstMeeting",
                    "你和对方第一次见面，此前没有任何相处记录", null);
            return;
        }
        String gameplay = gameplayObservations.take(now);
        if (gameplay != null) {
            pending = new Candidate("playerDeath", gameplay, gameplayObservations.remainingTtl(now));
            return;
        }
        if (!state.goalInvitationOffered()
                && com.minesystem.goals.GoalRegistry.get(state.goals().goalSetId) == null) {
            if (state.goals().routeSummary != null && !state.goals().routeSummary.isBlank()) {
                state.markGoalInvitationOffered();
            } else {
                pending = new Candidate("goalInvitation", "初次相识后，还没有一起确认要推进的目标", null);
                return;
            }
        }
        if (settings.triggers.journalEvent) {
            JournalEntry event = newestJournalEvent(state);
            if (event != null) {
                // The watermark moves in speak(), not here: refusing this candidate
                // must not consume the event, or it could never be mentioned again.
                pending = new Candidate("journalEvent",
                        "记录里刚发生：「" + event.describe(System.currentTimeMillis()) + "」",
                        EVENT_CANDIDATE_TTL_MS, event.at);
                return;
            }
        }
        if (settings.triggers.silence
                && now - lastInteractionAt >= settings.silenceSeconds * 1000L) {
            pending = new Candidate("silence",
                    "玩家已经有一段时间没有说话了，周围安静下来了", EVENT_CANDIDATE_TTL_MS);
            return;
        }
        if (settings.triggers.environment) {
            String change = environmentChange(player);
            if (change != null) {
                pending = new Candidate("environment", change, EVENT_CANDIDATE_TTL_MS);
            }
        }
    }

    /**
     * The newest journal entry this save has not reacted to yet, or null. The
     * watermark is stored per save, so a restart does not replay the journal.
     */
    private JournalEntry newestJournalEvent(CompanionState state) {
        if (state.journal() == null) return null;
        long watermark = Math.max(state.lastProactiveJournalAt(), skippedJournalAt);
        List<JournalEntry> recent = state.journal().recent(8);
        JournalEntry newest = null;
        for (JournalEntry entry : recent) {
            if (entry == null || entry.at <= watermark) continue;
            if (entry.type == null || entry.type.isBlank()) continue;
            if (JournalEntry.DEATH.equals(entry.type)) continue;
            // "Return" has its own trigger, and a welcome is its own sentence.
            if (JournalEntry.RETURN.equals(entry.type)) {
                if (!settings.triggers.back) continue;
            }
            if (newest == null || entry.at > newest.at) newest = entry;
        }
        return newest;
    }

    /** A change worth remarking on, or null. Sets nothing when unchanged. */
    private String environmentChange(Player player) {
        if (player == null || player.level() == null) return null;
        Level level = player.level();
        String biome = level.getBiome(player.blockPosition()).unwrapKey()
                .map(key -> key.location().getPath()).orElse("");
        boolean day = level.isDay();
        boolean rain = level.isRaining();
        boolean lowHealth = player.getHealth() <= player.getMaxHealth() * 0.25f;
        boolean lowFood = player.getFoodData().getFoodLevel() <= 6;
        boolean lowDurability = isLowDurabilityTool(player.getMainHandItem());

        String remark = null;
        if (settings.triggers.environment && !biome.isEmpty() && !biome.equals(lastBiome)) {
            if (!lastBiome.isEmpty()) remark = "玩家走进了新的地方：" + biome;
            lastBiome = biome;
        }
        if (remark == null && lastDay != null && day != lastDay) {
            remark = day ? "天亮了" : "天黑了";
        }
        lastDay = day;
        if (remark == null && lastRain != null && rain != lastRain) {
            remark = rain ? "下起雨来了" : "雨停了";
        }
        lastRain = rain;
        if (remark == null && lastLowHealth != null && lowHealth != lastLowHealth && lowHealth) {
            remark = "玩家的血量很低";
        }
        lastLowHealth = lowHealth;
        if (remark == null && lastLowFood != null && lowFood != lastLowFood && lowFood) {
            remark = "玩家有些饿了";
        }
        lastLowFood = lowFood;
        if (remark == null && lastLowDurability != null && lowDurability != lastLowDurability && lowDurability) {
            remark = "玩家手里正在用的工具快坏了";
        }
        lastLowDurability = lowDurability;

        if (remark == null) return null;
        // Environment chatter is the easiest kind to overdo, so it has its own gap
        // on top of the global one.
        long now = System.currentTimeMillis();
        if (now - lastEnvironmentAt < settings.environmentCooldownSeconds * 1000L) return null;
        lastEnvironmentAt = now;
        return remark;
    }

    // ---- the gate chain ----------------------------------------------------

    /**
     * The reason the companion must stay quiet right now, or null when it may
     * speak. Ordered cheapest-and-most-decisive first, and every branch is a
     * sentence the player could act on.
     */
    String refuse(Player player) {
        if (!settings.enabled) return "主动对话已关闭";
        // Right after joining a world the client is still settling; stay quiet until it is steady.
        if (!ProactiveReadyGate.shared().ready(System.currentTimeMillis())) return WAITING_FOR_STABLE_FRAMES;
        boolean firstMeeting = pending != null && "firstMeeting".equals(pending.trigger);
        boolean situation = pending != null && "firstMeetingSituation".equals(pending.trigger);
        boolean invitation = pending != null && "goalInvitation".equals(pending.trigger);
        boolean death = pending != null && "playerDeath".equals(pending.trigger);
        boolean introduction = firstMeeting || situation || invitation;
        Persona persona = PersonaRegistry.active();
        if (persona == null) return "当前没有可用人格";
        if (!introduction && (persona.proactive == null || !persona.proactive.usable())) {
            return "当前人格没有开启主动对话";
        }
        CompanionContext context = AisysMod.companion();
        if (context == null || !context.isActivated()) return "还没有进入存档";
        CompanionState state = context.state();
        if (state == null) return "还没有进入存档";

        if (!introduction && !death) {
            String gate = failedAffinityGate(persona, state.effectiveAffinity());
            if (gate != null) return gate;
        }

        if (player == null || (!player.isAlive() && !death)) return "玩家不在世界中";

        AgentLoop loop = AisysMod.getAgentLoop();
        if (loop != null && loop.isBusy()) return "上一条还在处理";
        if (!introduction && !death && loop != null && loop.isPackPlanningBusy()) {
            return "正在后台规划下一步";
        }
        VoiceController voice = AisysMod.getVoice();
        if (voice != null && (voice.isReplying() || voice.isRecording())) return "正在说话或聆听";
        if (!introduction && !death && AisysMod.getHudAvatar() != null
                && AisysMod.getHudAvatar().hasPendingReplyPresentation()) {
            return "等待当前回复展示完成";
       }
        if (situation && (!firstMeetingFollowup.pending(bindingIdentity(state), persona.id)
                || completedGreeting == null)) return "初见后续已失效";
        if (situation && AisysMod.getHudAvatar() != null
                && !AisysMod.getHudAvatar().canAdvanceAfterReply(completedGreeting)) {
            return "等待初次问候展示完成";
        }

        long since = System.currentTimeMillis() - lastSpokeAt;
        if (!situation && !invitation && !death && settings.minIntervalSeconds > 0 && since < settings.minIntervalSeconds * 1000L) {
            // Rounded to the nearest ten seconds: a per-second countdown was a distinct
            // string every tick, so the once-per-change log filter never matched and
            // this line filled the log while waiting.
            long wait = settings.minIntervalSeconds - since / 1000L;
            return "冷却中，还有 " + ((wait + 9) / 10 * 10) + " 秒左右";
        }
        // Checked after the ordinary cooldown, so a healthy controller still reports the wait the
        // player understands. This is the failure case, and it is separated because zeroing the
        // cooldown on error (which is what used to happen) removed the only thing pacing retries.
        long retryIn = retryNotBefore - System.currentTimeMillis();
        if (retryIn > 0) {
            return "上次没有成功，还有 " + ((retryIn + 999) / 1000) + " 秒再试";
        }
        return null;
    }

    /** First failed affinity gate, as a sentence, or null when all hold. */
    static String failedAffinityGate(Persona persona, Affinity affinity) {
        if (persona.proactive.affinityGates == null || affinity == null) return null;
        for (Persona.Proactive.Gate gate : persona.proactive.affinityGates) {
            if (gate == null || !gate.isUsable() || gate.isMet(affinity)) continue;
            if (gate.minValue != null) {
                return dimensionLabel(gate.dimension) + "尚未达到要求";
            }
            return dimensionLabel(gate.dimension) + "还不到「" + tierLabel(gate.minTier) + "」";
        }
        return null;
    }

    // ---- speaking ----------------------------------------------------------

    private void speak(Player player) {
        Candidate candidate = pending;
        pending = null;
        CompanionContext context = AisysMod.companion();
        CompanionState state = context == null ? null : context.state();
        AgentLoop loop = AisysMod.getAgentLoop();
        if (state == null || loop == null) return;

        Persona persona = PersonaRegistry.active();
        String instruction = instructionFor(persona, candidate.observation, candidate.trigger);
        boolean greeting = "firstMeeting".equals(candidate.trigger);
        boolean situation = "firstMeetingSituation".equals(candidate.trigger);
        boolean invitation = "goalInvitation".equals(candidate.trigger);
        long session = sessionGeneration;
        String personaId = persona == null ? null : persona.id;
        com.minesystem.affinity.WarningFollowThrough.Kind warningKind =
                com.minesystem.affinity.WarningFollowThrough.Kind.fromObservation(candidate.trigger, candidate.observation);
        com.minesystem.affinity.WarningFollowThrough.Snapshot warningSnapshot =
                warningKind == null ? null : snapshotPlayerForWarning(player, "", -1);
        long ticket = greeting ? firstMeetingFollowup.start(bindingIdentity(state), personaId) : firstMeetingFollowup.ticket();
        if (situation && !firstMeetingFollowup.beginSituation(ticket)) return;
        if (situation) {
            // The existing refusal gate has waited for the greeting's HUD/voice presentation.
            firstMeetingFollowup.finish(ticket);
            completedGreeting = null;
            com.minesystem.goals.PackPlanningController.greetingCompleted(state);
            return;
        }

        // Claimed up front, not in onComplete. Marking it after the reply arrived left
        // a window of several seconds in which the next poll took the same trigger
        // again - and the mark itself was written to the state object captured here,
        // which a save rebind replaces, so it was lost and the greeting repeated.
        long previousJournalAt = state.lastProactiveJournalAt();
        boolean previousFirstMeetingDone = state.firstMeetingDone();
        boolean previousGoalInvitationOffered = state.goalInvitationOffered();
        long previousLastSpokeAt = lastSpokeAt;
        long previousRetryNotBefore = retryNotBefore;
        if (greeting) com.minesystem.goals.PackPlanningController.greetingStarted(state);
        if ("firstMeeting".equals(candidate.trigger)) state.markFirstMeetingDone();
        if ("goalInvitation".equals(candidate.trigger)) state.markGoalInvitationOffered();
        if (candidate.journalAt > 0) state.setLastProactiveJournalAt(candidate.journalAt);

        lastSpokeAt = System.currentTimeMillis();
        // Only cleared once the line is on its way. A provider that is down refuses every attempt,
        // and clearing this count on send would mean never reaching the backoff.
        retryNotBefore = 0L;
        lastRefusal = "";
        LOGGER.info("[minesystem] speaking unprompted ({}): {}", candidate.trigger, candidate.observation);

        AgentLoop.AgentCallback listener = new AgentLoop.AgentCallback() {
            @Override
            public void onChunk(String delta) {
            }

            @Override
            public void onComplete(String fullText) {
                onClientThread(() -> {
                    if (!callbackIsCurrent(state, personaId, session)) return;
                    if ((greeting || situation) && !firstMeetingFollowup.isCurrent(ticket)) return;
                    if (greeting) {
                        completedGreeting = fullText;
                        firstMeetingFollowup.greetingCompleted(ticket);
                        LOGGER.info("[minesystem] first-meeting greeting delivered; situation pending");
                    } else if (situation) {
                        firstMeetingFollowup.finish(ticket);
                        LOGGER.info("[minesystem] first-meeting situation delivered");
                        completedGreeting = null;
                    }
                    consecutiveFailures = 0;
                    retryNotBefore = 0L;
                    if (warningKind != null && warningSnapshot != null && fullText != null && !fullText.isBlank()) {
                        warningFollowThrough.recordPublishedWarning(warningKind, warningSnapshot, System.currentTimeMillis());
                    }
                });
            }

            @Override
            public void onError(String error) {
                failed(error);
            }

            @Override
            public void onCancelled(String partial) {
                failed("cancelled");
            }

            @Override
            public void onTruncated(String partial) {
                failed("truncated");
            }

            private void failed(String error) {
                onClientThread(() -> {
                    if (!callbackIsCurrent(state, personaId, session)) return;
                    if ((greeting || situation) && !firstMeetingFollowup.isCurrent(ticket)) return;
                    if (greeting) firstMeetingFollowup.finish(ticket);
                    if (situation) firstMeetingFollowup.situationFailed(ticket);
                    // A failed second message leaves only its handoff ready for retry.
                    if ("cancelled".equals(error)) {
                        if (pending == null) pending = candidate;
                        if (greeting) {
                            com.minesystem.goals.PackPlanningController.greetingCompleted(state);
                            if (!previousFirstMeetingDone) state.clearFirstMeeting();
                        }
                        if (invitation) state.restoreGoalInvitationOffered(previousGoalInvitationOffered);
                        if (candidate.journalAt > 0) state.restoreLastProactiveJournalAt(previousJournalAt);
                        lastSpokeAt = previousLastSpokeAt;
                        retryNotBefore = previousRetryNotBefore;
                        return;
                    }
                    CompanionContext current = AisysMod.companion();
                    failCandidate(current == null ? state : current.state(), candidate, previousJournalAt, previousFirstMeetingDone, error);
                });
            }
        };
        // Spoken like any other reply. The gate is applied here rather than left to the
        // caller, because it was left to the caller and this path did not apply it: an
        // unprompted line reached the HUD but was never read out.
        VoiceController voice = AisysMod.getVoice();
        AgentLoop.AgentCallback gated = voice == null ? listener : voice.gateReply(listener, greeting);
        AgentLoop.AgentCallback delivery = new AgentLoop.AgentCallback() {
            @Override public void onChunk(String delta) { gated.onChunk(delta); }
            @Override public void onLineBreak(String expression) { gated.onLineBreak(expression); }
            @Override public void onLineEnd(String line) { gated.onLineEnd(line); }
            @Override public void onComplete(String text) {
                // Generation and presentation are separate: the gates below still wait for voice/HUD.
                if (greeting) onClientThread(() -> {
                    if (!callbackIsCurrent(state, personaId, session) || !firstMeetingFollowup.isCurrent(ticket)) return;
                    completedGreeting = text;
                    firstMeetingFollowup.greetingCompleted(ticket);
                    // The greeting's request is finished: the route analysis runs on its own thread and need not wait
                    // for the subtitle, which held it until the user's first message started it instead.
                    com.minesystem.goals.PackPlanningController.greetingCompleted(state);
                    LOGGER.info("[minesystem] first-meeting greeting generated; waiting for presentation");
                });
                gated.onComplete(text);
            }
            @Override public void onError(String reason) { gated.onError(reason); }
            @Override public void onCancelled(String text) { gated.onCancelled(text); }
            @Override public void onTruncated(String text) { gated.onTruncated(text); }
        };
        if (situation) {
            loop.sendFirstMeetingSituation(candidate.observation, instruction, delivery);
        } else if (!loop.sendProactive(candidate.observation, instruction, greeting, delivery)) {
            // Admission lost to a user request after refusal checks. Do not consume the candidate or its marks.
            if (pending == null) pending = candidate;
            if (greeting) {
                firstMeetingFollowup.finish(ticket);
                com.minesystem.goals.PackPlanningController.greetingCompleted(state);
                if (!previousFirstMeetingDone) state.clearFirstMeeting();
            }
            if (invitation) state.restoreGoalInvitationOffered(previousGoalInvitationOffered);
            if (candidate.journalAt > 0) state.restoreLastProactiveJournalAt(previousJournalAt);
            lastSpokeAt = previousLastSpokeAt;
            retryNotBefore = previousRetryNotBefore;
            lastRefusal = "";
        }
    }

    private boolean callbackIsCurrent(CompanionState state, String personaId, long session) {
        CompanionContext context = AisysMod.companion();
        Persona persona = PersonaRegistry.active();
        return session == sessionGeneration && context != null
                && Objects.equals(bindingIdentity(context.state()), bindingIdentity(state))
                && Objects.equals(personaId, persona == null ? null : persona.id);
    }

    private static void onClientThread(Runnable action) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft != null) minecraft.execute(action);
    }
    private void failCandidate(CompanionState state, Candidate candidate,
                               long previousJournalAt, boolean previousFirstMeetingDone,
                               String error) {
        if ("firstMeeting".equals(candidate.trigger) && !previousFirstMeetingDone) {
            state.clearFirstMeeting();
        }
        if (candidate.journalAt > 0) {
            state.restoreLastProactiveJournalAt(previousJournalAt);
        }
        consecutiveFailures++;
        long delay = retryDelayMs(consecutiveFailures);
        retryNotBefore = System.currentTimeMillis() + delay;
        LOGGER.warn("[minesystem] unprompted line failed ({} in a row, next try in {}s): {}",
                consecutiveFailures, delay / 1000, error);
    }

    /**
     * The author's prompt with the fact folded in. An author who never wrote the
     * placeholder still gets a working instruction - the fact is appended as its
     * own line - so a persona can be written without knowing it exists.
     */
    static String instructionFor(Persona persona, String observation) {
        if (persona == null || persona.proactive == null
                || persona.proactive.prompt == null || persona.proactive.prompt.isBlank()) {
            return "";
        }
        return renderPrompt(persona.proactive.prompt, observation);
    }

    /** Builds the scene-specific instruction while keeping persona wording editable. */
    static String instructionFor(Persona persona, String observation, String trigger) {
        if ("goalInvitation".equals(trigger)) {
            // Not a reaction to an observation, so no fact is appended unless the text asks for one.
            String invitation = PromptSettings.current().proactiveGoalInvitation;
            if (invitation == null) return "";
            return invitation.contains("{observation}")
                    ? invitation.replace("{observation}", observation == null ? "" : observation) : invitation;
        }
        if ("firstMeeting".equals(trigger)) {
            return renderPrompt(PromptSettings.current().firstMeeting, observation);
        }
        if ("firstMeetingSituation".equals(trigger)) {
            return renderPrompt(PromptSettings.current().firstMeetingSituation, observation);
        }
        // Ordinary lines and deaths: the shared rules, then the persona's own wording (how she
        // speaks, nothing more), then the death rule when the player has just died.
        String author = instructionFor(persona, observation);
        String common = PromptSettings.current().proactive;
        String base;
        if (common == null || common.isBlank()) base = author;
        else if (author == null || author.isBlank()) base = renderPrompt(common, observation);
        else base = renderPrompt(common, observation) + "\n" + author;
        if ("playerDeath".equals(trigger)) {
            String death = PromptSettings.current().proactivePlayerDeath;
            if (death != null && !death.isBlank()) base = base.isBlank() ? death : base + "\n" + death;
        }
        return base;
    }

    private static String renderPrompt(String prompt, String observation) {
        if (prompt == null || prompt.isBlank()) return "";
        String fact = observation == null ? "" : observation;
        if (prompt.contains("{observation}")) return prompt.replace("{observation}", fact);
        return prompt + "\n（观察到的情况：" + fact + "）";
    }

    /** Ordering of affinity tiers, so gates compare qualitative levels. */
    static int rank(String tier) {
        if (tier == null) return 0;
        return switch (tier) {
            case Affinity.VERY_LOW -> 0;
            case Affinity.LOW -> 1;
            case Affinity.NEUTRAL -> 2;
            case Affinity.HIGH -> 3;
            case Affinity.VERY_HIGH -> 4;
            default -> 0;
        };
    }

    private static String dimensionLabel(String dimension) {
        return Affinity.dimensionLabel(dimension);
    }

    private static String tierLabel(String tier) {
        return Affinity.tierLabel(tier);
    }

    private void settleNonPlanningFollowThrough(Player player) {
        if (player == null) return;
        CompanionContext context = AisysMod.companion();
        CompanionState state = context == null || !context.isActivated() ? null : context.state();
        if (state == null || state.isReadOnly()) return;
        long now = System.currentTimeMillis();
        if (warningFollowThrough.hasPending()) {
            var snap = snapshotPlayerForWarning(player,
                    warningFollowThrough.pendingDurabilityItemId(),
                    warningFollowThrough.pendingDurabilityDamage());
            java.time.LocalDate today = java.time.LocalDate.ofInstant(
                    java.time.Instant.ofEpochMilli(now), java.time.ZoneId.systemDefault());
            for (var event : warningFollowThrough.pollFollowThrough(snap, now, today)) {
                com.minesystem.affinity.AffinityPolicy.apply(state, event);
            }
        }
        String owner = state.affinityOwnerKey();
        if (state.publishedAdviceEvidence().hasPendingItems(owner)) {
            List<String> pendingItems = state.publishedAdviceEvidence().pendingItemIds(owner, now);
            if (!pendingItems.isEmpty()) {
                java.util.Set<String> wanted = new java.util.HashSet<>(pendingItems);
                java.util.Map<String, Integer> counts = new java.util.HashMap<>();
                java.util.Map<String, String> names = new java.util.HashMap<>();
                scanInventoryForIds(player, wanted, counts, names);
                for (String itemId : pendingItems) {
                    int live = counts.getOrDefault(itemId, 0);
                    if (live > 0) {
                        com.minesystem.affinity.PublishedAdviceEvidence.settleItemInventory(
                                state, itemId, live, names.getOrDefault(itemId, itemId), now);
                    }
                }
            }
        }
    }

    private static boolean isLowDurabilityTool(net.minecraft.world.item.ItemStack stack) {
        if (stack == null || stack.isEmpty() || !stack.isDamageableItem()) return false;
        int max = stack.getMaxDamage();
        if (max < 20) return false;
        int remaining = max - stack.getDamageValue();
        return remaining > 0 && remaining <= Math.max(5, max / 10);
    }

    private static com.minesystem.affinity.WarningFollowThrough.Snapshot snapshotPlayerForWarning(
            Player player, String pendingToolId, int pendingToolDamage) {
        if (player == null) return null;
        net.minecraft.world.item.ItemStack main = player.getMainHandItem();
        String mainId = "";
        int mainDamage = 0;
        int mainMax = 0;
        boolean damageable = false;
        if (main != null && !main.isEmpty()) {
            var key = net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(main.getItem());
            if (key != null) mainId = key.toString();
            damageable = main.isDamageableItem();
            if (damageable) {
                mainDamage = main.getDamageValue();
                mainMax = main.getMaxDamage();
            }
        }
        boolean stowed = false;
        if (pendingToolId != null && !pendingToolId.isBlank() && !pendingToolId.equals(mainId)) {
            stowed = hasIntactToolOutsideMainHand(player, pendingToolId, pendingToolDamage);
        }
        int blockLight = 0;
        if (player.level() != null) {
            blockLight = player.level().getBrightness(net.minecraft.world.level.LightLayer.BLOCK, player.blockPosition());
        }
        return new com.minesystem.affinity.WarningFollowThrough.Snapshot(
                player.isAlive(),
                player.getHealth(),
                player.getMaxHealth(),
                player.getFoodData().getFoodLevel(),
                mainId,
                mainDamage,
                mainMax,
                damageable,
                stowed,
                player.isSleeping(),
                blockLight);
    }

    private static boolean hasIntactToolOutsideMainHand(Player player, String itemId, int maxObservedDamage) {
        var inv = player.getInventory();
        int selected = inv.selected;
        for (int i = 0; i < inv.items.size(); i++) {
            if (i == selected) continue;
            if (matchesIntactTool(inv.items.get(i), itemId, maxObservedDamage)) return true;
        }
        for (var stack : inv.offhand) {
            if (matchesIntactTool(stack, itemId, maxObservedDamage)) return true;
        }
        return false;
    }

    private static boolean matchesIntactTool(net.minecraft.world.item.ItemStack stack, String itemId, int maxObservedDamage) {
        if (stack == null || stack.isEmpty()) return false;
        var key = net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(stack.getItem());
        if (key == null || !itemId.equals(key.toString())) return false;
        return !stack.isDamageableItem() || maxObservedDamage < 0 || stack.getDamageValue() <= maxObservedDamage + 2;
    }

    private static void scanInventoryForIds(Player player, java.util.Set<String> wanted,
                                            java.util.Map<String, Integer> counts,
                                            java.util.Map<String, String> names) {
        var inv = player.getInventory();
        java.util.function.Consumer<net.minecraft.world.item.ItemStack> visit = stack -> {
            if (stack == null || stack.isEmpty()) return;
            var key = net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(stack.getItem());
            if (key == null) return;
            String id = key.toString().toLowerCase(java.util.Locale.ROOT);
            if (!wanted.contains(id)) return;
            counts.merge(id, stack.getCount(), Integer::sum);
            names.computeIfAbsent(id, k -> {
                try { return stack.getHoverName().getString(); }
                catch (Throwable ignored) { return id; }
            });
        };
        inv.items.forEach(visit);
        inv.offhand.forEach(visit);
        inv.armor.forEach(visit);
    }
}
