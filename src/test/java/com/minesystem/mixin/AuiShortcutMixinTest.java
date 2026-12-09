package com.minesystem.mixin;

import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.*;

class AuiShortcutMixinTest {
    private CallbackInfoReturnable<Boolean> invoke(int key) throws Exception {
        var callback = new CallbackInfoReturnable<Boolean>("shortcut", true);
        var handler = AuiShortcutMixin.class.getDeclaredMethod("aisys$ignoreUnknownShortcut",
                int.class, CallbackInfoReturnable.class);
        handler.setAccessible(true);
        handler.invoke(null, key, callback);
        return callback;
    }

    @Test
    void unknownKeyCannotMatchUnboundShortcut() throws Exception {
        var result = invoke(-1);
        assertTrue(result.isCancelled());
        assertEquals(Boolean.FALSE, result.getReturnValue());
    }

    @Test
    void validKeysIncludingRightShiftKeepOriginalDispatch() throws Exception {
        for (int key = 0; key <= 348; key++) {
            assertFalse(invoke(key).isCancelled(), "key=" + key);
        }
    }

    @Test
    void shippedConfigRegistersClientMixinAndDependencyHasExactTarget() throws Exception {
        var loader = getClass().getClassLoader();
        try (var input = loader.getResourceAsStream("minesystem.mixins.json")) {
            assertNotNull(input);
            var config = JsonParser.parseReader(new InputStreamReader(input, StandardCharsets.UTF_8)).getAsJsonObject();
            assertTrue(config.get("required").getAsBoolean());
            assertEquals("com.minesystem.mixin", config.get("package").getAsString());
            assertEquals(2, config.getAsJsonArray("client").size());
            assertEquals("AuiShortcutMixin", config.getAsJsonArray("client").get(0).getAsString());
            assertEquals("AuiScreenShortcutMixin", config.getAsJsonArray("client").get(1).getAsString());
        }
        // Inspect bytecode without initializing Minecraft or AUI services.
        try (var input = loader.getResourceAsStream("com/sighs/apricityui/render/Operation.class")) {
            assertNotNull(input);
            var target = new ClassNode();
            new ClassReader(input).accept(target, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
            var methods = target.methods.stream().filter(method ->
                    method.name.equals("handleFrameworkShortcut") && method.desc.equals("(I)Z")).toList();
            assertEquals(1, methods.size());
            assertNotEquals(0, methods.get(0).access & Opcodes.ACC_STATIC);
        }
    }
}
