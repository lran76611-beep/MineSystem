package com.minesystem;

import com.minesystem.affinity.Affinity;
import com.minesystem.affinity.AffinityLog;
import com.minesystem.agent.PromptBuilder;
import com.minesystem.goals.BaseGoal;
import com.minesystem.goals.GoalProgress;
import com.minesystem.goals.GoalSet;
import com.minesystem.persona.Persona;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Covers the pure logic that earlier bugs came from. */
class PromptAndStateTest {

    // ---- affinity ----

    @Test void clampsToRange() {
        Affinity a = new Affinity();
        a.set(Affinity.TRUST, 999);
        assertEquals(Affinity.MAX, a.get(Affinity.TRUST));
        a.set(Affinity.TRUST, -999);
        assertEquals(Affinity.MIN, a.get(Affinity.TRUST));
    }

    @Test void tiersMapFromValue() {
        assertEquals(Affinity.VERY_LOW, Affinity.tierOf(9));
        assertEquals(Affinity.LOW, Affinity.tierOf(10));
        assertEquals(Affinity.NEUTRAL, Affinity.tierOf(30));
        assertEquals(Affinity.HIGH, Affinity.tierOf(55));
        assertEquals(Affinity.VERY_HIGH, Affinity.tierOf(80));
    }

    @Test void trustLossOutweighsGain() {
        Affinity a = new Affinity();
        a.set(Affinity.TRUST, 10);
        int gained = a.apply(Affinity.TRUST, 5);
        int lost = a.apply(Affinity.TRUST, -5);
        assertTrue(Math.abs(lost) > Math.abs(gained), "trust should fall faster than it rises");
    }

    @Test void trustCanRecoverAfterLoss() {
        Affinity a = new Affinity();
        a.apply(Affinity.TRUST, -8);
        int before = a.get(Affinity.TRUST);
        a.apply(Affinity.TRUST, 5);
        assertTrue(a.get(Affinity.TRUST) > before, "trust must have a way back");
    }

    @Test void regardIgnoresNegativeDeltas() {
        Affinity a = new Affinity();
        a.apply(Affinity.REGARD, 6);
        int after = a.get(Affinity.REGARD);
        assertEquals(0, a.apply(Affinity.REGARD, -5), "regard must not drop");
        assertEquals(after, a.get(Affinity.REGARD));
    }

    // ---- goals ----

    private static GoalSet sampleSet() {
        GoalSet set = new GoalSet();
        set.id = "t";
        set.nodes.add(node("start", new String[]{}, ""));
        set.nodes.add(node("mid", new String[]{"start"}, ""));
        set.nodes.add(node("a", new String[]{"mid"}, "route"));
        set.nodes.add(node("b", new String[]{"mid"}, "route"));
        set.nodes.add(node("final", new String[]{"mid"}, ""));
        return set;
    }

    private static BaseGoal node(String id, String[] requires, String branch) {
        BaseGoal g = new BaseGoal();
        g.id = id;
        g.title = id;
        for (String r : requires) g.requires.add(r);
        g.branch = branch;
        return g;
    }

    @Test void lockedUntilPrerequisitesDone() {
        GoalSet set = sampleSet();
        GoalProgress p = new GoalProgress("t");
        List<BaseGoal> avail = p.available(set);
        assertEquals(1, avail.size());
        assertEquals("start", avail.get(0).id);

        p.complete("start");
        avail = p.available(set);
        assertEquals(1, avail.size());
        assertEquals("mid", avail.get(0).id);
    }

    @Test void branchOffersBothThenHidesTakenSibling() {
        GoalSet set = sampleSet();
        GoalProgress p = new GoalProgress("t");
        p.complete("start");
        p.complete("mid");

        List<BaseGoal> options = p.branchOptions(set, "route");
        assertEquals(2, options.size(), "both routes should be open");
        assertTrue(p.isOpenChoice(set, "route"));

        p.chooseBranch("route", "a");
        assertFalse(p.isOpenChoice(set, "route"));
        List<BaseGoal> after = p.available(set);
        assertTrue(after.stream().anyMatch(g -> g.id.equals("a")));
        assertFalse(after.stream().anyMatch(g -> g.id.equals("b")), "sibling route must disappear");
    }

    @Test void validationCatchesUnreachableRequirement() {
        GoalSet set = sampleSet();
        // final requires mid (fine). Now make an extra node require a branch node.
        BaseGoal broken = node("broken", new String[]{"a"}, "");
        set.nodes.add(broken);
        List<String> warnings = set.validate();
        assertTrue(warnings.stream().anyMatch(w -> w.contains("broken") && w.contains("unreachable")),
                "should flag requiring a branch node: " + warnings);
    }

    // ---- prompt ----

    @Test void theSystemPromptCarriesPersonaAndHidesRawNumbers() {
        Persona persona = new Persona();
        persona.id = "t";
        persona.name = "测试";
        persona.identity = "我是一个测试人格。";
        persona.bottomLine = new String[]{"不做坏事。"};
        persona.affinityLines.put(Affinity.TRUST, java.util.Map.of(Affinity.HIGH, "直说边界"));
        persona.affinityLines.put(Affinity.REGARD, java.util.Map.of(Affinity.HIGH, "认可证据"));

        Affinity affinity = new Affinity();
        affinity.set(Affinity.TRUST, 55);
        affinity.set(Affinity.REGARD, 55);
        GoalSet set = sampleSet();

        String prompt = PromptBuilder.build(persona, affinity, set);

        assertTrue(prompt.contains("我是一个测试人格。"), "identity present");
        assertTrue(prompt.contains("不做坏事。"), "bottom line present");
        assertTrue(prompt.contains("直说边界"), "affinity row injected");
        assertTrue(prompt.contains("认可（较高）"));
        assertTrue(prompt.contains("较高"));
        assertFalse(prompt.contains("55"), "raw affinity number must not leak into the prompt");
    }

    @Test void theFactsThatChangeTravelWithTheTurnInstead() {
        // The cache rule the split exists for. A provider caches a prefix of the request, so a fact
        // that changes while the conversation is open must not sit near the top of it: one changed
        // byte re-charges every token after it, and what came after it was the whole conversation.
        // The player's coordinates did exactly that, once per turn.
        Persona persona = new Persona();
        persona.id = "t";
        persona.name = "测试";
        persona.identity = "我是一个测试人格。";
        persona.bottomLine = new String[]{"不做坏事。"};
        persona.affinityLines.put(Affinity.TRUST, java.util.Map.of(Affinity.HIGH, "直说边界"));

        Affinity affinity = new Affinity();
        affinity.set(Affinity.TRUST, 55);
        AffinityLog log = new AffinityLog();
        log.record(Affinity.TRUST, 5, "完成了任务");

        GoalSet set = sampleSet();
        GoalProgress progress = new GoalProgress("t");

        String prompt = PromptBuilder.build(persona, affinity, set);
        String situation = PromptBuilder.situation(set, progress, List.of("3天前 首次抵达 沙漠"), log);

        assertFalse(prompt.contains("完成了任务"), "a reason that changes must leave the cached half");
        assertFalse(prompt.contains("3天前 首次抵达 沙漠"), "so must the journal");
        assertFalse(prompt.contains("start"), "so must the unlocked nodes: " + prompt);

        assertTrue(situation.contains("完成了任务"), "the reason travels with the turn");
        assertFalse(situation.contains("+5"), "raw affinity delta must not leak into situation");
        assertFalse(situation.contains("信任 +5"), "qualitative evidence must not expose numeric movement");
        assertTrue(situation.contains("3天前 首次抵达 沙漠"), "so does the journal");
        assertTrue(situation.contains("start"), "and the unlocked nodes: " + situation);
        assertTrue(situation.contains("进度"), "and the progress number: " + situation);

        // The invariant the cache rests on, asserted rather than assumed: same inputs, same bytes,
        // every time. A prompt carrying a clock or a fresh id would pass every other test here.
        assertEquals(prompt, PromptBuilder.build(persona, affinity, set));
    }

    @Test void facetsUnlockOnlyAboveThreshold() {
        Persona persona = new Persona();
        persona.facets = new java.util.ArrayList<>();
        Persona.Facet facet = new Persona.Facet();
        facet.title = "深交";
        facet.line = "开始说自己的事";
        facet.requires.put(Affinity.CLOSENESS, 50);
        facet.requires.put(Affinity.TRUST, 50);
        persona.facets.add(facet);

        Affinity low = new Affinity();
        low.set(Affinity.CLOSENESS, 20);
        assertTrue(PromptBuilder.unlockedFacets(persona, low).isEmpty());

        Affinity high = new Affinity();
        high.set(Affinity.CLOSENESS, 60);
        high.set(Affinity.TRUST, 60);
        assertEquals(1, PromptBuilder.unlockedFacets(persona, high).size());
    }

    @Test void zeroAndPositiveStoryFacetThresholdsKeepTheirExistingSemantics() {
        Persona persona = new Persona();
        persona.id = "floor-test";
        persona.backstory.chapters.clear();
        Persona.Chapter zero = new Persona.Chapter(); zero.id = "zero"; zero.requires.put(Affinity.TRUST, 0);
        Persona.Chapter positive = new Persona.Chapter(); positive.id = "positive"; positive.requires.put(Affinity.TRUST, 10);
        persona.backstory.chapters.add(zero); persona.backstory.chapters.add(positive);
        Persona.Facet zeroFacet = new Persona.Facet(); zeroFacet.title = "zero"; zeroFacet.requires.put(Affinity.TRUST, 0);
        Persona.Facet positiveFacet = new Persona.Facet(); positiveFacet.title = "positive"; positiveFacet.requires.put(Affinity.TRUST, 10);
        zeroFacet.line = "available from the start";
        positiveFacet.line = "available after trust grows";
        persona.facets.add(zeroFacet); persona.facets.add(positiveFacet);

        Affinity affinity = new Affinity();
        assertTrue(PromptBuilder.unlockedFacets(persona, affinity).stream().anyMatch(s -> s.contains("zero")));
        assertFalse(PromptBuilder.unlockedFacets(persona, affinity).stream().anyMatch(s -> s.contains("positive")));
        var progress = new com.minesystem.persona.StoryProgress();
        assertTrue(progress.refresh(persona, affinity));
        assertTrue(progress.isUnlocked(persona.id, "zero"));
        assertFalse(progress.isUnlocked(persona.id, "positive"));
        affinity.set(Affinity.TRUST, 10);
        assertTrue(progress.refresh(persona, affinity));
        assertTrue(progress.isUnlocked(persona.id, "positive"));
        affinity.set(Affinity.TRUST, 0);
        assertFalse(progress.refresh(persona, affinity));
        assertTrue(progress.isUnlocked(persona.id, "positive"), "durable unlock does not regress when standing changes");
    }

    // ---- affinity tool guardrails ----

    private static com.minesystem.state.CompanionState freshState() {
        // A throwaway directory keeps the test independent of any real config.
        java.io.File dir = new java.io.File(System.getProperty("java.io.tmpdir"),
                "aisys-test-" + java.util.UUID.randomUUID());
        return com.minesystem.state.CompanionState.load(dir);
    }

    @Test void adjustRejectsUnknownDimension() {
        var state = freshState();
        String problem = com.minesystem.affinity.AffinityTools.validate(
                state, "nonsense", 3, "reason");
        assertNotNull(problem);
        assertTrue(problem.contains("unknown dimension"));
    }

    @Test void adjustRequiresReason() {
        var state = freshState();
        assertNotNull(com.minesystem.affinity.AffinityTools.validate(
                state, Affinity.TRUST, 2, ""));
        assertNotNull(com.minesystem.affinity.AffinityTools.validate(
                state, Affinity.TRUST, 2, "   "));
    }

    @Test void adjustRejectsOversizedStep() {
        var state = freshState();
        String problem = com.minesystem.affinity.AffinityTools.validate(
                state, Affinity.TRUST, 50, "too much");
        assertNotNull(problem);
        assertTrue(problem.contains("at most"));
    }

    @Test void adjustRejectsLoweringRegard() {
        var state = freshState();
        String problem = com.minesystem.affinity.AffinityTools.validate(
                state, Affinity.REGARD, -3, "was clumsy");
        assertNotNull(problem);
    }

    @Test void adjustAcceptsReasonableChange() {
        var state = freshState();
        assertNull(com.minesystem.affinity.AffinityTools.validate(
                state, Affinity.CLOSENESS, 3, "they shared something personal"));
    }

    @Test void dailyCapStopsRepeatedSelfAdjustment() {
        var state = freshState();
        // Simulate the companion nudging itself repeatedly over one day.
        for (int i = 0; i < 3; i++) {
            state.affinityLog().record(Affinity.CLOSENESS, 5,
                    com.minesystem.affinity.AffinityTools.AI_MARKER + "self");
        }
        String problem = com.minesystem.affinity.AffinityTools.validate(
                state, Affinity.CLOSENESS, 5, "again");
        assertNotNull(problem, "cap should have engaged after 15 points of self-movement");
        assertTrue(problem.contains("daily limit"));
    }
}
