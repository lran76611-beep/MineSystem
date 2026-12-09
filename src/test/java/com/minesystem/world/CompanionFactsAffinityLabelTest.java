package com.minesystem.world;

import com.minesystem.affinity.Affinity;
import com.minesystem.agent.PromptBuilder;
import com.minesystem.persona.Persona;
import com.minesystem.state.CompanionState;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class CompanionFactsAffinityLabelTest {
    @Test void promptAndSituationFactsShareQualitativeLabelsWithoutNumericScores(@TempDir Path root) {
        CompanionState state = CompanionState.load(root.toFile());
        state.affinity().set(Affinity.REGARD, 55);
        state.affinity().set(Affinity.TRUST, 55);
        Persona persona = new Persona();
        persona.name = "测试";
        persona.identity = "测试人格";
        persona.affinityLines.put(Affinity.REGARD, Map.of(Affinity.HIGH, "认可描述"));
        persona.affinityLines.put(Affinity.TRUST, Map.of(Affinity.HIGH, "信任描述"));
        String prompt = PromptBuilder.build(persona, state.effectiveAffinity(), null);
        String facts = CompanionFacts.describe(state);
        assertTrue(prompt.contains("认可（较高）"));
        assertTrue(facts.contains("认可较高"));
        assertTrue(facts.contains("信任较高"));
        for (String rendered : new String[]{prompt, facts}) {
            assertFalse(rendered.contains("55"));
            assertFalse(rendered.contains("敬重"));
            assertFalse(rendered.contains("评价"));
        }
        assertEquals("认可", Affinity.dimensionLabel(Affinity.REGARD));
        assertEquals("较高", Affinity.tierLabel(Affinity.HIGH));
    }
}
