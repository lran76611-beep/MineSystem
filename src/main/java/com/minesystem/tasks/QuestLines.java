package com.minesystem.tasks;

import com.google.gson.Gson;
import com.mojang.logging.LogUtils;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.fml.loading.FMLPaths;
import org.slf4j.Logger;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Reads quest lines from disk.
 *
 * <p>Files live in {@code config/minesystem/presets/quests/*.json} - the same place, and the
 * same rule, as the package's goal sets and TTS adapters: a file the pack author (or a player)
 * owns, read as written, never overwritten. The FTB importer writes its output into the same
 * folder, so an imported pack and a hand-authored one are the same thing to everything else.
 *
 * <p>One bad file costs only that file: it is logged and skipped, because a pack author's typo
 * should not leave the player with no quests at all.
 */
public final class QuestLines {

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final Gson GSON = new Gson();
    /** Where quest lines are read from, relative to the config directory. */
    public static final String DIR = "minesystem/presets/quests";

    private static Map<String, QuestLine> cache;

    private QuestLines() {
    }

    /** The lines whose mod requirements are satisfied, keyed by line id. */
    public static synchronized Map<String, QuestLine> all() {
        if (cache == null) cache = load();
        Map<String, QuestLine> usable = new LinkedHashMap<>();
        for (Map.Entry<String, QuestLine> entry : cache.entrySet()) {
            if (modsPresent(entry.getValue().requiresMod)) usable.put(entry.getKey(), entry.getValue());
        }
        return usable;
    }

    /** Drops the cache, so the next call re-reads the folder. */
    public static synchronized void invalidate() {
        cache = null;
    }

    /** The folder quest lines are read from, created if it is missing. */
    public static File directory() {
        File dir = FMLPaths.CONFIGDIR.get().resolve(DIR).toFile();
        if (!dir.isDirectory() && !dir.mkdirs()) {
            LOGGER.warn("[minesystem] cannot create quest line folder {}", dir);
        }
        return dir;
    }

    private static Map<String, QuestLine> load() {
        Map<String, QuestLine> result = new LinkedHashMap<>();
        File dir = directory();
        File[] files = dir.listFiles((d, name) -> name.toLowerCase().endsWith(".json"));
        if (files == null) return result;

        for (File file : files) {
            QuestLine line = read(file);
            if (line == null) continue;
            if (line.id == null || line.id.isBlank()) {
                LOGGER.warn("[minesystem] quest line {} has no id; skipped", file.getName());
                continue;
            }
            for (String problem : line.validate()) {
                // Reported but not fatal: the rest of the line still loads.
                LOGGER.warn("[minesystem] quest line {}: {}", line.id, problem);
            }
            QuestLine existing = result.put(line.id, line);
            if (existing != null) {
                LOGGER.warn("[minesystem] two quest lines share the id '{}'; {} wins",
                        line.id, file.getName());
            }
        }
        if (!result.isEmpty()) {
            LOGGER.info("[minesystem] quest lines loaded: {}", result.keySet());
        }
        return result;
    }

    private static QuestLine read(File file) {
        try {
            String raw = Files.readString(file.toPath(), StandardCharsets.UTF_8);
            QuestLine line = GSON.fromJson(raw, QuestLine.class);
            if (line == null) {
                LOGGER.warn("[minesystem] quest line {} is empty", file.getName());
                return null;
            }
            if (line.quests == null) line.quests = new ArrayList<>();
            for (Quest quest : line.quests) {
                if (quest == null) continue;
                if (quest.steps == null) quest.steps = new ArrayList<>();
                if (quest.requires == null) quest.requires = new ArrayList<>();
                if (quest.rewards == null) quest.rewards = new ArrayList<>();
                for (Step step : quest.steps) {
                    if (step.type == null) step.type = Step.CUSTOM;
                }
            }
            return line;
        } catch (Exception e) {
            LOGGER.warn("[minesystem] cannot read quest line {}: {}", file.getName(), e.toString());
            return null;
        }
    }

    private static boolean modsPresent(List<String> mods) {
        if (mods == null || mods.isEmpty()) return true;
        for (String modId : mods) {
            if (modId == null || modId.isBlank()) continue;
            if (!ModList.get().isLoaded(modId)) return false;
        }
        return true;
    }
}