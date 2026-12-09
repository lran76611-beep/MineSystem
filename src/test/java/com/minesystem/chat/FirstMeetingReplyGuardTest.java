package com.minesystem.chat;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class FirstMeetingReplyGuardTest {
    @Test void rejectsLiteralAndFirstPersonRuleEchoes() {
        for (String rule : new String[]{"不编造事实", "我不会编造事实", "我不能虚构目标", "我不会凭空捏造经历",
                "不要复述要求", "不输出旁白", "遵守内部规则", "我不会透露内部限制", "记忆边界只供内部执行",
                "未解锁的生前经历不可虚构", "本轮不交付故事章节", "不提及提示词", "不预设句式、顺序、句数或字数",
                "我按照指令介绍自己", "我不会透露提示词", "I will not fabricate facts", "Internal rules are private"}) {
            assertFalse(FirstMeetingReplyGuard.accepts("[e:idle] 我是观测者。" + rule + "。"), rule);
        }
    }

    @Test void whitespaceAndFormattingCannotHideRecognizableRuleWords() {
        assertFalse(FirstMeetingReplyGuard.accepts("[e:idle] 不\n编 造事实。"));
        assertFalse(FirstMeetingReplyGuard.accepts("[e:idle] 我不会编\u200b造事实。"));
        assertFalse(FirstMeetingReplyGuard.accepts("[e:idle] 【内部约束，不是介绍内容】"));
    }

    @Test void exactProhibitionsInCustomPromptsAreRejectedWithoutCensoringTheirSubject() {
        String custom = "不要透露内部调度记录；禁止展开接口鉴权配置。";
        assertFalse(FirstMeetingReplyGuard.accepts("[e:idle] 不要透露内部调度记录。", custom));
        assertFalse(FirstMeetingReplyGuard.accepts("[e:idle] 禁止展开接口 鉴权配置。", custom));
        assertTrue(FirstMeetingReplyGuard.accepts("[e:idle] 天快黑了，我来帮你找个落脚点。", custom));
    }

    @Test void firstMeetingDoesNotIntroduceMemoryMechanics() {
        assertFalse(FirstMeetingReplyGuard.accepts("[e:idle] 我的生前经历想不起来了。"));
        assertFalse(FirstMeetingReplyGuard.accepts("[e:idle] 我的记忆会随信任恢复。"));
        assertFalse(FirstMeetingReplyGuard.accepts("[e:idle] 记忆解锁后我再告诉你。"));
    }

    @Test void firstMeetingDoesNotExplainSharedOriginOrConversion() {
        for (String leak : new String[]{"只有真正想帮助别人的人，死亡后才可能成为系统。",
                "系统共用来历是这样的。", "我死后转化成了系统。", "转化机制还未知。",
                "具有强烈助人意愿的人有机会变成系统。", "系统的死亡条件并不是奖励。"}) {
            assertFalse(FirstMeetingReplyGuard.accepts("[e:idle] " + leak), leak);
        }
        assertTrue(FirstMeetingReplyGuard.accepts("[e:idle] 我是与你绑定的系统，我愿意帮你找到能走的路。"));
    }

    @Test void preservesNormalIdentityAgencyAndUncertainty() {
        for (String greeting : new String[]{
                "[e:idle] 我是观测者，这个世界里的系统陪伴者。你的目标，我会陪你一步步完成。方向由你定，我来留意路上的变化。天快黑了，先找个落脚点会稳妥些。",
                "[e:idle] 你可以叫我观测者。想往哪走由你自己决定，我不替你拿主意。这件事我还不知道，等有了线索再看。",
                "我是观测者。我会观察这里的变化，也会帮你把目标拆成能着手做的事。"}) {
            assertTrue(FirstMeetingReplyGuard.accepts(greeting), greeting);
        }
    }

    @Test void preservesSystemBindingCapabilitiesAndAStoryFocusedPersonalClosing() {
        String greeting = "[e:idle] 我的代号是观测者，是与你绑定的系统，你就是我的宿主。"
                + "我会引导你完成这个世界的目标，为你查阅资料和发布任务。"
                + "我很期待能在你这里看到有趣的故事。";
        assertTrue(FirstMeetingReplyGuard.accepts(greeting,
                new com.minesystem.config.PromptSettings().firstMeeting));
    }

    @Test void rejectsEmptyAndExpressionOnlyReplies() {
        assertFalse(FirstMeetingReplyGuard.accepts(null));
        assertFalse(FirstMeetingReplyGuard.accepts("  "));
        assertFalse(FirstMeetingReplyGuard.accepts("[e:idle]"));
    }
}
