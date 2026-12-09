package com.minesystem.persona;

import com.minesystem.affinity.Affinity;
import com.minesystem.agent.PromptBuilder;
import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BackstoryIntroTest {
    private static final Gson GSON = new Gson();

    @Test
    void introIsOptionalAndNullNormalizesToEmpty() {
        assertEquals("", new Persona.Backstory().intro, "a new backstory has no player intro");
        JsonObject absent = JsonParser.parseString("{\"id\":\"legacy\",\"backstory\":{\"summary\":\"model\"}}")
                .getAsJsonObject();
        JsonObject explicitNull = JsonParser.parseString(
                "{\"id\":\"legacy\",\"backstory\":{\"intro\":null,\"summary\":\"model\"}}")
                .getAsJsonObject();
        assertTrue(PersonaValidator.validate(absent, "legacy.json").isValid());
        assertTrue(PersonaValidator.validate(explicitNull, "legacy.json").isValid());

        Persona parsed = GSON.fromJson(explicitNull, Persona.class);
        PersonaValidator.normalize(parsed);
        assertEquals("", parsed.backstory.intro);
    }

    @Test
    void introRejectsEveryNonStringJsonType() {
        for (String value : List.of("17", "true", "{}", "[]")) {
            JsonObject raw = JsonParser.parseString("{\"id\":\"invalid\",\"backstory\":{\"intro\":"
                    + value + "}}").getAsJsonObject();
            var result = PersonaValidator.validate(raw, "invalid.json");
            assertTrue(result.hasErrors(), "intro value should be rejected: " + value);
            assertTrue(result.diagnostics().stream().anyMatch(diagnostic ->
                    diagnostic.message().equals("backstory.intro must be a string")), value);
        }
    }

    @Test
    void modelPromptAndTurnSituationNeverIncludeThePlayerIntro() {
        Persona persona = new Persona();
        persona.id = "intro-test";
        persona.backstory.intro = "PLAYER_INTRO_SENTINEL";
        persona.backstory.summary = "MODEL_SUMMARY_SENTINEL";
        persona.backstory.guard = "MODEL_GUARD_SENTINEL";

        String stable = PromptBuilder.build(persona, new Affinity(), null);
        String situation = PromptBuilder.situation(persona, new Affinity(), new StoryProgress(),
                null, null, List.of(), null);

        assertTrue(stable.contains("MODEL_SUMMARY_SENTINEL"));
        assertTrue(stable.contains("MODEL_GUARD_SENTINEL"));
        assertFalse(stable.contains("PLAYER_INTRO_SENTINEL"));
        assertFalse(situation.contains("PLAYER_INTRO_SENTINEL"));
    }

    @Test
    void outboundPersonaJsonOmitsBackstoryWhileInternalCopyPreservesIntro() {
        Persona persona = new Persona();
        persona.backstory.intro = "PLAYER_INTRO_SENTINEL";
        persona.backstory.summary = "MODEL_SUMMARY_SENTINEL";

        JsonObject outbound = JsonParser.parseString(persona.toJson()).getAsJsonObject();
        assertFalse(outbound.has("backstory"), "outbound persona JSON never serializes the backstory");
        assertFalse(persona.toJson().contains("PLAYER_INTRO_SENTINEL"));
        assertEquals("PLAYER_INTRO_SENTINEL", persona.copy().backstory.intro,
                "the internal defensive copy retains the optional player intro");
    }
}
