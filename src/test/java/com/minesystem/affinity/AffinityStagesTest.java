package com.minesystem.affinity;

import com.minesystem.goals.BaseGoal;
import com.minesystem.goals.GoalProgress;
import com.minesystem.goals.GoalSet;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class AffinityStagesTest {
    @TempDir Path root;
    @AfterEach void reset() { AffinityStages.load(root.resolve("reset").toFile()); }

    private Path file() { return root.resolve("minesystem/affinity_stages.json"); }
    private AffinityStages rules(String json) throws Exception {
        Files.createDirectories(file().getParent());
        Files.writeString(file(), json);
        return AffinityStages.load(root.toFile());
    }
    private GoalSet set(String... ids) {
        GoalSet set = new GoalSet(); set.id = "line";
        for (String id : ids) { BaseGoal node = new BaseGoal(); node.id = id; set.nodes.add(node); }
        return set;
    }
    private String config(String stages) {
        return "{\"goalSets\":{\"line\":{\"baseCaps\":{\"closeness\":19,\"trust\":20},\"stages\":" + stages + "}}}";
    }

    @Test void missingFileCreatesDisabledRules() throws Exception {
        AffinityStages stages = AffinityStages.load(root.toFile());
        assertTrue(Files.isRegularFile(file()));
        assertEquals(100, stages.caps(set("a"), new GoalProgress("line")).get("closeness"));
    }
    @Test void emptyAndNullFilesAreAuthoritativeAndUnchanged() throws Exception {
        for (String text : new String[]{"{}", "null", "{\"goalSets\":null}", "{\"goalSets\":{\"line\":null}}"}) {
            AffinityStages stages = rules(text);
            assertEquals(100, stages.caps(set("a"), new GoalProgress("line")).get("closeness"));
            assertEquals(text, Files.readString(file()));
        }
    }
    @Test void goalLineRequiresExactSetAndProgressIdentity() throws Exception {
        AffinityStages stages = rules(config("[]"));
        GoalSet set = set("a");
        assertEquals(100, stages.caps(set, new GoalProgress("other")).get("closeness"));
        assertEquals(100, stages.caps(set, null).get("closeness"));
        assertEquals(100, stages.caps(null, new GoalProgress("line")).get("closeness"));
        set.id = " line";
        assertEquals(100, stages.caps(set, new GoalProgress(" line")).get("closeness"));
    }
    @Test void allMilestonesMustExistAndBeCompleted() throws Exception {
        AffinityStages stages = rules(config("[{\"id\":\"one\",\"goalIds\":[\"a\",\"b\"],\"caps\":{\"closeness\":59}}]"));
        GoalProgress progress = new GoalProgress("line"); progress.complete("a");
        assertEquals(19, stages.caps(set("a", "b"), progress).get("closeness"));
        progress.complete("b");
        assertEquals(59, stages.caps(set("a", "b"), progress).get("closeness"));
        assertEquals(19, stages.caps(set("a"), progress).get("closeness"));
    }
    @Test void milestonesAndPercentageAreAndConditionsAtInclusiveBoundary() throws Exception {
        AffinityStages stages = rules(config("[{\"id\":\"one\",\"goalIds\":[\"a\"],\"minCompletionPercent\":50,\"caps\":{\"closeness\":59}}]"));
        GoalSet set = set("a", "b", "c", "d"); GoalProgress progress = new GoalProgress("line");
        progress.complete("b"); progress.complete("c");
        assertEquals(19, stages.caps(set, progress).get("closeness"));
        progress = new GoalProgress("line"); progress.complete("a");
        assertEquals(19, stages.caps(set, progress).get("closeness"));
        progress.complete("b");
        assertEquals(59, stages.caps(set, progress).get("closeness"));
    }
    @Test void percentageUsesBranchAwareProgressAndRejectsAbandonedMilestone() throws Exception {
        GoalSet set = set("a", "b", "c");
        set.node("b").branch = "choice"; set.node("c").branch = "choice";
        GoalProgress progress = new GoalProgress("line"); progress.chooseBranch("choice", "b");
        progress.complete("a"); progress.complete("b"); progress.complete("c");
        AffinityStages stages = rules(config("[{\"id\":\"percent\",\"minCompletionPercent\":100,\"caps\":{\"closeness\":59}},"
                + "{\"id\":\"abandoned\",\"goalIds\":[\"c\"],\"caps\":{\"closeness\":100}}]"));
        assertEquals(59, stages.caps(set, progress).get("closeness"));
    }
    @Test void unlockedStagesMergeMaximumPerDimensionIndependentOfOrder() throws Exception {
        String first = "{\"id\":\"high\",\"goalIds\":[\"a\"],\"caps\":{\"closeness\":80}}";
        String second = "{\"id\":\"low\",\"goalIds\":[\"a\"],\"caps\":{\"closeness\":59,\"trust\":40}}";
        GoalProgress progress = new GoalProgress("line"); progress.complete("a");
        Map<String, Integer> caps = rules(config("[" + first + "," + second + "]")).caps(set("a"), progress);
        assertEquals(caps, rules(config("[" + second + "," + first + "]")).caps(set("a"), progress));
        assertEquals(80, caps.get("closeness")); assertEquals(40, caps.get("trust"));
        assertEquals(100, caps.get("curiosity"));
    }
    @Test void projectionPreservesRawAccumulationAndReleasesOnUnlock() throws Exception {
        AffinityStages stages = rules(config("[{\"id\":\"one\",\"goalIds\":[\"a\"],\"caps\":{\"closeness\":100,\"trust\":100}}]"));
        Affinity raw = new Affinity(); raw.set("closeness", 80); raw.set("trust", 50);
        GoalProgress progress = new GoalProgress("line"); GoalSet set = set("a");
        Map<String, Integer> before = raw.snapshot();
        Affinity projected = stages.project(raw, set, progress);
        assertNotSame(raw, projected); assertEquals(19, projected.get("closeness")); assertEquals(20, projected.get("trust"));
        assertEquals(before, raw.snapshot()); raw.apply("closeness", -8);
        assertEquals(19, stages.project(raw, set, progress).get("closeness"));
        progress.complete("a"); assertEquals(72, stages.project(raw, set, progress).get("closeness"));
        assertEquals(72, raw.get("closeness"));
    }
    @Test void emptyStageConditionsStayLockedAndZeroPercentIsExplicit() throws Exception {
        AffinityStages stages = rules(config("[{\"id\":\"empty\",\"caps\":{\"closeness\":100}},"
                + "{\"id\":\"zero\",\"minCompletionPercent\":0,\"caps\":{\"trust\":30}}]"));
        Map<String, Integer> caps = stages.caps(set("a"), new GoalProgress("line"));
        assertEquals(19, caps.get("closeness")); assertEquals(30, caps.get("trust"));
    }
    @Test void negativeCapsAreFlooredButZeroAndHundredRemainValid() throws Exception {
        AffinityStages stages = rules("{\"goalSets\":{\"line\":{\"baseCaps\":{\"trust\":-999999999999},\"stages\":[{\"id\":\"upper\",\"goalIds\":[\"a\"],\"caps\":{\"trust\":100}}]}}}");
        assertEquals(0, stages.caps(set("a"), new GoalProgress("line")).get("trust"));
        GoalProgress progress = new GoalProgress("line"); progress.complete("a");
        assertEquals(100, stages.caps(set("a"), progress).get("trust"));
    }
    @Test void malformedConfigurationRetainsLastGoodAndIsNeverRewritten() throws Exception {
        AffinityStages good = rules(config("[]"));
        for (String bad : new String[]{"{", "[]", "{\"goalSets\":[]}",
                config("[{\"id\":\"x\",\"minCompletionPercent\":101}]"),
                config("[{\"id\":\"x\",\"minCompletionPercent\":-1}]"),
                config("[{\"id\":\"x\",\"caps\":{\"trust\":101}}]"),
                config("[{\"id\":\"x\",\"caps\":{\"trust\":1.5}}]"),
                config("[{\"id\":\"x\",\"caps\":{\"unknown\":1}}]"),
                config("[{\"id\":\"x\",\"goalIds\":\"a\"}]"),
                config("[{\"id\":\"x\"},{\"id\":\"x\"}]"),
                config("[{\"id\":\"x\",\"caps\":{\"trust\":\"20\"}}]")}) {
            assertSame(good, rules(bad), bad); assertEquals(bad, Files.readString(file()));
        }
    }
}
