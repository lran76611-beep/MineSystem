package com.minesystem.net;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraftforge.network.NetworkEvent;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;
import java.util.zip.GZIPOutputStream;

/**
 * One bounded, GZIP-compressed fragment of a goal-definition document the server owns.
 *
 * <p>A dedicated server is the only side that has the pack's quest files, so it is the only side
 * that can say what the pack asks of the player. The real pack's imported set is 2,926,244 bytes,
 * which exceeds the 2 MB raw fragment cap; GZIP keeps it well inside {@link #MAX_PARTS} fragments
 * of {@link #PART_BYTES} bytes while {@link #documentLength} pins the exact uncompressed length.
 */
public record GoalDefinitionPacket(long transfer, String fileName, int index, int total,
                                   byte[] part, int documentLength) {

    /** Bytes of the compressed payload carried per packet. */
    public static final int PART_BYTES = 8192;
    /** Hard cap on fragments per document; past this the sender warns and skips the document. */
    public static final int MAX_PARTS = 254;
    /** Hard cap on one uncompressed document, before it is prepared for the wire. */
    public static final int MAX_DOCUMENT_BYTES = 8 * 1024 * 1024;

    private static final AtomicLong NEXT_TRANSFER = new AtomicLong();

    /** Thrown rather than sending a document the receiver would refuse anyway. */
    public static final class TooLargeException extends RuntimeException {
        public TooLargeException(String message) {
            super(message);
        }
    }

    public GoalDefinitionPacket {
        if (transfer <= 0 || index < 0 || total < 0 || total > MAX_PARTS
                || fileName == null || fileName.length() > 128
                || documentLength < 0 || documentLength > MAX_DOCUMENT_BYTES
                || part == null || part.length > PART_BYTES) {
            throw new IllegalArgumentException("invalid goal definition fragment");
        }
        if (total == 0) {
            if (index != 0 || part.length != 0 || documentLength != 0 || !fileName.isEmpty()) {
                throw new IllegalArgumentException("invalid goal definition end marker");
            }
        } else if (index >= total || part.length == 0 || documentLength == 0) {
            throw new IllegalArgumentException("invalid goal definition fragment");
        }
    }

    /** True for the marker that says "that was the whole set", including an empty one. */
    public static boolean isEnd(GoalDefinitionPacket packet) {
        return packet != null && packet.total() == 0;
    }

    /** The end-of-definitions marker, so a client stops waiting and publishes what it has. */
    public static GoalDefinitionPacket end() {
        return new GoalDefinitionPacket(NEXT_TRANSFER.incrementAndGet(), "", 0, 0, new byte[0], 0);
    }

    /**
     * Compresses and splits one document into wire fragments under a fresh transfer id.
     *
     * @throws TooLargeException when the document cannot fit the cap; the caller warns instead
     */
    public static List<GoalDefinitionPacket> split(String fileName, String json) {
        if (fileName == null || fileName.isBlank() || json == null || json.isEmpty()) {
            throw new IllegalArgumentException("invalid goal definition");
        }
        byte[] raw = json.getBytes(StandardCharsets.UTF_8);
        if (raw.length > MAX_DOCUMENT_BYTES) {
            throw new TooLargeException(fileName + " is " + raw.length + " bytes, over the "
                    + MAX_DOCUMENT_BYTES + " byte limit");
        }
        byte[] compressed = gzip(raw);
        if (compressed.length > MAX_DOCUMENT_BYTES) {
            throw new TooLargeException(fileName + " compressed to " + compressed.length + " bytes, over the "
                    + MAX_DOCUMENT_BYTES + " byte limit");
        }
        long transfer = NEXT_TRANSFER.incrementAndGet();
        int total = (compressed.length + PART_BYTES - 1) / PART_BYTES;
        if (total > MAX_PARTS) {
            throw new TooLargeException(fileName + " needs " + total + " fragments, over the "
                    + MAX_PARTS + " fragment limit");
        }
        List<GoalDefinitionPacket> packets = new ArrayList<>(total);
        for (int start = 0, index = 0; start < compressed.length; start += PART_BYTES, index++) {
            int end = Math.min(compressed.length, start + PART_BYTES);
            packets.add(new GoalDefinitionPacket(transfer, fileName, index, total,
                    Arrays.copyOfRange(compressed, start, end), raw.length));
        }
        return packets;
    }

    private static byte[] gzip(byte[] raw) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(Math.min(raw.length, 65536));
        try (GZIPOutputStream gzip = new GZIPOutputStream(out)) {
            gzip.write(raw);
        } catch (IOException impossible) {
            throw new IllegalStateException("cannot compress goal definition", impossible);
        }
        return out.toByteArray();
    }

    public static void encode(GoalDefinitionPacket m, FriendlyByteBuf b) {
        b.writeLong(m.transfer);
        b.writeUtf(m.fileName, 128);
        b.writeVarInt(m.index);
        b.writeVarInt(m.total);
        b.writeVarInt(m.documentLength);
        b.writeByteArray(m.part);
    }

    public static GoalDefinitionPacket decode(FriendlyByteBuf b) {
        long transfer = b.readLong();
        String fileName = b.readUtf(128);
        int index = b.readVarInt();
        int total = b.readVarInt();
        int documentLength = b.readVarInt();
        return new GoalDefinitionPacket(transfer, fileName, index, total,
                b.readByteArray(PART_BYTES), documentLength);
    }

    public static void handle(GoalDefinitionPacket m, Supplier<NetworkEvent.Context> c) {
        var ctx = c.get();
        ctx.enqueueWork(() -> com.minesystem.client.ClientGoalDefinitions.accept(m));
        ctx.setPacketHandled(true);
    }
}
