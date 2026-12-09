package com.minesystem.client.ui;

import com.minesystem.chat.TranscriptPlan;
import com.minesystem.knowledge.CardStore;
import com.minesystem.knowledge.KnowledgeCard;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ChatToolGroupDomTest {
    @TempDir
    Path directory;

    @AfterEach
    void clearViewport() {
        System.clearProperty("aui.test.viewport.width");
        System.clearProperty("aui.test.viewport.height");
    }

    @Test
    void groupsConsecutiveToolsLazilyAndKeepsTextAndCardOrder() throws Exception {
        CardStore.init(directory.resolve("cards").toFile());
        KnowledgeCard card = new KnowledgeCard();
        card.id = "tool-card";
        card.title = "结果卡片";
        card.summary = "卡片摘要";
        CardStore.save(card);

        Document document = ScreenThemeDomTest.page("chat", 320);
        String firstOutput = "FULL-A-START\n完整输出 A\nFULL-A-END";
        String secondOutput = "FULL-B-START\n完整输出 B\nFULL-B-END";
        List<TranscriptPlan.Entry> entries = List.of(
                new TranscriptPlan.Text("user", "问题"),
                new TranscriptPlan.Tool("工具 A：用于窄屏的超长工具行名称，必须独立显示尾随计时", firstOutput, 1250L),
                new TranscriptPlan.Tool("工具 B", secondOutput, 800L),
                new TranscriptPlan.Card("tool-card"),
                new TranscriptPlan.Text("assistant", "回答"));

        assertEquals(entries.size(), AisysChatUi.renderEntries(document, entries, null),
                "grouping must not change the plan-entry count returned to callers");

        Element messages = document.getElementById(AisysChatUi.MESSAGES_ID);
        assertEquals(4, messages.getChildren().size(), "two tools occupy one DOM entry");
        assertTrue(messages.getChildren().get(0).getTextContent().contains("问题"));
        Element group = messages.getChildren().get(1);
        assertTrue(group.getAttribute("class").contains("tool-group"));
        assertTrue(messages.getChildren().get(2).getAttribute("class").contains("card"),
                "the card must remain after the grouped tools");
        assertTrue(messages.getChildren().get(3).getTextContent().contains("回答"),
                "the assistant text must remain after the card");

        Element groupBody = group.querySelector(".tool-group-body");
        assertNotNull(groupBody);
        assertEquals("none", groupBody.getComputedStyle().get("display"),
                "the group is collapsed by default");
        List<Element> tools = groupBody.querySelectorAll(".tool-group-item");
        assertEquals(2, tools.size(), "the collapsed group still retains both tool titles");
        Element groupHead = group.querySelector(".tool-group-head");
        assertEquals("✦", groupHead.querySelector(".tool-star").getTextContent(),
                "the collapsed group header carries its own leading star");
        assertEquals("工具过程（2 项）", groupHead.querySelector(".tool-group-label").getTextContent(),
                "group label stays separate from its duration");
        assertEquals("2.1s", groupHead.querySelector(".tool-duration").getTextContent());
        double groupLabelRight = groupHead.querySelector(".tool-group-label").getBoundingClientRect().right;
        double groupDurationLeft = groupHead.querySelector(".tool-duration").getBoundingClientRect().left;
        assertTrue(groupDurationLeft >= groupLabelRight,
                "duration must trail label: label-right=" + groupLabelRight + " duration-left=" + groupDurationLeft);
        assertTrue(groupHead.querySelector(".tool-hint") != null, "expand hint remains visible");
        for (Element row : tools) {
            assertEquals("✦", row.querySelector(".tool-star").getTextContent());
            assertNotNull(row.querySelector(".tool-spacer"));
            assertNotNull(row.querySelector(".tool-duration"));
        }
        assertEquals("1.3s", tools.get(0).querySelector(".tool-duration").getTextContent());
        assertEquals("800ms", tools.get(1).querySelector(".tool-duration").getTextContent());
        Element firstBody = tools.get(0).querySelector(".tool-body");
        Element secondBody = tools.get(1).querySelector(".tool-body");
        assertEquals("none", firstBody.getComputedStyle().get("display"));
        assertEquals("none", secondBody.getComputedStyle().get("display"));
        assertEquals("", firstBody.getTextContent(), "tool output is lazy before its title is clicked");
        assertEquals("", secondBody.getTextContent(), "tool output is lazy before its title is clicked");
        group.querySelector(".tool-group-head").click();
        DisclosureTestFrames.finish(document);
        assertEquals("block", groupBody.getInlineStylePropertyValue("display"),
                "group title expands the tool list");
        assertEquals("none", firstBody.getInlineStylePropertyValue("display"),
                "expanding the group does not eagerly expand output");
        double childLabelRight = tools.get(0).querySelector(".tool-label").getBoundingClientRect().right;
        double childDurationLeft = tools.get(0).querySelector(".tool-duration").getBoundingClientRect().left;
        assertTrue(childDurationLeft >= childLabelRight,
                "long child label must not overlap its trailing duration on a 320px GUI");

        tools.get(0).querySelector(".tool-head").click();
        DisclosureTestFrames.finish(document);
        assertEquals("block", firstBody.getInlineStylePropertyValue("display"));
        assertEquals(firstOutput, firstBody.getTextContent(), "the complete first output is visible");
        assertEquals("", secondBody.getTextContent(), "the second output remains lazy");

        tools.get(0).querySelector(".tool-head").click();
        DisclosureTestFrames.finish(document);
        assertEquals("none", firstBody.getInlineStylePropertyValue("display"),
                "the tool output can be collapsed again");
        assertEquals(firstOutput, firstBody.getTextContent(), "collapsing does not lose loaded output");

        group.querySelector(".tool-group-head").click();
        DisclosureTestFrames.finish(document);
        assertEquals("none", groupBody.getInlineStylePropertyValue("display"),
                "group title collapses the tool list");
        group.querySelector(".tool-group-head").click();
        DisclosureTestFrames.finish(document);
        assertEquals("block", groupBody.getInlineStylePropertyValue("display"));

        tools.get(1).querySelector(".tool-head").click();
        DisclosureTestFrames.finish(document);
        assertEquals("block", secondBody.getInlineStylePropertyValue("display"));
        assertEquals(secondOutput, secondBody.getTextContent(), "the complete second output is visible");
        assertFalse(secondBody.getTextContent().contains("FULL-B-END\n"),
                "the complete output must not gain a truncating suffix");
    }
    @Test
    void prependingGroupsPreservesOrderAndCountsHiddenPlanEntries() throws Exception {
        CardStore.init(directory.resolve("cards").toFile());
        Document document = ScreenThemeDomTest.page("chat", 320);
        AisysChatUi.renderEntries(document, List.of(new TranscriptPlan.Text("assistant", "anchor")), null);
        List<TranscriptPlan.Entry> page = List.of(
                new TranscriptPlan.Text("user", "first"),
                new TranscriptPlan.Tool("lookup A", "A"),
                new TranscriptPlan.Tool("lookup B", "B"),
                new TranscriptPlan.Card("deleted-card"),
                new TranscriptPlan.Text("assistant", " "),
                new TranscriptPlan.Text("assistant", "last"));
        assertEquals(page.size(), AisysChatUi.prependEntries(document, page));
        var rows = document.getElementById(AisysChatUi.MESSAGES_ID).getChildren();
        Element oldGroupHead = rows.get(1).querySelector(".tool-group-head");
        assertEquals("✦", oldGroupHead.querySelector(".tool-star").getTextContent());
        assertTrue(oldGroupHead.querySelector(".tool-duration") == null,
                "legacy unknown aggregate timing is omitted");
        assertTrue(oldGroupHead.getBoundingClientRect().right <= 320);
        assertFalse(rows.get(1).querySelector(".tool-group-label").getTextContent().contains(" · "),
                "legacy rows without measured timings must not invent a group total");
        assertFalse(rows.get(1).querySelector(".tool-label").getTextContent().matches(".*\\d+(ms|s)$"),
                "legacy tool duration remains honestly unknown");
        assertTrue(rows.get(0).getTextContent().contains("first"));
        assertTrue(rows.get(1).getAttribute("class").contains("tool-group"));
        assertTrue(rows.get(2).getTextContent().contains("last"));
        assertTrue(rows.get(3).getTextContent().contains("anchor"));
    }

    @Test
    void marksOnlyExplicitErrorPrefixAndCountsFailuresWhileCollapsed() throws Exception {
        CardStore.init(directory.resolve("cards").toFile());
        Document document = ScreenThemeDomTest.page("chat", 320);
        List<TranscriptPlan.Entry> entries = List.of(
                new TranscriptPlan.Tool("failed lookup", "Error: lookup unavailable", 23L),
                new TranscriptPlan.Tool("nested domain error", "{\"data\":{\"error\":\"not found\"}}", 40L),
                new TranscriptPlan.Tool("retry note", "HTTP 503; retry succeeded", 55L));
        AisysChatUi.renderEntries(document, entries, null);
        Element group = document.getElementById(AisysChatUi.MESSAGES_ID).getChildren().get(0);
        assertEquals("工具过程（3 项）", group.querySelector(".tool-group-label").getTextContent());
        assertEquals(net.minecraft.network.chat.Component.translatable("minesystem.chat.tool.failures",1L).getString(),
                group.querySelector(".tool-failure-count").getTextContent());
        assertEquals("#e58c97",group.querySelector(".tool-failure-count").getComputedStyle().get("color").toLowerCase());
        Element body = group.querySelector(".tool-group-body");
        assertEquals("none", body.getInlineStylePropertyValue("display"));
        List<Element> rows = body.querySelectorAll(".tool-group-item");
        assertTrue(rows.get(0).getAttribute("class").contains("tool-failed"));
        Element failedStar = rows.get(0).querySelector(".tool-star");
        assertEquals("✦", failedStar.getTextContent());
        assertEquals("rotate(45deg)", failedStar.getComputedStyle().get("transform"));
        assertEquals("#e58c97", failedStar.getComputedStyle().get("color").toLowerCase());
        assertFalse(failedStar.getAttribute("aria-label").isBlank());
        assertTrue(rows.get(0).querySelector(".tool-label").getAttribute("class").contains("tool-failure-label"));
        assertFalse(rows.get(1).getAttribute("class").contains("tool-failed"));
        assertFalse(rows.get(2).getAttribute("class").contains("tool-failed"));
        assertEquals("✦", rows.get(1).querySelector(".tool-star").getTextContent());
        assertEquals("#e58c97",rows.get(0).querySelector(".tool-label").getComputedStyle().get("color").toLowerCase());
        assertEquals("#9db8e6",rows.get(1).querySelector(".tool-star").getComputedStyle().get("color").toLowerCase());
        assertEquals("", rows.get(0).querySelector(".tool-body").getTextContent());
        group.querySelector(".tool-group-head").click();
        DisclosureTestFrames.finish(document);
        rows.get(0).querySelector(".tool-head").click();
        DisclosureTestFrames.finish(document);
        assertEquals("Error: lookup unavailable", rows.get(0).querySelector(".tool-body").getTextContent());
    }

    @Test
    void planningReceiptExpandsAcrossDesktopToolHeadWithoutOverlap() throws Exception {
        CardStore.init(directory.resolve("cards").toFile());
        Document document = ScreenThemeDomTest.page("chat", 960, 540);
        TranscriptPlan.Receipt receipt = new TranscriptPlan.Receipt(
                "自动规划：创建了任务「开启连锁挖矿与冶炼金属」",
                "任务目标：建立连锁挖矿与基础冶炼产线");
        AisysChatUi.renderEntries(document, List.of(receipt), null);
        Document.runWithContext(document, () -> {
            document.flushPendingStyleUpdates();
            document.commitRenderState();
            com.minesystem.client.ui.AuiDom.commitLayout(document);
        });

        Element row = document.getElementById(AisysChatUi.MESSAGES_ID).getChildren().get(0);
        assertTrue(row.getAttribute("class").contains("planning-receipt"));
        Element head = row.querySelector(".tool-head");
        Element label = head.querySelector(".tool-label");
        Element hint = head.querySelector(".tool-hint");
        assertNotNull(head);
        assertNotNull(label);
        assertNotNull(hint);

        Element.DOMRect headRect = head.getBoundingClientRect();
        Element.DOMRect labelRect = label.getBoundingClientRect();
        Element.DOMRect hintRect = hint.getBoundingClientRect();
        double headWidth = headRect.right - headRect.left;
        double labelWidth = labelRect.right - labelRect.left;
        double labelHeight = labelRect.bottom - labelRect.top;
        assertTrue(labelWidth > headWidth * 0.70,
                "label should fill >70% of tool-head width: label=" + labelWidth + " head=" + headWidth);
        assertTrue(labelHeight < 32.0,
                "label should stay on a single line on desktop without premature wrapping: height=" + labelHeight);
        assertTrue(hintRect.left >= labelRect.right,
                "hint must not overlap label: label-right=" + labelRect.right + " hint-left=" + hintRect.left);
    }
}
