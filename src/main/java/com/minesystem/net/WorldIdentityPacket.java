package com.minesystem.net;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraftforge.network.NetworkEvent;

import java.util.function.Supplier;

/**
 * Sent first on player login so the client knows which world answers behind this server address
 * (and whether this player already has a server-side system link) before binding a local companion
 * save or reporting a system link.
 *
 * <p>Wire-compatible with protocol version 12 peers: the trailing {@code playerLinked} byte is
 * optional on decode so older servers and older clients interoperate cleanly.
 */
public record WorldIdentityPacket(String worldIdentity, boolean playerLinkedKnown, boolean playerLinked) {

    public WorldIdentityPacket {
        worldIdentity = worldIdentity == null ? "" : worldIdentity.trim();
        if (!playerLinkedKnown) playerLinked = false;
    }

    public WorldIdentityPacket(String worldIdentity) {
        this(worldIdentity, false, false);
    }

    public WorldIdentityPacket(String worldIdentity, boolean playerLinked) {
        this(worldIdentity, true, playerLinked);
    }

    public static void encode(WorldIdentityPacket msg, FriendlyByteBuf buf) {
        Packets.writeString(buf, msg.worldIdentity());
        if (msg.playerLinkedKnown()) {
            buf.writeBoolean(msg.playerLinked());
        }
    }

    public static WorldIdentityPacket decode(FriendlyByteBuf buf) {
        String id = Packets.readString(buf);
        if (buf.isReadable()) {
            return new WorldIdentityPacket(id, true, buf.readBoolean());
        }
        return new WorldIdentityPacket(id, false, false);
    }

    public static void handle(WorldIdentityPacket msg, Supplier<NetworkEvent.Context> context) {
        NetworkEvent.Context ctx = context.get();
        ctx.enqueueWork(() -> com.minesystem.client.ClientQuestMirror.onWorldIdentity(msg));
        ctx.setPacketHandled(true);
    }
}
