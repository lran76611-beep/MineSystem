package com.minesystem.client;

import com.minesystem.avatar.HudAvatar;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import org.lwjgl.glfw.GLFW;

/**
 * In-game HUD layout editing: the subtitle, pinned window and status chip are shown over the running
 * world and moved by dragging, scaled or resized by their corner handle. Opened from the settings page's
 * Interface tab; Done/Enter saves, Cancel/Escape discards, Reset returns to the automatic layout.
 *
 * <p>Like {@link HudMouseScreen} it is an empty, non-pausing Screen that only frees the cursor: the
 * overlay itself is drawn above it and hit-tested from Java ({@link HudAvatar#layoutPress}), so what the
 * player arranges is exactly what they will see in play.
 */
@OnlyIn(Dist.CLIENT)
public final class HudLayoutScreen extends Screen {

    /** Whether to reopen the settings page (Interface tab) when editing ends. */
    private final boolean returnToSettings;
    private boolean resolved;

    public HudLayoutScreen(boolean returnToSettings) {
        super(Component.translatable("minesystem.hud.layout.title"));
        this.returnToSettings = returnToSettings;
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    protected void init() {
        super.init();
        HudAvatar hud = HudAvatar.instance();
        if (!resolved && (hud == null || !(hud.isLayoutEditing() || hud.beginLayoutEdit()))) {
            // HUD switched off or its page unavailable: nothing to arrange.
            Minecraft.getInstance().execute(() -> finish(false));
        }
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        // Nothing of its own: the world and the HUD being arranged are the picture.
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (resolved || button != GLFW.GLFW_MOUSE_BUTTON_LEFT) return true;
        HudAvatar hud = HudAvatar.instance();
        String action = hud == null ? null : hud.layoutPress();
        if ("done".equals(action)) finish(true);
        else if ("cancel".equals(action)) finish(false);
        return true;
    }

    @Override
    public boolean mouseDragged(double mouseX, double mouseY, int button, double dragX, double dragY) {
        HudAvatar hud = HudAvatar.instance();
        if (!resolved && hud != null) hud.layoutDrag();
        return true;
    }

    @Override
    public boolean mouseReleased(double mouseX, double mouseY, int button) {
        HudAvatar hud = HudAvatar.instance();
        if (hud != null) hud.layoutRelease();
        return true;
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (keyCode == GLFW.GLFW_KEY_ENTER || keyCode == GLFW.GLFW_KEY_KP_ENTER) {
            finish(true);
            return true;
        }
        if (keyCode == GLFW.GLFW_KEY_ESCAPE) {
            finish(false);
            return true;
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    @Override
    public void onClose() {
        finish(false);
    }

    @Override
    public void removed() {
        // Replaced by another screen: discard the draft rather than leave the overlay in editing state.
        if (!resolved) {
            resolved = true;
            HudAvatar hud = HudAvatar.instance();
            if (hud != null) hud.endLayoutEdit(false);
        }
        super.removed();
    }

    private void finish(boolean save) {
        if (resolved) return;
        resolved = true;
        HudAvatar hud = HudAvatar.instance();
        if (hud != null) hud.endLayoutEdit(save);
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.screen == this) {
            minecraft.setScreen(returnToSettings ? AisysSettingsScreen.openOnInterface() : null);
        }
    }
}
