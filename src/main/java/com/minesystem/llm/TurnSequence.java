package com.minesystem.llm;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.List;

/**
 * Normalizes internal OpenAI-style conversation history before wire conversion so
 * Gemini and Anthropic never receive a leading assistant turn or consecutive
 * assistant turns ending in a tool call.
 */
public final class TurnSequence {

    static final String SYNTHETIC_OPENING_USER = "（系统连接已建立）";
    static final String SYNTHETIC_CONTINUE_USER = "（继续）";

    private TurnSequence() {
    }

    public static List<JsonObject> normalizeForWire(List<JsonObject> messages) {
        if (messages == null || messages.isEmpty()) return List.of();
        List<JsonObject> out = new ArrayList<>(messages.size() + 2);
        boolean seenNonSystem = false;
        String lastNonSystemRole = "";

        for (JsonObject original : messages) {
            if (original == null) continue;
            JsonObject msg = original.deepCopy();
            String role = ChatProtocol.str(msg, "role");
            if ("assistant".equals(role) && msg.has("content") && msg.get("content").isJsonPrimitive()) {
                String content = ChatProtocol.str(msg, "content");
                if (com.minesystem.chat.PseudoToolCallText.containsPseudoToolCall(content)) {
                    msg.addProperty("content", com.minesystem.chat.PseudoToolCallText.unwrapPlainText(content));
                }
            }
            boolean isSystem = "system".equals(role) || "developer".equals(role);
            if (isSystem) {
                out.add(msg);
                continue;
            }

            if (!seenNonSystem) {
                seenNonSystem = true;
                if ("assistant".equals(role)) {
                    out.add(LlmClient.userMsg(SYNTHETIC_OPENING_USER));
                    lastNonSystemRole = "user";
                }
            }

            if ("assistant".equals(role) && "assistant".equals(lastNonSystemRole) && hasNonEmptyToolCalls(msg)) {
                out.add(LlmClient.userMsg(SYNTHETIC_CONTINUE_USER));
            }

            out.add(msg);
            lastNonSystemRole = role;
        }
        return out;
    }

    private static boolean hasNonEmptyToolCalls(JsonObject msg) {
        if (!msg.has("tool_calls")) return false;
        JsonElement tc = msg.get("tool_calls");
        return tc.isJsonArray() && !tc.getAsJsonArray().isEmpty();
    }
}
