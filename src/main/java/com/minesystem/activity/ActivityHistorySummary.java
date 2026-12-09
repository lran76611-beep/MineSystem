package com.minesystem.activity;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Deterministic, concise Chinese activity facts for a bounded dual-window context. */
public final class ActivityHistorySummary {
    public static final int MAX_CODE_POINTS = 5_600;
    private static final long THIRTY_MINUTES = 1_800_000L;
    private static final long FIVE_MINUTES = 300_000L;

    private ActivityHistorySummary() { }

    public record CurrentContext(java.util.UUID session, long observationFrom, boolean paused) { }

    public static String render(ActivityHistory history, long now, boolean serverAvailable,
                                boolean environmentAvailable, boolean persisted) {
        return render(history, now, serverAvailable, environmentAvailable, persisted, null);
    }

    public static String render(ActivityHistory history, long now, boolean serverAvailable,
                                boolean environmentAvailable, boolean persisted, CurrentContext context) {
        if (history == null) throw new IllegalArgumentException("history is required");
        long safeNow = Math.max(0, now);
        long end = safeNow == Long.MAX_VALUE ? Long.MAX_VALUE : safeNow + 1;
        long from30 = safeNow > THIRTY_MINUTES ? safeNow - THIRTY_MINUTES : 0;
        long from5 = safeNow > FIVE_MINUTES ? safeNow - FIVE_MINUTES : 0;
        ActivityHistoryArchive archive = history.snapshot();
        ActivityHistory frozen = new ActivityHistory(archive);
        ActivityIntervalSummary thirty = frozen.query(from30, end);
        ActivityIntervalSummary five = frozen.query(from5, end);

        List<String> details = new ArrayList<>();
        details.add(ActivityJourneySummary.latest(archive, safeNow,
                context == null ? null : context.session(),
                context == null ? 0 : context.observationFrom(), context != null && context.paused()));
        details.addAll(ActivityJourneySummary.render(archive, safeNow));
        if (archive.evictedThrough() > 0) details.add("更早记录已淘汰（截至" + archive.evictedThrough() + "毫秒）");
        if (now < 0) details.add("时钟输入无效，按0毫秒统计");
        if (thirty.incomplete() || five.incomplete() || archive.incomplete() || archive.evictedThrough() > 0)
            details.add("覆盖不完整／存在存储缺口");
        if (thirty.boundaryUncertain() || five.boundaryUncertain()) details.add("窗口边界存在不确定记录");
        if (thirty.truncated() || five.truncated()) details.add("部分事件类型或环境变化省略");
        appendWindow(details, "近30分钟", thirty);
        appendWindow(details, "近5分钟", five);
        if (details.isEmpty()) details.add("暂无可用观察");

        String header = "活动摘要｜" + safeNow + "毫秒｜事件通道=" + (serverAvailable ? "可用" : "不可用")
                + "｜环境通道=" + (environmentAvailable ? "可用" : "不可用")
                + "｜保存=" + (persisted ? "已确认" : "未确认");
        String omission = "【其余内容省略】";
        StringBuilder result = new StringBuilder(header);
        int remaining = MAX_CODE_POINTS - codePoints(header) - 1;
        boolean omitted = false;
        for (String detail : details) {
            String piece = "\n" + detail;
            if (codePoints(piece) <= remaining) {
                result.append(piece);
                remaining -= codePoints(piece);
            } else {
                omitted = true;
                break;
            }
        }
        if (omitted) {
            int max = MAX_CODE_POINTS - codePoints(omission);
            result = new StringBuilder(truncateCodePoints(result.toString(), max)).append(omission);
        }
        return result.toString();
    }

    private static void appendWindow(List<String> out, String title, ActivityIntervalSummary summary) {
        out.add(title + (title.equals("近5分钟") ? "事件（30分钟子集）" : "事件"));
        if (summary.eventCounts().isEmpty()) out.add("事件：暂无记录");
        for (Map.Entry<ActivityIntervalSummary.EventKey, ActivityIntervalSummary.Counts> entry : summary.eventCounts().entrySet()) {
            ActivityIntervalSummary.EventKey key = entry.getKey();
            ActivityIntervalSummary.Counts count = entry.getValue();
            String source = key.source() == ActivityEvent.Source.SERVER ? "服务端" : "客户端观察";
            String kind = switch (key.kind()) {
                case BREAK -> "方块破坏";
                case PLACE -> "方块放置";
                case KILL -> "附近实体死亡观察";
                case PICKUP -> "拾取观察";
                case CRAFT -> "合成观察";
                case SMELT -> "冶炼产物取出观察";
                case HURT -> "受伤观察";
                case DEATH -> "死亡观察";
                case OPEN -> "成功打开观察";
                case EXPLORE -> "探索采样";
            };
            String values = switch (key.kind()) {
                case KILL, HURT, OPEN, DEATH -> "次数=" + count(count.occurrences());
                case EXPLORE -> "毫秒=" + count(count.amount());
                default -> "数量=" + count(count.amount()) + "，次数=" + count(count.occurrences());
            };
            out.add(source + " " + kind + " " + safeId(key.subject()) + "：" + values);
        }
    }

    private static String count(long value) { return value >= ActivityEvent.MAX_COUNT ? "≥" + value : Long.toString(value); }
    private static String safeId(String value) {
        StringBuilder result = new StringBuilder();
        value.codePoints().forEach(cp -> {
            if (cp >= 'a' && cp <= 'z' || cp >= 'A' && cp <= 'Z' || cp >= '0' && cp <= '9'
                    || cp == ':' || cp == '/' || cp == '_' || cp == '-' || cp == '.' || cp == ',') result.appendCodePoint(cp);
            else result.append("u").append(Integer.toHexString(cp).toUpperCase(Locale.ROOT));
        });
        return result.toString();
    }
    private static int codePoints(String value) { return value.codePointCount(0, value.length()); }
    private static String truncateCodePoints(String value, int maximum) {
        if (maximum <= 0) return "";
        int count = codePoints(value);
        return count <= maximum ? value : value.substring(0, value.offsetByCodePoints(0, maximum));
    }
}
