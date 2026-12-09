package com.minesystem.agent;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/**
 * "Reply with the conclusion only" after a card is a mod rule, not a persona choice. Personas and
 * the tool-guidance setting are written or edited by players, so the rule is appended by
 * PromptBuilder from a code constant, unconditionally, next to the knowledge rules.
 */
class CardReplyRuleTest {
    @Test
    void theRuleIsAppendedUnconditionallyAfterTheKnowledgeRules() throws Exception {
        String source = Files.readString(Path.of("src/main/java/com/minesystem/agent/PromptBuilder.java"));
        int knowledge = source.indexOf(".append(PackAnalysisPolicy.KNOWLEDGE_RULES)");
        int rule = source.indexOf("sb.append(ToolReceiptRules.CARD_REPLY)");
        assertTrue(knowledge > 0 && rule > knowledge, "the card rule must follow the knowledge rules");
        String between = source.substring(knowledge, rule);
        assertFalse(between.contains("if (") || between.contains("{"),
                "nothing a player can edit may switch the rule off: " + between);
        assertEquals(rule, source.lastIndexOf("ToolReceiptRules.CARD_REPLY") - "sb.append(".length(), "appended once");
    }

    @Test
    void theRuleNamesTheReceiptsItAppliesToInBothLanguages() {
        for (String phrase : new String[]{"已展示卡片", "已创建卡片", "Card shown", "Card created"}) {
            assertTrue(ToolReceiptRules.CARD_REPLY.contains(phrase), phrase);
        }
    }
}
