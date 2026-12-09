package com.minesystem.agent;

import com.minesystem.llm.LlmClient;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class RequestPrefixTrackerTest {
    @Test void namesTheFirstMessageThatMovedWithoutItsContent() {
        RequestPrefixTracker tracker = new RequestPrefixTracker();
        List<JsonObject> tools = List.of();
        List<JsonObject> first = new ArrayList<>(List.of(LlmClient.userMsg("secret-a"), LlmClient.assistantMsg("secret-b")));
        assertEquals("first request", tracker.observe(first, tools));

        List<JsonObject> extended = new ArrayList<>(first);
        extended.add(LlmClient.userMsg("secret-c"));
        assertTrue(tracker.observe(extended, tools).contains("extends previous (2 -> 3 messages)"));

        List<JsonObject> moved = new ArrayList<>(List.of(LlmClient.userMsg("secret-a"),
                LlmClient.assistantMsg("secret-b-edited"), LlmClient.userMsg("secret-c")));
        String note = tracker.observe(moved, tools);
        assertTrue(note.contains("diverges at message 1/3 (assistant"), note);
        assertTrue(note.contains("tools same"), note);
        assertFalse(note.contains("secret"), "diagnostics carry positions, never the conversation");

        JsonObject tool = new JsonObject(); tool.addProperty("name", "x");
        assertTrue(tracker.observe(moved, List.of(tool)).contains("tools CHANGED"));
    }
}
