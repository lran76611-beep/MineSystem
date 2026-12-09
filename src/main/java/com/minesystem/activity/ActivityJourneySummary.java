package com.minesystem.activity;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Map;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/** Bounded ordered descriptions of actual sampled pairs; never interpolates an unsampled route. */
public final class ActivityJourneySummary {
    private static final long THIRTY_MINUTES = 1_800_000L;
    private static final long FIVE_MINUTES = 300_000L;
    private static final int MAX_COARSE = 6;
    private static final int MAX_FINE = 8;
    private ActivityJourneySummary() { }

    public static List<String> render(ActivityHistoryArchive archive, long now) {
        List<String> out = new ArrayList<>();
        append(out, archive, Math.max(0, now), THIRTY_MINUTES, "近30分钟", MAX_COARSE);
        append(out, archive, Math.max(0, now), FIVE_MINUTES, "近5分钟", MAX_FINE);
        return List.copyOf(out);
    }

    private static void append(List<String> out, ActivityHistoryArchive archive, long now, long window,
                               String title, int limit) {
        long from = now > window ? now - window : 0;
        // Keep sessions contiguous, and use sequence rather than wall time within each session.
        // Sorting by timestamps can otherwise move a rollback gap before its earlier samples.
        Map<UUID, Long> sessionStarts = new HashMap<>();
        archive.raw().stream().sorted(Comparator.comparingLong(ActivityHistoryEntry::sequence))
                .forEach(e -> sessionStarts.putIfAbsent(e.session(), e.recordedAt()));
        List<ActivityHistoryEntry> rows = archive.raw().stream()
                .filter(e -> e.environment() != null || e.gap() != null)
                .sorted(Comparator.comparingLong((ActivityHistoryEntry e) -> sessionStarts.get(e.session()))
                        .thenComparing(e -> e.session().toString())
                        .thenComparingLong(ActivityHistoryEntry::sequence))
                .toList();
        List<Segment> runs = new ArrayList<>();
        boolean mayJoin = false;
        ActivityHistoryEntry prior = null;
        for (ActivityHistoryEntry row : rows) {
            if (row.gap() != null) {
                if (row.recordedAt() >= from && row.recordedAt() <= now) addGap(runs, row.recordedAt(), "记录到采样中断");
                prior = null;
                mayJoin = false;
                continue;
            }
            ActivityEnvironmentSample b = row.environment();
            if (b.observedAt() < from || b.observedAt() > now || row.recordedAt() > now) {
                if (prior != null) addGap(runs, Math.min(now, row.recordedAt()), "存在窗口外或未来采样端点");
                prior = null;
                mayJoin = false;
                continue;
            }
            if (prior != null) {
                ActivityEnvironmentSample a = prior.environment();
                String problem = breakReason(prior, row, a, b);
                if (problem != null) { addGap(runs, b.observedAt(), problem); mayJoin = false; }
                else { addPair(runs, prior, row, now, mayJoin); mayJoin = true; }
            } else mayJoin = false;
            prior = b.discontinuity() ? null : row;
            if (b.discontinuity()) mayJoin = false;
        }
        boolean omitted = trimToSegmentLimit(runs, limit);
        omitted |= trimToOutputBudget(runs, now, 900);
        String header = title + "采样行程";
        List<String> section = new ArrayList<>();
        if (runs.isEmpty()) section.add(header + (omitted ? "：行程片段省略" : "：暂无连续采样对"));
        else {
            section.add(header + "：");
            if (omitted) section.add("较早行程段省略，保留较新实采段");
            for (Segment run : runs) section.add(run.render(now));
        }
        appendSection(out, section, title);
    }
    private static final int MAX_SECTION_CODE_POINTS = 1_050;
    private static void appendSection(List<String> out, List<String> section, String title) {
        int used = 0;
        String omission = title + "行程片段省略";
        int reserve = omission.codePointCount(0, omission.length()) + 1;
        for (String line : section) {
            int size = line.codePointCount(0, line.length()) + 1;
            if (used + size + reserve > MAX_SECTION_CODE_POINTS) {
                if (used + reserve <= MAX_SECTION_CODE_POINTS) out.add(omission);
                break;
            }
            out.add(line);
            used += size;
        }
    }

    private static final class Segment {
        final boolean gap;
        final long firstAt;
        long lastAt;
        long lastSequence;
        UUID lastSession;
        String reason;
        final List<String> edges = new ArrayList<>();
        final List<ActivityEnvironmentSample> samples = new ArrayList<>();
        Segment(long at, String reason) { gap = true; firstAt = lastAt = at; this.reason = reason; }
        Segment(ActivityHistoryEntry start, long now) {
            gap = false; firstAt = lastAt = start.environment().observedAt();
            lastSequence = start.sequence(); lastSession = start.session(); samples.add(start.environment());
        }
        String render(long now) {
            if (gap) return "缺口距今" + age(now, firstAt) + "秒（" + reason + "）";
            StringBuilder text = new StringBuilder(node(samples.get(0), "", true, now));
            for (int i = 0; i < edges.size(); i++) text.append(edges.get(i))
                    .append(node(samples.get(i + 1), changes(samples.get(i), samples.get(i + 1)), false, now));
            return text.toString();
        }
    }
    private static boolean trimToSegmentLimit(List<Segment> runs, int limit) {
        int count = runs.stream().mapToInt(r -> r.gap ? 1 : r.edges.size()).sum();
        boolean omitted = count > limit;
        while (count > limit && !runs.isEmpty()) {
            Segment first = runs.get(0);
            if (first.gap) { runs.remove(0); count--; }
            else if (!first.edges.isEmpty()) {
                first.edges.remove(0); first.samples.remove(0); count--;
                if (first.edges.isEmpty()) runs.remove(0);
            } else runs.remove(0);
        }
        return omitted;
    }
    private static boolean trimToOutputBudget(List<Segment> runs, long now, int maxCodePoints) {
        boolean omitted = false;
        while (runs.stream().mapToInt(r -> r.render(now).codePointCount(0, r.render(now).length())).sum() > maxCodePoints) {
            if (runs.isEmpty()) break;
            Segment first = runs.get(0);
            if (first.gap) runs.remove(0);
            else if (!first.edges.isEmpty()) {
                first.edges.remove(0); first.samples.remove(0);
                if (first.edges.isEmpty()) runs.remove(0);
            } else runs.remove(0);
            omitted = true;
        }
        return omitted;
    }

    private static String node(ActivityEnvironmentSample sample, String changes, boolean initial, long now) {
        StringBuilder text = new StringBuilder("距今").append(age(now, sample.observedAt())).append("秒 XYZ≈(")
                .append(coordinate(sample.x())).append(',').append(coordinate(sample.y())).append(',')
                .append(coordinate(sample.z())).append(')');
        if (initial) text.append("〔").append(sample.source() == ActivityEvent.Source.SERVER ? "服务端" : "客户端")
                .append("/").append(id(sample.dimension())).append("；")
                .append(id(sample.biome())).append("；脚下=").append(id(sample.footBlock()))
                .append("；天空=").append(sky(sample.sky())).append("；注册包围盒结构=").append(coverage(sample)).append("〕");
        if (!changes.isEmpty()) text.append("〔").append(changes).append("〕");
        return text.toString();
    }
    private static String coordinate(double value) {
        // Round only the display; preserve raw precision for movement and continuity checks.
        return java.math.BigDecimal.valueOf(value).setScale(2, java.math.RoundingMode.HALF_UP)
                .stripTrailingZeros().toPlainString();
    }
    private static String edge(ActivityEnvironmentSample a, ActivityEnvironmentSample b) {
        double dx = b.x() - a.x(), dy = b.y() - a.y(), dz = b.z() - a.z();
        double horizontal = Math.hypot(dx, dz);
        String direction = horizontal == 0.0 ? dy != 0 ? "仅垂直移动" : "位置近似不变"
                : "水平" + compass(Math.toDegrees(Math.atan2(dx, -dz)));
        String movement = horizontal == 0.0 ? "" : horizontal < 0.005 ? "约<0.01格" : "约" + fmt(horizontal) + "格";
        String vertical = dy > 0 ? "，上升约" + movement(Math.abs(dy)) + "格" : dy < 0 ? "，下降约" + movement(Math.abs(dy)) + "格" : "";
        return " ─" + direction + movement + vertical + "→ ";
    }

    private static void addGap(List<Segment> runs, long at, String reason) {
        if (!runs.isEmpty()) {
            Segment last = runs.get(runs.size() - 1);
            if (last.gap && last.firstAt == at && last.reason.equals(reason)) return;
        }
        runs.add(new Segment(at, reason));
    }
    private static void addPair(List<Segment> runs, ActivityHistoryEntry aRow, ActivityHistoryEntry bRow, long now, boolean mayJoin) {
        ActivityEnvironmentSample a = aRow.environment(), b = bRow.environment();
        if (mayJoin && !runs.isEmpty()) {
            Segment last = runs.get(runs.size() - 1);
            if (!last.gap && last.lastAt == a.observedAt() && last.lastSequence == aRow.sequence()
                    && last.lastSession.equals(aRow.session())) {
                last.edges.add(edge(a, b)); last.samples.add(b); last.lastAt = b.observedAt();
                last.lastSequence = bRow.sequence(); return;
            }
        }
        Segment chain = new Segment(aRow, now);
        chain.edges.add(edge(a, b)); chain.samples.add(b); chain.lastAt = b.observedAt();
        chain.lastSequence = bRow.sequence(); chain.lastSession = bRow.session(); runs.add(chain);
    }
    private static String breakReason(ActivityHistoryEntry first, ActivityHistoryEntry second,
                                      ActivityEnvironmentSample a, ActivityEnvironmentSample b) {
        if (!first.session().equals(second.session())) return "会话改变";
        if (second.sequence() <= first.sequence()) return "采样序列/时钟回退，顺序不确定";
        if (a.source() != b.source()) return "来源改变";
        if (!a.dimension().equals(b.dimension())) return "维度改变";
        if (a.discontinuity() || b.discontinuity()) return "显式不连续";
        long elapsed = b.observedAt() - a.observedAt();
        if (elapsed <= 0) return "时间未严格递增/时钟回退";
        if (elapsed > ActivityHistory.MAX_PAIR_MILLIS) return "采样间隔超过15秒";
        double dx = b.x() - a.x(), dy = b.y() - a.y(), dz = b.z() - a.z();
        if (Math.hypot(dx, dz) > ActivityHistory.MAX_HORIZONTAL_PAIR
                || Math.sqrt(dx * dx + dy * dy + dz * dz) > ActivityHistory.MAX_3D_PAIR) return "距离超出连续采样界限";
        return null;
    }
    private static String id(String value) {
        String safe = value.codePoints().limit(32).collect(StringBuilder::new, StringBuilder::appendCodePoint, StringBuilder::append).toString();
        return value.codePointCount(0, value.length()) > 32 ? safe + "…" : safe;
    }
    private static String changes(ActivityEnvironmentSample a, ActivityEnvironmentSample b) {
        List<String> values = new ArrayList<>();
        if (!a.biome().equals(b.biome())) values.add("生物群系 " + id(a.biome()) + "→" + id(b.biome()));
        if (!a.footBlock().equals(b.footBlock())) values.add("脚下方块 " + id(a.footBlock()) + "→" + id(b.footBlock()));
        if (a.sky() != b.sky()) values.add("天空 " + sky(a.sky()) + "→" + sky(b.sky()));
        if (a.structureStatus() != b.structureStatus() || !a.structures().equals(b.structures()))
            values.add("结构采样：" + coverage(a) + "→" + coverage(b));
        return String.join("，", values);
    }
    private static String coverage(ActivityEnvironmentSample sample) {
        return switch (sample.structureStatus()) {
            case KNOWN -> "KNOWN{" + (sample.structures().isEmpty() ? "未检出" : structureIds(sample.structures())) + "}";
            case PARTIAL -> "PARTIAL{" + (sample.structures().isEmpty() ? "部分覆盖/未检出" : "已检出:" + structureIds(sample.structures())) + "}";
            case UNKNOWN -> "UNKNOWN";
        };
    }
    private static String structureIds(List<String> structures) {
        if (structures.isEmpty()) return "无已检测成员";
        List<String> shown = structures.stream().limit(4).map(ActivityJourneySummary::id).toList();
        String ids = String.join(",", shown);
        return structures.size() > shown.size() ? ids + ",…另有" + (structures.size() - shown.size()) + "项省略" : ids;
    }
    private static String age(long now, long at) { return String.format(Locale.ROOT, "%.0f", Math.max(0, now - at) / 1_000.0); }
    private static String fmt(double value) { return String.format(Locale.ROOT, "%.2f", value); }
    private static String movement(double value) { return value < 0.005 ? "<0.01" : fmt(value); }
    private static String compass(double degrees) {
        String[] directions = {"北", "东北", "东", "东南", "南", "西南", "西", "西北"};
        return directions[(int) Math.floor((degrees + 22.5 + 360) / 45) % 8];
    }

    /** Chooses the latest eligible environment sample or gap; ordinary events cannot obscure it. */
    public static String latest(ActivityHistoryArchive archive, long now, UUID activeSession,
                                long observationFrom, boolean paused) {
        if (paused || activeSession == null) return "最新样本：会话暂停或未知";
        ActivityHistoryEntry newest = null;
        for (ActivityHistoryEntry row : archive.raw()) {
            if (!row.session().equals(activeSession) || row.recordedAt() < observationFrom || row.recordedAt() > now
                    || row.event() != null) continue;
            if (row.environment() != null && (row.environment().observedAt() < observationFrom || row.environment().observedAt() > now)) continue;
            if (newest == null || row.sequence() > newest.sequence()) newest = row;
        }
        if (newest == null || newest.gap() != null || newest.environment() == null)
            return "最新样本：缺口或无环境数据";
        ActivityEnvironmentSample sample = newest.environment();
        long age = now - sample.observedAt();
        if (sample.observedAt() < observationFrom || age < 0 || age > 15_000) return "最新样本：无15秒内有效数据";
        String source = sample.source() == ActivityEvent.Source.SERVER ? "服务端" : "客户端";
        StringBuilder text = new StringBuilder("最新样本 " + String.format(Locale.ROOT, "%.1f", age / 1_000.0)
                + "秒/" + source + "：" + id(sample.dimension()) + "，" + id(sample.biome())
                + "，脚下=" + id(sample.footBlock()) + "，天空=" + sky(sample.sky()) + "，结构=");
        switch (sample.structureStatus()) {
            case KNOWN -> text.append(sample.structures().isEmpty()
                    ? "注册包围盒匹配未检出" : "注册包围盒匹配：" + structureIds(sample.structures()));
            case PARTIAL -> text.append(sample.structures().isEmpty()
                    ? "部分覆盖/未检出" : "部分覆盖，注册包围盒匹配：" + structureIds(sample.structures()));
            case UNKNOWN -> text.append("未知");
        }
        return text.toString();
    }
    private static String sky(ActivityEnvironmentSample.Sky sky) {
        return switch (sky) { case VISIBLE -> "可见"; case OBSTRUCTED -> "遮挡";
            case NOT_APPLICABLE -> "不适用"; case UNKNOWN -> "未知"; };
    }
}
