package com.minesystem.compat.ftb;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

/**
 * The class separation that makes it safe to compile against FTB Teams without requiring it.
 *
 * <p>FTB Teams is a {@code compileOnly} dependency: present when the build runs, absent on a client
 * or server that does not have the mod. That is only safe while the types are named in a class that
 * is never loaded unless the mod is there - because mentioning a type in a method body is enough for
 * the verifier to resolve it when the class loads, whether the code path is reached or not.
 *
 * <p>So there are two rules, and both are checked here by reading the sources, because neither shows
 * up in a test that runs with the jars on the classpath (as every test in this project does):
 *
 * <ol>
 *   <li>exactly one class names FTB Teams' API types, and it is not one that the reader loads
 *       unconditionally;</li>
 *   <li>the class that decides whether the mod is installed does not name them at all.</li>
 * </ol>
 *
 * <p>Merging either pair of classes would produce a mod that fails to load for anyone without FTB
 * Teams - which is most players, since nothing else about this mod needs it.
 */
class FtbTeamsIsolationTest {

    private static final Path FTB = Path.of("src/main/java/com/minesystem/compat/ftb");
    private static final String API_PACKAGE = "dev.ftb.mods.ftbteams";

    /** The source files under compat/ftb that mention the FTB Teams API. */
    private static List<String> namingTheApi() throws IOException {
        List<String> found = new ArrayList<>();
        try (Stream<Path> files = Files.list(FTB)) {
            for (Path file : files.toList()) {
                if (!file.toString().endsWith(".java")) continue;
                if (Files.readString(file, StandardCharsets.UTF_8).contains(API_PACKAGE)) {
                    found.add(file.getFileName().toString());
                }
            }
        }
        return found;
    }

    @Test
    void onlyTheLookupClassNamesTheApi() throws IOException {
        // One class, so a reader can see every reference to the dependency at a glance.
        assertEquals(List.of("FtbTeamsLookup.java"), namingTheApi());
    }

    @Test
    void theEntryPointDoesNotNameTheApi() throws IOException {
        // This is the class the rest of the mod calls, so it is loaded on every path - including the
        // one where the mod is absent. A single mention of an API type here would make the whole
        // reader unavailable to anyone without FTB Teams.
        String resolver = Files.readString(FTB.resolve("FtbTeamsResolver.java"), StandardCharsets.UTF_8);
        assertFalse(resolver.contains(API_PACKAGE),
                "FtbTeamsResolver must not name FTB Teams types; that is FtbTeamsLookup's job");
        assertTrue(resolver.contains("FtbTeamsLookup.teamId"),
                "but it should be the thing that calls into it");
    }

    @Test
    void theApiIsOnlyReachedBehindTheAvailabilityCheck() throws IOException {
        // The check must come first in the method that reaches the lookup: the absent case has to
        // return before any API type could be resolved.
        String resolver = Files.readString(FTB.resolve("FtbTeamsResolver.java"), StandardCharsets.UTF_8);
        int check = resolver.indexOf("if (!available()) return null;");
        int call = resolver.indexOf("teamIdOf(player)");
        assertTrue(check > 0, "the resolver must ask whether the mod is present");
        assertTrue(call > 0, "and it must be the one that consults it");
        assertTrue(check < call,
                "the availability check must come before the call that names the API");
    }

    @Test
    void theApiIsCompiledAgainstAndNotRequired() throws IOException {
        // If this were `implementation` or a jarJar entry, the mod would ship a library it does not
        // need and could not use without the real mod present.
        String build = Files.readString(Path.of("build.gradle"), StandardCharsets.UTF_8);
        assertTrue(build.contains("compileOnly('dev.ftb.mods:ftb-teams-forge:2001.3.0') { transitive = false }"),
                "ftb-teams must stay a non-transitive compileOnly dependency");
        assertTrue(build.contains("compileOnly('dev.ftb.mods:ftb-library-forge:2001.2.4') { transitive = false }"),
                "and so must ftb-library, which Team's signatures need");
        assertFalse(build.contains("implementation('dev.ftb.mods:") || build.contains("implementation \"dev.ftb.mods:"),
                "FTB APIs must never be promoted to runtime implementation dependencies");
    }

    private static void assertEquals(List<String> expected, List<String> actual) {
        org.junit.jupiter.api.Assertions.assertEquals(expected, actual,
                "exactly one class may name the FTB Teams API, and it must be the lookup");
    }

    @Test
    void theJeiReaderIsSplitTheSameWay() throws IOException {
        // The same rule for the other compileOnly dependency, and it matters more here because JEI is
        // less universal than FTB Teams: a player without it must still load. So exactly one class may
        // name JEI's types, and it must not be the one that decides whether JEI is present.
        Path knowledge = Path.of("src/main/java/com/minesystem/knowledge");
        List<String> namingJei = new ArrayList<>();
        try (Stream<Path> files = Files.list(knowledge)) {
            for (Path file : files.toList()) {
                if (!file.toString().endsWith(".java")) continue;
                if (Files.readString(file, StandardCharsets.UTF_8).contains("mezz.jei")) {
                    namingJei.add(file.getFileName().toString());
                }
            }
        }
        // Two classes name JEI, and both are only ever loaded by JEI itself: the layout reader, and
        // the plugin JEI calls back into. Nothing the mod does at startup touches either.
        assertTrue(namingJei.contains("JeiLayoutReader.java"),
                "the layout reader names JEI: " + namingJei);
        assertTrue(namingJei.contains("AisysJeiPlugin.java"),
                "and so does the plugin JEI calls: " + namingJei);

        // The one that must NOT: the availability check every caller goes through.
        String recipes = Files.readString(knowledge.resolve("JeiRecipes.java"), StandardCharsets.UTF_8);
        assertFalse(recipes.contains("mezz.jei"),
                "JeiRecipes decides whether JEI is present, so it must not name any JEI type");
        assertTrue(recipes.contains("JeiLayoutReader.readIds("),
                "but it should be the thing that calls into the reader");

        // And the check must come before the call that needs JEI, or a client without it would resolve
        // a JEI type before ever reaching the check. Asserted on the order of two fragments rather
        // than on the exact guard text, so the guard may grow conditions without breaking the test -
        // what matters is that it is there and comes first.
        int check = recipes.indexOf("available()");
        int call = recipes.indexOf("JeiLayoutReader.readIds(");
        assertTrue(check > 0, "the reader asks whether JEI is there");
        assertTrue(call > 0, "and consults the layout reader");
        assertTrue(check < call, "the availability check must come before the call that needs JEI");

        // JEI stays a non-transitive compileOnly dependency.
        String build = Files.readString(Path.of("build.gradle"), StandardCharsets.UTF_8);
        assertTrue(build.contains("compileOnly('mezz.jei:jei-1.20.1-forge:15.20.0.112') { transitive = false }"),
                "JEI must stay a non-transitive compileOnly dependency");
    }
}
