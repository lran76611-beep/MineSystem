package com.minesystem.state;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.logging.LogUtils;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import org.slf4j.Logger;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * The slots ("档") of one Minecraft save: which exist, which is active, and
 * the operations on them.
 *
 * <p>Layout, under the mod's config directory:
 *
 * <pre>
 * saves/&lt;worldKey&gt;/
 *   active.json          {"active":"s1"}
 *   slots/s1/slot.json   name, persona, affinity, affinity log
 *                   chat.jsonl  goals.json  journal.json  quests.json
 * </pre>
 *
 * <p>Older versions kept a global companion.json plus worlds/&lt;key&gt;/ and
 * quests/&lt;key&gt;.json. Only legacy files under the same identity key qualify for
 * automatic import into 默认; global metadata alone cannot identify a world. Display-name
 * directories remain on disk for explicit recovery because two worlds may share that name.
 * Existing path-scoped slots and all legacy originals are retained.
 */
@OnlyIn(Dist.CLIENT)
public final class CompanionSlots {

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final Gson GSON = new Gson();
    private static final String ACTIVE = "active.json";
    private static final String SLOTS = "slots";
    private static final String DEFAULT_NAME = "默认";

    private final File baseDir;   // .../config/minesystem
    private final File saveDir;
    private final File slotsDir;
    private final String worldKey;
    private final List<CompanionSlot> slots = new ArrayList<>();
    private String activeId = "";
    /**
     * Whether the player has been through the persona/slot choice for this save.
     * Everything the mod offers is closed until they have: a slot is the whole
     * relationship, so there is nothing meaningful to show before one is chosen.
     */
    private boolean activated;

    private CompanionSlots(File configDir, String worldKey) {
        this.worldKey = worldKey;
        this.baseDir = new File(configDir, "minesystem");
        this.saveDir = new File(new File(baseDir, "saves"), safeName(worldKey));
        this.slotsDir = new File(saveDir, SLOTS);
    }

    /**
     * Opens a save's slots, creating the default slot (and migrating old-layout
     * data into it) the first time.
     */
    public static CompanionSlots open(File configDir, String worldKey) {
        // Display names are not identities: a new world may have the same name as an old one.
        // Existing path-scoped directories remain authoritative; ambiguous name-only data stays
        // on disk for explicit recovery instead of silently activating a different world.
        CompanionSlots set = new CompanionSlots(configDir, worldKey);
        set.load();
        return set;
    }

    // ---- queries -----------------------------------------------------------

    public String worldKey() {
        return worldKey;
    }

    public List<CompanionSlot> all() {
        return new ArrayList<>(slots);
    }

    public CompanionSlot active() {
        for (CompanionSlot slot : slots) {
            if (slot.id().equals(activeId)) return slot;
        }
        return slots.isEmpty() ? null : slots.get(0);
    }

    public boolean isActivated() {
        return activated;
    }

    /**
     * The slots belonging to one persona: the persona is chosen first, so the
     * save list only ever shows that persona's runs.
     */
    public List<CompanionSlot> slotsFor(String personaId) {
        List<CompanionSlot> result = new ArrayList<>();
        for (CompanionSlot slot : slots) {
            if (personaId != null && personaId.equals(personaOf(slot))) result.add(slot);
        }
        return result;
    }

    /** Current slot for this persona, falling back to its first slot without activating anything. */
    public synchronized CompanionSlot initialSelectionFor(String personaId) {
        if (personaId == null) return null;
        List<CompanionSlot> matching = slotsFor(personaId);
        CompanionSlot current = active();
        if (current != null && matching.contains(current)) return current;
        return matching.isEmpty() ? null : matching.get(0);
    }

    /** Missing ownership fields are accepted only for recognizable historical state metadata. */
    public String personaOf(CompanionSlot slot) {
        if (slot == null || !slot.id().equals(slot.dir().getName())) return null;
        File meta = new File(slot.dir(), "slot.json");
        if (!meta.isFile()) return null;
        try {
            JsonObject root = JsonParser.parseString(
                    Files.readString(meta.toPath(), StandardCharsets.UTF_8)).getAsJsonObject();
            return personaFromMetadata(root, slot.id());
        } catch (Exception invalid) {
            return null;
        }
    }

    /**
     * Reads ownership while binding identity to the containing slot directory. Older
     * CompanionState saves retained relationship fields but dropped the explicit id.
     * They remain recognizable by their persisted metadata; empty/unknown objects and
     * explicit malformed or foreign identities still fail closed.
     */
    static String personaFromMetadata(JsonObject root, String expectedSlotId) {
        if (root == null || expectedSlotId == null) return null;
        if (root.has("id")) {
            var id = root.get("id");
            if (!id.isJsonPrimitive() || !id.getAsJsonPrimitive().isString()
                    || !expectedSlotId.equals(id.getAsString())) return null;
        }
        if (root.has("persona")) {
            var owner = root.get("persona");
            return owner.isJsonPrimitive() && owner.getAsJsonPrimitive().isString()
                    && !owner.getAsString().isBlank() ? owner.getAsString() : null;
        }
        if (root.has("id")) return "observer";

        // A display name alone cannot establish either historical state or its owner.
        boolean recognized = false;
        for (String key : new String[] {"affinity", "affinityLog", "affinityEventIds", "affinityRejectedEventIds",
                "affinitySourceMovements", "conversationAffinityEvidence", "publishedAdviceEvidence", "storyProgress", "nameUnlockEvidence",
                "lastProactiveJournalAt", "firstMeetingDone", "goalInvitationOffered",
                "lastAffinityReviewDay", "lastAffinityReviewEvidenceHash", "lastPlayedAt"}) {
            if (root.has(key) && validLegacyMetadataField(key, root.get(key))) recognized = true;
        }
        return recognized ? "observer" : null;
    }

    private static boolean validLegacyMetadataField(String key, com.google.gson.JsonElement value) {
        if (value == null || value.isJsonNull()) return false;
        return switch (key) {
            case "affinity", "conversationAffinityEvidence", "publishedAdviceEvidence", "storyProgress", "nameUnlockEvidence" -> value.isJsonObject();
            case "affinityLog", "affinityEventIds", "affinityRejectedEventIds", "affinitySourceMovements" -> value.isJsonArray();
            case "firstMeetingDone", "goalInvitationOffered" -> value.isJsonPrimitive()
                    && value.getAsJsonPrimitive().isBoolean();
            case "lastAffinityReviewEvidenceHash" -> value.isJsonPrimitive()
                    && value.getAsJsonPrimitive().isString();
            case "lastProactiveJournalAt", "lastAffinityReviewDay", "lastPlayedAt" -> value.isJsonPrimitive()
                    && value.getAsJsonPrimitive().isNumber();
            default -> false;
        };

    }

    public CompanionSlot find(String id) {
        if (id == null) return null;
        for (CompanionSlot slot : slots) {
            if (slot.id().equals(id)) return slot;
        }
        return null;
    }

    // ---- mutations ---------------------------------------------------------

    /** Creates an empty slot for a persona with the given display name. */
    public synchronized CompanionSlot create(String name, String personaId) {
        String id = nextId();
        File dir = new File(slotsDir, id);
        if (!dir.exists() && !dir.mkdirs()) {
            LOGGER.warn("[minesystem] cannot create slot dir {}", dir);
            return null;
        }
        // Two saves with the same name are indistinguishable in the list, so a
        // requested name is made unique rather than silently duplicated.
        String display = name == null || name.isBlank()
                ? uniqueName(nextDefaultName()) : uniqueName(name.trim());
        CompanionSlot slot = new CompanionSlot(id, display, dir);
        if (!writeSlotMeta(slot, personaId)) {
            deleteTree(dir.toPath());
            return null;
        }
        slots.add(slot);
        save();
        return slot;
    }

    /** Creates a slot for the default persona; convenience for callers with no choice. */
    public synchronized CompanionSlot create(String name) {
        return create(name, "observer");
    }

    /** Renames a slot without changing its identity, and reports durable write failures. */
    public synchronized boolean rename(String id, String name) {
        CompanionSlot slot = find(id);
        if (slot == null || personaOf(slot) == null || name == null || name.isBlank()) return false;
        String clean = name.trim();
        if (!writeSlotMeta(slot, personaOf(slot), clean, slot.lastPlayedAt())) return false;
        slot.setName(clean);
        return true;
    }

    /**
     * Deletes a slot and everything in it. The last remaining and configured
     * current slots are protected even while activation is offline.
     */
    public synchronized boolean remove(String id) {
        CompanionSlot slot = find(id);
        CompanionSlot current = active();
        if (slots.size() <= 1 || slot == null || personaOf(slot) == null
                || current == null || id.equals(current.id())) return false;
        deleteTree(slot.dir().toPath());
        if (slot.dir().exists()) return false;
        slots.remove(slot);
        save();
        return true;
    }

    /** Takes the active companion offline without deleting the selected slot. */
    public synchronized void deactivate() {
        if (!activated) return;
        activated = false;
        save();
    }

    /**
     * Chooses the active slot and marks the save activated. Activation itself does
     * not update lastPlayedAt; callers do so only after a successful explicit enter.
     */
    public synchronized void activate(String id) {
        if (find(id) == null || personaOf(find(id)) == null) return;
        activeId = id;
        activated = true;
        save();
    }

    /** Records an explicit successful enter only for the currently activated slot. */
    public synchronized boolean markEntered(String id, long at) {
        CompanionSlot slot = find(id);
        CompanionSlot current = active();
        if (!activated || slot == null || personaOf(slot) == null || current == null
                || !id.equals(current.id()) || at <= 0) return false;
        if (!writeSlotMeta(slot, personaOf(slot), slot.name(), at)) return false;
        slot.setLastPlayedAt(at);
        return true;
    }

    // ---- persistence -------------------------------------------------------

    private void load() {
        if (!slotsDir.exists() && !slotsDir.mkdirs()) {
            LOGGER.warn("[minesystem] cannot create slots dir {}", slotsDir);
        }
        File[] dirs = slotsDir.listFiles(File::isDirectory);
        if (dirs != null) {
            List<File> sorted = new ArrayList<>(List.of(dirs));
            sorted.sort(Comparator.comparing(File::getName));
            for (File dir : sorted) {
                slots.add(readSlotMeta(dir));
            }
        }
        if (slots.isEmpty()) {
            // First run for this save: default slot, seeded from the old layout.
            CompanionSlot slot = create(DEFAULT_NAME);
            if (slot != null) {
                migrateLegacyState(slot);
                activeId = slot.id();
                save();
            }
            return;
        }
        readActive();
        if (find(activeId) == null) activeId = slots.get(0).id();
    }

    private CompanionSlot readSlotMeta(File dir) {
        String id = dir.getName();
        String name = id;
        long lastPlayedAt = 0L;
        File meta = new File(dir, "slot.json");
        if (meta.isFile()) {
            try {
                JsonObject root = JsonParser.parseString(
                        Files.readString(meta.toPath(), StandardCharsets.UTF_8)).getAsJsonObject();
                if (root.has("name") && !root.get("name").isJsonNull()) name = root.get("name").getAsString();
                if (root.has("lastPlayedAt") && root.get("lastPlayedAt").isJsonPrimitive())
                    lastPlayedAt = Math.max(0L, root.get("lastPlayedAt").getAsLong());
            } catch (Exception e) {
                LOGGER.warn("[minesystem] slot.json unreadable in {}: {}", dir, e.toString());
            }
        }
        return new CompanionSlot(id, name, dir, lastPlayedAt);
    }

    /** Persist slot identity metadata atomically while retaining other slot.json fields. */
    private boolean writeSlotMeta(CompanionSlot slot, String personaId) {
        return writeSlotMeta(slot, personaId, slot.name(), slot.lastPlayedAt());
    }

    private boolean writeSlotMeta(CompanionSlot slot, String personaId, String name, long lastPlayedAt) {
        File meta = new File(slot.dir(), "slot.json");
        File temp = new File(slot.dir(), "slot.json.tmp");
        try {
            JsonObject root = meta.isFile()
                    ? JsonParser.parseString(Files.readString(meta.toPath(), StandardCharsets.UTF_8)).getAsJsonObject()
                    : new JsonObject();
            root.addProperty("name", name);
            root.addProperty("id", slot.id());
            if (personaId != null && !personaId.isBlank()) root.addProperty("persona", personaId);
            if (lastPlayedAt > 0L) root.addProperty("lastPlayedAt", lastPlayedAt);
            else root.remove("lastPlayedAt");
            Files.writeString(temp.toPath(), GSON.toJson(root), StandardCharsets.UTF_8);
            try {
                Files.move(temp.toPath(), meta.toPath(), StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE);
            } catch (java.nio.file.AtomicMoveNotSupportedException ignored) {
                Files.move(temp.toPath(), meta.toPath(), StandardCopyOption.REPLACE_EXISTING);
            }
            return true;
        } catch (Exception e) {
            try { Files.deleteIfExists(temp.toPath()); } catch (IOException ignored) { }
            LOGGER.warn("[minesystem] slot.json write failed in {}: {}", slot.dir(), e.toString());
            return false;
        }
    }

    private void readActive() {
        File file = new File(saveDir, ACTIVE);
        if (!file.isFile()) return;
        try {
            JsonObject root = JsonParser.parseString(
                    Files.readString(file.toPath(), StandardCharsets.UTF_8)).getAsJsonObject();
            activeId = root.has("active") && !root.get("active").isJsonNull()
                    ? root.get("active").getAsString() : "";
            // Absent means not activated: an upgrade must not come online by itself.
            activated = root.has("activated") && root.get("activated").getAsBoolean();
        } catch (Exception e) {
            LOGGER.warn("[minesystem] active.json unreadable: {}", e.toString());
        }
    }

    private void save() {
        try {
            JsonObject root = new JsonObject();
            root.addProperty("active", activeId);
            root.addProperty("activated", activated);
            Files.writeString(new File(saveDir, ACTIVE).toPath(), GSON.toJson(root), StandardCharsets.UTF_8);
        } catch (Exception e) {
            LOGGER.warn("[minesystem] active.json write failed: {}", e.toString());
        }
    }

    // ---- legacy migration --------------------------------------------------

    /**
     * Copies the pre-slot layout into {@code slot}: the global companion.json
     * (persona, affinity, affinity log) and the per-world journal/goals/chat and
     * quests files. Originals are kept, and an existing destination is never
     * overwritten, so running this twice cannot clobber a player's edits.
     */
    private void migrateLegacyState(CompanionSlot slot) {
        File base = baseDir;
        File legacyGlobal = new File(base, "companion.json");
        File legacyWorld = new File(new File(base, "worlds"), safeName(worldKey));
        File legacyQuests = new File(new File(base, "quests"), safeName(worldKey) + ".json");

        boolean any = false;
        boolean hasWorldData = new File(legacyWorld, "chat.jsonl").isFile()
                || new File(legacyWorld, "goals.json").isFile()
                || new File(legacyWorld, "journal.json").isFile() || legacyQuests.isFile();
        if (hasWorldData && legacyGlobal.isFile()) any |= mergeLegacyMeta(legacyGlobal, slot);
        if (legacyWorld.isDirectory()) {
            any |= copy(new File(legacyWorld, "chat.jsonl"), new File(slot.dir(), "chat.jsonl"));
            any |= copy(new File(legacyWorld, "goals.json"), new File(slot.dir(), "goals.json"));
            any |= copy(new File(legacyWorld, "journal.json"), new File(slot.dir(), "journal.json"));
        }
        if (legacyQuests.isFile()) any |= copy(legacyQuests, new File(slot.dir(), "quests.json"));
        if (any) {
            LOGGER.info("[minesystem] migrated legacy companion state into slot '{}' for world '{}'",
                    slot.id(), worldKey);
        }
    }

    /**
     * Folds the old global companion.json into the slot's own slot.json - the slot
     * file is the single source of truth, so leaving the old values in a sibling
     * file would make them invisible (and create a second persona/affinity home).
     */
    private boolean mergeLegacyMeta(File legacy, CompanionSlot slot) {
        try {
            JsonObject old = JsonParser.parseString(
                    Files.readString(legacy.toPath(), StandardCharsets.UTF_8)).getAsJsonObject();
            File meta = new File(slot.dir(), "slot.json");
            JsonObject root = meta.isFile()
                    ? JsonParser.parseString(Files.readString(meta.toPath(), StandardCharsets.UTF_8))
                            .getAsJsonObject()
                    : new JsonObject();
            for (String key : new String[] {
                    "persona", "affinity", "affinityLog", "affinityEventIds", "affinityRejectedEventIds", "affinitySourceMovements",
                    "conversationAffinityEvidence", "publishedAdviceEvidence",
                    "storyProgress", "lastProactiveJournalAt", "firstMeetingDone",
                    "lastAffinityReviewDay", "lastAffinityReviewEvidenceHash"}) {
                if (old.has(key)) root.add(key, old.get(key));
            }
            Files.writeString(meta.toPath(), GSON.toJson(root), StandardCharsets.UTF_8);
            return true;
        } catch (Exception e) {
            LOGGER.warn("[minesystem] could not migrate {}: {}", legacy, e.toString());
            return false;
        }
    }


    private static boolean copy(File from, File to) {
        if (!from.isFile() || to.exists()) return false;
        try {
            Files.copy(from.toPath(), to.toPath(), StandardCopyOption.COPY_ATTRIBUTES);
            return true;
        } catch (IOException e) {
            LOGGER.warn("[minesystem] could not migrate {}: {}", from, e.toString());
            return false;
        }
    }

    // ---- helpers -----------------------------------------------------------

    private String nextId() {
        int max = 0;
        for (CompanionSlot slot : slots) {
            if (slot.id().startsWith("s")) {
                try {
                    max = Math.max(max, Integer.parseInt(slot.id().substring(1)));
                } catch (NumberFormatException ignored) {
                    // Non-numeric ids do not participate in numbering.
                }
            }
        }
        return "s" + (max + 1);
    }

    private String nextDefaultName() {
        return DEFAULT_NAME + (slots.size() + 1);
    }

    /** Appends a counter until the name is not already taken. */
    private String uniqueName(String base) {
        String candidate = base;
        int suffix = 2;
        while (hasName(candidate)) candidate = base + " " + (suffix++);
        return candidate;
    }

    private boolean hasName(String name) {
        for (CompanionSlot slot : slots) {
            if (name.equals(slot.name())) return true;
        }
        return false;
    }

    private static void deleteTree(Path root) {
        if (root == null || !Files.exists(root)) return;
        try (var walk = Files.walk(root)) {
            walk.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException e) {
                    LOGGER.warn("[minesystem] could not delete {}: {}", path, e.toString());
                }
            });
        } catch (IOException e) {
            LOGGER.warn("[minesystem] could not walk {}: {}", root, e.toString());
        }
    }

    /** Mirrors the world-key sanitiser so old and new paths agree. */
    static String safeName(String key) {
        if (key == null || key.isBlank()) return "default";
        String trimmed = key.trim();
        String lower = trimmed.toLowerCase(java.util.Locale.ROOT);
        String safe = lower.replaceAll("[^a-z0-9._-]", "_");
        if (!safe.equals(lower)) {
            safe = safe + "-" + Integer.toHexString(trimmed.hashCode());
        }
        if (safe.length() > 96) {
            if (lower.startsWith("mp_") && lower.indexOf('@') >= 0) {
                // Player-scoped remote keys carry both world and player UUIDs and routinely exceed 96 chars;
                // retain a 64-bit SHA-256 tail inside the 96-char budget so different players never collide
                // while leaving all legacy singleplayer and pre-UUID remote directory names byte-identical.
                String suffix = "-" + shortSha256(trimmed);
                safe = safe.substring(0, 96 - suffix.length()) + suffix;
            } else {
                safe = safe.substring(0, 96);
            }
        }
        return safe.isBlank() ? "default" : safe;
    }

    private static String shortSha256(String value) {
        try {
            byte[] digest = java.security.MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(16);
            for (int i = 0; i < 8; i++) {
                hex.append(Character.forDigit((digest[i] >>> 4) & 0xf, 16));
                hex.append(Character.forDigit(digest[i] & 0xf, 16));
            }
            return hex.toString();
        } catch (java.security.NoSuchAlgorithmException impossible) {
            return Integer.toHexString(value.hashCode());
        }
    }
}
