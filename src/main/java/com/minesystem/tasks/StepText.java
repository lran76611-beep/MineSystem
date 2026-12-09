package com.minesystem.tasks;

import com.minesystem.goals.BaseGoal;
import com.minesystem.knowledge.ReceiptText;

import java.util.Locale;
import java.util.function.BiFunction;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A quest step as the player reads it, in the game's language: the target's display name instead of its
 * registry id, the action word from the language files, and the step's own description with any ids in it
 * swapped for names too.
 *
 * <p>{@link StepPresentation} stays as it is: its {@code [type] … id} form is what the model reads in tool
 * receipts and quest summaries, where the exact id matters. This class is only for the HUD card and the
 * quest page. Names come from the loaded registries and language table; anything that cannot be resolved
 * (tests, an unknown mod id) is shown as written rather than guessed.
 */
public final class StepText {
    /** Namespaced ids and #tags in prose; keep the leading # so tag presentation is not lost. */
    private static final Pattern ID = Pattern.compile("(?<![a-z0-9_.-])#?[a-z0-9_.-]+:[a-z0-9_./-]+\\b");

    private StepText() { }

    /** The action word for a step kind ("收集" / "Collect"); the manual word for kinds without one. */
    public static String action(String type) {
        String kind = type == null ? "" : type.trim().toLowerCase(Locale.ROOT);
        return switch (kind) {
            case Step.COLLECT, Step.CRAFT, Step.SMELT, Step.VISIT, Step.KILL, Step.PLACE, Step.ADVANCEMENT, Step.XP ->
                    ReceiptText.t("minesystem.hud.task.verb." + kind);
            case Step.FTB_TASK -> ReceiptText.t("minesystem.goals.condition.ftbTaskPlayer");
            case Step.FTB_QUEST -> ReceiptText.t("minesystem.goals.condition.ftbQuestPlayer");
            default -> ReceiptText.t("minesystem.task.step.manual");
        };
    }

    /** Whether {@link #action} has a word of its own for this kind (custom and chat steps have none). */
    public static boolean hasAction(String type) {
        String kind = type == null ? "" : type.trim().toLowerCase(Locale.ROOT);
        return switch (kind) {
            case Step.COLLECT, Step.CRAFT, Step.SMELT, Step.VISIT, Step.KILL, Step.PLACE, Step.ADVANCEMENT, Step.XP -> true;
            default -> false;
        };
    }

    /** The step as one line: "收集 余烬之灯 ×2", or its description with the concrete target after a dash. */
    public static String line(Step step) {
        if (step == null) return "";
        return line(step.type, step.target, step.amount, step.desc);
    }

    /** Resolved display metadata for a {@code #tag} target: localized label or representative item examples. */
    record TagDisplay(String localizedName, java.util.List<String> examples, boolean hasMore, boolean registryChecked) {
        static final TagDisplay NONE = new TagDisplay(null, java.util.List.of(), false, false);
    }

    /** Production line using registries and the live game language. */
    public static String line(String type, String target, int amount, String description) {
        return line(type, target, amount, description, StepText::resolveRegistered, StepText::resolveTag);
    }

    /** Pure seam for deterministic tests and callers without an initialized Minecraft registry. */
    static String line(String type, String target, int amount, String description,
                       BiFunction<String, String, String> lookup) {
        return line(type, target, amount, description, lookup, null);
    }

    static String line(String type, String target, int amount, String description,
                       BiFunction<String, String, String> lookup,
                       BiFunction<String, String, TagDisplay> tagLookup) {
        String kind = type == null ? "" : type.trim().toLowerCase(Locale.ROOT);
        String concrete = concrete(kind, target, amount, lookup, tagLookup);
        String prose = names(description == null ? "" : description.trim(), lookup, tagLookup);
        if (prose.isEmpty()) return concrete.isEmpty() ? action(kind) : concrete;
        String name = target == null || target.isBlank() ? "" : name(kind, target.trim(), lookup, tagLookup);
        if (concrete.isEmpty() || prose.equals(concrete) || (!name.isEmpty() && prose.contains(name))) return prose;
        return ReceiptText.t("minesystem.task.step.withTarget", prose, concrete);
    }

    /**
     * Like {@link #line(Step)} but at most {@code limit} code points: when it is too long the description is
     * shortened (with an ellipsis) and the concrete "收集 X ×N" part is kept whole.
     */
    public static String line(Step step, int limit) {
        String full = line(step);
        if (step == null || full.codePointCount(0, full.length()) <= limit) return full;
        String kind = step.type == null ? "" : step.type.trim().toLowerCase(Locale.ROOT);
        String concrete = concrete(kind, step.target, step.amount);
        String prose = names(step.desc == null ? "" : step.desc.trim(), StepText::resolveRegistered, StepText::resolveTag);
        if (concrete.isEmpty() || prose.isEmpty()) return full;
        String sample = ReceiptText.t("minesystem.task.step.withTarget", "", concrete);
        int room = limit - sample.codePointCount(0, sample.length());
        if (room < 6) return full;
        String cut = prose.codePointCount(0, prose.length()) <= room ? prose
                : prose.substring(0, prose.offsetByCodePoints(0, room - 1)) + "…";
        return ReceiptText.t("minesystem.task.step.withTarget", cut, concrete);
    }

    /** The action and its target with the amount; empty without a target, except for XP steps. */
    static String concrete(String kind, String target, int amount) {
        return concrete(kind, target, amount, StepText::resolveRegistered, StepText::resolveTag);
    }

    private static String concrete(String kind, String target, int amount,
                                   BiFunction<String, String, String> lookup,
                                   BiFunction<String, String, TagDisplay> tagLookup) {
        int count = Math.max(1, amount);
        if (Step.XP.equals(kind)) return ReceiptText.t("minesystem.task.step.xp", count);
        if (target == null || target.isBlank()) return "";
        // An FTB target is a raw task id for the server to match; it means nothing to the player.
        if (isFtb(kind)) return "";
        String name = name(kind, target.trim(), lookup, tagLookup);
        boolean countable = Step.COLLECT.equals(kind) || Step.CRAFT.equals(kind) || Step.SMELT.equals(kind)
                || Step.KILL.equals(kind) || Step.PLACE.equals(kind);
        String thing = countable && count > 1 ? ReceiptText.t("minesystem.task.step.amount", name, count) : name;
        return hasAction(kind) ? action(kind) + " " + thing : thing;
    }

    /**
     * What the step concretely needs, in the player's words: the action, the target's display name and
     * the amount - even when the step's own description only hints at the item ("… 全丢熔炉烧成铜锭 …").
     *
     * <p>An FTB step carries a raw quest or task id rather than an item, so its requirement is the
     * resolved goal's own conditions; an unknown goal yields nothing rather than an id.
     */
    public static String requirement(Step step) {
        return requirement(step, null);
    }

    /** {@link #requirement(Step)} with the goal node the step belongs to, which an FTB step needs. */
    public static String requirement(Step step, BaseGoal goal) {
        if (step == null) return "";
        return requirement(step.type, step.target, step.amount, goal, StepText::resolveRegistered, StepText::resolveTag);
    }

    /** Pure seam for deterministic tests and callers without an initialized Minecraft registry. */
    static String requirement(String type, String target, int amount, BaseGoal goal,
                              BiFunction<String, String, String> lookup) {
        return requirement(type, target, amount, goal, lookup, null);
    }

    static String requirement(String type, String target, int amount, BaseGoal goal,
                              BiFunction<String, String, String> lookup,
                              BiFunction<String, String, TagDisplay> tagLookup) {
        String kind = type == null ? "" : type.trim().toLowerCase(Locale.ROOT);
        if (!isFtb(kind)) return concrete(kind, target, amount, lookup, tagLookup);
        return goalRequirement(goal, lookup, tagLookup);
    }

    /** How many of a goal's conditions are spelled out before the rest become an ellipsis. */
    private static final int REQUIREMENT_CONDITION_LIMIT = 4;
    /** What stands between requirements that must all be met. */
    private static final String REQUIREMENT_SEPARATOR = "、";

    /** The goal's own conditions in the step's words; empty without a goal or words for its conditions. */
    private static String goalRequirement(BaseGoal goal, BiFunction<String, String, String> lookup,
                                          BiFunction<String, String, TagDisplay> tagLookup) {
        if (goal == null) return "";
        java.util.LinkedHashSet<String> parts = new java.util.LinkedHashSet<>();
        for (BaseGoal.Completion condition : goal.conditions()) {
            if (condition == null) continue;
            String kind = condition.type == null ? "" : condition.type.trim().toLowerCase(Locale.ROOT);
            // Manual and FTB conditions have no player-facing words of their own, and an id is not one.
            if (!hasAction(kind)) continue;
            String text = concrete(kind, condition.target, condition.amount, lookup, tagLookup);
            if (!text.isBlank()) parts.add(text);
        }
        if (parts.isEmpty()) return "";
        StringBuilder line = new StringBuilder();
        int shown = 0;
        for (String part : parts) {
            if (shown == REQUIREMENT_CONDITION_LIMIT) { line.append('…'); break; }
            if (shown > 0) line.append(REQUIREMENT_SEPARATOR);
            line.append(part);
            shown++;
        }
        return line.toString();
    }

    /** The step's own prose description with registry ids replaced by display names, or empty if blank. */
    public static String prose(Step step) {
        if (step == null || step.desc == null || step.desc.isBlank()) return "";
        return names(step.desc.trim(), StepText::resolveRegistered, StepText::resolveTag);
    }

    /** Whether this step requires clicking to confirm in the FTB quest book. */
    public static boolean requiresConfirm(Step step) {
        return step != null && com.minesystem.compat.ftb.FtbStepBinding.isConfirmationStep(step);
    }

    /** Short badge label for a confirmation step ("待确认" / "已确认"). */
    public static String confirmBadge(boolean done) {
        return ReceiptText.t(done ? "minesystem.task.step.confirmed" : "minesystem.task.step.confirm");
    }

    /**
     * Structured fixed field showing which chapter and quest a confirmation step belongs to, e.g.
     * "任务书 · 章节名 / 任务名". Returns empty when the step is not a confirmation step or has no
     * resolved title (never leaks raw hex ids).
     */
    public static String ftbLocation(Step step, com.minesystem.goals.GoalSet set, BaseGoal goal) {
        if (!requiresConfirm(step)) return "";
        BaseGoal resolved = goal;
        if (resolved == null && set != null) {
            resolved = com.minesystem.compat.ftb.FtbStepBinding.resolveGoalForStep(null, step, set);
        }
        if (resolved == null) return "";
        String goalTitle = resolved.title == null ? "" : resolved.title.trim();
        String chapterTitle = "";
        if (set != null && resolved.chapter != null && !resolved.chapter.isBlank()) {
            com.minesystem.goals.GoalSet.Chapter chapter = set.chapter(resolved.chapter);
            if (chapter != null && chapter.title != null) chapterTitle = chapter.title.trim();
        }
        if (!chapterTitle.isEmpty() && !goalTitle.isEmpty()) {
            return ReceiptText.t("minesystem.task.step.ftbLocation", chapterTitle, goalTitle);
        }
        if (!goalTitle.isEmpty()) {
            return ReceiptText.t("minesystem.task.step.ftbLocationNoChapter", goalTitle);
        }
        if (!chapterTitle.isEmpty()) {
            return ReceiptText.t("minesystem.task.step.ftbLocationNoChapter", chapterTitle);
        }
        return "";
    }

    /** Whether the kind is an FTB Quests binding, whose target is a raw quest or task id. */
    public static boolean isFtb(String type) {
        String kind = type == null ? "" : type.trim().toLowerCase(Locale.ROOT);
        return Step.FTB_TASK.equals(kind) || Step.FTB_QUEST.equals(kind);
    }

    /** Every namespaced id or tag in {@code text} replaced by its display name where one is known. */
    public static String names(String text) {
        return names(text, StepText::resolveRegistered, StepText::resolveTag);
    }

    static String names(String text, BiFunction<String, String, String> lookup) {
        return names(text, lookup, null);
    }

    static String names(String text, BiFunction<String, String, String> lookup,
                        BiFunction<String, String, TagDisplay> tagLookup) {
        if (text == null || text.isEmpty() || text.indexOf(':') < 0) return text == null ? "" : text;
        Matcher matcher = ID.matcher(text);
        StringBuilder out = new StringBuilder();
        while (matcher.find()) matcher.appendReplacement(out,
                Matcher.quoteReplacement(name("", matcher.group(), lookup, tagLookup)));
        matcher.appendTail(out);
        return out.toString();
    }

    /** A target's display name: OR lists, localized or example-backed #tags, special mob targets, then registry names. */
    public static String name(String kind, String target) {
        return name(kind, target, StepText::resolveRegistered, StepText::resolveTag);
    }

    static String name(String kind, String target, BiFunction<String, String, String> lookup) {
        return name(kind, target, lookup, null);
    }

    static String name(String kind, String target, BiFunction<String, String, String> lookup,
                       BiFunction<String, String, TagDisplay> tagLookup) {
        if (target == null || target.isBlank()) return "";
        String spec = target.trim();
        if (spec.indexOf('|') >= 0) {
            java.util.LinkedHashSet<String> choices = new java.util.LinkedHashSet<>();
            for (String alt : com.minesystem.conditions.Targets.alternatives(spec)) {
                String label = name(kind, alt, lookup, tagLookup);
                if (!label.isBlank()) choices.add(label);
            }
            if (choices.isEmpty()) return "";
            java.util.List<String> list = new java.util.ArrayList<>(choices);
            if (list.size() == 1) return list.get(0);
            if (list.size() <= 3) {
                return String.join(ReceiptText.t("minesystem.task.target.orSep"), list);
            }
            String firstTwo = list.get(0) + ReceiptText.t("minesystem.goals.listSeparator") + list.get(1);
            return ReceiptText.t("minesystem.task.target.orMany", firstTwo, list.size());
        }
        if ("any_hostile".equalsIgnoreCase(spec)) return ReceiptText.t("minesystem.task.target.anyHostile");
        if ("any".equalsIgnoreCase(spec)) return ReceiptText.t("minesystem.task.target.any");
        if (com.minesystem.conditions.Targets.isFilterPlaceholder(spec)) {
            return ReceiptText.t("minesystem.task.target.filterSeeFtb");
        }
        if (spec.startsWith("#")) {
            return formatTagName(kind == null ? "" : kind, spec, tagLookup);
        }
        String found = lookup == null ? null : lookup.apply(kind == null ? "" : kind, spec);
        return found == null || found.isBlank() ? spec : found;
    }

    private static String formatTagName(String kind, String spec, BiFunction<String, String, TagDisplay> tagLookup) {
        String tag = spec.substring(1).trim();
        int colon = tag.indexOf(':');
        String slug = colon < 0 ? tag : tag.substring(colon + 1);
        TagDisplay resolved = tagLookup == null ? TagDisplay.NONE : tagLookup.apply(kind, spec);
        if (resolved != null && resolved.localizedName() != null && !resolved.localizedName().isBlank()) {
            return ReceiptText.t("minesystem.task.target.tag", resolved.localizedName());
        }
        if (resolved != null && resolved.examples() != null && !resolved.examples().isEmpty()) {
            String sep = ReceiptText.t("minesystem.goals.listSeparator");
            java.util.List<String> shown = resolved.examples().size() > 2
                    ? resolved.examples().subList(0, 2) : resolved.examples();
            String joined = String.join(sep, shown);
            boolean more = resolved.hasMore() || resolved.examples().size() > 2;
            return ReceiptText.t(more ? "minesystem.task.target.tagExamplesMore"
                    : "minesystem.task.target.tagExamples", joined);
        }
        if (resolved != null && resolved.registryChecked()) {
            return ReceiptText.t("minesystem.task.target.tagSeeFtb", slug);
        }
        return ReceiptText.t("minesystem.task.target.tag", slug);
    }

    private static final int TAG_EXAMPLE_LIMIT = 2;

    /**
     * Resolves a {@code #namespace:path} tag in three tiers:
     * <ol>
     *   <li>Standard Minecraft/Forge/modpack language key ({@code tag.item.ns.path} / {@code tag.ns.path});</li>
     *   <li>Built-in common tag dictionary ({@code minesystem.tag.*});</li>
     *   <li>Live registry item examples (up to 2) + prompt to check details in the FTB quest book.</li>
     * </ol>
     */
    private static TagDisplay resolveTag(String kind, String spec) {
        if (spec == null || !spec.startsWith("#")) return TagDisplay.NONE;
        String raw = spec.substring(1).trim();
        net.minecraft.resources.ResourceLocation tagId = net.minecraft.resources.ResourceLocation.tryParse(raw);
        if (tagId == null) return TagDisplay.NONE;

        String dotPath = tagId.getPath().replace('/', '.');
        String seg = Step.KILL.equals(kind) ? "entity_type" : Step.PLACE.equals(kind) ? "block" : "item";
        String liveLang = translated("tag." + seg + "." + tagId.getNamespace() + "." + dotPath);
        if (liveLang == null) liveLang = translated("tag." + tagId.getNamespace() + "." + dotPath);
        if (liveLang != null && !liveLang.isBlank()) {
            return new TagDisplay(liveLang, java.util.List.of(), false, false);
        }

        String dict = bundledTagWord("minesystem.tag." + tagId.getNamespace() + "." + dotPath);
        if (dict == null) dict = bundledTagWord("minesystem.tag." + dotPath);
        if (dict != null && !dict.isBlank()) {
            return new TagDisplay(dict, java.util.List.of(), false, false);
        }

        if (!isLiveTagRegistryReady()) return TagDisplay.NONE;
        return lookupTagExamples(kind, tagId);
    }

    private static String bundledTagWord(String key) {
        String live = translated(key);
        if (live != null && !live.isBlank()) return live;
        String fallback = ReceiptText.t(key);
        return fallback != null && !fallback.isBlank() && !fallback.equals(key) ? fallback : null;
    }

    /** Server- and client-safe formatting for item/tag/OR targets using caller-supplied single-item lookup. */
    public static String formatItemTarget(String target, java.util.function.Function<String, String> singleItemLookup) {
        return name(Step.COLLECT, target, (k, s) -> singleItemLookup == null ? null : singleItemLookup.apply(s),
                StepText::resolveTag);
    }

    private static boolean isLiveTagRegistryReady() {
        try {
            if (net.minecraftforge.fml.loading.FMLEnvironment.dist == net.minecraftforge.api.distmarker.Dist.DEDICATED_SERVER) {
                return true;
            }
            if (net.minecraftforge.fml.loading.FMLEnvironment.dist == net.minecraftforge.api.distmarker.Dist.CLIENT) {
                return ClientWorldCheck.ready();
            }
        } catch (Throwable unavailable) {
            return false;
        }
        return false;
    }

    private static final class ClientWorldCheck {
        private static boolean ready() {
            try {
                net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
                return mc != null && mc.level != null;
            } catch (Throwable unavailable) {
                return false;
            }
        }
    }

    private static TagDisplay lookupTagExamples(String kind, net.minecraft.resources.ResourceLocation tagId) {
        java.util.LinkedHashSet<String> examples = new java.util.LinkedHashSet<>();
        boolean hasMore = false;
        try {
            if (Step.KILL.equals(kind)) {
                var tag = net.minecraft.tags.TagKey.create(net.minecraft.core.registries.Registries.ENTITY_TYPE, tagId);
                var named = net.minecraft.core.registries.BuiltInRegistries.ENTITY_TYPE.getTag(tag);
                if (named.isPresent()) {
                    for (var holder : named.get()) {
                        String label = holder.value().getDescription().getString();
                        if (label == null || label.isBlank()) continue;
                        if (examples.size() >= TAG_EXAMPLE_LIMIT) {
                            if (!examples.contains(label)) { hasMore = true; break; }
                        } else {
                            examples.add(label);
                        }
                    }
                }
            } else if (Step.PLACE.equals(kind)) {
                var tag = net.minecraft.tags.TagKey.create(net.minecraft.core.registries.Registries.BLOCK, tagId);
                var named = net.minecraft.core.registries.BuiltInRegistries.BLOCK.getTag(tag);
                if (named.isPresent()) {
                    for (var holder : named.get()) {
                        String label = net.minecraft.network.chat.Component.translatable(holder.value().getDescriptionId()).getString();
                        if (label == null || label.isBlank()) continue;
                        if (examples.size() >= TAG_EXAMPLE_LIMIT) {
                            if (!examples.contains(label)) { hasMore = true; break; }
                        } else {
                            examples.add(label);
                        }
                    }
                }
            } else {
                var tag = net.minecraft.tags.TagKey.create(net.minecraft.core.registries.Registries.ITEM, tagId);
                var named = net.minecraft.core.registries.BuiltInRegistries.ITEM.getTag(tag);
                if (named.isPresent()) {
                    for (var holder : named.get()) {
                        net.minecraft.world.item.Item item = holder.value();
                        if (item == null || item == net.minecraft.world.item.Items.AIR) continue;
                        net.minecraft.resources.ResourceLocation itemId = net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(item);
                        if (itemId != null && com.minesystem.conditions.Targets.isFilterPlaceholder(itemId.toString())) continue;
                        String label = itemName(item);
                        if (label == null || label.isBlank()) continue;
                        if (examples.size() >= TAG_EXAMPLE_LIMIT) {
                            if (!examples.contains(label)) { hasMore = true; break; }
                        } else {
                            examples.add(label);
                        }
                    }
                }
            }
        } catch (Throwable unavailable) {
            return TagDisplay.NONE;
        }
        return new TagDisplay(null, new java.util.ArrayList<>(examples), hasMore, true);
    }

    private static String resolveRegistered(String kind, String spec) {
        // The pure/model side and headless UI tests run without a client world or initialized registries.
        // Registry lookup is meaningful only after a client world has installed the live registries.
        net.minecraft.client.Minecraft minecraft = net.minecraft.client.Minecraft.getInstance();
        if (minecraft == null || minecraft.level == null) return null;
        net.minecraft.resources.ResourceLocation id = net.minecraft.resources.ResourceLocation.tryParse(spec);
        if (id == null) return null;
        if (Step.ADVANCEMENT.equals(kind)) {
            String title = advancementTitle(minecraft, id);
            if (title != null) return title;
        }
        // Killing objectives must prefer the entity even when an item shares the same registry id.
        if (Step.KILL.equals(kind)) {
            String entity = entity(id);
            if (entity != null) return entity;
        }
        if (Step.VISIT.equals(kind)) {
            String biome = translated("biome." + id.getNamespace() + "." + id.getPath());
            if (biome != null) return biome;
        }
        net.minecraft.world.item.Item item = net.minecraftforge.registries.ForgeRegistries.ITEMS.getValue(id);
        if (item != null && item != net.minecraft.world.item.Items.AIR)
            return itemName(item);
        net.minecraft.world.level.block.Block block = net.minecraftforge.registries.ForgeRegistries.BLOCKS.getValue(id);
        if (block != null && block != net.minecraft.world.level.block.Blocks.AIR)
            return net.minecraft.network.chat.Component.translatable(block.getDescriptionId()).getString();
        String entity = entity(id);
        if (entity != null) return entity;
        String biome = translated("biome." + id.getNamespace() + "." + id.getPath());
        if (biome != null) return biome;
        return null;
    }

    /** Item name via the stack (GTCEu-style "粗%s" names need Item.getName(stack)); never contains a raw format token. */
    public static String itemName(net.minecraft.world.item.Item item) {
        String legacy = null;
        try {
            legacy = net.minecraft.network.chat.Component.translatable(item.getDescriptionId()).getString();
        } catch (Throwable ignored) {
        }
        String hover = null;
        try {
            hover = new net.minecraft.world.item.ItemStack(item).getHoverName().getString();
        } catch (Throwable ignored) {
        }
        return pickLabel(hover, legacy);
    }

    /** Prefers {@code primary}; falls back to {@code fallback} when blank or still holding a format token. */
    public static String pickLabel(String primary, String fallback) {
        if (primary != null && !primary.isBlank() && !hasFormatToken(primary)) return primary;
        if (fallback != null && !fallback.isBlank() && !hasFormatToken(fallback)) return fallback;
        return null;
    }

    private static boolean hasFormatToken(String s) {
        return s.matches("(?s).*%(\\d+\\$)?[sd].*");
    }

    private static String advancementTitle(net.minecraft.client.Minecraft minecraft,
                                           net.minecraft.resources.ResourceLocation id) {
        net.minecraft.client.multiplayer.ClientPacketListener connection = minecraft.getConnection();
        if (connection != null) {
            net.minecraft.advancements.Advancement advancement = connection.getAdvancements().getAdvancements().get(id);
            if (advancement != null && advancement.getDisplay() != null)
                return advancement.getDisplay().getTitle().getString();
        }
        // Vanilla's bundled titles use the namespace-less key; mod titles normally arrive on the client
        // as AdvancementDisplay components and must not be guessed from a vanilla key with the same path.
        return "minecraft".equals(id.getNamespace())
                ? translated("advancements." + id.getPath().replace('/', '.') + ".title") : null;
    }

    private static String entity(net.minecraft.resources.ResourceLocation id) {
        if (!net.minecraftforge.registries.ForgeRegistries.ENTITY_TYPES.containsKey(id)) return null;
        net.minecraft.world.entity.EntityType<?> type = net.minecraftforge.registries.ForgeRegistries.ENTITY_TYPES.getValue(id);
        return type == null ? null : type.getDescription().getString();
    }

    private static String translated(String key) {
        net.minecraft.locale.Language language = net.minecraft.locale.Language.getInstance();
        return language != null && language.has(key) ? language.getOrDefault(key) : null;
    }
}
