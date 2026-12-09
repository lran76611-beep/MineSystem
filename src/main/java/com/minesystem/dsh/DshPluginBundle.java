package com.minesystem.dsh;

import com.mojang.logging.LogUtils;
import org.slf4j.Logger;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;

/**
 * Extracts the bundled {@code dsh-minesystem} DeepSeek Harness plugin from mod resources into
 * {@code config/minesystem/dsh-plugin/dsh-minesystem/} so players can install it locally in one
 * click with zero GitHub/network dependency.
 *
 * <p>Pure Java (no Minecraft runtime dependency) so headless tests verify extraction directly.
 */
public final class DshPluginBundle {

    private static final Logger LOGGER = LogUtils.getLogger();

    public static final String PLUGIN_VERSION = "0.2.0";
    public static final String RESOURCE_ROOT = "/assets/minesystem/dsh-plugin/dsh-minesystem/";
    public static final String RELATIVE_CONFIG_DIR = "minesystem/dsh-plugin/" + DshBridgeDiscovery.PLUGIN_PACKAGE;
    private static final String VERSION_MARKER = ".bundle-version";

    public static final List<String> BUNDLED_FILES = List.of(
            "package.json",
            "cordis.patch.yml",
            "README.md",
            "SKILL.md",
            "lib/index.js",
            "lib/discovery.js",
            "lib/llm-bridge.js",
            "lib/mc-mcp-client.js",
            "lib/tools.js"
    );

    private static volatile Path extractedDir;
    private static volatile Path overrideDirForTests;

    private DshPluginBundle() {
    }

    public static void setExtractedDirOverrideForTests(Path dir) {
        overrideDirForTests = dir;
        if (dir == null) {
            extractedDir = null;
        }
    }

    /** Returns the extracted local plugin directory if available, or null when not yet extracted. */
    public static Path extractedDir() {
        Path override = overrideDirForTests;
        if (override != null) return override;
        return extractedDir;
    }

    /**
     * Extracts (or refreshes on version mismatch / missing files) the bundled DSH plugin under
     * {@code <configDir>/minesystem/dsh-plugin/dsh-minesystem/}. Returns the plugin directory on
     * success, or null if extraction failed.
     */
    public static synchronized Path extractTo(Path configDir) {
        if (configDir == null) return null;
        Path targetDir = configDir.toAbsolutePath().normalize().resolve(RELATIVE_CONFIG_DIR);
        try {
            if (isUpToDate(targetDir)) {
                extractedDir = targetDir;
                return targetDir;
            }
            Files.createDirectories(targetDir);
            for (String rel : BUNDLED_FILES) {
                String resourcePath = RESOURCE_ROOT + rel;
                try (InputStream in = DshPluginBundle.class.getResourceAsStream(resourcePath)) {
                    if (in == null) {
                        LOGGER.warn("[minesystem] missing bundled DSH plugin resource: {}", resourcePath);
                        return null;
                    }
                    Path dest = targetDir.resolve(rel);
                    Path parent = dest.getParent();
                    if (parent != null) Files.createDirectories(parent);
                    Files.copy(in, dest, StandardCopyOption.REPLACE_EXISTING);
                }
            }
            Files.writeString(targetDir.resolve(VERSION_MARKER), PLUGIN_VERSION + "\n", StandardCharsets.UTF_8);
            extractedDir = targetDir;
            LOGGER.info("[minesystem] extracted bundled DSH plugin v{} to {}", PLUGIN_VERSION, targetDir);
            return targetDir;
        } catch (IOException failure) {
            LOGGER.warn("[minesystem] failed to extract bundled DSH plugin to {}: {}", targetDir, failure.toString());
            return null;
        }
    }

    private static boolean isUpToDate(Path targetDir) {
        Path marker = targetDir.resolve(VERSION_MARKER);
        if (!Files.isRegularFile(marker)) return false;
        try {
            String stamped = Files.readString(marker, StandardCharsets.UTF_8).trim();
            if (!PLUGIN_VERSION.equals(stamped)) return false;
            for (String rel : BUNDLED_FILES) {
                if (!Files.isRegularFile(targetDir.resolve(rel))) return false;
            }
            return true;
        } catch (IOException ignored) {
            return false;
        }
    }
}
