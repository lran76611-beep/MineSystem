package com.minesystem.net;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.zip.GZIPInputStream;

/**
 * Client-side, bounded reassembly of the goal definitions a server pushes.
 *
 * <p>One document arrives as many compressed fragments and only the whole document may be
 * published: a partly received goal set would silently lose the nodes that had not arrived yet, and
 * the agent would plan against a roadmap that is not the pack's. Duplicate fragments are ignored,
 * conflicting duplicates discard the transfer, older transfers are superseded by newer ones, and
 * GZIP decompression is strictly bounded to {@code documentLength}.
 */
public final class GoalDefinitionAssembler {

    /** What one fragment produced: nothing, a complete document, or the end of the whole set. */
    public record Result(boolean complete, boolean end, String fileName, String json) {
        static final Result NONE = new Result(false, false, "", "");
        static final Result END = new Result(false, true, "", "");
    }

    private long latestTransfer;
    private String fileName = "";
    private byte[][] parts;
    private int received;
    private int documentLength;

    public void reset() {
        latestTransfer = 0;
        fileName = "";
        parts = null;
        received = 0;
        documentLength = 0;
    }

    public Result accept(GoalDefinitionPacket fragment) {
        if (fragment == null) return Result.NONE;
        if (fragment.transfer() < latestTransfer) return Result.NONE;
        if (fragment.transfer() > latestTransfer) {
            // A newer transfer supersedes whatever was half-received before it.
            reset();
            latestTransfer = fragment.transfer();
        }
        if (GoalDefinitionPacket.isEnd(fragment)) return Result.END;
        if (parts == null) {
            fileName = fragment.fileName();
            parts = new byte[fragment.total()][];
            received = 0;
            documentLength = fragment.documentLength();
        } else if (parts.length != fragment.total() || !fileName.equals(fragment.fileName())
                || documentLength != fragment.documentLength()) {
            // One transfer carries one document; anything else is not the document being built.
            parts = null;
            received = 0;
            return Result.NONE;
        }
        byte[] previous = parts[fragment.index()];
        if (previous != null) {
            if (!Arrays.equals(previous, fragment.part())) {
                // A conflicting duplicate must never form a hybrid document.
                parts = null;
                received = 0;
            }
            return Result.NONE;
        }
        parts[fragment.index()] = fragment.part();
        if (++received != parts.length) return Result.NONE;
        int compressedBytes = 0;
        for (byte[] part : parts) compressedBytes += part.length;
        ByteArrayOutputStream compressed = new ByteArrayOutputStream(compressedBytes);
        for (byte[] part : parts) compressed.writeBytes(part);
        parts = null;
        received = 0;
        byte[] uncompressed = gunzipBounded(compressed.toByteArray(), documentLength);
        if (uncompressed == null || uncompressed.length != documentLength) return Result.NONE;
        return new Result(true, false, fileName, new String(uncompressed, StandardCharsets.UTF_8));
    }

    private static byte[] gunzipBounded(byte[] compressed, int expectedLength) {
        if (expectedLength <= 0 || expectedLength > GoalDefinitionPacket.MAX_DOCUMENT_BYTES) return null;
        try (GZIPInputStream gzip = new GZIPInputStream(new ByteArrayInputStream(compressed))) {
            ByteArrayOutputStream out = new ByteArrayOutputStream(Math.min(expectedLength, 65536));
            byte[] buffer = new byte[8192];
            int total = 0;
            int read;
            while ((read = gzip.read(buffer)) != -1) {
                total += read;
                if (total > expectedLength) return null;
                out.write(buffer, 0, read);
            }
            return out.toByteArray();
        } catch (IOException corrupted) {
            return null;
        }
    }
}
