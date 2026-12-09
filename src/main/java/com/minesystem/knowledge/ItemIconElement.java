package com.minesystem.knowledge;

import com.mojang.blaze3d.vertex.PoseStack;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import com.sighs.apricityui.layout.Position;
import com.sighs.apricityui.layout.Size;
import com.sighs.apricityui.render.Base;
import com.sighs.apricityui.render.Rect;
import com.sighs.apricityui.spi.AuiItemRenderRequest;
import com.sighs.apricityui.spi.AuiServices;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

/**
 * An element that draws a Minecraft item's icon, addressed by item id.
 *
 * <pre>
 * &lt;item-icon src="minecraft:stone"&gt;&lt;/item-icon&gt;
 * </pre>
 *
 * <p>Drawn through the game's own item renderer rather than as a texture lookup, and
 * that is the whole point: every item that exists in the running game can be an icon —
 * vanilla items, items from any installed mod, items whose model is a custom
 * renderer — without this mod knowing anything about their art. A texture path would
 * only work for items whose art this mod could predict, which is the opposite of what
 * a knowledge card needs, since the interesting subjects are usually modded.
 *
 * <p>An unknown id renders nothing rather than an error placeholder: cards are
 * generated from lookups that may outlive the mod that supplied the item, and a
 * missing icon should cost the picture, not the card.
 */
public class ItemIconElement extends Element {

    public static final String TAG_NAME = "ITEM-ICON";

    /** Registered once, by the mod's client setup. */
    public static void register() {
        // The registry hands back (document, tagName); the tag is fixed here.
        Element.register("item-icon", (document, tag) -> new ItemIconElement(document));
    }

    private String observedId = "";
    private Object stack;

    public ItemIconElement(Document document) {
        super(document, TAG_NAME);
    }

    @Override
    protected void onInitFromDom(Element origin) {
        syncStack();
    }

    @Override
    public void setAttribute(String name, String value) {
        super.setAttribute(name, value);
        if ("src".equalsIgnoreCase(name)) syncStack();
    }

    @Override
    public void removeAttribute(String name) {
        super.removeAttribute(name);
        if ("src".equalsIgnoreCase(name)) syncStack();
    }

    /** Resolves the item id to a stack, caching it until the attribute changes. */
    private void syncStack() {
        String id = getAttribute("src");
        id = id == null ? "" : id.trim();
        if (id.equals(observedId)) return;
        observedId = id;
        stack = resolve(id);
        if (!id.isEmpty() && stack == null) {
            // Worth a line: a card pointing at an item that no longer exists is a real
            // signal (a mod was removed), not just a cosmetic miss.
            LOGGER.debug("[minesystem] item icon not found: {}", id);
        }
    }

    private static Object resolve(String id) {
        if (id == null || id.isBlank()) return null;
        try {
            ResourceLocation key = ResourceLocation.tryParse(id);
            if (key == null) return null;
            Item item = BuiltInRegistries.ITEM.get(key);
            if (item == null) return null;
            ItemStack resolved = item.getDefaultInstance();
            return resolved.isEmpty() ? null : resolved;
        } catch (Throwable t) {
            return null;
        }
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
        if (stack == null) return;
        if (AuiServices.items().isEmptyStack(stack)) return;

        Position position = rect.getBodyRectPosition();
        Size size = rect.getBodyRectSize();
        double width = size.width();
        double height = size.height();
        if (width <= 0 || height <= 0) return;

        // The game draws an item icon into a 16x16 box, so the element's scale is what
        // maps it to the requested size. Translating to the body's top-left and then
        // scaling about that origin puts the icon exactly in the element's box.
        float scale = (float) Math.min(width, height) / 16f;
        if (scale <= 0) return;

        Base.commitDraws();
        poseStack.pushPose();
        try {
            Base.applyTransform(poseStack, this);
            poseStack.translate((float) position.x, (float) position.y, 0f);
            poseStack.scale(scale, scale, 1f);
            AuiServices.items().render(new AuiItemRenderRequest(
                    poseStack,
                    stack,
                    System.identityHashCode(this),
                    false,      // no durability bar or count overlay: this is an icon
                    null,
                    0f,
                    false));
        } catch (Throwable t) {
            LOGGER.warn("[minesystem] cannot draw item icon: {}", t.toString());
        } finally {
            poseStack.popPose();
        }
    }

    private static final org.slf4j.Logger LOGGER = com.mojang.logging.LogUtils.getLogger();
}
