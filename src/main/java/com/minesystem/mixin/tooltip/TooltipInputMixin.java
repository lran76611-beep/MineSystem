package com.minesystem.mixin.tooltip;

import com.minesystem.knowledge.TooltipQueryContext;
import com.mojang.blaze3d.platform.InputConstants;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Client-only override for supported raw keyboard reads on the tooltip query's captured window. */
@OnlyIn(Dist.CLIENT)
@Mixin(value = InputConstants.class, remap = false)
public abstract class TooltipInputMixin {
    @Inject(method = {"isKeyDown(JI)Z", "m_84830_(JI)Z"}, at = @At("HEAD"),
            cancellable = true, remap = false, require = 1)
    private static void aisys$tooltipKey(long window, int key,
                                          CallbackInfoReturnable<Boolean> callback) {
        TooltipQueryContext.keyDownOverride(window, key).ifPresent(callback::setReturnValue);
    }
}
