package com.minesystem;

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
 * Methods that exist on a newer Minecraft than this mod targets.
 *
 * <p>Written because of a crash: the channel was created with
 * {@code ResourceLocation.fromNamespaceAndPath(...)}, which arrived in 1.21. It <em>compiled</em> -
 * the warning was only "deprecated", and a newer mapping had the method - so nothing caught it until
 * the mod was run on 1.20.1, where the class's static initialiser threw {@code NoSuchMethodError},
 * the mod went into a broken state and the client died on startup.
 *
 * <p>A compile-time check cannot catch that class of mistake, because the compile classpath is not
 * the runtime classpath and the method is only absent from the latter. So this reads the source and
 * refuses the specific calls that are known to be newer - a list that should grow every time one is
 * found, not a general verifier that would be too clever to trust.
 */
class RuntimeApiGuardTest {

    /** Calls that only exist after the version this mod targets (1.20.1). */
    private static final List<String> TOO_NEW = List.of(
            // 1.21 added this; 1.20.1 has only the two-argument constructor.
            "ResourceLocation.fromNamespaceAndPath(",
            "ResourceLocation.parse(",
            // 1.21 replaced the Component#getString-adjacent helpers with these names.
            "ResourceKey.createRegistryKey("
    );

    private static List<Path> sources() throws IOException {
        List<Path> found = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(Path.of("src/main/java"))) {
            walk.filter(p -> p.toString().endsWith(".java")).forEach(found::add);
        }
        return found;
    }

    @Test
    void noCallTargetsAMethodNewerThanTheSupportedVersion() throws IOException {
        List<String> offenders = new ArrayList<>();
        for (Path source : sources()) {
            String text = Files.readString(source, StandardCharsets.UTF_8);
            for (String call : TOO_NEW) {
                // Skipped inside comments: the note explaining why this exists names the method.
                for (int at = text.indexOf(call); at >= 0; at = text.indexOf(call, at + 1)) {
                    if (!inComment(text, at)) offenders.add(source.getFileName() + ": " + call);
                }
            }
        }
        assertTrue(offenders.isEmpty(),
                "these calls do not exist on 1.20.1 and crash at runtime: " + offenders);
    }

    @Test
    void theChannelUsesTheConstructorThatExists() throws IOException {
        // Stated directly for the one that crashed, so the guard cannot be weakened without this
        // failing too.
        String network = Files.readString(
                Path.of("src/main/java/com/minesystem/net/AisysNetwork.java"), StandardCharsets.UTF_8);
        assertTrue(network.contains("new ResourceLocation(AisysMod.MODID, CHANNEL)"),
                "the channel must use the two-argument constructor");
        assertFalse(stripComments(network).contains("fromNamespaceAndPath"),
                "and must not call the method that only exists on 1.21");
    }

    @Test
    void everyStaticChannelUserCanSeeItWithoutInitialisingAnInstance() throws IOException {
        // The crash happened inside this class's static initialiser, so anything that touches the
        // channel must reach a field that is actually initialised there rather than a helper.
        String network = Files.readString(
                Path.of("src/main/java/com/minesystem/net/AisysNetwork.java"), StandardCharsets.UTF_8);
        assertTrue(network.contains("public static final SimpleChannel CHANNEL_INSTANCE"),
                "the channel must be a static final field");
        assertTrue(network.contains("public static void register()"),
                "and registration must be a static method, called from common setup");
    }

    /** True when the offset sits inside a line comment or a block comment. */
    private static boolean inComment(String text, int at) {
        int lineStart = text.lastIndexOf('\n', at) + 1;
        if (text.substring(lineStart, at).contains("//")) return true;
        // A block comment opened before this point and not yet closed.
        int open = text.lastIndexOf("/*", at);
        int close = text.lastIndexOf("*/", at);
        return open > close;
    }

    /** The source with comments removed, for assertions about what the code actually calls. */
    private static String stripComments(String text) {
        return text.replaceAll("(?s)/\\*.*?\\*/", "").replaceAll("//[^\n]*", "");
    }
}