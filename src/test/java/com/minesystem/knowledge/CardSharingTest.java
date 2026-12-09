package com.minesystem.knowledge;

import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

class CardSharingTest {
    private static KnowledgeCard card() {
        KnowledgeCard card = new KnowledgeCard();
        card.id = "private-conversation-card-id";
        card.source = "private lookup and query";
        card.createdAt = 123;
        card.kind = "recipe";
        card.title = "石镐";
        card.summary = "保留知识，不附带私人记录。";
        card.icon = "minecraft:stone_pickaxe";
        card.tags = new ArrayList<>(List.of("category:recipe", "mod:Minecraft", "生存"));
        card.sections.add(KnowledgeCard.Section.steps("做法", List.of("圆石 ×3", "木棍 ×2")));
        card.sections.add(KnowledgeCard.Section.prose("说明", "第一行\n第二行 `minecraft:stone`"));
        return card;
    }

    @Test void publicProjectionPreservesKnowledgeButStripsPrivateIdentityAndSource() {
        KnowledgeCard original = card();
        String json = CardShareContent.encode(original);
        assertFalse(json.contains(original.id));
        assertFalse(json.contains(original.source));
        assertFalse(json.contains("createdAt"));
        KnowledgeCard received = CardShareContent.decode(json);
        assertEquals("", received.id);
        assertEquals("", received.source);
        assertEquals(0, received.createdAt);
        assertEquals(original.title, received.title);
        assertEquals(original.tags, received.tags);
        assertEquals(original.sections.get(1).text, received.sections.get(1).text);
        assertEquals("steps", received.sections.get(0).kind);
        assertEquals(json, CardShareContent.canonical(json));
        assertEquals("private-conversation-card-id", original.id, "publishing must not mutate the owner");
    }

    @Test void invalidSchemaDepthTypesAndPrivateFieldsAreRefused() {
        String valid = CardShareContent.encode(card());
        var extra = JsonParser.parseString(valid).getAsJsonObject();
        extra.addProperty("source", "secret");
        assertThrows(IllegalArgumentException.class, () -> CardShareContent.decode(extra.toString()));
        extra.remove("source"); extra.addProperty("title", 4);
        assertThrows(IllegalArgumentException.class, () -> CardShareContent.decode(extra.toString()));
        assertThrows(IllegalArgumentException.class, () -> CardShareContent.decode("[".repeat(2000) + "]".repeat(2000)));
        assertThrows(RuntimeException.class, () -> CardShareContent.decode("{bad"));
        assertThrows(RuntimeException.class, () -> CardShareContent.decode("null"));
        assertThrows(RuntimeException.class, () -> CardShareContent.decode("{}"));
    }

    @Test void oversizedFieldsCollectionsUtf8AndControlCodesAreRejectedNotTruncated() {
        KnowledgeCard value = card(); value.title = "x".repeat(257);
        assertThrows(IllegalArgumentException.class, () -> CardShareContent.encode(value));
        value.title = "safe"; value.tags = java.util.Collections.nCopies(33, "tag");
        assertThrows(IllegalArgumentException.class, () -> CardShareContent.encode(value));
        value.tags = List.of("safe"); value.sections.clear();
        value.sections.add(KnowledgeCard.Section.prose("a", "汉".repeat(8100)));
        assertThrows(IllegalArgumentException.class, () -> CardShareContent.encode(value));
        value.sections.clear(); value.title = "unsafe\u00a7c";
        assertThrows(IllegalArgumentException.class, () -> CardShareContent.encode(value));
        value.title = "unsafe\u0000";
        assertThrows(IllegalArgumentException.class, () -> CardShareContent.encode(value));
    }

    @Test void shareRegistryHasCooldownPerSenderLimitsAndExpiry() {
        CardShareRegistry registry = new CardShareRegistry();
        UUID sender = UUID.randomUUID(); String json = CardShareContent.encode(card()); long now = 100_000;
        var first = registry.publish(sender, json, now);
        assertNotNull(first);
        assertNull(registry.publish(sender, json, now + 1));
        for (int i = 1; i < CardShareRegistry.MAX_PER_PLAYER; i++) {
            assertNotNull(registry.publish(sender, json, now + i * CardShareRegistry.COOLDOWN_MS));
        }
        assertNull(registry.publish(sender, json, now + 30_000));
        assertNotNull(registry.publish(UUID.randomUUID(), json, now + 30_000));
        assertSame(first, registry.find(first.token(), now + CardShareRegistry.LIFETIME_MS - 1));
        assertNull(registry.find(first.token(), now + CardShareRegistry.LIFETIME_MS));
        assertNull(registry.find(UUID.randomUUID(), now));
        assertEquals(0, registry.size(now + CardShareRegistry.LIFETIME_MS + 40_000));
    }

    @Test void registryIsBoundedAcrossSendersAndSessionsAreIndependent() {
        CardShareRegistry registry = new CardShareRegistry(); String json = CardShareContent.encode(card());
        for (int i = 0; i < CardShareRegistry.MAX_SHARES; i++) assertNotNull(registry.publish(UUID.randomUUID(), json, 100));
        assertEquals(CardShareRegistry.MAX_SHARES, registry.size(100));
        assertNull(registry.publish(UUID.randomUUID(), json, 100));
        assertEquals(0, new CardShareRegistry().size(100));
        assertNotNull(registry.publish(UUID.randomUUID(), json, 100 + CardShareRegistry.LIFETIME_MS));
    }

    @Test void publishingAndResolvingDoNotSaveBeforeExplicitReceipt(@TempDir Path dir) throws Exception {
        CardStore.init(dir.toFile());
        var registry = new CardShareRegistry();
        var offer = registry.publish(UUID.randomUUID(), CardShareContent.encode(card()), 100);
        assertNotNull(registry.find(offer.token(), 101));
        assertTrue(CardStore.all().isEmpty());
        try (var files = Files.list(dir)) { assertEquals(0, files.count()); }
        assertEquals(CardStore.ReceiveResult.SAVED, CardStore.receiveShared(offer.json()));
        KnowledgeCard saved = CardStore.all().get(0);
        assertTrue(saved.id.startsWith("shared-"));
        assertEquals("", saved.source);
        assertTrue(saved.createdAt > 123);
        assertEquals(1, CardStore.unreadCount());
        Path file = dir.resolve(saved.id + ".json");
        byte[] bytes = Files.readAllBytes(file); var modified = Files.getLastModifiedTime(file);
        assertEquals(CardStore.ReceiveResult.ALREADY_SAVED, CardStore.receiveShared(offer.json()));
        assertArrayEquals(bytes, Files.readAllBytes(file));
        assertEquals(modified, Files.getLastModifiedTime(file));
        assertEquals(1, CardStore.all().size());
        CardStore.init(dir.toFile());
        assertEquals(CardStore.ReceiveResult.ALREADY_SAVED, CardStore.receiveShared(offer.json()));
    }

    @Test void collisionOrFailedStorageNeverOverwritesOrClaimsSuccess(@TempDir Path dir) throws Exception {
        CardStore.init(dir.toFile()); String json = CardShareContent.encode(card());
        Path collision = dir.resolve(CardShareContent.localId(json) + ".json");
        Files.writeString(collision, "unrelated or damaged existing file");
        assertEquals(CardStore.ReceiveResult.FAILED, CardStore.receiveShared(json));
        assertEquals("unrelated or damaged existing file", Files.readString(collision));
        assertEquals(CardStore.ReceiveResult.FAILED, CardStore.receiveShared("{}"));
        Path notDirectory = dir.resolve("not-a-directory"); Files.writeString(notDirectory, "keep");
        CardStore.init(notDirectory.toFile());
        assertEquals(CardStore.ReceiveResult.FAILED, CardStore.receiveShared(json));
        assertEquals("keep", Files.readString(notDirectory));
        try (var files = Files.list(dir)) {
            assertFalse(files.anyMatch(path -> path.getFileName().toString().endsWith(".tmp")),
                    "temporary writes are cleaned up; the store may retain its read watermark");
        }
    }

    @Test void missingLegacyFacetsNormalizeOnlyTheLocalCopyAndStillDeduplicate(@TempDir Path dir) {
        CardStore.init(dir.toFile());
        KnowledgeCard legacy = card(); legacy.tags = new ArrayList<>(List.of("Old Topic"));
        String json = CardShareContent.encode(legacy);
        assertEquals(CardStore.ReceiveResult.SAVED, CardStore.receiveShared(json));
        assertEquals(List.of("Old Topic"), legacy.tags);
        assertEquals(CardStore.ReceiveResult.ALREADY_SAVED, CardStore.receiveShared(json));
        assertEquals(1, CardStore.all().size());
        KnowledgeCard stored = CardStore.all().get(0);
        assertTrue(stored.tags.contains("category:recipe"));
        assertTrue(stored.tags.contains("mod:unknown"));
        assertTrue(stored.tags.contains("Old Topic"));
    }

    @Test void identityIgnoresOwnerMetadataAndChangesWithContent() {
        KnowledgeCard first = card(), second = card();
        second.id = "another-private-id"; second.source = "another source"; second.createdAt = 999;
        assertEquals(CardShareContent.localId(CardShareContent.encode(first)), CardShareContent.localId(CardShareContent.encode(second)));
        second.summary += "new knowledge";
        assertNotEquals(CardShareContent.localId(CardShareContent.encode(first)), CardShareContent.localId(CardShareContent.encode(second)));
    }
}
