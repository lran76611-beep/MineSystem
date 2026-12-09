package com.minesystem.server;

import com.minesystem.activity.ActivityEvent;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.common.util.FakePlayer;
import net.minecraftforge.eventbus.api.Cancelable;
import net.minecraftforge.eventbus.api.Event;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ActivityEventsTest {
    @Test void optionalEnvironmentLifecycleDoesNotAlterMainProgressProtocol() throws Exception {
        String events = Files.readString(Path.of("src/main/java/com/minesystem/server/ActivityEvents.java"));
        assertTrue(events.contains("event.phase == TickEvent.Phase.END"));
        assertTrue(events.contains("ActivityEnvironmentStreams.tick(event.getServer())"));
        assertTrue(events.contains("ActivityEnvironmentStreams.logout(player)"));
        assertTrue(events.contains("ActivityEnvironmentStreams.clear()"));
        String mod = Files.readString(Path.of("src/main/java/com/minesystem/AisysMod.java"));
        assertTrue(mod.contains("ActivityEnvironmentNetwork::register"));
        String main = Files.readString(Path.of("src/main/java/com/minesystem/net/AisysNetwork.java"));
        assertFalse(main.contains("ActivityEnvironment"));
    }
    @Test void acceptedBlockBreakIsNotClaimedAsMineralGain() {
        ActivityEvent fact = ActivityEvents.blockBreak("minecraft:diamond_ore", 1234);
        assertEquals(ActivityEvent.Kind.BREAK, fact.kind());
        assertEquals("minecraft:diamond_ore", fact.subject());
        assertEquals(1, fact.amount());
        assertEquals(1, fact.occurrences());
        assertEquals(ActivityEvent.Source.SERVER, fact.source());
    }

    @Test void craftingSmeltingAndPostPickupCarryOnlyConfirmedStackAmounts() {
        ActivityEvent crafted = ActivityEvents.itemOutput(ActivityEvent.Kind.CRAFT, "minecraft:oak_planks", 4, 5);
        ActivityEvent smelted = ActivityEvents.itemOutput(ActivityEvent.Kind.SMELT, "minecraft:iron_ingot", 3, 6);
        ActivityEvent pickedUp = ActivityEvents.itemOutput(ActivityEvent.Kind.PICKUP, "minecraft:coal", 2, 7);
        assertEquals(4, crafted.amount());
        assertEquals(ActivityEvent.Kind.CRAFT, crafted.kind());
        assertEquals(3, smelted.amount());
        assertEquals(ActivityEvent.Kind.SMELT, smelted.kind());
        assertEquals(2, pickedUp.amount());
        ActivityEvent capped = ActivityEvents.itemOutput(ActivityEvent.Kind.CRAFT, "minecraft:oak_planks",
                (int) ActivityEvent.MAX_COUNT + 1, 8);
        assertEquals(ActivityEvent.MAX_COUNT, capped.amount());
        assertNull(ActivityEvents.itemOutput(ActivityEvent.Kind.DEATH, "minecraft:player", 1, 9));
        assertNull(ActivityEvents.itemOutput(ActivityEvent.Kind.CRAFT, "minecraft:oak_planks", 0, 9));
    }

    @Test void canceledEventsAndClientOrFakeActorsAreNeverAccepted() throws Exception {
        ProbeEvent event = new ProbeEvent();
        assertTrue(ActivityEvents.accepted(event));
        event.setCanceled(true);
        assertFalse(ActivityEvents.accepted(event));

        probe("actors");
    }

    @Test void killsNeedAnActualServerPlayerAttacker() throws Exception {
        probe("attacker");
    }

    @Test void eventHooksUseAcceptedServerEventsAndExcludePredictionsAndFakeContainers() throws Exception {
        String source = Files.readString(Path.of("src/main/java/com/minesystem/server/ActivityEvents.java"));
        assertTrue(source.contains("@Mod.EventBusSubscriber(modid = AisysMod.MODID)"));
        assertTrue(source.contains("@SubscribeEvent(priority = EventPriority.LOWEST)"));
        for (String handler : new String[]{"onBlockBreak", "onItemPickup", "onItemCrafted", "onItemSmelted",
                "onLivingDeath", "onLivingDamage", "onBlockPlace", "onContainerOpen"})
            assertTrue(source.contains("void " + handler + "("), handler);
        assertTrue(source.contains("PlayerEvent.ItemPickupEvent"));
        assertFalse(source.contains("EntityItemPickupEvent"));
        assertTrue(source.contains("event.getCrafting()"));
        assertTrue(source.contains("event.getSmelting()"));
        assertTrue(source.contains("event.getPlacedBlock()"));
        assertTrue(source.contains("event.getContainer() == player.inventoryMenu"));
        assertTrue(source.contains("player instanceof FakePlayer"));
        assertTrue(source.contains("!event.isCancelable() || !event.isCanceled()"));
        assertTrue(source.contains("LivingDamageEvent"));
        assertFalse(source.contains("LivingHurtEvent"));
        assertTrue(source.contains("direct instanceof Projectile projectile && projectile.getOwner() instanceof ServerPlayer"));
        assertTrue(source.contains("player.level().isClientSide"));
        assertFalse(source.contains("ServerConditionEvents"));
        assertFalse(source.contains("QuestAuthority"));
        assertTrue(source.contains("ActivityStreams.markIncomplete(owner)"));
    }

    @Test void commonEventAndStreamHooksLinkWithoutClientClasses() throws Exception {
        java.util.Set<String> targets = java.util.Set.of("com.minesystem.server.ActivityEvents",
                "com.minesystem.server.ActivityStreams");
        ClassLoader commonOnly = new ClassLoader(getClass().getClassLoader()) {
            @Override protected synchronized Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                if (name.startsWith("net.minecraft.client.") || name.startsWith("com.minesystem.client."))
                    throw new ClassNotFoundException("Client-only dependency denied: " + name);
                if (targets.stream().noneMatch(target -> name.equals(target) || name.startsWith(target + "$")))
                    return super.loadClass(name, resolve);
                Class<?> loaded = findLoadedClass(name);
                if (loaded == null) {
                    try (var input = getParent().getResourceAsStream(name.replace('.', '/') + ".class")) {
                        if (input == null) throw new ClassNotFoundException(name);
                        byte[] bytes = input.readAllBytes();
                        loaded = defineClass(name, bytes, 0, bytes.length);
                    } catch (java.io.IOException error) {
                        throw new ClassNotFoundException(name, error);
                    }
                }
                if (resolve) resolveClass(loaded);
                return loaded;
            }
        };
        for (String target : targets) assertEquals(target, Class.forName(target, true, commonOnly).getName());
    }


    private void probe(String mode) throws Exception {
        var entries = new java.util.LinkedHashSet<String>();
        for (ClassLoader loader = getClass().getClassLoader(); loader != null; loader = loader.getParent()) {
            if (loader instanceof java.net.URLClassLoader urls)
                for (var url : urls.getURLs()) if ("file".equals(url.getProtocol())) entries.add(Path.of(url.toURI()).toString());
        }
        entries.addAll(java.util.List.of(System.getProperty("java.class.path").split(java.io.File.pathSeparator)));
        Path output = Files.createTempFile("aisys-activity-actors-", ".log");
        Process process = null;
        try {
            process = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java.exe").toString(),
                    "-Dfile.encoding=UTF-8", "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8",
                    "-cp", String.join(java.io.File.pathSeparator, entries), ActorProbe.class.getName(), mode)
                    .redirectErrorStream(true).redirectOutput(output.toFile()).start();
            boolean exited = process.waitFor(60, java.util.concurrent.TimeUnit.SECONDS);
            if (!exited) process.destroyForcibly().waitFor();
            assertTrue(exited, "Owned offline actor probe timed out");
            assertEquals(0, process.exitValue(), Files.readString(output, java.nio.charset.StandardCharsets.UTF_8));
        } finally {
            if (process != null && process.isAlive()) process.destroyForcibly().waitFor();
        }
    }

    public static final class ActorProbe {
        public static void main(String[] args) throws Exception {
            net.minecraft.SharedConstants.tryDetectVersion();
            // Plain JUnit has no Forge launcher. Bootstrap only in this owned, isolated JVM.
            var bootstrapped = net.minecraft.server.Bootstrap.class.getDeclaredField("isBootstrapped");
            bootstrapped.setAccessible(true);
            bootstrapped.setBoolean(null, true);
            net.minecraft.core.registries.BuiltInRegistries.bootStrap();
            ServerPlayer player = allocate(ServerPlayer.class);
            if ("actors".equals(args[0])) {
                FakePlayer fake = allocate(FakePlayer.class);
                assertTrue(ActivityEvents.serverActor(player, false));
                assertFalse(ActivityEvents.serverActor(player, true));
                assertFalse(ActivityEvents.serverActor(fake, false));
            } else {
                assertSame(player, ActivityEvents.resolveAttacker(player, null));
                assertNull(ActivityEvents.resolveAttacker(null, null));
            }
        }
    }

    private static <T> T allocate(Class<T> type) throws Exception {
        Field field = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
        field.setAccessible(true);
        return type.cast(((sun.misc.Unsafe) field.get(null)).allocateInstance(type));
    }

    @Cancelable
    private static final class ProbeEvent extends Event { }
}
