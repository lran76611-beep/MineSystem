package com.minesystem.knowledge;

import com.minesystem.agent.Tool;
import com.google.gson.JsonObject;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.TagKey;
import net.minecraft.world.item.Item;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/**
 * Lists items, either by tag or by which mod added them.
 *
 * <p>Two questions this answers that looking up a single item cannot: "what counts as
 * a plank" (a tag) and "what does this mod add" (a namespace). Both are registry-wide
 * scans, so both are paged — a tag like {@code minecraft:logs} holds a hundred items,
 * and the point of a page is that the model can stop at one and still know the rest
 * exists.
 *
 * <p>Scans the live registry rather than a shipped list, so it covers vanilla and every
 * installed mod, including mods loaded after this one.
 */
@OnlyIn(Dist.CLIENT)
public final class ItemListTool implements Tool {

    /** Guards against a pathological registry; far above any real tag's size. */
    private static final int SCAN_LIMIT = 20000;

    @Override public String name() {
        return "list_items";
    }

    @Override public String description() {
        return "List registry items by tag, mod id/display name, or search (pass the user's words as-is; matches any language, English, id, or key). "
                + "Paged via offset; narrow queries preferred. Rows read 'name id'.";
    }

    @Override public JsonObject parametersSchema() {
        JsonObject schema = new JsonObject();
        schema.addProperty("type", "object");
        JsonObject props = new JsonObject();

        JsonObject tag = new JsonObject();
        tag.addProperty("type", "string");
        tag.addProperty("description", "Tag id (e.g. minecraft:planks; '#' optional).");
        props.add("tag", tag);

        JsonObject mod = new JsonObject();
        mod.addProperty("type", "string");
        mod.addProperty("description", "Mod namespace or display name (e.g. create).");
        props.add("mod", mod);

        JsonObject search = new JsonObject();
        search.addProperty("type", "string");
        search.addProperty("description", "Item name/id/key as said by the user; do not translate or guess ids.");
        props.add("search", search);

        Pagination.addProperties(props);
        Cards.addSourceProperty(props);
        schema.add("properties", props);
        return schema;
    }

    @Override public String execute(JsonObject args) {
        String tag = str(args, "tag");
        String mod = str(args, "mod");
        String search = str(args, "search");
        if (tag.isBlank() && mod.isBlank() && search.isBlank()) {
            return ReceiptText.error("minesystem.receipt.list.error.noQuery");
        }
        Pagination page = Pagination.of(args);
        boolean asCard = Cards.wantsCard(args);

        return KnowledgeSupport.onClientThread(() -> list(tag, mod, search, page, asCard),
                ReceiptText.error("minesystem.receipt.list.error.failed"));
    }

    private String list(String tag, String mod, String search, Pagination page, boolean asCard) {
        String needle = search.trim();
        TagKey<Item> tagKey = tag.isBlank() ? null : parseTag(tag);
        if (!tag.isBlank() && tagKey == null) {
            return ReceiptText.error("minesystem.receipt.list.error.badTag", tag);
        }

        String namespace = "";
        if (!mod.isBlank()) {
            namespace = KnowledgeSupport.resolveNamespace(mod);
            if (namespace == null) return describeUnknownMod(mod);
        }

        KnowledgeSupport.MetadataSnapshot metadata = KnowledgeSupport.metadataSnapshot();
        List<String> matched = new ArrayList<>();
        for (KnowledgeSupport.ItemMetadata entry : metadata.entries()) {
            if (tagKey != null && !KnowledgeSupport.matchesTag(metadata, entry, tagKey)) continue;
            if (!namespace.isEmpty() && !namespace.equals(entry.namespace())) continue;
            if (!needle.isEmpty() && !KnowledgeSupport.nameMatches(entry.id(), needle)) continue;
            matched.add(entry.id());
        }

        if (matched.isEmpty()) {
            return withMetadataNotice(describeEmpty(tag, mod, namespace, search), metadata, tagKey);
        }

        if (needle.isEmpty()) {
            java.util.Collections.sort(matched);
        } else {
            matched.sort(java.util.Comparator
                    .comparingInt((String id) -> KnowledgeSupport.nameRank(id, needle))
                    .thenComparing(java.util.Comparator.naturalOrder()));
        }

        // Head names what was asked and how many; rows are "name id". Usage is in the description.
        List<String> asked = new ArrayList<>();
        if (!tag.isBlank()) asked.add(ReceiptText.t("minesystem.receipt.list.label.tag", tag));
        if (!namespace.isEmpty()) asked.add(ReceiptText.t("minesystem.receipt.list.label.mod", namespace));
        if (!needle.isEmpty()) asked.add(ReceiptText.t("minesystem.receipt.list.label.search", needle));
        Receipt receipt = Receipt.of(ReceiptText.t("minesystem.receipt.list.head", String.join(" · ", asked), matched.size()));
        for (String id : page.window(matched)) receipt.row("- " + KnowledgeSupport.displayName(id) + " " + id);
        for (String note : metadataNotes(metadata, tagKey)) receipt.note(note);
        receipt.next(page.note(matched.size()));
        String text = receipt.build();
        return asCard ? text + Cards.curateNote(matched.size()) : text;
    }

    private static String withMetadataNotice(String text, KnowledgeSupport.MetadataSnapshot metadata,
                                             TagKey<Item> tag) {
        StringBuilder result = new StringBuilder(text);
        for (String note : metadataNotes(metadata, tag)) result.append('\n').append(note);
        return result.toString();
    }

    /** Said only when the registry snapshot or the tag check is incomplete. */
    private static List<String> metadataNotes(KnowledgeSupport.MetadataSnapshot metadata, TagKey<Item> tag) {
        List<String> notes = new ArrayList<>();
        if (!metadata.complete()) {
            notes.add(ReceiptText.t("minesystem.receipt.note", ReceiptText.t("minesystem.receipt.list.note.snapshot")));
        }
        if (tag != null && !KnowledgeSupport.tagScanComplete(metadata, tag)) {
            notes.add(ReceiptText.t("minesystem.receipt.note", ReceiptText.t("minesystem.receipt.list.note.tagScan")));
        }
        return notes;
    }

    /**
     * Why a listing came back empty, and what would have worked instead.
     *
     * <p>Each branch names the thing the caller can change rather than saying there is nothing: a
     * namespace that exists but has no item matching the other conditions is a different situation
     * from a namespace that does not exist, and the two have different corrections.
     */
    private static String describeEmpty(String tag, String mod, String namespace, String search) {
        if (!tag.isBlank()) return ReceiptText.t("minesystem.receipt.list.none.tag", tag);
        if (!namespace.isEmpty()) return ReceiptText.t("minesystem.receipt.list.none.mod", namespace);
        return ReceiptText.t("minesystem.receipt.list.none.search", search);
    }

    /** A mod namespace nothing plausible matches, answered with what is loaded instead of a dead end. */
    private static String describeUnknownMod(String mod) {
        KnowledgeSupport.MetadataSnapshot metadata = KnowledgeSupport.metadataSnapshot();
        List<String> near = KnowledgeSupport.namespacesLike(mod, 6);
        String text = ReceiptText.t("minesystem.receipt.list.unknownMod", mod) + (near.isEmpty()
                ? ReceiptText.t("minesystem.receipt.list.unknownMod.loaded", sampleNamespaces())
                : ReceiptText.t("minesystem.receipt.list.unknownMod.near", String.join(", ", near)));
        return withMetadataNotice(text, metadata, null);
    }


    private static String sampleNamespaces() {
        return String.join(", ", KnowledgeSupport.namespaceSamples(8));
    }

    /** Accepts both {@code #namespace:path} and a bare {@code namespace:path}. */
    private static TagKey<Item> parseTag(String raw) {
        String cleaned = raw.trim();
        if (cleaned.startsWith("#")) cleaned = cleaned.substring(1).trim();
        ResourceLocation id = ResourceLocation.tryParse(cleaned);
        return id == null ? null : TagKey.create(BuiltInRegistries.ITEM.key(), id);
    }



    private static String str(JsonObject args, String key) {
        try {
            return args != null && args.has(key) && !args.get(key).isJsonNull()
                    ? args.get(key).getAsString().trim() : "";
        } catch (RuntimeException e) {
            return "";
        }
    }
}
