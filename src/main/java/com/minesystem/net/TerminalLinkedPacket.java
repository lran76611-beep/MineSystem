package com.minesystem.net;

import com.minesystem.item.TerminalLink;
import com.mojang.logging.LogUtils;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.network.NetworkEvent;
import org.slf4j.Logger;

import java.util.function.Supplier;

/**
 * The client telling the server it has linked the system (docs/HANDOFF_FIRST_LINK.md).
 *
 * <p>{@code consume} is sent once, at the moment of activation: the server records the link and removes
 * the player's terminals. Without it the packet only records a link the client already had - sent on joining
 * a world where the companion is active, so a save linked before this flag existed stops being handed a
 * terminal on every login. The worst a modified client can do with either is lose its own terminal.
 */
public record TerminalLinkedPacket(boolean consume) {

    private static final Logger LOGGER = LogUtils.getLogger();

    public static void encode(TerminalLinkedPacket msg, FriendlyByteBuf buf) {
        buf.writeBoolean(msg.consume());
    }

    public static TerminalLinkedPacket decode(FriendlyByteBuf buf) {
        return new TerminalLinkedPacket(buf.readBoolean());
    }

    public static void handle(TerminalLinkedPacket msg, Supplier<NetworkEvent.Context> context) {
        NetworkEvent.Context ctx = context.get();
        ServerPlayer player = ctx.getSender();
        if (player != null) {
            ctx.enqueueWork(() -> {
                try {
                    TerminalLink.report(player, msg.consume());
                } catch (Throwable t) {
                    LOGGER.warn("[minesystem] terminal link report failed: {}", t.toString());
                }
            });
        }
        ctx.setPacketHandled(true);
    }
}
