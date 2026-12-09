package com.minesystem.net;

import com.mojang.logging.LogUtils;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.network.NetworkEvent;
import org.slf4j.Logger;

import java.util.function.Supplier;

/**
 * Client to server: buy {@code quantity} of an entry. An empty id only asks for a fresh snapshot.
 *
 * <p>The server looks the entry up in its own catalogue and checks the price, the limit, the lock
 * and the balance itself; nothing the client says about any of them is used.
 */
public record ShopBuyPacket(String entryId, int quantity) {

    private static final Logger LOGGER = LogUtils.getLogger();

    public static void encode(ShopBuyPacket msg, FriendlyByteBuf buf) {
        Packets.writeString(buf, msg.entryId());
        buf.writeVarInt(msg.quantity());
    }

    public static ShopBuyPacket decode(FriendlyByteBuf buf) {
        return new ShopBuyPacket(Packets.readString(buf), buf.readVarInt());
    }

    public static void handle(ShopBuyPacket msg, Supplier<NetworkEvent.Context> context) {
        NetworkEvent.Context ctx = context.get();
        ServerPlayer player = ctx.getSender();
        if (player != null) {
            ctx.enqueueWork(() -> {
                try {
                    com.minesystem.shop.ShopService.buy(player, msg.entryId(), msg.quantity());
                } catch (Throwable t) {
                    LOGGER.warn("[minesystem] shop purchase failed ({} x{}): {}", msg.entryId(), msg.quantity(), t.toString());
                }
            });
        }
        ctx.setPacketHandled(true);
    }
}
