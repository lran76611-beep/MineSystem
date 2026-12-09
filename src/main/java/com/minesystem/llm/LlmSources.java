package com.minesystem.llm;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.logging.LogUtils;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import net.minecraftforge.fml.loading.FMLPaths;
import org.slf4j.Logger;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

/**
 * Multi-source store: a list of saved API sources plus which one is active.
 *
 * <p>Kept out of the TOML config so keys entered through the settings UI do not
 * get logged by Forge's config system. Note the API keys are stored in
 * plaintext in this file — the same trust model as other Minecraft mods that
 * hold service credentials. Keys are never written to the log.
 */
@OnlyIn(Dist.CLIENT)
public class LlmSources {

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final Gson GSON = new Gson();
    private static final String FILE_NAME = "sources.json";

    private final File file;
    private final List<LlmSource> sources = new ArrayList<>();
    private String activeId = "";
    private volatile boolean lastSaveSucceeded = true;

    public LlmSources() {
        File dir = new File(FMLPaths.CONFIGDIR.get().toFile(), "minesystem");
        if (!dir.exists() && !dir.mkdirs()) {
            LOGGER.warn("[minesystem] could not create config dir {}", dir);
        }
        this.file = new File(dir, FILE_NAME);
        load();
    }

    // ---- persistence ------------------------------------------------------

    private void load() {
        if (file.isFile()) {
            try {
                String raw = Files.readString(file.toPath(), StandardCharsets.UTF_8);
                JsonElement root = JsonParser.parseString(raw);
                if (root.isJsonObject()) {
                    JsonObject obj = root.getAsJsonObject();
                    activeId = obj.has("active") && !obj.get("active").isJsonNull()
                            ? obj.get("active").getAsString() : "";
                    if (obj.has("sources") && obj.get("sources").isJsonArray()) {
                        for (JsonElement element : obj.getAsJsonArray("sources")) {
                            if (!element.isJsonObject()) continue;
                            try {
                                LlmSource source = LlmSource.fromJson(element.getAsJsonObject());
                                if (source.id != null && !source.id.isBlank()) sources.add(source);
                            } catch (Exception bad) {
                                LOGGER.warn("[minesystem] skipping malformed source entry");
                            }
                        }
                    }
                }
            } catch (Exception e) {
                LOGGER.warn("[minesystem] failed to read {}: {}", file, e.toString());
            }
        }
        if (sources.isEmpty()) {
            seedDefaults();
            save();
        }
        if (find(activeId) == null) {
            activeId = sources.isEmpty() ? "" : sources.get(0).id;
        }
    }

    private void seedDefaults() {
        int index = 0;
        for (SourcePresets.Preset preset : SourcePresets.seed()) {
            LlmSource source = new LlmSource("s" + (++index), preset.displayName(),
                    preset.key(), preset.protocol(), preset.baseUrl());
            sources.add(source);
        }
    }
    public synchronized boolean save() {
        try {
            JsonObject root = new JsonObject();
            root.addProperty("active", activeId);
            JsonArray array = new JsonArray();
            for (LlmSource source : sources) array.add(source.toJson());
            root.add("sources", array);
            Files.writeString(file.toPath(), GSON.toJson(root), StandardCharsets.UTF_8);
            lastSaveSucceeded = true;
        } catch (Exception e) {
            lastSaveSucceeded = false;
            LOGGER.warn("[minesystem] failed to write {}: {}", file, e.toString());
        }
        return lastSaveSucceeded;
    }

    /** Whether the most recent persistence attempt completed successfully. */
    public boolean lastSaveSucceeded() {
        return lastSaveSucceeded;
    }

    // ---- queries ----------------------------------------------------------

    public synchronized List<LlmSource> all() {
        return new ArrayList<>(sources);
    }

    public synchronized LlmSource find(String id) {
        if (id == null) return null;
        for (LlmSource source : sources) {
            if (id.equals(source.id)) return source;
        }
        return null;
    }

    public synchronized LlmSource active() {
        return choose(sources, activeId);
    }

    /**
     * The source to use, given the saved list and the preferred id.
     *
     * <p>A disabled source is skipped, so switching one off is a real switch rather than a label. The
     * fallback is deliberately forgiving: if nothing is enabled the preference is kept anyway, because
     * a companion with no source at all cannot say so - it would simply fail every turn, and the
     * setting that caused it is one the player can see and undo. The preference is not overwritten
     * when a source is skipped, so enabling it again restores it rather than leaving the player on
     * whatever they were bumped to.
     *
     * <p>A pure function of the list and the id, so the rule is checkable without a config file.
     */
    static LlmSource choose(List<LlmSource> sources, String activeId) {
        if (sources == null || sources.isEmpty()) return null;
        LlmSource preferred = null;
        for (LlmSource source : sources) {
            if (source.id != null && source.id.equals(activeId)) {
                preferred = source;
                break;
            }
        }
        if (preferred != null && preferred.enabled) return preferred;
        for (LlmSource source : sources) {
            if (source.enabled) return source;
        }
        return preferred != null ? preferred : sources.get(0);
    }

    /** The sources that may be used, in saved order. */
    public synchronized List<LlmSource> enabled() {
        return enabledOf(sources);
    }

    /** The usable subset of a list, in order. Pure, so the rule is testable without a store. */
    static List<LlmSource> enabledOf(List<LlmSource> sources) {
        List<LlmSource> usable = new ArrayList<>();
        if (sources == null) return usable;
        for (LlmSource source : sources) {
            if (source.enabled) usable.add(source);
        }
        return usable;
    }

    public synchronized String activeId() {
        return activeId;
    }

    public synchronized void setActive(String id) {
        if (find(id) == null) return;
        activeId = id;
        save();
    }

    // ---- mutations --------------------------------------------------------

    public synchronized LlmSource addFromPreset(String presetKey) {
        SourcePresets.Preset preset = SourcePresets.byKey(presetKey);
        LlmSource source = new LlmSource(nextId(), uniqueName(preset.displayName()),
                preset.key(), preset.protocol(), preset.baseUrl());
        sources.add(source);
        save();
        return source;
    }

    public synchronized boolean remove(String id) {
        if (sources.size() <= 1) return false;
        boolean removed = sources.removeIf(source -> id != null && id.equals(source.id));
        if (removed) {
            if (id != null && id.equals(activeId)) {
                activeId = sources.isEmpty() ? "" : sources.get(0).id;
            }
            save();
        }
        return removed;
    }

    /** Persists edits made to a source held by the UI. */
    public synchronized boolean update(LlmSource source) {
        if (source == null || source.id == null) return false;
        for (int i = 0; i < sources.size(); i++) {
            if (source.id.equals(sources.get(i).id)) {
                sources.set(i, source);
                return save();
            }
        }
        sources.add(source);
        return save();
    }

    private String nextId() {
        int max = 0;
        for (LlmSource source : sources) {
            if (source.id != null && source.id.startsWith("s")) {
                try {
                    max = Math.max(max, Integer.parseInt(source.id.substring(1)));
                } catch (NumberFormatException ignored) {
                    // Non-numeric ids simply do not participate in numbering.
                }
            }
        }
        return "s" + (max + 1);
    }

    private String uniqueName(String base) {
        String candidate = base;
        int suffix = 2;
        while (hasName(candidate)) candidate = base + " " + (suffix++);
        return candidate;
    }

    private boolean hasName(String name) {
        for (LlmSource source : sources) {
            if (name.equals(source.name)) return true;
        }
        return false;
    }
}
