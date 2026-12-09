package com.minesystem.persona;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.minesystem.client.ui.ExpressionTagStream;
import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * A persona's speech examples must obey its own expression list.
 *
 * <p>The examples are labelled "imitate this register", and a model imitates a concrete
 * example far more readily than it follows a rule. So an example carrying an expression the
 * persona does not define does not merely look wrong — it teaches the wrong tag. That is
 * exactly what happened: the observer's examples used {@code [e:neutral]} twice, a name absent
 * from its own expression map, and the model dutifully emitted {@code neutral} in eight
 * consecutive replies where nothing could play.
 *
 * <p>Checked across every persona on disk, so adding one cannot reintroduce it.
 */
class PersonaExamplesTest {

    private static final Path PERSONAS = Path.of("src", "main", "resources", "assets", "minesystem", "personas");

    private static List<Path> personaFiles() throws Exception {
        if (!Files.isDirectory(PERSONAS)) return List.of();
        List<Path> files = new ArrayList<>();
        try (Stream<Path> stream = Files.walk(PERSONAS)) {
            stream.filter(path -> path.getFileName().toString().equals("persona.json"))
                    .forEach(files::add);
        }
        return files;
    }

    private static Persona load(Path file) throws Exception {
        JsonObject raw = JsonParser.parseString(
                Files.readString(file, StandardCharsets.UTF_8)).getAsJsonObject();
        return new Gson().fromJson(raw, Persona.class);
    }

    @Test
    void everyExampleTagIsAnExpressionThePersonaDefines() throws Exception {
        for (Path file : personaFiles()) {
            Persona persona = load(file);
            if (persona.expressions == null || persona.expressions.isEmpty()) continue;
            if (persona.speechExamples == null) continue;

            for (String example : persona.speechExamples) {
                String tag = ExpressionTagStream.expressionOf(example);
                if (tag == null) continue;   // an example without a tag is fine
                assertTrue(persona.expressions.containsKey(tag),
                        file.getParent().getFileName() + ": example uses [e:" + tag
                                + "], which is not in its expressions " + persona.expressions.keySet()
                                + " — the model will imitate this tag and nothing can play it");
            }
        }
    }

    @Test
    void theObserverExamplesUseOnlyRealExpressions() throws Exception {
        // The specific regression, pinned so a revert is caught.
        Path file = PERSONAS.resolve("observer").resolve("persona.json");
        if (!Files.exists(file)) return;   // external assets, absent on a clean checkout

        Persona persona = load(file);
        for (String example : persona.speechExamples) {
            assertFalse(example.contains("[e:neutral]"),
                    "neutral is not one of this persona's expressions: " + example);
        }
    }

    @Test
    void identityAndSpeechStyleArePresent() throws Exception {
        // A persona with no register to imitate is the root of a bland reply; the fields the
        // tone depends on should not be empty by accident.
        for (Path file : personaFiles()) {
            Persona persona = load(file);
            String who = file.getParent().getFileName().toString();
            assertFalse(persona.identity == null || persona.identity.isBlank(),
                    who + " has no identity");
            assertFalse(persona.speechStyle == null || persona.speechStyle.isBlank(),
                    who + " has no speech style; the model is left to invent a tone");
        }
    }
}
