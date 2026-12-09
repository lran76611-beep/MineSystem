package com.minesystem.compat.ftb;

import com.minesystem.conditions.Checks;
import com.minesystem.conditions.Targets;
import com.minesystem.goals.BaseGoal;
import com.minesystem.goals.GoalSet;
import com.minesystem.knowledge.ReceiptText;
import com.minesystem.tasks.Reward;
import com.google.gson.Gson;
import com.mojang.logging.LogUtils;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NumericTag;
import net.minecraft.nbt.Tag;
import net.minecraftforge.fml.loading.FMLPaths;
import org.slf4j.Logger;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * Reads a modpack's FTB Quests as a goal set.
 *
 * <p>Quests are the pack's <em>acceptance criteria</em>, which is exactly what a goal node is here:
 * a condition the player either meets or does not. So the pack's chapters become chapters of one
 * goal set, and its quests become the nodes of it. Tasks are then derived from those nodes by the
 * agent - not imported - because a task is the companion's concrete suggestion ("gather eight logs")
 * while the pack only ever stated what counts as done.
 *
 * <p>That split is why this writes {@code presets/goals/} and nothing else. An earlier version
 * imported the pack into the <em>task</em> layer, which made FTB's fixed list the thing the player
 * was handed; the pack's own list is the goal, and the tasks under it should be as varied as the
 * conversations that produce them.
 *
 * <p>Chapters are chapters rather than separate sets because a prerequisite may point across them -
 * 31 of one measured pack's 273 dependencies do - and a prerequisite can only be resolved within
 * the same set.
 *
 * <p>A chapter is read in two passes: everything is parsed first and every quest id indexed by the
 * chapter declaring it, then each dependency is resolved through that index. Prefixing a dependency
 * with the chapter being read (as this once did) turns a cross-chapter dependency into a reference
 * to a quest that does not exist, and an unresolvable reference does not block - so the affected
 * nodes unlock with no gating at all.
 */
public final class FtbImport {

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final Gson GSON = new Gson();
    /** Where FTB keeps a pack's quest definition, relative to the config directory. */
    public static final String SOURCE_DIR = "ftbquests/quests";
    /** The goal set id an imported pack appears under. */
    public static final String LINE_ID = "ftb";
    /** The output file, inside the goal sets folder. */
    public static final String OUTPUT = "ftb.json";
    /** Where goal sets are read from, relative to the config directory. */
    public static final String GOALS_DIR = "minesystem/presets/goals";

    private FtbImport() {
    }

    /** True when this pack actually ships FTB quests. */
    public static boolean available() {
        File chapters = chaptersFolder();
        File[] files = chapters.listFiles((d, name) -> name.toLowerCase().endsWith(".snbt"));
        return files != null && files.length > 0;
    }

    private static File chaptersFolder() {
        return new File(FMLPaths.CONFIGDIR.get().toFile(), SOURCE_DIR + "/chapters");
    }

    /** The folder imported goal sets are written to. */
    public static File outputFolder() {
        File dir = FMLPaths.CONFIGDIR.get().resolve(GOALS_DIR).toFile();
        if (!dir.isDirectory() && !dir.mkdirs()) {
            LOGGER.warn("[minesystem] cannot create goal folder {}", dir);
        }
        return dir;
    }

    /**
     * Imports the pack's quests if they are there and have changed.
     *
     * @return true when a goal set was written
     */
    public static boolean refresh() {
        try {
            if (!available()) return false;
            File chapters = chaptersFolder();
            // Resolve before the cache check: same-locale resource edits can change display text.
            GoalSet set = build(chapters.toPath());
            if (set == null || set.nodes.isEmpty()) return false;
            String hash = importHash(chapters.toPath(), FtbText.languageMark(), set);

            File out = new File(outputFolder(), OUTPUT);
            GoalSet existing = readExisting(out);
            if (existing != null && hash.equals(existing.importedHash)
                    && existing.nodes.stream().allMatch(g -> g.ftbQuestId != null && !g.ftbQuestId.isBlank())) return false;

            set.importedHash = hash;

            Files.writeString(out.toPath(), pretty(set), StandardCharsets.UTF_8);
            removeSupersededOutput();
            com.minesystem.goals.GoalRegistry.invalidate();
            LOGGER.info("[minesystem] imported {} quests in {} chapters from FTB Quests",
                    set.nodes.size(), set.chapters.size());
            return true;
        } catch (Throwable t) {
            // An import failure must never stop the game, or the player would lose the mod's own
            // goal sets to an unrelated file.
            LOGGER.warn("[minesystem] FTB import failed: {}", t.toString());
            return false;
        }
    }

    /**
     * Deletes the file an earlier version of this importer wrote.
     *
     * <p>Quests used to be imported into the task layer as {@code presets/quests/ftb.json}. That
     * design is gone - quests are the pack's acceptance criteria, so they import as goals and the
     * tasks under them are the agent's to propose - but the file it left behind is not inert: it is
     * still read as a quest line, so an updating player would keep a second, fixed copy of every
     * quest alongside the new goals. Removed rather than ignored, and only that exact name, because
     * anything else in that folder is a line somebody meant to have.
     */
    private static void removeSupersededOutput() {
        try {
            File stale = FMLPaths.CONFIGDIR.get()
                    .resolve("minesystem/presets/quests").resolve(OUTPUT).toFile();
            if (!stale.isFile()) return;
            if (stale.delete()) {
                com.minesystem.tasks.QuestLines.invalidate();
                LOGGER.info("[minesystem] removed the superseded quest import {}",
                        stale.getName());
            }
        } catch (Throwable t) {
            // A file we could not remove is a stale copy, not a reason to fail the import.
            LOGGER.warn("[minesystem] could not remove the superseded quest import: {}", t.toString());
        }
    }

    /** A digest of the source files: names, sizes and timestamps. */
    static String sourceHash(Path chapters) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        List<Path> files = new ArrayList<>();
        try (Stream<Path> listing = Files.list(chapters)) {
            listing.filter(p -> p.toString().toLowerCase().endsWith(".snbt")).forEach(files::add);
        }
        files.sort(Comparator.comparing(Path::toString));
        for (Path file : files) {
            digest.update(file.getFileName().toString().getBytes(StandardCharsets.UTF_8));
            digest.update(Long.toString(Files.size(file)).getBytes(StandardCharsets.UTF_8));
            digest.update(Long.toString(Files.getLastModifiedTime(file).toMillis())
                    .getBytes(StandardCharsets.UTF_8));
        }
        StringBuilder hex = new StringBuilder();
        for (byte b : digest.digest()) hex.append(String.format("%02x", b));
        return hex.toString();
    }

    /** Cache only relevant resolved text, not every translation in the game's language table. */
    static String importHash(Path chapters, String language) throws Exception {
        return importHash(chapters, language, build(chapters));
    }

    private static String importHash(Path chapters, String language, GoalSet resolved) throws Exception {
        List<String> display = new ArrayList<>();
        for (GoalSet.Chapter chapter : resolved.chapters) {
            display.add(chapter.title == null ? "" : chapter.title);
            display.add(chapter.desc == null ? "" : chapter.desc);
        }
        for (BaseGoal goal : resolved.nodes) {
            display.add(goal.title == null ? "" : goal.title);
            display.add(goal.desc == null ? "" : goal.desc);
            display.add(goal.information == null ? "" : goal.information);
            for (BaseGoal.Completion c : goal.conditions()) {
                if (c == null) continue;
                display.add((c.type == null ? "" : c.type) + "|"
                        + (c.target == null ? "" : c.target) + "|" + c.amount);
            }
        }
        byte[] content = GSON.toJson(display).getBytes(StandardCharsets.UTF_8);
        String textHash = java.util.HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
        return "readable-text-v7:" + sourceHash(chapters) + ":" + textHash + ":"
                + (language == null ? "" : language);
    }


    

    private static GoalSet readExisting(File file) {
        if (!file.isFile()) return null;
        try {
            return GSON.fromJson(Files.readString(file.toPath(), StandardCharsets.UTF_8), GoalSet.class);
        } catch (Exception e) {
            return null;
        }
    }

    private static String pretty(GoalSet set) {
        return new com.google.gson.GsonBuilder().setPrettyPrinting().disableHtmlEscaping()
                .create().toJson(set.toJson());
    }

    // ---- building ----------------------------------------------------------

    /** Reads every chapter file and turns the pack's quests into one goal set. */
    static GoalSet build(Path chapters) throws Exception {
        List<Path> files = new ArrayList<>();
        try (Stream<Path> listing = Files.list(chapters)) {
            listing.filter(p -> p.toString().toLowerCase().endsWith(".snbt")).forEach(files::add);
        }
        files.sort(Comparator.comparing(Path::toString));

        GoalSet set = new GoalSet();
        set.id = LINE_ID;
        set.title = "整合包任务（FTB 导入）";
        set.desc = "从 FTB Quests 读入的验收条件，按章节分组；随源文件变化重新生成。"
                + "任务是 AI 依据这些目标发布的，不在此固定。";
        set.requiresMod = List.of("ftbquests");

        int skipped = 0;
        FtbText text = FtbText.forPack(chapters);

        // Pass one: parse, and index every quest id by the chapter that declares it. The index is
        // what lets a dependency in one chapter name a quest in another.
        List<ChapterData> parsed = new ArrayList<>();
        Map<String, String> chapterOfId = new LinkedHashMap<>();
        for (Path file : files) {
            CompoundTag chapter = readSnbt(file);
            if (chapter == null) {
                skipped++;
                continue;
            }
            // The chapter's filename, not its title: FTB requires the field to match the file's own
            // name, and it is the only part guaranteed unique - two chapters may share a title.
            String key = chapter.contains("filename", Tag.TAG_STRING)
                    ? chapter.getString("filename") : "";
            if (key.isBlank()) {
                key = file.getFileName().toString().replaceAll("(?i)\\.snbt$", "");
            }
            String title = text.resolve(chapter.contains("title", Tag.TAG_STRING)
                    ? chapter.getString("title") : "");
            if (title.isBlank()) title = key;
            String chapterDesc = text.resolve(readableDescription(chapter));
            int order = chapter.contains("order_index", Tag.TAG_INT)
                    ? chapter.getInt("order_index") : parsed.size();
            parsed.add(new ChapterData(key, title, chapterDesc, order, chapter));

            ListTag quests = chapter.getList("quests", Tag.TAG_COMPOUND);
            for (int i = 0; i < quests.size(); i++) {
                String id = quests.getCompound(i).getString("id");
                if (id.isBlank()) continue;
                String previous = chapterOfId.put(id, key);
                if (previous != null) {
                    // FTB ids are globally unique; two chapters claiming one is a broken pack, and
                    // saying so beats letting the last one win in silence.
                    LOGGER.warn("[minesystem] quest id {} appears in both {} and {}",
                            id, previous, key);
                }
            }
        }

        // Pass two: map, resolving every dependency through that index.
        for (ChapterData data : parsed) {
            GoalSet.Chapter chapter = new GoalSet.Chapter(data.key(), data.title(), data.order());
            chapter.desc = data.desc();
            set.chapters.add(chapter);
            ListTag quests = data.tag().getList("quests", Tag.TAG_COMPOUND);
            for (int i = 0; i < quests.size(); i++) {
                BaseGoal goal = toGoal(quests.getCompound(i), data.key(), chapterOfId, text);
                if (goal == null) {
                    skipped++;
                    continue;
                }
                set.nodes.add(goal);
            }
        }
        if (skipped > 0) {
            LOGGER.info("[minesystem] FTB import skipped {} entr(ies) it could not read", skipped);
        }
        return set;
    }

    /** One parsed chapter: its key, display text, order, and contents. */
    private record ChapterData(String key, String title, String desc, int order, CompoundTag tag) {
    }
    /** Extracts only player-readable chapter description text. */
    private static String readableDescription(CompoundTag raw) {
        if (raw.contains("description", Tag.TAG_STRING)) return raw.getString("description").trim();
        ListTag description = raw.getList("description", Tag.TAG_STRING);
        List<String> lines = new ArrayList<>();
        for (int i = 0; i < description.size(); i++) {
            String line = description.getString(i).trim();
            if (!line.isBlank()) lines.add(line);
        }
        return String.join(" ", lines);
    }
    /**
     * Parses one SNBT file with our own reader.
     *
     * <p>Not the game's: FTB writes a compound's fields newline-separated with no commas, which
     * vanilla's parser rejects at the second field. See {@link Snbt}.
     */
    static CompoundTag readSnbt(Path file) {
        try {
            return Snbt.parse(Files.readString(file, StandardCharsets.UTF_8));
        } catch (Throwable t) {
            LOGGER.warn("[minesystem] cannot read {}: {}", file.getFileName(), t.toString());
            return null;
        }
    }

    /**
     * Turns one FTB quest into a goal node.
     *
     * @param chapterKey  the chapter's filename - what the ids are built from and which chapter the
     *                    node belongs to
     * @param chapterOfId which chapter declares each quest id, so a dependency can be resolved to
     *                    the quest it actually names - which may be in another chapter
     */
    static BaseGoal toGoal(CompoundTag raw, String chapterKey, Map<String, String> chapterOfId) {
        return toGoal(raw, chapterKey, chapterOfId, FtbText.LITERAL);
    }

    /** As above, with all player-facing quest text resolved through the pack's language. */
    static BaseGoal toGoal(CompoundTag raw, String chapterKey, Map<String, String> chapterOfId, FtbText text) {
        String id = raw.getString("id");
        if (id.isBlank()) return null;

        BaseGoal goal = new BaseGoal();
        String prefix = "ch" + sanitise(chapterKey) + "_";
        goal.id = prefix + id;
        goal.ftbQuestId = id;
        goal.chapter = chapterKey;
        if (raw.get("x") instanceof NumericTag coordinateX) goal.x = coordinateX.getAsDouble();
        if (raw.get("y") instanceof NumericTag coordinateY) goal.y = coordinateY.getAsDouble();

        String title = text.questTitle(raw.contains("title", Tag.TAG_STRING) ? raw.getString("title") : "",
                taskNames(raw.getList("tasks", Tag.TAG_COMPOUND)));
        goal.title = title.isBlank() ? ("任务 " + id) : title;

        List<String> lines = new ArrayList<>();
        String subtitle = text.resolve(raw.contains("subtitle", Tag.TAG_STRING) ? raw.getString("subtitle") : "");
        if (!subtitle.isBlank()) lines.add(subtitle);
        ListTag description = raw.getList("description", Tag.TAG_STRING);
        for (int i = 0; i < description.size(); i++) {
            String line = text.resolve(description.getString(i));
            if (!line.isBlank()) lines.add(line);
        }
        goal.desc = String.join(" ", lines).trim();

        ListTag dependencies = raw.getList("dependencies", Tag.TAG_STRING);
        for (int i = 0; i < dependencies.size(); i++) {
            String dep = dependencies.getString(i);
            if (dep.isBlank()) continue;
            // Resolved through the index, because a dependency names a quest by its own id and that
            // quest may be in another chapter. FTB does the same, looking the id up across the whole
            // quest file rather than within the chapter it happens to be reading.
            String home = chapterOfId == null ? null : chapterOfId.get(dep);
            if (home == null) {
                // The id names a quest this pack does not define. FTB drops such a dependency and so
                // does this: a reference to a quest that does not exist can never be satisfied, and
                // pretending it is met would unlock the node with no gating at all.
                LOGGER.info("[minesystem] FTB quest {} depends on undefined id {}; dropped",
                        id, dep);
                continue;
            }
            goal.requires.add("ch" + sanitise(home) + "_" + dep);
        }
        applyDependencyMode(raw, goal);

        // The quest's tasks are its acceptance criteria, so each one the engine can watch becomes a
        // condition, and ALL of them are required - which is what the pack meant by listing them.
        ListTag tasks = raw.getList("tasks", Tag.TAG_COMPOUND);
        List<String> unwatchable = new ArrayList<>();
        List<String> readableInformation = new ArrayList<>();
        List<String> ftbCheckmarkIds = new ArrayList<>();
        for (int i = 0; i < tasks.size(); i++) {
            CompoundTag task = tasks.getCompound(i);
            String originalType = task.getString("type");
            if (!originalType.isBlank() && !goal.originalConditionTypes.contains(originalType))
                goal.originalConditionTypes.add(originalType);
            ItemSpec requirement = itemSpec(task);
            if ("item".equals(originalType) && requirement != null) {
                for (String itemId : Targets.alternatives(requirement.id())) {
                    if (!goal.requirementItems.contains(itemId)) goal.requirementItems.add(itemId);
                }
            }

            if ("checkmark".equalsIgnoreCase(originalType)) {
                String taskId = task.contains("id", Tag.TAG_STRING) ? task.getString("id") : "";
                if (FtbStepBinding.normalizeId(taskId) != null) {
                    BaseGoal.Completion external = new BaseGoal.Completion();
                    external.type = com.minesystem.tasks.Step.FTB_TASK;
                    external.target = taskId;
                    external.amount = 1;
                    external.originalType = "checkmark";
                    goal.completions.add(external);
                    ftbCheckmarkIds.add(taskId);
                    readableInformation.add(ReceiptText.t("minesystem.ftb.import.checkmarkInfo", taskId));
                } else {
                    String readable = describeUnhandled(originalType, task);
                    unwatchable.add(readable);
                    readableInformation.add(readable);
                }
                continue;
            }

            BaseGoal.Completion condition = toCondition(task);
            if (condition != null && Checks.isDetected(condition.type)) {
                goal.completions.add(condition);
                readableInformation.add(originalType + " " + condition.target
                        + (condition.amount > 1 ? " x" + condition.amount : ""));
            } else {
                String readable = describeUnhandled(
                        task.contains("type", Tag.TAG_STRING) ? task.getString("type") : "", task);
                unwatchable.add(readable);
                readableInformation.add(readable);
            }
        }

        // What could not be watched is handed to the agent as guidance rather than turned into a
        // step of its own: the node is the pack's acceptance criterion, and the tasks for it are the
        // companion's to propose. Saying what the pack asked for is what lets it propose in earnest.
        List<String> hints = new ArrayList<>();
        if (raw.getBoolean("optional")) {
            goal.optional = Boolean.TRUE;
            hints.add(ReceiptText.t("minesystem.ftb.import.optional"));
        }
        if (!unwatchable.isEmpty()) {
            hints.add(ReceiptText.t("minesystem.ftb.import.unwatchable", String.join("；", unwatchable)));
        }
        if (!ftbCheckmarkIds.isEmpty()) {
            hints.add(ReceiptText.t("minesystem.ftb.import.checkmarkTasks",
                    String.join(",", ftbCheckmarkIds)));
        }
        if (FtbStepBinding.normalizeId(id) != null) {
            String binding = "{\"type\":\"ftb_quest\",\"target\":\"" + id
                    + "\",\"amount\":1,\"consume\":false}";
            hints.add(ReceiptText.t("minesystem.ftb.import.wholeQuestBinding", binding));
        }
        if (goal.completions.isEmpty()) {
            // Unknown conditions remain non-automatic; the FTB quest id may still offer a strict whole-quest binding.
            goal.completions.add(new BaseGoal.Completion());
            hints.add(ReceiptText.t("minesystem.ftb.import.manualGoal"));
        }
        goal.taskHints = String.join(" ", hints);

        ListTag rewards = raw.getList("rewards", Tag.TAG_COMPOUND);
        for (int i = 0; i < rewards.size(); i++) {
            CompoundTag sourceReward = rewards.getCompound(i);
            String rewardType = sourceReward.getString("type");
            ItemSpec item = itemSpec(sourceReward);
            if ("item".equals(rewardType) && item != null && !goal.rewardItems.contains(item.id()))
                goal.rewardItems.add(item.id());
            Reward reward = toReward(sourceReward, i);
            if (reward != null) {
                goal.rewards.add(reward);
                readableInformation.add(describeRewardInformation(sourceReward, reward, item));
            }
        }
        goal.information = String.join(" ", readableInformation).trim();
        return goal;
    }

    /** Each task's part in naming its quest: explicit task title, then item/creature target. */
    private static List<FtbText.TaskName> taskNames(ListTag tasks) {
        List<FtbText.TaskName> names = new ArrayList<>();
        for (int i = 0; i < tasks.size(); i++) {
            CompoundTag task = tasks.getCompound(i);
            String type = task.getString("type");
            String ownTitle = task.contains("title", Tag.TAG_STRING) ? task.getString("title") : "";
            String target = "";
            long amount = 1;
            if ("item".equals(type)) {
                ItemSpec item = itemSpec(task);
                if (item != null) {
                    target = item.id();
                    amount = item.count();
                }
            } else if ("kill".equals(type)) {
                target = task.getString("entity");
                amount = Math.max(1L, task.getLong("value"));
            }
            names.add(new FtbText.TaskName(type, ownTitle, target, amount));
        }
        return names;
    }

    private static void applyDependencyMode(CompoundTag raw, BaseGoal goal) {
        String mode = raw.contains("dependency_requirement", Tag.TAG_STRING)
                ? raw.getString("dependency_requirement") : "";
        int minRequired = raw.contains("min_required_dependencies", Tag.TAG_INT)
                ? raw.getInt("min_required_dependencies") : 0;
        boolean anyOne = "one_completed".equals(mode) || "one_started".equals(mode);
        if (anyOne) {
            goal.minRequired = 1;
        } else if (minRequired > 0) {
            goal.minRequired = minRequired;
        }
        if ("all_started".equals(mode) || "one_started".equals(mode)) {
            // We track completion, not "started", so a started-based gate is read as its completion
            // form. Noted because it is stricter than the pack intended.
            LOGGER.info("[minesystem] FTB quest {} gates on started; read as completed",
                    raw.getString("id"));
        }
    }

    /**
     * One FTB task as a completion condition, or null when it is not an item at all.
     *
     * <p>A condition rather than a step: the node is the goal, so what the pack asks for becomes
     * what completing it means.
     */
    static BaseGoal.Completion toCondition(CompoundTag task) {
        String type = task.contains("type", Tag.TAG_STRING) ? task.getString("type") : "";
        BaseGoal.Completion condition = new BaseGoal.Completion();

        switch (type) {
            case "item" -> {
                ItemSpec spec = itemSpec(task);
                if (spec == null) {
                    // Nothing readable, so the caller falls back to guidance - a guess here would
                    // quietly change what the pack asked for.
                    condition.type = "manual";
                    return condition;
                }
                condition.type = "collect";
                condition.target = spec.id();
                condition.amount = spec.count();
            }
            case "kill" -> {
                condition.type = "kill";
                condition.target = task.getString("entity");
                condition.amount = (int) Math.max(1L, task.getLong("value"));
            }
            case "dimension" -> {
                condition.type = "visit";
                condition.target = task.getString("dimension");
            }
            case "biome" -> {
                condition.type = "visit";
                // Prefixed, because a biome id and a dimension id look the same otherwise.
                condition.target = Targets.BIOME_PREFIX + task.getString("biome");
            }
            case "advancement" -> {
                condition.type = "advancement";
                String advancement = task.getString("advancement");
                String criterion = task.getString("criterion");
                condition.target = criterion.isBlank() ? advancement : advancement + "#" + criterion;
            }
            case "xp" -> {
                condition.type = "xp";
                condition.amount = (int) Math.max(1L, task.getLong("value"));
            }
            default -> {
                // Not watchable: reported to the agent as guidance instead.
                condition.type = "manual";
                condition.target = describeUnhandled(type, task);
            }
        }
        return condition;
    }

    /** An item id (or {@code #tag}) and how many the task wants. */
    record ItemSpec(String id, int count) {
    }

    /**
     * The item a task or reward refers to, as an id plus how many.
     *
     * <p>Two shapes, and both are common in real packs - measured in one: 448 string forms against
     * 337 object forms, so handling only one of them silently loses about half of a pack's items:
     *
     * <ul>
     *   <li>{@code item: "minecraft:apple"} - a bare id, the common case for a reward;</li>
     *   <li>{@code item: { Count: 7, id: "..." }} - a full item stack. Note {@code Count} with a
     *       capital C, and a {@code tag} field that is the stack's NBT (not an item tag).</li>
     * </ul>
     *
     * <p>A count can also sit beside the item on the task or reward, which is how one says "four of
     * these".
     */
    static ItemSpec itemSpec(CompoundTag holder) {
        if (holder == null || !holder.contains("item")) return null;
        byte type = holder.getTagType("item");

        if (type == Tag.TAG_STRING) {
            String id = holder.getString("item").trim();
            if (id.isBlank() || Targets.isFilterPlaceholder(id)) return null;
            return new ItemSpec(id, countBeside(holder));
        }
        if (type != Tag.TAG_COMPOUND) return null;

        CompoundTag item = holder.getCompound("item");
        int count = resolveItemCount(holder, item);
        String resolved = unwrapItemCompound(item, 0);
        if (resolved == null || resolved.isBlank()) return null;
        return new ItemSpec(resolved, count);
    }

    /**
     * Explicit task/reward {@code count} (e.g. {@code count: 8L}) takes precedence over the
     * serialized stack's {@code Count: 1}; otherwise the stack's own count is used.
     */
    private static int resolveItemCount(CompoundTag holder, CompoundTag item) {
        if (holder.contains("count", Tag.TAG_LONG) || holder.contains("count", Tag.TAG_INT)) {
            return countBeside(holder);
        }
        int count = 1;
        if (item.contains("Count", Tag.TAG_INT) || item.contains("Count", Tag.TAG_BYTE)) {
            count = item.getInt("Count");
        } else if (item.contains("count", Tag.TAG_INT) || item.contains("count", Tag.TAG_LONG)) {
            count = (int) Math.min(Integer.MAX_VALUE, item.getLong("count"));
        }
        return Math.max(1, count);
    }

    /**
     * Unwraps an FTB item stack compound into a watchable item id, {@code #tag}, or pipe-separated
     * {@code a|b} OR target. Returns {@code null} for unsupported filter placeholder items so they
     * never leak into conditions as "collect Tag Filter / OR Filter".
     */
    private static String unwrapItemCompound(CompoundTag item, int depth) {
        if (item == null || depth > 4) return null;
        String id = item.contains("id", Tag.TAG_STRING) ? item.getString("id").trim() : "";
        if (id.isBlank()) return null;
        // ftbquests:missing_item carries the original id, which is what the pack meant.
        if ("ftbquests:missing_item".equals(id)) {
            CompoundTag components = item.getCompound("components");
            String original = components.getString("ftbquests:missing_item").trim();
            if (original.isBlank()) return null;
            id = original;
        }
        if ("itemfilters:tag".equalsIgnoreCase(id)) {
            return extractFilterTag(item);
        }
        if ("itemfilters:or".equalsIgnoreCase(id)) {
            return extractOrFilter(item, depth);
        }
        if (Targets.isFilterPlaceholder(id)) {
            return null;
        }
        return id;
    }

    private static String extractFilterTag(CompoundTag item) {
        String raw = "";
        if (item.contains("tag", Tag.TAG_COMPOUND)) {
            CompoundTag tag = item.getCompound("tag");
            if (tag.contains("value", Tag.TAG_STRING)) raw = tag.getString("value").trim();
        }
        if (raw.isBlank() && item.contains("components", Tag.TAG_COMPOUND)) {
            CompoundTag comp = item.getCompound("components");
            if (comp.contains("itemfilters:tag", Tag.TAG_STRING)) raw = comp.getString("itemfilters:tag").trim();
            else if (comp.contains("value", Tag.TAG_STRING)) raw = comp.getString("value").trim();
        }
        if (raw.isBlank()) return null;
        if (raw.startsWith("#")) raw = raw.substring(1).trim();
        if (raw.isBlank() || !raw.matches("[a-z0-9_.-]+:[a-z0-9_./-]+")) return null;
        return "#" + raw;
    }

    private static String extractOrFilter(CompoundTag item, int depth) {
        if (!item.contains("tag", Tag.TAG_COMPOUND)) return null;
        CompoundTag tag = item.getCompound("tag");
        if (!tag.contains("items", Tag.TAG_LIST)) return null;
        ListTag entries = tag.getList("items", Tag.TAG_COMPOUND);
        if (entries.isEmpty()) return null;
        java.util.LinkedHashSet<String> choices = new java.util.LinkedHashSet<>();
        for (int i = 0; i < entries.size(); i++) {
            String sub = unwrapItemCompound(entries.getCompound(i), depth + 1);
            if (sub == null || sub.isBlank()) {
                // Any branch that cannot be represented statically must not be silently dropped.
                return null;
            }
            for (String alt : Targets.alternatives(sub)) choices.add(alt);
        }
        return choices.isEmpty() ? null : String.join("|", choices);
    }

    /** A count stated on the object holding the item, if any. */
    private static int countBeside(CompoundTag holder) {
        if (holder.contains("count", Tag.TAG_LONG)) {
            return (int) Math.max(1L, Math.min(Integer.MAX_VALUE, holder.getLong("count")));
        }
        if (holder.contains("count", Tag.TAG_INT)) {
            return Math.max(1, holder.getInt("count"));
        }
        return 1;
    }

    /** One FTB reward as a reward of ours. */
    static Reward toReward(CompoundTag reward, int index) {
        String type = reward.contains("type", Tag.TAG_STRING) ? reward.getString("type") : "";
        String id = "r" + (index + 1);
        String sourceId = reward.getString("id");

        switch (type) {
            case "item" -> {
                ItemSpec spec = itemSpec(reward);
                if (spec == null) return null;
                Reward out = new Reward(id, Reward.ITEM, spec.id(), spec.count(), "");
                out.sourceId = sourceId;
                return out;
            }
            case "xp" -> {
                Reward out = new Reward(id, Reward.XP, "",
                        Math.max(1, reward.getInt("xp")), "");
                out.sourceId = sourceId;
                return out;
            }
            case "xp_levels" -> {
                Reward out = new Reward(id, Reward.XP_LEVELS, "",
                        Math.max(1, reward.getInt("xp_levels")), "");
                out.sourceId = sourceId;
                return out;
            }
            case "command" -> {
                String command = reward.getString("command");
                if (command.isBlank()) return null;
                Reward out = new Reward(id, Reward.COMMAND, command, 1, "");
                out.permissionLevel = reward.contains("permission_level", Tag.TAG_INT)
                        ? reward.getInt("permission_level") : 2;
                out.sourceId = sourceId;
                return out;
            }
            case "toast" -> {
                String description = reward.getString("description");
                Reward out = new Reward(id, Reward.TEXT, "", 1,
                        description.isBlank() ? "一条提示" : description);
                out.sourceId = sourceId;
                return out;
            }
            default -> {
                // Reward tables, random and loot rewards, stages and custom handlers are not
                // something this mod can pay out. They arrive as a line naming what was owed, so the
                // player is told rather than quietly short-changed.
                Reward out = new Reward(id, Reward.TEXT, "", 1,
                        describeUnhandledReward(type, reward));
                out.sourceId = sourceId;
                return out;
            }
        }
    }

    private static int requestAmount(CompoundTag task) {
        for (String key : new String[]{"value", "amount", "count", "timer"}) {
            if (task.contains(key, Tag.TAG_LONG)) return (int) Math.max(1L, task.getLong(key));
            if (task.contains(key, Tag.TAG_INT)) return Math.max(1, task.getInt(key));
        }
        return 1;
    }

    /** A readable form of a task this mod cannot detect. */
    static String describeUnhandled(String type, CompoundTag task) {
        String detail = switch (type) {
            case "item" -> describeUnhandledItemFilter(task);
            case "stat" -> "统计 " + task.getString("stat");
            case "location" -> "前往 " + task.getString("dimension") + " 的坐标 "
                    + java.util.Arrays.toString(task.getIntArray("position"));
            case "structure" -> "找到结构 " + task.getString("structure");
            case "fluid" -> "获取流体 " + task.getString("fluid") + " x" + task.getLong("amount");
            case "observation" -> "观察 " + task.getString("to_observe");
            case "checkmark" -> ReceiptText.t("minesystem.ftb.import.checkmarkInvalid");
            case "stage" -> "游戏阶段 " + task.getString("stage");
            case "energy" -> "能量 " + task.getLong("value");
            default -> describeUnknownTask(type, task);
        };
        int amount = requestAmount(task);
        return amount > 1 ? detail + " x" + amount : detail;
    }

    private static String describeUnhandledItemFilter(CompoundTag task) {
        if (task != null && task.contains("item", Tag.TAG_COMPOUND)) {
            CompoundTag item = task.getCompound("item");
            String id = item.contains("id", Tag.TAG_STRING) ? item.getString("id").trim() : "";
            String value = item.contains("tag", Tag.TAG_COMPOUND) && item.getCompound("tag").contains("value", Tag.TAG_STRING)
                    ? item.getCompound("tag").getString("value").trim() : "";
            if ("itemfilters:mod".equalsIgnoreCase(id) && !value.isBlank()) {
                return "来自模组 " + value + " 的物品（请在 FTB 任务书查看）";
            }
            if ("itemfilters:id_regex".equalsIgnoreCase(id) && !value.isBlank()) {
                return "符合匹配规则 " + value + " 的物品（请在 FTB 任务书查看）";
            }
            if (Targets.isFilterPlaceholder(id)) {
                return "符合筛选条件的物品（请在 FTB 任务书查看）";
            }
        }
        return describeUnknownTask("item", task);
    }

    private static String describeUnhandledReward(String type, CompoundTag reward) {
        return switch (type) {
            case "choice" -> "从奖励表中选一个（需在 FTB 中领取）";
            case "random" -> "奖励表随机奖励（需在 FTB 中领取）";
            case "all_table" -> "奖励表的全部奖励（需在 FTB 中领取）";
            case "loot" -> "战利品表奖励（需在 FTB 中领取）";
            case "advancement" -> "进度奖励 " + reward.getString("advancement");
            case "stage" -> "游戏阶段奖励 " + reward.getString("stage");
            case "custom" -> "脚本奖励（需整合包自行处理）";
            default -> type.isBlank() ? "未知奖励" : type + " 奖励";
        };
    }
    /** Safe extra description for unfamiliar task kinds: scalar identifiers only, never payloads. */
    private static String describeUnknownTask(String type, CompoundTag task) {
        List<String> fields = new ArrayList<>();
        for (String key : new String[]{"target", "item", "fluid", "entity", "dimension", "biome",
                "structure", "stat", "stage", "advancement", "criterion", "to_observe", "name",
                "description", "value", "amount", "count"}) {
            if (task.contains(key, Tag.TAG_STRING)) {
                String value = task.getString(key).trim();
                if (!value.isBlank()) fields.add(value);
            } else if (task.get(key) instanceof NumericTag number) {
                fields.add(key + " " + number.getAsString());
            }
        }
        String detail = (type.isBlank() ? "未知" : type) + " 要求";
        return fields.isEmpty() ? detail : detail + " " + String.join(" ", fields);
    }

    /** Readable reward metadata; command strings and opaque payloads are deliberately excluded. */
    private static String describeRewardInformation(CompoundTag source, Reward reward, ItemSpec item) {
        String type = source.getString("type");
        List<String> fields = new ArrayList<>();
        fields.add(type.isBlank() ? "未知奖励" : type + " reward");
        if (item != null) fields.add(item.id());
        String targetKey = switch (type) {
            case "advancement" -> "advancement";
            case "stage" -> "stage";
            case "choice", "random", "all_table", "loot" -> "table_id";
            default -> "";
        };
        if (!targetKey.isBlank() && source.contains(targetKey, Tag.TAG_STRING)
                && !source.getString(targetKey).isBlank()) fields.add(source.getString(targetKey));
        if (!"command".equals(type) && reward.note != null && !reward.note.isBlank())
            fields.add(reward.note);
        return String.join(" ", fields);
    }

    /** Keeps a chapter name usable inside an id. */
    private static String sanitise(String name) {
        if (name == null || name.isBlank()) return "chapter";
        StringBuilder out = new StringBuilder();
        for (char c : name.toLowerCase().toCharArray()) {
            if (Character.isLetterOrDigit(c) || c == '_') out.append(c);
            else if (out.length() > 0 && out.charAt(out.length() - 1) != '_') out.append('_');
        }
        return out.length() == 0 ? "chapter" : out.toString();
    }

    /** Chapter file names, for diagnostics. */
    public static Map<String, Long> sources() {
        Map<String, Long> found = new LinkedHashMap<>();
        File[] files = chaptersFolder().listFiles((d, name) -> name.toLowerCase().endsWith(".snbt"));
        if (files == null) return found;
        for (File file : files) found.put(file.getName(), file.length());
        return found;
    }
}