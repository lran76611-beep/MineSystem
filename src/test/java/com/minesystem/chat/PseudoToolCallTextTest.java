package com.minesystem.chat;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class PseudoToolCallTextTest {

    @Test
    void unwrapsScreenshotPseudoSpeakExactCase() {
        String raw = "[调用工具 speak({\"expression\":\"idle\",\"final\":true,\"text\":\"熔炉做好了。背包里还有不少木头，能拿来烧刚才打到的肉。\"})]";
        assertEquals("熔炉做好了。背包里还有不少木头，能拿来烧刚才打到的肉。",
                PseudoToolCallText.unwrapPlainText(raw));
        assertEquals("[e:idle] 熔炉做好了。背包里还有不少木头，能拿来烧刚才打到的肉。",
                PseudoToolCallText.unwrapWithExpression(raw));
    }

    @Test
    void handlesEscapedQuotesNewlinesAndNestedDelimitersInsideText() {
        String raw = "[调用工具 speak({\n"
                + "  \"expression\": \"smile\",\n"
                + "  \"final\": true,\n"
                + "  \"text\": \"她说：\\\"用 (木头) 做 {熔炉} [好了]\\\"\\n我们去烧肉吧！\"\n"
                + "})]";
        assertEquals("她说：\"用 (木头) 做 {熔炉} [好了]\"\n我们去烧肉吧！",
                PseudoToolCallText.unwrapPlainText(raw));
        assertEquals("[e:smile] 她说：\"用 (木头) 做 {熔炉} [好了]\"\n我们去烧肉吧！",
                PseudoToolCallText.unwrapWithExpression(raw));
    }

    @Test
    void unwrapsMultipleSpeakBlocksAndStripsNonSpeakFragments() {
        String raw = "[调用工具 player_status({})]\n"
                + "[调用工具 speak({\"expression\":\"idle\",\"final\":false,\"text\":\"先看看背包。\"})]\n"
                + "[调用工具 speak({\"expression\":\"happy\",\"final\":true,\"text\":\"木头够用，马上烧肉。\"})]";
        assertEquals("先看看背包。\n木头够用，马上烧肉。",
                PseudoToolCallText.unwrapPlainText(raw));
        assertEquals("[e:idle] 先看看背包。\n木头够用，马上烧肉。",
                PseudoToolCallText.unwrapWithExpression(raw));
        // Ensure ReplySanitizer keeps both lines when unwrapped with a single leading tag!
        assertEquals("[e:idle] 先看看背包。\n木头够用，马上烧肉。",
                ReplySanitizer.clean(PseudoToolCallText.unwrapWithExpression(raw)));
    }

    @Test
    void stripsSoloNonSpeakPseudoToolCallToEmpty() {
        assertEquals("", PseudoToolCallText.unwrapPlainText("[调用工具 player_status({})]"));
        assertEquals("", PseudoToolCallText.unwrapWithExpression("[调用工具 create_quest({\"title\":\"x\"})]"));
    }

    @Test
    void malformedOrUnclosedPseudoCallNeverCrashes() {
        String unclosed = "[调用工具 speak({\"text\":\"hello\"";
        assertEquals(unclosed, PseudoToolCallText.unwrapPlainText(unclosed));
        String brokenJson = "[调用工具 speak({not-json})]";
        assertEquals(brokenJson, PseudoToolCallText.unwrapPlainText(brokenJson));
    }

    @Test
    void stripsExactLeakedDsmlParameterTagFromScreenshotAndChatHistory() {
        String raw = "接下来要铁和铜。要下洞就挑个口记得住的，我去看缺口那边。</｜｜DSML｜｜ parameter>";
        assertTrue(PseudoToolCallText.containsPseudoToolCall(raw));
        assertTrue(PseudoToolCallText.containsToolMarkup(raw));
        assertEquals("接下来要铁和铜。要下洞就挑个口记得住的，我去看缺口那边。",
                PseudoToolCallText.unwrapWithExpression(raw));
        assertEquals("接下来要铁和铜。要下洞就挑个口记得住的，我去看缺口那边。",
                PseudoToolCallText.stripStrayToolMarkup(raw));

        // Stored assistant history containing leaked DSML is neutralized when projected for the model.
        com.google.gson.JsonObject stored = new com.google.gson.JsonObject();
        stored.addProperty("role", "assistant");
        stored.addProperty("content", raw);
        com.google.gson.JsonObject forModel = ChatStore.forModel(stored);
        assertEquals("接下来要铁和铜。要下洞就挑个口记得住的，我去看缺口那边。",
                forModel.get("content").getAsString());

        // SpeakTool.read also strips stray DSML markup if a gateway passes it inside speak.text.
        com.google.gson.JsonObject speakArgs = new com.google.gson.JsonObject();
        speakArgs.addProperty("expression", "idle");
        speakArgs.addProperty("text", raw);
        var line = com.minesystem.agent.SpeakTool.read(speakArgs, null);
        assertNotNull(line);
        assertEquals("接下来要铁和铜。要下洞就挑个口记得住的，我去看缺口那边。", line.text());
    }

    @Test
    void unwrapsDeepSeekDsmlSpeakAndStripsNonSpeakBlocks() {
        String dsmlSpeak = "<｜DSML｜function_calls>\n"
                + "<｜DSML｜invoke name=\"speak\">\n"
                + "<｜DSML｜parameter name=\"expression\" string=\"true\">idle</｜DSML｜parameter>\n"
                + "<｜DSML｜parameter name=\"text\" string=\"true\">先勾掉「连锁挖矿」。\n\n天黑了，洞口记一下。</｜｜DSML｜｜ parameter>\n"
                + "<｜DSML｜parameter name=\"final\" string=\"false\">true</｜DSML｜parameter>\n"
                + "</｜DSML｜invoke>\n"
                + "</｜DSML｜function_calls>";
        String unwrapped = PseudoToolCallText.unwrapWithExpression(dsmlSpeak);
        assertEquals("[e:idle] 先勾掉「连锁挖矿」。\n天黑了，洞口记一下。", unwrapped);
        // Multi-paragraph unwrapped speak must survive ReplySanitizer intact.
        assertEquals(unwrapped, ReplySanitizer.clean(unwrapped));

        String dsmlToolOnly = "<｜DSML｜function_calls>\n"
                + "<｜DSML｜invoke name=\"find_recipes\">\n"
                + "<｜DSML｜parameter name=\"output\" string=\"true\">minecraft:furnace</｜DSML｜parameter>\n"
                + "</｜DSML｜invoke>\n"
                + "</｜DSML｜function_calls>";
        assertEquals("", PseudoToolCallText.unwrapWithExpression(dsmlToolOnly));

        // Truncated trailing DSML tag, orphaned trailing parameter block, and DeepSeek v2/v3 special tool tokens.
        assertEquals("先挖圆石。", PseudoToolCallText.unwrapPlainText("先挖圆石。<｜DSML｜parameter name=\"final"));
        assertEquals("先挖圆石。", PseudoToolCallText.unwrapPlainText("先挖圆石。<｜tool▁call▁end｜>"));
        String orphanTail = "先挖圆石。</｜｜DSML｜｜ parameter>"
                + "<｜DSML｜parameter name=\"expression\" string=\"true\">smug</｜DSML｜parameter>"
                + "<｜DSML｜parameter name=\"final\" string=\"false\">true</｜DSML｜parameter>"
                + "</｜DSML｜invoke></｜DSML｜function_calls>";
        assertEquals("[e:smug] 先挖圆石。", PseudoToolCallText.unwrapWithExpression(orphanTail));
        assertEquals("先挖圆石。", PseudoToolCallText.unwrapPlainText(orphanTail));
        var speakOrphan = new com.google.gson.JsonObject();
        speakOrphan.addProperty("expression", "idle");
        speakOrphan.addProperty("text", orphanTail);
        var orphanLine = com.minesystem.agent.SpeakTool.read(speakOrphan, null);
        assertNotNull(orphanLine);
        assertEquals("先挖圆石。", orphanLine.text());
    }

    @Test
    void unwrapsXmlFunctionCallsAndJsonToolCallBlocks() {
        String xmlSpeak = "<function_calls><invoke name=\"speak\">"
                + "<parameter name=\"expression\">smile</parameter>"
                + "<parameter name=\"text\">配方核对好了。</parameter>"
                + "</invoke></function_calls>";
        assertEquals("[e:smile] 配方核对好了。", PseudoToolCallText.unwrapWithExpression(xmlSpeak));

        String qwenSpeak = "<tool_call>{\"name\":\"speak\",\"arguments\":{\"expression\":\"serious\",\"text\":\"洞里黑，带火把。\"}}</tool_call>";
        assertEquals("[e:serious] 洞里黑，带火把。", PseudoToolCallText.unwrapWithExpression(qwenSpeak));

        String qwenOther = "<tool_call>{\"name\":\"player_status\",\"arguments\":{}}</tool_call>";
        assertEquals("", PseudoToolCallText.unwrapWithExpression(qwenOther));
    }
}
