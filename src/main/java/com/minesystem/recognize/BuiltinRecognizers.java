package com.minesystem.recognize;

import com.minesystem.affinity.Affinity;
import com.minesystem.journal.JournalEntry;
import net.minecraft.client.Minecraft;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.core.registries.Registries;
import net.minecraft.tags.TagKey;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.boss.enderdragon.EnderDragon;
import net.minecraft.world.entity.boss.wither.WitherBoss;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ArmorItem;
import net.minecraft.world.item.ArmorMaterials;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TieredItem;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import net.minecraftforge.event.entity.living.LivingDeathEvent;
import net.minecraftforge.event.entity.living.LivingEntityUseItemEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.event.level.BlockEvent;

import java.util.List;
import java.util.Locale;

/** The built-in, deliberately evidence-bounded gameplay recognizers. */
@OnlyIn(Dist.CLIENT)
final class BuiltinRecognizers {
    private BuiltinRecognizers() {}

    static List<GameplayRecognizer> all() {
        return List.of(new FirstCraft(), new ChangedDimension(), new FirstSuccessfulModUse(),
                new FirstWorkstation(), new NotableKill(), new Death(), new LoggedIn());
    }

    /** Forge commonly supplies a logical-server entity; authenticate by account UUID, not object identity. */
    private static boolean isLocalPlayer(Player player) {
        Minecraft minecraft = Minecraft.getInstance();
        return minecraft != null && minecraft.player != null && player != null
                && GameplayEvidenceClassifier.sameOwner(player.getUUID(), minecraft.player.getUUID());
    }

    private static String itemName(ItemStack stack) {
        try { return stack.getHoverName().getString(); }
        catch (Throwable ignored) { return String.valueOf(BuiltInRegistries.ITEM.getKey(stack.getItem())); }
    }
    /** Vanilla armor has a concrete material; mod armor must opt into one explicit tier tag. */
    private static int vanillaArmorLevel(ItemStack stack) {
        if (!(stack.getItem() instanceof ArmorItem armor)) return 0;
        var material = armor.getMaterial();
        if (material == ArmorMaterials.NETHERITE) return 4;
        if (material == ArmorMaterials.DIAMOND) return 3;
        if (material == ArmorMaterials.IRON) return 2;
        if (material == ArmorMaterials.CHAIN || material == ArmorMaterials.GOLD) return 1;
        return semanticArmorLevel(stack);
    }
    private static int semanticArmorLevel(ItemStack stack) {
        boolean[] tags = new boolean[4];
        for (int i = 1; i <= 4; i++) {
            var tag = TagKey.create(Registries.ITEM, new ResourceLocation("minesystem", "affinity_equipment_tier_" + i));
            tags[i - 1] = stack.is(tag);
        }
        return GameplayEvidenceClassifier.semanticTierLevel(tags[0], tags[1], tags[2], tags[3]);
    }


    static String dimensionLabel(String dimension) {
        if (dimension == null) return "";
        String path = dimension.contains(":") ? dimension.substring(dimension.indexOf(':') + 1) : dimension;
        return switch (path.toLowerCase(Locale.ROOT)) {
            case "the_nether" -> "下界";
            case "the_end" -> "末地";
            case "overworld" -> "主世界";
            default -> path;
        };
    }

    /** Keep ordinary first-craft journal facts, but award Regard only for typed tool progression. */
    private static final class FirstCraft implements GameplayRecognizer {
        public String id() { return "first_craft"; }
        public Recognition recognize(Object event) {
            if (!(event instanceof PlayerEvent.ItemCraftedEvent crafted) || !isLocalPlayer(crafted.getEntity())) return null;
            ItemStack stack = crafted.getCrafting();
            if (stack == null || stack.isEmpty()) return null;
            ResourceLocation itemId = BuiltInRegistries.ITEM.getKey(stack.getItem());
            if (itemId == null) return null;
            String registryId = itemId.toString();
            String name = itemName(stack);
            Recognition recognition = Recognition.note(JournalEntry.FIRST_CRAFT, registryId, name, "第一次合成 " + name);
            int tierLevel = stack.getItem() instanceof TieredItem tiered
                    ? net.minecraftforge.common.TierSortingRegistry.getSortedTiers().indexOf(tiered.getTier())
                    : vanillaArmorLevel(stack);
            String bucket = GameplayEvidenceClassifier.meaningfulToolTier(registryId,
                    stack.getItem() instanceof ArmorItem ? "armor" : "tiered_tool", tierLevel);
            if (bucket != null) {
                recognition = recognition.withRegard(1)
                        .withAffinityEventId(Affinity.REGARD, "recognition:equipment_progression:" + bucket);
            }
            String mod = GameplayEvidenceClassifier.modNamespace(registryId);
            if (mod != null) {
                recognition = recognition.withAffinity(Affinity.CURIOSITY, 1)
                        .withAffinityEventId(Affinity.CURIOSITY, "recognition:first_mod_play:" + mod);
            }
            return recognition.withExpression("smile");
        }
    }

    private static final class ChangedDimension implements GameplayRecognizer {
        public String id() { return "changed_dimension"; }
        public Recognition recognize(Object event) {
            if (!(event instanceof PlayerEvent.PlayerChangedDimensionEvent changed) || !isLocalPlayer(changed.getEntity())) return null;
            String dimension = changed.getTo().location().toString();
            String label = dimensionLabel(dimension);
            return Recognition.note(JournalEntry.FIRST_DIMENSION, dimension, label, "第一次进入" + label)
                    .withAffinity(Affinity.CURIOSITY, 1).withExpression("smile");
        }
    }

    /** Finish is emitted after successful item use; click/interaction intent is intentionally ignored. */
    private static final class FirstSuccessfulModUse implements GameplayRecognizer {
        public String id() { return "first_mod_use"; }
        public Recognition recognize(Object event) {
            if (!(event instanceof LivingEntityUseItemEvent.Finish finish) || finish.isCanceled()
                    || !(finish.getEntity() instanceof Player player) || !isLocalPlayer(player)) return null;
            ItemStack stack = finish.getItem();
            if (stack == null || stack.isEmpty()) return null;
            ResourceLocation id = BuiltInRegistries.ITEM.getKey(stack.getItem());
            String mod = GameplayEvidenceClassifier.successfulModUseNamespace(id == null ? null : id.toString(), true);
            if (mod == null) return null;
            return Recognition.note("first_mod_use", mod, "", "第一次成功使用 " + mod + " 的物品")
                    .withAffinity(Affinity.CURIOSITY, 1)
                    .withAffinityEventId(Affinity.CURIOSITY, "recognition:first_mod_play:" + mod)
                    .withExpression("smile");
        }
    }

    /** Explicit vanilla registry support plus the public datapack/mod block-tag contract. */
    private static final class FirstWorkstation implements GameplayRecognizer {
        public String id() { return "first_workstation"; }
        public Recognition recognize(Object event) {
            if (!(event instanceof BlockEvent.EntityPlaceEvent placed)
                    || !GameplayEvidenceClassifier.successfulPlacement(placed.isCanceled(), true)
                    || !(placed.getEntity() instanceof Player player) || !isLocalPlayer(player)) return null;
            ResourceLocation id = BuiltInRegistries.BLOCK.getKey(placed.getPlacedBlock().getBlock());
            boolean tagged = placed.getPlacedBlock().getBlock().builtInRegistryHolder().is(TagKey.create(
                    Registries.BLOCK, new ResourceLocation("minesystem", "affinity_workstations")));
            if (id == null || !GameplayEvidenceClassifier.isWorkstation(id.toString(), tagged)) return null;
            String key = id.toString();
            return Recognition.note("first_workstation", key, key, "第一次放置工作台或机器")
                    .withRegard(1).withOnce().withExpression("smile");
        }
    }

    private static final class NotableKill implements GameplayRecognizer {
        public String id() { return "notable_kill"; }
        public Recognition recognize(Object event) {
            if (!(event instanceof LivingDeathEvent death) || death.isCanceled()) return null;
            LivingEntity dead = death.getEntity();
            if (dead == null || dead.level() == null || dead.level().isClientSide()) return null;
            if (!(death.getSource().getEntity() instanceof Player player) || !isLocalPlayer(player)) return null;
            if (!(dead instanceof EnderDragon) && !(dead instanceof WitherBoss)) return null;
            ResourceLocation id = BuiltInRegistries.ENTITY_TYPE.getKey(dead.getType());
            if (id == null) return null;
            String name = dead.getName().getString();
            return Recognition.note(JournalEntry.MILESTONE, id.toString(), "击败 " + name, "击败了" + name)
                    .withRegard(8).withOnce().withExpression("smile");
        }
    }

    private static final class Death implements GameplayRecognizer {
        public String id() { return "death"; }
        public Recognition recognize(Object event) {
            if (!(event instanceof LivingDeathEvent death) || !(death.getEntity() instanceof Player player)
                    || !isLocalPlayer(player)) return null;
            String cause = death.getSource() == null ? "" : death.getSource().getLocalizedDeathMessage(player).getString();
            return Recognition.note(JournalEntry.DEATH, String.valueOf(System.currentTimeMillis()), cause,
                    "死了" + (cause.isBlank() ? "" : "（" + cause + "）"));
        }
    }

    private static final class LoggedIn implements GameplayRecognizer {
        public String id() { return "logged_in"; }
        public Recognition recognize(Object event) {
            if (!(event instanceof PlayerEvent.PlayerLoggedInEvent login) || !isLocalPlayer(login.getEntity())) return null;
            String day = java.time.LocalDate.now(java.time.ZoneId.systemDefault()).toString();
            return Recognition.note("first_login_day", day, "", "今天第一次一起游玩")
                    .withAffinity(Affinity.FAMILIARITY, 1);
        }
    }
}
