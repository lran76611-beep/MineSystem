package com.minesystem.mixin.tooltip;

import com.minesystem.knowledge.TooltipKeys;
import com.minesystem.knowledge.TooltipQueryContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Client-only modifier overrides while this thread captures a tooltip for the current target window. */
@OnlyIn(Dist.CLIENT)
@Mixin(value = Screen.class, remap = false)
public abstract class TooltipScreenMixin {
    @Inject(method = {"hasShiftDown()Z", "m_96638_()Z"}, at = @At("HEAD"),
            cancellable = true, remap = false, require = 1)
    private static void aisys$tooltipShift(CallbackInfoReturnable<Boolean> callback) {
        modifierOverride(TooltipKeys.Modifier.SHIFT).ifPresent(callback::setReturnValue);
    }

    @Inject(method = {"hasControlDown()Z", "m_96637_()Z"}, at = @At("HEAD"),
            cancellable = true, remap = false, require = 1)
    private static void aisys$tooltipControl(CallbackInfoReturnable<Boolean> callback) {
        modifierOverride(TooltipKeys.Modifier.CTRL).ifPresent(callback::setReturnValue);
    }

    @Inject(method = {"hasAltDown()Z", "m_96639_()Z"}, at = @At("HEAD"),
            cancellable = true, remap = false, require = 1)
    private static void aisys$tooltipAlt(CallbackInfoReturnable<Boolean> callback) {
        modifierOverride(TooltipKeys.Modifier.ALT).ifPresent(callback::setReturnValue);
    }

    private static java.util.Optional<Boolean> modifierOverride(TooltipKeys.Modifier modifier) {
        var activeWindow = TooltipQueryContext.activeWindow();
        if (activeWindow.isEmpty()) return java.util.Optional.empty();
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null || !minecraft.isSameThread() || minecraft.getWindow() == null) return java.util.Optional.empty();
        long window = minecraft.getWindow().getWindow();
        if (window != activeWindow.getAsLong()) return java.util.Optional.empty();
        return TooltipQueryContext.screenModifierOverride(window, modifier);
    }
}
