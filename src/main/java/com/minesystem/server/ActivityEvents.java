package com.minesystem.server;

import com.minesystem.AisysMod;
import com.minesystem.activity.ActivityEvent;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.server.ServerStoppingEvent;
import net.minecraftforge.common.util.FakePlayer;
import net.minecraftforge.event.entity.living.LivingDamageEvent;
import net.minecraftforge.event.entity.living.LivingDeathEvent;
import net.minecraftforge.event.entity.player.PlayerContainerEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.event.level.BlockEvent;
import net.minecraftforge.eventbus.api.Event;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

/** Collects accepted server facts only; this path is isolated from progress and relationship systems. */
@Mod.EventBusSubscriber(modid = AisysMod.MODID)
public final class ActivityEvents {
    private ActivityEvents() { }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void onEnvironmentTick(TickEvent.ServerTickEvent event) {
        if (event.phase == TickEvent.Phase.END) ActivityEnvironmentStreams.tick(event.getServer());
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void onEnvironmentLogout(PlayerEvent.PlayerLoggedOutEvent event) {
        if (event.getEntity() instanceof ServerPlayer player) ActivityEnvironmentStreams.logout(player);
    }

    @SubscribeEvent
    public static void onEnvironmentStop(ServerStoppingEvent event) {
        ActivityEnvironmentStreams.clear();
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void onBlockBreak(BlockEvent.BreakEvent event) {
        if (!accepted(event) || event.getState() == null || !eligiblePlayer(event.getPlayer())) return;
        String blockId = registryId(BuiltInRegistries.BLOCK.getKey(event.getState().getBlock()));
        ActivityEvent fact = blockBreak(blockId, now());
        if (fact != null) ActivityStreams.record((ServerPlayer) event.getPlayer(), fact);
    }

    /** Forge fires ItemPickupEvent after pickup processing; the collision event is only a prediction. */
    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void onItemPickup(PlayerEvent.ItemPickupEvent event) {
        if (!accepted(event) || !eligiblePlayer(event.getEntity())) return;
        recordItemOutput(event.getEntity(), ActivityEvent.Kind.PICKUP, event.getStack());
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void onItemCrafted(PlayerEvent.ItemCraftedEvent event) {
        if (!accepted(event) || !eligiblePlayer(event.getEntity())) return;
        ItemStack stack = event.getCrafting();
        recordItemOutput(event.getEntity(), ActivityEvent.Kind.CRAFT, stack);
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void onItemSmelted(PlayerEvent.ItemSmeltedEvent event) {
        if (!accepted(event) || !eligiblePlayer(event.getEntity())) return;
        ItemStack stack = event.getSmelting();
        recordItemOutput(event.getEntity(), ActivityEvent.Kind.SMELT, stack);
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void onLivingDeath(LivingDeathEvent event) {
        if (!accepted(event)) return;
        Entity victim = event.getEntity();
        if (victim instanceof ServerPlayer player && eligiblePlayer(player)) {
            ActivityEvent death = occurrence(ActivityEvent.Kind.DEATH, entityId(player), now());
            if (death != null) ActivityStreams.record(player, death);
        }
        ServerPlayer attacker = resolveAttacker(event.getSource().getEntity(), event.getSource().getDirectEntity());
        if (attacker == null || !eligiblePlayer(attacker) || attacker == victim) return;
        ActivityEvent kill = occurrence(ActivityEvent.Kind.KILL, entityId(victim), now());
        if (kill != null) ActivityStreams.record(attacker, kill);
    }

    /** LivingDamageEvent is the final damage value, after invulnerability checks and mitigation. */
    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void onLivingDamage(LivingDamageEvent event) {
        if (!accepted(event) || !(event.getEntity() instanceof ServerPlayer player) || !eligiblePlayer(player)
                || !Float.isFinite(event.getAmount()) || event.getAmount() <= 0.0F) return;
        ActivityEvent hurt = occurrence(ActivityEvent.Kind.HURT, entityId(player), now());
        if (hurt != null) ActivityStreams.record(player, hurt);
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void onBlockPlace(BlockEvent.EntityPlaceEvent event) {
        if (!accepted(event) || !(event.getEntity() instanceof ServerPlayer player) || !eligiblePlayer(player)) return;
        String blockId = registryId(BuiltInRegistries.BLOCK.getKey(event.getPlacedBlock().getBlock()));
        ActivityEvent fact = blockPlacement(blockId, now());
        if (fact != null) ActivityStreams.record(player, fact);
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void onContainerOpen(PlayerContainerEvent.Open event) {
        if (!accepted(event) || !eligiblePlayer(event.getEntity())) return;
        ServerPlayer player = (ServerPlayer) event.getEntity();
        if (event.getContainer() == null || event.getContainer() == player.inventoryMenu) return;
        String menuId = registryId(BuiltInRegistries.MENU.getKey(event.getContainer().getType()));
        ActivityEvent fact = occurrence(ActivityEvent.Kind.OPEN, menuId, now());
        if (fact != null) ActivityStreams.record(player, fact);
    }

    private static void recordItemOutput(Player player, ActivityEvent.Kind kind, ItemStack stack) {
        if (stack == null || stack.isEmpty()) return;
        ServerPlayer owner = (ServerPlayer) player;
        if (stack.getCount() > ActivityEvent.MAX_COUNT) ActivityStreams.markIncomplete(owner);
        ActivityEvent fact = itemOutput(kind, itemId(stack), stack.getCount(), now());
        if (fact != null) ActivityStreams.record(owner, fact);
    }

    static boolean accepted(Event event) {
        return event != null && (!event.isCancelable() || !event.isCanceled());
    }

    static boolean serverActor(Player player, boolean clientSide) {
        return !clientSide && player instanceof ServerPlayer && !(player instanceof FakePlayer);
    }

    private static boolean eligiblePlayer(Player player) {
        return player != null && serverActor(player, player.level().isClientSide)
                && ((ServerPlayer) player).getServer() != null;
    }

    static ServerPlayer resolveAttacker(Entity attacker, Entity direct) {
        if (attacker instanceof ServerPlayer player) return player;
        if (direct instanceof Projectile projectile && projectile.getOwner() instanceof ServerPlayer player) return player;
        return null;
    }

    static ActivityEvent blockBreak(String blockId, long time) {
        return fact(ActivityEvent.Kind.BREAK, blockId, time, 1, 1);
    }

    static ActivityEvent blockPlacement(String blockId, long time) {
        return fact(ActivityEvent.Kind.PLACE, blockId, time, 1, 1);
    }

    static ActivityEvent itemOutput(ActivityEvent.Kind kind, String itemId, int count, long time) {
        if (kind != ActivityEvent.Kind.PICKUP && kind != ActivityEvent.Kind.CRAFT && kind != ActivityEvent.Kind.SMELT)
            return null;
        return count <= 0 ? null : fact(kind, itemId, time, Math.min(count, (int) ActivityEvent.MAX_COUNT), 1);
    }

    private static ActivityEvent occurrence(ActivityEvent.Kind kind, String subject, long time) {
        return fact(kind, subject, time, 0, 1);
    }

    private static ActivityEvent fact(ActivityEvent.Kind kind, String subject, long time, long amount, long occurrences) {
        if (subject == null || subject.isBlank() || time < 0) return null;
        try {
            return new ActivityEvent(kind, subject, time, time, amount, occurrences, ActivityEvent.Source.SERVER);
        } catch (IllegalArgumentException invalidRegistryId) {
            return null;
        }
    }

    private static String itemId(ItemStack stack) {
        return stack == null || stack.isEmpty() ? null : registryId(BuiltInRegistries.ITEM.getKey(stack.getItem()));
    }

    private static String entityId(Entity entity) {
        return entity == null ? null : registryId(BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType()));
    }

    private static String registryId(net.minecraft.resources.ResourceLocation id) {
        return id == null ? null : id.toString();
    }

    private static long now() {
        return Math.max(0L, System.currentTimeMillis());
    }
}
