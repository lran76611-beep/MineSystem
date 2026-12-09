package com.minesystem.server;

import com.minesystem.AisysMod;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraftforge.event.entity.living.LivingDeathEvent;
import net.minecraftforge.event.entity.player.AdvancementEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.event.entity.player.PlayerXpEvent;
import net.minecraftforge.event.level.BlockEvent;
import net.minecraftforge.eventbus.api.Event;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

/** Routes authoritative gameplay observations to each player's server-owned progress ledgers. */
@Mod.EventBusSubscriber(modid = AisysMod.MODID)
public final class ServerConditionEvents {
    private ServerConditionEvents() {
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void onLivingDeath(LivingDeathEvent event) {
        Entity attacker = event.getSource().getEntity();
        if (!(attacker instanceof Player)) {
            Entity direct = event.getSource().getDirectEntity();
            if (direct instanceof Projectile projectile) attacker = projectile.getOwner();
        }
        if (attacker instanceof ServerPlayer player) dispatch(event, player);
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void onItemCrafted(PlayerEvent.ItemCraftedEvent event) {
        if (event.getEntity() instanceof ServerPlayer player) dispatch(event, player);
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void onItemSmelted(PlayerEvent.ItemSmeltedEvent event) {
        if (event.getEntity() instanceof ServerPlayer player) dispatch(event, player);
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void onEntityPlace(BlockEvent.EntityPlaceEvent event) {
        if (event.getEntity() instanceof ServerPlayer player) dispatch(event, player);
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void onAdvancement(AdvancementEvent event) {
        if (event.getEntity() instanceof ServerPlayer player) dispatch(event, player);
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void onPickupXp(PlayerXpEvent.PickupXp event) {
        if (event.getEntity() instanceof ServerPlayer player) dispatch(event, player);
    }

    private static void dispatch(Event event, ServerPlayer player) {
        if (event == null || player == null || player.getServer() == null) return;
        if (event.isCancelable() && event.isCanceled()) return;
        QuestAuthority.gameplayEvent(player, event);
        GoalAuthority.gameplayEvent(player, event);
    }
}
