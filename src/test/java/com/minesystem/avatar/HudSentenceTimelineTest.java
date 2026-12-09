package com.minesystem.avatar;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class HudSentenceTimelineTest {
    @Test
    void streamedSentenceBoundaryAndTerminalFlushDoNotDuplicateText() {
        HudSentenceTimeline timeline = new HudSentenceTimeline();
        timeline.begin(7L, false);
        timeline.append("你好。", 0L, 8, 0L);
        assertEquals(0, timeline.queuedCount(), "a trailing terminator waits for its closing quote");
        timeline.append("」这是一个更长的后续句子。", 1L, 8, 0L);
        timeline.end(2L, 8, 0L);
        String expected = "你好。」这是一个更长的后续句子。";
        assertEquals(expected, timeline.current().text());
        assertEquals(0, timeline.queuedCount());
        timeline.end(3L, 8, 0L);
        assertEquals(expected, timeline.current().text(), "a duplicate terminal callback is inert");
    }

    @Test
    void newReplyQueuesBehindUnfinishedLinesInsteadOfSkippingThem() {
        HudSentenceTimeline timeline = new HudSentenceTimeline();
        timeline.begin(1L, false);
        timeline.append("第一句话比较长一些。第二句话也比较长。第三句话同样不短。", 0L, 8, 0L);
        timeline.end(0L, 8, 0L);
        assertEquals("第一句话比较长一些。", timeline.current().text());
        timeline.begin(2L, false);
        timeline.append("新的一句话来了呢。", 10L, 8, 0L);
        timeline.end(10L, 8, 0L);
        assertEquals("第一句话比较长一些。", timeline.current().text(), "the line on screen is not cut off");
        java.util.List<String> order = new java.util.ArrayList<>();
        order.add(timeline.current().text());
        long now = 10L;
        for (int i = 0; i < 10 && timeline.queuedCount() > 0; i++) {
            now += 60_000L;
            timeline.tick(now, 8, 0L);
            order.add(timeline.current().text());
        }
        assertEquals(java.util.List.of("第一句话比较长一些。", "第二句话也比较长。", "第三句话同样不短。",
                "新的一句话来了呢。"), order);
    }

    @Test
    void splittingLongTextNeverCutsASurrogatePairOrLosesCharacters() {
        HudSentenceTimeline timeline = new HudSentenceTimeline();
        String text = "🙂".repeat(121);
        timeline.begin(8L, false);
        timeline.append(text, 0L, 8, 0L);
        timeline.end(0L, 8, 0L);
        StringBuilder rebuilt = new StringBuilder(timeline.current().text());
        assertTrue(timeline.current().text().codePointCount(0, timeline.current().text().length()) <= 60);
        while (timeline.next(0L, 8, 0L)) {
            String part = timeline.current().text();
            assertTrue(part.codePointCount(0, part.length()) <= 60);
            rebuilt.append(part);
        }
        assertEquals(text, rebuilt.toString());
        assertEquals(text.codePointCount(0, text.length()), rebuilt.codePointCount(0, rebuilt.length()));
    }

    @Test
    void pauseStopsTimedAdvancementButManualNextStillWorks() {
        HudSentenceTimeline timeline = new HudSentenceTimeline();
        timeline.begin(9L, false);
        timeline.append("第一句包含足够多字符。", 0L, 8, 0L);
        timeline.append("第二句也包含足够多字符。", 1L, 8, 0L);
        timeline.end(2L, 8, 0L);
        assertEquals("第一句包含足够多字符。", timeline.current().text());
        assertTrue(timeline.togglePause(100L));
        assertFalse(timeline.tick(100_000L, 8, 0L));
        assertTrue(timeline.next(100_000L, 8, 0L));
        assertEquals("第二句也包含足够多字符。", timeline.current().text());
        assertFalse(timeline.tick(1_000_000L, 8, 0L));
    }

    @Test
    void timedAlertPreemptsAndResumesTheInterruptedSentence() {
        HudSentenceTimeline timeline = new HudSentenceTimeline();
        timeline.begin(10L, false);
        timeline.append("普通回复的第一句足够长。", 0L, 8, 0L);
        timeline.append("普通回复的第二句也足够长。", 1L, 8, 0L);
        timeline.end(2L, 8, 0L);
        HudSentenceTimeline.Line interrupted = timeline.current();
        timeline.alert("危险提醒！", 500L, 8, 0L);
        assertTrue(timeline.current().alert());
        assertEquals("危险提醒！", timeline.current().text());
        timeline.tick(100_000L, 8, 0L);
        assertEquals(interrupted, timeline.current(), "the preempted line resumes with its original identity");
        assertFalse(timeline.current().alert());
    }

    @Test
    void heldOrdinaryLinesWaitWhileAlertsRemainEligible() {
        HudSentenceTimeline timeline = new HudSentenceTimeline();
        timeline.begin(11L, false);
        timeline.append("普通回复第一句内容够长。", 0L, 8, 0L);
        timeline.append("普通回复第二句内容够长。", 1L, 8, 0L);
        timeline.end(2L, 8, 0L);
        timeline.hold(true, 10L);
        assertNull(timeline.current());
        assertFalse(timeline.tick(10_000L, 8, 0L));
        timeline.alert("小心！", 10_000L, 8, 0L);
        assertTrue(timeline.current().alert());
        timeline.tick(100_000L, 8, 0L);
        assertNull(timeline.current(), "ordinary lines stay held after the alert");
        timeline.hold(false, 100_001L);
        assertNotNull(timeline.current());
        assertFalse(timeline.current().alert());
    }

    @Test
    void ttsProgressWaitsForActualSentenceCallbacksAndFallsBackToTimedTextOnFailure() {
        HudSentenceTimeline timeline = new HudSentenceTimeline();
        timeline.begin(12L, true);
        timeline.append("第一句已生成但还没有音频。", 0L, 8, 0L);
        timeline.append("第二句等待它自己的音频。", 1L, 8, 0L);
        timeline.end(2L, 8, 0L);
        assertNull(timeline.current());
        assertFalse(timeline.tick(1_000_000L, 8, 0L), "TTS mode has no timer-driven progression");

        timeline.speechSentence("第一句已生成但还没有音频。");
        assertEquals("第一句已生成但还没有音频。", timeline.current().text());
        timeline.speechSentenceEnd("第一句已生成但还没有音频。", 100L, 8, 0L);
        assertFalse(timeline.tick(100_000L, 8, 0L), "a completion callback is not replaced by a timer");
        timeline.speechSentence("第二句等待它自己的音频。");
        assertEquals("第二句等待它自己的音频。", timeline.current().text());
        timeline.speechSentenceEnd("第二句等待它自己的音频。", 200L, 8, 0L);
        timeline.speechEnd(true);
        assertFalse(timeline.tick(201L, 8, 0L));
        timeline.tick(1_000_000L, 8, 0L);
        assertNull(timeline.current());

        timeline.begin(13L, true);
        timeline.append("服务失败时这条回复仍然可以读。", 0L, 8, 0L);
        timeline.end(0L, 8, 0L);
        assertTrue(timeline.speechFailure(0L, 8, 0L));
        assertEquals("服务失败时这条回复仍然可以读。", timeline.current().text());
    }

    @Test
    void alertPreservesRemainingTimedDwellWhenTheInterruptedLineWasPaused() {
        HudSentenceTimeline timeline = new HudSentenceTimeline();
        timeline.begin(15L, false);
        timeline.append("暂停时应该保留剩余停留时间。", 0L, 4, 0L);
        timeline.append("后面还有一条普通回复。", 1L, 4, 0L);
        timeline.end(2L, 4, 0L);
        HudSentenceTimeline.Line interrupted = timeline.current();
        assertTrue(timeline.togglePause(100L));
        timeline.alert("小心！", 200L, 4, 0L);
        assertTrue(timeline.current().alert());
        assertTrue(timeline.next(200L, 4, 0L));
        assertEquals(interrupted, timeline.current());
        assertFalse(timeline.togglePause(300L));
        assertFalse(timeline.tick(301L, 4, 0L), "the paused sentence must not expire on alert return");
        assertEquals(interrupted, timeline.current());
    }

    @Test
    void sentenceQueueStaysBoundedWithoutDroppingTheFullReply() {
        String phrase = "第十句内容足够长。";
        String text = phrase.repeat(300);
        HudSentenceTimeline timeline = new HudSentenceTimeline();
        timeline.begin(16L, false);
        timeline.append(text, 0L, 8, 0L);
        timeline.end(1L, 8, 0L);
        assertTrue(timeline.queuedCount() <= 256);

        StringBuilder rebuilt = new StringBuilder();
        while (timeline.current() != null) {
            rebuilt.append(timeline.current().text());
            if (!timeline.next(2L, 8, 0L)) break;
        }
        assertEquals(text, rebuilt.toString());
    }

    @Test
    void teardownClearsQueuedAndCurrentLines() {
        HudSentenceTimeline timeline = new HudSentenceTimeline();
        timeline.begin(14L, false);
        timeline.append("即将显示的回复有足够长度。", 0L, 8, 0L);
        timeline.end(0L, 8, 0L);
        assertNotNull(timeline.current());
        timeline.clear();
        assertNull(timeline.current());
        assertEquals(0, timeline.queuedCount());
        assertFalse(timeline.tick(1_000_000L, 8, 0L));
    }
    @Test
    void ttsAlertInterruptsAndResumesTheActualSpeechOwnedLine() {
        HudSentenceTimeline timeline = new HudSentenceTimeline();
        timeline.begin(18L, true);
        String ordinary = "朗读中的普通回复会在提醒后继续。";
        timeline.append(ordinary, 0L, 8, 0L);
        timeline.end(0L, 8, 0L);
        timeline.speechSentence(ordinary);

        timeline.alert("小心！", 100L, 8, 0L);
        assertTrue(timeline.current().alert());
        assertTrue(timeline.alerting());
        assertTrue(timeline.tick(100_000L, 8, 0L));
        assertEquals(ordinary, timeline.current().text());
        assertTrue(timeline.speechDriven());
        assertFalse(timeline.alerting(), "expired alerts release the external voice hold");
    }

    @Test
    void alertDuringTtsGapWaitsForTheNextActualPlaybackCallback() {
        HudSentenceTimeline timed = new HudSentenceTimeline();
        timed.begin(19L, true);
        String first = "第一句文字尚未到达播放回调。";
        timed.append(first + "第二句也尚未到达播放回调。", 0L, 8, 0L);
        timed.end(0L, 8, 0L);
        timed.alert("提醒！", 10L, 8, 0L);
        assertTrue(timed.current().alert());
        timed.tick(100_000L, 8, 0L);
        assertNull(timed.current(), "alert timeout must not promote queued TTS text");
        assertTrue(timed.queuedCount() > 0, "TTS text remains owned by playback callbacks");
        timed.speechSentence(first);
        assertEquals(first, timed.current().text());

        HudSentenceTimeline manual = new HudSentenceTimeline();
        manual.begin(20L, true);
        manual.append(first, 0L, 8, 0L);
        manual.end(0L, 8, 0L);
        manual.alert("提醒！", 10L, 8, 0L);
        assertTrue(manual.next(20L, 8, 0L), "manual next dismisses the alert");
        assertNull(manual.current(), "manual alert dismissal also waits for actual TTS playback");
    }

    @Test
    void aReplyCountsAsPresentedOnlyAfterItsLastLineHasLeft() {
        HudSentenceTimeline timeline = new HudSentenceTimeline();
        timeline.begin(21L, false);
        timeline.append("第一句话说完了。第二句也很短。", 0L, 8, 100L);
        assertFalse(timeline.presentedAll(21L), "still streaming");
        timeline.end(0L, 8, 100L);
        assertFalse(timeline.presentedAll(21L), "the first line is on screen");
        long now = 0L;
        while (timeline.current() != null && now < 60_000L) {
            now += 50L;
            timeline.tick(now, 8, 100L);
        }
        assertTrue(timeline.presentedAll(21L), "every line was shown and left");
        assertFalse(timeline.presentedAll(22L), "another reply id never qualifies");

        timeline.begin(23L, false);
        timeline.append("战斗中先停一下。", 0L, 8, 100L);
        timeline.end(0L, 8, 100L);
        timeline.hold(true, 10L);
        assertFalse(timeline.presentedAll(23L), "a held line is queued, not presented");
        timeline.clear();
        assertFalse(timeline.presentedAll(23L), "a cleared timeline was not presented");
    }

    @Test
    void speechOwnedRepliesWaitForTheirSpeechEnd() {
        HudSentenceTimeline timeline = new HudSentenceTimeline();
        timeline.begin(31L, true);
        timeline.append("朗读中的一句。", 0L, 8, 100L);
        timeline.end(0L, 8, 100L);
        assertFalse(timeline.presentedAll(31L), "speech still owns the reply");
        timeline.speechEnd(true);
        assertTrue(timeline.presentedAll(31L));
    }

    @Test
    void theProgressBarDrainsOverDwellFreezesWhilePausedAndRefillsForTheNextLine() {
        HudSentenceTimeline timeline = new HudSentenceTimeline();
        assertEquals(0.0, timeline.remainingFraction(0L), "nothing showing");
        timeline.begin(9L, false);
        timeline.append("一二三四五六七八九十一二三四五六七八九。", 0L, 8, 1600L);
        timeline.append("第二句也有足够的内容可以显示出来。", 0L, 8, 1600L);
        timeline.end(0L, 8, 1600L);
        assertEquals(1.0, timeline.remainingFraction(0L), 1e-9, "a new line starts full");
        double half = timeline.remainingFraction(1550L);
        assertEquals(0.5, half, 0.01, "half the dwell gone, half the bar left");
        timeline.togglePause(1550L);
        assertEquals(half, timeline.remainingFraction(5000L), 0.01, "paused: the bar holds still");
        timeline.togglePause(5000L);
        assertTrue(timeline.remainingFraction(5775L) < half, "resumed: it drains again");
        timeline.tick(7000L, 8, 1600L);
        assertEquals("第二句也有足够的内容可以显示出来。", timeline.current().text());
        assertEquals(1.0, timeline.remainingFraction(7000L), 1e-9, "the next line starts full again");
    }

    @Test
    void speechOwnedLinesKeepAFullProgressBar() {
        HudSentenceTimeline timeline = new HudSentenceTimeline();
        timeline.begin(10L, true);
        timeline.speechSentence("正在朗读的这一句。");
        assertEquals(1.0, timeline.remainingFraction(99_999L), 1e-9,
                "the audio's length is not known here");
    }

    @Test
    void heldAlertsContinueTheirTimedProgress() {
        HudSentenceTimeline timeline = new HudSentenceTimeline();
        timeline.begin(11L, false);
        timeline.append("普通回复等待提醒结束。", 0L, 8, 0L);
        timeline.end(0L, 8, 0L);
        timeline.hold(true, 10L);
        timeline.alert("危险提醒正在显示！", 100L, 8, 0L);
        double full = timeline.remainingFraction(100L);
        assertTrue(timeline.remainingFraction(500L) < full,
                "the held ordinary reply must not freeze an active alert");
    }


    @Test
    void timedAlertsDrainWhileSpeechOwnsTheOrdinaryReply() {
        HudSentenceTimeline timeline = new HudSentenceTimeline();
        timeline.begin(12L, true);
        String ordinary = "朗读中的普通回复仍由语音推进。";
        timeline.append(ordinary, 0L, 8, 0L);
        timeline.end(0L, 8, 0L);
        timeline.speechSentence(ordinary);
        assertEquals(1.0, timeline.remainingFraction(500L), 1e-9,
                "ordinary TTS progress remains owned by the audio");

        timeline.alert("朗读期间的限时提醒！", 100L, 8, 0L);
        double full = timeline.remainingFraction(100L);
        assertTrue(timeline.remainingFraction(500L) < full,
                "the alert timer remains visible even while TTS owns the interrupted reply");
    }

    @Test
    void aRebuiltReplyResumesAtTheLineOnScreenInsteadOfReplayingIt() {
        String text = "第一句话已经说完了。第二句话正在屏幕上。第三句话还在后面。";
        HudSentenceTimeline timeline = new HudSentenceTimeline();
        timeline.begin(5L, false);
        timeline.append(text, 0L, 8, 0L);
        timeline.end(0L, 8, 0L);
        assertTrue(timeline.next(100L, 8, 0L));
        HudSentenceTimeline.Line onScreen = timeline.current();
        assertEquals("第二句话正在屏幕上。", onScreen.text());
        HudSentenceTimeline.Position was = timeline.position();

        // The final text differs from the stream (say, by its tag), so the reply is rebuilt from it.
        timeline.begin(5L, false);
        timeline.append(text, 500L, 8, 0L);
        assertEquals("第一句话已经说完了。", timeline.current().text(), "a rebuild starts over by itself");
        assertTrue(timeline.resumeAt(was));
        assertEquals(onScreen, timeline.current(), "same line, same number: the subtitle does not type it again");
        timeline.end(150L, 8, 0L);
        assertEquals(onScreen, timeline.current(), "its dwell carries on from where it was");
        assertEquals(1, timeline.queuedCount(), "the line already shown does not come back, the next one waits");
        assertTrue(timeline.next(200L, 8, 0L));
        assertEquals("第三句话还在后面。", timeline.current().text());
        assertEquals(onScreen.index() + 1, timeline.current().index());

        HudSentenceTimeline other = new HudSentenceTimeline();
        other.begin(6L, false);
        other.append("完全不同的一句话。", 0L, 8, 0L);
        assertFalse(other.resumeAt(was), "a line that is not in the rebuilt reply leaves it as it is");
        assertNull(new HudSentenceTimeline().position());
    }

    @Test
    void aLongSentenceBecomesEvenPagesOfAtMostThirtyCharactersSplitAfterPunctuation() {
        String sentence = "等你点完，主线就进到「从此开始你的CTNH之旅」，那才是真动手：做工作台、燧石和木质工具，然后下矿凑铁和铜。";
        java.util.List<String> pages = HudSentenceTimeline.splitLong(sentence);
        assertEquals(java.util.List.of("等你点完，主线就进到「从此开始你的CTNH之旅」，", "那才是真动手：做工作台、燧石和木质工具，然后下矿凑铁和铜。"), pages);
        String run = "字".repeat(70);
        java.util.List<String> even = HudSentenceTimeline.splitLong(run);
        assertEquals(3, even.size());
        for (String page : even) {
            int length = page.codePointCount(0, page.length());
            assertTrue(length <= HudSentenceTimeline.MAX_SENTENCE_CODEPOINTS && length >= 20, "even pages: " + even);
        }
        assertEquals(java.util.List.of("短句不切。"), HudSentenceTimeline.splitLong("短句不切。"));
    }

    @Test
    void replacingSecondReplyPreservesEarlierReplyStillPlayingInFifoQueue() {
        HudSentenceTimeline timeline = new HudSentenceTimeline();
        timeline.begin(1L, false);
        timeline.append("观测者，这是我的代号。聊天的时候打 @ 就能叫我。", 0L, 8, 1600L);
        timeline.end(0L, 8, 1600L);
        assertEquals(1L, timeline.current().replyId());
        assertEquals("观测者，这是我的代号。", timeline.current().text());
        assertEquals(1, timeline.queuedCount());

        // Second reply starts while first reply is still playing; FIFO carries first reply.
        timeline.begin(2L, false);
        timeline.append("后台正在整理整条发展路线。\n\n路线出来我会告诉你。", 500L, 8, 1600L);
        assertEquals(1L, timeline.current().replyId(), "second reply must not interrupt first reply on begin");

        // Second reply finishes with normalized/cleaned text and replaces only replyId=2.
        timeline.replaceReply(2L, false);
        timeline.append("后台正在整理整条发展路线。 路线出来我会告诉你。", 1000L, 8, 1600L);
        timeline.end(1000L, 8, 1600L);
        assertEquals(1L, timeline.current().replyId(), "replacing reply 2 must not interrupt reply 1 on screen");
        assertEquals("观测者，这是我的代号。", timeline.current().text());

        assertTrue(timeline.next(1100L, 8, 1600L));
        assertEquals(1L, timeline.current().replyId());
        assertEquals("聊天的时候打 @ 就能叫我。", timeline.current().text());

        assertTrue(timeline.next(1200L, 8, 1600L));
        assertEquals(2L, timeline.current().replyId());
        assertEquals("后台正在整理整条发展路线。", timeline.current().text());

        assertTrue(timeline.next(1300L, 8, 1600L));
        assertEquals(2L, timeline.current().replyId());
        assertEquals("路线出来我会告诉你。", timeline.current().text());

        // Also verify newline-collapsed final text matches streamed text without rebuilding.
        assertEquals("", HudAvatar.authoritativeVisibleTail(
                "第一段。\n\n第二段。", "第一段。 第二段。"));
    }

    @Test
    void screenCoverPausesTimedSubtitlesAndResumesWhereLeftOff() {
        HudSentenceTimeline timeline = new HudSentenceTimeline();
        timeline.begin(101L, false);
        timeline.append("第一句正在播放。第二句随后跟上。", 0L, 8, 1600L);
        timeline.end(0L, 8, 1600L);
        assertEquals("第一句正在播放。", timeline.current().text());

        // Player opens crafting table / FTB Quests at t=500ms; dwell freezes.
        assertFalse(timeline.setScreenPaused(true, 500L));
        assertTrue(timeline.screenPaused());
        double frozen = timeline.remainingFraction(500L);

        // Even 30 seconds later in the menu, the subtitle has NOT expired or advanced.
        assertFalse(timeline.tick(30_500L, 8, 1600L));
        assertEquals("第一句正在播放。", timeline.current().text());
        assertEquals(frozen, timeline.remainingFraction(30_500L), 1e-6);

        // Player closes the menu at t=30_500ms; subtitle resumes right where it paused.
        assertFalse(timeline.setScreenPaused(false, 30_500L));
        assertFalse(timeline.screenPaused());
        assertEquals("第一句正在播放。", timeline.current().text());

        // Advance through the remaining dwell of line 1 -> moves to line 2 -> finishes cleanly.
        assertTrue(timeline.tick(35_000L, 8, 1600L));
        assertEquals("第二句随后跟上。", timeline.current().text());
        timeline.tick(45_000L, 8, 1600L);
        assertNull(timeline.current());
        assertTrue(timeline.presentedAll(101L));
    }

    @Test
    void longAfkOrExcessiveBacklogBehindScreenDropsStaleSubtitles() {
        // Case 1: Too many replies pile up while player is in a screen -> dropped instead of replayed.
        HudSentenceTimeline backlog = new HudSentenceTimeline();
        backlog.setScreenPaused(true, 0L);
        for (long id = 1; id <= 3; id++) {
            backlog.begin(id, false);
            backlog.append("第" + id + "条长回复的第一句。第" + id + "条长回复的第二句。", id * 1000L, 8, 1600L);
            backlog.end(id * 1000L, 8, 1600L);
        }
        assertTrue(backlog.setScreenPaused(false, 10_000L), "3+ piled replies must drop on resume");
        assertNull(backlog.current());
        assertEquals(0, backlog.queuedCount());

        // Case 2: Player stayed AFK in a screen past MAX_SCREEN_PAUSE_MS -> dropped on resume.
        HudSentenceTimeline afk = new HudSentenceTimeline();
        afk.begin(201L, false);
        afk.append("你还在吗？天都黑了。", 0L, 8, 1600L);
        afk.end(0L, 8, 1600L);
        assertFalse(afk.setScreenPaused(true, 100L));
        assertTrue(afk.setScreenPaused(false, 100L + HudSentenceTimeline.MAX_SCREEN_PAUSE_MS + 1L),
                "stale subtitle after long AFK must not replay");
        assertNull(afk.current());
        assertEquals(0, afk.queuedCount());
    }

    @Test
    void protectedFirstMeetingReplySurvivesScreenPauseBacklogAndLongAfk() throws Exception {
        HudSentenceTimeline timeline = new HudSentenceTimeline();
        timeline.protectReply(1L);
        timeline.begin(1L, false);
        StringBuilder intro = new StringBuilder();
        for (int i = 1; i <= 14; i++) {
            intro.append("初见自我介绍第").append(i).append("句必须说完。");
        }
        timeline.append(intro.toString(), 0L, 8, 1600L);
        timeline.end(0L, 8, 1600L);
        assertEquals(1L, timeline.current().replyId());
        assertTrue(timeline.hasProtectedContent());

        // Player opens inventory while first-meeting intro is playing, and background announcements pile up.
        assertFalse(timeline.setScreenPaused(true, 100L));
        for (long id = 2; id <= 4; id++) {
            timeline.begin(id, false);
            timeline.append("后台普通消息" + id + "第一句。后台普通消息" + id + "第二句。", id * 1000L, 8, 1600L);
            timeline.end(id * 1000L, 8, 1600L);
        }

        // Unpause even past MAX_SCREEN_PAUSE_MS: unprotected backlog is dropped, protected intro stays intact.
        long resumeAt = 100L + HudSentenceTimeline.MAX_SCREEN_PAUSE_MS + 10_000L;
        assertTrue(timeline.setScreenPaused(false, resumeAt),
                "stale unprotected backlog should still be dropped on resume");
        assertNotNull(timeline.current(), "protected first-meeting reply must survive screen pause");
        assertEquals(1L, timeline.current().replyId());

        // Cancelling an unrelated reply does not affect the protected intro.
        timeline.cancelReply(99L);
        assertEquals(1L, timeline.current().replyId());

        // Walk through all remaining lines: all 14 intro lines play in order, zero unprotected lines leak through.
        java.util.List<String> played = new java.util.ArrayList<>();
        long now = resumeAt;
        while (timeline.current() != null && played.size() < 30) {
            assertEquals(1L, timeline.current().replyId(), "only the protected intro should remain");
            played.add(timeline.current().text());
            now += 60_000L;
            timeline.tick(now, 8, 1600L);
        }
        assertEquals(14, played.size(), "all 14 first-meeting sentences must finish playing");
        assertTrue(timeline.presentedAll(1L));
        assertFalse(timeline.hasProtectedContent(), "completed protected reply prunes cleanly");

        // Verify ProactiveController wires firstMeeting greeting as mustFinish.
        String proactive = java.nio.file.Files.readString(
                java.nio.file.Path.of("src/main/java/com/minesystem/proactive/ProactiveController.java"));
        assertTrue(proactive.contains("voice.gateReply(listener, greeting)"),
                "ProactiveController must protect firstMeeting greetings with mustFinish=true");
    }
}
