package com.minesystem.mixin;

import com.sighs.apricityui.spi.AuiKeyService;
import org.junit.jupiter.api.Test;
import java.lang.reflect.Proxy;
import static org.junit.jupiter.api.Assertions.*;

class AuiScreenShortcutMixinTest {
    @Test
    void unboundReloadNeverMatchesUnknownAndBoundKeysArePreserved() throws Exception {
        var mixin = new AuiScreenShortcutMixin() {};
        var method = AuiScreenShortcutMixin.class.getDeclaredMethod("aisys$boundReloadKey", AuiKeyService.class);
        method.setAccessible(true);
        for (int binding : new int[] {-1, 65, 294, 344}) {
            var keys = (AuiKeyService) Proxy.newProxyInstance(AuiKeyService.class.getClassLoader(),
                    new Class<?>[] {AuiKeyService.class}, (proxy, invoked, args) -> {
                        assertEquals("reloadKey", invoked.getName());
                        return binding;
                    });
            int actual = (Integer) method.invoke(mixin, keys);
            if (binding == -1) {
                assertNotEquals(-1, actual);
                assertTrue(actual < -1);
            } else assertEquals(binding, actual);
        }
    }
}
