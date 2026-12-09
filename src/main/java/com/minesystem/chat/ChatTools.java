package com.minesystem.chat;

import com.minesystem.AisysMod;
import com.minesystem.knowledge.ReceiptText;
import com.minesystem.agent.Tool;
import com.minesystem.state.CompanionState;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;

import java.util.List;

/**
 * Lets the companion hold on to things the player says matter.
 *
 * <p>Pinning exists because the context window is finite: without it, a preference
 * stated fifty messages ago is dropped by trimming and the companion appears to
 * forget something it was explicitly told to remember.
 */
@OnlyIn(Dist.CLIENT)
public final class ChatTools {

    public static final String PIN_PREFIX = "【长期备忘｜系统记录，不是本轮用户说的话】";
    static final String LEGACY_PIN_PREFIX = "（需长期记住）";

    public static String stripPinPrefix(String content) {
        if (content == null) return "";
        if (content.startsWith(PIN_PREFIX)) return content.substring(PIN_PREFIX.length()).trim();
        if (content.startsWith(LEGACY_PIN_PREFIX)) return content.substring(LEGACY_PIN_PREFIX.length()).trim();
        return content.trim();
    }

    private ChatTools() {
    }

    public static final class PinMessage implements Tool {
        @Override public String name() { return "pin_message"; }

        @Override public String description() {
            return "Permanently keep an important fact so it survives context trimming - "
                    + "player preferences, plans, or explicit 'remember this' requests. "
                    + "Requires 'text'. Use for durable facts, not for ordinary conversation.";
        }

        @Override public JsonObject parametersSchema() {
            JsonObject schema = new JsonObject();
            schema.addProperty("type", "object");
            JsonObject props = new JsonObject();
            JsonObject text = new JsonObject();
            text.addProperty("type", "string");
            text.addProperty("description", "The fact to remember, stated plainly.");
            props.add("text", text);
            schema.add("properties", props);
            JsonArray required = new JsonArray();
            required.add("text");
            schema.add("required", required);
            return schema;
        }

        @Override public String execute(JsonObject args) {
            CompanionState state = AisysMod.companion() == null ? null : AisysMod.companion().state();
            ChatStore store = AisysMod.getChatStore();
            if (state == null || store == null) return ReceiptText.error("minesystem.receipt.pin.error.state");

            String text = args.has("text") && !args.get("text").isJsonNull()
                    ? args.get("text").getAsString().trim() : "";
            if (text.isEmpty()) return ReceiptText.error("minesystem.receipt.error.required", "text");
            if (text.length() > 500) text = text.substring(0, 500);

            // Stored as a labelled user message (with TIER_PINNED) rather than role="system", so protocols
            // that hoist every system message to the top-level system field (OpenAI Responses, Anthropic,
            // Gemini) do not mutate byte 0 and invalidate the entire cached prefix when a fact is pinned.
            JsonObject message = new JsonObject();
            message.addProperty("role", "user");
            message.addProperty("content", PIN_PREFIX + text);
            store.add(message, ChatStore.TIER_PINNED);

            return ReceiptText.t("minesystem.receipt.pin.ok");
        }
    }

    /** Read side, useful after a trim or when resuming a world. */
    public static final class ListPinned implements Tool {
        @Override public String name() { return "list_pinned"; }

        @Override public String description() {
            return "List the facts currently pinned as long-term memory.";
        }

        @Override public JsonObject parametersSchema() {
            JsonObject schema = new JsonObject();
            schema.addProperty("type", "object");
            schema.add("properties", new JsonObject());
            return schema;
        }

        @Override public String execute(JsonObject args) {
            ChatStore store = AisysMod.getChatStore();
            if (store == null) return ReceiptText.error("minesystem.receipt.pin.error.state");

            List<JsonObject> pinned = store.pinned();
            if (pinned.isEmpty()) return ReceiptText.t("minesystem.receipt.pin.none");

            StringBuilder sb = new StringBuilder(ReceiptText.t("minesystem.receipt.pin.list", pinned.size())).append('\n');
            for (JsonObject message : pinned) {
                if (!message.has("content") || message.get("content").isJsonNull()) continue;
                String content = stripPinPrefix(message.get("content").getAsString());
                sb.append("- ").append(content).append("\n");
            }
            return sb.toString().trim();
        }
    }
}
