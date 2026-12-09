package com.minesystem.persona;

import com.minesystem.affinity.Affinity;
import com.minesystem.agent.PromptBuilder;
import com.google.gson.Gson;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ObserverOriginTest {
    private static Persona observer(@TempDir Path root) {
        PersonaRegistry.seedMissing(root.toFile());
        Persona persona = PersonaRegistry.readFolder(root.resolve("observer").toFile());
        assertNotNull(persona, "the actual shipped observer must load");
        return persona;
    }

    @Test void libraryLifeIncludesRepeatedPracticalHelpAndHumanLimits(@TempDir Path root) {
        Persona persona = observer(root);
        assertEquals("observer", persona.id);
        assertEquals("观测者", persona.codename);
        assertEquals("埃莉诺·阿什韦尔", persona.realName);
        assertEquals("Elinor Ashwell", persona.realNameKana);
        String daily = persona.backstory.chapters.get(0).text;
        for (String required : new String[]{"中世纪欧洲", "幻想魔法世界", "法师学院", "图书馆做馆员", "抄录", "修复", "编制目录",
                "小型魔法", "给不识字的来访者", "另一份版本", "嫌打断麻烦"}) {
            assertTrue(daily.contains(required), required);
        }
        assertTrue(persona.backstory.chapters.get(1).text.contains("仍可通行的绕行路线"));
        assertTrue(persona.backstory.chapters.get(2).text.contains("没有讲清具体风险"));
        assertTrue(persona.backstory.chapters.get(2).text.contains("害怕被责怪"));
        assertTrue(persona.backstory.chapters.get(2).text.contains("帮忙找到能接手的人"));
        String death = persona.backstory.chapters.get(3).text;
        for (String required : new String[]{"魔法防护失控", "应急手册", "引导来访者撤离", "想活着", "折回侧室",
                "原本打算最后跟出去", "死在那场事故中", "不知道所有人的去向", "主动求死"}) {
            assertTrue(death.contains(required), required);
        }
        String later = persona.backstory.chapters.get(4).text;
        assertTrue(later.contains("不是那场事故的奖赏"));
        assertTrue(later.contains("用户不是过去来访者的替身"));
        assertTrue(later.contains(persona.realName));
        assertTrue(later.contains(persona.realNameKana));
        assertTrue(later.contains("转化机制仍是未知"));
    }

    @Test void originalChapterIdsOrderAndRelationshipGatesRemainStable(@TempDir Path root) {
        Persona persona = observer(root);
        assertEquals(List.of("paper", "unnamed", "notajudge", "fire", "designation"),
                persona.backstory.chapters.stream().map(c -> c.id).toList());
        List<Map<String, Integer>> gates = List.of(Map.of("familiarity", 10), Map.of("familiarity", 30),
                Map.of("trust", 40), Map.of("closeness", 50, "trust", 50),
                Map.of("closeness", 80, "trust", 80, "familiarity", 80));
        for (int i = 0; i < gates.size(); i++) assertEquals(gates.get(i), persona.backstory.chapters.get(i).requires);
        assertEquals(gates.get(4), persona.facets.stream().filter(f -> persona.realNameFacet.equals(f.title)).findFirst().orElseThrow().requires);
    }

    @Test void bundledObserverRecollectionsAreNonemptyAndInstructionFree(@TempDir Path root) {
        Persona persona = observer(root);
        for (String id : List.of("paper", "unnamed", "notajudge", "fire", "designation")) {
            Persona.Chapter chapter = persona.backstory.chapters.stream()
                    .filter(candidate -> id.equals(candidate.id)).findFirst().orElseThrow();
            assertNotNull(chapter.recollection, id);
            assertFalse(chapter.recollection.isBlank(), id);
            assertFalse(chapter.recollection.contains("不要"), id + " contains a don't directive");
            assertFalse(chapter.recollection.contains("禁止"), id + " contains a prohibition");
        }
    }

    @Test void actorNotesCarryLifeWithRedactedNameWhileColdSituationWithholdsDetails(@TempDir Path root) {
        Persona persona = observer(root);
        assertTrue(persona.actorKnowsBackstory, "observer ships with actorKnowsBackstory enabled");
        StoryProgress progress = new StoryProgress();
        Affinity cold = new Affinity();
        assertFalse(progress.refresh(persona, cold));
        assertNull(progress.firstPending(persona));
        for (Affinity standing : List.of(cold, warm())) {
            String stable = PromptBuilder.build(persona, standing, null);
            assertTrue(stable.contains("# 演员笔记"), "observer stable prompt includes actor notes");
            assertTrue(stable.contains("图书馆"), "actor notes include life events");
            assertTrue(stable.contains("想不起来"), "actor frame keeps unrecallable boundary");
            for (String secret : new String[]{"埃莉诺", "阿什韦尔", "Elinor", "Ashwell"}) {
                assertFalse(stable.contains(secret), "true name must remain redacted: " + secret);
            }
        }
        String situation = PromptBuilder.situation(persona, cold, progress, null, null, List.of(), null);
        assertFalse(situation.contains(persona.realName));
        assertFalse(situation.contains("图书馆"));
        assertFalse(persona.knownNames(cold.snapshot()).contains(persona.realName));
        assertFalse(persona.knownNames(cold.snapshot()).contains(persona.realNameKana));
        assertEquals(0, persona.aliases.length, "a secret must not become a public alias");
        progress.refresh(persona, warm());
        String firstDelivery = PromptBuilder.situation(persona, warm(), progress, null, null, List.of(), null);
        assertTrue(firstDelivery.contains("图书馆"));
        assertFalse(firstDelivery.contains("埃莉诺"));
        assertFalse(firstDelivery.contains("魔法防护失控"), "only one pending chapter is offered");
    }

    @Test void existingUnlockedPendingAndPresentedStatesSurviveTheRewrite(@TempDir Path root) {
        Persona persona = observer(root);
        String saved = "{\"unlocked\":{\"observer\":[\"paper\",\"unnamed\",\"notajudge\",\"fire\",\"designation\"]},"
                + "\"pending\":{\"observer\":[\"fire\",\"designation\"]},"
                + "\"presented\":{\"observer\":[\"paper\",\"unnamed\",\"notajudge\"]}}";
        StoryProgress progress = new Gson().fromJson(saved, StoryProgress.class);
        progress.normalize();
        String before = progress.toJson();
        assertFalse(progress.refresh(persona, warm()));
        assertEquals(before, progress.toJson());
        assertEquals("fire", progress.firstPending(persona).id);
        assertTrue(progress.markPresented(persona.id, "fire"));
        assertEquals("designation", progress.firstPending(persona).id);
        assertTrue(progress.markPresented(persona.id, "designation"));
        assertFalse(progress.refresh(persona, new Affinity()));
        assertFalse(progress.refresh(persona, warm()));
        assertNull(progress.firstPending(persona), "already delivered ids must not replay revised prose");
        assertEquals(5, progress.presentedIds(persona.id).size());
    }

    @Test void seededDescriptorIsExactlyThePackagedDescriptor(@TempDir Path root) throws Exception {
        observer(root);
        try (var stream = ObserverOriginTest.class.getResourceAsStream("/assets/minesystem/personas/observer/persona.json")) {
            assertNotNull(stream);
            assertEquals(new String(stream.readAllBytes(), StandardCharsets.UTF_8),
                    Files.readString(root.resolve("observer/persona.json"), StandardCharsets.UTF_8));
        }
    }

    private static Affinity warm() {
        Affinity affinity = new Affinity();
        for (String dimension : Affinity.DIMENSIONS) affinity.set(dimension, 100);
        return affinity;
    }
}
