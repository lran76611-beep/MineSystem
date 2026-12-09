package com.minesystem.persona;

import com.minesystem.affinity.Affinity;
import com.minesystem.agent.PromptBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ActorNotesPromptTest {

    private static Persona demonLike(boolean actor) {
        Persona p = new Persona();
        p.id = "demon";
        p.name = "恶魔";
        p.codename = "恶魔";
        p.realName = "薇丝佩菈";
        p.realNameKana = "Vespera";
        p.realNameFacet = "真名";
        p.identity = "你是「恶魔」。";
        p.actorKnowsBackstory = actor;
        p.habits = new String[]{"被认真道谢时会慌。"};
        Persona.Chapter trade = new Persona.Chapter();
        trade.id = "trade"; trade.title = "好买卖"; trade.text = "你生前以契约为生，收走的是联系。";
        trade.requires = new LinkedHashMap<>(Map.of("familiarity", 15));
        Persona.Chapter free = new Persona.Chapter();
        free.id = "free"; free.title = "免单"; free.text = "你愿意把名字交给用户：薇丝佩菈，Vespera。";
        free.requires = new LinkedHashMap<>(Map.of("closeness", 80));
        p.backstory.chapters = List.of(trade, free);
        Persona.Facet name = new Persona.Facet();
        name.title = "真名"; name.line = "你愿意交出名字。"; name.requires = new LinkedHashMap<>(Map.of("closeness", 80));
        p.facets = List.of(name);
        Map<String, String> expressions = new LinkedHashMap<>();
        expressions.put("idle", "idle");
        expressions.put("smug", "smug");
        p.expressions = expressions;
        p.expressionHints = new LinkedHashMap<>(Map.of("idle", "平常", "smug", "得意"));
        p.speechStyle = "说话爱拿腔调。";
        Persona.SpeechScene scene = new Persona.SpeechScene();
        scene.context = "玩家认真道谢";
        scene.line = "[e:smug] 欸？就、就这样谢我？";
        p.speechScenes = List.of(scene);
        return p;
    }

    private static Affinity warm() {
        Affinity a = new Affinity();
        for (String d : Affinity.DIMENSIONS) a.set(d, 100);
        return a;
    }

    @Test void actorNotesCarryEveryChapterFromTheFirstMeeting() {
        String cold = PromptBuilder.build(demonLike(true), new Affinity(), null);
        assertTrue(cold.contains("# 演员笔记"), cold);
        assertTrue(cold.contains("收走的是联系"), "a gated chapter is known to the actor: " + cold);
        assertTrue(cold.contains("【免单】"), cold);
        assertTrue(cold.contains("想不起来"), "the frame must say the character cannot recall it");
    }

    @Test void theTrueNameIsRedactedFromTheNotesAtEveryStanding() {
        for (Affinity standing : List.of(new Affinity(), warm())) {
            String prompt = PromptBuilder.build(demonLike(true), standing, null);
            assertFalse(prompt.contains("薇丝佩菈"), prompt);
            assertFalse(prompt.contains("Vespera"), prompt);
            assertTrue(prompt.contains("（真名）"), prompt);
        }
    }

    @Test void thePartsOfAMultiPartNameAreRedactedToo() {
        Persona p = demonLike(true);
        p.realName = "埃莉诺·阿什韦尔";
        p.realNameKana = "Elinor Ashwell";
        p.backstory.chapters.get(1).text = "你交出名字：埃莉诺·阿什韦尔，Elinor Ashwell。用户可以称你为埃莉诺。";
        String prompt = PromptBuilder.build(p, warm(), null);
        for (String form : new String[]{"埃莉诺", "阿什韦尔", "Elinor", "Ashwell"}) {
            assertFalse(prompt.contains(form), form + " leaked: " + prompt);
        }
    }

    @Test void theNotesDoNotMoveWithTheRelationshipSoTheyKeepTheCache() {
        String cold = PromptBuilder.build(demonLike(true), new Affinity(), null);
        String warm = PromptBuilder.build(demonLike(true), warm(), null);
        String coldNotes = cold.substring(cold.indexOf("# 演员笔记"), cold.indexOf("# 留下来的习惯"));
        String warmNotes = warm.substring(warm.indexOf("# 演员笔记"), warm.indexOf("# 留下来的习惯"));
        assertEquals(coldNotes, warmNotes);
    }

    @Test void withoutTheFlagChaptersStayOutOfTheStablePrompt() {
        String prompt = PromptBuilder.build(demonLike(false), warm(), null);
        assertFalse(prompt.contains("# 演员笔记"), prompt);
        assertFalse(prompt.contains("收走的是联系"), prompt);
        assertTrue(prompt.contains("# 留下来的习惯"), "habits do not depend on the flag");
        assertTrue(prompt.contains("被认真道谢时会慌"), prompt);
    }

    @Test void scenesShowTheirOccasionAndTheVoiceComesAfterTheRules() {
        String prompt = PromptBuilder.build(demonLike(true), new Affinity(), null);
        assertTrue(prompt.contains("（玩家认真道谢｜表情：smug）欸？就、就这样谢我？"), prompt);
        assertFalse(prompt.contains("[e:smug]"), "voice examples must not teach inline expression tags");
        assertTrue(prompt.contains("不是这些句式"), prompt);
        int voice = prompt.indexOf("# 你说话的方式");
        assertTrue(voice > prompt.indexOf("# 工具与知识卡"), "voice must come after the tool rules");
        assertTrue(voice > prompt.indexOf("# 对话意图与回应"), "and after the intent rules");
        assertTrue(voice < prompt.indexOf("# 说话长度"), "length stays the last word");
    }

    @Test void theExpressionExampleCarriesNoSentenceToImitate() {
        String prompt = PromptBuilder.build(demonLike(true), new Affinity(), null);
        assertTrue(prompt.contains("speak 的 expression"), prompt);
        assertTrue(prompt.contains("idle（平常）"), prompt);
        assertFalse(prompt.contains("[e:idle]"), "expression selection belongs to speak arguments");
        assertFalse(prompt.contains("这一带你还没走过"), "no other persona's voice in the format example");
    }

    @Test void theStandingHeaderDoesNotClaimALongAcquaintance() {
        String prompt = PromptBuilder.build(demonLike(true), new Affinity(), null);
        assertFalse(prompt.contains("长期相处形成的印象"), prompt);
        assertTrue(prompt.contains("此刻对用户的印象"), prompt);
    }

    @Test void validatorChecksTheNewFields() {
        JsonObject raw = JsonParser.parseString("""
                {"schemaVersion":1,"id":"x","expressions":{"idle":"idle"},
                 "actorKnowsBackstory":"yes","habits":[""],
                 "speechScenes":[{"context":"c","line":"[e:angry] 哼"},{"context":3,"line":""},"bare"]}
                """).getAsJsonObject();
        var result = PersonaValidator.validate(raw, "test");
        String all = result.diagnostics().toString();
        assertFalse(result.isValid(), all);
        assertTrue(all.contains("actorKnowsBackstory must be boolean"), all);
        assertTrue(all.contains("habits[0]"), all);
        assertTrue(all.contains("speechScenes[0].line references unknown expression 'angry'"), all);
        assertTrue(all.contains("speechScenes[1].context must be a string"), all);
        assertTrue(all.contains("speechScenes[1].line must be a non-blank string"), all);
        assertTrue(all.contains("speechScenes[2] must be an object"), all);
    }

    @Test void validatorWarnsWhenTheActorHasNothingToKnow() {
        JsonObject raw = JsonParser.parseString("{\"schemaVersion\":1,\"id\":\"x\",\"actorKnowsBackstory\":true}")
                .getAsJsonObject();
        var result = PersonaValidator.validate(raw, "test");
        assertTrue(result.isValid());
        assertTrue(result.diagnostics().toString().contains("no chapters to know"));
    }

    @Test void aLegacyPersonaStillValidatesAndNormalizes() {
        Persona legacy = new com.google.gson.Gson().fromJson("{\"id\":\"old\",\"speechScenes\":null,\"habits\":null}", Persona.class);
        PersonaValidator.normalize(legacy);
        assertNotNull(legacy.speechScenes);
        assertNotNull(legacy.habits);
        assertFalse(legacy.actorKnowsBackstory);
        assertDoesNotThrow(() -> PromptBuilder.build(legacy, new Affinity(), null));
    }
}
