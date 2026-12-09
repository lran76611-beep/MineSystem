package com.minesystem.knowledge;

import com.minesystem.agent.Tool;
import com.google.gson.JsonObject;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Lists grouped inventory totals or separate, addressable current stack instances. */
@OnlyIn(Dist.CLIENT)
public final class InventoryTool implements Tool {

    /** Stacks scanned per query. A player inventory is 36 slots plus armour and offhand. */
    private static final int SCAN_LIMIT = 512;

    @Override public String name() { return "list_inventory"; }

    @Override public String description() {
        return "List what the player is carrying. Pass 'search' to filter by item name or id, or omit "
                + "it to list everything. By default rows are grouped by item kind and totals are summed. "
                + "Set 'by_slot' to true for one row per nonempty stack instance (same-id stacks stay separate); "
                + "each row includes its current count, id and canonical slot selector. Then call item_info "
                + "with that 'slot' to read the instance's advanced tooltip. Pagination shows only the current "
                + "page, and never dumps every tooltip into the inventory listing.";
    }

    @Override public JsonObject parametersSchema() {
        JsonObject schema = new JsonObject();
        schema.addProperty("type", "object");
        JsonObject props = new JsonObject();
        JsonObject search = new JsonObject();
        search.addProperty("type", "string");
        search.addProperty("description", "Match against item name or id, e.g. 木头 or oak_log. Empty lists everything. Prefer one specific word.");
        props.add("search", search);
        JsonObject bySlot = new JsonObject();
        bySlot.addProperty("type", "boolean");
        bySlot.addProperty("description", "One row per nonempty stack instance with selectors such as main:0, armor:0, and offhand. Off by default; grouped item totals are returned instead.");
        props.add("by_slot", bySlot);
        Pagination.addProperties(props);
        schema.add("properties", props);
        return schema;
    }

    @Override public String execute(JsonObject args) {
        String search = str(args, "search");
        Pagination page = Pagination.of(args);
        boolean bySlot = bool(args, "by_slot");
        return KnowledgeSupport.onClientThread(() -> {
            var minecraft = net.minecraft.client.Minecraft.getInstance();
            if (minecraft == null || minecraft.level == null) return ReceiptText.error("minesystem.receipt.error.noWorld");
            Object capturedLevel = minecraft.level;
            LocalPlayer capturedPlayer = minecraft.player;
            if (capturedPlayer == null) return ReceiptText.error("minesystem.receipt.error.noWorld");
            String result = describe(search, bySlot, page, capturedPlayer);
            if (minecraft.level != capturedLevel || minecraft.player != capturedPlayer) {
                return ReceiptText.error("minesystem.receipt.error.worldChanged");
            }
            return result;
        }, ReceiptText.error("minesystem.receipt.inventory.error.failed"));
    }

    private String describe(String search, boolean bySlot, Pagination page, LocalPlayer player) {
        List<String[]> raw = collect(player);
        List<String[]> found = rowsForDisplay(raw, search, bySlot);
        if (found.isEmpty()) {
            return search == null || search.isBlank()
                    ? ReceiptText.t("minesystem.receipt.inventory.empty")
                    : ReceiptText.t("minesystem.receipt.inventory.noMatch", search.trim());
        }

        StringBuilder sb = new StringBuilder();
        boolean filtered = search != null && !search.isBlank();
        String head = bySlot
                ? (filtered ? ReceiptText.t("minesystem.receipt.inventory.head.slotsMatch", search.trim(), found.size())
                            : ReceiptText.t("minesystem.receipt.inventory.head.slots", found.size()))
                : (filtered ? ReceiptText.t("minesystem.receipt.inventory.head.match", search.trim(), found.size())
                            : ReceiptText.t("minesystem.receipt.inventory.head", found.size()));
        sb.append(head).append('\n');

        for (String[] row : page.window(found)) {
            sb.append("- ").append(row[1]).append('×').append(row[2]);
            if (bySlot) sb.append("  [").append(row[3]).append(']');
            sb.append("  (").append(row[0]).append(")\n");
        }
        sb.append(page.note(found.size()));
        return sb.toString().trim();
    }

    /** Raw nonempty stack rows: {id, display name, count, canonical slot selector}. */
    private List<String[]> collect(LocalPlayer player) {
        List<String[]> raw = new ArrayList<>();
        var inventory = player.getInventory();
        addSlots(raw, inventory.items, "main");
        addSlots(raw, inventory.armor, "armor");
        addSlots(raw, inventory.offhand, "offhand");
        return raw;
    }

    private void addSlots(List<String[]> raw, List<ItemStack> stacks, String slotPrefix) {
        if (stacks == null) return;
        int scanned = 0;
        for (int index = 0; index < stacks.size(); index++) {
            if (scanned++ >= SCAN_LIMIT) return;
            ItemStack stack = stacks.get(index);
            if (stack == null || stack.isEmpty()) continue;
            String id = KnowledgeSupport.idOf(stack);
            if (id.isEmpty()) continue;
            String selector = slotPrefix.equals("offhand") ? "offhand" : slotPrefix + ":" + index;
            raw.add(new String[]{id, name(stack), Integer.toString(stack.getCount()), selector});
        }
    }

    /** Keeps the old grouped semantics intact while by-slot presentation retains every input row. */
    static List<String[]> rowsForDisplay(List<String[]> raw, String search, boolean bySlot) {
        return filterAndSort(bySlot ? raw : merge(raw), search);
    }

    /**
     * Folds the same registry item across slots into one row with a total. Kept as a pure helper
     * for count-oriented callers and tests; instance listings deliberately do not use it.
     */
    static List<String[]> merge(List<String[]> raw) {
        Map<String, String[]> byId = new LinkedHashMap<>();
        for (String[] row : raw) {
            if (row == null || row.length < 3) continue;
            String[] existing = byId.get(row[0]);
            if (existing == null) {
                byId.put(row[0], new String[]{row[0], row[1], row[2], row.length > 3 ? row[3] : ""});
            } else {
                existing[2] = Integer.toString(parse(existing[2]) + parse(row[2]));
            }
        }
        return new ArrayList<>(byId.values());
    }

    /** Keeps rows matching a keyword and puts the largest count first. */
    static List<String[]> filterAndSort(List<String[]> rows, String search) {
        String needle = search == null ? "" : search.trim().toLowerCase(Locale.ROOT);
        List<String[]> out = new ArrayList<>();
        for (String[] row : rows) {
            if (row == null || row.length < 3) continue;
            if (!needle.isEmpty()
                    && !row[0].toLowerCase(Locale.ROOT).contains(needle)
                    && !(row[1] != null && row[1].toLowerCase(Locale.ROOT).contains(needle))) {
                continue;
            }
            out.add(row);
        }
        out.sort(Comparator.comparingInt((String[] row) -> -parse(row[2]))
                .thenComparing(row -> row[1] == null ? "" : row[1]));
        return out;
    }

    private static String name(ItemStack stack) {
        try {
            return ItemTooltipSupport.visibleText(stack.getHoverName());
        } catch (Throwable t) {
            return ReceiptText.t("minesystem.receipt.inventory.unknownItem");
        }
    }

    private static int parse(String value) {
        try {
            return Integer.parseInt(value);
        } catch (RuntimeException e) {
            return 0;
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
}
