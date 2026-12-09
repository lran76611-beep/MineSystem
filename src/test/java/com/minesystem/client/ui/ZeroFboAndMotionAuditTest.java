package com.minesystem.client.ui;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

class ZeroFboAndMotionAuditTest {
    private static final Path ASSETS = Path.of("src/main/resources/assets/apricityui/apricity");
    private static final Pattern COMMENTS = Pattern.compile("/\\*.*?\\*/", Pattern.DOTALL);
    private static final Pattern OPACITY_DECL = Pattern.compile("opacity\\s*:\\s*([0-9]*\\.?[0-9]+)");
    private static final Pattern KEYFRAMES_BLOCK = Pattern.compile("@keyframes\\s+[A-Za-z0-9_-]+\\s*\\{(?:[^{}]|\\{[^{}]*\\})*\\}");
    private static final Pattern TRANSITION_DECL = Pattern.compile("transition(?:-[a-z-]+)?\\s*:\\s*([^;}{]+)");

    @Test
    void tokensDefineDualThemeZeroFboAndMotionConstants() throws IOException {
        String tokens = Files.readString(ASSETS.resolve("aisys/tokens.css"));
        for (String varName : List.of(
                "--ease-gentle", "--ease-bloom", "--ease-settle", "--ease-breathe",
                "--dur-enter", "--dur-glide", "--dur-close", "--dur-hover",
                "--dur-press", "--dur-progress", "--dur-breathe",
                "--paper-muted", "--paper-locked", "--silver-disabled",
                "--ink-disabled", "--ink-later", "--line-dim",
                "--pulse-rest", "--pulse-peak", "--pulse-sky-rest", "--pulse-sky-peak",
                "--lift-shadow"
        )) {
            assertTrue(tokens.contains(varName + ":"), "tokens.css missing " + varName);
        }
        assertTrue(tokens.contains("html.theme-dark"), "tokens.css missing Night theme block");
        assertTrue(tokens.contains("html.motion-reduced"), "tokens.css missing motion-reduced block");
        assertTrue(tokens.contains("html.motion-off"), "tokens.css missing motion-off block");
        assertTrue(tokens.contains("@keyframes aisys-unfold"));
        assertTrue(tokens.contains("@keyframes aisys-settle"));
        assertTrue(tokens.contains("@keyframes aisys-rise"));
        assertTrue(tokens.contains("@keyframes aisys-breathe"));
    }

    @Test
    void zeroFboAuditPassesAcrossStylesheetsAndScreens() throws IOException {
        List<Path> targets = new ArrayList<>();
        try (var stream = Files.list(ASSETS.resolve("aisys"))) {
            stream.filter(p -> p.toString().endsWith(".css")).forEach(targets::add);
        }
        try (var stream = Files.list(ASSETS.resolve("screens"))) {
            stream.filter(p -> p.toString().endsWith(".html")).forEach(targets::add);
        }
        targets.add(ASSETS.resolve("overlays/summons.html"));

        List<String> violations = new ArrayList<>();
        for (Path file : targets) {
            String raw = Files.readString(file);
            String stripped = COMMENTS.matcher(raw).replaceAll("");
            String name = ASSETS.relativize(file).toString().replace('\\', '/');

            String forOpacityCheck = stripped;
            if ("screens/chat.html".equals(name)) {
                forOpacityCheck = forOpacityCheck.replaceAll("\\.portrait-layer[^{]*\\{[^}]*\\}", "");
            }

            Matcher om = OPACITY_DECL.matcher(forOpacityCheck);
            while (om.find()) {
                double val = Double.parseDouble(om.group(1));
                if (val > 0.0 && val < 1.0) {
                    violations.add(name + ": fractional opacity " + om.group(0));
                }
            }

            Matcher km = KEYFRAMES_BLOCK.matcher(forOpacityCheck);
            while (km.find()) {
                if (km.group().contains("opacity")) {
                    violations.add(name + ": opacity inside @keyframes");
                }
            }

            Matcher tm = TRANSITION_DECL.matcher(stripped);
            while (tm.find()) {
                if (tm.group(1).contains("border-color")) {
                    violations.add(name + ": border-color in transition: " + tm.group(1).trim());
                }
            }
        }
        assertTrue(violations.isEmpty(), "Zero-FBO violations found:\n" + String.join("\n", violations));
    }
}
