package com.minesystem.client;

import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import net.minecraftforge.client.IItemDecorator;

/**
 * What the terminal's slot shows around the item before the link (docs/HANDOFF_FIRST_LINK.md): a pulsing
 * amber outline while a call is on, and an amber dot in the corner after a call nobody answered. Drawn
 * over the item, so the outline is a frame rather than a fill.
 */
@OnlyIn(Dist.CLIENT)
public final class TerminalDecorator implements IItemDecorator {

    static final int AMBER = 0xE8B65A, DARK = 0x2B1E08;

    @Override
    public boolean render(GuiGraphics graphics, Font font, ItemStack stack, int x, int y) {
        boolean calling = TerminalSummons.calling();
        boolean missed = TerminalSummons.missed();
        if (!calling && !missed) return false;
        graphics.pose().pushPose();
        graphics.pose().translate(0, 0, 250);
        if (calling) {
            double phase = (System.currentTimeMillis() % 1200L) / 1200.0;
            int alpha = (int) Math.round(110 + 110 * (0.5 + 0.5 * Math.sin(phase * Math.PI * 2)));
            int color = alpha << 24 | AMBER;
            graphics.fill(x - 1, y - 1, x + 17, y, color);
            graphics.fill(x - 1, y + 16, x + 17, y + 17, color);
            graphics.fill(x - 1, y, x, y + 16, color);
            graphics.fill(x + 16, y, x + 17, y + 16, color);
        } else {
            double phase = (System.currentTimeMillis() % 1600L) / 1600.0;
            int alpha = (int) Math.round(170 + 85 * (0.5 + 0.5 * Math.sin(phase * Math.PI * 2)));
            graphics.fill(x + 12, y, x + 17, y + 5, 0xFF000000 | DARK);
            graphics.fill(x + 13, y + 1, x + 16, y + 4, alpha << 24 | AMBER);
        }
        graphics.pose().popPose();
        return false;
    }
}
