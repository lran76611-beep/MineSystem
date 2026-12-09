package com.minesystem.agent;

import com.minesystem.llm.LlmClient;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class GeminiToolHistoryTest {
    @Test void argumentNormalizationRetainsNativeSignatureForTheNextToolTurn() {
        JsonObject part = new JsonObject();
        part.addProperty("thoughtSignature", "fixture-signed-part");
        LlmClient.ToolCall original = new LlmClient.ToolCall("call", "lookup", "{ \"item\": \"minecraft:stone\" }", part);
        List<LlmClient.ToolCall> expanded = AgentLoop.expandCalls(List.of(original));
        assertEquals(1, expanded.size());
        assertEquals("call", expanded.get(0).id());
        assertEquals("{\"item\":\"minecraft:stone\"}", expanded.get(0).arguments());
        assertEquals("fixture-signed-part", expanded.get(0).geminiPart().get("thoughtSignature").getAsString());
        assertTrue(LlmClient.assistantMsgWithTools("", expanded).toString().contains("fixture-signed-part"));
        assertNull(new LlmClient.ToolCall("old", "lookup", "{}").geminiPart());
    }
}
