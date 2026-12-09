package com.minesystem.journal;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import com.mojang.logging.LogUtils;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import org.slf4j.Logger;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * The companion's record of what has happened, per world.
 *
 * <p>Only "first time" events are recorded for the noisy categories: repeating an
 * achievement is not worth a line. Entries are capped so the file cannot grow
 * without bound, and the newest entries are the ones kept.
 */
@OnlyIn(Dist.CLIENT)
public final class EventJournal {

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final Gson GSON = new Gson();
    private static final int MAX_ENTRIES = 200;

    private final File file;
    private final List<JournalEntry> entries = new ArrayList<>();
    /** Subject keys already recorded, so "first" events stay first. */
    private final Set<String> seenKeys = new LinkedHashSet<>();

    private EventJournal(File file) {
        this.file = file;
    }

    public static EventJournal load(File file) {
        EventJournal journal = new EventJournal(file);
        if (file != null && file.isFile()) {
            try {
                String raw = Files.readString(file.toPath(), StandardCharsets.UTF_8);
                JsonElement parsed = JsonParser.parseString(raw);
                if (parsed.isJsonArray()) {
                    for (JsonElement element : parsed.getAsJsonArray()) {
                        if (!element.isJsonObject()) continue;
                        JournalEntry entry = JournalEntry.fromJson(element.getAsJsonObject());
                        journal.entries.add(entry);
                        journal.seenKeys.add(keyOf(entry));
                    }
                }
            } catch (Exception e) {
                LOGGER.warn("[minesystem] journal unreadable ({}): {}", file, e.toString());
            }
        }
        return journal;
    }

    /**
     * Records an event. For {@code first_*} types an identical subject is ignored,
     * so the same achievement is only noted once.
     */
    public synchronized void record(String type, String subject, String detail) {
        if (type == null) return;
        JournalEntry entry = new JournalEntry(type, subject, detail);
        if (type.startsWith("first_") && !seenKeys.add(keyOf(entry))) return;
        if (!type.startsWith("first_")) seenKeys.add(keyOf(entry));

        entries.add(entry);
        while (entries.size() > MAX_ENTRIES) entries.remove(0);
        save();
    }

    /**
     * Records an event at most once per (type, subject), whatever the type.
     *
     * <p>The {@code first_} prefix only covers the kinds named that way, but the
     * intent — "this happens once and is worth noting the first time only" — also
     * applies to a few others, such as completing a goal node. Without this they
     * were re-recorded every time the condition was re-evaluated, and the journal
     * (which is fed into every prompt) filled with repeats.
     *
     * @return true when it was recorded, false when that subject was already there
     */
    public synchronized boolean recordOnce(String type, String subject, String detail) {
        if (type == null) return false;
        if (!isFirst(type, subject)) return false;
        record(type, subject, detail);
        return true;
    }

    public synchronized List<JournalEntry> recent(int count) {
        int start = Math.max(0, entries.size() - Math.max(0, count));
        return new ArrayList<>(entries.subList(start, entries.size()));
    }

    /** Most recent entries rendered as prompt lines, newest last. */
    public synchronized List<String> recentLines(int count) {
        long now = System.currentTimeMillis();
        List<String> lines = new ArrayList<>();
        for (JournalEntry entry : recent(count)) lines.add(entry.describe(now));
        return lines;
    }

    /** True when nothing of this subject has been recorded as a first. */
    public synchronized boolean isFirst(String type, String subject) {
        return !seenKeys.contains(keyOf(new JournalEntry(type, subject, "")));
    }

    public synchronized int size() {
        return entries.size();
    }

    private void save() {
        if (file == null) return;
        try {
            JsonArray array = new JsonArray();
            for (JournalEntry entry : entries) array.add(entry.toJson());
            Files.writeString(file.toPath(), GSON.toJson(array), StandardCharsets.UTF_8);
        } catch (Exception e) {
            LOGGER.warn("[minesystem] journal write failed: {}", e.toString());
        }
    }

    private static String keyOf(JournalEntry entry) {
        return (entry.type == null ? "" : entry.type) + "|" + (entry.subject == null ? "" : entry.subject);
    }
}
