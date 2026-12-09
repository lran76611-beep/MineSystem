package com.minesystem.agent;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A final line ends the turn before any further tool call, so the model is told to do its task work
 * first; otherwise a task update or tracking she meant to do after that line never happens.
 */
class SpeakFinalRuleTest {
    @Test
    void theToolAndThePromptSayThatAFinalLineClosesTheTurn() {
        String description = SpeakTool.description(5);
        assertTrue(description.contains("之后不能再调用任何工具"), description);
        assertTrue(description.contains("追踪任务") && description.contains("同一批调用"), description);
        String final_ = SpeakTool.declaration((java.util.Map<String, String>) null, 5)
                .getAsJsonObject("function").getAsJsonObject("parameters").getAsJsonObject("properties")
                .getAsJsonObject("final").get("description").getAsString();
        assertTrue(final_.contains("不能再调用工具"), final_);
        String section = SpeakTool.promptSection(5);
        assertTrue(section.contains("光说出来不算做了") && section.contains("先办事"), section);
    }
}
