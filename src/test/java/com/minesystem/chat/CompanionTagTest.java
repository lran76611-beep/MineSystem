package com.minesystem.chat;

import com.minesystem.persona.Persona;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Who the chat bar says is talking.
 *
 * <p>The rule is small and the risk is not: the tag is on every line the mod ever prints, so a
 * wrong one is not a bug in a feature, it is the wrong name on everything. Two ways it can be
 * wrong, and only one of them is visible from the code: the codename can be missed (and the old
 * literal comes back), or the fallback can be a name that means nothing unless a world is loaded.
 * Both are pinned here, the first by reading the source rather than by trusting the sweep.
 */
class CompanionTagTest {

    @Test
    void theTagIsThePersonasCodename() {
        Persona persona = new Persona();
        persona.id = "observer";
        persona.codename = "观测者";

        assertEquals("[观测者] ", CompanionTag.tagFor(persona));
    }

    @Test
    void withoutACodenameItFallsBackToTheModsOwnTag() {
        // No persona and a blank codename are the same case: nothing has said which character is
        // present. A tag invented here would put a character's name on a config report.
        assertEquals(ModTag.prefix(), CompanionTag.tagFor(null));

        Persona nameless = new Persona();
        nameless.codename = "";
        assertEquals(ModTag.prefix(), CompanionTag.tagFor(nameless));

        Persona blank = new Persona();
        blank.codename = "   ";
        assertEquals(ModTag.prefix(), CompanionTag.tagFor(blank));
    }

    @Test
    void theModsTagIsNotTheOldLiteral() {
        // Recorded as an assertion because the literal is what this replaced, and because
        // "[aisys]" and "[AI]" look alike enough at a glance to be confused for each other.
        assertEquals("[MineSystem] ", ModTag.prefix());
        assertEquals("MineSystem", ModTag.NAME);
    }

    @Test
    void noPlayerVisibleStringStillSaysAi() throws IOException {
        // The sweep that replaced forty-two of these was mechanical and could have missed one; a
        // leftover is invisible because a single line saying [AI] among lines that do not looks
        // like a different mod talking. Comments are exempt: the class that explains the change
        // has to be able to name what it replaced.
        List<String> offenders = new ArrayList<>();
        Path root = Path.of("src/main/java");
        try (Stream<Path> files = Files.walk(root)) {
            for (Path file : files.filter(p -> p.toString().endsWith(".java")).toList()) {
                String source = Files.readString(file, StandardCharsets.UTF_8);
                for (String line : source.split("\n")) {
                    String code = line.split("//")[0].trim();
                    if (code.isEmpty() || code.startsWith("*") || code.startsWith("/*")) continue;
                    if (code.contains("\"[AI")) offenders.add(file + ": " + code);
                }
            }
        }
        assertTrue(offenders.isEmpty(), "a chat line still names the implementation: " + offenders);
    }

    @Test
    void theLanguageFilesCarryNoPrefixOfTheirOwn() throws IOException {
        // The tag is computed, so a prefix in a translation file would be printed twice or would
        // disagree with the codename - and a translated prefix is the one place it could not be
        // fixed by looking at the code.
        List<String> offenders = new ArrayList<>();
        for (String language : new String[]{"zh_cn.json", "en_us.json"}) {
            Path file = Path.of("src/main/resources/assets/minesystem/lang", language);
            String text = Files.readString(file, StandardCharsets.UTF_8);
            if (text.contains("[AI")) offenders.add(file.toString());
        }
        assertTrue(offenders.isEmpty(), "a translation still carries the old prefix: " + offenders);
    }

    @Test
    void theServerHalfNeverNamesTheCompanionTag() throws IOException {
        // CompanionTag reads PersonaRegistry, which is client-only, so a dedicated server touching
        // it is a class that is not there. The server says its own name - see ModTag - which is why
        // this cannot be caught by the compiler: both classes exist in the tree.
        List<String> offenders = new ArrayList<>();
        Path root = Path.of("src/main/java/com/minesystem/server");
        try (Stream<Path> files = Files.walk(root)) {
            for (Path file : files.filter(p -> p.toString().endsWith(".java")).toList()) {
                String source = Files.readString(file, StandardCharsets.UTF_8);
                for (String line : source.split("\n")) {
                    String code = line.split("//")[0].trim();
                    if (code.isEmpty() || code.startsWith("*") || code.startsWith("/*")) continue;
                    if (code.contains("CompanionTag")) offenders.add(file + ": " + code);
                }
            }
        }
        assertTrue(offenders.isEmpty(), "the server half must use ModTag: " + offenders);
    }
}
