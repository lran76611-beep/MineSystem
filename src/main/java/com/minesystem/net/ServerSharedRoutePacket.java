package com.minesystem.net;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraftforge.network.NetworkEvent;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

/**
 * S2C bounded fragment of a server-cached shared pack route.
 */
public record ServerSharedRoutePacket(long transfer, String goalSetId, String fingerprint,
                                      int index, int total, byte[] part, int totalBytes) {

    public static final int PART_BYTES = RouteTransferAssembler.PART_BYTES;
    public static final int MAX_PARTS = RouteTransferAssembler.MAX_PARTS;
    public static final int MAX_ROUTE_BYTES = RouteTransferAssembler.MAX_ROUTE_BYTES;

    private static final AtomicLong NEXT_TRANSFER = new AtomicLong();

    public ServerSharedRoutePacket {
        if (transfer <= 0 || goalSetId == null || goalSetId.isBlank() || goalSetId.length() > 128
                || fingerprint == null || fingerprint.isBlank() || fingerprint.length() > 128
                || total <= 0 || total > MAX_PARTS || index < 0 || index >= total
                || totalBytes <= 0 || totalBytes > MAX_ROUTE_BYTES
                || part == null || part.length == 0 || part.length > PART_BYTES) {
            throw new IllegalArgumentException("invalid server shared route fragment");
        }
    }

    public static List<ServerSharedRoutePacket> split(String goalSetId, String fingerprint, String summary) {
        if (goalSetId == null || goalSetId.isBlank() || fingerprint == null || fingerprint.isBlank()
                || summary == null || summary.isBlank()) {
            throw new IllegalArgumentException("invalid shared route arguments");
        }
        byte[] raw = summary.getBytes(StandardCharsets.UTF_8);
        if (raw.length == 0 || raw.length > MAX_ROUTE_BYTES) {
            throw new IllegalArgumentException("route summary UTF-8 length out of bounds: " + raw.length);
        }
        int total = (raw.length + PART_BYTES - 1) / PART_BYTES;
        if (total > MAX_PARTS) {
            throw new IllegalArgumentException("route summary exceeds max fragments: " + total);
        }
        long transfer = NEXT_TRANSFER.incrementAndGet();
        List<ServerSharedRoutePacket> packets = new ArrayList<>(total);
        for (int start = 0, index = 0; start < raw.length; start += PART_BYTES, index++) {
            int end = Math.min(raw.length, start + PART_BYTES);
            packets.add(new ServerSharedRoutePacket(transfer, goalSetId.trim(), fingerprint.trim(),
                    index, total, Arrays.copyOfRange(raw, start, end), raw.length));
        }
        return packets;
    }

    public static void encode(ServerSharedRoutePacket msg, FriendlyByteBuf buf) {
        buf.writeLong(msg.transfer);
        buf.writeUtf(msg.goalSetId, 128);
        buf.writeUtf(msg.fingerprint, 128);
        buf.writeVarInt(msg.index);
        buf.writeVarInt(msg.total);
        buf.writeVarInt(msg.totalBytes);
        buf.writeByteArray(msg.part);
    }

    public static ServerSharedRoutePacket decode(FriendlyByteBuf buf) {
        long transfer = buf.readLong();
        String goalSetId = buf.readUtf(128);
        String fingerprint = buf.readUtf(128);
        int index = buf.readVarInt();
        int total = buf.readVarInt();
        int totalBytes = buf.readVarInt();
        return new ServerSharedRoutePacket(transfer, goalSetId, fingerprint,
                index, total, buf.readByteArray(PART_BYTES), totalBytes);
    }

    public static void handle(ServerSharedRoutePacket msg, Supplier<NetworkEvent.Context> context) {
        NetworkEvent.Context ctx = context.get();
        ctx.enqueueWork(() -> com.minesystem.client.ClientSharedPackRoutes.accept(msg));
        ctx.setPacketHandled(true);
    }
}
