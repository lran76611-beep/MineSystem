package com.minesystem.journal;

import com.minesystem.AisysMod;
import com.minesystem.affinity.AffinityEvent;
import com.minesystem.affinity.AffinityPolicy;
import com.minesystem.recognize.RecognitionRegistry;
import com.minesystem.state.CompanionState;
import com.mojang.logging.LogUtils;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import net.minecraftforge.event.entity.living.LivingDeathEvent;
import net.minecraftforge.event.entity.player.AdvancementEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.event.level.BlockEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import org.slf4j.Logger;

/**
 * Bridges Forge's gameplay events into the recognition layer.
 *
 * <p>A Forge event arrives here - this is the only place that knows about Forge
 * events - is handed to {@link RecognitionRegistry}, and whatever a recognizer
 * makes of it is written to the journal and the relationship. The judgement about
 * what a given moment means lives in the recognizers, not here.
 */
@OnlyIn(Dist.CLIENT)
@Mod.EventBusSubscriber(modid = AisysMod.MODID, value = Dist.CLIENT)
public final class JournalHooks {

    private static final Logger LOGGER = LogUtils.getLogger();

    private JournalHooks() {
    }

    @SubscribeEvent
    public static void onClientTick(net.minecraftforge.event.TickEvent.ClientTickEvent event) {
        if (event.phase != net.minecraftforge.event.TickEvent.Phase.END) return;
        var proactive = AisysMod.getProactive();
        if (proactive != null) proactive.observeGameplay();
    }

    @SubscribeEvent
    public static void onItemCrafted(PlayerEvent.ItemCraftedEvent event) {
        publish(event);
    }

    @SubscribeEvent
    public static void onItemSmelted(PlayerEvent.ItemSmeltedEvent event) {
        publish(event);
    }

    @SubscribeEvent
    public static void onSuccessfulItemUse(net.minecraftforge.event.entity.living.LivingEntityUseItemEvent.Finish event) {
        publish(event);
    }

    @SubscribeEvent
    public static void onPlayerChangedDimension(PlayerEvent.PlayerChangedDimensionEvent event) {
        publish(event);
    }

    @SubscribeEvent(priority = net.minecraftforge.eventbus.api.EventPriority.LOWEST)
    public static void onLivingDeath(LivingDeathEvent event) {
        publish(event);
    }

    @SubscribeEvent(priority = net.minecraftforge.eventbus.api.EventPriority.LOWEST)
    public static void onBlockPlaced(BlockEvent.EntityPlaceEvent event) {
        publish(event);
    }

    /** Advancements let packs contribute recognizable progress without custom hooks. */
    @SubscribeEvent
    public static void onAdvancement(AdvancementEvent event) {
        publish(event);
    }

    @SubscribeEvent
    public static void onPlayerLoggedIn(PlayerEvent.PlayerLoggedInEvent event) {
        publish(event);
    }

    /** Hands one gameplay event to the client-owned journal and tracking layers. */
    private static void publish(Object event) {
        net.minecraft.client.Minecraft minecraft = net.minecraft.client.Minecraft.getInstance();
        if (minecraft == null) return;
        if (!minecraft.isSameThread()) {
            var owner = minecraft.player == null ? null : minecraft.player.getUUID();
            var world = minecraft.level;
            var context = AisysMod.companion();
            if (owner == null || world == null || context == null) return;
            var state = context.state();
            var slot = context.slotDir();
            minecraft.execute(() -> {
                var active = AisysMod.companion();
                if (minecraft.player == null || minecraft.level != world || !owner.equals(minecraft.player.getUUID())
                        || active != context || context.state() != state
                        || !java.util.Objects.equals(slot, context.slotDir())) return;
                publishOnClient(event);
            });
            return;
        }
        publishOnClient(event);
    }

    private static void publishOnClient(Object event) {
        if (event instanceof PlayerEvent.PlayerLoggedInEvent) AisysMod.refreshCompanionBinding();
        try {
            RecognitionRegistry.handle(event);
        } catch (Throwable t) {
            LOGGER.warn("[minesystem] recognizer failed on {}: {}",
                    event.getClass().getSimpleName(), t.toString());
        }
        try {
            com.minesystem.goals.GoalTracker.onGameplayEvent(event);
        } catch (Throwable t) {
            LOGGER.warn("[minesystem] goal detection failed on {}: {}",
                    event.getClass().getSimpleName(), t.toString());
        }
        try {
            com.minesystem.tasks.StepTracker.onGameplayEvent(event);
        } catch (Throwable t) {
            LOGGER.warn("[minesystem] step detection failed on {}: {}",
                    event.getClass().getSimpleName(), t.toString());
        }
    }


    /**
     * Records relationship evidence through the unified policy. The old overload
     * remains for integrations compiled against the previous API.
     */
    public static void recordAffinity(CompanionState state, String dimension, int delta,
                                      String reason) {
        recordAffinity(state, dimension, delta, reason,
                "legacy:" + System.nanoTime(), AffinityPolicy.SOURCE_LEGACY);
    }

    public static AffinityPolicy.Result recordAffinity(CompanionState state, String dimension,
                                                        int delta, String reason,
                                                        String eventId, String source) {
        if (state == null || delta == 0) {
            return new AffinityPolicy.Result(AffinityPolicy.Status.UNAVAILABLE, 0, 0, 0,
                    "state unavailable");
        }
        return AffinityPolicy.apply(state,
                new AffinityEvent(eventId, source, dimension, delta, reason));
    }
}
