package com.minesystem.net;

import com.mojang.logging.LogUtils;
import net.minecraft.network.FriendlyByteBuf;
import org.slf4j.Logger;

/**
 * How a packet is written and read, in one place.
 *
 * <p>The reason this is separated rather than inlined into each packet: an encode/decode pair that
 * does not agree only fails when two sides actually talk, which in development is the one moment
 * hardest to arrange. Written this way, each pair can be round-tripped in a test with no game.
 */
public final class Packets {

    private static final Logger LOGGER = LogUtils.getLogger();

    /** Guard for a string that a malformed or hostile client could otherwise make enormous. */
    static final int MAX_STRING = 4096;
    /** Guard for a list that could otherwise be sized to exhaust memory. */
    static final int MAX_COLLECTION = 8192;

    private Packets() {
    }

    /**
     * Writes a string, truncated to the bound rather than refused past it.
     *
     * <p>Deliberately truncating: the strings here are titles and descriptions, and losing the tail
     * of a very long one is a far smaller harm than a packet the server rejects - which would take
     * down a whole sync, or a whole progress report, over a description nobody finished reading.
     * The reader enforces the same bound, so the two cannot disagree about where the end is.
     */
    static void writeString(FriendlyByteBuf buf, String value) {
        String text = value == null ? "" : value;
        if (text.length() > MAX_STRING) text = text.substring(0, MAX_STRING);
        buf.writeUtf(text, MAX_STRING);
    }

    static String readString(FriendlyByteBuf buf) {
        return buf.readUtf(MAX_STRING);
    }

    /**
     * Reads a count that the other side claims.
     *
     * <p>A count is only trusted up to a limit: a client that says "8192 quests follow" and then
     * sends nothing must not be able to allocate on the server's behalf, and a negative one must
     * not become a negative array size.
     */
    static int readCount(FriendlyByteBuf buf) {
        int count = buf.readVarInt();
        if (count < 0 || count > MAX_COLLECTION) {
            LOGGER.warn("[minesystem] refusing a packet claiming {} entries", count);
            throw new IllegalArgumentException("bad collection length: " + count);
        }
        return count;
    }

    /** Writes a count that {@link #readCount} will accept, or refuses to lie about it. */
    static void writeCount(FriendlyByteBuf buf, int count) {
        if (count < 0 || count > MAX_COLLECTION) {
            throw new IllegalArgumentException("collection too large to send: " + count);
        }
        buf.writeVarInt(count);
    }
}