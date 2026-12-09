package com.minesystem.client;

import com.minesystem.AisysMod;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.BlockEntityWithoutLevelRenderer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.entity.ItemRenderer;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;

/**
 * Draws the system terminal (docs/HANDOFF_FIRST_LINK.md).
 *
 * <p>{@code models/item/system_link.json} is a {@code builtin/entity} model carrying the usual flat-item
 * display transforms, so this renderer receives an already placed unit cube and draws one of two flat
 * models into it: the idle screen (a blinking cursor) or, while a call is on, the amber screen with its
 * waveform. Both screens are animated textures, so nothing here is per-frame state beyond the wobble.
 *
 * <p>The wobble is only applied in GUI slots, and only before the link: ±8° about a point near the bottom
 * of the item, faster while calling. In the hand, on the ground or in a frame the terminal holds still.
 */
@OnlyIn(Dist.CLIENT)
public final class TerminalItemRenderer extends BlockEntityWithoutLevelRenderer {

    @SuppressWarnings({"deprecation", "removal"})
    public static final ResourceLocation IDLE = new ResourceLocation(AisysMod.MODID, "item/system_terminal");
    @SuppressWarnings({"deprecation", "removal"})
    public static final ResourceLocation CALLING = new ResourceLocation(AisysMod.MODID, "item/system_terminal_calling");
    /** The wobble's pivot in item space: centred, near the bottom edge. */
    static final float PIVOT_X = 0.5f, PIVOT_Y = 0.12f;

    private static TerminalItemRenderer instance;

    private TerminalItemRenderer(Minecraft minecraft) {
        super(minecraft.getBlockEntityRenderDispatcher(), minecraft.getEntityModels());
    }

    public static TerminalItemRenderer instance() {
        if (instance == null) instance = new TerminalItemRenderer(Minecraft.getInstance());
        return instance;
    }

    @Override
    public void renderByItem(ItemStack stack, ItemDisplayContext context, PoseStack pose,
                             MultiBufferSource buffers, int light, int overlay) {
        Minecraft minecraft = Minecraft.getInstance();
        BakedModel model = minecraft.getModelManager().getModel(TerminalSummons.calling() ? CALLING : IDLE);
        if (model == null || model == minecraft.getModelManager().getMissingModel()) return;
        pose.pushPose();
        if (context == ItemDisplayContext.GUI) {
            float degrees = TerminalSummons.wobbleDegrees();
            if (degrees != 0f) {
                pose.translate(PIVOT_X, PIVOT_Y, 0.5f);
                pose.mulPose(Axis.ZP.rotationDegrees(degrees));
                pose.translate(-PIVOT_X, -PIVOT_Y, -0.5f);
            }
        }
        ItemRenderer items = minecraft.getItemRenderer();
        for (RenderType type : model.getRenderTypes(stack, true)) {
            items.renderModelLists(model, stack, light, overlay, pose,
                    ItemRenderer.getFoilBufferDirect(buffers, type, true, stack.hasFoil()));
        }
        pose.popPose();
    }
}
