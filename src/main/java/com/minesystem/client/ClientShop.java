package com.minesystem.client;

import com.minesystem.knowledge.ReceiptText;
import com.minesystem.net.AisysNetwork;
import com.minesystem.net.ShopBuyPacket;
import com.minesystem.net.ShopResultPacket;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.logging.LogUtils;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import org.slf4j.Logger;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * The client's copy of the shop: whatever the server last said, and nothing the client decided.
 *
 * <p>The page, the quest tool's tier list and the agent's {@code query_shop} all read this. Buying
 * only sends a request; the balance changes when the server's next snapshot arrives.
 */
@OnlyIn(Dist.CLIENT)
public final class ClientShop {

    private static final Logger LOGGER = LogUtils.getLogger();
    private static volatile JsonObject snapshot;
    private static volatile ShopResultPacket lastResult;
    private static volatile long previousBalance;
    private static volatile long lastBalanceIncreaseAt;
    private static final List<Runnable> LISTENERS = new CopyOnWriteArrayList<>();

    private ClientShop() {
    }

    public static void onSync(String json) {
        long oldBalance = available() ? balance() : -1L;
        JsonObject next;
        try {
            next = JsonParser.parseString(json).getAsJsonObject();
        } catch (Exception e) {
            LOGGER.warn("[minesystem] unreadable shop snapshot: {}", e.toString());
            return;
        }
        snapshot = next;
        long newBalance = available() ? balance() : -1L;
        if (oldBalance >= 0L && newBalance > oldBalance) {
            previousBalance = oldBalance;
            lastBalanceIncreaseAt = System.currentTimeMillis();
        }
        notifyListeners();
    }

    public static void onResult(ShopResultPacket result) {
        lastResult = result;
        notifyListeners();
    }

    public static void reset() {
        snapshot = null;
        lastResult = null;
        previousBalance = 0L;
        lastBalanceIncreaseAt = 0L;
        notifyListeners();
    }

    public static void addListener(Runnable listener) {
        if (listener != null) LISTENERS.add(listener);
    }

    public static void removeListener(Runnable listener) {
        LISTENERS.remove(listener);
    }

    private static void notifyListeners() {
        for (Runnable listener : LISTENERS) {
            try {
                listener.run();
            } catch (Throwable t) {
                LOGGER.warn("[minesystem] shop listener failed: {}", t.toString());
            }
        }
    }

    /** True once the server has sent a shop; a server without this mod's server half never does. */
    public static boolean available() {
        JsonObject current = snapshot;
        return current != null && current.has("available") && current.get("available").getAsBoolean();
    }

    public static JsonObject snapshot() {
        return snapshot;
    }

    public static ShopResultPacket takeResult() {
        ShopResultPacket result = lastResult;
        lastResult = null;
        return result;
    }

    public static long balance() {
        JsonObject current = snapshot;
        return current == null || !current.has("balance") ? 0 : current.get("balance").getAsLong();
    }

    /** Balance immediately prior to the most recent positive sync delta, for HUD beam roll-up. */
    public static long previousBalance() {
        return previousBalance;
    }

    /** Wall-clock ms when {@link #balance()} last increased via {@link #onSync}. */
    public static long lastBalanceIncreaseAt() {
        return lastBalanceIncreaseAt;
    }

    public static boolean allowItemRewards() {
        JsonObject current = snapshot;
        // Before any snapshot (no server half) nothing is priced by a shop, so nothing is held back.
        return current == null || !current.has("allowItemRewards") || current.get("allowItemRewards").getAsBoolean();
    }

    public static JsonArray tiers() {
        JsonObject current = snapshot;
        return current == null || !current.has("tiers") ? new JsonArray() : current.getAsJsonArray("tiers");
    }

    public static JsonArray entries() {
        JsonObject current = snapshot;
        return current == null || !current.has("entries") ? new JsonArray() : current.getAsJsonArray("entries");
    }

    public static JsonArray categories() {
        JsonObject current = snapshot;
        return current == null || !current.has("categories") ? new JsonArray() : current.getAsJsonArray("categories");
    }

    public static JsonArray log() {
        JsonObject current = snapshot;
        return current == null || !current.has("log") ? new JsonArray() : current.getAsJsonArray("log");
    }

    public static JsonObject entry(String id) {
        for (JsonElement element : entries()) {
            JsonObject entry = element.getAsJsonObject();
            if (str(entry, "id").equals(id)) return entry;
        }
        return null;
    }

    /** The currency's name in the player's language, e.g. "系统积分" / "System points". */
    public static String currencyName() {
        JsonObject current = snapshot;
        JsonObject currency = current == null || !current.has("currency") ? new JsonObject() : current.getAsJsonObject("currency");
        return labelOf(currency, "name", "nameKey", ReceiptText.t("minesystem.shop.currency"));
    }

    /** The currency's short unit ("分"), or the name when the catalogue gives none. */
    public static String currencyUnit() {
        JsonObject current = snapshot;
        JsonObject currency = current == null || !current.has("currency") ? new JsonObject() : current.getAsJsonObject("currency");
        String unit = str(currency, "unit");
        return unit.isBlank() ? ReceiptText.t("minesystem.shop.unit") : unit;
    }

    /** A label that may be given as text or as a language key; the key wins when the language has it. */
    public static String labelOf(JsonObject object, String textField, String keyField, String fallback) {
        String key = str(object, keyField);
        if (!key.isBlank()) {
            String translated = ReceiptText.t(key);
            if (!translated.equals(key)) return translated;
        }
        String text = str(object, textField);
        return text.isBlank() ? fallback : text;
    }

    /** A tier's label in the player's language. */
    public static String tierLabel(JsonObject tier) {
        return labelOf(tier, "label", "labelKey", str(tier, "id"));
    }

    /** An entry's display name: its own, else the item's, else its id. */
    public static String entryName(JsonObject entry) {
        String own = labelOf(entry, "name", "nameKey", "");
        if (!own.isBlank()) return own;
        String item = str(entry, "item");
        if (!item.isBlank()) {
            String name = com.minesystem.tasks.StepText.name("", item);
            if (name != null && !name.isBlank()) return name;
        }
        return str(entry, "id");
    }

    public static String entryDescription(JsonObject entry) {
        return labelOf(entry, "description", "descriptionKey", "");
    }

    /**
     * What she says about an entry on the shop page: the author's {@code line} / {@code lineKey}, else the
     * entry's description. Written by the pack author; the shop never asks the model for it.
     */
    public static String entryLine(JsonObject entry) {
        return labelOf(entry, "line", "lineKey", entryDescription(entry));
    }

    /** A command entry's display-only contents ({@code [{item, count}]}); empty when it lists none. */
    public static JsonArray contents(JsonObject entry) {
        if (entry == null || !entry.has("contents") || !entry.get("contents").isJsonArray()) return new JsonArray();
        return entry.getAsJsonArray("contents");
    }

    /** An item id's display name in the player's language, or the id when it is unknown. */
    public static String itemName(String item) {
        if (item == null || item.isBlank()) return "";
        String name = com.minesystem.tasks.StepText.name("", item);
        return name == null || name.isBlank() ? item : name;
    }

    /** Asks the server for a fresh snapshot. */
    public static boolean requestRefresh() {
        return send(new ShopBuyPacket("", 0));
    }

    public static boolean buy(String entryId, int quantity) {
        if (entryId == null || entryId.isBlank()) return false;
        return send(new ShopBuyPacket(entryId, quantity));
    }

    private static boolean send(ShopBuyPacket packet) {
        if (!ClientQuestAuthority.canReachServer()) return false;
        try {
            AisysNetwork.CHANNEL_INSTANCE.sendToServer(packet);
            return true;
        } catch (Throwable t) {
            LOGGER.warn("[minesystem] shop request failed: {}", t.toString());
            return false;
        }
    }

    public static String str(JsonObject object, String key) {
        if (object == null || !object.has(key) || object.get(key).isJsonNull()) return "";
        try {
            return object.get(key).getAsString();
        } catch (Exception notAString) {
            return "";
        }
    }

    public static long num(JsonObject object, String key, long fallback) {
        if (object == null || !object.has(key)) return fallback;
        try {
            return object.get(key).getAsLong();
        } catch (Exception notANumber) {
            return fallback;
        }
    }
}
