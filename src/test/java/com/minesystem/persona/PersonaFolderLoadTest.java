package com.minesystem.persona;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Folder-based persona loading.
 *
 * <p>The layout is the contract other people author against, so it is pinned here
 * rather than only exercised in game: a persona folder that silently fails to load
 * looks like a character that simply has no personality, which is a confusing way to
 * discover a one-character mistake.
 */
class PersonaFolderLoadTest {

    @Test
    void loadsPersonaFromItsFolder(@TempDir Path root) throws Exception {
        Path folder = root.resolve("observer");
        Files.createDirectories(folder);
        Files.writeString(folder.resolve("persona.json"), """
                {
                  "codename": "观测者",
                  "realName": "星見 澪",
                  "expressionHints": { "smile": "认同" },
                  "expressions": { "smile": "smile" },
                  "backstory": { "summary": "来历不明", "chapters": [] }
                }
                """, StandardCharsets.UTF_8);

        Persona persona = PersonaRegistry.readFolder(folder.toFile());
        assertNotNull(persona);
        // The id falls back to the folder name, so a descriptor need not repeat it.
        assertEquals("observer", persona.id);
        assertEquals("星見 澪", persona.realName);
        assertEquals("smile", persona.expressions.get("smile"));
        assertEquals("认同", persona.expressionHints.get("smile"));
        assertEquals("来历不明", persona.backstory.summary);
        // The home directory is recorded so the art can be found beside the text.
        assertEquals(folder.toFile().getAbsolutePath(), persona.homeDir);
    }

    @Test
    void aFolderWithoutADescriptorIsSkipped(@TempDir Path root) throws Exception {
        Path folder = root.resolve("empty");
        Files.createDirectories(folder);
        assertNull(PersonaRegistry.readFolder(folder.toFile()),
                "a folder with no persona.json is not a persona");
    }

    @Test
    void aMalformedDescriptorIsSkippedRatherThanThrowing(@TempDir Path root) throws Exception {
        // One bad persona must not take out the whole catalogue.
        Path folder = root.resolve("broken");
        Files.createDirectories(folder);
        Files.writeString(folder.resolve("persona.json"), "{ this is not json",
                StandardCharsets.UTF_8);
        assertNull(PersonaRegistry.readFolder(folder.toFile()));
    }

    @Test
    void aDescriptorWithoutAnIdTakesTheFolderName(@TempDir Path root) throws Exception {
        Path folder = root.resolve("my-character");
        Files.createDirectories(folder);
        Files.writeString(folder.resolve("persona.json"), "{ \"codename\": \"甲\" }",
                StandardCharsets.UTF_8);
        Persona persona = PersonaRegistry.readFolder(folder.toFile());
        assertNotNull(persona);
        assertEquals("my-character", persona.id);
        assertTrue(persona.homeDir.endsWith("my-character"));
    }
}
