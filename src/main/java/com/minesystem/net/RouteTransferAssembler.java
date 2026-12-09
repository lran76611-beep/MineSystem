package com.minesystem.net;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/**
 * Bounded reassembler for fragmented UTF-8 pack-route transfers (used symmetrically by both the
 * server per-player receiver and the client shared-route receiver).
 */
public final class RouteTransferAssembler {

    public static final int PART_BYTES = 16_000;
    public static final int MAX_PARTS = 32;
    public static final int MAX_ROUTE_BYTES = 256 * 1024;

    public record CompletedRoute(String goalSetId, String fingerprint, String summary) { }

    private long latestTransfer;
    private String goalSetId = "";
    private String fingerprint = "";
    private byte[][] parts;
    private int received;
    private int totalBytes;

    public synchronized void reset() {
        latestTransfer = 0;
        goalSetId = "";
        fingerprint = "";
        parts = null;
        received = 0;
        totalBytes = 0;
    }

    public synchronized CompletedRoute accept(long transfer, String setId, String fp,
                                              int index, int total, byte[] part, int expectedBytes) {
        if (transfer <= 0 || setId == null || setId.isBlank() || fp == null || fp.isBlank()
                || total <= 0 || total > MAX_PARTS || index < 0 || index >= total
                || part == null || part.length == 0 || part.length > PART_BYTES
                || expectedBytes <= 0 || expectedBytes > MAX_ROUTE_BYTES) {
            return null;
        }
        if (transfer < latestTransfer) return null;
        if (transfer > latestTransfer) {
            reset();
            latestTransfer = transfer;
        }
        if (parts == null) {
            goalSetId = setId;
            fingerprint = fp;
            parts = new byte[total][];
            received = 0;
            totalBytes = expectedBytes;
        } else if (parts.length != total || !goalSetId.equals(setId)
                || !fingerprint.equals(fp) || totalBytes != expectedBytes) {
            parts = null;
            received = 0;
            return null;
        }
        byte[] previous = parts[index];
        if (previous != null) {
            if (!Arrays.equals(previous, part)) {
                parts = null;
                received = 0;
            }
            return null;
        }
        parts[index] = part;
        if (++received != parts.length) return null;
        int sum = 0;
        for (byte[] chunk : parts) sum += chunk.length;
        if (sum != totalBytes) {
            parts = null;
            received = 0;
            return null;
        }
        ByteArrayOutputStream whole = new ByteArrayOutputStream(totalBytes);
        for (byte[] chunk : parts) whole.writeBytes(chunk);
        parts = null;
        received = 0;
        return new CompletedRoute(goalSetId, fingerprint, new String(whole.toByteArray(), StandardCharsets.UTF_8));
    }
}
