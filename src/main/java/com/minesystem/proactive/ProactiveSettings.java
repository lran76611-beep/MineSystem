package com.minesystem.proactive;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.logging.LogUtils;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import org.slf4j.Logger;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/**
 * Live settings for unprompted speech, edited on the 主动对话 page.
 *
 * <p>Split deliberately from the persona: the persona says whether it may speak
 * and in whose voice (that is an authoring decision), while how often is the
 * player's preference - the same preference should hold for whoever is talking.
 *
 * <p>Kept in {@code config/minesystem/proactive.json} rather than the TOML, so
 * tuning it does not need a client restart - the same reason voice moved out.
 */
@OnlyIn(Dist.CLIENT)
public class ProactiveSettings {

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final Gson GSON = new Gson();
    private static final String FILE_NAME = "proactive.json";

    /** Whether the companion may speak up at all. */
    public boolean enabled = true;
    /** Shortest gap between two unprompted remarks, in seconds. */
    public int minIntervalSeconds = 180;
    /** How long the player may be quiet before an observation is welcome. */
    public int silenceSeconds = 300;
    /** Shortest gap between two environment-driven remarks, in seconds. */
    public int environmentCooldownSeconds = 600;

    /** Which situations may prompt speech. */
    public Triggers triggers = new Triggers();

    public static class Triggers {
        /** A fresh journal entry: goal reached, biome first seen, quest done, death. */
        public boolean journalEvent = true;
        /** The player has been silent a long while. */
        public boolean silence = true;
        /** The player just came back to the world. */
        public boolean back = true;
        /** Biome, day/night, weather or health changed. */
        public boolean environment = true;
        /** The first moments of a save, when the relationship starts. */
        public boolean firstMeeting = true;
    }

    private transient File file;

    private ProactiveSettings() {
    }

    /** Reads the settings, writing the defaults out on first use. */
    public static ProactiveSettings load(File configDir) {
        File file = new File(new File(configDir, "minesystem"), FILE_NAME);
        if (file.isFile()) {
            try {
                String raw = Files.readString(file.toPath(), StandardCharsets.UTF_8);
                ProactiveSettings read = GSON.fromJson(JsonParser.parseString(raw), ProactiveSettings.class);
                if (read != null) {
                    if (read.triggers == null) read.triggers = new Triggers();
                    read.file = file;
                    return read;
                }
            } catch (Exception e) {
                LOGGER.warn("[minesystem] failed to read {}: {}", file, e.toString());
            }
        }
        ProactiveSettings settings = new ProactiveSettings();
        settings.file = file;
        settings.save();
        return settings;
    }

    public synchronized boolean save() {
        if (file == null) return false;
        try {
            File parent = file.getParentFile();
            if (parent != null && !parent.exists() && !parent.mkdirs()) return false;
            Files.writeString(file.toPath(), GSON.toJson(this), StandardCharsets.UTF_8);
            return true;
        } catch (Exception e) {
            LOGGER.warn("[minesystem] failed to write {}: {}", file, e.toString());
            return false;
        }
    }

    /** The file these settings live in, for the page's hint text. */
    public File file() {
        return file;
    }

    /** Clamps the numbers into sane ranges after a form edit. */
    public void sanitise() {
        minIntervalSeconds = clamp(minIntervalSeconds, 0, 24 * 3600);
        silenceSeconds = clamp(silenceSeconds, 30, 24 * 3600);
        environmentCooldownSeconds = clamp(environmentCooldownSeconds, 30, 24 * 3600);
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }
}
