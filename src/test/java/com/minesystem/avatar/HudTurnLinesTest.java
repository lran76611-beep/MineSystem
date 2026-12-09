package com.minesystem.avatar;

import com.minesystem.chat.ChatStore;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** The corner bubble shows a turn's lines one after another, not only its last. */
class HudTurnLinesTest {

    private static JsonObject line(String text, String turn) {
        JsonObject message = new JsonObject();
        message.addProperty("role", "assistant");
        message.addProperty("content", text);
        if (turn != null) message.addProperty(ChatStore.TURN_KEY, turn);
        return message;
    }

    @Test void theNewestTurnsLinesComeInOrderWithoutTags() {
        JsonObject older = line("[e:idle] 上一轮", "a");
        JsonObject first = line("[e:idle] 等等，我翻翻。", "b");
        JsonObject second = line("[e:smile] 找到了。", "b");
        assertEquals(List.of("等等，我翻翻。", "找到了。"),
                HudAvatar.turnLines(List.of(older, first, second), second));
    }

    @Test void aReplyWithoutATurnIsItsOwnLine() {
        JsonObject old = line("一", null);
        JsonObject single = line("[e:idle] 二", null);
        assertEquals(List.of("二"), HudAvatar.turnLines(List.of(old, single), single));
    }
}
