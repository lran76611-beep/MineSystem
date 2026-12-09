package com.minesystem.activity;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class ActivityHistorySummaryTest {
    private static final UUID SESSION = UUID.fromString("00000000-0000-0000-0000-000000000001");

    @Test
    void rendersConciseInformationOnlyWindowsWithSampleCoordinates() {
        ActivityHistory history = new ActivityHistory(ActivityHistoryArchive.empty());
        history.append(ActivityHistoryEntry.event(SESSION, 1,
                new ActivityEvent(ActivityEvent.Kind.KILL, "minecraft:zombie", 1_000, 1_000, 0, 1, ActivityEvent.Source.SERVER)));
        history.append(ActivityHistoryEntry.event(SESSION, 2,
                new ActivityEvent(ActivityEvent.Kind.BREAK, "minecraft:stone", 1_800_000, 1_800_000, 3, 2, ActivityEvent.Source.SERVER)));
        history.append(ActivityHistoryEntry.environment(SESSION, 3, sample(1_000, 12345)));
        history.append(ActivityHistoryEntry.environment(SESSION, 4, sample(5_000, 12346)));
        String text = ActivityHistorySummary.render(history, 1_800_000, true, true, false);
        assertTrue(text.contains("近30分钟事件\n"));
        assertTrue(text.contains("近5分钟事件（30分钟子集）"));
        assertFalse(text.contains("近30分钟（30分钟子集）"));
        assertTrue(text.contains("附近实体死亡观察") && text.contains("次数=1"));
        assertTrue(text.contains("服务端") && text.contains("方块破坏"));
        assertFalse(text.contains("不证明") || text.contains("不等于") || text.contains("不表示"));
        assertTrue(text.contains("XYZ≈(12345,64,0)") && text.contains("XYZ≈(12346,64,0)"));
        assertTrue(text.codePointCount(0, text.length()) < 2_000);
        assertTrue(text.codePointCount(0, text.length()) <= ActivityHistorySummary.MAX_CODE_POINTS);
    }

    @Test
    void longTypeTablesShowOmissionAndCoverage() {
        ActivityHistory history = new ActivityHistory(ActivityHistoryArchive.empty());
        for (int i = 1; i <= ActivityIntervalSummary.MAX_EVENT_TYPES + 20; i++) {
            String subject = "mod:" + i + "_" + "x".repeat(170);
            history.append(ActivityHistoryEntry.event(SESSION, i,
                    new ActivityEvent(ActivityEvent.Kind.PICKUP, subject, i, i, 1, 1, ActivityEvent.Source.CLIENT)));
        }
        String text = ActivityHistorySummary.render(history, 2_000, false, false, false);
        assertTrue(text.contains("省略"));
        assertTrue(text.contains("覆盖"));
        assertTrue(text.codePointCount(0, text.length()) <= ActivityHistorySummary.MAX_CODE_POINTS);
        assertFalse(Character.isHighSurrogate(text.charAt(text.length() - 1)));
    }

    @Test
    void emptyWindowsAndAvailabilityAreFactual() {
        String text = ActivityHistorySummary.render(new ActivityHistory(ActivityHistoryArchive.empty()), 0, false, false, false);
        assertTrue(text.contains("事件通道=不可用"));
        assertTrue(text.contains("保存=未确认"));
        assertFalse(text.contains("没有活动") || text.contains("不表示"));
    }

    @Test
    void printsRepresentativePromptExamples() {
        long now = 1_000_000;
        ActivityHistory fresh = new ActivityHistory(ActivityHistoryArchive.empty());
        fresh.append(ActivityHistoryEntry.environment(SESSION, 1, representative(980_000, 0, ActivityEnvironmentSample.StructureStatus.KNOWN, List.of("minecraft:village"))));
        fresh.append(ActivityHistoryEntry.environment(SESSION, 2, representative(990_000, 12, ActivityEnvironmentSample.StructureStatus.KNOWN, List.of("minecraft:village"))));
        fresh.append(ActivityHistoryEntry.environment(SESSION, 3, representative(995_000, 0, ActivityEnvironmentSample.StructureStatus.KNOWN, List.of("minecraft:village"))));
        ActivityHistorySummary.CurrentContext current = new ActivityHistorySummary.CurrentContext(SESSION, 970_000, false);
        String freshText = ActivityHistorySummary.render(fresh, now, true, true, true, current);
        assertTrue(freshText.contains("最新样本 5.0秒"));
        assertTrue(freshText.contains("minecraft:village"));
        assertTrue(freshText.contains("水平东"));
        assertTrue(freshText.contains("水平西"));
        assertTrue(freshText.codePointCount(0, freshText.length()) < 600);
        for (String excluded : List.of("不证明", "不等于", "不表示", "不授予", "不能据此", "不推断",
                "平均水平速度", "净Δ", "环境覆盖", "连续采样转移")) assertFalse(freshText.contains(excluded), excluded);
        printExample("ACTIVITY113_EXAMPLE_FRESH", freshText);
        ActivityHistory structureHistory = new ActivityHistory(ActivityHistoryArchive.empty());
        structureHistory.append(ActivityHistoryEntry.environment(SESSION, 1, representative(980_000, 0, ActivityEnvironmentSample.StructureStatus.KNOWN, List.of())));
        structureHistory.append(ActivityHistoryEntry.environment(SESSION, 2, representative(990_000, 10, ActivityEnvironmentSample.StructureStatus.KNOWN, List.of("minecraft:village"))));
        structureHistory.append(ActivityHistoryEntry.environment(SESSION, 3, representative(995_000, 0, ActivityEnvironmentSample.StructureStatus.KNOWN, List.of())));
        String structureText = ActivityHistorySummary.render(structureHistory, now, true, true, true, current);
        assertTrue(structureText.contains("KNOWN{未检出}→KNOWN{minecraft:village}"));
        assertTrue(structureText.contains("KNOWN{minecraft:village}→KNOWN{未检出}"));
        printExample("ACTIVITY113_EXAMPLE_STRUCTURE", structureText);

        ActivityHistory unknown = new ActivityHistory(ActivityHistoryArchive.empty());
        unknown.append(ActivityHistoryEntry.environment(SESSION, 1, representative(980_000, 0, ActivityEnvironmentSample.StructureStatus.KNOWN, List.of("minecraft:village"))));
        unknown.append(ActivityHistoryEntry.environment(SESSION, 2, new ActivityEnvironmentSample(995_000, "minecraft:overworld", "minecraft:plains", 0, 64, 0,
                "minecraft:stone", ActivityEnvironmentSample.Sky.UNKNOWN, ActivityEnvironmentSample.StructureStatus.UNKNOWN, List.of(), ActivityEvent.Source.CLIENT, false)));
        String unknownText = ActivityHistorySummary.render(unknown, now, true, true, false, current);
        assertTrue(unknownText.contains("结构=未知"));
        printExample("ACTIVITY113_EXAMPLE_UNKNOWN", unknownText);

        ActivityHistory gap = new ActivityHistory(ActivityHistoryArchive.empty());
        gap.append(ActivityHistoryEntry.environment(SESSION, 1, representative(980_000, 0, ActivityEnvironmentSample.StructureStatus.PARTIAL, List.of())));
        gap.append(ActivityHistoryEntry.gap(SESSION, 2, 995_000, ActivityHistoryEntry.Gap.NETWORK));
        String gapText = ActivityHistorySummary.render(gap, now, true, true, false, current);
        assertTrue(gapText.contains("最新样本：缺口"));
        assertTrue(gapText.contains("缺口距今"));
        printExample("ACTIVITY113_EXAMPLE_GAP", gapText);
        ActivityHistory chainGap = new ActivityHistory(ActivityHistoryArchive.empty());
        chainGap.append(ActivityHistoryEntry.environment(SESSION, 1, representative(970_000, 0, ActivityEnvironmentSample.StructureStatus.KNOWN, List.of())));
        chainGap.append(ActivityHistoryEntry.environment(SESSION, 2, representative(975_000, 5, ActivityEnvironmentSample.StructureStatus.KNOWN, List.of())));
        chainGap.append(ActivityHistoryEntry.gap(SESSION, 3, 980_000, ActivityHistoryEntry.Gap.NETWORK));
        chainGap.append(ActivityHistoryEntry.environment(SESSION, 4, representative(985_000, 10, ActivityEnvironmentSample.StructureStatus.PARTIAL, List.of())));
        chainGap.append(ActivityHistoryEntry.environment(SESSION, 5, representative(990_000, 15, ActivityEnvironmentSample.StructureStatus.PARTIAL, List.of())));
        String chainGapText = ActivityHistorySummary.render(chainGap, now, true, true, false, current);
        assertTrue(chainGapText.contains("缺口距今"));
        assertTrue(chainGapText.contains("→ 距今"));
        printExample("ACTIVITY113_EXAMPLE_CHAIN_GAP", chainGapText);
        ActivityHistory coordinates = new ActivityHistory(ActivityHistoryArchive.empty());
        double[][] points = {{100.25, 64, -20.5}, {112.25, 66, -20.5}, {112.25, 66, -8.5}};
        long[] times = {980_000, 990_000, 995_000};
        for (int i = 0; i < points.length; i++) coordinates.append(ActivityHistoryEntry.environment(SESSION, i + 1,
                new ActivityEnvironmentSample(times[i], "minecraft:overworld", "minecraft:plains",
                        points[i][0], points[i][1], points[i][2], "minecraft:stone", ActivityEnvironmentSample.Sky.VISIBLE,
                        ActivityEnvironmentSample.StructureStatus.KNOWN, List.of(), ActivityEvent.Source.CLIENT, false)));
        String coordinateText = ActivityHistorySummary.render(coordinates, now, true, true, true, current);
        assertTrue(coordinateText.contains("XYZ≈(100.25,64,-20.5)"));
        assertTrue(coordinateText.contains("XYZ≈(112.25,66,-8.5)"));
        printExample("ACTIVITY113_EXAMPLE_COORDINATES", coordinateText);
    }
    private static void printExample(String marker, String text) {
        System.out.println(marker + "_BEGIN");
        System.out.println(text);
        System.out.println(marker + "_END");
    }
    private static ActivityEnvironmentSample representative(long at, double x, ActivityEnvironmentSample.StructureStatus status, List<String> structures) {
        return new ActivityEnvironmentSample(at, "minecraft:overworld", "minecraft:plains", x, 64, 0, "minecraft:stone",
                ActivityEnvironmentSample.Sky.VISIBLE, status, structures, ActivityEvent.Source.CLIENT, false);
    }
    private static ActivityEnvironmentSample sample(long at, double x) {
        return new ActivityEnvironmentSample(at, "minecraft:overworld", "minecraft:plains", x, 64, 0, "minecraft:stone",
                ActivityEnvironmentSample.Sky.VISIBLE, ActivityEnvironmentSample.StructureStatus.PARTIAL,
                List.of(), ActivityEvent.Source.CLIENT, false);
    }
    @Test
    void essentialCoverageAndBothJourneysSurviveLongEnvironmentAndEventTables() {
        List<ActivityHistoryEntry> rows = new ArrayList<>();
        for (int i = 0; i < 90; i++) {
            long at = 100_000 + i * 1_000L;
            ActivityEnvironmentSample env = new ActivityEnvironmentSample(at, "minecraft:overworld",
                    "minecraft:biome" + (i % 7), i, 64, 0, "minecraft:block" + (i % 11),
                    ActivityEnvironmentSample.Sky.values()[i % ActivityEnvironmentSample.Sky.values().length],
                    ActivityEnvironmentSample.StructureStatus.values()[i % ActivityEnvironmentSample.StructureStatus.values().length],
                    ActivityEnvironmentSample.StructureStatus.values()[i % ActivityEnvironmentSample.StructureStatus.values().length] == ActivityEnvironmentSample.StructureStatus.UNKNOWN
                            ? List.of() : List.of("minecraft:structure" + (i % 9)), ActivityEvent.Source.CLIENT, false);
            rows.add(ActivityHistoryEntry.environment(SESSION, i + 1, env));
            rows.add(ActivityHistoryEntry.event(SESSION, 1_000 + i,
                    new ActivityEvent(ActivityEvent.Kind.PICKUP, "mod:item" + i, at, at, 1, 1, ActivityEvent.Source.CLIENT)));
        }
        ActivityHistory history = new ActivityHistory(new ActivityHistoryArchive(rows, true, 0));
        String text = ActivityHistorySummary.render(history, 190_000, true, true, false,
                new ActivityHistorySummary.CurrentContext(SESSION, 0, false));
        assertTrue(text.contains("最新样本 "));
        assertTrue(text.contains("近30分钟采样行程"));
        assertTrue(text.contains("近5分钟采样行程"));
        assertTrue(text.contains("覆盖不完整"));
        assertTrue(text.contains("省略"));
        assertTrue(text.codePointCount(0, text.length()) <= ActivityHistorySummary.MAX_CODE_POINTS);
    }
    @Test void eventUnitsAndSaturatedLowerBoundsRemainExplicit() {
        ActivityHistory history = new ActivityHistory(ActivityHistoryArchive.empty());
        long sequence = 0;
        for (ActivityEvent.Kind kind : ActivityEvent.Kind.values()) {
            history.append(ActivityHistoryEntry.event(SESSION, ++sequence,
                    new ActivityEvent(kind, "test:" + kind.name().toLowerCase(java.util.Locale.ROOT),
                            1_000, 1_000, ActivityEvent.MAX_COUNT, 7, ActivityEvent.Source.SERVER)));
        }
        String text = ActivityHistorySummary.render(history, 1_000, true, true, true);
        for (String label : List.of("附近实体死亡观察 test:kill", "受伤观察 test:hurt", "成功打开观察 test:open", "死亡观察 test:death"))
            assertTrue(text.contains(label + "：次数=7"));
        assertTrue(text.contains("探索采样 test:explore：毫秒=≥" + ActivityEvent.MAX_COUNT));
        assertTrue(text.contains("拾取观察 test:pickup：数量=≥" + ActivityEvent.MAX_COUNT + "，次数=7"));
        assertFalse(text.contains("玩家击杀") || text.contains("精确伤害") || text.contains("当前库存"));
    }
}
