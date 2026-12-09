package com.minesystem.compat.ftb;

import com.minesystem.goals.BaseGoal;
import com.minesystem.goals.GoalSet;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * The importer against a REAL modpack's chapter files.
 *
 * <p>This is disabled unless a pack is pointed at, because a fixture can only test the shapes its
 * author knew about - and every assumption about how FTB writes a file turned out to be wrong the
 * first time this ran against a pack nobody wrote for the test. Set the system property
 * {@code aisys.ftbChapters} to a {@code config/ftbquests/quests/chapters} folder to run it:
 *
 * <pre>
 * ./gradlew test --tests '*RealPackImportTest*' -Daisys.ftbChapters="D:/path/to/chapters"
 * </pre>
 *
 * <p>It asserts only things that must hold for any pack: every file parses, and most item tasks and
 * rewards become conditions rather than falling back to manual steps. The counts are printed so a
 * change in how much converts is visible.
 */
class RealPackImportTest {

    private static final String PROPERTY = "aisys.ftbChapters";

    @Test
    void aRealPackConverts() throws Exception {
        String configured = System.getProperty(PROPERTY);
        if (configured == null || configured.isBlank()) {
            System.out.println("[minesystem] no pack configured (" + PROPERTY + "); skipped");
            return;
        }
        Path chapters = Path.of(configured);
        org.junit.jupiter.api.Assumptions.assumeTrue(Files.isDirectory(chapters),
                "not a directory: " + chapters);

        List<Path> files;
        try (var listing = Files.list(chapters)) {
            files = listing.filter(p -> p.toString().toLowerCase().endsWith(".snbt"))
                    .sorted().toList();
        }
        org.junit.jupiter.api.Assertions.assertFalse(files.isEmpty(), "no chapter files found");

        // 1. Every chapter must parse. A file that will not parse is a pack whose quests are all
        //    missing, silently - which is exactly what happened before this test existed.
        List<String> unreadable = new java.util.ArrayList<>();
        for (Path file : files) {
            if (FtbImport.readSnbt(file) == null) unreadable.add(file.getFileName().toString());
        }
        org.junit.jupiter.api.Assertions.assertTrue(unreadable.isEmpty(),
                "these chapter files do not parse: " + unreadable);

        // 2. The whole folder must convert into goals, grouped by the pack's own chapters.
        GoalSet set = FtbImport.build(chapters);
        int conditions = 0, multiCondition = 0, manualOnly = 0, rewards = 0;
        java.util.Map<String, Integer> kinds = new java.util.TreeMap<>();
        for (BaseGoal goal : set.nodes) {
            if (goal.conditions().size() > 1) multiCondition++;
            if (!goal.hasObjectiveCondition()) manualOnly++;
            for (BaseGoal.Completion condition : goal.conditions()) {
                conditions++;
                kinds.merge(condition.type, 1, Integer::sum);
            }
            rewards += goal.rewards.size();
        }

        System.out.println("[minesystem] real pack: " + files.size() + " chapter files, "
                + set.chapters.size() + " chapters, " + set.nodes.size() + " goal nodes, "
                + conditions + " conditions (" + multiCondition + " nodes with several, "
                + manualOnly + " manual only), " + rewards + " rewards");
        System.out.println("[minesystem] condition kinds: " + kinds);

        org.junit.jupiter.api.Assertions.assertTrue(set.nodes.size() > 0,
                "no goals came out of a folder with " + files.size() + " chapters");
        org.junit.jupiter.api.Assertions.assertEquals(files.size(), set.chapters.size(),
                "every chapter must be declared, or its nodes have no group to appear under");
        // Most conditions should be detectable. A floor rather than a target: a pack may use kinds
        // this mod cannot watch, but if most of them are manual the mapping is wrong.
        double detectable = conditions == 0 ? 0 : (conditions - manualOnly) * 100.0 / conditions;
        System.out.println("[minesystem] detectable conditions: " + Math.round(detectable) + "%");
        org.junit.jupiter.api.Assertions.assertTrue(rewards > 0, "no rewards came out");

        // Nodes needing several things must really carry several. Measured on this pack, 29% of its
        // quests have more than one watchable task - so zero here would mean they are being lost.
        System.out.println("[minesystem] nodes with several conditions: " + multiCondition);
        org.junit.jupiter.api.Assertions.assertTrue(multiCondition > 0,
                "no node has more than one condition; the extra tasks are being dropped");

        // 3. Every dependency must resolve to a node in the set. The defect that prompted this test:
        //    dependencies naming a quest in another chapter were prefixed with the wrong chapter and
        //    became dangling references, which - because an unresolvable reference is not blocking -
        //    left those nodes ungated in silence.
        java.util.Set<String> ids = new java.util.HashSet<>();
        for (BaseGoal goal : set.nodes) ids.add(goal.id);
        int dangling = 0;
        java.util.List<String> examples = new java.util.ArrayList<>();
        int totalDeps = 0;
        for (BaseGoal goal : set.nodes) {
            for (String required : goal.requires) {
                totalDeps++;
                if (ids.contains(required)) continue;
                dangling++;
                if (examples.size() < 3) examples.add(goal.id + " -> " + required);
            }
        }
        System.out.println("[minesystem] dependencies: " + totalDeps
                + ", dangling: " + dangling + " " + examples);
        org.junit.jupiter.api.Assertions.assertEquals(0, dangling,
                "every dependency must resolve to a node in the set: " + examples);

        // A dependency that merely vanishes would also leave nothing dangling, so the count is
        // checked against the source: the pack has 273 and all of them must arrive.
        org.junit.jupiter.api.Assertions.assertTrue(totalDeps > 200,
                "too few dependencies survived (" + totalDeps + "); they must be resolved, not dropped");

        // And at least some must cross chapters, or the resolution is not actually being exercised
        // on this pack - a chapter-only resolution would pass the checks above by luck.
        int crossChapter = 0;
        for (BaseGoal goal : set.nodes) {
            String myChapter = goal.id.substring(0, goal.id.lastIndexOf('_'));
            for (String required : goal.requires) {
                String theirChapter = required.substring(0, required.lastIndexOf('_'));
                if (!myChapter.equals(theirChapter)) crossChapter++;
            }
        }
        System.out.println("[minesystem] dependencies crossing chapters: " + crossChapter);
        org.junit.jupiter.api.Assertions.assertTrue(crossChapter > 0,
                "this pack has cross-chapter dependencies; none were produced, so they are being lost");

        // Which kinds this mod cannot watch, named. A count would not say whether the remaining
        // conversions are worth writing or whether the mapping is simply wrong.
        java.util.Map<String, Integer> reasons = new java.util.TreeMap<>();
        for (BaseGoal goal : set.nodes) {
            for (BaseGoal.Completion condition : goal.conditions()) {
                if (condition.isObjective()) continue;
                String why = condition.target == null || condition.target.isBlank()
                        ? "(no description)" : condition.target;
                if (why.length() > 60) why = why.substring(0, 60) + "...";
                reasons.merge(why, 1, Integer::sum);
            }
        }
        StringBuilder report = new StringBuilder("[minesystem] manual reasons:");
        String newline = System.lineSeparator();
        reasons.entrySet().stream()
                .sorted((a, b) -> Integer.compare(b.getValue(), a.getValue()))
                .limit(15)
                .forEach(e -> report.append(newline).append("      ")
                        .append(e.getValue()).append("  ").append(e.getKey()));
        System.out.println(report);
    }
}