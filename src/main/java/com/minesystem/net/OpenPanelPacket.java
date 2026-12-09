package com.minesystem.net;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraftforge.network.NetworkEvent;

import java.util.function.Supplier;

/**
 * "Open this panel, focused on this entry" - sent by the server because a click belongs to it.
 *
 * <p>A chat line's click event is executed by the server (see {@link com.minesystem.chat.PanelLink}),
 * so a name that opens a client-side page is a round trip: the client sends
 * {@code /minesystempanel <panel> <id>}, the server recognises the root and answers with this. The
 * server needs to know nothing about panels - it relays what the player asked for back to that
 * same player, and the client decides whether the panel and the id mean anything.
 *
 * <p>Only ever sent to the player who asked: the panel is on their own screen, and no other
 * player's view should change because someone clicked a line in their own chat.
 */
public record OpenPanelPacket(String panel, String id, String goalSetId) {

    public OpenPanelPacket(String panel, String id) { this(panel, id, ""); }

    public static void encode(OpenPanelPacket msg, FriendlyByteBuf buf) {
        Packets.writeString(buf, msg.panel());
        Packets.writeString(buf, msg.id());
        Packets.writeString(buf, msg.goalSetId());
    }

    public static OpenPanelPacket decode(FriendlyByteBuf buf) {
        return new OpenPanelPacket(Packets.readString(buf), Packets.readString(buf), Packets.readString(buf));
    }

    public static void handle(OpenPanelPacket msg, Supplier<NetworkEvent.Context> context) {
        NetworkEvent.Context ctx = context.get();
        // The panel is a client surface, so it is opened on the client thread.
        ctx.enqueueWork(() -> com.minesystem.client.AisysPanels.open(msg.panel(), msg.id(), msg.goalSetId()));
        ctx.setPacketHandled(true);
    }
}
