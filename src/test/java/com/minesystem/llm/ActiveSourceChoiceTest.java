package com.minesystem.llm;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Which source the agent uses, once a source can be switched off.
 *
 * <p>The rule has to be forgiving in one direction and strict in the other. Strict: a disabled source
 * is skipped, or the switch is only a label. Forgiving: if nothing at all is enabled the preference is
 * kept anyway - a companion with no source cannot say so, it just fails every turn, and the setting
 * that caused it is visible and undoable. The preference is also not overwritten when a source is
 * skipped, so enabling it again restores it.
 *
 * <p>Drives {@link LlmSources#choose}, the same function {@code active()} delegates to. An earlier
 * version of this test subclassed the store and overrode {@code active()} - which re-implemented the
 * rule under test, so it would have passed no matter what the real code did.
 */
class ActiveSourceChoiceTest {

    private static LlmSource source(String id, boolean enabled) {
        LlmSource source = new LlmSource(id, id, "custom", ChatProtocol.OPENAI_CHAT, "http://x/v1");
        source.enabled = enabled;
        return source;
    }

    private static List<LlmSource> list(LlmSource... sources) {
        return new ArrayList<>(List.of(sources));
    }

    @Test
    void thePreferredSourceIsUsedWhenItIsEnabled() {
        LlmSource first = source("s1", true);
        assertEquals("s1", LlmSources.choose(list(first, source("s2", true)), "s1").id);
    }

    @Test
    void aDisabledPreferredSourceIsSkipped() {
        assertEquals("s2",
                LlmSources.choose(list(source("s1", false), source("s2", true)), "s1").id,
                "a disabled source must not be used while another is usable");
    }

    @Test
    void enablingThePreferredSourceAgainRestoresIt() {
        // The bump must not be sticky: a player who turns their main source off for an afternoon and
        // back on expects to be on it again. This is why choose() never rewrites the preference.
        LlmSource first = source("s1", true);
        LlmSource second = source("s2", true);
        List<LlmSource> sources = list(first, second);

        assertEquals("s1", LlmSources.choose(sources, "s1").id);
        first.enabled = false;
        assertEquals("s2", LlmSources.choose(sources, "s1").id, "skipped while off");
        first.enabled = true;
        assertEquals("s1", LlmSources.choose(sources, "s1").id, "preferred again once back on");
    }

    @Test
    void withNothingEnabledThePreferenceIsKeptRatherThanNothingSelected() {
        // Not a licence to use a disabled source silently: the point is that the agent keeps a
        // destination and fails with a readable error, instead of having no destination at all.
        LlmSource only = source("s1", false);
        assertNotNull(LlmSources.choose(list(only), "s1"));
        assertEquals("s1", LlmSources.choose(list(only), "s1").id);
    }

    @Test
    void anUnknownPreferenceFallsBackToTheFirstEnabled() {
        // A source deleted from the file, or an id from a hand-edited file that no longer exists.
        assertEquals("s2",
                LlmSources.choose(list(source("s1", false), source("s2", true)), "gone").id);
    }

    @Test
    void anEmptyListHasNoChoice() {
        assertNull(LlmSources.choose(list(), "s1"));
        assertNull(LlmSources.choose(null, "s1"));
    }

    @Test
    void aBlankPreferencePicksTheFirstEnabled() {
        // First launch: no id has been saved yet.
        assertEquals("s1", LlmSources.choose(list(source("s1", true), source("s2", true)), "").id);
        assertEquals("s2",
                LlmSources.choose(list(source("s1", false), source("s2", true)), "").id,
                "and it must still respect the switch");
    }

    @Test
    void theEnabledListIsOnlyTheUsableSources() {
        // Drives the same function LlmSources.enabled() delegates to, rather than repeating its loop
        // here - a copy of the rule would pass even if the real one were wrong.
        List<LlmSource> usable = LlmSources.enabledOf(
                list(source("s1", true), source("s2", false), source("s3", true)));

        assertEquals(2, usable.size());
        assertTrue(usable.stream().anyMatch(s -> "s1".equals(s.id)));
        assertTrue(usable.stream().anyMatch(s -> "s3".equals(s.id)));
        assertTrue(usable.stream().noneMatch(s -> "s2".equals(s.id)));
        assertEquals(0, LlmSources.enabledOf(list()).size());
        assertEquals(0, LlmSources.enabledOf(null).size());
    }
}