package com.minesystem.activity;

import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ActivityNamesTest {
    @Test void frozenNamesRemainAvailableAfterClientLifecycleAndUnknownIdsStayExact() {
        ActivityTimeline.Names names = ActivityNames.frozen(
                Map.of("mod:item", "Localized item（mod:item）"),
                Map.of("mod:biome", "Localized biome（mod:biome）"),
                Map.of("mod:dimension", "Localized dimension（mod:dimension）"),
                Map.of("mod:structure", "Localized structure（mod:structure）"));

        // This immutable lookup object remains usable by worker-thread render after its client capture.
        assertEquals("Localized item（mod:item）", names.thing("mod:item"));
        assertEquals("unknown:item", names.thing("unknown:item"));
        assertEquals("Localized biome（mod:biome）", names.biome("mod:biome"));
        assertEquals("unknown:biome", names.biome("unknown:biome"));
        assertEquals("Localized dimension（mod:dimension）", names.dimension("mod:dimension"));
        assertEquals("unknown:dimension", names.dimension("unknown:dimension"));
        assertEquals("Localized structure（mod:structure）", names.structure("mod:structure"));
        assertEquals("unknown:structure", names.structure("unknown:structure"));
    }

    @Test void unresolvedDescriptionKeyFallsBackToIdentifierAndResolvedModNameKeepsId() {
        ResourceLocation id = ResourceLocation.parse("mod:widget");
        assertEquals("mod:widget", ActivityNames.localized("item.mod.widget", "item.mod.widget", id, "mod:widget"));
        assertEquals("Widget（mod:widget）", ActivityNames.localized("Widget", "item.mod.widget", id, "mod:widget"));
    }

    @Test void actualCaptureFreezesNamesOnClientBeforeWorkerRender() throws Exception {
        String source = Files.readString(Path.of("src/main/java/com/minesystem/activity/ActivityHistoryController.java"));
        String capture = source.substring(source.indexOf("public static String capture()"), source.indexOf("private static boolean sameOwner"));
        assertTrue(capture.contains("QuestStore.onClientThread"));
        assertTrue(capture.contains("ActivityNames.snapshot(snapshot.archive())"));
        assertTrue(capture.indexOf("ActivityNames.snapshot") < capture.indexOf("captured.render()"));
        assertTrue(capture.contains("return captured == null ? \"\" : captured.render()"));
    }
}
