package com.minesystem.agent;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.Predicate;

/**
 * Where request-only lines go in an ordinary conversation turn, kept apart from AgentLoop so the
 * placement rules can be tested without a model.
 *
 * <p>Two things here exist for the voice rather than for the plan. The route state used to be
 * the last message of every request, so even a player saying "nice weather" was answered by a
 * model whose most recent input was a key=value planning dump - and replies drifted back to the
 * current goal. It now sits just before the turn it belongs to: still in the request, no longer
 * the last word. And a model that sees its own earlier replies imitates them, which is how a
 * companion ends up opening every message the same way; a short note naming those openings is
 * the cheapest counter that does not touch the cached prefix.
 */
public final class RequestLayout {

    /** Prefix that tells the model the route block is a record, not something the player said. */
    public static final String ROUTE_LABEL = "（系统记录：整合包路线与目标计划。规划或推进任务时参考；"
            + "这不是用户说的话，闲聊时不必提起。）";

    private static final int OPENING_CHARS = 8;
    private static final String OPENING_STOPS = "，。！？!?,.…~～;；：:\n";

    private RequestLayout() {
    }

    /** A copy of the route message carrying the label, or null when there is no route. */
    public static JsonObject labelledRoute(JsonObject route) {
        if (route == null) return null;
        JsonObject copy = route.deepCopy();
        String content = content(copy);
        copy.addProperty("content", ROUTE_LABEL + (content.startsWith("\n") ? "" : "\n") + content);
        return copy;
    }

    /**
     * Index, among the messages that are actually sent, where the current turn starts: the
     * latest user line, or the situation stored right before it. Tool rounds add only assistant
     * and tool rows, so the answer is the same for every round of a turn. -1 when there is no
     * user line at all.
     *
     * @param visible     the stored history window, bookkeeping fields intact
     * @param sent        whether a stored row reaches the model
     * @param isSituation whether a stored row is a situation record
     */
    public static int currentTurnStart(List<JsonObject> visible, Predicate<JsonObject> sent,
                                       Predicate<JsonObject> isSituation) {
        int lastUser = -1;
        boolean situationBefore = false;
        boolean previousWasSituation = false;
        int index = 0;
        for (JsonObject message : visible) {
            if (message == null || !sent.test(message)) continue;
            boolean situation = isSituation.test(message);
            if ("user".equals(string(message.get("role")))
                    && !com.minesystem.chat.ChatStore.isPinned(message)) {
                lastUser = index;
                situationBefore = !situation && previousWasSituation;
            }
            previousWasSituation = situation;
            index++;
        }
        return situationBefore ? lastUser - 1 : lastUser;
    }

    /**
     * How the latest assistant replies opened, oldest first, at most {@code limit} of them.
     * Replies that are only tool calls are skipped: they have no opening to repeat.
     */
    public static List<String> recentOpenings(List<JsonObject> messages, int limit) {
        List<String> openings = new ArrayList<>();
        if (messages == null || limit <= 0) return openings;
        for (int i = messages.size() - 1; i >= 0 && openings.size() < limit; i--) {
            JsonObject message = messages.get(i);
            if (message == null || !"assistant".equals(string(message.get("role")))) continue;
            String said = content(message);
            if (said.isBlank()) said = SpeakTool.spokenText(message);
            String opening = opening(said);
            if (!opening.isEmpty()) openings.add(opening);
        }
        Collections.reverse(openings);
        return openings;
    }

    /** The first words of a reply: expression tag removed, cut at a pause or 8 code points. */
    public static String opening(String reply) {
        if (reply == null) return "";
        String text = reply.strip().replaceFirst("^\\[e:[^]]*]\\s*", "").strip();
        StringBuilder out = new StringBuilder();
        for (int i = 0, count = 0; i < text.length() && count < OPENING_CHARS; count++) {
            int c = text.codePointAt(i);
            if (OPENING_STOPS.indexOf(c) >= 0) break;
            out.appendCodePoint(c);
            i += Character.charCount(c);
        }
        return out.toString().strip();
    }

    /**
     * The anti-repetition note, or empty. It needs at least two earlier replies: one opening is
     * not a habit yet, and naming it would only make the model avoid a perfectly good word.
     */
    public static String varietyNote(String template, List<String> openings) {
        if (template == null || template.isBlank() || openings == null || openings.size() < 2) return "";
        StringBuilder quoted = new StringBuilder();
        for (String opening : openings) quoted.append("「").append(opening).append("」");
        return template.contains("{openings}")
                ? template.replace("{openings}", quoted.toString())
                : template + quoted;
    }

    private static String content(JsonObject message) {
        String value = string(message.get("content"));
        return value == null ? "" : value;
    }

    private static String string(JsonElement element) {
        if (element == null || element.isJsonNull() || !element.isJsonPrimitive()
                || !element.getAsJsonPrimitive().isString()) return null;
        return element.getAsString();
    }
}
