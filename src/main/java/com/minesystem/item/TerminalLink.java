package com.minesystem.item;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;

import java.util.List;

/**
 * The server's record that a player has linked the system, and the terminal's removal on that link.
 *
 * <p>The link itself (persona, save, model) is client state the server never sees, so the server keeps one
 * flag of its own: set when the client reports the link, read when deciding whether a joining player gets
 * a terminal. It lives under {@link Player#PERSISTED_NBT_TAG} so it survives death and dimension changes.
 */
public final class TerminalLink {

    static final String KEY = "minesystem.linked";
    static final String INITIAL_SETTLED_KEY = "minesystem.initial_grant_settled";

    private TerminalLink() {
    }

    public static boolean isLinked(Player player) {
        return isLinked(player.getPersistentData());
    }

    public static void markLinked(Player player) {
        markLinked(player.getPersistentData());
    }

    public static boolean isInitialGrantSettled(Player player) {
        return isInitialGrantSettled(player.getPersistentData());
    }

    public static void markInitialGrantSettled(Player player) {
        markInitialGrantSettled(player.getPersistentData());
    }

    static boolean isLinked(CompoundTag persistentData) {
        return persistentData.getCompound(Player.PERSISTED_NBT_TAG).getBoolean(KEY);
    }

    static void markLinked(CompoundTag persistentData) {
        CompoundTag kept = persistentData.getCompound(Player.PERSISTED_NBT_TAG);
        kept.putBoolean(KEY, true);
        kept.putBoolean(INITIAL_SETTLED_KEY, true);
        persistentData.put(Player.PERSISTED_NBT_TAG, kept);
    }

    static boolean isInitialGrantSettled(CompoundTag persistentData) {
        return persistentData.getCompound(Player.PERSISTED_NBT_TAG).getBoolean(INITIAL_SETTLED_KEY);
    }

    static void markInitialGrantSettled(CompoundTag persistentData) {
        CompoundTag kept = persistentData.getCompound(Player.PERSISTED_NBT_TAG);
        kept.putBoolean(INITIAL_SETTLED_KEY, true);
        persistentData.put(Player.PERSISTED_NBT_TAG, kept);
    }

    enum ReportAction { NONE, REMOVE_ONE_SILENT, REMOVE_ALL_AND_NOTIFY }

    static ReportAction planReport(CompoundTag persistentData, java.util.UUID playerId, boolean consume) {
        boolean grantedThisLogin = SystemLinkGrant.consumeSessionGrant(playerId);
        markLinked(persistentData);
        if (consume) return ReportAction.REMOVE_ALL_AND_NOTIFY;
        return grantedThisLogin ? ReportAction.REMOVE_ONE_SILENT : ReportAction.NONE;
    }

    /**
     * Applies a client's report. {@code consume} is the activation itself: every terminal the player carries
     * goes, wherever it sits (the design keeps one terminal, but a crafted spare is not left behind). Without
     * it the report records an existing client link; if the server had just handed out a terminal during this
     * login before hearing from the client, that one login-granted terminal is silently reclaimed while any
     * crafted spare from an earlier linked session stays untouched.
     */
    public static void report(ServerPlayer player, boolean consume) {
        ReportAction action = planReport(player.getPersistentData(), player.getUUID(), consume);
        if (action == ReportAction.REMOVE_ALL_AND_NOTIFY) {
            int removed = removeTerminals(player);
            if (removed > 0) {
                player.displayClientMessage(Component.translatable("minesystem.terminal.absorbed"), true);
            }
        } else if (action == ReportAction.REMOVE_ONE_SILENT) {
            removeOneTerminal(player);
        }
    }

    /** Removes at most one terminal stack (used to reclaim a spurious login grant). */
    static int removeOneTerminal(ServerPlayer player) {
        return removeTerminals(player, 1);
    }

    /** Removes every terminal from the inventory and the cursor; returns how many stacks went. */
    static int removeTerminals(ServerPlayer player) {
        return removeTerminals(player, Integer.MAX_VALUE);
    }

    private static int removeTerminals(ServerPlayer player, int maxCount) {
        if (maxCount <= 0) return 0;
        int removed = 0;
        Inventory inventory = player.getInventory();
        for (List<ItemStack> section : List.of(inventory.items, inventory.offhand, inventory.armor)) {
            for (int i = 0; i < section.size() && removed < maxCount; i++) {
                if (section.get(i).getItem() instanceof SystemLinkItem) {
                    section.set(i, ItemStack.EMPTY);
                    removed++;
                }
            }
        }
        if (removed < maxCount) {
            ItemStack carried = player.containerMenu.getCarried();
            if (carried.getItem() instanceof SystemLinkItem) {
                player.containerMenu.setCarried(ItemStack.EMPTY);
                removed++;
            }
        }
        if (removed > 0) {
            inventory.setChanged();
            player.containerMenu.broadcastChanges();
        }
        return removed;
    }
}
