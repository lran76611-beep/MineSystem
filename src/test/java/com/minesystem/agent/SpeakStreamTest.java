package com.minesystem.agent;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class SpeakStreamTest {

    private static List<String> read(String... pieces) {
        List<String> out = new ArrayList<>();
        StringBuilder text = new StringBuilder();
        SpeakStream stream = new SpeakStream(new SpeakStream.Listener() {
            @Override public void onExpression(String expression) { out.add("e=" + expression); }
            @Override public void onText(String delta) { text.append(delta); }
        });
        for (String piece : pieces) stream.feed(piece);
        out.add("t=" + text);
        return out;
    }

    /** A newline in a line becomes a space: each line is one bubble, and a newline marks the next. */
    @Test void piecesCutAnywhereStillReadTheSame() {
        String whole = "{\"expression\":\"idle\",\"text\":\"他说：\\\"走吧\\\"\\n\\u4f60好 😊\",\"final\":true}";
        List<String> expected = List.of("e=idle", "t=他说：\"走吧\" 你好 😊");
        for (int cut = 0; cut <= whole.length(); cut++) {
            assertEquals(expected, read(whole.substring(0, cut), whole.substring(cut)), "cut at " + cut);
        }
        List<String> single = new ArrayList<>();
        for (char c : whole.toCharArray()) single.add(String.valueOf(c));
        assertEquals(expected, read(single.toArray(new String[0])), "one character at a time");
    }

    @Test void otherFieldsAndOrderDoNotMatter() {
        assertEquals(List.of("e=calm", "t=好"), read("{\"final\":false,\"meta\":{\"a\":[1,\"}\"]},\"text\":\"好\",\"expression\":\"calm\"}"));
        assertEquals(List.of("t=一"), read("{\"text\":\"一\"}{\"text\":\"二\"}"), "only the first object streams");
        assertEquals(List.of("t="), read("not json at all"));
    }
}
