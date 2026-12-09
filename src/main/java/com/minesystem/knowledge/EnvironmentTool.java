package com.minesystem.knowledge;

import com.minesystem.agent.Tool;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import net.minecraft.SharedConstants;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.fml.loading.FMLLoader;

import java.util.ArrayList;
import java.util.List;

/**
 * What the companion is running on: game and loader versions, and which mods are loaded.
 *
 * <p>Without this the model cannot answer "what version is this" or "is Create here",
 * and worse, it will guess: a question about a mod it has never heard of in this pack
 * gets answered from general knowledge, which is how a confident answer about something
 * that is not installed gets produced. The list is the ground truth for that.
 *
 * <p>{@code list_mods} exists as a flag rather than a separate tool because the versions
 * are cheap and almost always wanted together with the count; the full name list is the
 * only part that can be large, so it is the part that is opt-in and paginated.
 */
@OnlyIn(Dist.CLIENT)
public final class EnvironmentTool implements Tool {

    /** Enough to answer a question without dumping the whole pack. */
    private static final int DEFAULT_LIMIT = 60;
    private static final int MAX_LIMIT = 400;

    @Override public String name() {
        return "pack_info";
    }

    @Override public String description() {
        return "Report what this instance is running: Minecraft version, Forge version, "
                + "Java, the mod loader, and how many mods are loaded. Use it to answer "
                + "questions about the pack itself, and before saying anything about a mod — "
                + "if a mod is not in this list it is not installed, and you must not answer "
                + "from general knowledge as if it were. Pass list_mods=true to see the "
                + "loaded mod names/ids (paged); search=name only checks whether one mod is present. "
                + "A search with no match means that mod is not in this pack.";
    }

    @Override public JsonObject parametersSchema() {
        JsonObject schema = new JsonObject();
        schema.addProperty("type", "object");
        JsonObject props = new JsonObject();

        JsonObject listMods = new JsonObject();
        listMods.addProperty("type", "boolean");
        listMods.addProperty("description",
                "Also list the loaded mods (id, name, version). Off by default because a large "
                        + "pack has hundreds.");
        props.add("list_mods", listMods);

        JsonObject search = new JsonObject();
        search.addProperty("type", "string");
        search.addProperty("description",
                "Only list mods whose id or name contains this text. Implies list_mods.");
        props.add("search", search);

        JsonObject limit = new JsonObject();
        limit.addProperty("type", "integer");
        limit.addProperty("description", "Mods per page when listing (default " + DEFAULT_LIMIT
                + ", max " + MAX_LIMIT + ").");
        props.add("limit", limit);

        JsonObject offset = new JsonObject();
        offset.addProperty("type", "integer");
        offset.addProperty("description", "Skip this many mods, to page through the list.");
        props.add("offset", offset);

        schema.add("properties", props);
        return schema;
    }

    @Override public String execute(JsonObject args) {
        // One line of versions, then the mod list only when asked for. How to ask is in the description.
        String head = ReceiptText.t("minesystem.receipt.pack.head", SharedConstants.getCurrentVersion().getName(), forgeVersion(),
                System.getProperty("java.version"), System.getProperty("os.name"), ModList.get().getMods().size());

        boolean list = bool(args, "list_mods");
        String search = str(args, "search");
        if (!search.isBlank()) list = true;
        if (!list) return head;

        List<String> lines = modLines(search);
        if (lines.isEmpty()) return head + "\n" + ReceiptText.t("minesystem.receipt.pack.none", search);

        int limit = clamp(intArg(args, "limit", DEFAULT_LIMIT), 1, MAX_LIMIT);
        int offset = Math.max(0, intArg(args, "offset", 0));
        int from = Math.min(offset, lines.size());
        int to = Math.min(lines.size(), from + limit);

        Receipt receipt = Receipt.of(head);
        receipt.row(search.isBlank() ? ReceiptText.t("minesystem.receipt.pack.list", lines.size())
                : ReceiptText.t("minesystem.receipt.pack.listMatch", search, lines.size()));
        for (String line : lines.subList(from, to)) receipt.row("- " + line);
        if (from > 0 || to < lines.size()) {
            receipt.next(to < lines.size()
                    ? ReceiptText.t("minesystem.receipt.page.next", from + 1, to, lines.size(), to)
                    : ReceiptText.t("minesystem.receipt.page.last", from + 1, to, lines.size()));
        }
        return receipt.build();
    }

    /** One line per mod, id first so the model gets the id it needs for other tools. */
    private static List<String> modLines(String search) {
        String needle = search.trim().toLowerCase(java.util.Locale.ROOT);
        List<String> lines = new ArrayList<>();
        // Sorted by id, so paging is stable across calls.
        ModList.get().getMods().stream()
                .sorted(java.util.Comparator.comparing(m -> m.getModId(),
                        java.util.Comparator.naturalOrder()))
                .forEach(info -> {
                    String id = info.getModId();
                    String name = info.getDisplayName();
                    if (!needle.isEmpty()
                            && !id.toLowerCase(java.util.Locale.ROOT).contains(needle)
                            && !name.toLowerCase(java.util.Locale.ROOT).contains(needle)) {
                        return;
                    }
                    lines.add(id + "  " + name + "  " + info.getVersion());
                });
        return lines;
    }

    private static String forgeVersion() {
        try {
            String version = FMLLoader.versionInfo().forgeVersion();
            return version == null || version.isBlank() ? "unknown" : version;
        } catch (Throwable t) {
            return "unknown";
        }
    }

    private static String str(JsonObject args, String key) {
        if (args == null || !args.has(key) || args.get(key).isJsonNull()) return "";
        try {
            return args.get(key).getAsString().trim();
        } catch (RuntimeException e) {
            return "";
        }
    }

    private static boolean bool(JsonObject args, String key) {
        if (args == null || !args.has(key) || args.get(key).isJsonNull()) return false;
        try {
            return args.get(key).getAsBoolean();
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static int intArg(JsonObject args, String key, int fallback) {
        if (args == null || !args.has(key) || args.get(key).isJsonNull()) return fallback;
        try {
            return args.get(key).getAsInt();
        } catch (RuntimeException e) {
            return fallback;
        }
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }
}
