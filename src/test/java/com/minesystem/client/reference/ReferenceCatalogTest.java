package com.minesystem.client.reference;

import com.minesystem.chat.reference.ChatReference;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ReferenceCatalogTest {
    private static ChatReference item(int index, String label, String detail) {
        return ChatReference.of(ChatReference.Kind.ITEM, "item:" + index, "minecraft", label, detail);
    }

    @Test
    void purePageHelperFiltersUnicodeCaseInsensitivelyAndClampsPagination() {
        List<ChatReference> all = new ArrayList<>();
        for (int i = 0; i < 15; i++) all.add(item(i, i % 2 == 0 ? "石块 STONE" : "木板", "材料"));
        all.add(item(0, "duplicate", "ignored"));

        ReferenceCatalog.Page page = ReferenceCatalog.page(all, "  stone ", 1, 3, "test", "");
        assertEquals(8, page.total(), "query results are unique by stable reference identity");
        assertEquals(1, page.offset());
        assertEquals(3, page.limit());
        assertEquals(3, page.items().size());
        assertEquals("test", page.engine());
        assertEquals("", page.notice());
        assertThrows(UnsupportedOperationException.class, () -> page.items().clear());

        ReferenceCatalog.Page unicode = ReferenceCatalog.page(all, "石块", -5, 2, "test", "");
        assertEquals(8, unicode.total());
        assertEquals(0, unicode.offset());
        assertEquals(2, unicode.items().size());

        ReferenceCatalog.Page clamped = ReferenceCatalog.page(all, "", Integer.MAX_VALUE, 1000, "test", "");
        assertEquals(all.size() - 1, clamped.total());
        assertEquals(clamped.total(), clamped.offset());
        assertEquals(100, clamped.limit());
        assertEquals(0, clamped.items().size());
    }

    @Test
    void blankQueryBrowsesAndNoMatchReturnsUsefulNotice() {
        List<ChatReference> all = List.of(item(1, "石头", ""), item(2, "木头", ""));
        ReferenceCatalog.Page browse = ReferenceCatalog.page(all, "", 0, 12, "test", "");
        assertEquals(2, browse.total());
        assertEquals(2, browse.items().size());

        ReferenceCatalog.Page empty = ReferenceCatalog.page(all, "没有", 0, 12, "test", "");
        assertEquals(0, empty.total());
        assertEquals("没有匹配的参考。", empty.notice());
    }

    @Test void localQueryUsesTheSame128CodePointBoundAsIngredientSearch() {
        String query = "😀".repeat(128);
        var reference = item(1, "Unicode", query);
        assertEquals(1, ReferenceCatalog.page(List.of(reference), query + "x", 0, 12, "test", "").total());
    }


    @Test void cardReferencesUseOnlyAnAlreadyBoundLibraryWithoutWrites(@org.junit.jupiter.api.io.TempDir java.nio.file.Path root) throws Exception {
        var field = com.minesystem.knowledge.CardStore.class.getDeclaredField("directory");
        field.setAccessible(true); Object prior = field.get(null);
        try {
            field.set(null, null);
            assertThrows(IllegalStateException.class, com.minesystem.knowledge.CardStore::referenceSnapshot);
            java.nio.file.Path missing = root.resolve("missing-library"); field.set(null, missing.toFile());
            assertEquals(List.of(), com.minesystem.knowledge.CardStore.referenceSnapshot());
            org.junit.jupiter.api.Assertions.assertFalse(java.nio.file.Files.exists(missing));
            field.set(null, root.toFile());
            java.nio.file.Path card = root.resolve("synthetic-card.json"), marker = root.resolve(".read-watermark");
            java.nio.file.Path iconless = root.resolve("iconless-card.json");
            java.nio.file.Files.writeString(card, "{\"id\":\"synthetic-card\",\"title\":\"Synthetic card\",\"summary\":\"Literal data\",\"icon\":\"minecraft:stone\",\"sections\":[]}");
            java.nio.file.Files.writeString(iconless, "{\"id\":\"iconless-card\",\"title\":\"Unillustrated card\",\"icon\":\"https://example.invalid/art.png\",\"sections\":[]}");
            java.nio.file.Files.writeString(marker, "synthetic unchanged marker");
            byte[] before = java.nio.file.Files.readAllBytes(card), iconlessBefore = java.nio.file.Files.readAllBytes(iconless);
            byte[] markerBefore = java.nio.file.Files.readAllBytes(marker);
            var page = ReferenceCatalog.search(ChatReference.Kind.CARD, "Synthetic", 0);
            assertEquals(1, page.items().size());
            assertEquals("minecraft:stone", page.items().get(0).icon());
            assertEquals(page.items(), ReferenceCatalog.resolveAll(page.items()), "exact re-resolution retains the current icon snapshot");
            var unillustrated = ReferenceCatalog.search(ChatReference.Kind.CARD, "Unillustrated", 0);
            assertEquals(1, unillustrated.items().size());
            assertEquals("", unillustrated.items().get(0).icon(), "unsafe card art is omitted for the visible book fallback");
            assertEquals(unillustrated.items(), ReferenceCatalog.resolveAll(unillustrated.items()));
            org.junit.jupiter.api.Assertions.assertArrayEquals(before, java.nio.file.Files.readAllBytes(card));
            org.junit.jupiter.api.Assertions.assertArrayEquals(iconlessBefore, java.nio.file.Files.readAllBytes(iconless));
            org.junit.jupiter.api.Assertions.assertArrayEquals(markerBefore, java.nio.file.Files.readAllBytes(marker));
            java.nio.file.Files.delete(card);
            assertThrows(IllegalArgumentException.class, () -> ReferenceCatalog.resolveAll(page.items()));
        } finally { field.set(null, prior); }
    }
    @Test void questReferencesRetainConcreteTargetsBehindLongGenericDescriptions() throws Exception {
        var quest = new com.minesystem.tasks.Quest("target-reference", "前往暮色", "简短目标", "ai", "");
        var collect = new com.minesystem.tasks.Step("s1", "collect", "minecraft:iron_ingot", 16, "准备材料。".repeat(80));
        var kill = new com.minesystem.tasks.Step("s2", "kill", "twilightforest:naga", 1, "清理敌人。".repeat(80));
        quest.steps.add(collect); quest.steps.add(kill);
        var method = ReferenceCatalog.class.getDeclaredMethod("questReference", com.minesystem.tasks.Quest.class);
        method.setAccessible(true);
        var reference = (ChatReference) method.invoke(null, quest);
        org.junit.jupiter.api.Assertions.assertTrue(reference.detail().contains(collect.label()));
        org.junit.jupiter.api.Assertions.assertTrue(reference.detail().contains(kill.label()));
        org.junit.jupiter.api.Assertions.assertTrue(reference.detail().contains("收集 minecraft:iron_ingot"));
        org.junit.jupiter.api.Assertions.assertTrue(reference.detail().contains("击杀 twilightforest:naga"));
        assertEquals("准备材料。".repeat(80), collect.desc, "rendering never rewrites saved requirements");
        assertEquals("pending", collect.status);
        assertEquals(0, kill.progress);
    }
}
