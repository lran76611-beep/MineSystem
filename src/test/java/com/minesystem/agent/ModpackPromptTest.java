package com.minesystem.agent;

import com.minesystem.persona.Persona;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ModpackPromptTest {
    @Test void everyPersonaGetsLiveRecipeAuthorityAndPackWorkflow() {
        Persona persona = new Persona(); persona.name = "offline";
        String prompt = PromptBuilder.build(persona, null, null);
        assertTrue(prompt.contains("魔改整合包"));
        assertTrue(prompt.contains("find_recipes"));
        assertTrue(prompt.contains("只作线索"));
        assertTrue(prompt.contains("查不到不等于不存在"));
        // The route workflow is pack_route's own description now, sent with the tool on every request
        // but no longer a quarter of the system prompt she reads before speaking.
        assertFalse(prompt.contains("pack_route"), "the route procedure left the system prompt");
        String route = new com.minesystem.goals.PackRouteTool().description();
        assertTrue(route.contains("已有未完成目标即使暂时锁定也不覆盖"));
        assertTrue(route.contains("pause"));
    }
}
