package com.minesystem.persona;

import com.minesystem.affinity.Affinity;
import com.minesystem.agent.PromptBuilder;
import com.minesystem.state.CompanionState;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StoryProgressTest {

    @Test
    void pendingStorySurvivesFailureAndPresentedStoryIsNotRequeued() {
        Persona persona = persona();
        Affinity affinity = new Affinity();
        StoryProgress progress = new StoryProgress();

        assertTrue(progress.refresh(persona, affinity));
        assertTrue(progress.isUnlocked("observer", "first"));
        assertFalse(progress.isPresented("observer", "first"));
        assertEquals("first", progress.firstPending(persona).id);

        // No commit represents a failed, cancelled, or truncated request.
        assertEquals("first", progress.firstPending(persona).id);
        assertTrue(progress.markPresented("observer", "first"));
        assertTrue(progress.isPresented("observer", "first"));
        assertFalse(progress.pending.get("observer").contains("first"));
        assertEquals(0, progress.refresh(persona, affinity) ? 1 : 0,
                "refresh must not requeue a story after presentation");
        assertTrue(progress.markPresented("observer", "first") == false);
    }

    @Test
    void stateRoundTripKeepsUnlockedPendingAndPresented(@TempDir Path root) throws Exception {
        CompanionState state = CompanionState.load(root.toFile());
        Persona persona = persona();
        state.storyProgress().refresh(persona, state.affinity());
        state.storyProgress().markPresented("observer", "first");
        state.saveMeta();

        String saved = Files.readString(root.resolve("slot.json"));
        assertTrue(saved.contains("storyProgress"));

        CompanionState restored = CompanionState.load(root.toFile());
        assertTrue(restored.storyProgress().isUnlocked("observer", "first"));
        assertTrue(restored.storyProgress().isPresented("observer", "first"));
        assertFalse(restored.storyProgress().pending.get("observer").contains("first"));
    }

    @Test
    void stablePromptDoesNotContainLockedHistoryOrTrueName() {
        Persona persona = persona();
        persona.realName = "秘密的真名";
        persona.realNameFacet = "真名";
        Persona.Facet name = new Persona.Facet();
        name.title = "真名";
        name.requires.put(Affinity.CLOSENESS, 80);
        persona.facets.add(name);

        Affinity affinity = new Affinity();
        StoryProgress progress = new StoryProgress();
        progress.refresh(persona, affinity);

        String stable = PromptBuilder.build(persona, affinity, null);
        String moving = PromptBuilder.situation(persona, affinity, progress,
                null, null, java.util.List.of(), null);

        assertFalse(stable.contains("小时候的秘密"));
        assertFalse(stable.contains("秘密的真名"));
        assertTrue(moving.contains("小时候的秘密"));
        assertTrue(moving.contains("用你自己的口吻"));

        progress.markPresented("observer", "first");
        String memory = PromptBuilder.situation(persona, affinity, progress,
                null, null, java.util.List.of(), null);
        assertTrue(memory.contains("第一次记住的事"));
        assertFalse(PromptBuilder.build(persona, affinity, null).contains("小时候的秘密"));
    }

    @Test
    void malformedPendingCannotCreateAnEligibleStory() {
        Persona persona = persona();
        StoryProgress progress = new StoryProgress();
        progress.pending.put("observer", java.util.Set.of("first"));

        progress.normalize();

        assertFalse(progress.isPending("observer", "first"));
        assertEquals(null, progress.firstPending(persona));
    }

    @Test
    void refreshDoesNotCreateEmptyEntriesWhenNoChapterIsEligible() {
        Persona persona = persona();
        persona.backstory.chapters.get(0).requires.put(Affinity.CLOSENESS, 10);
        StoryProgress progress = new StoryProgress();

        assertFalse(progress.refresh(persona, new Affinity()));
        assertTrue(progress.unlocked.isEmpty());
        assertTrue(progress.pending.isEmpty());
        assertTrue(progress.presented.isEmpty());
    }

    @Test
    void manualReadReceiptIsPersistedSeparatelyAndRequiresAnUnlock(@TempDir Path root) throws Exception {
        CompanionState state = CompanionState.load(root.toFile());
        Persona persona = persona();
        persona.backstory.chapters.get(0).requires.put(Affinity.CLOSENESS, 10);
        assertFalse(state.recordReadChapter("observer", "first"), "locked chapters cannot be marked read");

        state.affinity().set(Affinity.CLOSENESS, 10);
        assertTrue(state.storyProgress().refresh(persona, state.affinity()));
        assertTrue(state.recordReadChapter("observer", "first"));
        assertTrue(state.storyProgress().isUnlocked("observer", "first"));
        assertTrue(state.storyProgress().isPending("observer", "first"), "reading must not queue or deliver a chapter");
        assertFalse(state.storyProgress().isPresented("observer", "first"));
        assertTrue(state.saveMeta());

        CompanionState restored = CompanionState.load(root.toFile());
        assertTrue(restored.storyProgress().isRead("observer", "first"));
        assertTrue(restored.storyProgress().isPending("observer", "first"));
        assertFalse(restored.storyProgress().isPresented("observer", "first"));
    }

    @Test
    void legacyStoryProgressDefaultsToNoManualReceipts(@TempDir Path root) throws Exception {
        Files.writeString(root.resolve("slot.json"), "{\"persona\":\"observer\",\"affinity\":{}} ");
        CompanionState state = CompanionState.load(root.toFile());
        assertFalse(state.storyProgress().isRead("observer", "first"));
    }

    @Test
    void unlockedChapterStaysUnlockedAfterAffinityDrops() {
        Persona persona = persona();
        persona.backstory.chapters.get(0).requires.put(Affinity.CLOSENESS, 20);
        Affinity affinity = new Affinity();
        affinity.set(Affinity.CLOSENESS, 20);
        StoryProgress progress = new StoryProgress();

        assertTrue(progress.refresh(persona, affinity));
        affinity.set(Affinity.CLOSENESS, 0);
        assertFalse(progress.refresh(persona, affinity));
        assertTrue(progress.isUnlocked("observer", "first"), "unlock eligibility is durable after affinity drops");
    }

    private static Persona persona() {
        Persona persona = new Persona();
        persona.id = "observer";
        persona.name = "观测者";
        persona.identity = "我是观测者。";
        persona.backstory = new Persona.Backstory();
        Persona.Chapter chapter = new Persona.Chapter();
        chapter.id = "first";
        chapter.title = "第一次记住的事";
        chapter.text = "小时候的秘密：我第一次认真记住了一件事。";
        chapter.requires = new java.util.LinkedHashMap<>();
        persona.backstory.chapters.add(chapter);
        return persona;
    }
}
