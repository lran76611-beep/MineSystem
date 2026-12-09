package com.minesystem.agent;

import com.minesystem.llm.LlmClient;
import com.google.gson.JsonObject;

import java.util.List;

/** Offline answers that speak the way a model now must: through a {@code speak} call. */
final class SpeakCalls {

    private SpeakCalls() {
    }

    /** A speak call saying {@code reply}; a leading "[e:name]" becomes its expression. */
    static LlmClient.ToolCall call(String id, String reply) {
        return new LlmClient.ToolCall(id, SpeakTool.NAME, arguments(reply, true));
    }

    static String arguments(String reply, boolean last) {
        String expression = "";
        String text = reply;
        java.util.regex.Matcher tag = java.util.regex.Pattern.compile("^\\[e:([^]]*)]\\s*").matcher(reply);
        if (tag.find()) {
            expression = tag.group(1);
            text = reply.substring(tag.end());
        }
        JsonObject args = new JsonObject();
        args.addProperty("expression", expression);
        args.addProperty("text", text);
        args.addProperty("final", last);
        return args.toString();
    }

    /** Streams the call's arguments in two pieces, as a provider would, and returns it. */
    static LlmClient.ChatResult answer(LlmClient.StreamCallback stream, String id, String reply) {
        String arguments = arguments(reply, true);
        int half = arguments.length() / 2;
        if (stream != null) {
            stream.onToolDelta("0", SpeakTool.NAME, arguments.substring(0, half));
            stream.onToolDelta("0", SpeakTool.NAME, arguments.substring(half));
        }
        return new LlmClient.ChatResult("", List.of(new LlmClient.ToolCall(id, SpeakTool.NAME, arguments)));
    }
}
