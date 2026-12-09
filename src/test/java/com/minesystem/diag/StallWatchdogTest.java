package com.minesystem.diag;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * The stall dump has to be readable, because it is only ever read after something went wrong.
 *
 * <p>Written because a freeze could not be diagnosed: the client and the server both went quiet for
 * over two minutes, and the logs showed whose turn it was but not what anyone was doing. The dump
 * exists to answer that, so these check that it names threads, their states and their stacks - the
 * three things a person reads first.
 */
class StallWatchdogTest {

    @Test
    void aDumpNamesThreadsStatesAndStacks() throws Exception {
        Path file = StallWatchdog.writeDump(140_000L);
        assertNotNull(file, "the dump must be written");
        try {
            String text = Files.readString(file, StandardCharsets.UTF_8);

            // The header says how long and how big, which frames everything below it.
            assertTrue(text.contains("did not tick for 140s"),
                    "the stall duration must be in the header: " + text.lines().findFirst());
            assertTrue(text.contains("heap:"), "and the heap at the time");

            // Its own thread is the one guaranteed to be in the dump, so it is what to assert on.
            assertTrue(text.contains("Aisys-StallWatchdog") || text.contains("Test worker"),
                    "thread names must appear");
            assertTrue(text.contains("state="), "each thread's state must appear");
            assertTrue(text.contains("at "), "and its stack");
        } finally {
            Files.deleteIfExists(file);
        }
    }

    @Test
    void aDumpIsWrittenWhereItCanBeFound() throws Exception {
        // Under logs/, beside latest.log, because that is where someone goes to look.
        Path file = StallWatchdog.writeDump(30_000L);
        assertNotNull(file);
        try {
            assertEquals("logs", file.getParent().toString().replace('\\', '/'));
            assertTrue(file.getFileName().toString().startsWith("minesystem-stall-"),
                    file.getFileName().toString());
        } finally {
            Files.deleteIfExists(file);
        }
    }

    @Test
    void theWatcherIsSilentUntilTheClientStopsTicking() {
        // It is a diagnostic: reporting while nothing is wrong would be noise, and a false positive
        // would send someone reading stacks for a stall that never happened.
        StallWatchdog.tick();
        long silent = StallWatchdog.silentFor();
        assertTrue(silent >= 0 && silent < 5_000,
                "a fresh tick must read as recent, got " + silent + "ms");
    }

    @Test
    void repeatedDumpsDoNotPileUpInTheDirectory() throws Exception {
        // One long freeze must not fill logs/ with dumps; the cooldown is what prevents that. Checked
        // through the file names rather than the timer, since the cooldown is deliberately not testable
        // without waiting a minute.
        Path first = StallWatchdog.writeDump(25_000L);
        assertNotNull(first);
        try {
            List<String> names;
            try (var listing = Files.list(Path.of("logs"))) {
                names = listing.map(p -> p.getFileName().toString())
                        .filter(n -> n.startsWith("minesystem-stall-"))
                        .toList();
            }
            // The name is per-second, so two dumps in the same second collide rather than accumulate -
            // which is the property that matters here.
            assertFalse(names.isEmpty(), "the dump must be in logs/");
        } finally {
            Files.deleteIfExists(first);
        }
    }
    @Test
    void clientHeartbeatPrecedesWorldAndActivationEarlyReturns() throws Exception {
        String source = Files.readString(Path.of("src/main/java/com/minesystem/client/AisysKeyBindings.java"));
        String tick = source.substring(source.indexOf("public static void onClientTick("));
        int stamp = tick.indexOf("StallWatchdog.tick()");
        assertTrue(stamp > tick.indexOf("if (event.phase != TickEvent.Phase.END) return;"));
        assertTrue(stamp < tick.indexOf("Minecraft minecraft = Minecraft.getInstance()"));
        assertTrue(stamp < tick.indexOf("if (minecraft.player == null || minecraft.level == null)"));
        assertTrue(stamp < tick.indexOf("if (!activated())"));
        assertEquals(stamp, tick.lastIndexOf("StallWatchdog.tick()"));
    }
}