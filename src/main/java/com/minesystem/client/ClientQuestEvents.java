package com.minesystem.client;

import com.minesystem.AisysMod;
import com.mojang.logging.LogUtils;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import org.slf4j.Logger;

/**
 * Forgets what the last server said, on the way out.
 *
 * <p>Without this the client would carry one server's answer into the next connection - and the
 * thing it carries is "the other side has a quest authority", which is exactly the claim that must
 * not be stale. Joining an ordinary server after playing on one with the server half would keep
 * telling the player rewards were payable while nothing could pay them.
 */
@OnlyIn(Dist.CLIENT)
@Mod.EventBusSubscriber(modid = AisysMod.MODID, value = Dist.CLIENT)
public final class ClientQuestEvents {

    private static final Logger LOGGER = LogUtils.getLogger();

    private ClientQuestEvents() {
    }

    /** Joining a world: stay quiet on her own initiative until the client has settled. */
    @SubscribeEvent
    public static void onLoggingIn(ClientPlayerNetworkEvent.LoggingIn event) {
        com.minesystem.proactive.ProactiveReadyGate.shared().arm(System.currentTimeMillis());
    }

    @SubscribeEvent
    public static void onLoggingOut(ClientPlayerNetworkEvent.LoggingOut event) {
        ClientQuestMirror.reset();
        ClientShop.reset();
        com.minesystem.tasks.QuestStore.invalidate();
        if (AisysMod.getProactive() != null) AisysMod.getProactive().resetSession();
        com.minesystem.proactive.ProactiveReadyGate.shared().disarm();
        LOGGER.debug("[minesystem] quest authority state cleared");
    }
}