package com.minesystem.server;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraftforge.event.entity.player.PlayerEvent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ServerConditionEventsTest {
    private static String source(String path) throws Exception {
        return Files.readString(Path.of(path));
    }

    @Test void commonServerHookDispatchesEveryExistingGameplayObservation() throws Exception {
        String hooks = source("src/main/java/com/minesystem/server/ServerConditionEvents.java");
        assertTrue(hooks.contains("@Mod.EventBusSubscriber(modid = AisysMod.MODID)"));
        for (String handler : new String[]{"onLivingDeath", "onItemCrafted", "onItemSmelted",
                "onEntityPlace", "onAdvancement", "onPickupXp"}) {
            assertTrue(hooks.contains("void " + handler + "("), handler);
        }
        assertTrue(hooks.contains("event.isCancelable() && event.isCanceled()"));
        assertTrue(hooks.contains("QuestAuthority.gameplayEvent(player, event)"));
        assertTrue(hooks.contains("GoalAuthority.gameplayEvent(player, event)"));
        assertTrue(hooks.contains("if (attacker instanceof ServerPlayer player) dispatch(event, player)"));
        assertTrue(hooks.contains("projectile.getOwner()"));
        assertFalse(hooks.contains("@OnlyIn(Dist.CLIENT)"));
    }

    @Test void clientEventTrackersDoNotDuplicateServerOwnedCounters() throws Exception {
        String tasks = source("src/main/java/com/minesystem/tasks/StepTracker.java");
        String goals = source("src/main/java/com/minesystem/goals/GoalTracker.java");
        assertTrue(tasks.contains("if (credited && com.minesystem.client.ClientQuestAuthority.canReachServer()) continue;"));
        assertTrue(goals.contains("if (credited > 0 && com.minesystem.client.ClientQuestAuthority.canReachServer()) return false;"));
        assertTrue(tasks.contains("AisysNetwork.CHANNEL_INSTANCE.sendToServer("));
        assertTrue(goals.contains("ClientGoalMirror.send(set.id, goal.id,"));
    }

    @Test void onlyTheActiveGameplaySetIsActivatedAndPreviewsStayReadOnly() throws Exception {
        String mirror = source("src/main/java/com/minesystem/client/ClientGoalMirror.java");
        assertTrue(mirror.contains("activationRequested = send(set.id, \"\", \"activate\", \"\", 0);"));
        assertTrue(mirror.contains("return send(requestedSetId, \"\", \"view\", \"\", 0);"));
    }

    @Test void craftAndSmeltCreditWithoutClientKnowledgeClasses() throws Exception {
        // A separate test JVM cannot inherit a registry initialized by another JUnit fixture.
        var entries = new java.util.LinkedHashSet<String>();
        for (ClassLoader loader = getClass().getClassLoader(); loader != null; loader = loader.getParent()) {
            if (loader instanceof java.net.URLClassLoader urls) {
                for (var url : urls.getURLs()) if ("file".equals(url.getProtocol()))
                    entries.add(Path.of(url.toURI()).toString());
            }
        }
        entries.addAll(java.util.List.of(System.getProperty("java.class.path").split(java.io.File.pathSeparator)));
        Path output = Files.createTempFile("aisys-condition-common-", ".log");
        Process process = null;
        try {
            process = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java.exe").toString(),
                    "-cp", String.join(java.io.File.pathSeparator, entries), ClientAbsentProbe.class.getName())
                    .redirectErrorStream(true).redirectOutput(output.toFile()).start();
            boolean exited = process.waitFor(60, java.util.concurrent.TimeUnit.SECONDS);
            if (!exited) process.destroyForcibly().waitFor();
            assertTrue(exited, "Owned offline condition probe timed out");
            assertEquals(0, process.exitValue(), () -> {
                try {
                    return new String(Files.readAllBytes(output), java.nio.charset.Charset.defaultCharset());
                } catch (java.io.IOException e) {
                    return e.toString();
                }
            });
        } finally {
            if (process != null && process.isAlive()) process.destroyForcibly().waitFor();
            Files.deleteIfExists(output);
        }
    }

    public static final class ClientAbsentProbe {
        public static void main(String[] args) throws Exception {
        SharedConstants.tryDetectVersion();
        // Plain JUnit has no Forge launch transformer; only bootstrap registries, not network hooks.
        var bootstrapped = Bootstrap.class.getDeclaredField("isBootstrapped");
        bootstrapped.setAccessible(true);
        if (!bootstrapped.getBoolean(null)) {
            bootstrapped.setBoolean(null, true);
            net.minecraft.core.registries.BuiltInRegistries.bootStrap();
        }
        var field = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
        field.setAccessible(true);
        Player actor = (Player) ((sun.misc.Unsafe) field.get(null)).allocateInstance(ServerPlayer.class);
        ClassLoader commonOnly = new ClassLoader(ServerConditionEventsTest.class.getClassLoader()) {
            @Override protected synchronized Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                if (name.startsWith("com.minesystem.knowledge.") || name.startsWith("net.minecraft.client."))
                    throw new ClassNotFoundException("Client-only dependency denied: " + name);
                if (!name.startsWith("com.minesystem.conditions.")) return super.loadClass(name, resolve);
                Class<?> loaded = findLoadedClass(name);
                if (loaded == null) {
                    try (var in = getParent().getResourceAsStream(name.replace('.', '/') + ".class")) {
                        if (in == null) throw new ClassNotFoundException(name);
                        byte[] bytes = in.readAllBytes();
                        loaded = defineClass(name, bytes, 0, bytes.length);
                    } catch (java.io.IOException e) {
                        throw new ClassNotFoundException(name, e);
                    }
                }
                if (resolve) resolveClass(loaded);
                return loaded;
            }
        };
        var credited = commonOnly.loadClass("com.minesystem.conditions.ConditionEngine")
                .getMethod("credited", String.class, String.class, Object.class, Player.class);
        Object craft = new PlayerEvent.ItemCraftedEvent(actor, new ItemStack(Items.OAK_PLANKS, 4), new SimpleContainer(0));
        Object smelt = new PlayerEvent.ItemSmeltedEvent(actor, new ItemStack(Items.IRON_INGOT, 3));
        assertEquals(4L, credited.invoke(null, "craft", "minecraft:oak_planks", craft, actor));
        assertEquals(3L, credited.invoke(null, "smelt", "minecraft:iron_ingot", smelt, actor));
        assertEquals(0L, credited.invoke(null, "craft", "minecraft:iron_ingot", craft, actor));
        assertEquals(0L, credited.invoke(null, "smelt", "minecraft:oak_planks", smelt, actor));
    }
    }
}
