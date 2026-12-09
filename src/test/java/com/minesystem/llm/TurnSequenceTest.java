package com.minesystem.llm;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class TurnSequenceTest {
    @Test
    void normalizeForWireUnwrapsPoisonedPseudoSpeakAssistantMessages() {
        JsonObject poisoned = LlmClient.assistantMsg(
                "[调用工具 speak({\"expression\":\"idle\",\"final\":true,\"text\":\"熔炉做好了。背包里还有不少木头，能拿来烧刚才打到的肉。\"})]");
        List<JsonObject> normalized = TurnSequence.normalizeForWire(List.of(
                LlmClient.userMsg("做好了吗？"),
                poisoned));

        assertEquals(2, normalized.size());
        assertEquals("熔炉做好了。背包里还有不少木头，能拿来烧刚才打到的肉。",
                ChatProtocol.str(normalized.get(1), "content"));
        assertTrue(ChatProtocol.str(poisoned, "content").contains("[调用工具"),
                "wire normalization must not mutate persisted history");
    }

    @Test
    void normalizeForWireStillInsertsOpeningAndContinueUserTurns() {
        JsonObject assistant = LlmClient.assistantMsg("你好");
        JsonObject toolTurn = LlmClient.assistantMsgWithTools("", List.of(new LlmClient.ToolCall("id-1", "player_status", "{}")));
        List<JsonObject> normalized = TurnSequence.normalizeForWire(List.of(assistant, toolTurn));
        assertEquals(4, normalized.size());
        assertEquals("user", ChatProtocol.str(normalized.get(0), "role"));
        assertEquals("assistant", ChatProtocol.str(normalized.get(1), "role"));
        assertEquals("user", ChatProtocol.str(normalized.get(2), "role"));
        assertEquals("assistant", ChatProtocol.str(normalized.get(3), "role"));
    }
}
