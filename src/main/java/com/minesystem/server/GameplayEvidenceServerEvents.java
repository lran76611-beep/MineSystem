package com.minesystem.server;

import com.minesystem.net.GameplayEvidenceNetwork;
import com.minesystem.net.GameplayEvidencePacket;
import com.minesystem.recognize.GameplayEvidenceClassifier;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.boss.enderdragon.EnderDragon;
import net.minecraft.world.entity.boss.wither.WitherBoss;
import net.minecraft.world.item.ArmorItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TieredItem;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.living.LivingDeathEvent;
import net.minecraftforge.event.entity.living.LivingEntityUseItemEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.event.level.BlockEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/** Dedicated-server authority bridge. It emits only semantic events to their owning player. */
@Mod.EventBusSubscriber(modid = "minesystem", value = net.minecraftforge.api.distmarker.Dist.DEDICATED_SERVER)
public final class GameplayEvidenceServerEvents {
    private static final Map<UUID, Integer> SENT_THIS_TICK = new HashMap<>();
    private static final int MAX_EVENTS_PER_PLAYER_PER_TICK = 16;
    private GameplayEvidenceServerEvents() {}

    private static UUID stable(String text) {
        return UUID.nameUUIDFromBytes(("aisys:" + text).getBytes(StandardCharsets.UTF_8));
    }
    private static String itemId(net.minecraft.world.item.Item item) {
        ResourceLocation key = BuiltInRegistries.ITEM.getKey(item);
        return key == null ? null : key.toString();
    }
    private static int semanticArmorTier(ItemStack stack) {
        boolean[] t = new boolean[4];
        for (int i = 1; i <= 4; i++) t[i - 1] = stack.is(net.minecraft.tags.TagKey.create(
                net.minecraft.core.registries.Registries.ITEM,
                new ResourceLocation("minesystem", "affinity_equipment_tier_" + i)));
        return GameplayEvidenceClassifier.semanticTierLevel(t[0], t[1], t[2], t[3]);
    }
    private static void send(ServerPlayer p, UUID eventId, String type, String subject, String detail,
                             String narration, String dimension, int delta, boolean once) {
        int count = SENT_THIS_TICK.getOrDefault(p.getUUID(), 0);
        if (count >= MAX_EVENTS_PER_PLAYER_PER_TICK) return;
        SENT_THIS_TICK.put(p.getUUID(), count + 1);
        try {
            GameplayEvidenceNetwork.send(p, new GameplayEvidencePacket(eventId, type, subject,
                    detail, narration, dimension, delta, once));
        } catch (IllegalArgumentException ignored) { }
    }
    @SubscribeEvent public static void tick(TickEvent.ServerTickEvent event) {
        if (event.phase == TickEvent.Phase.END) SENT_THIS_TICK.clear();
    }
    @SubscribeEvent public static void craft(PlayerEvent.ItemCraftedEvent e) {
        if (!(e.getEntity() instanceof ServerPlayer p)) return;
        ItemStack stack = e.getCrafting();
        if (stack.isEmpty()) return;
        String key = itemId(stack.getItem());
        if (key == null) return;
        int level = stack.getItem() instanceof TieredItem tier
                ? net.minecraftforge.common.TierSortingRegistry.getSortedTiers().indexOf(tier.getTier()) : 0;
        if (stack.getItem() instanceof ArmorItem armor) {
            var mat = armor.getMaterial();
            level = mat == net.minecraft.world.item.ArmorMaterials.NETHERITE ? 4
                    : mat == net.minecraft.world.item.ArmorMaterials.DIAMOND ? 3
                    : mat == net.minecraft.world.item.ArmorMaterials.IRON ? 2
                    : mat == net.minecraft.world.item.ArmorMaterials.CHAIN || mat == net.minecraft.world.item.ArmorMaterials.GOLD ? 1
                    : semanticArmorTier(stack);
        }
        String bucket = GameplayEvidenceClassifier.meaningfulToolTier(key,
                stack.getItem() instanceof ArmorItem ? "armor" : "tiered_tool", level);
        UUID craftId = stable(bucket == null ? "craft:" + key : "equipment:" + bucket);
        String name = stack.getHoverName().getString();
        send(p, craftId, "first_craft", key, bucket == null ? name : bucket, "第一次合成 " + name,
                bucket == null ? "" : "regard", bucket == null ? 0 : 1, false);
        String mod = GameplayEvidenceClassifier.modNamespace(key);
        if (mod != null) send(p, stable("mod:" + mod), "first_craft", key, name,
                "第一次接触 " + mod, "curiosity", 1, false);
    }
    @SubscribeEvent public static void finish(LivingEntityUseItemEvent.Finish e) {
        if (e.isCanceled() || !(e.getEntity() instanceof ServerPlayer p)) return;
        String key = itemId(e.getItem().getItem());
        String mod = GameplayEvidenceClassifier.successfulModUseNamespace(key, true);
        if (mod != null) send(p, stable("mod:" + mod), "first_mod_use", mod, "",
                "第一次成功使用 " + mod + " 的物品", "curiosity", 1, true);
    }
    @SubscribeEvent(priority = net.minecraftforge.eventbus.api.EventPriority.LOWEST)
    public static void place(BlockEvent.EntityPlaceEvent e) {
        if (!GameplayEvidenceClassifier.successfulPlacement(e.isCanceled(), true)
                || !(e.getEntity() instanceof ServerPlayer p)) return;
        ResourceLocation key = BuiltInRegistries.BLOCK.getKey(e.getPlacedBlock().getBlock());
        if (key == null) return;
        var tag = net.minecraft.tags.TagKey.create(net.minecraft.core.registries.Registries.BLOCK,
                new ResourceLocation("minesystem", "affinity_workstations"));
        boolean tagged = e.getPlacedBlock().getBlock().builtInRegistryHolder().is(tag);
        if (GameplayEvidenceClassifier.isWorkstation(key.toString(), tagged))
            send(p, stable("station:" + key), "first_workstation", key.toString(), key.toString(),
                    "第一次放置工作台或机器", "regard", 1, true);
    }
    @SubscribeEvent public static void dimension(PlayerEvent.PlayerChangedDimensionEvent e) {
        if (e.getEntity() instanceof ServerPlayer p) {
            String key = e.getTo().location().toString();
            send(p, stable("dimension:" + key), "first_dimension", key, key,
                    "第一次进入" + key, "curiosity", 1, true);
        }
    }
    @SubscribeEvent public static void login(PlayerEvent.PlayerLoggedInEvent e) {
        if (e.getEntity() instanceof ServerPlayer p) {
            String date = LocalDate.now(ZoneId.systemDefault()).toString();
            send(p, stable("login:" + date), "first_login_day", date, "",
                    "今天第一次一起游玩", "familiarity", 1, true);
        }
    }
    @SubscribeEvent(priority = net.minecraftforge.eventbus.api.EventPriority.LOWEST)
    public static void bossDeath(LivingDeathEvent e) {
        if (e.isCanceled()) return;
        if (!(e.getEntity() instanceof EnderDragon || e.getEntity() instanceof WitherBoss)
                || !(e.getSource().getEntity() instanceof ServerPlayer p)) return;
        String key = BuiltInRegistries.ENTITY_TYPE.getKey(e.getEntity().getType()).toString();
        String name = e.getEntity().getName().getString();
        send(p, stable("boss:" + key), "milestone", key, "击败 " + name,
                "击败了" + name, "regard", 8, true);
    }
}
