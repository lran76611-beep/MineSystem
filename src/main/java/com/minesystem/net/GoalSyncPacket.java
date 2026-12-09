package com.minesystem.net;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraftforge.network.NetworkEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

/** A bounded fragment of one authoritative goal snapshot, never a truncated JSON document. */
public record GoalSyncPacket(String setId, long revision, int index, int total, String chunk) {
    static final int CHUNK_CHARS = 4096;
    static final int MAX_PARTS = 512;
    private static final AtomicLong NEXT_REVISION = new AtomicLong();

    public GoalSyncPacket {
        if (setId == null || setId.isBlank() || setId.length() > Packets.MAX_STRING
                || revision <= 0 || total < 1 || total > MAX_PARTS || index < 0 || index >= total
                || chunk == null || chunk.isEmpty() || chunk.length() > CHUNK_CHARS)
            throw new IllegalArgumentException("invalid goal snapshot fragment");
    }

    public static List<GoalSyncPacket> split(String setId, String json) {
        if (setId == null || setId.isBlank() || setId.length() > Packets.MAX_STRING
                || json == null || json.isEmpty()) throw new IllegalArgumentException("invalid goal snapshot");
        List<String> chunks = new ArrayList<>();
        for (int start = 0; start < json.length();) {
            int end = Math.min(json.length(), start + CHUNK_CHARS);
            // UTF-8 encoding must not turn half a surrogate pair into a replacement character.
            if (end < json.length() && Character.isHighSurrogate(json.charAt(end - 1))
                    && Character.isLowSurrogate(json.charAt(end))) end--;
            if (chunks.size() == MAX_PARTS) throw new IllegalArgumentException("goal snapshot too large");
            chunks.add(json.substring(start, end));
            start = end;
        }
        long revision = NEXT_REVISION.incrementAndGet();
        List<GoalSyncPacket> packets = new ArrayList<>(chunks.size());
        for (int index = 0; index < chunks.size(); index++)
            packets.add(new GoalSyncPacket(setId, revision, index, chunks.size(), chunks.get(index)));
        return packets;
    }

    public static void encode(GoalSyncPacket m, FriendlyByteBuf b) {
        b.writeUtf(m.setId, Packets.MAX_STRING);
        b.writeLong(m.revision);
        b.writeVarInt(m.index);
        b.writeVarInt(m.total);
        b.writeUtf(m.chunk, CHUNK_CHARS);
    }

    public static GoalSyncPacket decode(FriendlyByteBuf b) {
        return new GoalSyncPacket(b.readUtf(Packets.MAX_STRING), b.readLong(), b.readVarInt(),
                b.readVarInt(), b.readUtf(CHUNK_CHARS));
    }

    public static void handle(GoalSyncPacket m, Supplier<NetworkEvent.Context> c) {
        var ctx = c.get();
        ctx.enqueueWork(() -> com.minesystem.client.ClientGoalMirror.accept(m));
        ctx.setPacketHandled(true);
    }
}
