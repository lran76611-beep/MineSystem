package com.minesystem.persona;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.logging.LogUtils;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import net.minecraftforge.fml.loading.FMLPaths;
import org.slf4j.Logger;

import java.io.File;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Persona catalogue.
 *
 * <p>The jar carries a full persona for each built-in, and the first run writes it out
 * under {@code config/minesystem/presets/personas/<id>/persona.json}. From then on the
 * external file is the only source — the jar copy is a seed, not a base to merge onto.
 *
 * <p>Field-wise merging was the earlier design and it was a trap. Arrays and maps merged
 * differently, so inheriting a field from the jar could not be distinguished from the
 * external file simply not mentioning it; and because the shipped copy can fall behind what
 * an author edits, "inherit from the built-in" sometimes meant inheriting a stale value —
 * including one that had since been corrected. Seeding once and then reading only the
 * external copy makes exactly one file authoritative, and that file is one the player can
 * open and edit.
 *
 * <p>The cost is that a persona improved in a later mod version will not reach a player who
 * already has that file — which is the intended trade, since their edits must not be
 * overwritten. Deleting the folder re-seeds it from the jar.
 */
@OnlyIn(Dist.CLIENT)
public final class PersonaRegistry {

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final Gson GSON = new Gson();
    private static final String[] BUILT_IN = {"observer", "demon"};
    /** Per-persona folders under this root; each holds a descriptor and its art. */
    private static final String BUILT_IN_DIR = "/assets/minesystem/personas/";
    /** Where the writable copy lives, relative to the config directory. */
    private static final String PRESETS_REL = "minesystem/presets/personas";
    /** Files every built-in ships beside its descriptor, relative to the persona folder. */
    private static final String[] SEED_ASSETS = {
            "portraits/avatar.png", "portraits/still.png", "reference/prompt.wav"};

    private static Map<String, Persona> cache;

    private PersonaRegistry() {
    }

    public static synchronized Map<String, Persona> all() {
        if (cache == null) cache = load();
        return new LinkedHashMap<>(cache);
    }

    public static synchronized Persona get(String id) {
        Map<String, Persona> personas = all();
        Persona persona = id == null ? null : personas.get(id);
        if (persona != null) return persona;

        // Prefer the known built-in safety persona so an invalid/missing requested id
        // cannot silently turn into whichever custom file happened to sort first.
        Persona fallback = personas.get("observer");
        if (fallback == null) fallback = personas.values().stream().findFirst().orElse(null);
        if (fallback == null) {
            LOGGER.warn("[minesystem] no valid persona available for '{}'; using defensive default", id);
            fallback = PersonaValidator.normalize(new Persona());
        } else {
            LOGGER.warn("[minesystem] persona '{}' is unavailable; using safe fallback '{}'",
                    id, fallback.id);
        }
        return fallback;
    }

    /**
     * The persona bound to the current world's companion state, or null when no
     * world is loaded. Read through the bound state rather than cached: the
     * player can switch personas mid-session.
     */
    @javax.annotation.Nullable
    public static Persona active() {
        try {
            var context = com.minesystem.AisysMod.companion();
            var state = context == null ? null : context.state();
            return get(state == null ? null : state.personaId());
        } catch (Throwable t) {
            return null;
        }
    }

    /** Drops the cache so external edits are picked up on the next read. */
    public static synchronized void invalidate() {
        cache = null;
    }

    /**
     * A file beside the persona's descriptor, or null when the persona has no home
     * folder (a bundled fallback) or the file is not there.
     *
     * <p>Art is looked up relative to the descriptor so a persona folder is
     * self-contained: the fields name a subdirectory and a filename, never a path
     * absolute to the machine, and the same folder works wherever it is copied.
     *
     * @param relative slash-separated path inside the persona folder, e.g.
     *                 {@code portraits/avatar.png}
     */
    public static File asset(Persona persona, String relative) {
        Path home = persona == null ? null : persona.home();
        if (home == null || relative == null || relative.isBlank()) return null;
        Path base = home.toAbsolutePath().normalize();
        Path candidate = base.resolve(relative.replace('\\', '/')).normalize();
        if (!candidate.startsWith(base)) {
            LOGGER.warn("[minesystem] refusing persona asset outside home: {}", relative);
            return null;
        }
        File file = candidate.toFile();
        return file.isFile() ? file : null;
    }

    /**
     * Writes out any built-in persona the player does not have a folder for yet, art
     * included.
     *
     * <p>Called from client setup so the files exist from the first launch. {@link #load}
     * also calls it — harmless, since seeding never overwrites — but that path alone is
     * lazy: it runs when a persona is first read, which is when a prompt is built or the HUD
     * speaks, so a player who never speaks would have no files at all.
     *
     * @return how many descriptors were written
     */
    public static int seedPresets() {
        try {
            File presets = FMLPaths.CONFIGDIR.get().resolve(PRESETS_REL).toFile();
            return seedMissing(presets);
        } catch (Throwable t) {
            // Never fatal: the jar copy still loads as the fallback.
            LOGGER.warn("[minesystem] persona seeding skipped: {}", t.toString());
            return 0;
        }
    }

    private static Map<String, Persona> load() {
        Map<String, Persona> result = new LinkedHashMap<>();
        File presets = FMLPaths.CONFIGDIR.get().resolve(PRESETS_REL).toFile();

        // Belt and braces: seeding normally happened at client setup. Repeated here because
        // load() is also the entry point the tests and any other caller use, and seeding is
        // idempotent — it never overwrites an existing file.
        seedMissing(presets);

        // The external copy is the only source now — nothing is merged onto it.
        for (Persona persona : readExternal()) {
            if (persona == null || persona.id == null || persona.id.isBlank()) continue;
            result.put(persona.id, persona);
        }

        // Safety net, not a fallback in normal use: if the config directory cannot be
        // written (read-only install), seeding produced nothing and the mod would otherwise
        // come up with no persona at all.
        for (String id : BUILT_IN) {
            if (result.containsKey(id)) continue;
            Persona persona = readBuiltIn(id);
            if (persona == null) continue;
            LOGGER.info("[minesystem] persona '{}' has no external copy; using the built-in", id);
            result.put(persona.id, persona);
        }

        LOGGER.info("[minesystem] personas loaded: {}", result.keySet());
        return result;
    }

    /**
     * Writes every built-in persona to the presets folder that does not have one yet.
     *
     * <p>Two layouts count as "already present": the folder form the seeding writes, and the
     * older flat {@code <id>.json}. Skipping the second matters because seeding would
     * otherwise create a folder beside a flat file for the same persona, and the loader
     * would then read both.
     *
     * @return how many files were written, so a caller (and a test) can tell seeding apart
     *         from "already done"
     */
    static int seedMissing(File presetsDir) {
        if (presetsDir == null) return 0;
        int written = 0;
        for (String id : BUILT_IN) {
            File folder = new File(presetsDir, id);
            File descriptor = new File(folder, "persona.json");
            if (descriptor.isFile() || new File(presetsDir, id + ".json").isFile()) continue;

            String json = readBuiltInJson(id);
            if (json == null) {
                LOGGER.warn("[minesystem] built-in persona missing, cannot seed: {}", id);
                continue;
            }
            if (!folder.exists() && !folder.mkdirs()) {
                LOGGER.warn("[minesystem] cannot create persona folder {}", folder);
                continue;
            }
            try {
                Files.writeString(descriptor.toPath(), json, StandardCharsets.UTF_8);
                written++;
                LOGGER.info("[minesystem] seeded persona '{}' to {}", id, descriptor);
            } catch (Exception e) {
                // A persona that cannot be seeded is still usable from the jar; the safety
                // net in load() picks it up.
                LOGGER.warn("[minesystem] could not seed persona {}: {}", id, e.toString());
                continue;
            }
            // Art travels with the text, so the folder is self-contained: copying a
            // persona in or out is one directory, not a descriptor plus a hunt for
            // whichever image the code happens to hard-code.
            for (String asset : SEED_ASSETS) seedAsset(folder, id, asset);
        }
        return written;
    }

    /** Copies one bundled asset into a seeded persona folder, creating its parent. */
    private static void seedAsset(File personaDir, String id, String relative) {
        File target = new File(personaDir, relative);
        if (target.isFile()) return;   // the player's copy is authoritative
        try (InputStream stream =
                     PersonaRegistry.class.getResourceAsStream(BUILT_IN_DIR + id + "/" + relative)) {
            if (stream == null) return;   // this persona ships no such asset
            File parent = target.getParentFile();
            if (parent != null && !parent.exists() && !parent.mkdirs()) {
                LOGGER.warn("[minesystem] cannot create persona asset folder {}", parent);
                return;
            }
            Files.copy(stream, target.toPath());
        } catch (Exception e) {
            LOGGER.warn("[minesystem] could not seed asset {} for {}: {}",
                    relative, id, e.toString());
        }
    }

    /** The bundled descriptor text for a persona, or null when it is not in the jar. */
    private static String readBuiltInJson(String id) {
        try (InputStream stream =
                     PersonaRegistry.class.getResourceAsStream(BUILT_IN_DIR + id + "/persona.json")) {
            if (stream == null) return null;
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        } catch (Exception e) {
            LOGGER.warn("[minesystem] failed to read built-in persona {}: {}", id, e.toString());
            return null;
        }
    }

    /** Reads and validates the bundled safety persona. */
    private static Persona readBuiltIn(String id) {
        String json = readBuiltInJson(id);
        if (json == null) {
            LOGGER.warn("[minesystem] built-in persona missing: {}", id);
            return null;
        }
        return parsePersona(json, "jar:" + BUILT_IN_DIR + id + "/persona.json", id, null);
    }

    /**
     * Reads personas a pack or player has added.
     *
     * <p>Both layouts are accepted, but folders are read first and always win when a
     * flat file resolves to the same id. Every source goes through parsePersona, so a
     * malformed or structurally invalid document cannot enter the catalogue.
     */
    private static java.util.List<Persona> readExternal() {
        return readExternal(FMLPaths.CONFIGDIR.get().resolve(PRESETS_REL).toFile());
    }

    /** Package-private overload for focused loader tests without a live Forge config. */
    static java.util.List<Persona> readExternal(File dir) {
        Map<String, Persona> unique = new LinkedHashMap<>();
        java.util.Set<String> folderIds = new java.util.HashSet<>();
        if (dir == null || !dir.isDirectory()) return new java.util.ArrayList<>();

        File[] folders = dir.listFiles(File::isDirectory);
        if (folders != null) {
            Arrays.sort(folders, Comparator.comparing(File::getName));
            for (File folder : folders) {
                Persona persona = readFolder(folder);
                if (persona == null) continue;
                if (unique.containsKey(persona.id)) {
                    LOGGER.warn("[minesystem] duplicate persona id '{}' in folder {}; keeping first folder",
                            persona.id, folder);
                    continue;
                }
                unique.put(persona.id, persona);
                folderIds.add(persona.id);
            }
        }

        File[] files = dir.listFiles((d, name) -> name.toLowerCase().endsWith(".json"));
        if (files != null) {
            Arrays.sort(files, Comparator.comparing(File::getName));
            for (File file : files) {
                Persona persona = readFlat(file);
                if (persona == null) continue;
                if (unique.containsKey(persona.id)) {
                    String winner = folderIds.contains(persona.id) ? "directory" : "earlier flat file";
                    LOGGER.warn("[minesystem] duplicate persona id '{}' in {}; keeping {}",
                            persona.id, file, winner);
                    continue;
                }
                unique.put(persona.id, persona);
            }
        }
        return new java.util.ArrayList<>(unique.values());
    }

    private static Persona readFlat(File file) {
        try {
            String json = Files.readString(file.toPath(), StandardCharsets.UTF_8);
            return parsePersona(json, file.getAbsolutePath(), stem(file.getName()), null);
        } catch (Exception e) {
            LOGGER.warn("[minesystem] skipping persona file {}: {}", file, e.toString());
            return null;
        }
    }

    /** Reads one persona folder and records that folder as the persona's asset home. */
    static Persona readFolder(File folder) {
        if (folder == null) return null;
        File descriptor = new File(folder, "persona.json");
        if (!descriptor.isFile()) return null;
        try {
            String json = Files.readString(descriptor.toPath(), StandardCharsets.UTF_8);
            return parsePersona(json, descriptor.getAbsolutePath(), folder.getName(), folder);
        } catch (Exception e) {
            LOGGER.warn("[minesystem] skipping persona folder {}: {}", folder.getName(), e.toString());
            return null;
        }
    }

    /** One parse/normalise/validate path shared by jar, flat and folder personas. */
    private static Persona parsePersona(String json, String source, String fallbackId, File home) {
        try {
            JsonObject root = JsonParser.parseString(json).getAsJsonObject();
            Persona persona = GSON.fromJson(root, Persona.class);
            if (persona == null) {
                LOGGER.warn("[minesystem] skipping empty persona source {}", source);
                return null;
            }
            if (!hasId(root)) persona.id = fallbackId;
            PersonaValidator.normalize(persona);
            PersonaValidator.Result validation = PersonaValidator.validate(persona, root, source,
                    home == null ? null : home.toPath(), fallbackId);
            report(validation);
            if (!validation.isValid()) {
                LOGGER.warn("[minesystem] skipping invalid persona source {}", source);
                return null;
            }
            if (home != null) persona.homeDir = home.getAbsolutePath();
            if (!source.startsWith("jar:") && !root.has("summons")) persona.summons = builtInSummons(persona.id);
            return persona;
        } catch (Exception e) {
            LOGGER.warn("[minesystem] skipping persona source {}: {}", source, e.toString());
            return null;
        }
    }

    /**
     * The jar's call lines for a built-in persona whose seeded copy predates the {@code summons} field.
     *
     * <p>The one exception to "the external copy is the only source": the field is new, and a copy seeded
     * by an older version would otherwise leave the terminal silent for every existing player. It applies
     * only when the field is absent - an author who writes {@code "summons": []} has chosen silence - and
     * only to built-in ids.
     */
    static String[] builtInSummons(String id) {
        if (id == null || !Arrays.asList(BUILT_IN).contains(id)) return new String[0];
        String json = readBuiltInJson(id);
        if (json == null) return new String[0];
        try {
            JsonObject root = JsonParser.parseString(json).getAsJsonObject();
            if (!root.has("summons") || !root.get("summons").isJsonArray()) return new String[0];
            String[] lines = GSON.fromJson(root.get("summons"), String[].class);
            return lines == null ? new String[0] : lines;
        } catch (Exception e) {
            LOGGER.warn("[minesystem] built-in summons unreadable for {}: {}", id, e.toString());
            return new String[0];
        }
    }

    private static boolean hasId(JsonObject root) {
        if (!root.has("id") || root.get("id").isJsonNull()) return false;
        try {
            return root.get("id").getAsString() != null
                    && !root.get("id").getAsString().isBlank();
        } catch (Exception ignored) {
            return false;
        }
    }

    private static String stem(String name) {
        int dot = name.toLowerCase().endsWith(".json") ? name.length() - 5 : -1;
        return dot > 0 ? name.substring(0, dot) : name;
    }

    private static void report(PersonaValidator.Result validation) {
        for (PersonaValidator.Diagnostic diagnostic : validation.diagnostics()) {
            if (diagnostic.severity() == PersonaValidator.Severity.ERROR) {
                LOGGER.warn("[minesystem] persona validation error in {}: {}",
                        diagnostic.source(), diagnostic.message());
            } else if (diagnostic.severity() == PersonaValidator.Severity.WARNING) {
                LOGGER.warn("[minesystem] persona validation warning in {}: {}",
                        diagnostic.source(), diagnostic.message());
            }
        }
    }
}
