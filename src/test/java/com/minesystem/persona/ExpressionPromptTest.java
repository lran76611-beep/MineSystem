package com.minesystem.persona;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.minesystem.agent.PromptBuilder;
import com.minesystem.affinity.Affinity;
import com.minesystem.affinity.AffinityLog;
import com.minesystem.goals.GoalProgress;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * The prompt must say how she picks an expression.
 *
 * <p>Since the speak tool, the choice is speak's {@code expression} field rather than a tag at the
 * start of free text; the field cannot be forgotten the way the tag was, but it still needs the
 * names and what each one means.
 *
 * <p>This is the one link that was missing from the expression pipeline: the tag parser
 * and the clip player were both wired, the clips were on disk, and the model was never
 * told the format — so it never emitted a tag, and nothing ever asked for an expression.
 * The only animation visible was the debug auto-play loop. These tests exist because that
 * failure is silent: everything downstream works, so the feature looks implemented.
 */
class ExpressionPromptTest {

    private static Persona persona(Map<String, String> expressions, Map<String, String> hints) {
        Persona p = new Persona();
        p.id = "t";
        p.name = "测试";
        p.identity = "测试人格。";
        p.expressions = expressions;
        p.expressionHints = hints;
        return p;
    }

    private static String prompt(Persona p) {
        return PromptBuilder.build(p, new Affinity(), null);
    }

    private static Persona observerLike() {
        Map<String, String> expressions = new LinkedHashMap<>();
        expressions.put("idle", "idle");
        expressions.put("smile", "smile");
        expressions.put("downcast", "downcast");
        expressions.put("dejected", "dejected");
        Map<String, String> hints = new LinkedHashMap<>();
        hints.put("idle", "默认。平静，不是冷淡。");
        hints.put("smile", "认同、被逗到。");
        hints.put("downcast", "思绪沉下去。");
        hints.put("dejected", "失望。");
        return persona(expressions, hints);
    }

    @Test
    void thePromptPointsTheChoiceAtSpeak() {
        String p = prompt(observerLike());
        assertTrue(p.contains("# 表情"), "the section must be present: " + p);
        assertTrue(p.contains("speak 的 expression"), "the choice is speak's field: " + p);
        assertFalse(p.contains("[e:"), "no tag format is taught any more, or it ends up in what she says: " + p);
    }

    @Test
    void everyConfiguredExpressionIsOfferedWithItsHint() {
        String p = prompt(observerLike());
        for (String name : List.of("idle", "smile", "downcast", "dejected")) {
            assertTrue(p.contains(name), "expression '" + name + "' missing from prompt: " + p);
        }
        // The hint is what makes a name mean something; without it the model picks at random.
        assertTrue(p.contains("思绪沉下去"), "a hint must reach the prompt: " + p);
        assertTrue(p.contains("失望"), p);
    }

    @Test
    void speakingIsExplainedNearTheVoice() {
        String p = prompt(observerLike());
        assertTrue(p.contains("# 怎么开口"), p);
        assertTrue(p.contains("最多 " + com.minesystem.agent.SpeakTool.limit() + " 次"), "the limit is stated: " + p);
    }

    @Test
    void aPersonaWithoutExpressionsGetsNoSection() {
        // Nothing to choose from, so nothing to say — an empty protocol would only confuse.
        String p = prompt(persona(new LinkedHashMap<>(), new LinkedHashMap<>()));
        assertFalse(p.contains("# 表情"), p);
        assertFalse(p.contains("[e:"), p);
    }

    @Test
    void hintsAreOptionalAndTheirAbsenceIsHandled() {
        Map<String, String> expressions = new LinkedHashMap<>();
        expressions.put("neutral", "neutral");
        String p = prompt(persona(expressions, null));
        assertTrue(p.contains("neutral"), p);
        // With no hints the model is told what to fall back on rather than to guess.
        assertTrue(p.contains("平时的表情"), "without hints it must say what to pick: " + p);
    }
}
