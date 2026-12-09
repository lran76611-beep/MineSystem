package com.minesystem.knowledge;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;

/** Immutable, JEI-free recipe snapshots and query operations shared by the live reader and tests. */
public final class RecipeQuery {
    public enum Kind { ITEM, FLUID, OTHER }

    /** Registry identity is always kept separate from its type; amounts are item counts or fluid mB. */
    public record Value(Kind kind, String id, int amount) {
        public Value {
            kind = Objects.requireNonNull(kind);
            id = id == null ? "" : id;
            amount = Math.max(0, amount);
        }
        public boolean matches(Value other) {
            return other != null && kind == other.kind && !id.isEmpty() && id.equals(other.id);
        }
    }

    /** One displayed slot; choices are alternatives and are never encoded into a delimiter string. */
    public record Slot(List<Value> choices, String tag, boolean complete) {
        public Slot {
            choices = choices == null ? List.of() : List.copyOf(choices);
            tag = tag == null || tag.isBlank() ? null : tag;
        }
        public boolean matches(Value value) {
            for (Value choice : choices) if (choice.matches(value)) return true;
            return false;
        }
        String key() { return (tag == null ? "" : tag) + "|" + choicesKey(); }
        String choicesKey() {
            var ids = new java.util.TreeSet<String>();
            for (Value value : choices) ids.add(value.kind() + ":" + value.id());
            return String.join("\u001f", ids);
        }
    }

    /** JEI-free evidence for one actual displayed API slot; never folded into summaries. */
    public record RawIngredient(String type, String status, String displayName, String uniqueId,
                                String resourceLocation, Long amount, Value value) {
        public RawIngredient(String type, String status, String displayName, String uniqueId,
                             String resourceLocation, Long amount) {
            this(type, status, displayName, uniqueId, resourceLocation, amount, null);
        }
        public RawIngredient {
            type = clean(type, "unknown"); status = clean(status, "unsupported");
            displayName = clean(displayName, ""); uniqueId = clean(uniqueId, "");
            resourceLocation = clean(resourceLocation, "");
        }
    }
    /** JEI/Minecraft-free immutable tooltip evidence value. */
    public record TooltipEvidence(String status, RawIngredient displayed, RawIngredient associated, List<TooltipEntry> entries) {
        public TooltipEvidence {
            status = clean(status, "unavailable");
            entries = entries == null ? List.of() : List.copyOf(entries);
        }
    }
    public record TooltipEntry(String kind, String text, String componentJson, String type, String status) {
        public TooltipEntry {
            kind = clean(kind, "unknown"); text = clean(text, ""); componentJson = clean(componentJson, "");
            type = clean(type, ""); status = clean(status, "unsupported");
        }
    }
    public record RawSlot(int ordinal, String role, String name, String status,
                          List<RawIngredient> alternatives, TooltipEvidence tooltip) {
        public RawSlot(int ordinal, String role, String name, String status, List<RawIngredient> alternatives) {
            this(ordinal, role, name, status, alternatives, null);
        }
        public RawSlot {
            ordinal = Math.max(0, ordinal); role = clean(role, "unknown");
            name = clean(name, ""); status = clean(status, "unreadable");
            alternatives = alternatives == null ? List.of() : List.copyOf(alternatives);
        }
    }
    public record RawLayout(String category, String acquisition, List<RawSlot> slots,
                            Value focus, boolean outputFocus) {
        public RawLayout(String category, String acquisition, List<RawSlot> slots) {
            this(category, acquisition, slots, null, false);
        }
        public RawLayout {
            category = clean(category, "unknown"); acquisition = clean(acquisition, "focused");
            slots = slots == null ? List.of() : List.copyOf(slots);
        }
    }
    private static String clean(String value, String fallback) { return value == null ? fallback : value; }

    /** A recipeId is null only for an internal JEI display entry with no registered identity. */
    public record Recipe(String identity, String recipeId, String type, String label,
                         List<Slot> inputs, List<Slot> outputs, String station,
                         List<String> catalysts,
                         boolean inputsComplete, boolean outputsComplete, boolean fromJei,
                         List<String> notices, List<RawLayout> rawLayouts) {
        public Recipe(String identity, String recipeId, String type, String label,
                      List<Slot> inputs, List<Slot> outputs, String station,
                      boolean inputsComplete, boolean outputsComplete, boolean fromJei,
                      List<String> notices) {
            this(identity, recipeId, type, label, inputs, outputs, station, List.of(), inputsComplete,
                    outputsComplete, fromJei, notices, List.of());
        }
        public Recipe(String identity, String recipeId, String type, String label,
                      List<Slot> inputs, List<Slot> outputs, String station,
                      boolean inputsComplete, boolean outputsComplete, boolean fromJei,
                      List<String> notices, List<RawLayout> rawLayouts) {
            this(identity, recipeId, type, label, inputs, outputs, station, List.of(), inputsComplete,
                    outputsComplete, fromJei, notices, rawLayouts);
        }
        public Recipe {
            identity = identity == null ? "" : identity;
            recipeId = registryId(recipeId);
            type = type == null || type.isBlank() ? "unknown" : type;
            label = label == null ? "" : label;
            inputs = inputs == null ? List.of() : List.copyOf(inputs);
            outputs = outputs == null ? List.of() : List.copyOf(outputs);
            station = station == null ? "" : station;
            LinkedHashSet<String> mergedCatalysts = new LinkedHashSet<>();
            if (!station.isBlank()) mergedCatalysts.add(station);
            if (catalysts != null) {
                for (String c : catalysts) {
                    if (c != null && !c.isBlank()) mergedCatalysts.add(c);
                }
            }
            catalysts = List.copyOf(mergedCatalysts);
            if (station.isBlank() && !catalysts.isEmpty()) station = catalysts.get(0);
            notices = notices == null ? List.of() : List.copyOf(notices);
            rawLayouts = rawLayouts == null ? List.of() : List.copyOf(rawLayouts);
        }
    }

    /** Lightweight category index entry built without instantiating JEI recipe layouts. */
    public record CategorySummary(String id, String label, int count, List<String> catalysts,
                                  List<String> recipeIds, int ephemeralCount) {
        public CategorySummary(String id, String label, int count, List<String> catalysts) {
            this(id, label, count, catalysts, List.of(), 0);
        }
        public CategorySummary {
            id = id == null || id.isBlank() ? "unknown" : id;
            label = label == null ? "" : label;
            count = Math.max(0, count);
            LinkedHashSet<String> uniqueCatalysts = new LinkedHashSet<>();
            if (catalysts != null) {
                for (String c : catalysts) {
                    if (c != null && !c.isBlank()) uniqueCatalysts.add(c);
                }
            }
            catalysts = List.copyOf(uniqueCatalysts);
            recipeIds = recipeIds == null ? List.of() : List.copyOf(recipeIds);
            ephemeralCount = Math.max(0, ephemeralCount);
        }
    }

    public record Selection(List<Recipe> matches, List<Recipe> all) {
        public Selection {
            matches = List.copyOf(matches);
            all = List.copyOf(all);
        }
    }

    private RecipeQuery() { }

    /** Counts repeated equivalent slots by adding their amounts while preserving typed alternatives. */
    public static List<Slot> fold(List<Slot> slots) {
        List<Slot> result = new ArrayList<>();
        Map<String, Integer> positions = new LinkedHashMap<>();
        if (slots == null) return List.of();
        for (Slot slot : slots) {
            if (slot == null) continue;
            if (hasAmountVariants(slot)) {
                result.add(slot);
                continue;
            }
            Integer at = positions.get(slot.key());
            if (at == null) {
                positions.put(slot.key(), result.size());
                result.add(slot);
            } else result.set(at, sumSlot(result.get(at), slot));
        }
        return List.copyOf(result);
    }

    /** Query matching ignores amount, but alternative identity must include it. */
    static void addAlternative(List<Value> values, Value value) {
        if (!values.contains(value)) values.add(value);
    }

    private static boolean hasAmountVariants(Slot slot) {
        var seen = new LinkedHashSet<String>();
        for (Value value : slot.choices()) if (!seen.add(value.kind() + ":" + value.id())) return true;
        return false;
    }

    private static Slot sumSlot(Slot first, Slot second) {
        List<Value> values = new ArrayList<>(first.choices());
        for (Value next : second.choices()) {
            int at = -1;
            for (int i = 0; i < values.size(); i++) if (values.get(i).matches(next)) { at = i; break; }
            if (at < 0) values.add(next);
            else {
                Value old = values.get(at);
                values.set(at, new Value(old.kind(), old.id(), old.amount() + next.amount()));
            }
        }
        return new Slot(values, first.tag() == null ? second.tag() : first.tag(),
                first.complete() && second.complete());
    }

    /** Merges native-primary and focused JEI evidence by real identity plus typed output overlap. */
    public static List<Recipe> merge(Collection<Recipe> nativeRecipes, Collection<Recipe> jeiRecipes) {
        List<Recipe> merged = new ArrayList<>();
        Map<String, List<Integer>> identities = new LinkedHashMap<>();
        if (nativeRecipes != null) for (Recipe recipe : nativeRecipes) put(merged, identities, recipe);
        if (jeiRecipes != null) for (Recipe recipe : jeiRecipes) put(merged, identities, recipe);
        return List.copyOf(merged);
    }

    private static void put(List<Recipe> merged, Map<String, List<Integer>> identities, Recipe recipe) {
        if (recipe == null || recipe.outputs().isEmpty() && recipe.rawLayouts().isEmpty()) return;
        String key = recipe.recipeId() == null ? "display:" + recipe.identity() : "recipe:" + recipe.recipeId();
        List<Integer> positions = identities.computeIfAbsent(key, ignored -> new ArrayList<>());
        if (recipe.recipeId() != null || !recipe.identity().isBlank()) for (int i : positions) {
            Recipe prior = merged.get(i);
            if (sharesTypedOutput(prior, recipe)) { merged.set(i, combine(prior, recipe)); return; }
        }
        positions.add(merged.size());
        merged.add(recipe);
    }

    private static boolean sharesTypedOutput(Recipe first, Recipe second) {
        for (Slot a : first.outputs()) for (Value av : a.choices())
            for (Slot b : second.outputs()) for (Value bv : b.choices()) if (av.matches(bv)) return true;
        return false;
    }
    private static Recipe combine(Recipe first, Recipe second) {
        List<Slot> inputs = mergeSlots(fold(first.inputs()), fold(second.inputs()), false);
        List<Slot> outputs = mergeSlots(first.outputs(), second.outputs(), true);
        LinkedHashSet<String> notices = new LinkedHashSet<>(first.notices());
        notices.addAll(second.notices());
        LinkedHashSet<String> catalysts = new LinkedHashSet<>(first.catalysts());
        catalysts.addAll(second.catalysts());
        List<RawLayout> rawLayouts = new ArrayList<>(first.rawLayouts());
        rawLayouts.addAll(second.rawLayouts());
        return new Recipe(first.identity(), first.recipeId(), prefer(first.type(), second.type()),
                prefer(first.label(), second.label()), inputs, outputs,
                prefer(first.station(), second.station()), List.copyOf(catalysts),
                first.inputsComplete() && second.inputsComplete(),
                first.outputsComplete() && second.outputsComplete(), first.fromJei() || second.fromJei(),
                List.copyOf(notices), rawLayouts);
    }


    private static String prefer(String first, String second) {
        return first == null || first.isBlank() ? (second == null ? "" : second) : first;
    }

    private static List<Slot> mergeSlots(List<Slot> first, List<Slot> second, boolean outputs) {
        List<Slot> result = new ArrayList<>(first);
        boolean[] used = new boolean[first.size()];
        for (Slot candidate : second) {
            boolean handled = false;
            for (int i = 0; i < first.size(); i++) {
                if (outputs && used[i]) continue;
                Slot old = result.get(i);
                boolean sameChoices = old.choicesKey().equals(candidate.choicesKey());
                if (sameChoices || outputs && (containsChoices(old, candidate) || containsChoices(candidate, old))) {
                    result.set(i, combineSlot(old, candidate));
                    used[i] = true;
                    handled = true;
                    break;
                }
            }
            if (!handled) result.add(candidate);
        }
        return List.copyOf(result);
    }


    private static boolean containsChoices(Slot container, Slot subset) {
        for (Value value : subset.choices()) {
            boolean found = false;
            for (Value old : container.choices()) if (old.matches(value)) { found = true; break; }
            if (!found) return false;
        }
        return !subset.choices().isEmpty();
    }

    private static Slot combineSlot(Slot first, Slot second) {
        List<Value> values = new ArrayList<>(first.choices());
        for (Value next : second.choices()) {
            int at = -1;
            for (int i = 0; i < values.size(); i++) if (values.get(i).matches(next)) { at = i; break; }
            boolean variants = first.choices().stream().filter(value -> value.matches(next)).count() > 1
                    || second.choices().stream().filter(value -> value.matches(next)).count() > 1;
            if (at < 0 || variants) addAlternative(values, next);
            else {
                Value old = values.get(at);
                values.set(at, new Value(old.kind(), old.id(), Math.max(old.amount(), next.amount())));
            }
        }
        return new Slot(values, first.tag() == null ? second.tag() : first.tag(),
                first.complete() && second.complete());
    }

    /** Output and ingredient constraints are independently enforced as a conjunction. */
    public static Selection select(Collection<Recipe> nativeRecipes, Collection<Recipe> jeiRecipes,
                                   Value output, Value ingredient) {
        List<Recipe> all = merge(nativeRecipes, jeiRecipes);
        List<Recipe> matches = new ArrayList<>();
        for (Recipe recipe : all) {
            if (output != null && !matchesAny(recipe.outputs(), output) && !focusedMatch(recipe, output, true)) continue;
            if (ingredient != null && !matchesAny(recipe.inputs(), ingredient) && !focusedMatch(recipe, ingredient, false)) continue;
            matches.add(recipe);
        }
        return new Selection(matches, all);
    }

    private static boolean focusedMatch(Recipe recipe, Value value, boolean output) {
        return recipe.rawLayouts().stream().anyMatch(layout -> layout.outputFocus() == output
                && layout.focus() != null && layout.focus().matches(value));
    }

    private static boolean matchesAny(List<Slot> slots, Value value) {
        for (Slot slot : slots) if (slot.matches(value)) return true;
        return false;
    }

    /** Shared pure formatter for the text response and recipe-card sections. */
    public static String describe(Slot slot, Function<String, String> itemName) {
        if (slot == null) return "?";
        if (slot.tag() != null && !slot.choices().isEmpty()
                && slot.choices().stream().allMatch(value -> value.kind() == Kind.ITEM
                && value.amount() == slot.choices().get(0).amount())) {
            int amount = slot.choices().get(0).amount();
            return amount > 1 ? slot.tag() + " x" + amount : slot.tag();
        }
        List<String> alternatives = new ArrayList<>();
        for (Value value : slot.choices()) {
            String name = value.kind() == Kind.FLUID
                    ? ReceiptText.t("minesystem.receipt.recipe.fluid", value.id(), value.amount())
                    : value.kind() == Kind.ITEM ? itemName.apply(value.id())
                    : ReceiptText.t("minesystem.receipt.recipe.unknownType");
            if (value.kind() == Kind.ITEM && value.amount() > 1) name += " x" + value.amount();
            alternatives.add(name);
        }
        if (alternatives.isEmpty()) return slot.complete() ? "?" : ReceiptText.t("minesystem.receipt.recipe.unreadSlot");
        String description = String.join(" / ", alternatives);
        return slot.tag() == null ? description : slot.tag() + " (" + description + ")";
    }

    /**
     * A JEI tag slot can list hundreds of members; one 55k-character receipt came from that. Debug
     * evidence needs a representative sample, not every member.
     */
    static final int MAX_RAW_ALTERNATIVES = 5;

    /** Full API-slot evidence, deliberately separate from consumable summaries. */
    public static List<String> describeRawLayouts(List<RawLayout> layouts) {
        List<String> lines = new ArrayList<>();
        for (RawLayout layout : layouts == null ? List.<RawLayout>of() : layouts) {
            lines.add("Layout " + layout.category() + " (" + layout.acquisition() + "): " + layout.slots().size() + " slots");
            for (RawSlot slot : layout.slots()) {
                StringBuilder line = new StringBuilder("  slot #").append(slot.ordinal()).append(" [").append(slot.role()).append("]");
                if (!slot.name().isBlank()) line.append(" ").append(slot.name());
                line.append(" — ").append(slot.status());
                if (slot.alternatives().isEmpty() && !slot.status().equals("empty")) line.append("; no readable alternatives");
                int shown = 0;
                for (RawIngredient ingredient : slot.alternatives()) {
                    if (++shown > MAX_RAW_ALTERNATIVES) break;
                    line.append("; ").append(ingredient.type()).append(": ").append(ingredient.status());
                    if (!ingredient.displayName().isBlank()) line.append(" ").append(ingredient.displayName());
                    if (!ingredient.uniqueId().isBlank()) line.append(" uid=").append(ingredient.uniqueId());
                    if (!ingredient.resourceLocation().isBlank()) line.append(" id=").append(ingredient.resourceLocation());
                    if (ingredient.amount() != null) line.append(" amount=").append(ingredient.amount());
                }
                // Same overflow convention as RecipeTool.joinSlots: "…(total)".
                if (slot.alternatives().size() > MAX_RAW_ALTERNATIVES) line.append("; …(").append(slot.alternatives().size()).append(")");
                if (slot.tooltip() != null) {
                    line.append("; tooltip[").append(slot.tooltip().status()).append("]");
                    appendTooltipIngredient(line, "current-display", slot.tooltip().displayed());
                    if (slot.tooltip().associated() != null) appendTooltipIngredient(line, "tooltip-associated", slot.tooltip().associated());
                    for (TooltipEntry entry : slot.tooltip().entries()) {
                        if (entry.kind().equals("text")) {
                            line.append(" {text: ").append(entry.text());
                            if (!entry.componentJson().isBlank()) line.append("; component-json=").append(entry.componentJson());
                            line.append("}");
                        } else line.append(" {opaque ").append(entry.type()).append("; ").append(entry.status()).append("}");
                    }
                }
                lines.add(line.toString());
            }
        }
        return List.copyOf(lines);
    }

    private static void appendTooltipIngredient(StringBuilder line, String label, RawIngredient ingredient) {
        line.append("; ").append(label).append("=");
        if (ingredient == null) { line.append("none"); return; }
        line.append(ingredient.type()).append("[").append(ingredient.status()).append("] ").append(ingredient.displayName());
        if (!ingredient.uniqueId().isBlank()) line.append(" uid=").append(ingredient.uniqueId());
        if (!ingredient.resourceLocation().isBlank()) line.append(" id=").append(ingredient.resourceLocation());
        if (ingredient.amount() != null) line.append(" amount=").append(ingredient.amount());
    }

    /**
     * The empty result: one line naming what was looked for, then at most two notes about data that
     * could not be read. That a miss only covers readable data is said once in the tool description.
     */
    public static String formatNoMatch(Value output, Value ingredient, Collection<String> coverage) {
        return formatNoMatch(output, ingredient, coverage, id -> id);
    }

    public static String formatNoMatch(Value output, Value ingredient, Collection<String> coverage,
                                       Function<String, String> name) {
        String head;
        if (output != null && ingredient != null) {
            head = ReceiptText.t("minesystem.receipt.recipe.none.both", label(output, name), label(ingredient, name));
        } else if (output != null) {
            head = ReceiptText.t("minesystem.receipt.recipe.none.output", label(output, name));
        } else {
            head = ReceiptText.t("minesystem.receipt.recipe.none.ingredient",
                    ingredient == null ? "?" : label(ingredient, name));
        }
        Receipt receipt = Receipt.of(head);
        if (coverage != null) for (String notice : coverage) receipt.note(noteLine(notice));
        return receipt.build();
    }

    /** A value as the player would name it; fluids keep their registry ID. */
    public static String label(Value value, Function<String, String> name) {
        if (value == null) return "?";
        return value.kind() == Kind.ITEM ? name.apply(value.id())
                : ReceiptText.t("minesystem.receipt.recipe.fluidName", value.id());
    }

    /** One coverage notice as a receipt note line. */
    public static String noteLine(String notice) {
        return ReceiptText.t("minesystem.receipt.note", notice);
    }

    /** A bounded notice that explicitly distinguishes readable data from exhaustive recipe truth. */
    public static List<String> notices(Collection<Recipe> recipes) {
        LinkedHashSet<String> notices = new LinkedHashSet<>();
        if (recipes == null) return List.of();
        // What could not be read comes first: receipts keep only two notes, and these are the ones
        // that say a miss may be wrong.
        for (Recipe recipe : recipes) {
            if (!recipe.inputsComplete()) notices.add(ReceiptText.t("minesystem.receipt.recipe.note.inputsUnread"));
            if (!recipe.outputsComplete()) notices.add(ReceiptText.t("minesystem.receipt.recipe.note.outputsUnread"));
        }
        for (Recipe recipe : recipes) notices.addAll(recipe.notices());
        return List.copyOf(notices);
    }

    /** Empty-path category aggregates have no native recipe identity. */
    public static String registryId(String id) {
        return id != null && id.matches("[a-z0-9_.-]+:[a-z0-9/._-]+") ? id : null;
    }

    /** Only disjoint, complete item groups can be checked without inventing fluid or variant stock. */
    public static String itemShortfall(List<Slot> slots, Map<String, Integer> inventory) {
        if (slots == null || slots.isEmpty() || inventory == null) return "";
        LinkedHashSet<String> seen = new LinkedHashSet<>();
        long needed = 0, have = 0;
        for (Slot slot : slots) {
            if (!slot.complete() || slot.choices().isEmpty()) return "";
            int amount = slot.choices().get(0).amount();
            if (amount < 1) return "";
            long available = 0;
            for (Value value : slot.choices()) {
                if (value.kind() != Kind.ITEM || value.amount() != amount || !seen.add(value.id())) return "";
                available += Math.max(0, inventory.getOrDefault(value.id(), 0));
            }
            needed += amount;
            have += Math.min(amount, available);
        }
        // Only item stock is checked; that fluids, machines and processing are not is in the description.
        return have >= needed ? ReceiptText.t("minesystem.receipt.recipe.stock.ok")
                : ReceiptText.t("minesystem.receipt.recipe.stock.short", needed - have, needed);
    }

    /** Maps JEI vanilla category aliases to canonical native recipe types so they group together cleanly. */
    public static String canonicalCategory(String typeId) {
        if (typeId == null || typeId.isBlank()) return "unknown";
        String lower = typeId.trim().toLowerCase(java.util.Locale.ROOT);
        return switch (lower) {
            case "minecraft:furnace", "furnace", "smelting" -> "minecraft:smelting";
            case "minecraft:campfire", "campfire", "campfire_cooking" -> "minecraft:campfire_cooking";
            case "crafting" -> "minecraft:crafting";
            case "blasting" -> "minecraft:blasting";
            case "smoking" -> "minecraft:smoking";
            case "stonecutting" -> "minecraft:stonecutting";
            case "smithing" -> "minecraft:smithing";
            default -> lower;
        };
    }

    /** Default vanilla catalyst block when JEI is absent or supplied none. */
    public static List<String> defaultCatalystsFor(String typeId) {
        return switch (canonicalCategory(typeId)) {
            case "minecraft:crafting" -> List.of("minecraft:crafting_table");
            case "minecraft:smelting" -> List.of("minecraft:furnace");
            case "minecraft:blasting" -> List.of("minecraft:blast_furnace");
            case "minecraft:smoking" -> List.of("minecraft:smoker");
            case "minecraft:campfire_cooking" -> List.of("minecraft:campfire");
            case "minecraft:stonecutting" -> List.of("minecraft:stonecutter");
            case "minecraft:smithing" -> List.of("minecraft:smithing_table");
            default -> List.of();
        };
    }

    /** Merges native matches and lightweight JEI category counts without double-counting shared recipe IDs. */
    public static List<CategorySummary> mergeCategories(Collection<Recipe> nativeMatches,
                                                        Collection<CategorySummary> jeiCategories) {
        final class Bucket {
            String id;
            String label = "";
            final LinkedHashSet<String> catalysts = new LinkedHashSet<>();
            final LinkedHashSet<String> recipeIds = new LinkedHashSet<>();
            int ephemeral;
        }
        Map<String, Bucket> buckets = new LinkedHashMap<>();
        if (nativeMatches != null) {
            for (Recipe recipe : nativeMatches) {
                if (recipe == null) continue;
                String canonical = canonicalCategory(recipe.type());
                Bucket b = buckets.computeIfAbsent(canonical, k -> {
                    Bucket next = new Bucket();
                    next.id = canonical;
                    return next;
                });
                if (b.label.isBlank() && !recipe.label().isBlank()) b.label = recipe.label();
                if (!recipe.catalysts().isEmpty()) b.catalysts.addAll(recipe.catalysts());
                else b.catalysts.addAll(defaultCatalystsFor(canonical));
                if (recipe.recipeId() != null) b.recipeIds.add(recipe.recipeId());
                else b.ephemeral++;
            }
        }
        if (jeiCategories != null) {
            for (CategorySummary summary : jeiCategories) {
                if (summary == null || summary.count() <= 0) continue;
                String canonical = canonicalCategory(summary.id());
                Bucket b = buckets.computeIfAbsent(canonical, k -> {
                    Bucket next = new Bucket();
                    next.id = canonical;
                    return next;
                });
                if (b.label.isBlank() && !summary.label().isBlank()) b.label = summary.label();
                if (!summary.catalysts().isEmpty()) b.catalysts.addAll(summary.catalysts());
                else if (b.catalysts.isEmpty()) b.catalysts.addAll(defaultCatalystsFor(canonical));
                if (!summary.recipeIds().isEmpty() || summary.ephemeralCount() > 0) {
                    b.recipeIds.addAll(summary.recipeIds());
                    b.ephemeral += summary.ephemeralCount();
                } else {
                    b.ephemeral = Math.max(b.ephemeral, Math.max(0, summary.count() - b.recipeIds.size()));
                }
            }
        }
        List<CategorySummary> out = new ArrayList<>(buckets.size());
        for (Bucket b : buckets.values()) {
            int total = b.recipeIds.size() + b.ephemeral;
            if (total <= 0) continue;
            out.add(new CategorySummary(b.id, b.label, total, List.copyOf(b.catalysts),
                    List.copyOf(b.recipeIds), b.ephemeral));
        }
        return List.copyOf(out);
    }

    /** Builds category summaries directly from already-selected recipes (e.g. post-AND filtering). */
    public static List<CategorySummary> summarizeRecipes(Collection<Recipe> recipes) {
        return mergeCategories(recipes, List.of());
    }

    /** Forgiving matcher for category filters: matches canonical ID, path, JEI title, station or catalyst names. */
    public static boolean matchesCategory(String filter, String categoryId, String label, String localizedStation,
                                          Collection<String> catalysts, Function<String, String> itemNames) {
        if (filter == null || filter.isBlank()) return true;
        String needle = filter.trim().toLowerCase(java.util.Locale.ROOT);
        String rawId = categoryId == null ? "" : categoryId.trim().toLowerCase(java.util.Locale.ROOT);
        String canonical = canonicalCategory(rawId);
        String needleCanonical = canonicalCategory(needle);
        if (!canonical.equals("unknown") && canonical.equals(needleCanonical)) return true;
        if (!rawId.isEmpty()) {
            if (rawId.equals(needle) || rawId.contains(needle)) return true;
            int colon = rawId.indexOf(':');
            String path = colon >= 0 ? rawId.substring(colon + 1) : rawId;
            if (path.equals(needle)) return true;
        }
        if (label != null && !label.isBlank() && label.toLowerCase(java.util.Locale.ROOT).contains(needle)) return true;
        if (localizedStation != null && !localizedStation.isBlank()
                && localizedStation.toLowerCase(java.util.Locale.ROOT).contains(needle)) return true;
        if (catalysts != null) {
            for (String cat : catalysts) {
                if (cat == null || cat.isBlank()) continue;
                if (cat.toLowerCase(java.util.Locale.ROOT).contains(needle)) return true;
                if (itemNames != null) {
                    String display = itemNames.apply(cat);
                    if (display != null && display.toLowerCase(java.util.Locale.ROOT).contains(needle)) return true;
                }
            }
        }
        return false;
    }

    /** Numeric shortfall for stock-first ordering: 0 = craftable now, positive = missing items, MAX = unknown/fluid. */
    public static int shortfallScore(List<Slot> slots, Map<String, Integer> inventory) {
        if (slots == null || slots.isEmpty() || inventory == null) return Integer.MAX_VALUE;
        LinkedHashSet<String> seen = new LinkedHashSet<>();
        long needed = 0, have = 0;
        for (Slot slot : slots) {
            if (!slot.complete() || slot.choices().isEmpty()) return Integer.MAX_VALUE;
            int amount = slot.choices().get(0).amount();
            if (amount < 1) return Integer.MAX_VALUE;
            long available = 0;
            for (Value value : slot.choices()) {
                if (value.kind() != Kind.ITEM || value.amount() != amount || !seen.add(value.id())) return Integer.MAX_VALUE;
                available += Math.max(0, inventory.getOrDefault(value.id(), 0));
            }
            needed += amount;
            have += Math.min(amount, available);
        }
        if (have >= needed) return 0;
        return (int) Math.min(Integer.MAX_VALUE - 1L, Math.max(1L, needed - have));
    }

    /** Exposed for deterministic tests and the JEI attach/detach/reload invalidation seam. */
    public static long nextRevision(long current) { return current == Long.MAX_VALUE ? 0 : current + 1; }
}
