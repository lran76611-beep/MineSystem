package com.minesystem.voice;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.logging.LogUtils;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import org.slf4j.Logger;

import java.io.File;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * The set of TTS adapters: JSON files in {@code config/minesystem/tts/},
 * seeded once from the jar so the bundled presets exist as editable files.
 *
 * <p>Like persona assets, a bundled adapter is copied only when its file is
 * missing — a locally edited adapter is never silently reverted by an update.
 */
@OnlyIn(Dist.CLIENT)
public class TtsAdapterStore {

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final Gson GSON = new Gson();

    /** Adapter presets shipped inside the jar. */
    private static final String[] BUNDLED = {"openai", "siliconflow", "siliconflow-global", "voxcpm-webui", "gpt-sovits-api2"};
    private static final String BUNDLED_DIR = "/assets/minesystem/tts/";

    private final List<TtsAdapter> adapters = new ArrayList<>();

    public TtsAdapterStore(File dir) {
        if (!dir.exists() && !dir.mkdirs()) {
            LOGGER.warn("[minesystem] could not create adapter dir {}", dir);
        }
        seedMissing(dir);
        load(dir);
    }

    /** Copies a bundled preset out when no file with that id exists yet. */
    private void seedMissing(File dir) {
        for (String id : BUNDLED) {
            File target = new File(dir, id + ".json");
            if (target.isFile()) continue;
            try (InputStream in = TtsAdapterStore.class.getResourceAsStream(BUNDLED_DIR + id + ".json")) {
                if (in == null) {
                    LOGGER.warn("[minesystem] bundled adapter missing from jar: {}", id);
                    continue;
                }
                Files.copy(in, target.toPath());
            } catch (Exception e) {
                LOGGER.warn("[minesystem] could not seed adapter {}: {}", id, e.toString());
            }
        }
    }

    private void load(File dir) {
        File[] files = dir.listFiles((d, name) -> name.toLowerCase().endsWith(".json"));
        if (files == null) return;
        for (File file : files) {
            try {
                JsonObject root = JsonParser.parseString(Files.readString(file.toPath(), StandardCharsets.UTF_8))
                        .getAsJsonObject();
                TtsAdapter adapter = GSON.fromJson(root, TtsAdapter.class);
                if (adapter == null || adapter.id == null || adapter.id.isBlank()) {
                    LOGGER.warn("[minesystem] skipping adapter without id: {}", file.getName());
                    continue;
                }
                if (!adapter.isSupported()) {
                    LOGGER.warn("[minesystem] skipping adapter with unknown kind '{}': {}",
                            adapter.kind, file.getName());
                    continue;
                }
                adapters.add(adapter);
            } catch (Exception e) {
                LOGGER.warn("[minesystem] failed to read adapter {}: {}", file.getName(), e.toString());
            }
        }
        adapters.sort(Comparator.comparing(a -> a.name == null ? a.id : a.name));
    }

    public List<TtsAdapter> all() {
        return new ArrayList<>(adapters);
    }

    /** Finds by id, or null when gone — callers then fall back to the plain OpenAI shape. */
    public TtsAdapter find(String id) {
        if (id == null || id.isBlank()) return null;
        for (TtsAdapter adapter : adapters) {
            if (id.equals(adapter.id)) return adapter;
        }
        return null;
    }

    /** The adapter directory, for the UI's hint text. */
    public static Path directory() {
        return Path.of("config", "minesystem", "tts");
    }
}
