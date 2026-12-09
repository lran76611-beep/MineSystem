package com.minesystem.activity;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ActivityTimelineTest {
    private static final long NOW = 50_000_000L;
    private static final long MIN = 60_000L;
    private static final UUID SESSION = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final ActivityTimeline.Status OK = new ActivityTimeline.Status(true, true, false);

    private final List<ActivityHistoryEntry> rows = new ArrayList<>();
    private long sequence = 1;

    private void sample(long at, String biome, double x, double y, double z, List<String> structures) {
        rows.add(ActivityHistoryEntry.environment(SESSION, sequence++, new ActivityEnvironmentSample(at,
                "minecraft:overworld", biome, x, y, z, "minecraft:stone", ActivityEnvironmentSample.Sky.VISIBLE,
                structures.isEmpty() ? ActivityEnvironmentSample.StructureStatus.UNKNOWN
                        : ActivityEnvironmentSample.StructureStatus.KNOWN,
                structures, ActivityEvent.Source.SERVER, false)));
    }

    /** Samples every 5 s from {@code from} to {@code to}, moving linearly. */
    private void walk(long from, long to, String biome, double x0, double z0, double x1, double z1) {
        for (long t = from; t <= to; t += 5_000) {
            double f = to == from ? 1 : (double) (t - from) / (to - from);
            sample(t, biome, x0 + (x1 - x0) * f, 64, z0 + (z1 - z0) * f, List.of());
        }
    }

    private void event(ActivityEvent.Kind kind, String subject, long at, long amount, ActivityEvent.Source source) {
        rows.add(ActivityHistoryEntry.event(SESSION, sequence++, new ActivityEvent(kind, subject, at, at, amount, 1, source)));
    }

    private String render() {
        return render(OK);
    }

    private String render(ActivityTimeline.Status status) {
        rows.sort(ActivityHistoryArchive.deterministicOrder());
        return ActivityTimeline.render(new ActivityHistoryArchive(List.copyOf(rows), false, 0), NOW, status, ActivityTimeline.IDS);
    }

    @Test void segmentsFollowBiomeChangesWithPositionsDirectionAndEvents() {
        walk(NOW - 20 * MIN, NOW - 12 * MIN, "minecraft:forest", 0, 0, 0, 0);
        walk(NOW - 12 * MIN + 5_000, NOW, "minecraft:plains", 0, 0, 100, -100);
        event(ActivityEvent.Kind.BREAK, "minecraft:oak_log", NOW - 15 * MIN, 14, ActivityEvent.Source.SERVER);
        event(ActivityEvent.Kind.PICKUP, "minecraft:oak_log", NOW - 15 * MIN, 14, ActivityEvent.Source.SERVER);
        event(ActivityEvent.Kind.KILL, "minecraft:zombie", NOW - MIN, 1, ActivityEvent.Source.SERVER);
        String text = render();
        assertTrue(text.startsWith(ActivityTimeline.RECENT_HEADER), text);
        assertTrue(text.contains("- 20–12 分钟前 · 主世界 · minecraft:forest｜(0, 64, 0) 附近，基本没有移动"), text);
        assertTrue(text.contains("  破坏 minecraft:oak_log ×14；捡起 minecraft:oak_log ×14"), text);
        assertTrue(text.contains("- 11 分钟前到现在 · 主世界 · minecraft:plains｜(0, 64, 0) → (100, 64, -100)，向东北直线约 141 格"), text);
        assertTrue(text.contains("  击杀 minecraft:zombie"), text);
        assertTrue(text.indexOf("forest") < text.indexOf("plains"), "oldest first");
        assertFalse(text.contains("数据说明"), "no note while every channel is fine");
        assertFalse(text.contains(ActivityTimeline.OLDER_HEADER));
    }

    @Test void aPauseLongerThanFifteenSecondsStartsANewSegment() {
        walk(NOW - 10 * MIN, NOW - 9 * MIN, "minecraft:plains", 0, 0, 0, 0);
        walk(NOW - 5 * MIN, NOW - 4 * MIN, "minecraft:plains", 0, 0, 0, 30);
        String text = render();
        assertEquals(2, text.lines().filter(l -> l.startsWith("- ")).count(), text);
        assertTrue(text.contains("向南直线约 30 格"), text);
    }

    @Test void enteringAStructureIsASegmentAndABriefBorderFlickerIsFoldedBack() {
        walk(NOW - 10 * MIN, NOW - 8 * MIN, "minecraft:plains", 0, 0, 0, 0);
        sample(NOW - 8 * MIN + 5_000, "minecraft:river", 0, 64, 0, List.of());
        walk(NOW - 8 * MIN + 10_000, NOW - 6 * MIN, "minecraft:plains", 0, 0, 0, 0);
        for (long t = NOW - 6 * MIN + 5_000; t <= NOW - 4 * MIN; t += 5_000)
            sample(t, "minecraft:plains", 10, 64, 10, List.of("minecraft:village_plains"));
        String text = render();
        assertFalse(text.contains("river"), "a 5 s brush past a river is not a place: " + text);
        assertEquals(2, text.lines().filter(l -> l.startsWith("- ")).count(), text);
        assertTrue(text.contains("在minecraft:village_plains范围内"), text);
    }

    @Test void shortBiomeFlickerIsNotFoldedAcrossSampleDiscontinuity() {
        long start = NOW - MIN;
        sample(start, "minecraft:plains", 0, 64, 0, List.of());
        rows.add(ActivityHistoryEntry.environment(SESSION, sequence++, new ActivityEnvironmentSample(start + 5_000,
                "minecraft:overworld", "minecraft:river", 0, 64, 0, "minecraft:stone",
                ActivityEnvironmentSample.Sky.VISIBLE, ActivityEnvironmentSample.StructureStatus.UNKNOWN,
                List.of(), ActivityEvent.Source.SERVER, true)));
        sample(start + 10_000, "minecraft:plains", 1, 64, 0, List.of());

        String text = render();
        assertTrue(text.contains("minecraft:river"), text);
        assertEquals(3, text.lines().filter(line -> line.startsWith("- ")).count(), text);
    }

    @Test void ascentAndCoverAreFactsNotGuesses() {
        for (long t = NOW - 3 * MIN; t <= NOW; t += 5_000) {
            double y = 12 + (t - (NOW - 3 * MIN)) / 5_000.0;
            rows.add(ActivityHistoryEntry.environment(SESSION, sequence++, new ActivityEnvironmentSample(t,
                    "minecraft:overworld", "minecraft:dripstone_caves", 0, y, 0, "minecraft:stone",
                    ActivityEnvironmentSample.Sky.OBSTRUCTED, ActivityEnvironmentSample.StructureStatus.UNKNOWN,
                    List.of(), ActivityEvent.Source.SERVER, false)));
        }
        String text = render();
        assertTrue(text.contains("上升 36 格"), text);
        assertTrue(text.contains("头顶多数时候有遮挡"), text);
        assertFalse(text.contains("矿") || text.contains("探索"), "no reading of intent: " + text);
    }

    @Test void clientKillsAreNearbyDeathsAndSaturatedCountsSayAtLeast() {
        walk(NOW - MIN, NOW, "minecraft:plains", 0, 0, 0, 0);
        event(ActivityEvent.Kind.KILL, "minecraft:skeleton", NOW - 30_000, 1, ActivityEvent.Source.CLIENT);
        event(ActivityEvent.Kind.BREAK, "minecraft:stone", NOW - 20_000, ActivityEvent.MAX_COUNT, ActivityEvent.Source.SERVER);
        event(ActivityEvent.Kind.EXPLORE, "minecraft:plains", NOW - 20_000, 1, ActivityEvent.Source.CLIENT);
        String text = render(new ActivityTimeline.Status(false, true, false));
        assertTrue(text.contains("附近有 minecraft:skeleton 死亡"), text);
        assertTrue(text.contains("破坏 minecraft:stone ×≥1000000000"), text);
        assertTrue(text.contains("（数据说明：没有服务端事件通道"), text);
        assertFalse(text.contains("EXPLORE") || text.contains("explore"), text);
    }

    @Test void eventsInAnInterruptionGapAreNotAttributedToThePreviousPlace() {
        long before = NOW - MIN;
        sample(before, "minecraft:plains", 0, 64, 0, List.of());
        rows.add(ActivityHistoryEntry.gap(SESSION, sequence++, before + 2_000, ActivityHistoryEntry.Gap.NETWORK));
        event(ActivityEvent.Kind.KILL, "minecraft:zombie", before + 3_000, 1, ActivityEvent.Source.SERVER);
        sample(before + 5_000, "minecraft:plains", 50, 64, 0, List.of());
        String text = render();
        assertTrue(text.contains("- 没有对应位置的事件"), text);
        assertTrue(text.contains("击杀 minecraft:zombie"), text);
        assertEquals(3, text.lines().filter(line -> line.startsWith("- ")).count(), text);
        assertTrue(text.contains("- 没有对应位置的事件\n  击杀 minecraft:zombie"), text);
    }


    @Test void olderActivityIsOnlySummedUp() {
        walk(NOW - 2 * 60 * MIN, NOW - 2 * 60 * MIN + MIN, "minecraft:desert", 0, 0, 0, 0);
        walk(NOW - 60 * MIN, NOW - 59 * MIN, "minecraft:plains", 0, 0, 0, 0);
        event(ActivityEvent.Kind.CRAFT, "minecraft:crafting_table", NOW - 59 * MIN, 1, ActivityEvent.Source.SERVER);
        event(ActivityEvent.Kind.CRAFT, "minecraft:crafting_table", NOW - 100 * MIN, 1, ActivityEvent.Source.SERVER);
        String text = render();
        assertTrue(text.contains("（这段时间没有记录）"), text);
        assertTrue(text.contains(ActivityTimeline.OLDER_HEADER), text);
        assertTrue(text.contains("去过（从早到晚）：主世界 · minecraft:desert → 主世界 · minecraft:plains"), text);
        assertTrue(text.contains("事件合计：合成 minecraft:crafting_table ×2"), text);
    }

    @Test void gapsAndPauseAreStatedOnce() {
        walk(NOW - 2 * MIN, NOW - MIN, "minecraft:plains", 0, 0, 0, 0);
        rows.add(ActivityHistoryEntry.gap(SESSION, sequence++, NOW - MIN + 2_000, ActivityHistoryEntry.Gap.NETWORK));
        walk(NOW - MIN + 5_000, NOW, "minecraft:plains", 0, 0, 0, 0);
        String text = render(new ActivityTimeline.Status(true, true, true));
        assertTrue(text.contains("（数据说明：观察目前暂停；记录有中断或不完整）"), text);
        assertEquals(2, text.lines().filter(l -> l.startsWith("- ")).count(), "a gap cuts the segment: " + text);
    }

    @Test void fitDropsOlderThenOldestSegmentsThenCuts() {
        for (int i = 0; i < 10; i++) {
            String biome = i % 2 == 0 ? "minecraft:plains" : "minecraft:forest";
            walk(NOW - (29 - 2L * i) * MIN, NOW - (28 - 2L * i) * MIN, biome, i * 40, 0, i * 40 + 30, 0);
        }
        walk(NOW - 2 * 60 * MIN, NOW - 2 * 60 * MIN + MIN, "minecraft:desert", 0, 0, 0, 0);
        String text = render();
        assertTrue(text.contains(ActivityTimeline.OLDER_HEADER));
        int full = ActivityTimeline.codePoints(text);
        String noOlder = ActivityTimeline.fit(text, full - 1);
        assertFalse(noOlder.contains(ActivityTimeline.OLDER_HEADER));
        assertTrue(noOlder.contains("29–28 分钟前"), noOlder);

        String shorter = ActivityTimeline.fit(text, 400);
        assertTrue(ActivityTimeline.codePoints(shorter) <= 400, shorter);
        assertTrue(shorter.startsWith(ActivityTimeline.RECENT_HEADER), shorter);
        assertTrue(shorter.contains("段已省略）"), shorter);
        assertFalse(shorter.contains("29–28 分钟前"), "the oldest goes first: " + shorter);
        assertTrue(shorter.contains("11–10 分钟前"), "the newest stays: " + shorter);

        String one = ActivityTimeline.fit("## 最近的活动\n" + "😀".repeat(500), 100);
        assertEquals(100, ActivityTimeline.codePoints(one));
        assertTrue(one.endsWith("…（后续省略）"));
        assertEquals("", ActivityTimeline.fit(text, 10));
        assertEquals(text, ActivityTimeline.fit(text, full));
    }

    @Test void compassUsesMinecraftAxes() {
        assertEquals("北", ActivityTimeline.compass(0, -10));
        assertEquals("南", ActivityTimeline.compass(0, 10));
        assertEquals("东", ActivityTimeline.compass(10, 0));
        assertEquals("西北", ActivityTimeline.compass(-10, -10));
    }
}
