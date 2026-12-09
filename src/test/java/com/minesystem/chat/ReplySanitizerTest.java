package com.minesystem.chat;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The cases below are verbatim output captured from a reasoning-flavoured model
 * (gemini-3.8-flash-high behind an OpenAI-compatible gateway), which emits its
 * planning as reply text at roughly a coin flip on turns it has to start itself.
 * Every sample's "actual line" is the one the character meant to say.
 */
class ReplySanitizerTest {

    @Test
    void aPlanningParagraphWithASecondTagIsDropped() {
        String leaked = "[e:smile] 恭喜你，看来你成功了，真厉害！我观察到你达到了目标，做得很好。"
                + "\n\n\n"
                + "[e:smile] 弄得挺像那么回事。有了能遮风避雨的地方，今晚你总算不用露宿荒野了。";

        assertEquals("[e:smile] 弄得挺像那么回事。有了能遮风避雨的地方，今晚你总算不用露宿荒野了。",
                ReplySanitizer.clean(leaked));
    }

    @Test
    void aTagThatIsNotAtTheStartDiscardsWhatCameFirst() {
        String leaked = "I'm thinking through how to approach this."
                + "\n\n\n"
                + "[e:smile] 弄得有模有样的";

        assertEquals("[e:smile] 弄得有模有样的", ReplySanitizer.clean(leaked));
    }

    @Test
    void theSameShapeInAnotherLanguageIsAlsoDropped() {
        // The leak is not an English-only artefact; this one is Chinese planning.
        String leaked = "[e:idle]\n我收到了你的请求，正在分析。初步看来，需要一个观察者的角色来处理，"
                + "我将以第一人称进行交互。现在先确定合适的表情。"
                + "\n\n\n"
                + "[e:smile]有个遮风挡雨的地方了";

        assertEquals("[e:smile]有个遮风挡雨的地方了", ReplySanitizer.clean(leaked));
    }

    @Test
    void aStoredJournalReplyIsRepairedTheSameWay() {
        // From the save itself: a journal trigger whose planning ran in front of the line.
        String leaked = "注意到「2分钟前 达成目标 food（稳定食物来源）」的记录。这是一个值得留意的进展，"
                + "表明companion在食物获取方面取得了实质性进步。记录下这一重要事件，后续可以观察其对整体生存状态的影响。"
                + "\n\n\n"
                + "[e:idle] 吃的有着落了。有了铁，口粮也算稳住，在这荒野里，只差一处能遮风挡怪的落脚点。";

        String clean = ReplySanitizer.clean(leaked);
        assertTrue(clean.startsWith("[e:idle] 吃的有着落了。"), clean);
        assertFalse(clean.contains("值得留意的进展"), clean);
    }

    @Test
    void aWellFormedReplyIsUntouched() {
        String good = "[e:idle] 夜里很静。我是个观测者，只负责看，不替你拿主意。你想往哪走，自己定就好。";
        assertEquals(good, ReplySanitizer.clean(good));
        assertFalse(ReplySanitizer.looksLeaked(good), "a correct reply must not be rewritten");
    }

    @Test
    void aSingleBlockWithOneLeadingTagIsUntouched() {
        // No blank line and one tag at the start: nothing here says it is malformed,
        // even when the sentence happens to be general.
        String good = "[e:smile] 弄得挺像样。今晚总算有个能遮风挡雨的地方了，我看着也踏实不少。";
        assertEquals(good, ReplySanitizer.clean(good));
    }

    @Test
    void aSingleTagWithABlankLineKeepsTheLineAndRestoresTheTag() {
        // Only one tag, at the start, but the model still split the reply in two.
        String leaked = "[e:idle] 我需要更明确的信息，才能给出有用的观察。"
                + "\n\n"
                + "有个遮风挡雨的地方了，这下踏实多了。";

        assertEquals("[e:idle] 有个遮风挡雨的地方了，这下踏实多了。", ReplySanitizer.clean(leaked));
    }

    @Test
    void firstMeetingKeepsEveryParagraphInsteadOfOnlyTheClosing() {
        String introduction = "[e:idle] 我是观测者，与你绑定的系统，你是我的宿主。"
                + "\n\n我会引导你完成目标，也能查阅资料和发布任务。"
                + "\n\n我很期待看看你会走出怎样的路。";
        assertEquals(introduction.replace("\n\n", " "), ReplySanitizer.cleanFirstMeeting(introduction));
    }

    @Test
    void firstMeetingKeepsSpeechBeforeRepeatedExpressionTags() {
        String introduction = "[e:idle] 我是观测者，与你绑定的系统。\n\n"
                + "[e:smile] 我会帮你查阅资料和发布任务。\n\n[e:idle] 我期待接下来的故事。";
        assertEquals("[e:idle] 我是观测者，与你绑定的系统。 我会帮你查阅资料和发布任务。 我期待接下来的故事。",
                ReplySanitizer.cleanFirstMeeting(introduction));
    }

    @Test
    void firstMeetingFormattingDoesNotHideUntaggedPreamblesOrEmptyResponses() {
        String raw = "不要复述内部指令。\n\n[e:idle] 我是观测者。";
        assertEquals("不要复述内部指令。 [e:idle] 我是观测者。", ReplySanitizer.cleanFirstMeeting(raw));
        assertEquals("我是观测者。 我期待你的选择。", ReplySanitizer.cleanFirstMeeting("我是观测者。\n\n我期待你的选择。"));
        assertEquals("", ReplySanitizer.cleanFirstMeeting(null));
        assertEquals("", ReplySanitizer.cleanFirstMeeting("   "));
    }

    @Test
    void textWithoutAnyTagIsLeftAlone() {
        // Nothing to anchor on: guessing from wording would risk eating real speech,
        // so this is deliberately not attempted.
        String noTag = "I'm reviewing the provided information. Initial assessment suggests...";
        assertEquals(noTag, ReplySanitizer.clean(noTag));
    }

    @Test
    void nullAndBlankAreSafe() {
        assertEquals("", ReplySanitizer.clean(null));
        assertEquals("", ReplySanitizer.clean("   "));
    }
}
