package com.minesystem.item;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertFalse;

/**
 * The terminal could be crafted and was shown inside recipes, but JEI's search never found it: JEI builds its
 * item list from the creative tabs, and the terminal belonged to none. Some mod-bus subscriber must add
 * {@code SYSTEM_LINK} to a creative tab.
 */
class TerminalCreativeTabTest
{
    @Test
    void terminalIsAddedToACreativeTab() throws IOException
    {
        List<String> adders = new ArrayList<>();
        try (Stream<Path> files = Files.walk(Path.of("src/main/java"))) {
            for (Path f : (Iterable<Path>) files.filter(p -> p.toString().endsWith(".java"))::iterator) {
                String text = Files.readString(f).replaceAll("(?s)/\\*.*?\\*/", "").replaceAll("//[^\\n]*", "");
                if (text.contains("BuildCreativeModeTabContentsEvent")
                        && text.contains("Bus.MOD")
                        && text.contains("CreativeModeTabs.TOOLS_AND_UTILITIES")
                        && text.matches("(?s).*\\.accept\\(\\s*AisysMod\\.SYSTEM_LINK.*")) {
                    adders.add(f.getFileName().toString());
                }
            }
        }
        assertFalse(adders.isEmpty(),
                "no mod-bus BuildCreativeModeTabContentsEvent subscriber adds AisysMod.SYSTEM_LINK to TOOLS_AND_UTILITIES;"
                        + " without a creative tab JEI's item list and search never show the terminal");
    }
}
