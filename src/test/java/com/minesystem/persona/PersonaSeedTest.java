package com.minesystem.persona;

import com.minesystem.affinity.Affinity;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Seeding: the jar's persona is written out once, and is never written again.
 *
 * <p>The point of seeding is that exactly one file is authoritative afterwards. Merging the
 * external copy onto the built-in was the earlier design and it hid a real failure: array
 * and map fields merged differently, and a bundled persona that had fallen behind an
 * author's edit meant "inherit from the built-in" sometimes inherited a stale value — once
 * even a corrected expression tag was undone that way. So the two properties worth pinning
 * are that a missing file is created, and that an existing one is left completely alone.
 */
class PersonaSeedTest {

    /** The built-ins are read from the mod's own resources, which a headless test can see. */
    private static boolean resourcesAvailable() {
        return PersonaSeedTest.class.getResource(
                "/assets/minesystem/personas/observer/persona.json") != null;
    }

    @Test
    void seedsEveryBuiltInOnFirstRun(@TempDir Path dir) {
        if (!resourcesAvailable()) return;
        int written = PersonaRegistry.seedMissing(dir.toFile());

        assertTrue(written >= 1, "expected the built-in to be written, got " + written);
        Path descriptor = dir.resolve("observer").resolve("persona.json");
        assertTrue(Files.isRegularFile(descriptor), "observer was not seeded");
    }

    @Test
    void seedsThePortraitBesideTheDescriptor(@TempDir Path dir) {
        // The art travels with the text: after seeding, the persona folder is
        // self-contained, so copying one directory in or out is the whole operation.
        if (!resourcesAvailable()) return;
        PersonaRegistry.seedMissing(dir.toFile());

        Path portrait = dir.resolve("observer").resolve("portraits").resolve("avatar.png");
        assertTrue(Files.isRegularFile(portrait),
                "the seeded persona must carry its portrait, not just its text");
    }

    @Test
    void seedsTheReferenceVoiceBesideTheDescriptor(@TempDir Path dir) throws Exception {
        // The persona's own speaking voice is persona material too: seeded with
        // everything else, so voice cloning works with zero configuration.
        if (!resourcesAvailable()) return;
        PersonaRegistry.seedMissing(dir.toFile());

        // The static still is persona material too: it is the fallback picture when
        // the animation is not running, and the chooser's display image.
        Path still = dir.resolve("observer").resolve("portraits").resolve("still.png");
        assertTrue(Files.isRegularFile(still), "the seeded persona must carry its static still");
        Persona shipped = new com.google.gson.Gson().fromJson(
                Files.readString(dir.resolve("observer").resolve("persona.json")), Persona.class);
        assertTrue(shipped.stillFile != null && !shipped.stillFile.isBlank(),
                "persona.json must name the static still explicitly");

        Path reference = dir.resolve("observer").resolve("reference").resolve("prompt.wav");
        assertTrue(Files.isRegularFile(reference),
                "the seeded persona must carry its reference audio");

        // Load the seeded descriptor directly - the registry cache needs the
        // config directory, which a unit test does not have.
        com.google.gson.Gson gson = new com.google.gson.Gson();
        Persona persona = gson.fromJson(
                Files.readString(dir.resolve("observer").resolve("persona.json")), Persona.class);
        persona.homeDir = dir.resolve("observer").toString();
        assertNotNull(persona.referenceAudio(), "the seeded reference must resolve from the persona");
        assertTrue(persona.referenceText != null && !persona.referenceText.isBlank(),
                "the shipped reference carries its transcript");

        assertNotNull(persona.still(), "the persona must resolve a static still");
    }

    @Test
    void aPlayersPortraitIsNeverOverwritten(@TempDir Path dir) throws Exception {
        if (!resourcesAvailable()) return;
        PersonaRegistry.seedMissing(dir.toFile());

        Path portrait = dir.resolve("observer").resolve("portraits").resolve("avatar.png");
        Files.write(portrait, new byte[]{1, 2, 3});

        PersonaRegistry.seedMissing(dir.toFile());

        assertEquals(3, Files.readAllBytes(portrait).length,
                "seeding replaced the player's art");
    }

    @Test
    void theSeededFileIsTheFullPersonaNotASummary(@TempDir Path dir) {
        if (!resourcesAvailable()) return;
        PersonaRegistry.seedMissing(dir.toFile());

        // A seed that lost the story would leave a fresh install with a persona that has no
        // past to reveal, which is exactly the drift this replaces.
        Persona seeded = PersonaRegistry.readFolder(dir.resolve("observer").toFile());
        assertTrue(seeded != null, "the seeded folder must load");
        assertTrue(seeded.backstory != null && seeded.backstory.chapters != null
                        && !seeded.backstory.chapters.isEmpty(),
                "the seed lost the backstory chapters");
        assertFalse(seeded.facets == null || seeded.facets.isEmpty(),
                "the seed lost its facets");
    }

    @Test
    void anEditedFileIsNeverOverwritten(@TempDir Path dir) throws Exception {
        // The whole reason for seeding instead of merging: the player's copy is the source
        // of truth from then on, edits included.
        if (!resourcesAvailable()) return;
        PersonaRegistry.seedMissing(dir.toFile());

        Path descriptor = dir.resolve("observer").resolve("persona.json");
        String edited = "{\n  \"id\": \"observer\",\n  \"name\": \"改过的名字\"\n}\n";
        Files.writeString(descriptor, edited, StandardCharsets.UTF_8);

        int second = PersonaRegistry.seedMissing(dir.toFile());

        assertEquals(0, second, "nothing should be written when a file already exists");
        assertEquals(edited, Files.readString(descriptor, StandardCharsets.UTF_8),
                "seeding overwrote the player's edit");
    }

    @Test
    void theOlderFlatLayoutAlsoCountsAsPresent(@TempDir Path dir) throws Exception {
        // A flat <id>.json is a valid persona file. Seeding a folder beside it would leave
        // two copies of the same id for the loader to choose between.
        if (!resourcesAvailable()) return;
        File presets = dir.toFile();
        Files.writeString(dir.resolve("observer.json"), "{\"id\":\"observer\"}",
                StandardCharsets.UTF_8);

        PersonaRegistry.seedMissing(presets);

        assertFalse(Files.exists(dir.resolve("observer").resolve("persona.json")),
                "a folder was created beside the flat file");
    }

    @Test
    void seedingTwiceIsANoOp(@TempDir Path dir) {
        if (!resourcesAvailable()) return;
        PersonaRegistry.seedMissing(dir.toFile());
        assertEquals(0, PersonaRegistry.seedMissing(dir.toFile()),
                "a second seed must find everything already present");
    }

    @Test
    void anUnwritableDestinationIsSurvivable(@TempDir Path dir) throws Exception {
        // A persona that cannot be written is still usable from the jar, so seeding must fail
        // quietly rather than take the catalogue down with it.
        Path blocked = dir.resolve("blocked");
        Files.writeString(blocked, "this is a file, not a directory", StandardCharsets.UTF_8);

        // Passing a file where a directory is expected must not throw.
        PersonaRegistry.seedMissing(blocked.toFile());
        PersonaRegistry.seedMissing(null);
    }

    @Test
    void theShippedPersonaDeclaresItsProactiveTerms(@TempDir Path dir) throws Exception {
        if (!resourcesAvailable()) return;
        PersonaRegistry.seedMissing(dir.toFile());

        // The observer's terms are authored, not defaulted: whether it may speak,
        // which affinity readings permit it, and the words it speaks from.
        Persona persona = new com.google.gson.Gson().fromJson(
                Files.readString(dir.resolve("observer").resolve("persona.json")), Persona.class);
        assertTrue(persona.proactive != null && persona.proactive.enabled,
                "the shipped observer is authored as willing to speak first");
        // Empty gates and explicit zero thresholds both permit newly met companions.
        // Preserve that behavior without coupling seeding to one JSON representation.
        assertTrue(persona.proactive.affinityGates.stream()
                        .allMatch(gate -> gate.minValue != null && gate.minValue == 0),
                "the shipped observer can speak at the initial zero affinity");
        assertTrue(persona.proactive.prompt.contains("{observation}"),
                "its prompt is written to take the fact being reacted to");
    }
    @Test
    void observerDoesNotRecallItsPastAtTheFirstMeeting(@TempDir Path dir) {
        if (!resourcesAvailable()) return;
        PersonaRegistry.seedMissing(dir.toFile());

        Persona persona = PersonaRegistry.readFolder(dir.resolve("observer").toFile());
        StoryProgress progress = new StoryProgress();

        assertFalse(progress.refresh(persona, new Affinity()),
                "the first personal memory needs relationship before it can surface");
        assertNull(progress.firstPending(persona));
    }

    @Test
    void demonHasNoBuiltInGatesButAnExistingCustomGateIsPreserved(@TempDir Path dir) throws Exception {
        if (PersonaSeedTest.class.getResourceAsStream("/assets/minesystem/personas/demon/persona.json") == null) return;
        Path folder = dir.resolve("demon");
        Files.createDirectories(folder);
        Path descriptor = folder.resolve("persona.json");
        String custom = "{\"id\":\"demon\",\"proactive\":{\"enabled\":true,\"prompt\":\"custom\",\"affinityGates\":[{\"dimension\":\"trust\",\"minValue\":42}]}}";
        Files.writeString(descriptor, custom, StandardCharsets.UTF_8);

        // The shared destination also seeds the missing observer descriptor; only the
        // existing demon descriptor is skipped. The return value counts all built-ins.
        assertEquals(1, PersonaRegistry.seedMissing(dir.toFile()));
        assertEquals(custom, Files.readString(descriptor, StandardCharsets.UTF_8),
                "an existing persona descriptor, including custom gates, is authoritative");
        Persona external = PersonaRegistry.readFolder(folder.toFile());
        assertEquals(42, external.proactive.affinityGates.get(0).minValue);
    }

    @Test
    void existingDemonAssetsAreNeverOverwritten(@TempDir Path dir) throws Exception {
        if (PersonaSeedTest.class.getResourceAsStream("/assets/minesystem/personas/demon/persona.json") == null) return;
        Path folder = dir.resolve("demon");
        Path avatar = folder.resolve("portraits/avatar.png");
        Files.createDirectories(avatar.getParent());
        byte[] userCopy = new byte[]{9, 8, 7, 6};
        Files.write(avatar, userCopy);

        PersonaRegistry.seedMissing(dir.toFile());

        assertArrayEquals(userCopy, Files.readAllBytes(avatar), "seeding replaced the user's demon avatar");
        for (String path : new String[]{"portraits/still.png", "reference/prompt.wav"})
            assertTrue(Files.isRegularFile(folder.resolve(path)), "missing newly seeded asset " + path);
    }

    @Test
    void builtInDemonHasNoAffinityGates(@TempDir Path dir) throws Exception {
        if (PersonaSeedTest.class.getResourceAsStream("/assets/minesystem/personas/demon/persona.json") == null) return;
        PersonaRegistry.seedMissing(dir.toFile());
        Persona demon = PersonaRegistry.readFolder(dir.resolve("demon").toFile());
        assertNotNull(demon);
        assertTrue(demon.proactive.affinityGates.isEmpty(), "the bundled demon speaks without a relationship gate");
    }

    @Test
    void observerPermitsInitialAffinityButCustomGatesRemainAvailable(@TempDir Path dir) throws Exception {
        if (!resourcesAvailable()) return;
        PersonaRegistry.seedMissing(dir.toFile());
        Persona seeded = PersonaRegistry.readFolder(dir.resolve("observer").toFile());
        assertTrue(seeded.proactive.affinityGates.stream()
                        .allMatch(gate -> gate.isUsable() && gate.minValue != null && gate.minValue == 0),
                "the bundled observer's explicit thresholds permit initial zero affinity");

        Path customDir = dir.resolve("custom");
        Files.createDirectories(customDir);
        Path descriptor = customDir.resolve("persona.json");
        String custom = "{\"id\":\"custom\",\"proactive\":{\"enabled\":true,\"prompt\":\"custom\",\"affinityGates\":[{\"dimension\":\"closeness\",\"minValue\":17}]}}";
        Files.writeString(descriptor, custom, StandardCharsets.UTF_8);
        Persona loaded = PersonaRegistry.readFolder(customDir.toFile());
        assertEquals(17, loaded.proactive.affinityGates.get(0).minValue,
                "affinity gates remain supported for authored personas");
    }
}

