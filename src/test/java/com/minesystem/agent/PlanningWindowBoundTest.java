package com.minesystem.agent;

import com.minesystem.llm.LlmClient;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** 0.15.167: the planning window keeps the newest whole runs inside its bounds, never a run cut in half. */
class PlanningWindowBoundTest {

    private static List<JsonObject> run(int index, int results) {
        List<JsonObject> out = new ArrayList<>();
        out.add(PlanningWindow.briefMsg("brief " + index));
        for (int i = 0; i < results; i++) out.add(LlmClient.assistantMsg("run " + index + " step " + i));
        return out;
    }

    @Test
    void theOldestWholeRunsGoFirstUntilTheWindowFitsItsMessageBound() {
        List<JsonObject> window = new ArrayList<>();
        for (int r = 0; r < 8; r++) window.addAll(run(r, 19)); // 8 runs x 20 messages = 160
        List<JsonObject> kept = PlanningWindow.bound(window, Integer.MAX_VALUE, PlanningWindow.KEEP_MESSAGES);
        assertEquals(120, kept.size(), "six newest runs fit under KEEP_MESSAGES (120)");
        assertTrue(PlanningWindow.isBrief(kept.get(0)), "the window still starts at a run's brief");
        assertEquals("brief 2", kept.get(0).get("content").getAsString());
    }

    @Test
    void theTokenBoundDropsOldRunsAndTheNewestRunAlwaysStays() {
        List<JsonObject> window = new ArrayList<>();
        String big = "x".repeat(60_000);
        window.add(PlanningWindow.briefMsg("brief 0"));
        window.add(LlmClient.assistantMsg(big));
        window.add(PlanningWindow.briefMsg("brief 1"));
        window.add(LlmClient.assistantMsg(big));
        List<JsonObject> kept = PlanningWindow.bound(window, 1_000, 56);
        assertEquals(2, kept.size(), "only the newest run is left: " + kept.size());
        assertEquals("brief 1", kept.get(0).get("content").getAsString());
    }

    @Test
    void aWindowInsideItsBoundsIsLeftAlone() {
        List<JsonObject> window = new ArrayList<>(run(0, 5));
        window.addAll(run(1, 5));
        assertEquals(window, PlanningWindow.bound(window, PlanningWindow.KEEP_TOKENS, PlanningWindow.KEEP_MESSAGES));
    }
}
