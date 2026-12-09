package com.minesystem.knowledge;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.tags.TagKey;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.ComposterBlock;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import net.minecraftforge.common.ForgeHooks;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * The ways to use or obtain an item that are not recipes.
 *
 * <p>Taken from JEI's approach: it does not show only what the recipe manager holds, it derives
 * "recipes" for things the game never models as one - what a furnace will burn, what a composter
 * accepts, what repairs a tool, what a tag puts an item in. Without these, a question like "what
 * do I do with this sapling" has no answer even though the game plainly has several.
 *
 * <p>Each way names the block it happens at, so the answer says <em>where</em> as well as what -
 * the same role JEI's catalysts play. The honest limitation: there is no registry of catalysts, so
 * for vanilla blocks the mapping is exact and for a modded station nothing is assumed (the caller
 * reports the recipe type instead of guessing a machine name).
 */
@OnlyIn(Dist.CLIENT)
public final class RecipeWays {

    /** One way to use or obtain an item, outside the recipe manager. */
    public record Way(String station, String description) {
    }

    /** How many tags to name before the answer becomes a wall of text. */
    private static final int MAX_TAGS = 4;

    private RecipeWays() {
    }

    /** Every non-recipe way this item is involved in, in a stable order. */
    public static List<Way> forItem(String itemId) {
        List<Way> ways = new ArrayList<>();
        Item item = KnowledgeSupport.byId(itemId);
        if (item == null || item == Items.AIR) return ways;

        ItemStack stack = new ItemStack(item);

        int burn = burnTime(stack);
        if (burn > 0) {
            ways.add(new Way(ReceiptText.t("minesystem.receipt.way.fuel.station"),
                    ReceiptText.t("minesystem.receipt.way.fuel", burn / 200)));
        }

        float compost = compostChance(item);
        if (compost > 0) {
            ways.add(new Way(ReceiptText.t("minesystem.receipt.way.compost.station"),
                    ReceiptText.t("minesystem.receipt.way.compost", Math.round(compost * 100))));
        }

        if (isRepairable(stack)) {
            ways.add(new Way(ReceiptText.t("minesystem.receipt.way.repair.station"),
                    ReceiptText.t("minesystem.receipt.way.repair")));
        }

        List<String> tags = tagsOf(stack);
        if (!tags.isEmpty()) {
            ways.add(new Way(ReceiptText.t("minesystem.receipt.way.tags.station"),
                    ReceiptText.t("minesystem.receipt.way.tags", String.join(", ", tags))));
        }

        if (item instanceof BlockItem) {
            // Said plainly, because a client cannot read loot tables: this is the case where
            // "no recipe produces it" would otherwise read as "unobtainable".
            ways.add(new Way(ReceiptText.t("minesystem.receipt.way.block.station"),
                    ReceiptText.t("minesystem.receipt.way.block")));
        }

        return ways;
    }

    /** How long an item burns, in ticks, or 0 when it does not. */
    static int burnTime(ItemStack stack) {
        try {
            return ForgeHooks.getBurnTime(stack, null);
        } catch (Throwable t) {
            return 0;
        }
    }

    /** The composter's chance for an item, or 0 when it is not compostable. */
    static float compostChance(Item item) {
        try {
            return ComposterBlock.COMPOSTABLES.getFloat(item);
        } catch (Throwable t) {
            return 0f;
        }
    }

    /** Whether an item has durability, which is what makes the anvil and grindstone apply. */
    static boolean isRepairable(ItemStack stack) {
        try {
            return stack.isDamageableItem();
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * The tags an item belongs to, Minecraft's own first.
     *
     * <p>Walks the tag names rather than asking the item: iterating is a certain API and this runs
     * once for one item, so the cost is a few thousand comparisons and nothing to cache.
     */
    static List<String> tagsOf(ItemStack stack) {
        List<String> tags = new ArrayList<>();
        try {
            for (var names = BuiltInRegistries.ITEM.getTagNames().iterator(); names.hasNext(); ) {
                TagKey<Item> tag = names.next();
                if (!stack.is(tag)) continue;
                // A single-member tag says nothing the item's own name did not already: it is
                // noise in an answer, so only real groups are named.
                int size = BuiltInRegistries.ITEM.getTag(tag).map(set -> set.size()).orElse(0);
                if (size >= 2) tags.add("#" + tag.location());
            }
        } catch (Throwable t) {
            // A registry that is not ready: the other ways are still worth returning.
        }
        tags.sort(Comparator.comparingInt(RecipeWays::tagRank));
        if (tags.size() > MAX_TAGS) {
            List<String> trimmed = new ArrayList<>(tags.subList(0, MAX_TAGS));
            trimmed.add(ReceiptText.t("minesystem.receipt.way.tags.more", tags.size()));
            return trimmed;
        }
        return tags;
    }

    /** Minecraft's own tags first, then Forge's, then the common convention, then the rest. */
    private static int tagRank(String tag) {
        if (tag.startsWith("#minecraft:")) return 0;
        if (tag.startsWith("#forge:")) return 1;
        if (tag.startsWith("#c:")) return 2;
        return 3;
    }
}