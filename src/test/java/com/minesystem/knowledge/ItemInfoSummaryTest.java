package com.minesystem.knowledge;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ItemInfoSummaryTest {
    @Test
    void summaryUsesOnlyOneSelectedSnapshotAndRetainsItemAuthoredKeyInstructions() {
        var snapshot = complete("Damage +4", "生命值 +10", "Damage +4", "Press Shift for details");
        String summary = TooltipSummary.render(snapshot, TooltipKeys.parseNames(List.of("shift", "ctrl")), false);

        assertTrue(summary.contains("holding shift, ctrl"), summary);
        assertFalse(summary.contains("COMPLETE"), "a complete capture says nothing about its status: " + summary);
        assertTrue(summary.contains("Damage +4"));
        assertTrue(summary.contains("生命值 +10"));
        assertTrue(summary.contains("Press Shift for details"));
        assertEquals(1, occurrences(summary, "Damage +4"), "the bounded summary deduplicates repeated visible text");
        assertFalse(summary.contains("NORMAL"));
        assertFalse(summary.contains("SHIFT EXPANDED"));
    }

    @Test
    void defaultSummaryBoundsLineCountAndUnicodeCodePointsAndExplainsOmission() {
        String longLine = "属性😀".repeat(120);
        List<String> many = new java.util.ArrayList<>();
        for (int i = 0; i < 20; i++) many.add("Requirement " + i + " " + longLine);
        String summary = TooltipSummary.render(complete(many.toArray(String[]::new)), TooltipKeys.empty(), false);

        List<String> lines = summary.lines().toList();
        assertTrue(lines.size() <= TooltipSummary.MAX_LINES, "summary lines=" + lines.size());
        for (String line : lines) {
            assertTrue(line.codePointCount(0, line.length()) <= TooltipSummary.MAX_CODE_POINTS_PER_LINE,
                    "unbounded summary line");
        }
        assertTrue(summary.contains("12 more lines"), summary);
        assertTrue(summary.contains("full_detail=true"));
        assertFalse(summary.contains("COMPLETE"), summary);
    }

    @Test
    void cancelledAndErrorStatusesAreConciseAndNeverReportedComplete() {
        var cancelled = new ItemTooltipSupport.Snapshot(ItemTooltipSupport.Status.CANCELLED,
                List.of(), List.of(), "Forge canceled gathered tooltip content.");
        String summary = TooltipSummary.render(cancelled, TooltipKeys.empty(), false);
        assertTrue(summary.contains("CANCELLED") && summary.contains("could not be read fully"), summary);
        assertEquals(1, summary.lines().count(), "an incomplete capture is one note: " + summary);
        assertTrue(summary.contains("Forge canceled gathered tooltip content"));
        assertFalse(summary.contains("COMPLETE"));

        var error = new ItemTooltipSupport.Snapshot(ItemTooltipSupport.Status.ERROR,
                List.of(), List.of(), "collector failed safely");
        String full = TooltipSummary.render(error, TooltipKeys.empty(), true);
        assertTrue(full.contains("(ERROR) collector failed safely"), full);
        assertFalse(full.contains("完整文本采集完成"));
    }

    @Test
    void oversizedStatusDetailsAreSingleLineAndExplicitlyReportedAsTruncated() {
        var error = new ItemTooltipSupport.Snapshot(ItemTooltipSupport.Status.ERROR,
                List.of(), List.of(), "failure\n".repeat(80));
        String summary = TooltipSummary.render(error, TooltipKeys.empty(), false);

        assertTrue(summary.contains("…"), "a clipped status ends in an ellipsis: " + summary);
        assertTrue(summary.lines().count() <= TooltipSummary.MAX_LINES);
        for (String line : summary.lines().toList()) {
            assertTrue(line.codePointCount(0, line.length()) <= TooltipSummary.MAX_CODE_POINTS_PER_LINE);
        }
    }

    @Test
    void fullDetailPreservesEveryLineAndInlinesStylesWithoutGenericCaveats() {
        var snapshot = new ItemTooltipSupport.Snapshot(ItemTooltipSupport.Status.COMPLETE,
                List.of("same", "", "same"), List.of("fixture.Visual"), "",
                List.of("line 1 UTF-16[0,4): bold"));
        String full = TooltipSummary.render(snapshot, TooltipKeys.empty(), true);

        assertTrue(full.contains("[1] same [bold]"));
        assertTrue(full.contains("[2] \n"));
        assertTrue(full.contains("[3] same\n"));
        assertTrue(full.contains("Graphics-only tooltip components without text: 1"), full);
        assertFalse(full.contains("格式："));
        assertFalse(full.contains("normal 与 Shift-expanded"));
        assertFalse(full.contains("物理修饰键"));
        assertFalse(full.contains("点击/悬停载荷"));
        assertFalse(full.contains("fixture.Visual"));
    }

    @Test
    void fullDetailSchemaIsExplicitAndCardsDoNotForceIt() throws Exception {
        var properties = new ItemInfoTool().parametersSchema().getAsJsonObject("properties");
        assertEquals("boolean", properties.getAsJsonObject("full_detail").get("type").getAsString());
        String guidance = properties.getAsJsonObject("full_detail").get("description").getAsString();
        assertTrue(guidance.contains("Defaults to false"));
        assertTrue(guidance.contains("as_card does not change this"));
        String source = java.nio.file.Files.readString(java.nio.file.Path.of(
                "src/main/java/com/minesystem/knowledge/ItemInfoTool.java"));
        assertTrue(source.contains("boolean fullDetail = booleanArg(args, \"full_detail\")"));
        assertTrue(source.contains("keys, asCard, fullDetail"));
    }

    @Test
    void selectedKeySchemaIsAbsentOnFrozen104AndSingleSnapshotOutputHasNoLegacyBoilerplate() {
        var properties = new ItemInfoTool().parametersSchema().getAsJsonObject("properties");
        assertTrue(properties.has("keys"), "0.15.104 has no explicit selected-key contract");
        assertTrue(properties.getAsJsonObject("keys").get("description").getAsString().contains("Omitted or [] means none"));
        String text = TooltipSummary.render(complete("visible"), TooltipKeys.empty(), true);
        assertFalse(text.contains("normal 与 Shift-expanded"));
        assertFalse(text.contains("原始 GLFW/缓存按键读取"));
    }

    private static ItemTooltipSupport.Snapshot complete(String... lines) {
        return new ItemTooltipSupport.Snapshot(ItemTooltipSupport.Status.COMPLETE,
                List.of(lines), List.of(), "", List.of());
    }

    private static int occurrences(String text, String needle) {
        int count = 0;
        for (int at = 0; (at = text.indexOf(needle, at)) >= 0; at += needle.length()) count++;
        return count;
    }
}
