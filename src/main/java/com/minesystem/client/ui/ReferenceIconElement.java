package com.minesystem.client.ui;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import com.minesystem.chat.reference.ChatReference;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import com.sighs.apricityui.render.Base;
import com.sighs.apricityui.render.Graph;
import com.sighs.apricityui.render.Rect;
import com.sighs.apricityui.spi.AuiItemRenderRequest;
import com.sighs.apricityui.spi.AuiServices;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.material.Fluid;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import net.minecraftforge.client.extensions.common.IClientFluidTypeExtensions;
import net.minecraftforge.registries.ForgeRegistries;

/** Renders one validated registry reference through Minecraft's current native models. */
@OnlyIn(Dist.CLIENT)
public final class ReferenceIconElement extends Element {
    private static final int ICON_SIZE = 16;
    private String observedKind = "";
    private String observedId = "";
    private String fallback = "marker";
    private boolean targetResolved;
    private ItemStack stack;
    private Fluid fluid;

    public ReferenceIconElement(Document document) {
        super(document, ReferenceIcons.RENDERER_TAG);
    }

    @Override
    protected void onInitFromDom(Element origin) {
        syncTarget();
    }

    @Override
    public void setAttribute(String name, String value) {
        super.setAttribute(name, value);
        if (isTargetAttribute(name)) syncTarget();
    }

    @Override
    public void removeAttribute(String name) {
        super.removeAttribute(name);
        if (isTargetAttribute(name)) syncTarget();
    }

    private static boolean isTargetAttribute(String name) {
        return name != null && ("data-icon-kind".equalsIgnoreCase(name)
                || "data-icon-id".equalsIgnoreCase(name) || "data-icon-fallback".equalsIgnoreCase(name));
    }

    private void syncTarget() {
        String nextKind = getAttribute("data-icon-kind");
        String nextId = getAttribute("data-icon-id");
        String nextFallback = getAttribute("data-icon-fallback");
        nextKind = nextKind == null ? "" : nextKind;
        nextId = nextId == null ? "" : nextId;
        nextFallback = "book".equals(nextFallback) ? "book" : "marker";
        if (nextKind.equals(observedKind) && nextId.equals(observedId) && nextFallback.equals(fallback)) return;
        observedKind = nextKind;
        observedId = nextId;
        fallback = nextFallback;
        stack = null;
        fluid = null;
        targetResolved = false;
    }

    private void resolveTarget() {
        if (targetResolved) return;
        targetResolved = true;
        if (!ChatReference.isValidIconId(observedId)) return;
        ResourceLocation key = ResourceLocation.tryParse(observedId);
        if (key == null || !key.toString().equals(observedId)) return;
        try {
            switch (observedKind) {
                case "item" -> stack = exactItem(key);
                case "block" -> stack = exactBlockItem(key);
                case "fluid" -> fluid = exactFluid(key);
                case "card" -> stack = exactItem(key);
                default -> { }
            }
        } catch (RuntimeException | LinkageError unavailable) {
            stack = null;
            fluid = null;
        }
    }

    private static ItemStack exactItem(ResourceLocation key) {
        Item item = ForgeRegistries.ITEMS.getValue(key);
        if (item == null || !key.equals(ForgeRegistries.ITEMS.getKey(item))) return null;
        ItemStack resolved = item.getDefaultInstance();
        return resolved.isEmpty() ? null : resolved;
    }

    private static ItemStack exactBlockItem(ResourceLocation key) {
        var block = ForgeRegistries.BLOCKS.getValue(key);
        if (block == null || !key.equals(ForgeRegistries.BLOCKS.getKey(block))) return null;
        Item item = block.asItem();
        if (item == null || item == Items.AIR || ForgeRegistries.ITEMS.getKey(item) == null) return null;
        ItemStack resolved = item.getDefaultInstance();
        return resolved.isEmpty() ? null : resolved;
    }

    private static Fluid exactFluid(ResourceLocation key) {
        Fluid resolved = ForgeRegistries.FLUIDS.getValue(key);
        return resolved != null && key.equals(ForgeRegistries.FLUIDS.getKey(resolved)) ? resolved : null;
    }

    @Override
    public void drawPhase(PoseStack poseStack, Base.RenderPhase phase) {
        Rect rect = Rect.of(this);
        switch (phase) {
            case SHADOW -> rect.drawShadow(poseStack);
            case BODY -> {
                rect.drawBody(poseStack);
                drawIcon(poseStack, rect);
            }
            case BORDER -> rect.drawBorder(poseStack);
        }
    }

    private void drawIcon(PoseStack poseStack, Rect rect) {
        PositionAndScale geometry = geometry(rect);
        if (geometry == null) return;
        Base.commitDraws();
        poseStack.pushPose();
        try {
            // ElementPhaseNode already owns the element/ancestor CSS transform.
            poseStack.translate(geometry.x(), geometry.y(), 0f);
            poseStack.scale(geometry.scale(), geometry.scale(), 1f);
            resolveTarget();
            if (fluid != null && drawFluid(poseStack)) return;

            ItemStack icon = stack;
            if (icon == null && "book".equals(fallback)) icon = Items.BOOK.getDefaultInstance();
            if (icon != null && drawItem(poseStack, icon)) return;
            drawMissingMarker(poseStack);
        } catch (RuntimeException | LinkageError cosmeticFailure) {
            drawMissingMarker(poseStack);
        } finally {
            poseStack.popPose();
        }
    }

    private PositionAndScale geometry(Rect rect) {
        var position = rect.getBodyRectPosition();
        var size = rect.getBodyRectSize();
        double width = size.width();
        double height = size.height();
        double side = Math.min(width, height);
        if (width <= 0 || height <= 0 || side <= 0) return null;
        return new PositionAndScale(position.x + (width - side) / 2.0,
                position.y + (height - side) / 2.0, (float) side / ICON_SIZE);
    }

    private boolean drawItem(PoseStack poseStack, ItemStack icon) {
        if (icon.isEmpty()) return false;
        AuiServices.items().render(new AuiItemRenderRequest(poseStack, icon,
                System.identityHashCode(this), false, null, 0f, false));
        return true;
    }

    private boolean drawFluid(PoseStack poseStack) {
        IClientFluidTypeExtensions properties = IClientFluidTypeExtensions.of(fluid);
        ResourceLocation texture = properties.getStillTexture();
        if (texture == null) return false;
        Minecraft minecraft = Minecraft.getInstance();
        TextureAtlasSprite sprite = minecraft.getTextureAtlas(TextureAtlas.LOCATION_BLOCKS).apply(texture);
        if (sprite == null) return false;
        int tint = properties.getTintColor();
        float[] previous = RenderSystem.getShaderColor().clone();
        float[] tinted = ReferenceIcons.tint(tint, previous);

        GuiGraphics graphics = new GuiGraphics(minecraft, minecraft.renderBuffers().bufferSource());
        graphics.pose().last().pose().set(poseStack.last().pose());
        graphics.pose().last().normal().set(poseStack.last().normal());
        RenderSystem.setShaderColor(tinted[0], tinted[1], tinted[2], tinted[3]);
        try {
            graphics.blit(0, 0, 0, ICON_SIZE, ICON_SIZE, sprite);
            graphics.flush();
        } finally {
            RenderSystem.setShaderColor(previous[0], previous[1], previous[2], previous[3]);
        }
        return true;
    }

    private void drawMissingMarker(PoseStack poseStack) {
        var matrix = poseStack.last().pose();
        Graph.drawFillRect(matrix, 0, 0, ICON_SIZE, ICON_SIZE, 0xff453b35);
        Graph.drawFillRect(matrix, 1, 1, ICON_SIZE - 1, 2, 0xffd5c5ac);
        Graph.drawFillRect(matrix, 1, ICON_SIZE - 2, ICON_SIZE - 1, ICON_SIZE - 1, 0xffd5c5ac);
        Graph.drawFillRect(matrix, 1, 2, 2, ICON_SIZE - 2, 0xffd5c5ac);
        Graph.drawFillRect(matrix, ICON_SIZE - 2, 2, ICON_SIZE - 1, ICON_SIZE - 2, 0xffd5c5ac);
        Graph.drawFillRect(matrix, 7, 4, 9, 10, 0xffffdf9b);
        Graph.drawFillRect(matrix, 7, 12, 9, 14, 0xffffdf9b);
    }

    private record PositionAndScale(double x, double y, float scale) { }
}
