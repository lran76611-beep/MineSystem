package com.minesystem.agent;

import com.google.gson.JsonObject;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Diagnostic only: says where a request stops repeating the previous one, which is where the provider's
 * prefix cache stops paying. Field log 2026-11-16: ordinary chat turns kept a fixed 19,584-token hit and
 * missed ~13k behind it on every turn, and nothing in the log said which message moved. One line per
 * request names the first message that differs (index and role, never the content).
 */
final class RequestPrefixTracker {
    private List<String> lastMessages = List.of();
    private String lastTools = "";

    /** Compares with the previous request of this loop and remembers this one. */
    synchronized String observe(List<JsonObject> messages, List<JsonObject> tools) {
        List<String> current = new ArrayList<>(messages.size());
        for (JsonObject message : messages) current.add(digest(message.toString()));
        String toolsDigest = digest(String.valueOf(tools));
        String note = describe(lastMessages, lastTools, current, toolsDigest, messages);
        lastMessages = List.copyOf(current);
        lastTools = toolsDigest;
        return note;
    }

    static String describe(List<String> previous, String previousTools, List<String> current, String tools,
                           List<JsonObject> messages) {
        if (previous.isEmpty()) return "first request";
        String toolsNote = previousTools.equals(tools) ? "tools same" : "tools CHANGED";
        int same = 0;
        int limit = Math.min(previous.size(), current.size());
        while (same < limit && previous.get(same).equals(current.get(same))) same++;
        if (same == previous.size()) {
            return toolsNote + ", extends previous (" + previous.size() + " -> " + current.size() + " messages)";
        }
        String role = same < messages.size() ? role(messages.get(same)) : "?";
        int charsAfter = 0;
        for (int i = same; i < messages.size(); i++) charsAfter += messages.get(i).toString().length();
        return toolsNote + ", diverges at message " + same + "/" + current.size() + " (" + role
                + ", previous had " + previous.size() + "), " + charsAfter + " chars re-sent from there";
    }

    private static String role(JsonObject message) {
        return message.has("role") && message.get("role").isJsonPrimitive() ? message.get("role").getAsString() : "?";
    }

    static String digest(String text) {
        try {
            byte[] hash = java.security.MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder out = new StringBuilder();
            for (int i = 0; i < 8; i++) out.append(String.format("%02x", hash[i]));
            return out.toString();
        } catch (java.security.NoSuchAlgorithmException impossible) {
            return Integer.toHexString(text.hashCode());
        }
    }
}
