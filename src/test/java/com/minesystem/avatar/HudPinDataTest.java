package com.minesystem.avatar;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class HudPinDataTest {
    private static JsonObject message(String role, String content) {
        JsonObject message = new JsonObject();
        message.addProperty("role", role);
        message.addProperty("content", content);
        return message;
    }

    @Test
    void projectionKeepsOnlyBoundedRecentUserAndAssistantMessages() {
        List<JsonObject> history = new ArrayList<>();
        for (int i = 0; i < HudPinData.MAX_MESSAGES + 4; i++) {
            history.add(message(i % 2 == 0 ? "user" : "assistant", "entry-" + i));
        }
        history.add(message("tool", "internal tool response"));
        history.add(message("assistant", "  "));
        JsonObject malformed = new JsonObject();
        malformed.addProperty("role", "user");
        history.add(malformed);

        List<HudPinData.Message> recent = HudPinData.recentMessages(history);
        assertEquals(HudPinData.MAX_MESSAGES, recent.size());
        assertEquals("entry-4", recent.get(0).text());
        assertEquals("entry-" + (HudPinData.MAX_MESSAGES + 3), recent.get(recent.size() - 1).text());
        assertTrue(recent.stream().allMatch(row -> row.role().equals("user") || row.role().equals("assistant")));
    }

    @Test
    void longTextIsTruncatedOnlyAtCodePointBoundaries() {
        String text = "🙂".repeat(HudPinData.MAX_TEXT_CODEPOINTS + 3);
        List<HudPinData.Message> recent = HudPinData.recentMessages(List.of(message("assistant", text)));
        String bounded = recent.get(0).text();
        assertEquals(HudPinData.MAX_TEXT_CODEPOINTS + 1,
                bounded.codePointCount(0, bounded.length()));
        assertEquals("…", bounded.substring(bounded.offsetByCodePoints(0,
                HudPinData.MAX_TEXT_CODEPOINTS)));
        assertFalse(Character.isHighSurrogate(bounded.charAt(bounded.length() - 2)));
    }

    @Test
    void perTurnSituationRecordsAreNeverShownInThePinnedWindow() {
        JsonObject situation = com.minesystem.chat.ChatStore.situationMsg("# 此刻的处境\n现在是白天");
        List<HudPinData.Message> recent = HudPinData.recentMessages(List.of(
                message("user", "去哪条线？"), situation, message("assistant", "先不开线。")));
        assertEquals(List.of("去哪条线？", "先不开线。"), recent.stream().map(HudPinData.Message::text).toList());
    }

    @Test
    void nullOrEmptyHistoryIsAnEmptyProjection() {
        assertTrue(HudPinData.recentMessages(null).isEmpty());
        assertTrue(HudPinData.recentMessages(List.of()).isEmpty());
    }

    @Test
    void poisonedPseudoSpeakLinesAreUnwrappedForDisplay() {
        List<HudPinData.Message> recent = HudPinData.recentMessages(List.of(
                message("user", "做好了吗？"),
                message("assistant", "[调用工具 speak({\"expression\":\"idle\",\"final\":true,\"text\":\"熔炉做好了。背包里还有不少木头，能拿来烧刚才打到的肉。\"})]")));
        assertEquals(2, recent.size());
        assertEquals("熔炉做好了。背包里还有不少木头，能拿来烧刚才打到的肉。", recent.get(1).text());
    }
}
