package com.minesystem;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Proves the guard can actually see the mistake it exists for.
 *
 * <p>A check that only ever passes is not a check. This crashed the game once - a call to a method
 * that 1.20.1 does not have, which compiled cleanly and threw {@code NoSuchMethodError} at startup -
 * so the guard is verified against that exact call, in the file it was in, and against the note that
 * documents it (which must NOT count as a use, or the guard could never be written down).
 */
class RuntimeApiGuardTestTest {

    private static final String CRASHING_CALL = "ResourceLocation.fromNamespaceAndPath(";

    /** The guard's own logic, applied to a string, so a real file is not needed to check it. */
    private static boolean flags(String text, String call) {
        for (int at = text.indexOf(call); at >= 0; at = text.indexOf(call, at + 1)) {
            if (!inComment(text, at)) return true;
        }
        return false;
    }

    @Test
    void theCallThatCrashedTheGameIsFlagged() {
        // Verbatim what the channel's static initialiser held.
        String source = """
                public static final SimpleChannel CHANNEL_INSTANCE = NetworkRegistry.newSimpleChannel(
                        ResourceLocation.fromNamespaceAndPath(AisysMod.MODID, CHANNEL),
                        () -> VERSION, VERSION::equals, VERSION::equals);
                """;
        assertTrue(flags(source, CRASHING_CALL),
                "the guard must flag the call that crashed the client");
    }

    @Test
    void theSameCallInACommentIsNotAUse() {
        // The explanation has to name the method to be worth anything, so it must not be counted.
        String source = """
                // The constructor is used rather than ResourceLocation.fromNamespaceAndPath, which
                // does not exist on 1.20.1.
                public static final SimpleChannel CHANNEL_INSTANCE =
                        NetworkRegistry.newSimpleChannel(new ResourceLocation(MODID, CHANNEL), ...);
                """;
        assertFalse(flags(source, CRASHING_CALL),
                "a method named in a comment is not a call to it");
    }

    @Test
    void aBlockCommentIsRecognisedToo() {
        String source = """
                /* Why not ResourceLocation.fromNamespaceAndPath(...) ? Because 1.20.1 lacks it. */
                private static final String NOTE = "x";
                """;
        assertFalse(flags(source, CRASHING_CALL), "a block comment is a comment");
    }

    @Test
    void theFixItselfIsNotFlagged() {
        String source = """
                public static final SimpleChannel CHANNEL_INSTANCE = NetworkRegistry.newSimpleChannel(
                        new ResourceLocation(AisysMod.MODID, CHANNEL),
                        () -> VERSION, VERSION::equals, VERSION::equals);
                """;
        assertFalse(flags(source, CRASHING_CALL), "the constructor that exists is fine");
        assertTrue(source.contains("new ResourceLocation(AisysMod.MODID, CHANNEL)"));
    }

    @Test
    void theRealChannelSourcePassesTheSameCheck() throws IOException {
        // And the guard's rules applied to the file as it now stands.
        String network = Files.readString(
                Path.of("src/main/java/com/minesystem/net/AisysNetwork.java"),
                StandardCharsets.UTF_8);
        assertFalse(flags(network, CRASHING_CALL),
                "the channel must not call the method that crashed the game");
    }

    /** Mirrors the guard's comment detection: a line comment, or an unclosed block comment. */
    private static boolean inComment(String text, int at) {
        int lineStart = text.lastIndexOf('\n', at) + 1;
        if (text.substring(lineStart, at).contains("//")) return true;
        int open = text.lastIndexOf("/*", at);
        int close = text.lastIndexOf("*/", at);
        return open > close;
    }
}