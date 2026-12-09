package com.minesystem.mixin;

import com.sighs.apricityui.spi.AuiKeyService;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/** Keep the screen's separate reload comparison from matching an unbound key. */
@Mixin(targets = "com.sighs.apricityui.screen.ApricityScreen", remap = false)
public abstract class AuiScreenShortcutMixin {
    // Explicit names cover official-mapped development and the SRG production jar.
    // Only the shortcut operand changes; superclass/IME input processing continues.
    @Redirect(method = {"keyPressed(III)Z", "m_7933_(III)Z"},
            at = @At(value = "INVOKE",
                    target = "Lcom/sighs/apricityui/spi/AuiKeyService;reloadKey()I"),
            remap = false, require = 1, allow = 1)
    private int aisys$boundReloadKey(AuiKeyService keys) {
        int key = keys.reloadKey();
        // GLFW emits UNKNOWN (-1) or nonnegative keys, never Integer.MIN_VALUE.
        return key == -1 ? Integer.MIN_VALUE : key;
    }
}
