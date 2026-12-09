package com.minesystem.avatar;

import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.List;

/** Pure bounded projection of actual conversation records for the pinned HUD window. */
public final class HudPinData {
    public static final int MAX_MESSAGES = 14;
    public static final int MAX_TEXT_CODEPOINTS = 500;

    public record Message(String role, String text) { }

    private HudPinData() { }

    public static List<Message> recentMessages(List<JsonObject> history) {
        if (history == null || history.isEmpty()) return List.of();
        List<Message> result = new ArrayList<>();
        for (JsonObject message : history) {
            if (message == null || !message.has("role") || !message.has("content")
                    || message.get("content").isJsonNull()) continue;
            // Per-turn situations and pinned memos are internal user-role records for the model only.
            if (com.minesystem.chat.ChatStore.isSituation(message)
                    || com.minesystem.chat.ChatStore.isPinned(message)) continue;
            String role;
            String text;
            try {
                role = message.get("role").getAsString();
                text = message.get("content").getAsString();
            } catch (RuntimeException malformed) {
                continue;
            }
            if ("user".equals(role)) text = withReferenceLabels(message, text);
            else if ("assistant".equals(role)) text = com.minesystem.chat.PseudoToolCallText.unwrapPlainText(text);
            if (!("user".equals(role) || "assistant".equals(role)) || text.isBlank()) continue;
            result.add(new Message(role, limit(text)));
            if (result.size() > MAX_MESSAGES) result.remove(0);
        }
        return List.copyOf(result);
    }

    /**
     * A message with references stores, after the player's words, a data block for the model only; the chat
     * page shows the words and the references (TranscriptPlan) and the phone showed the block. The phone now
     * shows the words and the referenced objects' names.
     */
    static String withReferenceLabels(JsonObject message, String content) {
        java.util.List<com.minesystem.chat.reference.ChatReference> references =
                com.minesystem.chat.reference.ChatReferences.fromMessage(message);
        if (references.isEmpty()) return content;
        String words = com.minesystem.chat.reference.ChatReferences.displayText(message).strip();
        java.util.List<String> labels = new java.util.ArrayList<>();
        for (var reference : references) if (reference.label() != null && !reference.label().isBlank()) labels.add(reference.label());
        String cited = labels.isEmpty() ? "" : "〔" + String.join("、", labels) + "〕";
        return words.isEmpty() ? cited : cited.isEmpty() ? words : words + " " + cited;
    }

    private static String limit(String text) {
        int count = text.codePointCount(0, text.length());
        if (count <= MAX_TEXT_CODEPOINTS) return text;
        return text.substring(0, text.offsetByCodePoints(0, MAX_TEXT_CODEPOINTS)) + "…";
    }
}
