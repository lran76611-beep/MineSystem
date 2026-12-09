package com.minesystem.persona;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PersonaValidatorTest {

    private static final Gson GSON = new Gson();
    @Test
    void bundledObserverDescriptorValidatesCleanly() throws Exception {
        JsonObject jar = read(Files.readString(
                Path.of("src", "main", "resources", "assets", "minesystem",
                        "personas", "observer", "persona.json"), StandardCharsets.UTF_8));
        assertTrue(PersonaValidator.validate(jar, "jar observer").isValid());
        assertTrue(PersonaValidator.validate(jar, "jar observer").diagnostics().isEmpty());
    }

    @Test
    void legacyDocumentWarnsAboutSchemaButRemainsLoadable() {
        JsonObject legacy = read("{\"id\":\"legacy\",\"name\":\"旧\"}");
        PersonaValidator.Result result = PersonaValidator.validate(legacy, "legacy.json");

        assertTrue(result.isValid());
        assertTrue(result.diagnostics().stream().anyMatch(d ->
                d.severity() == PersonaValidator.Severity.WARNING
                        && d.message().contains("schemaVersion")));
    }

    @Test
    void numericAffinityGatesAcceptInclusiveBoundariesAndPreserveLegacyTiers() {
        assertTrue(validateGate("\"minValue\": 0").isValid());
        assertTrue(validateGate("\"minValue\": 0").isValid());
        assertTrue(validateGate("\"minValue\": 0.0").isValid(),
                "a JSON number with no fractional value is still integral");
        assertTrue(validateGate("\"minValue\": 100").isValid());
        assertTrue(validateGate("\"minValue\": 0, \"minTier\": \"not-a-tier\"").isValid(),
                "a valid numeric threshold takes precedence over the legacy field");
        assertTrue(validateGate("\"minTier\": \"high\"").isValid(),
                "custom personas without minValue retain tier validation");
    }

    @Test
    void numericAffinityGateRejectsWrongTypesFractionsAndOutOfRangeValues() {
        for (String field : List.of(
                "\"minValue\": null", "\"minValue\": \"0\"", "\"minValue\": true",
                "\"minValue\": {}", "\"minValue\": 1.5", "\"minValue\": -1",
                "\"minValue\": 101", "\"minValue\": 1e999",
                "\"minValue\": 1.0000000000000000000000000000000001")) {
            PersonaValidator.Result result = validateGate(field);
            assertTrue(result.hasErrors(), field);
            assertTrue(result.diagnostics().stream().anyMatch(d -> d.message().contains(".minValue")), field);
        }
    }

    private static PersonaValidator.Result validateGate(String threshold) {
        JsonObject document = read("{\"id\":\"gate-test\",\"proactive\":{\"affinityGates\":[{"
                + "\"dimension\":\"closeness\"," + threshold + "}]}}");
        return PersonaValidator.validate(document, "gate-test.json");
    }

    @Test
    void validatorReportsReferencesGatesDuplicatesAndTraversal() {
        JsonObject bad = read("""
                {
                  "schemaVersion": 1,
                  "id": "bad",
                  "expressions": {"idle": "../idle"},
                  "expressionHints": {"missing": "hint"},
                  "loopingExpressions": ["missing"],
                  "facets": [
                    {"title": "same", "requires": {"unknown": 1}},
                    {"title": "same"}
                  ],
                  "backstory": {"chapters": [
                    {"id": "chapter", "requires": {"unknown": 1}},
                    {"id": "chapter"}
                  ]},
                  "proactive": {"enabled": true, "prompt": "speak", "affinityGates": [
                    {"dimension": "unknown", "minTier": "bad"}
                  ]},
                  "portraitDir": "portraits/../../outside"
                }
                """);

        PersonaValidator.Result result = PersonaValidator.validate(bad, "bad.json");
        assertTrue(result.hasErrors());
        List<String> messages = result.diagnostics().stream()
                .map(PersonaValidator.Diagnostic::message).collect(Collectors.toList());
        assertTrue(messages.stream().anyMatch(message -> message.contains("loopingExpressions")));
        assertTrue(messages.stream().anyMatch(message -> message.contains("duplicate facet")));
        assertTrue(messages.stream().anyMatch(message -> message.contains("duplicate chapter")));
        assertTrue(messages.stream().anyMatch(message -> message.contains("proactive.affinityGates")));
        assertTrue(messages.stream().anyMatch(message -> message.contains("traversal")));
    }

    @Test
    void explicitRealNameMustBindToAFacet() {
        JsonObject bad = read("""
                {"schemaVersion": 1, "id": "bad-name", "realName": "秘密",
                 "realNameFacet": "不存在", "facets": [{"title": "别的"}]}
                """);
        PersonaValidator.Result result = PersonaValidator.validate(bad, "bad-name.json");
        assertTrue(result.hasErrors());
        assertTrue(result.diagnostics().stream().anyMatch(d -> d.message().contains("realNameFacet")));
    }

    @Test
    void flatMissingIdUsesFilenameStemAndFolderWinsDuplicate(@TempDir Path root) throws Exception {
        Path folder = root.resolve("shared");
        Files.createDirectories(folder);
        Files.writeString(folder.resolve("persona.json"), "{\"schemaVersion\":1,\"id\":\"shared\",\"name\":\"folder\"}");
        Files.writeString(root.resolve("shared.json"), "{\"schemaVersion\":1,\"name\":\"flat\"}");
        Files.writeString(root.resolve("flat-name.json"), "{\"schemaVersion\":1,\"name\":\"flat\"}");

        List<Persona> personas = PersonaRegistry.readExternal(root.toFile());
        assertEquals(2, personas.size());
        Persona shared = personas.stream().filter(p -> "shared".equals(p.id)).findFirst().orElse(null);
        Persona stem = personas.stream().filter(p -> "flat-name".equals(p.id)).findFirst().orElse(null);
        assertNotNull(shared);
        assertNotNull(stem);
        assertEquals("folder", shared.name);
        assertEquals("flat", stem.name);
    }

    @Test
    void normalizeProtectsPromptBuilderFieldsFromExplicitNulls() {
        Persona persona = GSON.fromJson("{\"id\":\"legacy\",\"identity\":null,\"values\":null,"
                + "\"speechExamples\":null,\"bottomLine\":null,\"expressions\":null,"
                + "\"expressionHints\":null,\"facets\":null,\"backstory\":null,"
                + "\"proactive\":null}", Persona.class);
        PersonaValidator.normalize(persona);

        assertNotNull(persona.identity);
        assertNotNull(persona.values);
        assertNotNull(persona.speechExamples);
        assertNotNull(persona.bottomLine);
        assertNotNull(persona.expressions);
        assertNotNull(persona.expressionHints);
        assertNotNull(persona.facets);
        assertNotNull(persona.backstory);
        assertNotNull(persona.proactive);
        assertFalse(persona.proactive.usable());
    }

    private static JsonObject read(String json) {
        return JsonParser.parseString(json).getAsJsonObject();
    }
}
