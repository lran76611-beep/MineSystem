package com.minesystem.net;

import com.minesystem.server.QuestAuthority;
import com.mojang.logging.LogUtils;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.network.NetworkEvent;
import org.slf4j.Logger;

import java.util.function.Supplier;

/**
 * A client reporting progress it observed for one step.
 *
 * <p>What the server does with this is check it, not believe it: the step must exist, the amount
 * must meet what the quest asks, and the quest must not already be finished. That is the right
 * division for a companion that runs in the client - the client is the side that can see the
 * player's screen and hear their voice, so it is the side that observes events; the server is the
 * side that owns the inventory, so it is the side that decides what the observation is worth.
 *
 * <p>Said plainly in the docs as well, because it is a real limitation: this stops a bug or a
 * stale client from paying out wrongly, it does not stop a <em>modified</em> client from claiming
 * work it did not do. Guarding against that would mean replaying the world server-side, which
 * would mean the agent living on the server - and the agent is the player's, with the player's key.
 */
public record StepProgressPacket(String questId, String stepId, long progress) {

    private static final Logger LOGGER = LogUtils.getLogger();

    public static void encode(StepProgressPacket msg, FriendlyByteBuf buf) {
        Packets.writeString(buf, msg.questId());
        Packets.writeString(buf, msg.stepId());
        buf.writeVarLong(Math.max(0L, msg.progress()));
    }

    public static StepProgressPacket decode(FriendlyByteBuf buf) {
        return new StepProgressPacket(Packets.readString(buf), Packets.readString(buf), buf.readVarLong());
    }

    public static void handle(StepProgressPacket msg, Supplier<NetworkEvent.Context> context) {
        NetworkEvent.Context ctx = context.get();
        ServerPlayer player = ctx.getSender();
        if (player == null) {
            ctx.setPacketHandled(true);
            return;
        }
        // The authority may touch inventories and world state, so it must run on the server thread.
        ctx.enqueueWork(() -> {
            try {
                QuestAuthority.progress(player, msg.questId(), msg.stepId(), msg.progress());
            } catch (Throwable t) {
                // A bad report must not take the connection down.
                LOGGER.warn("[minesystem] step progress refused ({}:{}): {}",
                        msg.questId(), msg.stepId(), t.toString());
            }
        });
        ctx.setPacketHandled(true);
    }
}