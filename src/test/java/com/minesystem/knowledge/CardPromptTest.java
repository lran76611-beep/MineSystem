package com.minesystem.knowledge;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.minesystem.agent.PromptBuilder;
import com.minesystem.affinity.Affinity;
import com.minesystem.affinity.AffinityLog;
import com.minesystem.goals.GoalProgress;
import com.minesystem.persona.Persona;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * What the model is told a card should contain, per kind of subject.
 *
 * <p>The rule "only write what was retrieved" is necessary but not sufficient: told only
 * that, a model still has to guess what a card about a mob should even cover, and the
 * visible failure was cards that said nothing useful. So the prompt names the fields that
 * matter for each subject type, and the tool repeats the short form at the moment the
 * model is about to write one.
 */
class CardPromptTest {

    private static String prompt() {
        Persona persona = new Persona();
        persona.id = "t";
        persona.name = "测试";
        persona.identity = "测试人格。";
        Affinity affinity = new Affinity();
        return PromptBuilder.build(persona, affinity, null);
    }

    @Test
    void thePromptSaysWhenToMakeACardAndThatItMustNotBeInvented() {
        // What a tool description cannot supply: when to reach for a card at all, and the
        // honesty rule that outranks looking helpful.
        String p = prompt();
        assertTrue(p.contains("make_card"), "the authoring tool must be named");
        assertTrue(p.contains("不要编") || p.contains("一个字都不要编"),
                "fabrication must be forbidden: " + p);
        assertTrue(p.contains("查不到"), "a lookup that found nothing must be sayable: " + p);
    }

    @Test
    void thePromptNoLongerRepeatsTheFieldTable() {
        // The per-subject field list lives in the make_card description, which is sent with
        // every request as part of the schema. Repeating it here was ~40% of the prompt and
        // pushed the persona and its tone out of the way; this pins the move, so the table is
        // not quietly copied back.
        String p = prompt();
        assertFalse(p.contains("obtain=获取方式"),
                "the key table belongs to the tool description, not here: " + p);
        assertTrue(p.contains("看工具自己的说明") || p.contains("工具"),
                "and the prompt should point at the tool descriptions: " + p);
    }

    @Test
    void theFieldRequirementsStayWithTheTool() {
        // The other half of the same move: the tool description must still carry the table and
        // the gap marker, since that is now the only place the model reads them.
        String d = new Cards.Make().description();
        assertTrue(d.contains(Cards.UNKNOWN), "the gap marker must survive here: " + d);
        assertTrue(d.contains("不要省略字段"), "fields must still be required: " + d);
    }

    @Test
    void theToolDescriptionAlsoNamesTheFields() {
        // Stated again where it binds — the call itself, not just the system prompt.
        String d = new Cards.Make().description();
        // The tool spec carries the same field table, since that is where the model reads it.
        assertTrue(d.contains("mob") && d.contains("combat=打法"), d);
        assertTrue(d.contains("item") && d.contains("obtain=获取方式"), d);
        assertTrue(d.contains(Cards.UNKNOWN), "it must say what to write for a gap: " + d);
        assertTrue(d.contains("原始输出"), "the anti-dump rule must survive: " + d);
    }
    @Test
    void theToolAsksForOneFactPerLine() {
        // The card draws one line per fact, and a model told only "one fact, not a paragraph" wrote
        // an eight-fact paragraph anyway - because one paragraph is exactly what one field looks
        // like. The instruction has to name the layout, or the layout never happens.
        String d = new Cards.Make().description();
        assertTrue(d.contains("分行写"), d);
        assertTrue(d.contains("冒号"), d);
        assertTrue(d.contains("每条事实显示一行"), d);
    }

    @Test
    void theToolSaysWhatACardIsForAndWhenToWriteOne() {
        String d = new Cards.Make().description();
        assertTrue(d.startsWith("知识卡是用户的资料库"), d);
        assertTrue(d.contains("换存档也还在") && d.contains("不会"), "why a card outlasts a reply: " + d);
        assertTrue(d.contains("该写卡的时候") && d.contains("不写卡"), d);
        assertTrue(d.contains("规划时查清了一个目标的完成方法"), d);
        assertFalse(d.contains("Keep it small"), "the old brake on cards is gone: " + d);
        assertFalse(d.contains("玩家"), "model-facing text says 用户");
    }

    @Test
    void theSourcingRuleIsAttachedToSearchResults() {
        // A search can only offer candidates, so the requirement travels with the result.
        String note = Cards.curateNote(12);
        assertTrue(note.contains("12"), note);
        assertTrue(note.contains("support"), note);
        assertTrue(note.contains("make_card"), note);
        assertTrue(note.contains(Cards.UNKNOWN), note);
    }
}
