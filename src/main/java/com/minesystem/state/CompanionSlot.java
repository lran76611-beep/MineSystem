package com.minesystem.state;

import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;

import java.io.File;

/** One profile ("档") of the companion inside a world's save folder. */
@OnlyIn(Dist.CLIENT)
public final class CompanionSlot {

    private final String id;
    private String name;
    private final File dir;
    private long lastPlayedAt;

    public CompanionSlot(String id, String name, File dir) {
        this(id, name, dir, 0L);
    }

    public CompanionSlot(String id, String name, File dir, long lastPlayedAt) {
        this.id = id;
        this.name = name == null || name.isBlank() ? id : name;
        this.dir = dir;
        this.lastPlayedAt = Math.max(0L, lastPlayedAt);
    }

    public String id() { return id; }
    public String name() { return name; }

    void setName(String value) {
        if (value != null && !value.isBlank()) name = value;
    }

    /** Epoch milliseconds of the last successful explicit enter; zero means unknown. */
    public long lastPlayedAt() { return lastPlayedAt; }

    void setLastPlayedAt(long value) { lastPlayedAt = Math.max(0L, value); }

    /** The folder holding this slot's files. */
    public File dir() { return dir; }

    public boolean exists() { return dir.isDirectory(); }

    @Override
    public String toString() { return name + " (" + id + ")"; }
}
