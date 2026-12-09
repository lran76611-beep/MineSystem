package com.minesystem.goals;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * On a dedicated server the client's own config folder is not the pack, so the goal set has to
 * come from the server. It must then be the definition the client plans and syncs against -
 * including its id and its fingerprint, because progress is keyed by both.
 */
class GoalRegistryInjectionTest {

    private static final String FTB = "{\"id\":\"ftb\",\"title\":\"FTB 任务\","
            + "\"importedHash\":\"readable-text-v6:aaa:bbb:zh_cn\","
            + "\"chapters\":[{\"id\":\"c1\",\"title\":\"第一章\",\"order\":0}],"
            + "\"nodes\":[{\"id\":\"c1:g1\",\"title\":\"收集木头\",\"ftbQuestId\":\"1A2B\"},"
            + "{\"id\":\"c1:g2\",\"title\":\"做工作台\",\"ftbQuestId\":\"3C4D\",\"requires\":[\"c1:g1\"]}]}";

    @AfterEach
    void clear() {
        GoalRegistry.clearInjected();
    }

    @Test
    void theServerDefinitionIsTheOneTheClientUses() {
        GoalRegistry.inject(Map.of("ftb.json", FTB));

        assertTrue(GoalRegistry.hasInjected(), "the client must know the definitions came from the server");
        GoalSet set = GoalRegistry.all().get("ftb");
        assertNotNull(set, "the set the server sent must be the one the client plans with");
        assertEquals(2, set.nodes.size());
        assertEquals("c1:g2", set.nodes.get(1).id);
        assertNotNull(GoalRegistry.find("ftb"), "and it must be offered as a usable set");
        assertTrue(GoalRegistry.available().containsKey("ftb"));
    }

    @Test
    void anEmptyServerSetMeansNoGoalsRatherThanAStaleLocalFile() {
        GoalRegistry.inject(Map.of());

        assertTrue(GoalRegistry.hasInjected(), "a server with no goal files still owns the answer");
        assertTrue(GoalRegistry.all().isEmpty(), "an empty server set must not fall back to local files");
    }

    @Test
    void clearingTheInjectionRemovesTheServerSet() {
        GoalRegistry.inject(Map.of("injection-probe.json",
                FTB.replace("\"ftb\"", "\"injection-probe\"")));
        assertNotNull(GoalRegistry.all().get("injection-probe"));

        GoalRegistry.clearInjected();

        assertFalse(GoalRegistry.hasInjected(), "a disconnect drops the server's definitions");
        assertNull(GoalRegistry.all().get("injection-probe"),
                "leaving the server must not leave its roadmap behind for the next world");
    }

    @Test
    void anInjectedSetKeepsTheFingerprintTheServerComputed(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("ftb.json"), FTB, StandardCharsets.UTF_8);
        GoalSet fromDisk = GoalRegistry.readFolder(dir.toFile()).get(0);
        assertEquals("readable-text-v6:aaa:bbb:zh_cn", fromDisk.importedHash);

        GoalRegistry.inject(Map.of("ftb.json", FTB));
        GoalSet injected = GoalRegistry.all().get("ftb");

        assertNotNull(injected, "the injected set must be readable");
        assertEquals(fromDisk.id, injected.id, "the set id namespaces progress and payouts");
        assertEquals(fromDisk.importedHash, injected.importedHash,
                "the fingerprint must match the one the server computed from the same document");
        assertEquals(fromDisk.nodes.size(), injected.nodes.size());
        assertEquals(fromDisk.node("c1:g2").ftbQuestId, injected.node("c1:g2").ftbQuestId,
                "FTB step binding resolves the same quests on both sides");
        assertEquals(fromDisk.chapters.get(0).id, injected.chapters.get(0).id);
    }

    @Test
    void anInjectedSetBeatsTheSameIdOnDisk(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("ftb.json"), FTB.replace("收集木头", "本地木头"),
                StandardCharsets.UTF_8);
        GoalSet fromDisk = GoalRegistry.readFolder(dir.toFile()).get(0);
        assertEquals("本地木头", fromDisk.node("c1:g1").title,
                "precondition: the local file says something else");

        Map<String, String> documents = new LinkedHashMap<>();
        documents.put("ftb.json", FTB);
        GoalRegistry.inject(documents);

        GoalSet injected = GoalRegistry.all().get("ftb");
        assertNotNull(injected);
        assertEquals("收集木头", injected.node("c1:g1").title,
                "for this connection the server's definition wins over the local file");
        assertEquals(fromDisk.id, injected.id);
    }

    @Test
    void aBrokenDocumentCostsOnlyThatDocument() {
        Map<String, String> documents = new LinkedHashMap<>();
        documents.put("broken.json", "{not json");
        documents.put("ftb.json", FTB);

        GoalRegistry.inject(documents);

        assertNotNull(GoalRegistry.all().get("ftb"), "a pack author's typo must not leave no goals at all");
    }
}
