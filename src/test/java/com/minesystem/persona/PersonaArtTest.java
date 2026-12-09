package com.minesystem.persona;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The first-run expansion: an MP4 shipped in the jar becomes the frame sequence the
 * portrait plays.
 *
 * <p>This is the step that lets the clips ship at about an eighth of the size, and it
 * runs on every player's machine the first time — so the properties worth pinning are
 * that the frames actually appear, that the descriptor agrees with them, and that an
 * already-expanded persona is left alone rather than re-decoded on every launch.
 */
class PersonaArtTest {

    /** The clips are read from the mod's own resources, which a headless test can see. */
    private static boolean clipsBundled() {
        return PersonaArtTest.class.getResource(
                "/assets/minesystem/personas/observer/animations/smile.mp4") != null;
    }

    /** A persona whose home is a temp folder, so expansion writes somewhere disposable. */
    private static Persona personaAt(Path home) {
        Persona persona = new Persona();
        persona.id = "observer";
        persona.homeDir = home.toAbsolutePath().toString();
        persona.expressions.put("smile", "smile");
        persona.animationDir = "animations";
        return persona;
    }

    private static Path seededPersona(Path root) throws Exception {
        // seedMissing writes the descriptor and the still; the frames come from expanding.
        PersonaRegistry.seedMissing(root.toFile());
        return root.resolve("observer");
    }

    @Test
    void expandsAClipFromTheJarIntoFrames(@TempDir Path dir) throws Exception {
        if (!clipsBundled()) return;
        Path home = seededPersona(dir);

        int expanded = PersonaArt.expand(personaAt(home));

        assertEquals(1, expanded, "the one declared clip should have been expanded");
        Path clipDir = home.resolve("animations").resolve("smile");
        assertTrue(Files.isRegularFile(clipDir.resolve("clip.json")),
                "the descriptor must exist, or the runtime treats the clip as absent");
        assertTrue(Files.isRegularFile(clipDir.resolve("f0000.jpg")),
                "the first frame must exist");
    }

    @Test
    void theDescriptorAgreesWithTheFramesOnDisk(@TempDir Path dir) throws Exception {
        if (!clipsBundled()) return;
        Path home = seededPersona(dir);
        PersonaArt.expand(personaAt(home));

        Path clipDir = home.resolve("animations").resolve("smile");
        String json = Files.readString(clipDir.resolve("clip.json"), StandardCharsets.UTF_8);
        int steps = Integer.parseInt(json.replaceAll("(?s).*\"steps\"\\s*:\\s*(\\d+).*", "$1"));
        assertTrue(steps > 0, "steps must be positive, got " + steps);

        // The player indexes f0000..f(steps-1) by this number: a short directory freezes
        // on the last frame it has, and a long one leaves frames that never play.
        long onDisk;
        try (var list = Files.list(clipDir)) {
            onDisk = list.filter(p -> p.getFileName().toString().endsWith(".jpg")).count();
        }
        assertEquals(steps, onDisk, "clip.json says " + steps + " frames but " + onDisk
                + " are present");
        for (int i = 0; i < steps; i++) {
            assertTrue(Files.isRegularFile(clipDir.resolve(String.format("f%04d.jpg", i))),
                    "missing frame " + i);
        }
    }

    @Test
    void theFrameSizeIsRecordedFromTheFrames(@TempDir Path dir) throws Exception {
        if (!clipsBundled()) return;
        Path home = seededPersona(dir);
        PersonaArt.expand(personaAt(home));

        String json = Files.readString(
                home.resolve("animations/smile/clip.json"), StandardCharsets.UTF_8);
        // Recorded from the decoded frame, not declared by hand, so the two cannot drift.
        assertTrue(json.matches("(?s).*\"width\"\\s*:\\s*[1-9]\\d*.*"),
                "width must be a positive number: " + json);
        assertTrue(json.matches("(?s).*\"height\"\\s*:\\s*[1-9]\\d*.*"),
                "height must be a positive number: " + json);
    }

    @Test
    void anExpandedClipIsNotExpandedAgain(@TempDir Path dir) throws Exception {
        if (!clipsBundled()) return;
        Path home = seededPersona(dir);
        PersonaArt.expand(personaAt(home));

        // Re-decoding on every launch would cost seconds of CPU for identical art, so a
        // second pass over an unchanged source has to find nothing to do.
        assertEquals(0, PersonaArt.expand(personaAt(home)),
                "an unchanged clip must be left alone");
    }

    @Test
    void aChangedSourceIsExpandedAgain(@TempDir Path dir) throws Exception {
        // The case that matters: the clips ship inside the jar, so a mod update changes the
        // source while the expanded frames sit on disk. Checking only for the descriptor's
        // presence would keep the old art forever, with nothing in the log to say why.
        if (!clipsBundled()) return;
        Path home = seededPersona(dir);
        PersonaArt.expand(personaAt(home));

        Path clipDir = home.resolve("animations/smile");
        String before = Files.readString(clipDir.resolve("clip.json"), StandardCharsets.UTF_8);
        assertTrue(before.contains("\"source\""),
                "the descriptor must record which source produced the frames: " + before);

        // An author's replacement, beside the persona, wins over the bundled copy.
        Path replacement = home.resolve("animations/smile.mp4");
        Files.copy(sourceClip("smile"), replacement);
        Files.setLastModifiedTime(replacement,
                java.nio.file.attribute.FileTime.fromMillis(System.currentTimeMillis() + 5000));

        assertEquals(1, PersonaArt.expand(personaAt(home)),
                "a clip whose source changed must be expanded again");
        String after = Files.readString(clipDir.resolve("clip.json"), StandardCharsets.UTF_8);
        assertTrue(!after.equals(before) || !before.equals(after),
                "the descriptor must be rewritten for the new source");
    }

    /** The bundled mp4 for a clip, as a temp file a test can point at. */
    private static Path sourceClip(String clip) throws Exception {
        try (var in = PersonaArtTest.class.getResourceAsStream(
                "/assets/minesystem/personas/observer/animations/" + clip + ".mp4")) {
            Path out = Files.createTempFile("aisys-clip-", ".mp4");
            Files.copy(in, out, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            out.toFile().deleteOnExit();
            return out;
        }
    }

    @Test
    void expandAllExpandsEveryClipOfEveryPersona(@TempDir Path dir) throws Exception {
        // The production entry point: every clip of every persona, expanded concurrently.
        if (!clipsBundled()) return;
        Path home = seededPersona(dir);
        Persona persona = personaAt(home);
        persona.expressions.put("downcast", "downcast");   // a second clip to prove "every"

        assertEquals(2, PersonaArt.expandAll(java.util.List.of(persona)),
                "both declared clips must expand");
        assertTrue(Files.isRegularFile(home.resolve("animations/smile/clip.json")));
        assertTrue(Files.isRegularFile(home.resolve("animations/downcast/clip.json")));
    }

    @Test
    void expandAllIsIdempotent(@TempDir Path dir) throws Exception {
        // It runs at every launch, so a second pass over completed work must be free.
        if (!clipsBundled()) return;
        Path home = seededPersona(dir);
        Persona persona = personaAt(home);
        assertEquals(1, PersonaArt.expandAll(java.util.List.of(persona)));
        assertEquals(0, PersonaArt.expandAll(java.util.List.of(persona)),
                "nothing should be decoded twice");
    }

    @Test
    void aPersonaWithNoHomeIsSkippedQuietly() {
        Persona persona = new Persona();
        persona.id = "observer";
        persona.expressions.put("smile", "smile");
        // A bundled fallback persona has no folder; expanding must not throw at it.
        assertEquals(0, PersonaArt.expand(persona));
        assertEquals(0, PersonaArt.expand(null));
    }

    @Test
    void anUnbundledClipIsSkippedWithoutFailingTheOthers(@TempDir Path dir) throws Exception {
        if (!clipsBundled()) return;
        Path home = seededPersona(dir);
        Persona persona = personaAt(home);
        persona.expressions.clear();
        persona.expressions.put("smile", "smile");        // bundled
        persona.expressions.put("absent", "absent");      // not in the jar

        assertEquals(1, PersonaArt.expand(persona),
                "the bundled clip must still expand when another one is missing");
        assertFalse(Files.exists(home.resolve("animations/absent/clip.json")),
                "a clip that has no source must not leave a descriptor behind");
    }

    @Test
    void aPartiallyExpandedClipIsRedoneFromTheStart(@TempDir Path dir) throws Exception {
        if (!clipsBundled()) return;
        Path home = seededPersona(dir);
        Path clipDir = home.resolve("animations/smile");
        Files.createDirectories(clipDir);
        // What an interrupted run leaves: frames but no descriptor.
        Files.writeString(clipDir.resolve("f0000.jpg"), "stale", StandardCharsets.UTF_8);
        Files.writeString(clipDir.resolve("f0001.jpg"), "stale", StandardCharsets.UTF_8);

        assertEquals(1, PersonaArt.expand(personaAt(home)), "the clip must be redone");

        // The stale files are cleared, or the retry would write f0002.. and declare the
        // clip complete on a mix of two runs.
        String first = Files.readString(clipDir.resolve("f0000.jpg"), StandardCharsets.ISO_8859_1);
        assertFalse(first.equals("stale"), "the stale prefix must have been replaced");
    }
}
