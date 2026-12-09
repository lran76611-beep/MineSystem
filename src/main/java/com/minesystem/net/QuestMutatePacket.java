package com.minesystem.net;

import com.minesystem.server.QuestAuthority;
import com.mojang.logging.LogUtils;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.network.NetworkEvent;
import org.slf4j.Logger;

import java.util.function.Supplier;

/**
 * A client asking the server to add, replace or drop a quest.
 *
 * <p>The agent writes quests, and the agent is the player's - it runs on their client with their
 * key. But a quest is what a reward is defined by, so a quest the server does not have is a reward
 * the server will refuse to pay. The agent's own work therefore has to be handed over: this is how
 * a quest it invents becomes one the server will honour.
 *
 * <p>The whole quest travels as JSON, which is already the format it is stored in - one shape for
 * the file, the network and the person reading it, rather than a third schema to keep in step.
 */
public record QuestMutatePacket(String operation, String questJson) {

    private static final Logger LOGGER = LogUtils.getLogger();

    /** Replaces or inserts a quest. */
    public static final String UPSERT = "upsert";
    /** Removes a quest. */
    public static final String REMOVE = "remove";

    public static void encode(QuestMutatePacket msg, FriendlyByteBuf buf) {
        Packets.writeString(buf, msg.operation());
        Packets.writeString(buf, msg.questJson());
    }

    public static QuestMutatePacket decode(FriendlyByteBuf buf) {
        return new QuestMutatePacket(Packets.readString(buf), Packets.readString(buf));
    }

    public static void handle(QuestMutatePacket msg, Supplier<NetworkEvent.Context> context) {
        NetworkEvent.Context ctx = context.get();
        ServerPlayer player = ctx.getSender();
        if (player == null) {
            ctx.setPacketHandled(true);
            return;
        }
        ctx.enqueueWork(() -> {
            try {
                QuestAuthority.mutate(player, msg.operation(), msg.questJson());
            } catch (Throwable t) {
                // A malformed quest from a client must not take the connection down; the sender
                // is told instead, because otherwise the agent would think it had been saved.
                LOGGER.warn("[minesystem] quest {} refused: {}", msg.operation(), t.toString());
                AisysNetwork.CHANNEL_INSTANCE.send(
                        net.minecraftforge.network.PacketDistributor.PLAYER.with(() -> player),
                        new QuestOperationResultPacket(
                                "abandon".equalsIgnoreCase(msg.operation()) || REMOVE.equalsIgnoreCase(msg.operation())
                                        ? msg.questJson() : "",
                                false, "任务数据无法解析：" + t.getMessage(),
                                "abandon".equalsIgnoreCase(msg.operation()) ? "abandon"
                                        : REMOVE.equalsIgnoreCase(msg.operation()) ? "remove" : ""));
            }
        });
        ctx.setPacketHandled(true);
    }
}