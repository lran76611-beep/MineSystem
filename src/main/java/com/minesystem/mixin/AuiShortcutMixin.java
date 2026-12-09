package com.minesystem.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Unknown native keys must not match AUI's unbound (-1) framework shortcuts. */
@Mixin(targets = "com.sighs.apricityui.render.Operation", remap = false)
public abstract class AuiShortcutMixin {
    // Guard only shortcut dispatch: DOM key events have already been delivered by AUI.
    @Inject(method = "handleFrameworkShortcut(I)Z", at = @At("HEAD"), cancellable = true,
            remap = false, require = 1)
    private static void aisys$ignoreUnknownShortcut(int key, CallbackInfoReturnable<Boolean> result) {
        if (key == -1) result.setReturnValue(false);
    }
}
