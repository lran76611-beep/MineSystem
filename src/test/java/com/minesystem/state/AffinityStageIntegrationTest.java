package com.minesystem.state;

import com.minesystem.affinity.Affinity;
import com.minesystem.affinity.AffinityStages;
import com.minesystem.agent.PromptBuilder;
import com.minesystem.goals.BaseGoal;
import com.minesystem.goals.GoalProgress;
import com.minesystem.goals.GoalRegistry;
import com.minesystem.goals.GoalSet;
import com.minesystem.persona.Persona;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class AffinityStageIntegrationTest {
    @TempDir Path root;
    Field cache; Object previous;
    @BeforeEach void configure() throws Exception {
        GoalSet set = new GoalSet(); set.id = "line";
        BaseGoal node = new BaseGoal(); node.id = "a"; set.nodes.add(node);
        cache = GoalRegistry.class.getDeclaredField("cache"); cache.setAccessible(true);
        previous = cache.get(null); cache.set(null, Map.of("line", set));
        Path file = root.resolve("config/minesystem/affinity_stages.json"); Files.createDirectories(file.getParent());
        Files.writeString(file, "{\"goalSets\":{\"line\":{\"baseCaps\":{\"closeness\":19},"
                + "\"stages\":[{\"id\":\"unlock\",\"goalIds\":[\"a\"],\"caps\":{\"closeness\":100}}]}}}");
        AffinityStages.load(root.resolve("config").toFile());
    }
    @AfterEach void restore() throws Exception {
        cache.set(null, previous); AffinityStages.load(root.resolve("reset").toFile());
    }
    private CompanionState state() {
        CompanionState state = CompanionState.load(root.resolve("slot").toFile());
        state.setGoals(new GoalProgress("line")); return state;
    }
    private Persona persona() {
        Persona persona = new Persona(); persona.id = "observer"; persona.codename = "Public";
        persona.realName = "Hidden"; persona.realNameFacet = "name";
        Persona.Facet facet = new Persona.Facet(); facet.title = "name"; facet.line = "SECRET_FACET";
        facet.requires.put("closeness", 80); persona.facets.add(facet);
        Persona.Chapter chapter = new Persona.Chapter(); chapter.id = "chapter"; chapter.text = "Hidden memory";
        chapter.requires.put("closeness", 80); persona.backstory.chapters.add(chapter);
        return persona;
    }
    @Test void projectedStateAndPromptStayCappedUntilGoalCompletion() {
        CompanionState state = state(); state.affinity().set("closeness", 88);
        Persona persona = persona(); persona.affinityLines.put("closeness", Map.of("low", "CAPPED", "very_high", "RELEASED"));
        assertEquals(88, state.affinity().get("closeness"), "the cap never overwrites the accumulated value");
        assertEquals(Affinity.LOW, Affinity.tierOf(state.effectiveAffinity().get("closeness")),
                "the cap determines the currently exposed tier");
        assertFalse(state.knownNames(persona).contains("Hidden"));
        String prompt = PromptBuilder.build(persona, state.effectiveAffinity(), null);
        assertTrue(prompt.contains("CAPPED")); assertFalse(prompt.contains("RELEASED")); assertFalse(prompt.contains("SECRET_FACET"));
        assertFalse(state.storyProgress().refresh(persona, state.effectiveAffinity()));
        state.goals().complete("a");
        assertEquals(88, state.effectiveAffinity().get("closeness"));
        assertTrue(state.knownNames(persona).contains("Hidden"));
        assertTrue(state.storyProgress().refresh(persona, state.effectiveAffinity()));
        assertEquals(88, state.affinity().get("closeness"));
    }
    @Test void rawValuesAndLegalNamesSurviveReloadAndCapReturn() {
        CompanionState state = state(); state.affinity().set("closeness", 88); state.goals().complete("a");
        assertTrue(state.knownNames(persona()).contains("Hidden"));
        state.setGoals(new GoalProgress("line")); state.saveMeta();
        CompanionState reloaded = CompanionState.load(state.worldDir());
        assertEquals(88, reloaded.affinity().get("closeness")); assertEquals(19, reloaded.effectiveAffinity().get("closeness"));
        assertTrue(reloaded.knownNames(persona()).contains("Hidden"));
    }
    @Test void legacyNameEligibilityIsRememberedOnceWithoutReplayingStories() throws Exception {
        Path slot = root.resolve("slot"); Files.createDirectories(slot);
        String legacy = "{\"persona\":\"observer\",\"firstMeetingDone\":true,\"affinity\":{\"closeness\":88}} ";
        Files.writeString(slot.resolve("slot.json"), legacy);
        CompanionState state = state();
        assertTrue(state.knownNames(persona()).contains("Hidden")); assertTrue(state.firstMeetingDone());
        assertNull(state.storyProgress().firstPending(persona()));
        assertEquals(legacy, Files.readString(slot.resolve("slot.json")), "loading must not rewrite a legacy save");
        assertTrue(state.saveMeta());
        assertTrue(Files.readString(slot.resolve("slot.json")).contains("nameUnlockEvidence"));
        assertTrue(CompanionState.load(state.worldDir()).knownNames(persona()).contains("Hidden"));
    }
    @Test void legacyLowSnapshotCannotGrantLaterRawUnlockUnderCap() throws Exception {
        Path slot = root.resolve("slot"); Files.createDirectories(slot);
        Files.writeString(slot.resolve("slot.json"), "{\"persona\":\"observer\",\"affinity\":{\"closeness\":0}}");
        CompanionState state = state(); state.affinity().set("closeness", 88); state.saveMeta();
        assertFalse(state.knownNames(persona()).contains("Hidden"));
        state.goals().complete("a"); assertTrue(state.knownNames(persona()).contains("Hidden"));
        state.setGoals(new GoalProgress("line"));
        assertTrue(CompanionState.load(state.worldDir()).knownNames(persona()).contains("Hidden"));
    }
    @Test void presentedChapterPreservesItsLawfullyDeliveredNameAndNeverReplays() {
        CompanionState state = state(); Persona persona = persona();
        state.storyProgress().markPresented(persona.id, "chapter");
        assertTrue(state.knownNames(persona).contains("Hidden"));
        state.storyProgress().refresh(persona, state.effectiveAffinity());
        assertTrue(state.storyProgress().isUnlocked(persona.id, "chapter"));
        assertTrue(state.storyProgress().isPresented(persona.id, "chapter"));
        assertFalse(state.storyProgress().isPending(persona.id, "chapter"));
        persona.backstory.chapters.get(0).requires.clear();
        assertTrue(state.knownNames(persona).contains("Hidden"), "already delivered names survive changed gates");
    }
    @Test void uiResourcesExposeAccumulatedEffectiveCapAndTier() throws Exception {
        String html = Files.readString(Path.of("src/main/resources/assets/apricityui/apricity/screens/affinity.html"));
        assertTrue(html.contains("opus-relationship.css"));
        String css = Files.readString(Path.of("src/main/resources/assets/apricityui/apricity/aisys/opus-relationship.css"));
        assertTrue(css.contains(".dim-level")); assertTrue(css.contains("overflow-y: auto"));
        for (String language : new String[]{"zh_cn", "en_us"}) {
            var json = com.google.gson.JsonParser.parseString(Files.readString(Path.of(
                    "src/main/resources/assets/minesystem/lang/" + language + ".json"))).getAsJsonObject();
            String label = json.get("minesystem.affinity.values").getAsString();
            assertEquals(4, label.split("%s", -1).length - 1);
        }
        String ui = Files.readString(Path.of("src/main/java/com/minesystem/client/ui/AisysAffinityUi.java"));
        assertTrue(ui.contains("state.effectiveAffinity()")); assertTrue(ui.contains("state.affinityCaps()"));
        assertTrue(ui.contains("state.affinity().get(dimension)"));
        assertTrue(ui.contains("level(dimension, effective)"));
    }

    @Test void nativeRowsExposeRawEffectiveCapAndTierBeforeAndAfterAuthorityUnlock() throws Exception {
        var previousLanguage = net.minecraft.locale.Language.getInstance();
        var translations = com.google.gson.JsonParser.parseString(Files.readString(Path.of(
                "src/main/resources/assets/minesystem/lang/en_us.json"))).getAsJsonObject();
        net.minecraft.locale.Language.inject(new net.minecraft.locale.Language() {
            @Override public String getOrDefault(String key) { return getOrDefault(key, key); }
            @Override public String getOrDefault(String key, String fallback) {
                return translations.has(key) ? translations.get(key).getAsString() : fallback;
            }
            @Override public boolean has(String key) { return translations.has(key); }
            @Override public boolean isDefaultRightToLeft() { return false; }
            @Override public net.minecraft.util.FormattedCharSequence getVisualOrder(net.minecraft.network.chat.FormattedText text) {
                return net.minecraft.util.FormattedCharSequence.forward(text.getString(), net.minecraft.network.chat.Style.EMPTY);
            }
        });
        var document = new com.sighs.apricityui.init.Document("test://affinity-stage", false);
        try {
            String path = "test/affinity-stage.html";
            com.sighs.apricityui.parser.HTML.putTemple(path, Files.readString(Path.of(
                    "src/main/resources/assets/apricityui/apricity/screens/affinity.html")));
            try (var context = com.sighs.apricityui.init.Document.withContext(document)) {
                var parsed = com.sighs.apricityui.parser.HTML.create(document, path);
                assertNotNull(parsed);
                document.documentElement = parsed.documentElement();
                document.head = parsed.head(); document.body = parsed.body();
            }
            CompanionState state = state(); Persona persona = persona(); state.setPersonaId(persona.id);
            state.affinity().set(Affinity.CLOSENESS, 88);
            com.minesystem.client.ui.AisysAffinityUi.render(document, state, persona);
            var row = document.getElementById("rows").querySelectorAll(".dimension").stream()
                    .filter(element -> Affinity.CLOSENESS.equals(element.getAttribute("data-dimension")))
                    .findFirst().orElseThrow();
            assertEquals("+19", row.querySelector(".dim-value").getTextContent());
            assertEquals(net.minecraft.network.chat.Component.translatable(
                    "minesystem.affinity.level.closeness." + Affinity.LOW).getString(),
                    row.querySelector(".dim-word").getTextContent());
            assertTrue(row.querySelector(".dim-desc").getTextContent().contains("+88"), "accumulated value remains visible");
            assertTrue(row.querySelector(".dim-desc").getTextContent().contains("19"), "the authoritative stage cap is visible");
            state.goals().complete("a");
            com.minesystem.client.ui.AisysAffinityUi.render(document, state, persona);
            var unlocked = document.getElementById("rows").querySelectorAll(".dimension").stream()
                    .filter(element -> Affinity.CLOSENESS.equals(element.getAttribute("data-dimension")))
                    .findFirst().orElseThrow();
            assertEquals("+88", unlocked.querySelector(".dim-value").getTextContent());
            assertEquals(net.minecraft.network.chat.Component.translatable(
                    "minesystem.affinity.level.closeness." + Affinity.tierOf(88)).getString(),
                    unlocked.querySelector(".dim-word").getTextContent());
            assertFalse(unlocked.querySelector(".dim-desc").getTextContent().contains("+88"), "obsolete cap annotation is removed");
        } finally {
            document.disposeLifecycle();
            net.minecraft.locale.Language.inject(previousLanguage);
        }
    }
}
