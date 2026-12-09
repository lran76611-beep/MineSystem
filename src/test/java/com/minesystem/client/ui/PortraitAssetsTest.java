package com.minesystem.client.ui;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Checks the persona package that actually ships, against the declaration in its own
 * {@code persona.json}.
 *
 * <p>Since the clips ship as MP4 and become frames on the player's first launch, the
 * shipped artifacts are the MP4s - so that is what this checks. A frame sequence in the
 * game directory is checked too when it exists, because a mismatch between a clip's
 * descriptor and its stills is invisible at runtime: a wrong frame count still plays, it
 * just runs at the wrong speed and freezes on a frame that is not there.
 *
 * <p>All of it is read from the mod's own resources, so a clean checkout tests the same
 * thing a player receives.
 */
class PortraitAssetsTest {

    private static final String PKG = "/assets/minesystem/personas/observer/";

    /** The frame sequence a first launch produces, for the on-disk half of this test. */
    private static final Path EXPANDED = Path.of("run", "config", "minesystem",
            "presets", "personas", "observer");

    @Test
    void theDeclarationsAreInternallyConsistent() throws Exception {
        JsonObject persona = resourceJson(PKG + "persona.json");
        assertNotNull(persona, "the persona descriptor must ship");

        JsonObject expressions = persona.getAsJsonObject("expressions");
        assertNotNull(expressions, "persona.json must declare its expressions");
        assertTrue(expressions.size() > 0, "persona.json must declare at least one expression");

        // The resting pose is chosen from the looping expressions, so at least one has to
        // loop or the portrait opens on a one-shot and settles into a frozen pose.
        JsonArray looping = persona.getAsJsonArray("loopingExpressions");
        assertNotNull(looping, "persona.json must declare loopingExpressions");
        assertTrue(looping.size() > 0, "at least one expression must loop, or there is no idle");
        for (var name : looping) {
            assertTrue(expressions.has(name.getAsString()),
                    "loopingExpressions names '" + name.getAsString()
                            + "', which is not a declared expression");
        }
    }

    @Test
    void everyDeclaredExpressionShipsAClip() throws Exception {
        JsonObject persona = resourceJson(PKG + "persona.json");
        String animationDir = str(persona, "animationDir");
        if (animationDir.isBlank()) animationDir = "animations";

        JsonObject expressions = persona.getAsJsonObject("expressions");
        for (Map.Entry<String, com.google.gson.JsonElement> entry : expressions.entrySet()) {
            String name = entry.getKey();
            String dir = entry.getValue().getAsString();
            // Either shape is playable: an MP4 that expands into frames on first launch,
            // or frames already present. What must not happen is a declared expression
            // with no source at all, which is a silently missing expression.
            boolean hasSource = resourceExists(PKG + animationDir + "/" + dir + ".mp4")
                    || resourceExists(PKG + animationDir + "/" + dir + "/clip.json");
            assertTrue(hasSource,
                    name + " names '" + dir + "', which ships neither an mp4 nor a frame sequence");
        }
    }

    @Test
    void theStillPortraitShips() throws Exception {
        JsonObject persona = resourceJson(PKG + "persona.json");
        String dir = str(persona, "portraitDir");
        if (dir.isBlank()) dir = "portraits";
        String file = str(persona, "portraitFile");
        if (file.isBlank()) file = "avatar.png";

        assertTrue(resourceExists(PKG + dir + "/" + file),
                "the persona names a still portrait at " + dir + "/" + file
                        + " but it does not ship");
    }

    @Test
    void anExpandedClipAgreesWithItsDescriptor() throws Exception {
        // Only meaningful once a launch has expanded the clips; on a clean checkout the
        // declaration checks above are all there is to verify.
        Path animations = EXPANDED.resolve("animations");
        if (!Files.isDirectory(animations)) return;

        for (Path clipDir : Files.newDirectoryStream(animations, Files::isDirectory)) {
            Path descriptor = clipDir.resolve("clip.json");
            if (!Files.isRegularFile(descriptor)) continue;

            JsonObject clip = JsonParser.parseString(
                    Files.readString(descriptor, StandardCharsets.UTF_8)).getAsJsonObject();
            int steps = clip.has("steps") ? clip.get("steps").getAsInt() : 0;
            int width = clip.has("width") ? clip.get("width").getAsInt() : 0;
            int height = clip.has("height") ? clip.get("height").getAsInt() : 0;
            assertTrue(steps > 0, clipDir.getFileName() + ": steps must be positive");
            assertTrue(width > 0 && height > 0, clipDir.getFileName() + ": frame size must be positive");

            // The player indexes f0000..f(steps-1) by this number: a short directory
            // freezes on the last frame it has and a long one leaves frames unplayed.
            long onDisk;
            try (var list = Files.list(clipDir)) {
                onDisk = list.filter(p -> p.getFileName().toString().endsWith(".jpg")).count();
            }
            assertTrue(onDisk == steps, clipDir.getFileName() + ": clip.json says " + steps
                    + " frames but " + onDisk + " .jpg files are present");
            for (int i = 0; i < steps; i++) {
                assertTrue(Files.isRegularFile(clipDir.resolve(String.format("f%04d.jpg", i))),
                        clipDir.getFileName() + ": missing frame " + i);
            }
        }
    }

    private static JsonObject resourceJson(String path) throws Exception {
        try (InputStream in = PortraitAssetsTest.class.getResourceAsStream(path)) {
            if (in == null) return null;
            return JsonParser.parseString(new String(in.readAllBytes(), StandardCharsets.UTF_8))
                    .getAsJsonObject();
        }
    }

    private static boolean resourceExists(String path) {
        try (InputStream in = PortraitAssetsTest.class.getResourceAsStream(path)) {
            return in != null;
        } catch (Exception e) {
            return false;
        }
    }

    private static String str(JsonObject object, String key) {
        return object.has(key) && object.get(key).isJsonPrimitive()
                ? object.get(key).getAsString() : "";
    }
}
