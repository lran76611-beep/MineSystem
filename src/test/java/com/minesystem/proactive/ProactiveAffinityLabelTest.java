package com.minesystem.proactive;

import com.minesystem.affinity.Affinity;
import com.minesystem.persona.Persona;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ProactiveAffinityLabelTest {
    @Test void qualitativeGatePromptUsesCommonWordsAndNeverNumericThresholds() {
        Persona persona = new Persona();
        Persona.Proactive.Gate gate = new Persona.Proactive.Gate();
        gate.dimension = Affinity.REGARD;
        gate.minTier = Affinity.HIGH;
        persona.proactive.affinityGates.add(gate);
        String qualitative = ProactiveController.failedAffinityGate(persona, new Affinity());
        assertEquals("认可还不到「较高」", qualitative);

        gate.minTier = null;
        gate.minValue = 55;
        assertEquals("认可尚未达到要求", ProactiveController.failedAffinityGate(persona, new Affinity()));
    }
}
