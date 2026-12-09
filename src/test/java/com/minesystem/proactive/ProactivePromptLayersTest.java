package com.minesystem.proactive;

import com.minesystem.config.PromptSettings;
import com.minesystem.persona.Persona;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Mod rules for unprompted lines live in prompts.json; a persona only says how she speaks. */
class ProactivePromptLayersTest {
    private static Persona persona(String wording) {
        Persona persona = new Persona();
        persona.proactive.enabled = true;
        persona.proactive.prompt = wording;
        return persona;
    }

    @Test void ordinaryLinesPutTheSharedRulesBeforeThePersonaWording(@TempDir Path root) {
        PromptSettings settings = PromptSettings.load(root.toFile());
        String instruction = ProactiveController.instructionFor(persona("（你注意到{observation}。用你的口吻。）"), "下雨了", "journalEvent");
        assertTrue(instruction.startsWith(settings.proactive), instruction);
        assertTrue(instruction.contains("依据已提供的事实"), instruction);
        assertTrue(instruction.endsWith("（你注意到下雨了。用你的口吻。）"), instruction);
    }

    @Test void deathAddsItsEditableRuleAfterTheSharedRulesAndWording(@TempDir Path root) {
        PromptSettings settings = PromptSettings.load(root.toFile());
        String instruction = ProactiveController.instructionFor(persona("（你注意到{observation}。）"), "玩家死亡", "playerDeath");
        assertTrue(instruction.startsWith(settings.proactive), "deaths keep the shared grounding rules: " + instruction);
        assertTrue(instruction.indexOf("（你注意到玩家死亡。）") < instruction.indexOf(settings.proactivePlayerDeath), instruction);
        assertTrue(instruction.endsWith(settings.proactivePlayerDeath), instruction);
        settings.proactivePlayerDeath = "自定义死亡规则";
        assertTrue(ProactiveController.instructionFor(persona("（{observation}）"), "玩家死亡", "playerDeath").endsWith("自定义死亡规则"));
        PromptSettings.load(root.resolve("restore").toFile());
    }

    @Test void goalInvitationComesFromPromptsJsonAndAppendsNoObservation(@TempDir Path root) {
        PromptSettings settings = PromptSettings.load(root.toFile());
        assertEquals(settings.proactiveGoalInvitation,
                ProactiveController.instructionFor(persona("人格措辞不进入邀请"), "", "goalInvitation"));
        settings.proactiveGoalInvitation = "自定义邀请";
        assertEquals("自定义邀请", ProactiveController.instructionFor(null, "无关", "goalInvitation"));
        settings.proactiveGoalInvitation = "邀请：{observation}";
        assertEquals("邀请：这里是观察", ProactiveController.instructionFor(null, "这里是观察", "goalInvitation"));
    }

    @Test void anUneditedOldDefaultIsUpgradedAndAnEditedOneIsKept(@TempDir Path root) throws Exception {
        Path file = root.resolve("minesystem/prompts.json");
        Files.createDirectories(file.getParent());
        String old = "这是你主动开口，不是回答用户提问。只围绕给出的观察说话，保持一到两句，"
                + "不要连问，不要把观察记录原样念出来，不要把沉默或主动开口解释成系统提示。";
        Files.writeString(file, "{\"proactive\":\"" + old + "\"}", StandardCharsets.UTF_8);
        PromptSettings upgraded = PromptSettings.load(root.toFile());
        assertEquals(new PromptSettings().proactive, upgraded.proactive);
        assertTrue(Files.readString(file, StandardCharsets.UTF_8).contains("说不出具体意思就不要打断用户"), "the upgrade is saved");
        assertFalse(upgraded.proactiveGoalInvitation.isBlank(), "fields an old file lacks get the defaults");

        Files.writeString(file, "{\"proactive\":\"我自己写的规则\"}", StandardCharsets.UTF_8);
        assertEquals("我自己写的规则", PromptSettings.load(root.toFile()).proactive);
        PromptSettings.load(root.resolve("restore").toFile());
    }

    @Test void everyTrimmedFieldUpgradesFromItsOldDefault(@TempDir Path root) throws Exception {
        Path file = root.resolve("minesystem/prompts.json");
        Files.createDirectories(file.getParent());
        String oldStory = "请用你自己的口吻把这段刚刚想起的记忆说给用户听，像一次真实谈话。"
                + "不要逐字朗读，不要列标题，不要解释这是系统安排的章节，也不要声称记得尚未提供的部分。"
                + "说完后自然回到当前对话和任务。";
        String oldVariety = "（这条是给你的提醒，不是用户说的话，不要回应它）你最近几次回复的开头是：{openings}。"
                + "这次换一种开法，句子长短跟着用户这句话走。";
        com.google.gson.JsonObject json = new com.google.gson.JsonObject();
        json.addProperty("storyDelivery", oldStory);
        json.addProperty("replyVariety", oldVariety);
        json.addProperty("firstMeeting", "玩家自己写的初见");
        Files.writeString(file, json.toString(), StandardCharsets.UTF_8);
        PromptSettings read = PromptSettings.load(root.toFile());
        PromptSettings fresh = new PromptSettings();
        assertEquals(fresh.storyDelivery, read.storyDelivery);
        assertEquals(fresh.replyVariety, read.replyVariety);
        assertEquals("玩家自己写的初见", read.firstMeeting);
        PromptSettings.load(root.resolve("restore").toFile());
    }

    @Test void theSharedPromptsCarryNoMetaBans() {
        PromptSettings fresh = new PromptSettings();
        String all = String.join("\n", fresh.systemOrigin, fresh.conversationIntent, fresh.replyVariety,
                fresh.toolGuidance, fresh.storyDelivery, fresh.firstMeeting, fresh.firstMeetingSituation,
                fresh.proactive, fresh.proactiveGoalInvitation);
        for (String ban : new String[] {"不要复述", "提示词", "照念", "原样念", "逐字朗读", "系统提示", "不交付", "不要回应它"})
            assertFalse(all.contains(ban), "'" + ban + "' should not be needed: " + all);
        assertTrue(fresh.toolGuidance.contains("查不到就说没查到"), "the honesty rule stays");
        assertTrue(fresh.firstMeeting.contains("初见不主动介绍生前经历"), "said once, in the first meeting");
        assertFalse(fresh.systemOrigin.contains("初见"), "and not repeated in the shared lore");
    }

    @Test void theBundledPersonaCarriesNoModRules() throws Exception {
        Path file = Path.of("src/main/resources/assets/minesystem/personas/observer/persona.json");
        String prompt = JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8)).getAsJsonObject()
                .getAsJsonObject("proactive").get("prompt").getAsString();
        assertTrue(prompt.contains("{observation}"), prompt);
        for (String rule : new String[] {"只依据", "编理由", "照念", "打断", "一两句", "一到两句", "连问"})
            assertFalse(prompt.contains(rule), "rule '" + rule + "' belongs in prompts.json: " + prompt);
    }
}
