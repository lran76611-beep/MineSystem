package com.minesystem.persona;

import com.minesystem.affinity.Affinity;
import com.minesystem.agent.PromptBuilder;
import com.minesystem.client.ui.PublicPersonaText;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Shipping the authored voice must not replace identity, story progress or mod policy. */
class DemonCompanionshipTest {
    private static JsonObject bundled() throws Exception {
        try (var stream = DemonCompanionshipTest.class.getResourceAsStream(
                "/assets/minesystem/personas/demon/persona.json")) {
            assertNotNull(stream, "the demon descriptor must be packaged");
            return JsonParser.parseString(new String(stream.readAllBytes(), StandardCharsets.UTF_8)).getAsJsonObject();
        }
    }

    @Test void authoredAndBundledDescriptorsValidateWithoutDiagnostics() throws Exception {
        JsonObject jar = bundled();
        assertTrue(PersonaValidator.validate(jar, "bundled demon").diagnostics().isEmpty());
        assertEquals(1, jar.get("schemaVersion").getAsInt());
        assertEquals("demon", jar.get("id").getAsString());
        assertEquals(15, jar.getAsJsonArray("speechScenes").size());
        assertEquals(6, jar.getAsJsonArray("habits").size());
        assertFalse(jar.getAsJsonObject("backstory").get("intro").getAsString().isBlank(),
                "demon ships a player-facing story prologue");
        assertFalse(jar.get("identity").getAsString().contains("玩家"),
                "demon identity uses 用户 consistently");
        assertTrue(jar.getAsJsonArray("requiresMod").isEmpty());
        assertTrue(jar.getAsJsonObject("proactive").getAsJsonArray("affinityGates").isEmpty());
    }

    @Test void freshSeedingLoadsTheCompanionVoiceWithoutUnlockingStory(@TempDir Path root) throws Exception {
        bundled(); // Do not silently skip a missing resource.
        PersonaRegistry.seedMissing(root.toFile());
        Persona persona = PersonaRegistry.readFolder(root.resolve("demon").toFile());
        assertNotNull(persona);
        assertEquals("demon", persona.id);
        assertEquals(15, persona.speechScenes.size());
        assertTrue(persona.relationship.contains("首先") || persona.relationship.contains("不只是帮忙"));
        String prompt = PromptBuilder.build(persona, new Affinity(), null);
        assertTrue(prompt.contains("就想钓鱼"));
        assertTrue(prompt.contains("上班好累"));
        assertTrue(prompt.contains("不把话题拐回游戏"));
        StoryProgress progress = new StoryProgress();
        assertFalse(progress.refresh(persona, new Affinity()));
        assertNull(progress.firstPending(persona));
        for (var scene : persona.speechScenes) {
            String visible = PublicPersonaText.example(scene.line, persona);
            assertFalse(visible.contains("[e:"));
            assertFalse(visible.contains(persona.realName));
            assertFalse(visible.contains(persona.realNameKana));
        }
    }

    @Test void permanentVoiceKeepsPrivateLoreAndModRulesOut() throws Exception {
        JsonObject jar = bundled();
        for (String field : List.of("relationship", "habits", "speechScenes", "speechStyle", "proactive")) {
            String text = jar.get(field).toString();
            for (String secret : List.of("托宾", "矿镇", "剥名", "联系", "契约庭", "审判", "商人", "收账", "许愿",
                    jar.get("realName").getAsString(), jar.get("realNameKana").getAsString()))
                assertFalse(text.contains(secret), field + " leaks " + secret);
            for (String rule : List.of("pack_route", "analysis_token", "track_quest", "make_card", "final=true"))
                assertFalse(text.contains(rule), field + " contains mod policy " + rule);
        }
        String proactive = jar.getAsJsonObject("proactive").get("prompt").getAsString();
        assertTrue(proactive.contains("{observation}"));
        for (String rule : List.of("只依据", "编理由", "照念", "打断", "一两句", "一到两句", "连问"))
            assertFalse(proactive.contains(rule), "shared proactive policy belongs outside the persona: " + rule);
    }
}
