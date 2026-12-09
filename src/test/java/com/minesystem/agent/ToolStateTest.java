package com.minesystem.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.minesystem.chat.ChatStore;
import com.minesystem.llm.LlmClient;
import java.io.File;
import java.nio.file.Files;
import org.junit.jupiter.api.Test;

/**
 * Tool activity is published as live state on the loop rather than pushed through a
 * callback. That is what lets a reply addressed from the ordinary chat box show what it
 * is doing: there is no chat page open in that case, so a callback had nobody to reach.
 *
 * <p>These pin the accessors every surface polls, including the resting state, which is
 * what makes "no lookup in flight" distinguishable from "lookup finished".
 */
class ToolStateTest {

    private static AgentLoop loop() throws Exception {
        File log = Files.createTempFile("aisys-tool-state", ".jsonl").toFile();
        log.deleteOnExit();
        return new AgentLoop(new ChatStore(log), new ToolRegistry(), new LlmClient());
    }

    @Test
    void restingStateNamesNoToolAndIsNotRunning() throws Exception {
        AgentLoop loop = loop();
        assertNull(loop.currentToolLabel(), "nothing has run yet");
        assertFalse(loop.toolRunning());
    }

    @Test
    void accessorsAreReadableOffTheClientThread() throws Exception {
        // The surfaces that poll these run on the render thread while the loop runs on
        // its own; both must be safe to read from anywhere without synchronisation.
        AgentLoop loop = loop();
        Thread reader = new Thread(() -> {
            for (int i = 0; i < 10_000; i++) {
                loop.currentToolLabel();
                loop.toolRunning();
            }
        });
        reader.start();
        reader.join(5_000);
        assertFalse(reader.isAlive());
    }
}
