package com.minesystem.shop;

import com.minesystem.agent.Tool;
import com.minesystem.client.ClientShop;
import com.minesystem.client.ui.AisysShopUi;
import com.minesystem.knowledge.ReceiptText;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;

import java.util.ArrayList;
import java.util.List;

/**
 * Lets the companion read the shop: the balance, the tier table and what is on sale.
 *
 * <p>Read-only on purpose. Spending a player's points is theirs to do on the shop page; the
 * companion can say what something costs and how far off it is, not buy it.
 */
@OnlyIn(Dist.CLIENT)
public final class QueryShopTool implements Tool {

    private static final int DEFAULT_LIMIT = 15;
    private static final int MAX_LIMIT = 40;

    @Override public String name() { return "query_shop"; }

    @Override public String description() {
        return "Read the pack's shop: the player's point balance, the reward tiers and the entries on sale with "
                + "their prices, purchase limits and lock state. Filter by text or category. Read-only: you cannot "
                + "buy for the player.";
    }

    @Override public JsonObject parametersSchema() {
        JsonObject schema = new JsonObject();
        schema.addProperty("type", "object");
        JsonObject props = new JsonObject();
        props.add("query", property("string", "Optional text matched against entry names, descriptions and item ids."));
        props.add("category", property("string", "Optional category id."));
        props.add("limit", property("integer", "How many entries to list, 1-40; default 15."));
        schema.add("properties", props);
        return schema;
    }

    private static JsonObject property(String type, String description) {
        JsonObject property = new JsonObject();
        property.addProperty("type", type);
        property.addProperty("description", description);
        return property;
    }

    @Override public String execute(JsonObject args) {
        if (!ClientShop.available()) return ReceiptText.error("minesystem.receipt.shop.error.unavailable");
        String query = args != null && args.has("query") ? args.get("query").getAsString() : "";
        String category = args != null && args.has("category") ? args.get("category").getAsString() : "";
        int limit = DEFAULT_LIMIT;
        try {
            if (args != null && args.has("limit")) limit = args.get("limit").getAsInt();
        } catch (Exception ignored) {
            // keep the default
        }
        limit = Math.max(1, Math.min(MAX_LIMIT, limit));
        return render(query, category, limit);
    }

    static String render(String query, String category, int limit) {
        long balance = ClientShop.balance();
        List<JsonObject> matches = AisysShopUi.filter(ClientShop.entries(), category, query, ClientShop::entryName);
        StringBuilder out = new StringBuilder();
        out.append(ReceiptText.t("minesystem.receipt.shop.head", ClientShop.currencyName(), balance,
                ClientShop.entries().size(), Math.min(limit, matches.size()))).append('\n');
        List<String> tiers = new ArrayList<>();
        for (JsonElement element : ClientShop.tiers()) {
            JsonObject tier = element.getAsJsonObject();
            tiers.add(ClientShop.str(tier, "id") + "=" + ClientShop.num(tier, "points", 0));
        }
        if (!tiers.isEmpty()) out.append(ReceiptText.t("minesystem.receipt.shop.tiers", String.join(", ", tiers))).append('\n');
        if (matches.isEmpty()) out.append(ReceiptText.t("minesystem.receipt.shop.none")).append('\n');
        for (int i = 0; i < Math.min(limit, matches.size()); i++) {
            JsonObject entry = matches.get(i);
            String name = ClientShop.entryName(entry);
            long count = ClientShop.num(entry, "count", 1);
            if ("item".equals(ClientShop.str(entry, "type")) && count > 1) name += " ×" + count;
            StringBuilder suffix = new StringBuilder();
            if (entry.has("limit")) suffix.append(ReceiptText.t("minesystem.receipt.shop.suffix.limit",
                    ClientShop.num(entry, "limit", 0), ClientShop.num(entry, "bought", 0)));
            AisysShopUi.State state = AisysShopUi.state(entry, balance);
            if (state == AisysShopUi.State.LOCKED) {
                List<String> goals = new ArrayList<>();
                for (JsonElement goal : entry.getAsJsonArray("lockedBy")) goals.add(goal.getAsString());
                suffix.append(ReceiptText.t("minesystem.receipt.shop.suffix.locked", String.join(", ", goals)));
            } else if (state == AisysShopUi.State.SHORT) {
                suffix.append(ReceiptText.t("minesystem.receipt.shop.suffix.short",
                        ClientShop.num(entry, "price", 0) - balance));
            }
            out.append(ReceiptText.t("minesystem.receipt.shop.row", name, ClientShop.str(entry, "id"),
                    ClientShop.num(entry, "price", 0), suffix.toString())).append('\n');
        }
        out.append(ReceiptText.t("minesystem.receipt.shop.note"));
        return out.toString();
    }
}
