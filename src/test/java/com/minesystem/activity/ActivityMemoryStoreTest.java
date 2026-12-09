package com.minesystem.activity;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class ActivityMemoryStoreTest {
    @Test
    void filePathIsIsolatedBySlotPlayerAndPersonaHash(@TempDir Path directory) {
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        Path a = ActivityMemoryStore.fileFor(directory.resolve("slot"), first, "persona-a");
        Path b = ActivityMemoryStore.fileFor(directory.resolve("slot"), second, "persona-a");
        Path c = ActivityMemoryStore.fileFor(directory.resolve("other-slot"), first, "persona-a");
        Path d = ActivityMemoryStore.fileFor(directory.resolve("slot"), first, "persona-b");
        assertEquals("activity-memory", a.getParent().getParent().getFileName().toString());
        assertEquals(first.toString(), a.getParent().getFileName().toString());
        assertTrue(a.getFileName().toString().matches("[0-9a-f]{64}\\.json"));
        assertNotEquals(a, b);
        assertNotEquals(a, c);
        assertNotEquals(a, d);
    }

    @Test
    void missingReadDoesNotCreateAnythingAndArchiveRoundTrips(@TempDir Path directory) throws Exception {
        Path slot = Files.createDirectory(directory.resolve("slot"));
        Path path = ActivityMemoryStore.fileFor(slot, UUID.randomUUID(), "persona");
        ActivityMemoryStore missing = ActivityMemoryStore.open(path);
        assertTrue(missing.writable());
        assertNull(missing.archive().current());
        assertNull(missing.archive().previous());
        assertFalse(Files.exists(slot.resolve("activity-memory")));

        ActivityEvent currentEvent = event(ActivityEvent.Kind.CRAFT, "minecraft:torch", 100, 4, 2);
        ActivityEvent previousEvent = event(ActivityEvent.Kind.DEATH, "minecraft:player", 50, 0, 1);
        ActivitySnapshot current = new ActivitySnapshot(10, 0, List.of(currentEvent), List.of(currentEvent), true);
        ActivitySnapshot previous = new ActivitySnapshot(1, 60, List.of(), List.of(previousEvent), false);
        ActivityMemoryStore.Archive archive = new ActivityMemoryStore.Archive(current, previous);
        assertTrue(missing.save(archive));
        ActivityMemoryStore restored = ActivityMemoryStore.open(path);
        assertTrue(restored.writable());
        assertEquals(archive, restored.archive());
        assertTrue(Files.size(path) <= 256 * 1024);
    }

    @Test
    void corruptUnknownVersionOversizedAndCappedListsAreNotWritableAndArePreserved(@TempDir Path directory)
            throws Exception {
        Path slot = Files.createDirectory(directory.resolve("slot"));
        Path file = slot.resolve("memory.json");
        String[] invalid = {
                "{\"version\":2,\"current\":null,\"previous\":null}",
                "{\"version\":1,\"version\":1,\"current\":null,\"previous\":null}",
                cappedListJson()
        };
        for (String json : invalid) {
            Files.writeString(file, json);
            byte[] original = Files.readAllBytes(file);
            ActivityMemoryStore store = ActivityMemoryStore.open(file);
            assertFalse(store.writable());
            assertFalse(store.save(new ActivityMemoryStore.Archive(null, null)));
            assertArrayEquals(original, Files.readAllBytes(file));
        }
        byte[] oversized = new byte[256 * 1024 + 1];
        java.util.Arrays.fill(oversized, (byte) ' ');
        Files.write(file, oversized);
        ActivityMemoryStore tooLarge = ActivityMemoryStore.open(file);
        assertFalse(tooLarge.writable());
        assertArrayEquals(oversized, Files.readAllBytes(file));
    }

    @Test
    void externalEditAndDeletionAreNeverOverwrittenOrRecreated(@TempDir Path directory) throws Exception {
        Path slot = Files.createDirectory(directory.resolve("slot"));
        Path file = slot.resolve("memory.json");
        ActivityMemoryStore initial = ActivityMemoryStore.open(file);
        ActivityMemoryStore.Archive first = new ActivityMemoryStore.Archive(
                new ActivitySnapshot(1, 0, List.of(), List.of(), false), null);
        assertTrue(initial.save(first));

        ActivityMemoryStore edited = ActivityMemoryStore.open(file);
        Files.writeString(file, "external edit");
        assertFalse(edited.save(new ActivityMemoryStore.Archive(null, null)));
        assertEquals("external edit", Files.readString(file));
        assertEquals(first, edited.archive(), "failure does not replace in-memory archive");

        Files.delete(file);
        ActivityMemoryStore reset = ActivityMemoryStore.open(file);
        assertTrue(reset.save(first));
        ActivityMemoryStore deleted = ActivityMemoryStore.open(file);
        Files.delete(file);
        assertFalse(deleted.save(new ActivityMemoryStore.Archive(null, null)));
        assertFalse(Files.exists(file));
    }

    @Test
    void unsafeTargetsAreReadOnlyWithConditionalSymbolicLinkCoverage(@TempDir Path directory) throws Exception {
        Path slot = Files.createDirectory(directory.resolve("slot"));
        Path directoryTarget = Files.createDirectory(slot.resolve("not-a-file.json"));
        assertFalse(ActivityMemoryStore.open(directoryTarget).writable());
        Path invalidParent = slot.resolve("not-a-directory");
        Files.writeString(invalidParent, "foreign parent bytes");
        ActivityMemoryStore invalid = ActivityMemoryStore.open(invalidParent.resolve("memory.json"));
        assertFalse(invalid.writable());
        assertFalse(invalid.save(new ActivityMemoryStore.Archive(null, null)));
        assertEquals("foreign parent bytes", Files.readString(invalidParent));
        Path target = directory.resolve("foreign.json");
        Files.writeString(target, "foreign bytes");
        Path link = slot.resolve("linked.json");
        try {
            Files.createSymbolicLink(link, target);
        } catch (UnsupportedOperationException | IOException | SecurityException unavailable) {
            System.out.println("Conditional symbolic-link checks unavailable: " + unavailable.getClass().getSimpleName());
            return;
        }
        ActivityMemoryStore linked = ActivityMemoryStore.open(link);
        assertFalse(linked.writable());
        assertFalse(linked.save(new ActivityMemoryStore.Archive(null, null)));
        assertEquals("foreign bytes", Files.readString(target));

        Path externalDir = Files.createDirectory(directory.resolve("external"));
        Path parentSlot = Files.createDirectory(directory.resolve("parent-slot"));
        try {
            Files.createSymbolicLink(parentSlot.resolve("activity-memory"), externalDir);
        } catch (UnsupportedOperationException | IOException | SecurityException unavailable) {
            return;
        }
        Path throughLink = ActivityMemoryStore.fileFor(parentSlot, UUID.randomUUID(), "persona");
        ActivityMemoryStore parentLinked = ActivityMemoryStore.open(throughLink);
        assertFalse(parentLinked.writable());
        assertFalse(parentLinked.save(new ActivityMemoryStore.Archive(null, null)));
        assertFalse(Files.exists(externalDir.resolve(throughLink.getParent().getFileName()).resolve(throughLink.getFileName())));
    }

    @Test
    void removedSlotIsNotRecreatedAndFailedSaveLeavesPreviousArchive(@TempDir Path directory) throws Exception {
        Path slot = Files.createDirectory(directory.resolve("slot"));
        Path file = slot.resolve("memory.json");
        ActivityMemoryStore store = ActivityMemoryStore.open(file);
        ActivityMemoryStore.Archive original = store.archive();
        Files.delete(slot);
        assertFalse(store.save(new ActivityMemoryStore.Archive(null, null)));
        assertEquals(original, store.archive());
        assertFalse(Files.exists(slot));
    }

    private static String cappedListJson() {
        String event = "null";
        return "{\"version\":1,\"current\":{\"startedAt\":1,\"endedAt\":0,\"recent\":["
                + String.join(",", java.util.Collections.nCopies(257, event))
                + "],\"totals\":[],\"incomplete\":false},\"previous\":null}";
    }

    private static ActivityEvent event(ActivityEvent.Kind kind, String subject, long time, long amount, long occurrences) {
        return new ActivityEvent(kind, subject, time, time, amount, occurrences, ActivityEvent.Source.SERVER);
    }
}
