package com.minesystem.agent;

import com.minesystem.config.PromptSettings;
import com.minesystem.persona.Persona;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The 2026-11 restructure: the mod's shared texts frame her as a companion before a helper, and the
 * system prompt keeps procedure out so the persona is most of what she reads.
 */
class PromptSlimmingTest {
    private static final String OLD_ROLE = "你明确知道自己正在扮演一个 Minecraft 世界中的“系统”陪伴者。"
            + "你不是在回答抽象问题的通用助手，也不是站在角色之外的旁白；你要始终以当前人格的身份说话。"
            + "你肩负帮助用户完成其目标线中所有目标的任务，但用户保留选择方向的权利。";

    @Test void theSharedTextsPutCompanionshipBeforeHelping() {
        PromptSettings fresh = new PromptSettings();
        assertFalse(fresh.systemRole.contains("肩负"), fresh.systemRole);
        assertTrue(fresh.systemRole.contains("相处"), fresh.systemRole);
        assertFalse(fresh.goalRules.contains("你的任务是帮助用户"), fresh.goalRules);
        assertTrue(fresh.conversationIntent.contains("你的看法"), fresh.conversationIntent);
    }

    @Test void theModsOwnPartStaysSmall() {
        Persona persona = new Persona();
        persona.name = "offline";
        String prompt = PromptBuilder.build(persona, null, null);
        System.out.println("empty-persona system prompt UTF-16 length=" + prompt.length());
        // An empty persona leaves only the mod's own sections; they used to be about 2,500 characters.
        assertTrue(prompt.length() < 1700, "mod-owned prompt grew to " + prompt.length() + ": " + prompt);
        assertFalse(prompt.contains("analysis_token"), "route procedure belongs to pack_route");
    }

    @Test void anUneditedOldDefaultIsUpgradedAndAnEditedOneKept(@TempDir Path temp) throws Exception {
        Path file = temp.resolve("minesystem/prompts.json");
        Files.createDirectories(file.getParent());
        JsonObject json = new JsonObject();
        json.addProperty("systemRole", OLD_ROLE);
        json.addProperty("replyLength", "玩家自己写的长度");
        Files.writeString(file, json.toString());
        Field active = PromptSettings.class.getDeclaredField("active");
        active.setAccessible(true);
        Object previous = active.get(null);
        try {
            PromptSettings settings = PromptSettings.load(temp.toFile());
            assertEquals(new PromptSettings().systemRole, settings.systemRole);
            assertEquals("玩家自己写的长度", settings.replyLength);
        } finally {
            active.set(null, previous);
        }
    }

    @Test void allSlimmedFieldsMigrateOnlyExactDefaultsAndPersistTheResult(@TempDir Path temp) throws Exception {
        Field active = PromptSettings.class.getDeclaredField("active");
        active.setAccessible(true);
        Object previous = active.get(null);
        Path file = Files.createDirectories(temp.resolve("minesystem")).resolve("prompts.json");
        PromptSettings defaults = new PromptSettings();
        try {
            for (String field : new String[]{"systemRole", "systemOrigin", "memoryBoundary",
                    "conversationIntent", "goalRules", "replyLength", "toolGuidance"}) {
                Field current = PromptSettings.class.getField(field);
                Field retired = PromptSettings.class.getDeclaredField("RETIRED_"
                        + field.replaceAll("([a-z])([A-Z])", "$1_$2").toUpperCase(java.util.Locale.ROOT));
                retired.setAccessible(true);
                for (String old : (String[]) retired.get(null)) {
                    for (String value : new String[]{old, old + " ", "", "玩家自定义", null}) {
                        JsonObject json = new JsonObject();
                        json.addProperty(field, value);
                        Files.writeString(file, json.toString());
                        String expected = value == null || value.equals(old) ? (String) current.get(defaults) : value;
                        assertEquals(expected, current.get(PromptSettings.load(temp.toFile())), field);
                        assertEquals(expected, com.google.gson.JsonParser.parseString(Files.readString(file))
                                .getAsJsonObject().get(field).getAsString(), "persisted " + field);
                        assertEquals(expected, current.get(PromptSettings.load(temp.toFile())), "reload " + field);
                    }
                }
                Files.writeString(file, "{}");
                assertEquals(current.get(defaults), current.get(PromptSettings.load(temp.toFile())), "missing " + field);
            }
        } finally {
            active.set(null, previous);
        }
    }
}
