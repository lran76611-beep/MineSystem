package com.minesystem.goals;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.StandardCopyOption;
import java.util.UUID;

/** Per-world/slot persistence for the independent, read-only modpack route analysis. */
public final class PackRouteStore {
    /**
     * 2: the summary is rendered from the required sections (PackRouteSections). A version-1 file holds a
     * free-text summary from before them; it is read as no route (keeping its revision and pause state), so
     * the pack is analysed again in the new form.
     */
    private static final int FORMAT_VERSION = 2;
    private static final int LEGACY_VERSION = 1;
    private static final String DEFAULT_REVISION = "0";
    private final File routeFile;

    public record Snapshot(String summary, String fingerprint, String revision, boolean paused) { }

    public PackRouteStore(File slotDir) {
        if (slotDir == null) throw new IllegalArgumentException("slotDir is required");
        this.routeFile = new File(slotDir, "pack-route.json");
    }

    /** Reading an absent route is a pure default and never creates the slot or route file. */
    public synchronized Snapshot snapshot() throws IOException {
        synchronized (PackRouteStore.class) {
            return readSnapshot();
        }
    }

    /**
     * Replace the route only if the caller still holds the revision it read.
     * A malformed existing file is an error, never an invitation to overwrite it.
     */
    public synchronized boolean update(String expectedRevision, String summary,
                                       String fingerprint, boolean paused) throws IOException {
        synchronized (PackRouteStore.class) {
            if (expectedRevision == null) throw new IllegalArgumentException("expectedRevision is required");
            if (summary == null || fingerprint == null) throw new IllegalArgumentException("route values are required");
            if (summary.isEmpty() != fingerprint.isEmpty())
                throw new IllegalArgumentException("empty summary and fingerprint must agree");
            Snapshot current = readSnapshot();
            if (!current.revision().equals(expectedRevision)) return false;
            File parent = routeFile.getParentFile();
            if (parent == null || (!parent.isDirectory() && !parent.mkdirs() && !parent.isDirectory()))
                throw new IOException("cannot create route directory");
            String revision = UUID.randomUUID().toString();
            JsonObject root = new JsonObject();
            root.addProperty("version", FORMAT_VERSION);
            root.addProperty("summary", summary);
            root.addProperty("fingerprint", fingerprint);
            root.addProperty("revision", revision);
            root.addProperty("paused", paused);
            File temp = new File(routeFile.getPath() + "." + UUID.randomUUID() + ".tmp");
            try {
                Files.writeString(temp.toPath(), root.toString(), StandardCharsets.UTF_8);
                try {
                    Files.move(temp.toPath(), routeFile.toPath(), StandardCopyOption.REPLACE_EXISTING,
                            StandardCopyOption.ATOMIC_MOVE);
                } catch (AtomicMoveNotSupportedException unsupported) {
                    Files.move(temp.toPath(), routeFile.toPath(), StandardCopyOption.REPLACE_EXISTING);
                }
                return true;
            } finally {
                Files.deleteIfExists(temp.toPath());
            }
        }
    }

    private Snapshot readSnapshot() throws IOException {
        if (!Files.exists(routeFile.toPath(), LinkOption.NOFOLLOW_LINKS)) return new Snapshot("", "", DEFAULT_REVISION, false);
        if (!routeFile.isFile()) throw new IOException("pack-route.json is not a regular file");
        try {
            JsonElement parsed = JsonParser.parseString(Files.readString(routeFile.toPath(), StandardCharsets.UTF_8));
            if (!parsed.isJsonObject()) throw new IllegalArgumentException("root is not an object");
            JsonObject root = parsed.getAsJsonObject();
            int version = hasInteger(root, "version") ? root.get("version").getAsInt() : -1;
            if ((version != FORMAT_VERSION && version != LEGACY_VERSION)
                    || !hasString(root, "summary") || !hasString(root, "fingerprint")
                    || !hasString(root, "revision") || root.get("revision").getAsString().isBlank()
                    || !root.has("paused") || !root.get("paused").isJsonPrimitive()
                    || !root.get("paused").getAsJsonPrimitive().isBoolean())
                throw new IllegalArgumentException("invalid route fields");
            String summary = root.get("summary").getAsString();
            String fingerprint = root.get("fingerprint").getAsString();
            if (summary.isEmpty() != fingerprint.isEmpty())
                throw new IllegalArgumentException("summary/fingerprint mismatch");
            if (version == LEGACY_VERSION) summary = fingerprint = "";
            return new Snapshot(summary, fingerprint, root.get("revision").getAsString(),
                    root.get("paused").getAsBoolean());
        } catch (Exception invalid) {
            if (invalid instanceof IOException io) throw io;
            throw new IOException("pack-route.json is unreadable or corrupt", invalid);
        }
    }

    private static boolean hasString(JsonObject root, String key) {
        return root.has(key) && root.get(key).isJsonPrimitive()
                && root.get(key).getAsJsonPrimitive().isString();
    }

    private static boolean hasInteger(JsonObject root, String key) {
        if (!root.has(key) || !root.get(key).isJsonPrimitive() || !root.get(key).getAsJsonPrimitive().isNumber()) return false;
        try {
            int version = new java.math.BigDecimal(root.get(key).getAsString()).intValueExact();
            return version == FORMAT_VERSION || version == LEGACY_VERSION;
        } catch (RuntimeException invalid) { return false; }
    }
}
