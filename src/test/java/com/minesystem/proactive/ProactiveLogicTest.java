package com.minesystem.proactive;

import com.minesystem.affinity.Affinity;
import com.minesystem.persona.Persona;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
/**
 * The proactive side that can be checked without a game: affinity gate ordering,
 * the author's prompt with the observation folded in, and the settings' clamping.
 *
 * <p>The gate logic is the part worth pinning down. It reads as "does this persona
 * have permission to speak yet", and getting the tier order backwards would make a
 * companion who barely knows the player the most talkative one.
 */
class ProactiveLogicTest {

    // ---- affinity gates ----------------------------------------------------
    @Test void builtInPersonasPermitInitialAffinityButAnExplicitCustomGateStillApplies() throws Exception {
        com.google.gson.Gson gson = new com.google.gson.Gson();
        Persona observer;
        Persona demon;
        try (var stream = getClass().getResourceAsStream("/assets/minesystem/personas/observer/persona.json")) {
            observer = gson.fromJson(new java.io.InputStreamReader(stream, java.nio.charset.StandardCharsets.UTF_8), Persona.class);
        }
        try (var stream = getClass().getResourceAsStream("/assets/minesystem/personas/demon/persona.json")) {
            demon = gson.fromJson(new java.io.InputStreamReader(stream, java.nio.charset.StandardCharsets.UTF_8), Persona.class);
        }
        assertTrue(observer.proactive.usable(), "observer is authored to speak first");
        assertTrue(demon.proactive.usable(), "demon is authored to speak first");
        assertNull(ProactiveController.failedAffinityGate(observer, new Affinity()),
                "explicit zero thresholds must permit a newly met observer");
        assertNull(ProactiveController.failedAffinityGate(demon, new Affinity()),
                "an empty gate list must permit a newly met demon");

        Persona custom = new Persona();
        Persona.Proactive.Gate gate = new Persona.Proactive.Gate();
        gate.dimension = Affinity.CLOSENESS;
        gate.minValue = 1;
        custom.proactive.affinityGates.add(gate);
        assertNotNull(ProactiveController.failedAffinityGate(custom, new Affinity()),
                "player-authored explicit thresholds remain enforced");
        Affinity enough = new Affinity();
        enough.set(Affinity.CLOSENESS, 1);
        assertNull(ProactiveController.failedAffinityGate(custom, enough));
    }

    @Test void legacyTierAndNumericGateSemanticsRemainDistinct() {
        Persona persona = new Persona();
        Persona.Proactive.Gate gate = new Persona.Proactive.Gate();
        gate.dimension = Affinity.CLOSENESS;
        gate.minTier = Affinity.HIGH;
        persona.proactive.affinityGates.add(gate);
        Affinity affinity = new Affinity();
        affinity.set(Affinity.CLOSENESS, 54);
        assertNotNull(ProactiveController.failedAffinityGate(persona, affinity),
                "legacy high tier begins at the 55-point boundary");
        affinity.set(Affinity.CLOSENESS, 55);

        gate.minValue = 1;
        affinity.set(Affinity.CLOSENESS, 0);
        assertNotNull(ProactiveController.failedAffinityGate(persona, affinity),
                "a configured positive gate rejects a zero-valued initial standing");
        affinity.set(Affinity.CLOSENESS, 1);
        assertNull(ProactiveController.failedAffinityGate(persona, affinity),
                "numeric threshold takes precedence over the legacy tier");
    }

    @Test void accumulatedAffinityCannotBypassGoalStage(@org.junit.jupiter.api.io.TempDir java.nio.file.Path root) throws Exception {
        java.nio.file.Path file = root.resolve("minesystem/affinity_stages.json");
        java.nio.file.Files.createDirectories(file.getParent());
        java.nio.file.Files.writeString(file, "{\"goalSets\":{\"line\":{\"baseCaps\":{\"closeness\":19},"
                + "\"stages\":[{\"id\":\"unlock\",\"goalIds\":[\"a\"],\"caps\":{\"closeness\":100}}]}}}");
        var stages = com.minesystem.affinity.AffinityStages.load(root.toFile());
        try {
            Persona persona = new Persona();
            Persona.Proactive.Gate gate = new Persona.Proactive.Gate();
            gate.dimension = Affinity.CLOSENESS; gate.minValue = 20;
            persona.proactive.affinityGates.add(gate);
            Affinity raw = new Affinity(); raw.set(Affinity.CLOSENESS, 80);
            var set = new com.minesystem.goals.GoalSet(); set.id = "line";
            var node = new com.minesystem.goals.BaseGoal(); node.id = "a"; set.nodes.add(node);
            var progress = new com.minesystem.goals.GoalProgress("line");
            org.junit.jupiter.api.Assertions.assertNotNull(ProactiveController.failedAffinityGate(persona, stages.project(raw, set, progress)));
            progress.complete("a");
            org.junit.jupiter.api.Assertions.assertNull(ProactiveController.failedAffinityGate(persona, stages.project(raw, set, progress)));
            assertEquals(80, raw.get(Affinity.CLOSENESS));
        } finally {
            com.minesystem.affinity.AffinityStages.load(root.resolve("reset").toFile());
        }
    }


    @Test
    void tierOrderRunsFromVeryLowToVeryHigh() {
        assertTrue(ProactiveController.rank(Affinity.VERY_LOW)
                < ProactiveController.rank(Affinity.LOW));
        assertTrue(ProactiveController.rank(Affinity.LOW)
                < ProactiveController.rank(Affinity.NEUTRAL));
        assertTrue(ProactiveController.rank(Affinity.NEUTRAL)
                < ProactiveController.rank(Affinity.HIGH));
        assertTrue(ProactiveController.rank(Affinity.HIGH)
                < ProactiveController.rank(Affinity.VERY_HIGH));
    }

    @Test
    void anUnknownTierRanksLowestSoItCannotOpenTheGate() {
        // A typo in a persona file must fail closed: it must not read as "very high".
        assertEquals(0, ProactiveController.rank("extremely_high"));
        assertEquals(ProactiveController.rank(Affinity.VERY_LOW),
                ProactiveController.rank("nonsense"));
    }

    @Test
    void aPersonaWithoutProactiveSpeechIsNotUsable() {
        Persona persona = new Persona();
        assertFalse(persona.proactive.enabled, "an old persona must default to silence");
        assertFalse(persona.proactive.usable());

        persona.proactive.enabled = true;
        assertFalse(persona.proactive.usable(), "enabled without words is not usable");

        persona.proactive.prompt = "说点什么。";
        assertTrue(persona.proactive.usable());
    }

    @Test
    void aGateIsUsableOnlyWithBothFields() {
        Persona.Proactive.Gate gate = new Persona.Proactive.Gate();
        assertFalse(gate.isUsable(), "an empty gate is not a requirement");

        gate.dimension = Affinity.CURIOSITY;
        assertTrue(gate.isUsable());

        gate.minTier = "";
        assertFalse(gate.isUsable(), "a gate without a criterion cannot be evaluated");

        gate.minValue = 0;
        assertTrue(gate.isUsable(), "a numeric requirement is sufficient without minTier");
        gate.minValue = null;
        assertFalse(gate.isUsable());

    }
    // ---- the author's prompt -----------------------------------------------

    @Test
    void theObservationReplacesThePlaceholder() {
        Persona persona = new Persona();
        persona.proactive.enabled = true;
        persona.proactive.prompt = "你注意到{observation}，说一句。";

        assertEquals("你注意到雨停了，说一句。",
                ProactiveController.instructionFor(persona, "雨停了"));
    }

    @Test
    void aPromptWithoutThePlaceholderStillGetsTheFact() {
        // An author who never heard of the placeholder must still get a working
        // instruction, or every persona written without it would react to nothing.
        Persona persona = new Persona();
        persona.proactive.enabled = true;
        persona.proactive.prompt = "可以主动开口，一两句。";

        String instruction = ProactiveController.instructionFor(persona, "玩家达成目标");

        assertTrue(instruction.startsWith("可以主动开口，一两句。"), instruction);
        assertTrue(instruction.contains("玩家达成目标"), instruction);
    }

    @Test
    void aPersonaWithoutAWordingProducesNoInstruction() {
        Persona persona = new Persona();
        assertEquals("", ProactiveController.instructionFor(persona, "任意事件"));
    }
    @Test
    void firstMeetingUsesOnlyItsInformationRequirements(@org.junit.jupiter.api.io.TempDir java.nio.file.Path root) {
        com.minesystem.config.PromptSettings.load(root.toFile());

        Persona persona = new Persona();
        persona.proactive = new Persona.Proactive();
        persona.proactive.prompt = "普通主动发言的句式参考，不应出现在初见中。";
        String instruction = ProactiveController.instructionFor(
                persona, "第一次见面，玩家在出生点", "firstMeeting");

        assertTrue(instruction.contains("第一次见面"), instruction);
        assertTrue(instruction.contains("系统"), instruction);
        assertTrue(instruction.contains("所有目标"), instruction);
        assertTrue(instruction.contains("初见不主动介绍生前经历"), instruction);
        assertTrue(instruction.contains("身份与称呼"), instruction);
        assertTrue(instruction.contains("公开代号"), instruction);
        assertTrue(instruction.contains("已经与用户建立绑定关系"), instruction);
        assertTrue(instruction.contains("用户是你的宿主"), instruction);
        assertTrue(instruction.contains("引导并协助用户"), instruction);
        assertTrue(instruction.contains("查阅资料和发布任务"), instruction);
        assertTrue(instruction.contains("个性化收尾"), instruction);
        assertTrue(instruction.contains("最后用一句符合当前人格身份与个性"), instruction);
        assertTrue(instruction.contains("分工"), instruction);
        assertFalse(instruction.contains("第二条消息"), instruction);
        assertTrue(instruction.contains("初次问候聚焦身份与联络方式"), instruction);
        assertFalse(instruction.contains("眼前处境："), instruction);
        assertTrue(instruction.contains("内部约束，不是介绍内容"), instruction);
        String introduction = instruction.substring(0, instruction.indexOf("【内部约束，不是介绍内容】"));
        assertFalse(introduction.contains("记忆边界"), instruction);
        assertFalse(introduction.contains("编造"), instruction);
        assertFalse(introduction.contains("虚构"), instruction);
        assertFalse(instruction.contains("普通主动发言的句式参考"), instruction);
        assertFalse(instruction.contains("保持一到两句"), instruction);
        assertFalse(instruction.contains("可以说"), instruction);
        assertFalse(instruction.contains("说一句"), instruction);
    }

    @Test void situationUsesItsSeparateEditablePrompt(@org.junit.jupiter.api.io.TempDir java.nio.file.Path root) {
        com.minesystem.config.PromptSettings settings = com.minesystem.config.PromptSettings.load(root.toFile());
        Persona persona = new Persona();
        persona.proactive.prompt = "普通主动发言不应进入第二条";
        String instruction = ProactiveController.instructionFor(persona, "问候之后", "firstMeetingSituation");
        assertTrue(instruction.startsWith(settings.firstMeetingSituation));
        assertFalse(instruction.contains(persona.proactive.prompt));
        assertFalse(instruction.contains("身份与称呼："));
        settings.firstMeetingSituation = "自定义后续：{observation}";
        assertEquals("自定义后续：问候之后", ProactiveController.instructionFor(persona, "问候之后", "firstMeetingSituation"));
        com.minesystem.config.PromptSettings.load(root.resolve("restore").toFile());
    }


    // ---- settings ----------------------------------------------------------

    @Test
    void defaultsAreTheDocumentedMiddlingPace() {
        ProactiveSettings settings = ProactiveSettings.load(
                new java.io.File(System.getProperty("java.io.tmpdir"),
                        "aisys-proactive-" + java.util.UUID.randomUUID()));
        assertTrue(settings.enabled);
        assertEquals(180, settings.minIntervalSeconds);
        assertEquals(300, settings.silenceSeconds);
        assertTrue(settings.triggers.journalEvent);
    }

    @Test
    void nonsenseNumbersAreClampedRatherThanTrusted() {
        ProactiveSettings settings = ProactiveSettings.load(
                new java.io.File(System.getProperty("java.io.tmpdir"),
                        "aisys-proactive-" + java.util.UUID.randomUUID()));
        settings.minIntervalSeconds = -5;
        settings.silenceSeconds = 1;
        settings.sanitise();

        assertTrue(settings.minIntervalSeconds >= 0);
        assertTrue(settings.silenceSeconds >= 30);
    }

    @Test
    void settingsSurviveARoundTrip(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir)
            throws Exception {
        ProactiveSettings settings = ProactiveSettings.load(dir.toFile());
        settings.enabled = false;
        settings.minIntervalSeconds = 240;
        settings.triggers.silence = false;
        settings.save();

        ProactiveSettings reloaded = ProactiveSettings.load(dir.toFile());
        assertFalse(reloaded.enabled);
        assertEquals(240, reloaded.minIntervalSeconds);
        assertFalse(reloaded.triggers.silence);
        assertTrue(reloaded.triggers.journalEvent, "untouched switches keep their defaults");
    }

    // ---- the request shape ------------------------------------------------

    @Test
    void anUnpromptedTurnCarriesTheSituationAndNoTaskWording() {
        // Two things this line must do and one it must not.
        //
        // It exists at all because not every endpoint accepts a conversation with no
        // user turn: the gateway in use answers that shape with HTTP 400. It states
        // the situation so the model has something to react to.
        //
        // It deliberately does NOT explain the task. Wording like "now it is your turn
        // to speak" invites the model to answer the instructions rather than speak,
        // and a planning paragraph came back ahead of the real line - which is the
        // difference from an ordinary turn that has something said to it.
        String prompt = com.minesystem.agent.AgentLoop.proactivePromptForTest("第一次见面");
        assertTrue(prompt.contains("第一次见面"), prompt);
        assertFalse(prompt.contains("主动开口"), "no task wording: " + prompt);
        assertFalse(prompt.contains("轮到你"), "no task wording: " + prompt);
    }

    @Test
    void theSyntheticUserLineIsDistinctFromARealMessage() {
        // It must not read like something the player said, or the model would treat
        // the player as having spoken.
        String prompt = com.minesystem.agent.AgentLoop.proactivePromptForTest("雨停了");
        assertTrue(prompt.startsWith("（"), "it is marked as an aside, not speech: " + prompt);
        assertFalse(prompt.contains("玩家说"), prompt);
    }

    // ---- retry backoff -----------------------------------------------------

    @Test
    void aFailedLineIsRetriedButNotImmediately() {
        // Retrying is right: the failure produced no speech and the moment was never used. What was
        // wrong was retrying straight away. onError cleared the cooldown stamp, so the next poll -
        // one second later - sent the whole prompt again; against a provider that was down this ran
        // for seven minutes, one request every nine seconds. Observed in a real session.
        assertTrue(ProactiveController.retryDelayMs(1) > 0, "a failure must earn a wait");

        // It grows, so a lasting outage backs off instead of hammering.
        assertTrue(ProactiveController.retryDelayMs(2) > ProactiveController.retryDelayMs(1));
        assertTrue(ProactiveController.retryDelayMs(3) > ProactiveController.retryDelayMs(2));
    }

    @Test
    void theBackoffIsBounded() {
        // It has to cap: an unbounded doubling would eventually overflow, and a wait measured in days
        // would mean the companion never speaks again after an outage.
        long capped = ProactiveController.retryDelayMs(50);
        assertEquals(ProactiveController.retryDelayMs(40), capped,
                "past the cap every attempt waits the same");
        assertTrue(capped <= 600_000L, "the cap must stay within ten minutes, got " + capped);
        // And the first retry is short enough to still feel like a retry rather than giving up.
        assertTrue(ProactiveController.retryDelayMs(1) <= 60_000L,
                "the first wait must be short, got " + ProactiveController.retryDelayMs(1));
    }

    @Test
    void noFailuresMeansNoWait() {
        // The ordinary case: the success path leaves no backoff behind, so the next candidate is
        // governed only by the normal minimum interval.
        assertEquals(0L, ProactiveController.retryDelayMs(0));
        assertEquals(0L, ProactiveController.retryDelayMs(-1));
    }

    @Test
    void planningSpeechResetsCooldownConsumesJournalAndDropsOrdinaryCandidate(
            @org.junit.jupiter.api.io.TempDir java.nio.file.Path root) throws Exception {
        ProactiveSettings settings = ProactiveSettings.load(root.toFile());
        settings.minIntervalSeconds = 120;
        ProactiveController controller = new ProactiveController(settings);
        com.minesystem.state.CompanionState state =
                com.minesystem.state.CompanionState.load(root.resolve("world").toFile());
        state.journal().record(com.minesystem.journal.JournalEntry.QUEST_DONE, "q1", "木镐任务");
        long recordedAt = state.journal().recent(1).get(0).at;

        // Seed a queued journalEvent candidate as if ProactiveController noticed task completion during planning.
        var candidateClass = Class.forName("com.minesystem.proactive.ProactiveController$Candidate");
        var ctor = candidateClass.getDeclaredConstructor(String.class, String.class, Long.class, long.class);
        ctor.setAccessible(true);
        var pendingField = ProactiveController.class.getDeclaredField("pending");
        pendingField.setAccessible(true);
        pendingField.set(controller, ctor.newInstance("journalEvent", "完成任务 木镐任务", 60_000L, recordedAt));
        assertTrue(controller.hasCandidate());

        controller.onPlanningSpoken(state);

        assertFalse(controller.hasCandidate(), "ordinary journalEvent candidate must be dropped after planning spoke");
        assertTrue(controller.secondsUntilInterval() > 0, "cooldown must reset after planning handoff speaks");
        assertTrue(state.lastProactiveJournalAt() >= recordedAt, "journal watermark must advance past covered completion");
    }
}
