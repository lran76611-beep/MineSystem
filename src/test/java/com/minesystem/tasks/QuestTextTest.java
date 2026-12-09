package com.minesystem.tasks;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * Tool results are read by a language model, so the shape matters as much as the
 * content. These pin that a quest comes back as lines rather than JSON: raw JSON costs
 * tokens on punctuation and snake_case keys the model does not need, and these tools
 * used to return exactly that.
 */
class QuestTextTest {

    private static Quest sample() {
        Quest quest = new Quest("q1", "先去砍树", "弄点木头", "ai", "两块面包");
        quest.steps.add(new Step("s1", Step.COLLECT, "minecraft:oak_log", 4, ""));
        quest.steps.add(new Step("s2", Step.CUSTOM, "", 1, "把木头做成木板"));
        return quest;
    }

    @Test
    void questRendersAsLinesNotJson() {
        String text = sample().toText(null);

        assertFalse(text.contains("{"), "no object braces: " + text);
        assertFalse(text.contains("}"), "no object braces: " + text);
        assertFalse(text.contains("\""), "no quoted keys: " + text);
        assertFalse(text.contains("step_count"), "no snake_case keys: " + text);
        assertFalse(text.contains("createdAt"), "no internal fields: " + text);
    }

    @Test
    void questTextCarriesWhatTheModelNeedsNext() {
        String text = sample().toText(step -> 4);

        assertTrue(text.contains("先去砍树"), text);
        assertTrue(text.contains("id=q1"), text);
        assertTrue(text.contains("s1"), "step id is needed for complete_step: " + text);
        assertTrue(text.contains("已有 4/4"), text);
        assertTrue(text.contains("两块面包"), text);
    }

    @Test
    void doneStepsAreMarkedNotCounted() {
        Quest quest = sample();
        quest.steps.get(0).status = Step.DONE;
        String text = quest.toText(step -> 99);

        assertTrue(text.contains("1/2"), text);
        assertTrue(text.contains("✓"), text);
        assertFalse(text.contains("已有 99"), "a finished step needs no progress: " + text);
    }

    @Test
    void unresolvableProgressIsOmittedRatherThanShownAsNegative() {
        String text = sample().toText(step -> -1);
        assertFalse(text.contains("已有"), text);
    }
}
