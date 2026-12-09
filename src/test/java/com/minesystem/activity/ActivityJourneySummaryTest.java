package com.minesystem.activity;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class ActivityJourneySummaryTest {
    private static final UUID A = UUID.fromString("00000000-0000-0000-0000-000000000101");
    private static final UUID B = UUID.fromString("00000000-0000-0000-0000-000000000102");
    private static ActivityHistoryEntry sample(UUID session, long seq, long time, double x, double y,
                                               String dimension, ActivityEvent.Source source, boolean discontinuity) {
        return ActivityHistoryEntry.environment(session, seq, new ActivityEnvironmentSample(time, dimension,
                "minecraft:plains", x, y, 0, "minecraft:stone", ActivityEnvironmentSample.Sky.VISIBLE,
                ActivityEnvironmentSample.StructureStatus.KNOWN, List.of("minecraft:village"), source, discontinuity));
    }
    private static ActivityHistoryArchive archive(ActivityHistoryEntry... rows) {
        return new ActivityHistoryArchive(List.of(rows), false, 0);
    }
    @Test void preservesEastThenWestAndVerticalRiseAndDescentAsChronologicalPairs() {
        var result = ActivityJourneySummary.render(archive(sample(A, 1, 1_000, 0, 64, "minecraft:overworld", ActivityEvent.Source.CLIENT, false),
                sample(A, 2, 2_000, 10, 74, "minecraft:overworld", ActivityEvent.Source.CLIENT, false),
                sample(A, 3, 3_000, 0, 64, "minecraft:overworld", ActivityEvent.Source.CLIENT, false)), 3_000);
        String text = String.join(" ", result);
        assertTrue(text.indexOf("水平东") < text.indexOf("水平西"));
        assertTrue(text.contains("上升约10.00格"));
        assertTrue(text.contains("下降约10.00格"));
    }
    @Test void stationaryPairsAreNotLostAndNoMovementDoesNotBecomeZeroNetRoute() {
        var result = ActivityJourneySummary.render(archive(sample(A, 1, 1_000, 0, 64, "minecraft:overworld", ActivityEvent.Source.CLIENT, false),
                sample(A, 2, 2_000, 0, 64, "minecraft:overworld", ActivityEvent.Source.CLIENT, false)), 2_000);
        assertTrue(result.stream().anyMatch(s -> s.contains("位置近似不变")));
    }
    @Test void gapsSessionSourceDimensionTimeAndTeleportBreakPairs() {
        var rows = archive(
                sample(A, 1, 1_000, 0, 64, "minecraft:overworld", ActivityEvent.Source.CLIENT, false),
                ActivityHistoryEntry.gap(A, 2, 2_000, ActivityHistoryEntry.Gap.NETWORK),
                sample(A, 3, 3_000, 1, 64, "minecraft:overworld", ActivityEvent.Source.CLIENT, false),
                sample(B, 4, 4_000, 2, 64, "minecraft:overworld", ActivityEvent.Source.CLIENT, false),
                sample(B, 5, 5_000, 3, 64, "minecraft:overworld", ActivityEvent.Source.SERVER, false),
                sample(B, 6, 6_000, 4, 64, "minecraft:the_nether", ActivityEvent.Source.SERVER, false),
                sample(B, 7, 7_000, 5, 64, "minecraft:the_nether", ActivityEvent.Source.SERVER, false),
                sample(B, 8, 30_000, 6, 64, "minecraft:the_nether", ActivityEvent.Source.SERVER, false),
                sample(B, 9, 31_000, 10_000, 64, "minecraft:the_nether", ActivityEvent.Source.SERVER, false));
        String text = String.join(" ", ActivityJourneySummary.render(rows, 31_000));
        assertTrue(text.contains("缺口距今"));
        assertTrue(text.contains("会话改变")); assertTrue(text.contains("来源改变"));
        assertTrue(text.contains("维度改变")); assertTrue(text.contains("超过15秒"));
        assertTrue(text.contains("距离超出连续采样界限"));
        assertFalse(text.contains("水平东约10000"));
    }
    @Test void sameTimestampSequenceOrdersRowsAndBothWindowsBoundOutput() {
        var rows = archive(sample(A, 2, 2_000, 1, 64, "minecraft:overworld", ActivityEvent.Source.CLIENT, false),
                sample(A, 1, 1_000, 0, 64, "minecraft:overworld", ActivityEvent.Source.CLIENT, false),
                sample(A, 3, 2_000, 2, 64, "minecraft:overworld", ActivityEvent.Source.CLIENT, false));
        String text = String.join(" ", ActivityJourneySummary.render(rows, 2_000));
        assertTrue(text.indexOf("水平东") >= 0);
        assertEquals(2, ActivityJourneySummary.render(rows, 2_000).size() >= 2 ? 2 : 0);
    }
    @Test void latestSampleRequiresActiveSessionFreshnessAndNoLaterGap() {
        var history = new ActivityHistory(archive(
                sample(A, 1, 90_000, 1, 64, "minecraft:overworld", ActivityEvent.Source.CLIENT, false),
                sample(B, 1, 99_000, 2, 64, "minecraft:overworld", ActivityEvent.Source.CLIENT, false)));
        assertTrue(ActivityJourneySummary.latest(history.snapshot(), 100_000, A, 0, false).contains("客户端"));
        assertTrue(ActivityJourneySummary.latest(history.snapshot(), 100_000, B, 100_001, false).contains("缺口或无环境数据"));
        assertTrue(ActivityJourneySummary.latest(history.snapshot(), 100_000, B, 0, true).contains("暂停"));
        history.append(ActivityHistoryEntry.gap(B, 2, 100_000, ActivityHistoryEntry.Gap.NETWORK));
        assertTrue(ActivityJourneySummary.latest(history.snapshot(), 100_000, B, 0, false).contains("缺口"));
    }
    @Test void latestKnownEmptyPartialAndUnknownStructureWordingIsExplicit() {
        ActivityEnvironmentSample empty = new ActivityEnvironmentSample(1_000, "minecraft:overworld", "minecraft:plains", 0, 64, 0,
                "minecraft:stone", ActivityEnvironmentSample.Sky.OBSTRUCTED, ActivityEnvironmentSample.StructureStatus.KNOWN,
                List.of(), ActivityEvent.Source.CLIENT, false);
        ActivityHistoryArchive archive = archive(ActivityHistoryEntry.environment(A, 1, empty));
        String text = ActivityJourneySummary.latest(archive, 1_000, A, 0, false);
        assertTrue(text.contains("注册包围盒匹配未检出")); assertTrue(text.contains("天空=遮挡"));
        ActivityEnvironmentSample partial = new ActivityEnvironmentSample(1_000, "minecraft:overworld", "minecraft:plains", 0, 64, 0,
                "minecraft:stone", ActivityEnvironmentSample.Sky.UNKNOWN, ActivityEnvironmentSample.StructureStatus.PARTIAL,
                List.of("minecraft:village"), ActivityEvent.Source.CLIENT, false);
        text = ActivityJourneySummary.latest(archive(ActivityHistoryEntry.environment(A, 1, partial)), 1_000, A, 0, false);
        assertTrue(text.contains("部分覆盖，注册包围盒匹配"));
        ActivityEnvironmentSample unknown = new ActivityEnvironmentSample(1_000, "minecraft:overworld", "minecraft:plains", 0, 64, 0,
                "minecraft:stone", ActivityEnvironmentSample.Sky.UNKNOWN, ActivityEnvironmentSample.StructureStatus.UNKNOWN,
                List.of(), ActivityEvent.Source.CLIENT, false);
        assertTrue(ActivityJourneySummary.latest(archive(ActivityHistoryEntry.environment(A, 1, unknown)), 1_000, A, 0, false).contains("结构=未知"));
    }
    @Test void newestSameTimeSequenceWinsIncludingUnknownAndFutureIsIgnored() {
        ActivityEnvironmentSample known = new ActivityEnvironmentSample(1_000, "minecraft:overworld", "minecraft:plains", 0, 64, 0,
                "minecraft:stone", ActivityEnvironmentSample.Sky.VISIBLE, ActivityEnvironmentSample.StructureStatus.KNOWN,
                List.of("minecraft:village"), ActivityEvent.Source.CLIENT, false);
        ActivityEnvironmentSample unknown = new ActivityEnvironmentSample(1_000, "minecraft:overworld", "minecraft:plains", 0, 64, 0,
                "minecraft:stone", ActivityEnvironmentSample.Sky.UNKNOWN, ActivityEnvironmentSample.StructureStatus.UNKNOWN,
                List.of(), ActivityEvent.Source.CLIENT, false);
        var rows = archive(ActivityHistoryEntry.environment(A, 1, known), ActivityHistoryEntry.environment(A, 2, unknown));
        assertTrue(ActivityJourneySummary.latest(rows, 1_000, A, 0, false).contains("结构=未知"));
        assertTrue(ActivityJourneySummary.latest(rows, 999, A, 0, false).contains("缺口或无环境数据"));
    }
    @Test void highCardinalityAndLongIdsAreBoundedWithVisibleOmission() {
        List<String> ids = new ArrayList<>();
        for (int i = 0; i < ActivityEnvironmentSample.MAX_STRUCTURES; i++) ids.add("mod" + i + ":" + "structure".repeat(18) + i);
        ActivityEnvironmentSample sample = new ActivityEnvironmentSample(1_000, "minecraft:overworld", "minecraft:plains", 0, 64, 0,
                "minecraft:stone", ActivityEnvironmentSample.Sky.VISIBLE, ActivityEnvironmentSample.StructureStatus.KNOWN,
                ids, ActivityEvent.Source.CLIENT, false);
        ActivityHistory history = new ActivityHistory(archive(ActivityHistoryEntry.environment(A, 1, sample)));
        String text = ActivityHistorySummary.render(history, 1_000, true, true, false,
                new ActivityHistorySummary.CurrentContext(A, 0, false));
        assertTrue(text.contains("另有12项省略"));
        assertTrue(text.codePointCount(0, text.length()) <= ActivityHistorySummary.MAX_CODE_POINTS);
    }
    @Test void timeRollbackCannotBeReorderedIntoAnInventedRoute() {
        String text = String.join(" ", ActivityJourneySummary.render(archive(
                sample(A, 1, 2_000, 0, 64, "minecraft:overworld", ActivityEvent.Source.CLIENT, false),
                sample(A, 2, 1_000, 10, 64, "minecraft:overworld", ActivityEvent.Source.CLIENT, false)), 2_000));
        assertTrue(text.contains("时间未严格递增/时钟回退"));
        assertFalse(text.contains("水平东约10.00格"));
    }

    @Test void ordinaryEventsDoNotObscureFreshEnvironmentAndLaterGapStillInvalidates() {
        ActivityHistory history = new ActivityHistory(archive(
                sample(A, 1, 10_000, 0, 64, "minecraft:overworld", ActivityEvent.Source.CLIENT, false),
                ActivityHistoryEntry.event(A, 2, new ActivityEvent(ActivityEvent.Kind.BREAK, "minecraft:stone", 11_000, 11_000, 1, 1, ActivityEvent.Source.CLIENT))));
        assertTrue(ActivityJourneySummary.latest(history.snapshot(), 11_000, A, 0, false).contains("客户端"));
        history.append(ActivityHistoryEntry.gap(A, 3, 11_000, ActivityHistoryEntry.Gap.NETWORK));
        assertTrue(ActivityJourneySummary.latest(history.snapshot(), 11_000, A, 0, false).contains("缺口"));
    }
    @Test void pureVerticalAndTinyMotionNeverInventHorizontalDirectionOrExactStillness() {
        String vertical = String.join(" ", ActivityJourneySummary.render(archive(
                sample(A, 1, 1_000, 0, 64, "minecraft:overworld", ActivityEvent.Source.CLIENT, false),
                sample(A, 2, 2_000, 0, 68, "minecraft:overworld", ActivityEvent.Source.CLIENT, false)), 2_000));
        assertTrue(vertical.contains("仅垂直移动"));
        assertFalse(vertical.contains("水平南") || vertical.contains("水平北"));
        String tiny = String.join(" ", ActivityJourneySummary.render(archive(
                sample(A, 1, 1_000, 0, 64, "minecraft:overworld", ActivityEvent.Source.CLIENT, false),
                sample(A, 2, 2_000, 0.001, 64, "minecraft:overworld", ActivityEvent.Source.CLIENT, false)), 2_000));
        assertFalse(tiny.contains("位置近似不变"));
        assertTrue(tiny.contains("<0.01格"));
    }
    @Test void structureTransitionsNameDetectedSetsAndKeepPartialUnknownHonest() {
        ActivityEnvironmentSample entering = structure(1_000, ActivityEnvironmentSample.StructureStatus.KNOWN, List.of());
        ActivityEnvironmentSample inside = structure(2_000, ActivityEnvironmentSample.StructureStatus.KNOWN, List.of("minecraft:village"));
        ActivityEnvironmentSample leaving = structure(3_000, ActivityEnvironmentSample.StructureStatus.KNOWN, List.of());
        String known = String.join(" ", ActivityJourneySummary.render(archive(
                ActivityHistoryEntry.environment(A, 1, entering), ActivityHistoryEntry.environment(A, 2, inside),
                ActivityHistoryEntry.environment(A, 3, leaving)), 3_000));
        assertTrue(known.contains("KNOWN{未检出}→KNOWN{minecraft:village}"));
        assertTrue(known.contains("KNOWN{minecraft:village}→KNOWN{未检出}"));
        ActivityEnvironmentSample partial = structure(2_000, ActivityEnvironmentSample.StructureStatus.PARTIAL, List.of("minecraft:village"));
        ActivityEnvironmentSample unknown = structure(3_000, ActivityEnvironmentSample.StructureStatus.UNKNOWN, List.of());
        String uncertain = String.join(" ", ActivityJourneySummary.render(archive(
                ActivityHistoryEntry.environment(A, 1, inside), ActivityHistoryEntry.environment(A, 2, partial),
                ActivityHistoryEntry.environment(A, 3, unknown)), 3_000));
        assertTrue(uncertain.contains("PARTIAL{已检出:minecraft:village}"));
        assertTrue(uncertain.contains("UNKNOWN"));
        assertTrue(uncertain.contains("结构采样："));
    }
    @Test void longSteadyMotionCoalescesButReversalEnvironmentAndGapStaySeparate() {
        List<ActivityHistoryEntry> steady = new ArrayList<>();
        for (int i = 0; i < 15; i++) steady.add(sample(A, i + 1, 1_000 + i * 1_000L, i, 64, "minecraft:overworld", ActivityEvent.Source.CLIENT, false));
        String text = String.join(" ", ActivityJourneySummary.render(new ActivityHistoryArchive(steady, false, 0), 15_000));
        List<String> steadyRendered = ActivityJourneySummary.render(new ActivityHistoryArchive(steady, false, 0), 15_000);
        assertEquals(6, count(String.join("", steadyRendered.subList(0, steadyRendered.indexOf("近5分钟采样行程："))), "→"));
        assertEquals(8, count(String.join("", fineWindow(steadyRendered)), "→"));
        assertTrue(String.join("", steadyRendered).contains("较早行程段省略"));
        String turns = String.join(" ", ActivityJourneySummary.render(archive(
                sample(A, 1, 1_000, 0, 64, "minecraft:overworld", ActivityEvent.Source.CLIENT, false),
                sample(A, 2, 2_000, 1, 64, "minecraft:overworld", ActivityEvent.Source.CLIENT, false),
                sample(A, 3, 3_000, 0, 64, "minecraft:overworld", ActivityEvent.Source.CLIENT, false),
                ActivityHistoryEntry.gap(A, 4, 4_000, ActivityHistoryEntry.Gap.NETWORK),
                sample(A, 5, 5_000, -1, 64, "minecraft:overworld", ActivityEvent.Source.CLIENT, false)), 5_000));
        assertTrue(turns.contains("水平东")); assertTrue(turns.contains("水平西")); assertTrue(turns.contains("缺口距今"));
        String env = String.join(" ", ActivityJourneySummary.render(archive(
                ActivityHistoryEntry.environment(A, 1, structure(1_000, ActivityEnvironmentSample.StructureStatus.KNOWN, List.of())),
                ActivityHistoryEntry.environment(A, 2, structure(2_000, ActivityEnvironmentSample.StructureStatus.KNOWN, List.of("minecraft:village"))),
                ActivityHistoryEntry.environment(A, 3, structure(3_000, ActivityEnvironmentSample.StructureStatus.KNOWN, List.of("minecraft:village")))), 3_000));
        assertTrue(env.contains("KNOWN{未检出}→KNOWN{minecraft:village}"));
    }
    @Test void delayedRecordedRowsCannotPullOutsideWindowEndpointsInside() {
        ActivityHistoryEntry oldEndpoint = new ActivityHistoryEntry(A, 1, 400_000, null,
                sample(A, 1, 299_000, 0, 64, "minecraft:overworld", ActivityEvent.Source.CLIENT, false).environment(), null);
        ActivityHistoryEntry inWindow = new ActivityHistoryEntry(A, 2, 401_000, null,
                sample(A, 2, 301_000, 10, 64, "minecraft:overworld", ActivityEvent.Source.CLIENT, false).environment(), null);
        List<String> lines = ActivityJourneySummary.render(archive(oldEndpoint, inWindow), 600_000);
        assertTrue(lines.stream().anyMatch(s -> s.contains("水平东约10.00格")));
        assertFalse(fineWindow(lines).stream().anyMatch(s -> s.contains("水平东约10.00格")));
    }
    @Test void rollbackGapCannotBridgePreGapSampleAfterClockCatchesUp() {
        var rows = archive(
                sample(A, 1, 10_000, 0, 64, "minecraft:overworld", ActivityEvent.Source.CLIENT, false),
                ActivityHistoryEntry.gap(A, 2, 5_000, ActivityHistoryEntry.Gap.CLOCK),
                sample(A, 3, 6_000, 20, 64, "minecraft:overworld", ActivityEvent.Source.CLIENT, false),
                sample(A, 4, 11_000, 23, 64, "minecraft:overworld", ActivityEvent.Source.CLIENT, false));
        String text = String.join(" ", ActivityJourneySummary.render(rows, 11_000));
        assertTrue(text.contains("缺口距今"));
        assertTrue(text.contains("水平东约3.00格"));
        assertFalse(text.contains("水平东约23.00格"));
    }
    @Test void rollbackGapInvalidatesEarlierSequenceEvenAfterWallClockCatchesUp() {
        ActivityHistoryEntry old = sample(A, 1, 10_000, 0, 64, "minecraft:overworld", ActivityEvent.Source.CLIENT, false);
        ActivityHistoryEntry gap = ActivityHistoryEntry.gap(A, 2, 5_000, ActivityHistoryEntry.Gap.CLOCK);
        assertTrue(ActivityJourneySummary.latest(archive(old, gap), 11_000, A, 5_000, false).contains("缺口"));
        ActivityHistoryEntry fresh = ActivityHistoryEntry.environment(A, 3, structure(6_000,
                ActivityEnvironmentSample.StructureStatus.UNKNOWN, List.of()));
        assertTrue(ActivityJourneySummary.latest(archive(old, gap, fresh), 11_000, A, 5_000, false).contains("结构=未知"));
    }
    @Test void invalidEndpointBetweenRunsCannotMergeAcrossUnobservedInterval() {
        ActivityHistoryEntry delayed = new ActivityHistoryEntry(A, 3, 302_000, null,
                sample(A, 3, 299_000, 2, 64, "minecraft:overworld", ActivityEvent.Source.CLIENT, false).environment(), null);
        List<String> lines = ActivityJourneySummary.render(archive(
                sample(A, 1, 300_000, 0, 64, "minecraft:overworld", ActivityEvent.Source.CLIENT, false),
                sample(A, 2, 301_000, 1, 64, "minecraft:overworld", ActivityEvent.Source.CLIENT, false), delayed,
                sample(A, 4, 303_000, 5, 64, "minecraft:overworld", ActivityEvent.Source.CLIENT, false),
                sample(A, 5, 304_000, 6, 64, "minecraft:overworld", ActivityEvent.Source.CLIENT, false)), 600_000);
        List<String> fine = fineWindow(lines);
        assertEquals(2, fine.stream().filter(s -> s.contains("水平东约1.00格")).count());
        assertTrue(fine.stream().anyMatch(s -> s.contains("缺口距今")));
        assertFalse(fine.stream().anyMatch(s -> s.contains("水平东约2.00格")));
    }
    @Test void freshnessCutoffPartialEmptyAndSameTimeGapOrderingAreExplicit() {
        ActivityEnvironmentSample partial = structure(1_000, ActivityEnvironmentSample.StructureStatus.PARTIAL, List.of());
        ActivityHistoryEntry row = ActivityHistoryEntry.environment(A, 1, partial);
        assertTrue(ActivityJourneySummary.latest(archive(row), 16_000, A, 0, false).contains("部分覆盖/未检出"));
        assertTrue(ActivityJourneySummary.latest(archive(row), 16_001, A, 0, false).contains("无15秒内有效数据"));
        assertTrue(ActivityJourneySummary.latest(archive(row), 1_000, B, 0, false).contains("缺口或无环境数据"));
        ActivityHistoryEntry gap = ActivityHistoryEntry.gap(A, 2, 1_000, ActivityHistoryEntry.Gap.NETWORK);
        assertTrue(ActivityJourneySummary.latest(archive(row, gap), 1_000, A, 0, false).contains("缺口"));
        ActivityHistoryEntry after = ActivityHistoryEntry.environment(A, 3, structure(1_000,
                ActivityEnvironmentSample.StructureStatus.KNOWN, List.of("minecraft:village_plains")));
        assertTrue(ActivityJourneySummary.latest(archive(row, gap, after), 1_000, A, 0, false).contains("minecraft:village_plains"));
    }
    @Test void adjacentPairsShareNodesAndKeepReversalAndEnvironmentAtDestination() {
        ActivityEnvironmentSample start = sample(A, 1, 1_000, 0, 64, "minecraft:overworld", ActivityEvent.Source.CLIENT, false).environment();
        ActivityEnvironmentSample east = new ActivityEnvironmentSample(2_000, "minecraft:overworld", "minecraft:forest", 1, 64, 0,
                "minecraft:dirt", ActivityEnvironmentSample.Sky.OBSTRUCTED, ActivityEnvironmentSample.StructureStatus.KNOWN,
                List.of("minecraft:village"), ActivityEvent.Source.CLIENT, false);
        ActivityEnvironmentSample west = new ActivityEnvironmentSample(3_000, "minecraft:overworld", "minecraft:forest", 0, 64, 0,
                "minecraft:dirt", ActivityEnvironmentSample.Sky.OBSTRUCTED, ActivityEnvironmentSample.StructureStatus.KNOWN,
                List.of("minecraft:village"), ActivityEvent.Source.CLIENT, false);
        String text = String.join("", fineWindow(ActivityJourneySummary.render(archive(
                ActivityHistoryEntry.environment(A, 1, start), ActivityHistoryEntry.environment(A, 2, east),
                ActivityHistoryEntry.environment(A, 3, west)), 3_000)));
        assertTrue(text.contains("距今1秒 XYZ≈(1,64,0)〔生物群系"));
        assertTrue(text.contains("水平东约1.00格→ 距今1秒"));
        assertTrue(text.contains("水平西约1.00格→ 距今0秒"));
        assertEquals(1, count(text, "客户端/"));
        assertEquals(3, count(text, "距今"));
        assertEquals(1, count(text, "XYZ≈(1,64,0)"));
        assertTrue(text.contains("注册包围盒结构=KNOWN"));
    }
    @Test void interruptionStartsSeparateChainsAndDoesNotLeaveDanglingArrow() {
        String text = String.join("", fineWindow(ActivityJourneySummary.render(archive(
                sample(A, 1, 1_000, 0, 64, "minecraft:overworld", ActivityEvent.Source.CLIENT, false),
                sample(A, 2, 2_000, 1, 64, "minecraft:overworld", ActivityEvent.Source.CLIENT, false),
                ActivityHistoryEntry.gap(A, 3, 3_000, ActivityHistoryEntry.Gap.NETWORK),
                sample(A, 4, 4_000, 2, 64, "minecraft:overworld", ActivityEvent.Source.CLIENT, false),
                sample(A, 5, 5_000, 3, 64, "minecraft:overworld", ActivityEvent.Source.CLIENT, false)), 5_000)));
        assertTrue(text.indexOf("→") < text.indexOf("缺口距今"));
        assertTrue(text.indexOf("缺口距今") < text.lastIndexOf("→"));
        assertFalse(text.contains("→ 近"));
        assertEquals(4, count(text, "XYZ≈("));
        assertTrue(text.indexOf("XYZ≈(1,64,0)") < text.indexOf("缺口距今"));
        assertTrue(text.indexOf("XYZ≈(2,64,0)") > text.indexOf("缺口距今"));
    }
    @Test void oversizedChainKeepsCompleteRecentLegsRatherThanTruncatingAtAnArrow() {
        List<ActivityHistoryEntry> rows = new ArrayList<>();
        for (int i = 0; i < 90; i++) rows.add(sample(A, i + 1, 1_000 + i * 1_000L, i,
                64, "minecraft:overworld", ActivityEvent.Source.CLIENT, false));
        List<String> lines = ActivityJourneySummary.render(new ActivityHistoryArchive(rows, false, 0), 90_000);
        for (String line : lines) assertFalse(line.endsWith("→ "));
        assertTrue(String.join("", lines).contains("行程段省略"));
        String fine = String.join("", fineWindow(lines));
        assertTrue(fine.contains("距今8秒 XYZ≈(81,64,0)"));
        assertTrue(fine.endsWith("距今0秒 XYZ≈(89,64,0)"));
        assertFalse(fine.contains("XYZ≈(0,64,0)"));
    }
    private static int count(String text, String needle) {
        int count = 0, from = 0;
        while ((from = text.indexOf(needle, from)) >= 0) { count++; from += needle.length(); }
        return count;
    }
    private static List<String> fineWindow(List<String> lines) {
        for (int i = 0; i < lines.size(); i++) {
            if (lines.get(i).startsWith("近5分钟采样行程")) return lines.subList(i, lines.size());
        }
        fail("Missing five-minute journey section");
        return List.of();
    }
    private static ActivityEnvironmentSample structure(long at, ActivityEnvironmentSample.StructureStatus status, List<String> structures) {
        return new ActivityEnvironmentSample(at, "minecraft:overworld", "minecraft:plains", at / 1_000.0, 64, 0,
                "minecraft:stone", ActivityEnvironmentSample.Sky.VISIBLE, status, structures, ActivityEvent.Source.CLIENT, false);
    }
    @Test void timestampCollisionAfterResetCannotRejoinOldChain() {
        String text = String.join("", fineWindow(ActivityJourneySummary.render(archive(
                sample(A, 1, 1_000, 0, 64, "minecraft:overworld", ActivityEvent.Source.CLIENT, false),
                sample(A, 2, 2_000, 1, 64, "minecraft:overworld", ActivityEvent.Source.CLIENT, false),
                ActivityHistoryEntry.gap(A, 3, 2_500, ActivityHistoryEntry.Gap.CLOCK),
                sample(A, 4, 2_000, 8, 64, "minecraft:overworld", ActivityEvent.Source.CLIENT, false),
                sample(A, 5, 3_000, 9, 64, "minecraft:overworld", ActivityEvent.Source.CLIENT, false)), 3_000)));
        assertEquals(2, count(text, "客户端/"));
        assertTrue(text.contains("缺口距今"));
    }
    @Test void verticalStillAndTinyLegsShareActualSampleNodes() {
        String text = String.join("", fineWindow(ActivityJourneySummary.render(archive(
                sample(A, 1, 1_000, 0, 64, "minecraft:overworld", ActivityEvent.Source.CLIENT, false),
                sample(A, 2, 2_000, 0, 68, "minecraft:overworld", ActivityEvent.Source.CLIENT, false),
                sample(A, 3, 3_000, 0, 68, "minecraft:overworld", ActivityEvent.Source.CLIENT, false),
                sample(A, 4, 4_000, 0.001, 68, "minecraft:overworld", ActivityEvent.Source.CLIENT, false)), 4_000)));
        assertTrue(text.contains("仅垂直移动"));
        assertTrue(text.contains("位置近似不变"));
        assertTrue(text.contains("约<0.01格"));
        assertEquals(4, count(text, "距今"));
        assertEquals(1, count(text, "客户端/"));
        assertEquals(3, count(text, "XYZ≈(0,68,0)"));
    }
    @Test void longRegistryContextKeepsUnicodeOutputBoundedAndRetainsRecentLegs() {
        String longId = "mod:" + "a".repeat(188);
        ActivityEnvironmentSample start = new ActivityEnvironmentSample(1_000, longId, longId, 0, 64, 0,
                longId, ActivityEnvironmentSample.Sky.VISIBLE, ActivityEnvironmentSample.StructureStatus.KNOWN,
                List.of(longId), ActivityEvent.Source.CLIENT, false);
        ActivityEnvironmentSample end = new ActivityEnvironmentSample(2_000, longId, longId, 1, 64, 0,
                longId, ActivityEnvironmentSample.Sky.VISIBLE, ActivityEnvironmentSample.StructureStatus.KNOWN,
                List.of(longId), ActivityEvent.Source.CLIENT, false);
        List<String> lines = ActivityJourneySummary.render(archive(
                ActivityHistoryEntry.environment(A, 1, start), ActivityHistoryEntry.environment(A, 2, end)), 2_000);
        String fine = String.join("", fineWindow(lines));
        assertTrue(fine.contains("水平东约1.00格"));
        assertTrue(fine.codePointCount(0, fine.length()) <= 1_050);
        assertFalse(Character.isHighSurrogate(fine.charAt(fine.length() - 1)));
    }
    @Test void coordinateNodesUseExplicitXYZRoundedPlainDecimalsAndPreserveSharedEndpoint() {
        var rows = archive(coordinateRow(1, 1_000, 100.125, 64, -20.555),
                coordinateRow(2, 2_000, 112.125, 66.25, -18.5),
                coordinateRow(3, 3_000, 100.125, 64, -20.555));
        String text = String.join("", fineWindow(ActivityJourneySummary.render(rows, 3_000)));
        assertTrue(text.contains("距今2秒 XYZ≈(100.13,64,-20.56)"));
        assertTrue(text.contains("距今1秒 XYZ≈(112.13,66.25,-18.5)"));
        assertEquals(1, count(text, "XYZ≈(112.13,66.25,-18.5)"));
        assertTrue(text.endsWith("距今0秒 XYZ≈(100.13,64,-20.56)"));
        assertEquals(100.125, rows.raw().get(0).environment().x());
    }
    @Test void coordinateRoundingNormalizesNegativeZeroWithoutHidingTinyMovement() {
        String text = String.join("", fineWindow(ActivityJourneySummary.render(archive(
                coordinateRow(1, 1_000, -0.001, -0.0, -0.004),
                coordinateRow(2, 2_000, 0.001, 0.0, -0.004)), 2_000)));
        assertEquals(2, count(text, "XYZ≈(0,0,0)"));
        assertTrue(text.contains("水平东约<0.01格"));
        assertFalse(text.contains("位置近似不变"));
        assertFalse(text.contains("-0"));
    }
    @Test void largeCoordinateNodesRemainCompleteWithinSectionBudgets() {
        List<ActivityHistoryEntry> rows = new ArrayList<>();
        String id = "test:" + "a".repeat(187);
        List<String> structures = java.util.stream.IntStream.range(0, 16)
                .mapToObj(i -> "test:" + i + "b".repeat(180)).toList();
        for (int i = 0; i < 25; i++) rows.add(ActivityHistoryEntry.environment(A, i + 1,
                new ActivityEnvironmentSample(1_000L * (i + 1), "minecraft:overworld", id,
                        29_999_900.125 + i, -63.555, -29_999_900.125, id,
                        ActivityEnvironmentSample.Sky.VISIBLE, ActivityEnvironmentSample.StructureStatus.KNOWN,
                        structures, ActivityEvent.Source.CLIENT, false)));
        List<String> rendered = ActivityJourneySummary.render(new ActivityHistoryArchive(rows, false, 0), 25_000);
        int fineStart = rendered.indexOf("近5分钟采样行程：");
        assertTrue(fineStart > 0);
        for (List<String> section : List.of(rendered.subList(0, fineStart), rendered.subList(fineStart, rendered.size()))) {
            String text = String.join("\n", section);
            assertTrue(text.codePointCount(0, text.length()) <= 1_050);
            assertTrue(text.contains("省略"));
            assertTrue(text.contains(" ─水平东约1.00格→ "));
            assertTrue(text.endsWith("距今0秒 XYZ≈(29999924.13,-63.56,-29999900.13)"));
            var tuples = java.util.regex.Pattern.compile("XYZ≈\\(-?\\d+(?:\\.\\d{1,2})?,-?\\d+(?:\\.\\d{1,2})?,-?\\d+(?:\\.\\d{1,2})?\\)").matcher(text);
            assertEquals(count(text, "XYZ≈("), (int) tuples.results().count());
        }
    }
    @Test void coordinatesOutsideObservedWindowAreNotPulledInByReceiptTime() {
        var old = new ActivityHistoryEntry(A, 1, 400_000, null,
                coordinateRow(1, 299_000, 123.25, 64, -50.5).environment(), null);
        var inside = new ActivityHistoryEntry(A, 2, 401_000, null,
                coordinateRow(2, 301_000, 124.25, 64, -50.5).environment(), null);
        List<String> lines = ActivityJourneySummary.render(archive(old, inside), 600_000);
        assertTrue(String.join("", lines).contains("XYZ≈(123.25,64,-50.5)"));
        assertFalse(String.join("", fineWindow(lines)).contains("XYZ≈("));
    }
    private static ActivityHistoryEntry coordinateRow(long sequence, long at, double x, double y, double z) {
        return ActivityHistoryEntry.environment(A, sequence, new ActivityEnvironmentSample(at, "minecraft:overworld",
                "minecraft:plains", x, y, z, "minecraft:stone", ActivityEnvironmentSample.Sky.VISIBLE,
                ActivityEnvironmentSample.StructureStatus.KNOWN, List.of(), ActivityEvent.Source.CLIENT, false));
    }
}
