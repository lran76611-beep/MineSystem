package com.minesystem.net;

import com.minesystem.AisysMod;
import net.minecraft.resources.ResourceLocation;
import net.minecraftforge.network.NetworkDirection;
import net.minecraftforge.network.NetworkRegistry;
import net.minecraftforge.network.simple.SimpleChannel;

import java.util.Optional;

/**
 * The mod's network channel.
 *
 * <p>This exists because of one fact that cannot be worked around: <em>inventories belong to the
 * server</em>. A companion that hands out rewards is not a client-side mod, whatever else about it
 * is - and the previous approach (asking the server to run {@code /give} through the player's own
 * connection) was a workaround for having no server half at all. It needed the player to have
 * cheats enabled, it did nothing on a server that did not grant them, and the server had no idea
 * what any quest had promised.
 *
 * <p>So there are two halves now. The server holds the quest definitions, the progress ledger and
 * the rewards, and it is the only side that can move an item into a player's inventory. The client
 * keeps everything that is genuinely per-player - the agent, the model key, the voice, the UI -
 * and asks.
 *
 * <p>That split is also why nothing here carries an API key: the companion each player talks to is
 * their own, and the server never needs to know who is speaking for it.
 */
public final class AisysNetwork {

    /** Bumped for wire changes or authority semantics unsafe on an older peer. */
    public static final String VERSION = "12";

    private static final String CHANNEL = "main";

    /**
     * Registered on both sides in common setup; a dedicated server installs the same channel.
     *
     * <p>The constructor is used rather than {@code ResourceLocation.fromNamespaceAndPath}, which
     * does not exist on 1.20.1 - it arrived in 1.21. That mistake crashed the game at startup with
     * {@code NoSuchMethodError} in this class's static initialiser, which then left the mod in a
     * broken state and took the whole client down. The deprecated-constructor warning is the price
     * of the method actually existing; a warning is better than a crash. It compiled either way,
     * which is why this went unnoticed until the mod was run.
     */
    // Both categories: javac reports this constructor under "removal" (it is deprecated for
    // removal), and a suppression of "deprecation" alone leaves the warning in place - which is
    // exactly what happened, and the warning was then hidden by an incremental build that never
    // recompiled this file. Same note applies in AisysRadialIcons.
    @SuppressWarnings({"deprecation", "removal"})
    public static final SimpleChannel CHANNEL_INSTANCE = NetworkRegistry.newSimpleChannel(
            new ResourceLocation(AisysMod.MODID, CHANNEL),
            () -> VERSION,
            VERSION::equals,
            VERSION::equals);

    private AisysNetwork() {
    }

    /** The next packet index, assigned in registration order. */
    private static int nextId;

    /**
     * Registers every packet, each with the direction it may travel.
     *
     * <p>The direction is not decoration. Registering without one leaves the packet acceptable from
     * either side, so a client could send a server-to-client message - and the handlers for those
     * name client-only classes, which on a dedicated server would be a class that is not there.
     * Declaring the direction makes Forge refuse the wrong way round before any handler runs, which
     * is what the API's own documentation means by preventing spoofing.
     */
    public static void register() {
        nextId = 0;
        // Client asks the server to record progress it observed.
        CHANNEL_INSTANCE.registerMessage(nextId++, StepProgressPacket.class,
                StepProgressPacket::encode, StepProgressPacket::decode,
                StepProgressPacket::handle, Optional.of(NetworkDirection.PLAY_TO_SERVER));
        // Client asks the server to pay a reward.
        CHANNEL_INSTANCE.registerMessage(nextId++, ClaimRewardPacket.class,
                ClaimRewardPacket::encode, ClaimRewardPacket::decode,
                ClaimRewardPacket::handle, Optional.of(NetworkDirection.PLAY_TO_SERVER));
        // Client asks the server to add, change or drop a quest (the agent's own work).
        CHANNEL_INSTANCE.registerMessage(nextId++, QuestMutatePacket.class,
                QuestMutatePacket::encode, QuestMutatePacket::decode,
                QuestMutatePacket::handle, Optional.of(NetworkDirection.PLAY_TO_SERVER));
        // Server sends the truth: every quest and its progress, on join and after a change.
        CHANNEL_INSTANCE.registerMessage(nextId++, QuestSyncPacket.class,
                QuestSyncPacket::encode, QuestSyncPacket::decode,
                QuestSyncPacket::handle, Optional.of(NetworkDirection.PLAY_TO_CLIENT));
        // Server sends the outcome of a reward request, so the reason is never guessed at.
        CHANNEL_INSTANCE.registerMessage(nextId++, RewardResultPacket.class,
                RewardResultPacket::encode, RewardResultPacket::decode,
                RewardResultPacket::handle, Optional.of(NetworkDirection.PLAY_TO_CLIENT));
        // Whether the other side has the server half at all.
        CHANNEL_INSTANCE.registerMessage(nextId++, ServerPresencePacket.class,
                ServerPresencePacket::encode, ServerPresencePacket::decode,
                ServerPresencePacket::handle, Optional.of(NetworkDirection.PLAY_TO_CLIENT));
        // Server tells the client to open one of its panels. It has to come from here because a
        // clicked chat line is run by the server, not the client (see PanelLink).
        CHANNEL_INSTANCE.registerMessage(nextId++, OpenPanelPacket.class,
                OpenPanelPacket::encode, OpenPanelPacket::decode,
                OpenPanelPacket::handle, Optional.of(NetworkDirection.PLAY_TO_CLIENT));
        CHANNEL_INSTANCE.registerMessage(nextId++, QuestOperationResultPacket.class,
                QuestOperationResultPacket::encode, QuestOperationResultPacket::decode,
                QuestOperationResultPacket::handle, Optional.of(NetworkDirection.PLAY_TO_CLIENT));
        CHANNEL_INSTANCE.registerMessage(nextId++, ConfirmStepPacket.class,
                ConfirmStepPacket::encode, ConfirmStepPacket::decode,
                ConfirmStepPacket::handle, Optional.of(NetworkDirection.PLAY_TO_SERVER));
        CHANNEL_INSTANCE.registerMessage(nextId++, GoalRequestPacket.class,
                GoalRequestPacket::encode, GoalRequestPacket::decode,
                GoalRequestPacket::handle, Optional.of(NetworkDirection.PLAY_TO_SERVER));
        CHANNEL_INSTANCE.registerMessage(nextId++, GoalSyncPacket.class,
                GoalSyncPacket::encode, GoalSyncPacket::decode,
                GoalSyncPacket::handle, Optional.of(NetworkDirection.PLAY_TO_CLIENT));
        CHANNEL_INSTANCE.registerMessage(nextId++, ShareCardPacket.class,
                ShareCardPacket::encode, ShareCardPacket::decode,
                ShareCardPacket::handle, Optional.of(NetworkDirection.PLAY_TO_SERVER));
        CHANNEL_INSTANCE.registerMessage(nextId++, ReceiveCardPacket.class,
                ReceiveCardPacket::encode, ReceiveCardPacket::decode,
                ReceiveCardPacket::handle, Optional.of(NetworkDirection.PLAY_TO_CLIENT));
        CHANNEL_INSTANCE.registerMessage(nextId++, ShareCardResultPacket.class,
                ShareCardResultPacket::encode, ShareCardResultPacket::decode,
                ShareCardResultPacket::handle, Optional.of(NetworkDirection.PLAY_TO_CLIENT));
        // The shop: the server's snapshot of catalogue and balance, a purchase request, its outcome.
        CHANNEL_INSTANCE.registerMessage(nextId++, ShopSyncPacket.class,
                ShopSyncPacket::encode, ShopSyncPacket::decode,
                ShopSyncPacket::handle, Optional.of(NetworkDirection.PLAY_TO_CLIENT));
        CHANNEL_INSTANCE.registerMessage(nextId++, ShopBuyPacket.class,
                ShopBuyPacket::encode, ShopBuyPacket::decode,
                ShopBuyPacket::handle, Optional.of(NetworkDirection.PLAY_TO_SERVER));
        CHANNEL_INSTANCE.registerMessage(nextId++, ShopResultPacket.class,
                ShopResultPacket::encode, ShopResultPacket::decode,
                ShopResultPacket::handle, Optional.of(NetworkDirection.PLAY_TO_CLIENT));
        // Client reports the system link: on activation (consumes the terminal) and on joining a linked world.
        CHANNEL_INSTANCE.registerMessage(nextId++, TerminalLinkedPacket.class,
                TerminalLinkedPacket::encode, TerminalLinkedPacket::decode,
                TerminalLinkedPacket::handle, Optional.of(NetworkDirection.PLAY_TO_SERVER));
        // Server identifies this world so a recreated world behind the same address gets a fresh save.
        CHANNEL_INSTANCE.registerMessage(nextId++, WorldIdentityPacket.class,
                WorldIdentityPacket::encode, WorldIdentityPacket::decode,
                WorldIdentityPacket::handle, Optional.of(NetworkDirection.PLAY_TO_CLIENT));
        // Dedicated server pushes its goal-set definitions in bounded compressed fragments.
        CHANNEL_INSTANCE.registerMessage(nextId++, GoalDefinitionPacket.class,
                GoalDefinitionPacket::encode, GoalDefinitionPacket::decode,
                GoalDefinitionPacket::handle, Optional.of(NetworkDirection.PLAY_TO_CLIENT));
        // Dedicated server shared pack-route cache: chunked C2S upload and S2C broadcast/handshake.
        CHANNEL_INSTANCE.registerMessage(nextId++, ClientRouteSharePacket.class,
                ClientRouteSharePacket::encode, ClientRouteSharePacket::decode,
                ClientRouteSharePacket::handle, Optional.of(NetworkDirection.PLAY_TO_SERVER));
        CHANNEL_INSTANCE.registerMessage(nextId++, ServerSharedRoutePacket.class,
                ServerSharedRoutePacket::encode, ServerSharedRoutePacket::decode,
                ServerSharedRoutePacket::handle, Optional.of(NetworkDirection.PLAY_TO_CLIENT));
    }
}