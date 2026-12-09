package com.minesystem.agent;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.*;

class RequestLayoutTest {

    private static JsonObject msg(String role, String content) {
        JsonObject m = new JsonObject();
        m.addProperty("role", role);
        if (content != null) m.addProperty("content", content);
        return m;
    }

    private static JsonObject situation(String content) {
        JsonObject m = msg("user", content);
        m.addProperty("_kind", "situation");
        return m;
    }

    private static final Predicate<JsonObject> SENT = m -> true;
    private static final Predicate<JsonObject> IS_SITUATION =
            m -> m.has("_kind") && "situation".equals(m.get("_kind").getAsString());

    @Test void openingDropsTheExpressionTagAndStopsAtThePause() {
        assertEquals("哦", RequestLayout.opening("[e:smug] 哦~？你这不是挺会做生意的嘛。"));
        assertEquals("背包里只剩两根火", RequestLayout.opening("[e:idle] 背包里只剩两根火把。"),
                "an opening is at most eight characters");
        assertEquals("行吧", RequestLayout.opening("行吧，你的路。"));
        assertEquals("", RequestLayout.opening("[e:idle]"));
        assertEquals("", RequestLayout.opening(null));
    }

    @Test void recentOpeningsAreOldestFirstAndSkipToolOnlyReplies() {
        List<JsonObject> history = new ArrayList<>();
        history.add(msg("assistant", "[e:smug] 哦~今天手气不错嘛。"));
        history.add(msg("user", "天黑了"));
        history.add(msg("assistant", "去吧，门关好。"));
        history.add(msg("assistant", null)); // a tool call with no text
        history.add(msg("tool", "result"));
        history.add(msg("assistant", "早。睡得还行吧？"));
        assertEquals(List.of("哦", "去吧", "早"), RequestLayout.recentOpenings(history, 3));
        assertEquals(List.of("去吧", "早"), RequestLayout.recentOpenings(history, 2));
        assertTrue(RequestLayout.recentOpenings(history, 0).isEmpty());
    }

    @Test void varietyNoteNeedsTwoRepliesAndFillsThePlaceholder() {
        String template = "开头是：{openings}。换一种。";
        assertEquals("", RequestLayout.varietyNote(template, List.of("哦")),
                "one opening is not a habit yet");
        assertEquals("开头是：「哦」「去吧」。换一种。", RequestLayout.varietyNote(template, List.of("哦", "去吧")));
        assertEquals("", RequestLayout.varietyNote("", List.of("哦", "去吧")), "blank disables it");
        assertEquals("看看「a」「b」", RequestLayout.varietyNote("看看", List.of("a", "b")),
                "a template without the placeholder still names the openings");
    }

    @Test void labelledRouteIsACopySaysWhatItIsAndKeepsTheContent() {
        JsonObject route = situation("Pack route: saved");
        JsonObject labelled = RequestLayout.labelledRoute(route);
        String content = labelled.get("content").getAsString();
        assertTrue(content.startsWith(RequestLayout.ROUTE_LABEL));
        assertTrue(content.endsWith("Pack route: saved"));
        assertEquals("Pack route: saved", route.get("content").getAsString(), "the original is untouched");
        assertNull(RequestLayout.labelledRoute(null));
    }

    @Test void theTurnStartsAtTheSituationRecordedBeforeThePlayersLine() {
        List<JsonObject> history = List.of(
                situation("s1"), msg("user", "第一句"), msg("assistant", "回复"),
                situation("s2"), msg("user", "第二句"),
                msg("assistant", null), msg("tool", "查到了"));
        assertEquals(3, RequestLayout.currentTurnStart(history, SENT, IS_SITUATION),
                "tool rounds must not move the turn start");
    }

    @Test void withoutASituationTheTurnStartsAtThePlayersLine() {
        List<JsonObject> history = List.of(
                situation("s1"), msg("user", "第一句"), msg("assistant", "回复"),
                msg("user", "第二句"));
        assertEquals(3, RequestLayout.currentTurnStart(history, SENT, IS_SITUATION),
                "an older turn's situation must not be mistaken for this one's");
    }

    @Test void rowsThatAreNotSentDoNotCount() {
        List<JsonObject> history = List.of(msg("system", "hidden"), situation("s"), msg("user", "你好"));
        Predicate<JsonObject> notSystem = m -> !"system".equals(m.get("role").getAsString());
        assertEquals(0, RequestLayout.currentTurnStart(history, notSystem, IS_SITUATION));
        assertEquals(-1, RequestLayout.currentTurnStart(List.of(msg("assistant", "x")), SENT, IS_SITUATION));
    }
}
