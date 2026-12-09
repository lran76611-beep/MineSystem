package com.minesystem.net;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraftforge.network.NetworkEvent;

import java.util.function.Supplier;

/** Server to client: the player's whole view of the shop, as JSON (see {@code ShopService.snapshot}). */
public record ShopSyncPacket(String json) {

    /** A catalogue is larger than a quest title; still bounded so a hostile peer cannot ask for more. */
    static final int MAX_JSON = 1 << 20;

    public static void encode(ShopSyncPacket msg, FriendlyByteBuf buf) {
        String json = msg.json() == null ? "{}" : msg.json();
        if (json.length() > MAX_JSON) json = "{\"available\":true,\"tooLarge\":true}";
        buf.writeUtf(json, MAX_JSON);
    }

    public static ShopSyncPacket decode(FriendlyByteBuf buf) {
        return new ShopSyncPacket(buf.readUtf(MAX_JSON));
    }

    public static void handle(ShopSyncPacket msg, Supplier<NetworkEvent.Context> context) {
        NetworkEvent.Context ctx = context.get();
        ctx.enqueueWork(() -> com.minesystem.client.ClientShop.onSync(msg.json()));
        ctx.setPacketHandled(true);
    }
}
