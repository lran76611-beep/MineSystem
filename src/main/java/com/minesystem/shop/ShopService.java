package com.minesystem.shop;

import com.minesystem.goals.BaseGoal;
import com.minesystem.goals.GoalProgress;
import com.minesystem.goals.GoalRegistry;
import com.minesystem.goals.GoalSet;
import com.minesystem.net.AisysNetwork;
import com.minesystem.net.ShopResultPacket;
import com.minesystem.net.ShopSyncPacket;
import com.minesystem.server.QuestLedger;
import com.minesystem.server.ServerRewards;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.logging.LogUtils;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.TagParser;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraftforge.fml.loading.FMLPaths;
import net.minecraftforge.network.PacketDistributor;
import org.slf4j.Logger;

import java.io.File;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * The server half of the shop: the balance, purchases and the snapshot clients see.
 *
 * <p>Everything that changes a balance or moves an item runs here, on the server thread. A client
 * only asks ({@code ShopBuyPacket}) and is told the outcome ({@code ShopResultPacket}) and the new
 * state ({@code ShopSyncPacket}).
 */
public final class ShopService {

    private static final Logger LOGGER = LogUtils.getLogger();

    private ShopService() {
    }

    // ---- configuration -----------------------------------------------------

    public static File shopDir() {
        return FMLPaths.CONFIGDIR.get().resolve("minesystem/shop").toFile();
    }

    /** Reads the shop folder (seeding it on the first run) and returns the problems found. */
    public static List<String> reload() {
        return ShopConfig.load(shopDir(), id -> itemById(id) != null).problems;
    }

    /** Sends every online player a fresh snapshot, after a reload. */
    public static void syncAll(MinecraftServer server) {
        if (server != null) for (ServerPlayer player : server.getPlayerList().getPlayers()) sync(player);
    }

    // ---- points ------------------------------------------------------------

    /** Credits points as a reward; settled with nothing to do when the amount is not positive. */
    public static ServerRewards.Outcome grantPoints(ServerPlayer player, int amount, String kind, String label) {
        if (player == null || player.getServer() == null) return ServerRewards.Outcome.FAILED;
        if (amount <= 0) return ServerRewards.Outcome.SETTLED;
        adjust(player.getServer(), player, amount, kind, label);
        LOGGER.info("[minesystem] granted {} shop points to {} ({})", amount, player.getName().getString(), label);
        return ServerRewards.Outcome.GRANTED;
    }

    /**
     * Moves a balance by {@code delta}, never below zero, records the line and tells the player.
     *
     * @return the new balance
     */
    public static long adjust(MinecraftServer server, ServerPlayer player, long delta, String kind, String label) {
        ShopLedger ledger = ShopLedger.of(server);
        ShopLedger.Account account = ledger.account(player.getUUID());
        long before = account.points;
        account.points = ShopRules.balanceAfter(before, delta);
        long moved = account.points - before;
        if (moved != 0) account.addLine(new ShopLedger.Line(System.currentTimeMillis(), moved, kind, label == null ? "" : label));
        ledger.setDirty();
        sync(player);
        return account.points;
    }

    /** Sets a balance outright, for the admin command. */
    public static long set(MinecraftServer server, ServerPlayer player, long value) {
        long current = balance(server, player);
        return adjust(server, player, Math.max(0, value) - current, "admin", "");
    }

    public static long balance(MinecraftServer server, ServerPlayer player) {
        ShopLedger.Account account = ShopLedger.of(server).peek(player.getUUID());
        return account == null ? 0 : account.points;
    }

    private static long saturatingAdd(long a, long b) {
        long sum = a + b;
        if (((a ^ sum) & (b ^ sum)) < 0) return b > 0 ? Long.MAX_VALUE : Long.MIN_VALUE;
        return sum;
    }

    // ---- buying ------------------------------------------------------------

    /** A client asking to buy; an empty id is a request for a fresh snapshot. */
    public static void buy(ServerPlayer player, String entryId, int quantity) {
        if (player == null || player.getServer() == null) return;
        if (entryId == null || entryId.isBlank()) {
            sync(player);
            return;
        }
        MinecraftServer server = player.getServer();
        ShopCatalog catalog = ShopConfig.current();
        ShopCatalog.Entry entry = catalog.entries.get(entryId);
        ShopLedger ledger = ShopLedger.of(server);
        ShopLedger.Account account = ledger.account(player.getUUID());
        long gameDay = gameDay(player);
        long now = System.currentTimeMillis();
        int bought = entry == null || entry.limit == null ? 0 : "forever".equals(entry.limit.per)
                ? account.totalPurchased(entry.id)
                : account.purchasedInWindow(entry.id, entry.limit.per, now, gameDay, ZoneId.systemDefault());
        boolean locked = entry != null && !lockedBy(player, entry).isEmpty();
        String refusal = ShopRules.refusal(entry, locked, bought, quantity, account.points);
        if (refusal != null) {
            result(player, entryId, false, refusal, 0);
            sync(player);
            return;
        }
        // Everything that can fail before anything moves is checked first, so a refusal costs nothing.
        ItemStack template = null;
        if (ShopCatalog.ITEM.equals(entry.type)) {
            template = stackFor(entry);
            if (template == null) {
                result(player, entryId, false, "minesystem.shop.result.failed", 0);
                return;
            }
        }
        long total = ShopRules.total(entry, quantity);
        account.points -= total;
        ShopRules.Purchase purchase = new ShopRules.Purchase(now, gameDay, quantity);
        account.addPurchase(entry.id, purchase);
        account.addLine(new ShopLedger.Line(now, -total, "buy", quantity > 1 ? entry.id + " ×" + quantity : entry.id));
        ledger.setDirty();

        boolean delivered = template != null ? giveItems(player, template, (long) entry.count * quantity)
                : runCommands(player, entry, quantity);
        if (!delivered) {
            // The points come back; a command that already ran cannot be undone, which is why
            // authors are told to write a set of commands that succeeds or fails together.
            account.undoPurchase(entry.id, purchase);
            account.points = saturatingAdd(account.points, total);
            account.addLine(new ShopLedger.Line(System.currentTimeMillis(), total, "refund", entry.id));
            ledger.setDirty();
            result(player, entryId, false, "minesystem.shop.result.refunded", 0);
        } else {
            LOGGER.info("[minesystem] {} bought {} x{} for {} points",
                    player.getName().getString(), entry.id, quantity, total);
            result(player, entryId, true, "minesystem.shop.result.bought", total);
        }
        sync(player);
    }

    /**
     * Looks an item id up in the item registry. Kept here rather than in the client-only
     * KnowledgeSupport: the dedicated server loads the shop through this class (DedicatedServerModInitTest).
     */
    private static Item itemById(String id) {
        if (id == null || id.isBlank()) return null;
        ResourceLocation location = ResourceLocation.tryParse(id.trim());
        if (location == null) return null;
        Item item = BuiltInRegistries.ITEM.get(location);
        return item == null || item == Items.AIR ? null : item;
    }

    private static ItemStack stackFor(ShopCatalog.Entry entry) {
        Item item = itemById(entry.item);
        if (item == null) return null;
        ItemStack stack = new ItemStack(item, 1);
        if (entry.nbt != null && !entry.nbt.isBlank()) {
            try {
                stack.setTag(TagParser.parseTag(entry.nbt));
            } catch (Exception e) {
                LOGGER.warn("[minesystem] shop entry {} has unreadable nbt: {}", entry.id, e.toString());
                return null;
            }
        }
        return stack;
    }

    /** Hands over {@code total} of a stack, in stack-sized pieces; what does not fit drops at the player's feet. */
    private static boolean giveItems(ServerPlayer player, ItemStack template, long total) {
        long remaining = Math.max(1, total);
        int max = Math.max(1, template.getMaxStackSize());
        while (remaining > 0) {
            int size = (int) Math.min(remaining, max);
            ItemStack stack = template.copy();
            stack.setCount(size);
            if (!player.getInventory().add(stack) || !stack.isEmpty()) player.drop(stack, false);
            remaining -= size;
        }
        return true;
    }

    private static boolean runCommands(ServerPlayer player, ShopCatalog.Entry entry, int quantity) {
        MinecraftServer server = player.getServer();
        if (server == null) return false;
        var source = player.createCommandSourceStack().withPermission(entry.permissionLevel).withSuppressedOutput();
        for (int i = 0; i < quantity; i++) {
            for (String command : entry.commands) {
                int result;
                try {
                    result = server.getCommands().performPrefixedCommand(source, command);
                } catch (Throwable t) {
                    LOGGER.warn("[minesystem] shop command '{}' failed: {}", command, t.toString());
                    return false;
                }
                if (result <= 0) {
                    LOGGER.warn("[minesystem] shop command '{}' for {} returned {}", command, entry.id, result);
                    return false;
                }
            }
        }
        return true;
    }

    private static long gameDay(ServerPlayer player) {
        return player.level().getDayTime() / 24000L;
    }

    // ---- unlocking ---------------------------------------------------------

    /** The goals still standing between the player and an entry; empty when it is unlocked. */
    static List<String> lockedBy(ServerPlayer player, ShopCatalog.Entry entry) {
        List<String> missing = new ArrayList<>();
        if (entry.requiredGoals().isEmpty()) return missing;
        QuestLedger.PlayerRecord record = QuestLedger.of(player.getServer()).peek(player.getUUID());
        for (String spec : entry.requiredGoals()) {
            if (spec == null || spec.isBlank()) continue;
            if (!goalDone(record, spec.trim())) missing.add(spec.trim());
        }
        return missing;
    }

    /** Whether a goal ({@code setId/goalId}, or a bare id in any set) is complete in the player's record. */
    static boolean goalDone(QuestLedger.PlayerRecord record, String spec) {
        if (record == null) return false;
        int slash = spec.indexOf('/');
        String set = slash > 0 ? spec.substring(0, slash) : null;
        String goal = slash > 0 ? spec.substring(slash + 1) : spec;
        for (Map.Entry<String, String> state : record.goalStates.entrySet()) {
            if (set != null && !set.equals(state.getKey())) continue;
            try {
                GoalProgress progress = GoalProgress.fromJson(JsonParser.parseString(state.getValue()).getAsJsonObject());
                if (progress.isCompleted(goal)) return true;
            } catch (Exception unreadable) {
                // A damaged goal state locks rather than unlocks.
            }
        }
        return false;
    }

    private static String goalTitle(String spec) {
        int slash = spec.indexOf('/');
        String setId = slash > 0 ? spec.substring(0, slash) : null;
        String goalId = slash > 0 ? spec.substring(slash + 1) : spec;
        try {
            for (GoalSet set : GoalRegistry.all().values()) {
                if (set == null || setId != null && !setId.equals(set.id)) continue;
                BaseGoal goal = set.node(goalId);
                if (goal != null && goal.title != null && !goal.title.isBlank()) return goal.title;
            }
        } catch (Throwable unavailable) {
            // No registry: the id is still a usable name.
        }
        return goalId;
    }

    // ---- what the client sees ----------------------------------------------

    public static void sync(ServerPlayer player) {
        if (player == null || player.getServer() == null) return;
        try {
            AisysNetwork.CHANNEL_INSTANCE.send(PacketDistributor.PLAYER.with(() -> player),
                    new ShopSyncPacket(snapshot(player).toString()));
        } catch (Throwable t) {
            LOGGER.warn("[minesystem] shop sync failed for {}: {}", player.getName().getString(), t.toString());
        }
    }

    private static void result(ServerPlayer player, String entryId, boolean ok, String key, long spent) {
        AisysNetwork.CHANNEL_INSTANCE.send(PacketDistributor.PLAYER.with(() -> player),
                new ShopResultPacket(entryId == null ? "" : entryId, ok, key, spent));
    }

    /** The player's view of the shop: tiers, catalogue with their own limits and locks, balance, history. */
    public static JsonObject snapshot(ServerPlayer player) {
        ShopCatalog catalog = ShopConfig.current();
        ShopLedger.Account account = ShopLedger.of(player.getServer()).peek(player.getUUID());
        long now = System.currentTimeMillis();
        long gameDay = gameDay(player);
        JsonObject root = new JsonObject();
        root.addProperty("available", true);
        root.addProperty("balance", account == null ? 0 : account.points);
        JsonObject currency = new JsonObject();
        currency.addProperty("name", catalog.tiers.currency.name == null ? "" : catalog.tiers.currency.name);
        currency.addProperty("nameKey", catalog.tiers.currency.nameKey == null ? "" : catalog.tiers.currency.nameKey);
        currency.addProperty("unit", catalog.tiers.currency.unit == null ? "" : catalog.tiers.currency.unit);
        root.add("currency", currency);
        root.addProperty("allowItemRewards", catalog.tiers.ai != null && catalog.tiers.ai.allowItemRewards);
        JsonArray tiers = new JsonArray();
        for (ShopCatalog.Tier tier : catalog.tiers.tiers) {
            JsonObject t = new JsonObject();
            t.addProperty("id", tier.id);
            t.addProperty("points", tier.points);
            t.addProperty("label", tier.label);
            t.addProperty("labelKey", tier.labelKey);
            t.addProperty("hint", tier.hint);
            tiers.add(t);
        }
        root.add("tiers", tiers);
        JsonArray categories = new JsonArray();
        for (ShopCatalog.Category category : catalog.orderedCategories()) {
            JsonObject c = new JsonObject();
            c.addProperty("id", category.id);
            c.addProperty("label", category.label);
            c.addProperty("labelKey", category.labelKey);
            c.addProperty("icon", category.icon);
            categories.add(c);
        }
        root.add("categories", categories);
        JsonArray entries = new JsonArray();
        for (ShopCatalog.Entry entry : catalog.entries.values()) {
            if (entry.hidden) continue;
            JsonObject e = new JsonObject();
            e.addProperty("id", entry.id);
            e.addProperty("category", entry.category);
            e.addProperty("price", entry.price);
            e.addProperty("type", entry.type);
            e.addProperty("item", entry.item);
            e.addProperty("count", entry.count);
            e.addProperty("name", entry.name);
            e.addProperty("nameKey", entry.nameKey);
            e.addProperty("description", entry.description);
            e.addProperty("descriptionKey", entry.descriptionKey);
            e.addProperty("line", entry.line);
            e.addProperty("lineKey", entry.lineKey);
            if (!entry.contents.isEmpty()) {
                JsonArray contents = new JsonArray();
                for (ShopCatalog.Content content : entry.contents) {
                    JsonObject c = new JsonObject();
                    c.addProperty("item", content.item);
                    c.addProperty("count", content.count);
                    contents.add(c);
                }
                e.add("contents", contents);
            }
            e.addProperty("icon", entry.iconId());
            if (entry.limit != null) {
                int bought = "forever".equals(entry.limit.per)
                        ? (account == null ? 0 : account.totalPurchased(entry.id))
                        : (account == null ? 0 : account.purchasedInWindow(entry.id, entry.limit.per,
                        now, gameDay, ZoneId.systemDefault()));
                e.addProperty("limit", entry.limit.count);
                e.addProperty("per", entry.limit.per);
                e.addProperty("bought", bought);
            }
            List<String> missing = lockedBy(player, entry);
            if (!missing.isEmpty()) {
                JsonArray lock = new JsonArray();
                for (String spec : missing) lock.add(goalTitle(spec));
                e.add("lockedBy", lock);
            }
            entries.add(e);
        }
        root.add("entries", entries);
        JsonArray log = new JsonArray();
        if (account != null) {
            for (ShopLedger.Line line : account.log) {
                JsonObject l = new JsonObject();
                l.addProperty("at", line.at());
                l.addProperty("delta", line.delta());
                l.addProperty("kind", line.kind());
                l.addProperty("label", line.label());
                log.add(l);
            }
        }
        root.add("log", log);
        return root;
    }
}
