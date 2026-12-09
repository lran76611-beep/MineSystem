package com.minesystem.chat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import java.io.File;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A tool call carries a label so a replayed transcript can name it.
 *
 * <p>The transcript is a record of what the companion did: a reply that produced a
 * recipe card is confusing without the lookup that fetched it. The label therefore has
 * to survive a save/load like any other part of the record — but it must never reach the
 * model, which has no use for it and would be paying for it on every request.
 */
class ToolLabelPersistenceTest {

    private static JsonObject toolMessage(String label) {
        return toolMessage(label, null);
    }

    private static JsonObject toolMessage(String label, Long durationMs) {
        JsonObject msg = new JsonObject();
        msg.addProperty("role", "tool");
        msg.addProperty("tool_call_id", "call_1");
        msg.addProperty("content", "Commands (2): ...");
        if (label != null) msg.addProperty("_label", label);
        msg.addProperty("_output", "the result");
        if (durationMs != null) msg.addProperty("_duration_ms", durationMs);
        return msg;
    }

    @Test
    void labelSurvivesReload(@TempDir Path dir) {
        File log = dir.resolve("chat.jsonl").toFile();
        ChatStore store = new ChatStore(log);
        store.add(toolMessage("查配方：橡木木板", 1234L));

        ChatStore reloaded = new ChatStore(log);
        JsonObject restored = reloaded.history().stream()
                .filter(m -> "tool".equals(m.get("role").getAsString()))
                .findFirst().orElse(null);

        assertNotNull(restored, "the tool message should have been persisted");
        assertEquals("查配方：橡木木板", restored.get("_label").getAsString());
        assertEquals(1234L, restored.get("_duration_ms").getAsLong());
    }
    @Test
    void labelNeverReachesTheModel() {
        JsonObject forModel = ChatStore.forModel(toolMessage("查配方：橡木木板"));
        assertNotNull(forModel);
        assertFalse(forModel.has("_label"),
                "an underscore field is bookkeeping and must be stripped");
        assertTrue(forModel.has("content"), "the real payload stays");
    }

    @Test
    void measuredDurationPersistsForTranscriptButNeverReachesModel() {
        JsonObject stored = toolMessage("查配方", 2345L);
        var plan = TranscriptPlan.of(java.util.List.of(stored));
        assertEquals(2345L, ((TranscriptPlan.Tool) plan.get(0)).durationMs());
        JsonObject model = ChatStore.forModel(stored);
        assertFalse(model.has("_duration_ms"));
    }

    @Test
    void oldToolRowsWithoutDurationRemainUnknownAndReadable() {
        JsonObject old = toolMessage("查配方");
        var plan = TranscriptPlan.of(java.util.List.of(old));
        assertNull(((TranscriptPlan.Tool) plan.get(0)).durationMs());
    }

    @Test
    void forModelAlsoStripsTheTierMarker() {
        JsonObject msg = toolMessage("查配方");
        ChatStore store = new ChatStore(new File(System.getProperty("java.io.tmpdir"), "aisys-tier.jsonl"));
        store.add(msg);   // assigns a tier
        JsonObject forModel = ChatStore.forModel(msg);
        for (String key : forModel.keySet()) {
            assertFalse(key.startsWith("_"), "leaked bookkeeping field: " + key);
        }
    }

    @Test
    void aToolMessageWithoutALabelIsStillValid() {
        // Written before labels existed; replay must skip it rather than draw a blank.
        JsonObject plain = toolMessage(null);
        ChatStore.forModel(plain);
        assertNull(plain.get("_label"));
    }

    @Test
    void theResultAlsoNeverReachesTheModel() {
        // _output is transcript material: it exists so a tool row can expand. The model
        // already received this content as the real tool message.
        JsonObject forModel = ChatStore.forModel(toolMessage("查配方：X"));
        assertFalse(forModel.has("_output"), "the transcript copy must be stripped");
        assertTrue(forModel.has("content"), "the real payload stays");
    }
}
