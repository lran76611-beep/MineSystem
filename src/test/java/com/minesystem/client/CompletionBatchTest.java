package com.minesystem.client;

import com.minesystem.chat.PanelLink;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class CompletionBatchTest {
    @BeforeEach @AfterEach void clear() { CompletionBatch.reset(); }

    @Test void fixedWindowIncludesAllKindsAndDoesNotSlide() {
        CompletionBatch.addQuest("same", "任务一", 0);
        CompletionBatch.addQuest("same", "重复", 100);
        CompletionBatch.addGoal("same", "目标一", 4900);
        CompletionBatch.addReward("same/r", "钻石", 4999);
        assertEquals("", CompletionBatch.drain(4999));
        assertEquals("已完成：未记录 · 「任务一」\n已完成：未记录 · 「目标一」\n奖励已到账：钻石", CompletionBatch.drain(5000));
        assertEquals("", CompletionBatch.drain(10000));
    }

    @Test void nextBatchStartsFreshAndResetDropsOldWorld() {
        CompletionBatch.addGoal("g", "旧世界", 100);
        CompletionBatch.reset();
        assertEquals("", CompletionBatch.drain(10000));
        CompletionBatch.addQuest("q", "新任务", 11000);
        assertEquals("", CompletionBatch.drain(15999));
        assertEquals("已完成：未记录 · 「新任务」", CompletionBatch.drain(16000));
    }

    @Test void invalidIdsDoNotOpenWindowAndBlankTitlesHideId() {
        CompletionBatch.addQuest("", "ignored", 0);
        assertEquals("", CompletionBatch.drain(5000));
        CompletionBatch.addGoal("g", "", 6000);
        assertEquals("", CompletionBatch.drain(10000));
        assertEquals("已完成：未记录 · 「未命名项目」", CompletionBatch.drain(11000));
    }

    @Test void detailTextIsOmittedAndAuthoritativePlayerChapterAndTitleRemain() {
        CompletionBatch.addGoal("gather", "收集材料", "Alice", "第一章", "goals", "gather", "route", 0);
        String notice = CompletionBatch.drain(5000);
        assertEquals("已完成：Alice · 第一章 · 「收集材料」", notice);
        assertFalse(notice.contains("达成条件"));
        assertFalse(notice.contains("奖励状态"));
        assertFalse(notice.contains("任务建议"));
    }

    @Test void separateComponentsKeepEachOwnerQualifiedLinkBesideItsCompletion() {
        CompletionBatch.addQuest("window", "Start", 0);
        CompletionBatch.addGoal("shared", "First route", "Alice", "Chapter", "goals", "shared", "route-one", 0);
        CompletionBatch.addGoal("shared", "Second route", "Bob", "", "goals", "shared", "route-two", 0);
        List<MutableComponent> notices = CompletionBatch.drainComponents(5000);
        assertEquals(3, notices.size());
        MutableComponent first = notices.get(0);
        MutableComponent second = notices.get(1);
        MutableComponent third = notices.get(2);
        assertTrue(first.getString().endsWith("「Start」 [查看]"));
        assertTrue(second.getString().endsWith("「First route」 [查看]"));
        assertTrue(third.getString().endsWith("「Second route」 [查看]"));
        assertEquals("/minesystempanel quests window", clickValue(first));
        assertEquals("/minesystempanel goals shared route-one", clickValue(second));
        assertEquals("/minesystempanel goals shared route-two", clickValue(third));
        assertFalse(second.getString().contains("goals shared"));
        CompletionBatch.addGoal("g", "新一批", 6000);
        assertEquals("已完成：未记录 · 「新一批」", CompletionBatch.drain(11000));
    }

    @Test void invalidPanelDoesNotProduceLink() {
        var notices = CompletionBatch.drainComponents(5000);
        assertTrue(notices.isEmpty());
        CompletionBatch.addGoal("g", "无法跳转", "未记录", "", "unknown", "g", "", 0);
        var line = CompletionBatch.drainComponents(5000).get(0);
        assertEquals("已完成：未记录 · 「无法跳转」", line.getString());
        assertNull(clickValue(line));
    }

    @Test void mappedGoalUsesNativeFtbDestinationRegardlessOfRewardReadiness() {
        CompletionBatch.addGoal("mapped", "外部目标", "Alice", "章节", PanelLink.FTB, "A1B2", "set", 0);
        var line = CompletionBatch.drainComponents(5000).get(0);
        assertEquals("已完成：Alice · 章节 · 「外部目标」 [查看]", line.getString());
        assertEquals("/minesystempanel ftb A1B2", clickValue(line));
    }

    @Test void largeCompletionBatchHasBoundedVisibleLinesAndOverflowGuidance() {
        for (int i = 0; i < 500; i++) CompletionBatch.addQuest("task-" + i, "任务" + i, 0);
        var notices = CompletionBatch.drainComponents(5000);
        assertEquals(4, notices.size());
        for (int i = 0; i < 3; i++) {
            assertTrue(notices.get(i).getString().startsWith("已完成："));
            assertEquals("/minesystempanel quests task-" + i, clickValue(notices.get(i)));
        }
        assertEquals("还有更多完成项", notices.get(3).getString());
    }

    @Test void rewardPaidAndCompletionOverflowNoticesStaySeparateAndBounded() {
        for (int i = 0; i < 5; i++) CompletionBatch.addQuest("q" + i, "完成" + i, 0);
        for (int i = 0; i < 4; i++) CompletionBatch.addReward("r" + i, "奖励" + i, 0);
        var notices = CompletionBatch.drainComponents(5000);
        assertEquals(8, notices.size());
        assertEquals("另有2项", notices.get(3).getString());
        assertEquals("奖励已到账：奖励0", notices.get(4).getString());
        assertEquals("奖励已到账：奖励1", notices.get(5).getString());
        assertEquals("奖励已到账：奖励2", notices.get(6).getString());
        assertEquals("另有1项奖励已到账", notices.get(7).getString());
        assertNull(clickValue(notices.get(4)));
    }

    private static String clickValue(Component component) {
        for (Component sibling : component.getSiblings()) {
            ClickEvent event = sibling.getStyle().getClickEvent();
            if (event != null) return event.getValue();
        }
        return null;
    }
}
