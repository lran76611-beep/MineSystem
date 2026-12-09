package com.minesystem.net;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraftforge.network.NetworkEvent;

import java.util.function.Supplier;

/**
 * Tells the client whether the other side has the server half of this mod.
 *
 * <p>Needed because of the case that would otherwise fail confusingly: a player joins an ordinary
 * server with the client mod installed. Everything client-side works - the companion talks, the
 * quests are listed - and then a reward is owed and nothing can be paid. Without this the state
 * would be a reward that is neither granted nor refused, and no way to explain it. With it, the
 * player is told plainly that this server has no quest authority, and the reward stays owed.
 */
public record ServerPresencePacket(boolean present, String detail) {

    public static final String ABSENT = "此服务器未安装本 mod 的服务端部分：可以照常对话，但任务奖励无法发放。";

    public static void encode(ServerPresencePacket msg, FriendlyByteBuf buf) {
        buf.writeBoolean(msg.present());
        Packets.writeString(buf, msg.detail());
    }

    public static ServerPresencePacket decode(FriendlyByteBuf buf) {
        return new ServerPresencePacket(buf.readBoolean(), Packets.readString(buf));
    }

    public static void handle(ServerPresencePacket msg, Supplier<NetworkEvent.Context> context) {
        NetworkEvent.Context ctx = context.get();
        ctx.enqueueWork(() -> com.minesystem.client.ClientQuestMirror.onServerPresence(msg));
        ctx.setPacketHandled(true);
    }
}