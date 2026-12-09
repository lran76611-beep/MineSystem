package com.minesystem.activity;

import com.minesystem.AisysMod;
import com.minesystem.net.ActivityNetwork;
import com.minesystem.net.ActivityEnvironmentNetwork;
import net.minecraft.core.BlockPos;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

/** Samples only the current player's visible facts, without scans, IO or model calls. */
@Mod.EventBusSubscriber(modid = AisysMod.MODID, value = Dist.CLIENT)
public final class ClientActivityHooks {
    static final long SAMPLE_MS = 5_000;
    private static final EnvironmentSampler SAMPLER = new EnvironmentSampler(ActivityHistoryController::gap);
    private static ClientActivityController.Binding lastBinding;
    private static AbstractContainerMenu menu;
    private static Boolean dead;
    private static Float health;

    private ClientActivityHooks() { }

    static ClientActivityController.Binding binding() {
        Minecraft minecraft = Minecraft.getInstance();
        var context = AisysMod.companion();
        if (minecraft.player == null || minecraft.level == null || minecraft.getConnection() == null
                || context == null || !context.isActivated()) return null;
        if (!java.util.Objects.equals(context.boundWorldKey(), com.minesystem.state.CompanionContext.worldKey())) return null;
        var state = context.state();
        if (state == null || state.isReadOnly()) return null;
        return new ClientActivityController.Binding(state.worldDir().toPath(), minecraft.player.getUUID(),
                state.personaId(), minecraft.getConnection().getConnection());
    }

    @SubscribeEvent
    public static void tick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END) return;
        try {
            Minecraft minecraft = Minecraft.getInstance();
            var bound = binding();
            boolean supported = bound != null && ActivityNetwork.supported(minecraft.getConnection().getConnection());
            boolean environmentSupported = bound != null && ActivityEnvironmentNetwork.supported(minecraft.getConnection().getConnection());
            ActivityHistoryController.update(bound, supported, environmentSupported, minecraft.isPaused());
            if (bound == null || !bound.equals(lastBinding)) {
                SAMPLER.reset(); menu = null; dead = null; health = null;
                lastBinding = bound;
            }
            if (bound == null) return;
            if (minecraft.isPaused()) {
                SAMPLER.pause(); menu = null; dead = null; health = null;
                return;
            }
            long now = System.currentTimeMillis();
            var player = minecraft.player;
            boolean dying = player.isDeadOrDying();
            if (!supported && dead != null && dying && !dead) emit(ActivityEvent.Kind.DEATH, "minecraft:player", 0, now);
            dead = dying;
            if (dying) { SAMPLER.reset(); health = null; menu = player.containerMenu; return; }
            AbstractContainerMenu currentMenu = player.containerMenu;
            if (!supported && confirmedMenuTransition(menu, currentMenu, player.inventoryMenu)) {
                try {
                    var id = BuiltInRegistries.MENU.getKey(currentMenu.getType());
                    if (id != null) emit(ActivityEvent.Kind.OPEN, id.toString(), 0, now);
                } catch (UnsupportedOperationException unregisteredMenu) { ActivityHistoryController.gap(); }
            }
            menu = currentMenu;
            if (!SAMPLER.due(now)) return;
            if (!supported && health != null && !dying && player.getHealth() < health)
                emit(ActivityEvent.Kind.HURT, "minecraft:player", 0, now);
            health = player.getHealth();
            boolean interrupted = SAMPLER.sample(now);
            var position = player.blockPosition();
            if (!minecraft.level.hasChunkAt(position)) { ActivityHistoryController.gap(); return; }
            String biome = minecraft.level.getBiome(position).unwrapKey()
                    .map(key -> key.location().toString()).orElse("unknown");
            BlockPos foot = player.getOnPos();
            String footBlock = minecraft.level.hasChunkAt(foot)
                    ? BuiltInRegistries.BLOCK.getKey(minecraft.level.getBlockState(foot).getBlock()).toString() : "unknown";
            var skyPosition = BlockPos.containing(player.getX(), player.getEyeY(), player.getZ());
            var skyChunk = minecraft.level.getChunkSource().getChunk(skyPosition.getX() >> 4,
                    skyPosition.getZ() >> 4, net.minecraft.world.level.chunk.ChunkStatus.FULL, false);
            ActivityEnvironmentSample.Sky sky = skyStatus(minecraft.level.dimensionType().hasSkyLight(),
                    skyChunk != null && skyChunk.isLightCorrect(), () -> minecraft.level.canSeeSky(skyPosition));
            ActivityHistoryController.observeEnvironment(new ActivityEnvironmentSample(now,
                    minecraft.level.dimension().location().toString(), biome, player.getX(), player.getY(), player.getZ(),
                    footBlock, sky, ActivityEnvironmentSample.StructureStatus.UNKNOWN, List.of(),
                    ActivityEvent.Source.CLIENT, interrupted));
        } catch (RuntimeException unavailable) {
            SAMPLER.reset();
            ActivityHistoryController.gap();
        }
    }

    static ActivityEnvironmentSample.Sky skyStatus(boolean hasSkyLight, boolean lightCorrect,
                                                   java.util.function.BooleanSupplier visible) {
        if (!hasSkyLight) return ActivityEnvironmentSample.Sky.NOT_APPLICABLE;
        if (!lightCorrect) return ActivityEnvironmentSample.Sky.UNKNOWN;
        return visible.getAsBoolean() ? ActivityEnvironmentSample.Sky.VISIBLE : ActivityEnvironmentSample.Sky.OBSTRUCTED;
    }

    private static void emit(ActivityEvent.Kind kind, String subject, long amount, long now) {
        ActivityHistoryController.observe(new ActivityEvent(kind, subject, Math.max(0, now), Math.max(0, now),
                amount, 1, ActivityEvent.Source.CLIENT));
    }

    static String explorationSubject(String dimension, String biome, int x, int z) {
        return dimension + "|" + biome + "|区域:" + Math.floorDiv(x, 128) + "," + Math.floorDiv(z, 128);
    }


    static boolean confirmedMenuTransition(Object previous, Object current, Object inventory) {
        return previous != null && current != null && current != previous && current != inventory;
    }
    @SubscribeEvent
    public static void logout(ClientPlayerNetworkEvent.LoggingOut event) {
        com.minesystem.llm.LlmUsageTracker.shared().logSummary("world-logout");
        com.minesystem.dsh.ClientMcpHost.refreshMetadata();
        ActivityHistoryController.end();
        SAMPLER.reset(); lastBinding = null; menu = null; dead = null; health = null;
    }

    static final class EnvironmentSampler {
        private long at = -1;
        private final Runnable gap;
        EnvironmentSampler(Runnable gap) { this.gap = gap; }
        boolean due(long now) { return at < 0 || now < at || now - at >= SAMPLE_MS; }
        boolean sample(long now) {
            boolean interrupted = at < 0 || now <= at || now - at > 15_000;
            if (at >= 0 && interrupted) gap.run();
            at = now;
            return interrupted;
        }
        void pause() { if (at >= 0) gap.run(); reset(); }
        void reset() { at = -1; }
    }

    // Kept as a pure compatibility fixture for the previously accepted coarse sampler.

    static final class Sampler {
        private long at = -1;
        private String subject;
        private final Runnable gap;
        Sampler() { this(() -> { }); }
        Sampler(Runnable gap) { this.gap = gap; }
        void pause() { if (at >= 0) gap.run(); reset(); }
        boolean due(long now) { return at < 0 || now < at || now - at >= SAMPLE_MS; }
        ActivityEvent sample(String next, long now) {
            if (at >= 0 && (now < at || now - at > 7_500)) gap.run();
            long elapsed = at >= 0 && now >= at && now - at <= 7_500 && next.equals(subject) ? now - at : 0;
            long first = Math.max(0, now - elapsed);
            ActivityEvent result = new ActivityEvent(ActivityEvent.Kind.EXPLORE, next, first, Math.max(first, now),
                    elapsed, 1, ActivityEvent.Source.CLIENT);
            at = now; subject = next;
            return result;
        }
        void reset() { at = -1; subject = null; }
    }
}
