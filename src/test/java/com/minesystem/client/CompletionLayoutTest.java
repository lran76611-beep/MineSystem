package com.minesystem.client;

import com.minesystem.chat.PanelLink;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/** Uses the frozen renderer API so this regression can also be compiled against 0.15.104. */
class CompletionLayoutTest {
    @BeforeEach @AfterEach void reset() { CompletionBatch.reset(); }

    @Test void eachCompletionKeepsItsActorChapterAndDestinationAdjacentAndRewardsSeparate() {
        CompletionBatch.addGoal("first", "暮色第一领主：\u0001✨ 娜迦", "fatdog\u0002", "暮色月光之旅\u0001",
                PanelLink.FTB, "a1b2", "ftb-route", 0);
        CompletionBatch.addGoal("shared", "终局", "sally", "第二章", PanelLink.GOALS,
                "shared", "route-two", 0);
        CompletionBatch.addReward("reward", "自动发放经验", 0);

        Component notice = CompletionBatch.drainComponent(5000);

        assertNotNull(notice);
        assertEquals("已完成：fatdog · 暮色月光之旅 · 「暮色第一领主：✨ 娜迦」 [查看]"
                + "\n已完成：sally · 第二章 · 「终局」 [查看]"
                + "\n奖励已到账：自动发放经验", notice.getString());
        assertFalse(notice.getString().contains("\u0001"));
        assertFalse(notice.getString().contains("\u0002"));

        List<ClickEvent> links = new ArrayList<>();
        collectLinks(notice, links);
        assertEquals(2, links.size());
        assertEquals("/minesystempanel ftb a1b2", links.get(0).getValue());
        assertEquals("/minesystempanel goals shared route-two", links.get(1).getValue());
    }


    @Test void completionAndRewardOverflowGuidanceDoNotMergeTheirNoticeGroups() {
        for (int i = 0; i < 5; i++) CompletionBatch.addQuest("q" + i, "完成" + i, 0);
        for (int i = 0; i < 4; i++) CompletionBatch.addReward("r" + i, "奖励" + i, 0);

        Component notice = CompletionBatch.drainComponent(5000);

        assertEquals("已完成：未记录 · 「完成0」 [查看]"
                + "\n已完成：未记录 · 「完成1」 [查看]"
                + "\n已完成：未记录 · 「完成2」 [查看]"
                + "\n另有2项"
                + "\n奖励已到账：奖励0"
                + "\n奖励已到账：奖励1"
                + "\n奖励已到账：奖励2"
                + "\n另有1项奖励已到账", notice.getString());
    }

    private static void collectLinks(Component component, List<ClickEvent> links) {
        ClickEvent event = component.getStyle().getClickEvent();
        if (event != null) links.add(event);
        for (Component sibling : component.getSiblings()) collectLinks(sibling, links);
    }
}
