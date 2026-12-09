package com.minesystem.persona;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Persona reveal gating.
 *
 * <p>These are the rules that decide what the player is allowed to know, so a bug
 * here is not cosmetic: a real name that leaks before its chapter skips the whole
 * arc it was written for, and a chapter that unlocks early tells the player things
 * about the character that have not been earned.
 */
class PersonaRevealTest {

    private static Persona observerWithName() {
        Persona persona = new Persona();
        persona.codename = "观测者";
        persona.name = "观测者";
        persona.realName = "星見 澪";
        persona.realNameFacet = "真名";

        Persona.Facet named = new Persona.Facet();
        named.title = "真名";
        named.line = "她把名字给你了。";
        named.requires.put("closeness", 80);
        named.requires.put("trust", 80);
        persona.facets.add(named);
        return persona;
    }

    @Test
    void realNameIsNotAddressableBeforeItsFacetUnlocks() {
        Persona persona = observerWithName();

        var cold = persona.knownNames(Map.of("closeness", 0, "trust", 0));
        assertTrue(cold.contains("观测者"), "the codename always works");
        assertFalse(cold.contains("星見 澪"),
                "a name that has not been given must not be usable as an address");

        // One dimension short is still not unlocked: every requirement must be met.
        var nearly = persona.knownNames(Map.of("closeness", 90, "trust", 10));
        assertFalse(nearly.contains("星見 澪"));
    }

    @Test
    void realNameBecomesAddressableOnceUnlocked() {
        Persona persona = observerWithName();
        var close = persona.knownNames(Map.of("closeness", 85, "trust", 90));
        assertTrue(close.contains("观测者"));
        assertTrue(close.contains("星見 澪"));
    }

    @Test
    void aRealNameWithNoGuardingFacetIsNeverReachable() {
        // Guards against a persona that declares a real name but forgets the facet:
        // the safer failure is that it stays secret, not that it is always known.
        Persona persona = new Persona();
        persona.codename = "观测者";
        persona.realName = "星見 澪";
        persona.realNameFacet = "真名";
        assertFalse(persona.realNameUnlocked(Map.of("closeness", 100, "trust", 100)));
        assertFalse(persona.knownNames(Map.of("closeness", 100, "trust", 100)).contains("星見 澪"));
    }

    @Test
    void chaptersUnlockProgressivelyAndAnUnrequiredChapterIsAlwaysOpen() {
        Persona.Backstory backstory = new Persona.Backstory();

        Persona.Chapter early = chapter("纸的味道", Map.of());
        Persona.Chapter mid = chapter("不在册上的人", Map.of("familiarity", 30));
        Persona.Chapter late = chapter("编号", Map.of("closeness", 80, "trust", 80));
        backstory.chapters.add(early);
        backstory.chapters.add(mid);
        backstory.chapters.add(late);

        assertEquals(1, backstory.unlocked(Map.of()).size(),
                "only the unrequired chapter is open at the start");
        assertEquals(2, backstory.unlocked(Map.of("familiarity", 30)).size());
        assertEquals(3, backstory.unlocked(Map.of("familiarity", 30, "closeness", 80, "trust", 80)).size());
    }

    private static Persona.Chapter chapter(String title, Map<String, Integer> requires) {
        Persona.Chapter chapter = new Persona.Chapter();
        chapter.title = title;
        chapter.text = title + " 的正文";
        chapter.requires.putAll(requires);
        return chapter;
    }
}
