package com.minesystem.persona;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The terminal's call lines (docs/HANDOFF_FIRST_LINK.md): the field, and the built-ins' lines for old copies. */
class PersonaSummonsTest {

    @Test
    void builtInsShipCallLines() {
        for (String id : new String[]{"demon", "observer"}) {
            String[] lines = PersonaRegistry.builtInSummons(id);
            assertTrue(lines.length >= 3, id + " ships call lines");
            for (String line : lines) assertTrue(line.codePointCount(0, line.length()) <= 30, "short: " + line);
        }
        assertEquals(0, PersonaRegistry.builtInSummons("someone_else").length);
        assertEquals(0, PersonaRegistry.builtInSummons(null).length);
    }

    @Test
    void aSeededCopyWithoutTheFieldGetsTheBuiltInLines(@TempDir Path root) throws Exception {
        Path folder = root.resolve("observer");
        Files.createDirectories(folder);
        Files.writeString(folder.resolve("persona.json"), "{ \"id\": \"observer\", \"codename\": \"观测者\" }",
                StandardCharsets.UTF_8);
        Persona persona = PersonaRegistry.readFolder(folder.toFile());
        assertNotNull(persona);
        assertEquals(PersonaRegistry.builtInSummons("observer").length, persona.summons.length);
    }

    @Test
    void anAuthorsEmptyListAndOwnLinesStand(@TempDir Path root) throws Exception {
        Path silent = root.resolve("observer");
        Files.createDirectories(silent);
        Files.writeString(silent.resolve("persona.json"), "{ \"id\": \"observer\", \"summons\": [] }", StandardCharsets.UTF_8);
        assertEquals(0, PersonaRegistry.readFolder(silent.toFile()).summons.length);

        Path custom = root.resolve("guest");
        Files.createDirectories(custom);
        Files.writeString(custom.resolve("persona.json"), "{ \"id\": \"guest\", \"summons\": [\"在吗\"] }", StandardCharsets.UTF_8);
        assertEquals(1, PersonaRegistry.readFolder(custom.toFile()).summons.length);

        Path legacy = root.resolve("guest2");
        Files.createDirectories(legacy);
        Files.writeString(legacy.resolve("persona.json"), "{ \"id\": \"guest2\" }", StandardCharsets.UTF_8);
        assertEquals(0, PersonaRegistry.readFolder(legacy.toFile()).summons.length, "only built-ins inherit lines");
    }
}
