package com.minesystem.state;

import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.*;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class WorldDeleteHookTest {
    private ClassNode read(String resource) throws Exception {
        try (var in = getClass().getResourceAsStream(resource)) {
            assertNotNull(in, resource); var node = new ClassNode(); new ClassReader(in).accept(node, 0); return node;
        }
    }
    private Object value(AnnotationNode annotation, String name) {
        for (int i = 0; i < annotation.values.size(); i += 2)
            if (name.equals(annotation.values.get(i))) return annotation.values.get(i + 1);
        return null;
    }

    @Test void callbackTargetsSuccessfulReturnAndIndividualWorldPath() throws Exception {
        var mixin = read("/com/minesystem/mixin/world/LocalWorldDeleteMixin.class");
        var method = mixin.methods.stream().filter(m -> m.name.equals("aisys$afterSuccessfulDelete")).findFirst().orElseThrow();
        var injection = method.visibleAnnotations.stream().filter(a -> a.desc.endsWith("/Inject;")).findFirst().orElseThrow();
        assertEquals(List.of("deleteLevel()V", "m_78311_()V"), value(injection, "method"));
        assertEquals(1, value(injection, "require"));
        assertEquals(false, value(injection, "remap"));
        @SuppressWarnings("unchecked") var at = (List<AnnotationNode>) value(injection, "at");
        assertEquals("RETURN", value(at.get(0), "value"));
        boolean root = false, levelPath = false, cleanup = false;
        for (var instruction : method.instructions) {
            if (instruction instanceof FieldInsnNode field && field.owner.endsWith("/LevelResource") && field.name.equals("ROOT")) root = true;
            if (instruction instanceof MethodInsnNode call) {
                assertNotEquals("getWorldDir", call.name, "this returns the saves root, not the deleted world");
                if (call.name.equals("getLevelPath")) levelPath = true;
                if (call.name.equals("deleteAfterWorldRemoval")) cleanup = true;
            }
        }
        assertTrue(root && levelPath && cleanup);
        var access = read("/net/minecraft/world/level/storage/LevelStorageSource$LevelStorageAccess.class");
        var delete = access.methods.stream().filter(m -> m.name.equals("deleteLevel") && m.desc.equals("()V")).findFirst().orElseThrow();
        assertTrue(delete.exceptions.contains("java/io/IOException"));
        int returns = 0, throwsCount = 0;
        for (var instruction : delete.instructions) {
            if (instruction.getOpcode() == Opcodes.RETURN) returns++;
            if (instruction.getOpcode() == Opcodes.ATHROW) throwsCount++;
        }
        assertEquals(1, returns); assertTrue(throwsCount > 0);
    }

    @Test void hookIsClientOnlyAndRequired() throws Exception {
        try (var in = getClass().getResourceAsStream("/minesystem.world-delete.mixins.json")) {
            assertNotNull(in);
            var config = JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8)).getAsJsonObject();
            assertTrue(config.get("required").getAsBoolean());
            assertEquals("com.minesystem.mixin.world", config.get("package").getAsString());
            assertEquals("LocalWorldDeleteMixin", config.getAsJsonArray("client").get(0).getAsString());
            assertFalse(config.has("mixins")); assertFalse(config.has("server"));
        }
    }
}
