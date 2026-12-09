package com.minesystem.goals;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class PackRouteStoreTest {
    @TempDir Path temp;

    @Test void absentSnapshotDoesNotCreateSlotOrRouteFile() throws Exception {
        Path slot = temp.resolve("not-created");
        PackRouteStore.Snapshot empty = new PackRouteStore(slot.toFile()).snapshot();
        assertEquals("", empty.summary());
        assertEquals("", empty.fingerprint());
        assertEquals("0", empty.revision());
        assertFalse(empty.paused());
        assertFalse(Files.exists(slot));
    }

    @Test void updatePersistsAcrossReloadAndUsesRevisionCompareAndSet() throws Exception {
        Path slot = Files.createDirectory(temp.resolve("slot"));
        PackRouteStore first = new PackRouteStore(slot.toFile());
        String initial = first.snapshot().revision();
        assertTrue(first.update(initial, "main route", "graph-a", false));
        PackRouteStore.Snapshot saved = new PackRouteStore(slot.toFile()).snapshot();
        assertEquals("main route", saved.summary());
        assertEquals("graph-a", saved.fingerprint());
        assertNotEquals(initial, saved.revision());
        assertFalse(first.update(initial, "stale overwrite", "graph-b", false));
        assertEquals(saved, first.snapshot());
    }

    @Test void routeFilesAreIsolatedBySlot() throws Exception {
        Path firstDir = Files.createDirectory(temp.resolve("first"));
        Path secondDir = Files.createDirectory(temp.resolve("second"));
        PackRouteStore first = new PackRouteStore(firstDir.toFile());
        assertTrue(first.update(first.snapshot().revision(), "one", "fp-one", false));
        PackRouteStore second = new PackRouteStore(secondDir.toFile());
        assertTrue(second.update(second.snapshot().revision(), "two", "fp-two", true));
        assertEquals("one", new PackRouteStore(firstDir.toFile()).snapshot().summary());
        assertTrue(new PackRouteStore(secondDir.toFile()).snapshot().paused());
        assertNotEquals(Files.readString(firstDir.resolve("pack-route.json")),
                Files.readString(secondDir.resolve("pack-route.json")));
    }

    @Test void deleteAndPauseStatePersistIndependently() throws Exception {
        Path slot = Files.createDirectory(temp.resolve("slot"));
        PackRouteStore store = new PackRouteStore(slot.toFile());
        assertTrue(store.update("0", "route", "fp", true));
        PackRouteStore.Snapshot paused = store.snapshot();
        assertTrue(paused.paused());
        assertTrue(store.update(paused.revision(), "", "", paused.paused()));
        PackRouteStore.Snapshot deleted = new PackRouteStore(slot.toFile()).snapshot();
        assertEquals("", deleted.summary());
        assertEquals("", deleted.fingerprint());
        assertTrue(deleted.paused());
    }

    @Test void corruptAndUnreadableRouteFailsClosedWithoutOverwrite() throws Exception {
        Path slot = Files.createDirectory(temp.resolve("slot"));
        Path route = slot.resolve("pack-route.json");
        Files.writeString(route, "{broken");
        String damaged = Files.readString(route);
        PackRouteStore store = new PackRouteStore(slot.toFile());
        assertThrows(IOException.class, () -> store.snapshot());
        assertThrows(IOException.class, () -> store.update("0", "replacement", "fp", false));
        assertEquals(damaged, Files.readString(route));

        Files.delete(route);
        Files.createDirectory(route);
        assertThrows(IOException.class, () -> store.snapshot());
        assertThrows(IOException.class, () -> store.update("0", "replacement", "fp", false));
        assertTrue(Files.isDirectory(route));
    }

    @Test void refusesSummaryWithoutMatchingFingerprint() throws Exception {
        PackRouteStore store = new PackRouteStore(Files.createDirectory(temp.resolve("slot")).toFile());
        assertThrows(IllegalArgumentException.class, () -> store.update("0", "summary", "", false));
        assertThrows(IllegalArgumentException.class, () -> store.update("0", "", "fingerprint", false));
        assertFalse(Files.exists(temp.resolve("slot/pack-route.json")));
    }

    @Test void aFreeTextRouteFromBeforeTheSectionsIsReadAsNoRouteButKeepsItsRevisionAndPause() throws Exception {
        Path slot = Files.createDirectory(temp.resolve("legacy"));
        Files.writeString(slot.resolve("pack-route.json"),
                "{\"version\":1,\"summary\":\"old free text\",\"fingerprint\":\"graph-a\",\"revision\":\"r1\",\"paused\":true}");
        PackRouteStore store = new PackRouteStore(slot.toFile());
        PackRouteStore.Snapshot legacy = store.snapshot();
        assertEquals("", legacy.summary(), "a version-1 route is void; the pack is analysed again in sections");
        assertEquals("", legacy.fingerprint());
        assertEquals("r1", legacy.revision());
        assertTrue(legacy.paused(), "a player's pause survives");
        assertTrue(store.update("r1", "sectioned route", "graph-a", true));
        assertEquals("sectioned route", store.snapshot().summary());
        assertTrue(Files.readString(slot.resolve("pack-route.json")).contains("\"version\":2"));
    }
}
