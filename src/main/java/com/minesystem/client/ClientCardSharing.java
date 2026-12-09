package com.minesystem.client;

import com.minesystem.AisysMod;
import com.minesystem.chat.CardShareLink;
import com.minesystem.knowledge.CardReceiveIntent;
import com.minesystem.knowledge.CardShareRequests;
import com.minesystem.chat.ModTag;
import com.minesystem.knowledge.CardShareContent;
import com.minesystem.knowledge.CardStore;
import com.minesystem.knowledge.KnowledgeCard;
import com.minesystem.net.AisysNetwork;
import com.minesystem.net.ShareCardPacket;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.Connection;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ClickEvent;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.client.event.ScreenEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.event.TickEvent;
import java.util.function.Consumer;
import java.util.UUID;

/** Only explicit publish/receipt routes touch the network and local library respectively. */
@OnlyIn(Dist.CLIENT)
@Mod.EventBusSubscriber(modid = AisysMod.MODID, value = Dist.CLIENT)
public final class ClientCardSharing {
    private static final CardReceiveIntent INTENTS = new CardReceiveIntent();
    private static final CardShareRequests PUBLISH_REQUESTS = new CardShareRequests();
    private ClientCardSharing() { }

    public static boolean share(KnowledgeCard card, Consumer<Boolean> completion) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.player == null || minecraft.getConnection() == null) return false;
        Connection connection = minecraft.getConnection().getConnection();
        if (!AisysNetwork.CHANNEL_INSTANCE.isRemotePresent(connection)) {
            tell("minesystem.cards.share.unsupported");
            return false;
        }
        KnowledgeCard current = card == null ? null : CardStore.get(card.id);
        if (current == null) return false;
        UUID requestId = null;
        try {
            String json = CardShareContent.encode(current);
            requestId = PUBLISH_REQUESTS.begin(connection, completion, publishNow());
            if (requestId == null) return false;
            AisysNetwork.CHANNEL_INSTANCE.sendToServer(new ShareCardPacket(requestId, json));
            return true;
        } catch (RuntimeException failure) {
            if (requestId != null) PUBLISH_REQUESTS.finish(connection, requestId, false, publishNow());
            tell("minesystem.cards.share.invalid");
            return false;
        }
    }

    public static void published(UUID requestId, boolean success, Connection connection) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.player == null || minecraft.getConnection() == null
                || minecraft.getConnection().getConnection() != connection) return;
        PUBLISH_REQUESTS.finish(connection, requestId, success, publishNow());
    }

    @SubscribeEvent
    public static void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase == TickEvent.Phase.END) PUBLISH_REQUESTS.expire(publishNow());
    }

    private static long publishNow() { return System.nanoTime() / 1_000_000L; }

    /** Chat clicks use sendUnsignedCommand, bypassing Forge's typed client-command hook. */
    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void onChatClick(ScreenEvent.MouseButtonPressed.Pre event) {
        if (event.getButton() != 0 || !(event.getScreen() instanceof ChatScreen) || Screen.hasShiftDown()) return;
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.player == null || minecraft.getConnection() == null) return;
        var style = minecraft.gui.getChat().getClickedComponentStyleAt(event.getMouseX(), event.getMouseY());
        ClickEvent click = style == null ? null : style.getClickEvent();
        if (click == null || click.getAction() != ClickEvent.Action.RUN_COMMAND) return;
        UUID token = CardShareLink.tokenFromCommand(click.getValue());
        if (token != null) INTENTS.begin(minecraft.getConnection().getConnection(), token, System.currentTimeMillis());
    }

    @SubscribeEvent
    public static void onLogout(ClientPlayerNetworkEvent.LoggingOut event) {
        INTENTS.clear();
        PUBLISH_REQUESTS.cancel();
    }

    public static void receive(UUID token, String json, Connection connection) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.player == null || minecraft.getConnection() == null
                || minecraft.getConnection().getConnection() != connection) return;
        if (!INTENTS.consume(connection, token, System.currentTimeMillis())) return;
        CardStore.ReceiveResult result = CardStore.receiveShared(json);
        tell(switch (result) {
            case SAVED -> "minesystem.cards.share.saved";
            case ALREADY_SAVED -> "minesystem.cards.share.alreadySaved";
            case FAILED -> "minesystem.cards.share.saveFailed";
        });
    }

    private static void tell(String key) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.player != null) minecraft.player.sendSystemMessage(
                Component.literal(ModTag.prefix()).append(Component.translatable(key)));
    }
}
