package com.minesystem.client.ui;

import com.minesystem.persona.Persona;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class PublicPersonaTextTest {
    @Test
    void publicNameNeverFallsBackToAnIdOrPrivateName() {
        Persona persona = new Persona();
        persona.id = "internal-id";
        persona.realName = "Private";
        persona.codename = "Public code";
        persona.name = "Public name";
        assertEquals("Public code", PublicPersonaText.name(persona));
        persona.codename = " ";
        assertEquals("Public name", PublicPersonaText.name(persona));
        persona.name = null;
        assertEquals("", PublicPersonaText.name(persona));
        assertEquals("", PublicPersonaText.name(null));
    }

    @Test
    void redactsBothLiteralSpellingsLongestFirstWithoutChangingTheSource() {
        Persona persona = new Persona();
        persona.realName = "A.$";
        persona.realNameKana = "A.$-Kana";
        String source = "A.$-kANA / a.$ / ordinary [brackets]";
        assertEquals("[private name] / [private name] / ordinary [brackets]",
                PublicPersonaText.redact(source, persona));
        assertEquals("A.$-kANA / a.$ / ordinary [brackets]", source);
        assertEquals("A.$-Kana", persona.realNameKana);
        persona.realName = "";
        assertEquals("[private name]", PublicPersonaText.redact("a.$-kana", persona));
        assertEquals("", PublicPersonaText.redact("unowned evidence", null));
    }

    @Test
    void usesTheActualExpressionParserWithoutEatingOrdinaryBracketedText() {
        Persona persona = new Persona();
        persona.realName = "Secret";
        persona.realNameKana = "シークレット";
        assertEquals("Hello [private name] / [private name]",
                PublicPersonaText.example(" [e:smile]  Hello Secret / シークレット", persona));
        assertEquals("  [ordinary] a [e:smile] reference",
                PublicPersonaText.example("  [ordinary] a [e:smile] reference", persona));
        assertEquals("", PublicPersonaText.example(null, persona));
    }

    @Test
    void actualPersonaSpeechExampleIsSanitizedWithoutReplacingItsContent() {
        Persona persona = new Persona();
        persona.realName = "Secret";
        persona.realNameKana = "シークレット";
        String storedExample = "[e:smile] The map is ready, Secret.";
        assertEquals("The map is ready, [private name].", PublicPersonaText.example(storedExample, persona));
        assertEquals("[e:smile] The map is ready, Secret.", storedExample,
                "display projection must not rewrite persona source data");
    }
}
