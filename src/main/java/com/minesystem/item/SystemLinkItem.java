package com.minesystem.item;

import com.minesystem.AisysMod;
import com.minesystem.chat.ModTag;
import net.minecraft.ChatFormatting;
import net.minecraft.client.renderer.BlockEntityWithoutLevelRenderer;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Rarity;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.level.Level;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.extensions.common.IClientItemExtensions;
import net.minecraftforge.fml.DistExecutor;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.function.Consumer;

/**
 * The system terminal: where the companion is chosen and brought online (docs/HANDOFF_FIRST_LINK.md).
 *
 * <p>Reached through an in-world object rather than a key, because until the player has picked a persona
 * and a save none of the keys do anything. Before the link it wobbles in its slot and, every so often, a
 * loaded persona calls out through it ({@code TerminalSummons}); using it boots the first-link page, and the
 * link consumes it. After the link a leftover terminal (a crafted spare, an old save's book) opens the
 * persona's saves.
 *
 * <p>The id stays {@code system_link} so the "system book" of older saves turns into the terminal.
 */
public class SystemLinkItem extends Item {

    public SystemLinkItem() {
        super(new Properties().stacksTo(1).rarity(Rarity.RARE));
    }

    @Override
    public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
        ItemStack stack = player.getItemInHand(hand);
        if (level.isClientSide()) {
            // Client-only screens; DistExecutor keeps client classes off the server path.
            DistExecutor.unsafeRunWhenOn(Dist.CLIENT, () -> () -> {
                var context = AisysMod.companion();
                if (context != null && context.isActivated()) {
                    com.minesystem.client.AisysSavesScreen.reopen();
                } else {
                    com.minesystem.client.TerminalSummons.answered();
                    com.minesystem.client.AisysFirstLinkScreen.open();
                }
            });
        }
        return InteractionResultHolder.sidedSuccess(stack, level.isClientSide());
    }

    @Override
    public void appendHoverText(ItemStack stack, @Nullable Level level, List<Component> tooltip, TooltipFlag flag) {
        tooltip.add(Component.translatable("item.minesystem.system_link.tip"));
        tooltip.add(Component.translatable("item.minesystem.system_link.recipe").withStyle(ChatFormatting.GRAY));
    }

    /** The wobble, the calling screen and the waveform are drawn by a custom item renderer. */
    @Override
    public void initializeClient(Consumer<IClientItemExtensions> consumer) {
        consumer.accept(new IClientItemExtensions() {
            @Override
            public BlockEntityWithoutLevelRenderer getCustomRenderer() {
                return com.minesystem.client.TerminalItemRenderer.instance();
            }
        });
    }

    /** Whether the player carries a terminal anywhere in their inventory. */
    public static boolean carries(Player player) {
        Inventory inventory = player.getInventory();
        for (List<ItemStack> section : List.of(inventory.items, inventory.offhand, inventory.armor)) {
            for (ItemStack stack : section) {
                if (stack.getItem() instanceof SystemLinkItem) return true;
            }
        }
        return false;
    }

    /** Grants one to the player unless they already carry it. */
    public static void grant(ServerPlayer player) {
        if (carries(player)) return;
        ItemStack link = new ItemStack(AisysMod.SYSTEM_LINK.get());
        if (!player.getInventory().add(link)) player.drop(link, false);
        // The mod's tag: this runs on the server side, where no persona is loaded to name, and the
        // message is about an item being handed over rather than about the character speaking.
        player.sendSystemMessage(Component.literal(ModTag.prefix())
                .append(Component.translatable("minesystem.link.granted")));
    }
}
