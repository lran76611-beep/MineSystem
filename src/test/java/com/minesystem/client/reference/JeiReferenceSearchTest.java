package com.minesystem.client.reference;

import com.minesystem.chat.reference.ChatReference;
import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JeiReferenceSearchTest {

    @Test
    void sharedFilterTextIsRestoredAfterSuccess() {
        FakeFilter filter = new FakeFilter("player's filter");
        String result = JeiReferenceSearch.withFilterText(filter, "ore",
                () -> {
                    assertEquals("ore", filter.text);
                    return List.of("mod:ore");
                }, values -> String.join(",", values));

        assertEquals("mod:ore", result);
        assertEquals("player's filter", filter.text);
    }

    @Test
    void sharedFilterTextIsRestoredWhenReadOrMappingFails() {
        FakeFilter readFailure = new FakeFilter("saved");
        assertThrows(IllegalStateException.class, () -> JeiReferenceSearch.withFilterText(
                readFailure, "temporary", () -> { throw new IllegalStateException("read failed"); },
                values -> values));
        assertEquals("saved", readFailure.text);

        FakeFilter mappingFailure = new FakeFilter("saved again");
        assertThrows(IllegalArgumentException.class, () -> JeiReferenceSearch.withFilterText(
                mappingFailure, "temporary", () -> List.of("ingredient"),
                values -> { throw new IllegalArgumentException("mapping failed"); }));
        assertEquals("saved again", mappingFailure.text);
    }

    @Test
    void deduplicatesReferencesAndCapsEveryPageAtTwelve() {
        List<ChatReference> references = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            references.add(ChatReference.of(ChatReference.Kind.ITEM, "test:item_" + i,
                    "registry", "Item " + i, ""));
        }
        references.add(ChatReference.of(ChatReference.Kind.ITEM, "test:item_7",
                "registry", "duplicate display text", ""));

        ReferenceCatalog.Page page = JeiReferenceSearch.page(references, 4, 80, "jei", "notice");
        assertEquals(20, page.total());
        assertEquals(12, page.limit());
        assertEquals(12, page.items().size());
        assertEquals(4, page.offset());
        assertEquals("test:item_4", page.items().get(0).id());
        assertEquals("jei", page.engine());
    }

    @Test
    void queryIsBoundedByUnicodeCodePointsAndFallbackExplainsItsScope() {
        String query = "😀".repeat(140);
        String bounded = JeiReferenceSearch.boundedQuery(query);
        assertEquals(128, bounded.codePointCount(0, bounded.length()));

        String notice = JeiReferenceSearch.fallbackNotice();
        assertTrue(notice.contains("注册表名称/ID 字面搜索"));
        assertFalse(notice.contains("按注册表 ID 去重"));
        assertFalse(notice.contains("NBT/组件变体"));
        assertFalse(notice.contains("兼容"));
    }

    @Test
    void exactResolutionRejectsMissingOrRetargetedRegistryIdentity() {
        ChatReference missing = ChatReference.of(ChatReference.Kind.ITEM, "example:missing",
                "registry", "old name", "old detail");
        assertThrows(IllegalArgumentException.class, () -> JeiReferenceSearch.resolveExact(
                missing, ChatReference.Kind.ITEM, id -> null, Entry::id));

        ChatReference wrongScope = ChatReference.of(ChatReference.Kind.ITEM, "example:present",
                "somewhere-else", "name", "");
        assertThrows(IllegalArgumentException.class, () -> JeiReferenceSearch.resolveExact(
                wrongScope, ChatReference.Kind.ITEM,
                id -> new Entry(new ResourceLocation("example", "present")), Entry::id));

        ChatReference exactId = ChatReference.of(ChatReference.Kind.ITEM, "example:present",
                "registry", "name", "");
        assertThrows(IllegalArgumentException.class, () -> JeiReferenceSearch.resolveExact(
                exactId, ChatReference.Kind.ITEM,
                id -> new Entry(new ResourceLocation("example", "other")), Entry::id));
    }

    @Test
    void facadeSourceDoesNotMentionJeiTypes() throws Exception {
        String source = Files.readString(Path.of(
                "src/main/java/com/minesystem/client/reference/JeiReferenceSearch.java"),
                StandardCharsets.UTF_8);
        assertFalse(source.contains("mezz.jei"));
        assertFalse(source.contains("IJeiRuntime"));
        assertFalse(source.contains("IIngredientFilter"));
        assertFalse(source.contains("VanillaTypes"));
        assertFalse(source.contains("ForgeTypes"));
    }

    @Test
    void emptyJeiResultFallsBackToRegistryForBlankAndMatchingQueries() {
        ChatReference apple = ChatReference.of(ChatReference.Kind.ITEM, "minecraft:apple",
                "registry", "Apple", "detail");
        ChatReference bread = ChatReference.of(ChatReference.Kind.ITEM, "minecraft:bread",
                "registry", "Bread", "detail");
        List<ChatReference> registry = List.of(apple, bread);

        // Blank query with empty JEI list -> falls back to registry
        ReferenceCatalog.Page blankFallback = JeiReferenceSearch.searchWith(
                "", 0, 12, true,
                q -> List.of(),
                id -> null,
                () -> registry);
        assertEquals("registry", blankFallback.engine());
        assertEquals(2, blankFallback.total());
        assertEquals(2, blankFallback.items().size());

        // Non-blank query with empty JEI list but matching registry -> falls back to registry
        ReferenceCatalog.Page queryFallback = JeiReferenceSearch.searchWith(
                "apple", 0, 12, true,
                q -> List.of(),
                id -> null,
                () -> registry);
        assertEquals("registry", queryFallback.engine());
        assertEquals(1, queryFallback.total());
        assertEquals("minecraft:apple", queryFallback.items().get(0).id());

        // Non-empty JEI result keeps "jei" engine
        ReferenceCatalog.Page jeiHit = JeiReferenceSearch.searchWith(
                "bread", 0, 12, true,
                q -> List.of("minecraft:bread"),
                id -> "minecraft:bread".equals(id) ? bread : null,
                () -> registry);
        assertEquals("jei", jeiHit.engine());
        assertEquals(1, jeiHit.total());
        assertEquals("minecraft:bread", jeiHit.items().get(0).id());
        assertEquals("", jeiHit.notice(), "normal JEI results do not show internal registry-ID dedup notes");
    }

    private record Entry(ResourceLocation id) { }

    private static final class FakeFilter implements JeiReferenceSearch.FilterTextAccess {
        private String text;

        private FakeFilter(String text) {
            this.text = text;
        }

        @Override
        public String getFilterText() {
            return text;
        }

        @Override
        public void setFilterText(String text) {
            this.text = text;
        }
    }
}
