package com.minesystem.client;

import com.minesystem.avatar.HudAvatar;
import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import org.lwjgl.glfw.GLFW;

/**
 * The HUD's hold-for-mouse state: open while the HUD mouse key (default Left Alt) is held.
 *
 * <p>An empty, non-pausing Screen whose only job is to give the player a cursor without leaving play. It
 * draws nothing; the HUD overlay stays visible above it (see {@link HudAvatar#setMouseMode}) and the
 * overlay's controls are hit-tested from Java, so the page itself never needs pointer events.
 *
 * <p>Resolved like the radial wheel: the key's raw state is read every tick and frame rather than waiting
 * for a release event, because a key released outside this screen - or while the window was unfocused -
 * would otherwise leave the cursor out. Escape, the HUD having nothing left to click, or another screen
 * replacing this one all end the hold the same way.
 */
@OnlyIn(Dist.CLIENT)
public final class HudMouseScreen extends Screen {

    /** The key that has to stay down. Passed in so this screen does not depend on the binding. */
    private final InputConstants.Key held;
    /** True once the hold has ended, so the close paths do not run twice. */
    private boolean resolved;

    public HudMouseScreen(InputConstants.Key held) {
        super(Component.translatable("key.minesystem.hud_mouse"));
        this.held = held;
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        // No background and no widgets: the world and the HUD are what the player is looking at.
        if (resolved) return;
        if (!stillHeld()) {
            resolve(false);
            return;
        }
        HudAvatar hud = HudAvatar.instance();
        if (hud != null) {
            Minecraft minecraft = Minecraft.getInstance();
            boolean leftDown = minecraft.getWindow() != null
                    && GLFW.glfwGetMouseButton(minecraft.getWindow().getWindow(), GLFW.GLFW_MOUSE_BUTTON_LEFT) == GLFW.GLFW_PRESS;
            hud.setPressed(leftDown);
            hud.hoverUnderMouse();
        }
    }

    @Override
    public void tick() {
        super.tick();
        if (resolved) return;
        HudAvatar hud = HudAvatar.instance();
        if (hud == null || !hud.isMouseMode() || !hud.hasMouseTargets() || !stillHeld()) resolve(false);
    }

    private boolean stillHeld() {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.getWindow() == null) return false;
        long window = minecraft.getWindow().getWindow();
        if (held.getType() == InputConstants.Type.MOUSE) {
            return GLFW.glfwGetMouseButton(window, held.getValue()) == GLFW.GLFW_PRESS;
        }
        return held.getType() == InputConstants.Type.KEYSYM && InputConstants.isKeyDown(window, held.getValue());
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (resolved) return true;
        if (button != GLFW.GLFW_MOUSE_BUTTON_LEFT) return true;
        HudAvatar hud = HudAvatar.instance();
        String action = hud == null ? null : hud.clickUnderMouse();
        // The chat page cannot open over this screen, so the hold ends first and the page opens after.
        if ("open".equals(action)) resolve(true);
        else if ("notices:close".equals(action)) resolve(false);
        else if (HudAvatar.ACTION_OPEN_GOALS.equals(action)) {
            resolveToScreen(() -> { if (hud != null) hud.openDeckGoals(); });
        } else if (HudAvatar.ACTION_OPEN_TASKS.equals(action)) {
            resolveToScreen(() -> { if (hud != null) hud.openDeckTasks(); });
        } else if (HudAvatar.isCardAction(action)) {
            // Same for the notice dock's rows: end the hold, then open the card, quest or goal page.
            resolveToScreen(() -> { if (hud != null) hud.openCardTarget(action); });
        } else if (HudAvatar.isComposeAction(action)) {
            // The message box: end the hold, then type in the compose page drawn over the same place.
            resolveToScreen(() -> Minecraft.getInstance().setScreen(new HudComposeScreen(HudAvatar.ACTION_COMPOSE_REFS.equals(action))));
        }
        return true;
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double delta) {
        HudAvatar hud = HudAvatar.instance();
        if (!resolved && hud != null) hud.scrollUnderMouse(delta);
        return true;
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        // The pin key keeps working mid-hold; with a screen open its in-game mapping would not fire.
        if (!resolved && AisysKeyBindings.HUD_PIN.matches(keyCode, scanCode)) {
            HudAvatar hud = HudAvatar.instance();
            if (hud != null) hud.togglePin();
            return true;
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    @Override
    public boolean keyReleased(int keyCode, int scanCode, int modifiers) {
        if (held.getType() == InputConstants.Type.KEYSYM && keyCode == held.getValue()) {
            resolve(false);
            return true;
        }
        return super.keyReleased(keyCode, scanCode, modifiers);
    }

    /** Ends the hold: the HUD returns to its non-interactive state, then the cursor is handed back. */
    private void resolve(boolean openChat) {
        if (resolved) return;
        resolved = true;
        HudAvatar hud = HudAvatar.instance();
        if (hud != null) hud.setMouseMode(false);
        if (openChat && hud != null) hud.openPinnedChat();
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.screen == this) minecraft.setScreen(null);
    }

    /** Ends the hold and hands off directly to a target screen without grabbing/re-centering the cursor in between. */
    private void resolveToScreen(Runnable openTarget) {
        if (resolved) return;
        resolved = true;
        HudAvatar hud = HudAvatar.instance();
        if (hud != null) hud.setMouseMode(false);
        if (openTarget != null) openTarget.run();
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.screen == this) minecraft.setScreen(null);
    }

    @Override
    public void onClose() {
        // Escape: nothing is clicked, the hold just ends. resolve() clears the screen itself.
        resolve(false);
    }

    @Override
    public void removed() {
        // Replaced by another screen (death, a server-opened page): the overlay must not stay persistent.
        if (!resolved) {
            resolved = true;
            HudAvatar hud = HudAvatar.instance();
            if (hud != null) hud.setMouseMode(false);
        }
        super.removed();
    }
}
