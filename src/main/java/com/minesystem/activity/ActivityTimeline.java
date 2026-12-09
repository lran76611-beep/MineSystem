package com.minesystem.activity;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * The player's recent activity as the model reads it: raw facts laid out on a timeline, with no
 * reading of intent. Working out what the player is doing is the model's job; this class only puts
 * the facts in an order that makes that possible.
 *
 * <p>The last 30 minutes are cut into segments. A new segment starts when the dimension, biome or
 * set of known structures changes, when the session or sample source changes, after an interruption,
 * or when two samples are more than {@link #SEGMENT_GAP_MS} apart. Each segment gives its time span,
 * where it was, its first and last position with the straight-line displacement, and the events
 * recorded while it lasted. 30 minutes to 3 hours ago is only summed up: the places visited in order
 * and event totals.
 *
 * <p>The text is Chinese like the rest of the turn context; names of items, blocks, entities, biomes
 * and dimensions come from {@link Names}, so the player's language decides those. Pure: no IO and no
 * game calls of its own.
 */
public final class ActivityTimeline {
    public static final String RECENT_HEADER = "## 最近 30 分钟";
    public static final String OLDER_HEADER = "## 更早的活动（30 分钟到 3 小时前，粗略统计）";
    static final long RECENT_MS = 30L * 60_000L;
    static final long OLDER_MS = 3L * 3_600_000L;
    static final long SEGMENT_GAP_MS = 15_000L;
    /** A segment this short between two of the same place is a border flicker and is folded back. */
    static final long FLICKER_MS = 20_000L;
    static final int MAX_SEGMENTS = 12;
    static final int MAX_SEGMENT_EVENTS = 8;
    static final int MAX_OLDER_PLACES = 10;
    static final int MAX_OLDER_EVENTS = 12;

    private static final List<ActivityEvent.Kind> EVENT_ORDER = List.of(
            ActivityEvent.Kind.DEATH, ActivityEvent.Kind.HURT, ActivityEvent.Kind.KILL,
            ActivityEvent.Kind.BREAK, ActivityEvent.Kind.PICKUP, ActivityEvent.Kind.CRAFT,
            ActivityEvent.Kind.SMELT, ActivityEvent.Kind.PLACE, ActivityEvent.Kind.OPEN);

    private ActivityTimeline() { }

    /** Display names for registry ids. Each falls back to the id itself when nothing is known. */
    public interface Names {
        String thing(String id);
        String biome(String id);
        String dimension(String id);
        String structure(String id);
    }

    /** Ids as written, except the three vanilla dimensions; for tests and when the game is not there. */
    public static final Names IDS = new Names() {
        @Override public String thing(String id) { return id; }
        @Override public String biome(String id) { return id; }
        @Override public String dimension(String id) { return vanillaDimension(id, id); }
        @Override public String structure(String id) { return id; }
    };

    /** The state of the observation channels at capture time. */
    public record Status(boolean events, boolean environment, boolean paused) { }

    public static String render(ActivityHistoryArchive archive, long now, Status status, Names names) {
        Objects.requireNonNull(archive, "archive");
        Status state = status == null ? new Status(true, true, false) : status;
        Names n = names == null ? IDS : names;
        long safeNow = Math.max(0, now);
        long recentFrom = Math.max(0, safeNow - RECENT_MS);
        long olderFrom = Math.max(0, safeNow - OLDER_MS);

        List<Timed> recentPoints = new ArrayList<>();
        List<ActivityEnvironmentSample> olderSamples = new ArrayList<>();
        List<Long> recentGaps = new ArrayList<>();
        List<ActivityEvent> recentEvents = new ArrayList<>();
        List<ActivityEvent> olderEvents = new ArrayList<>();
        int gaps = 0;
        for (ActivityHistoryEntry row : archive.raw()) {
            if (row.gap() != null) {
                long at = row.recordedAt();
                if (at >= olderFrom && at <= safeNow) gaps++;
                if (at >= recentFrom && at <= safeNow) {
                    recentGaps.add(at);
                    recentPoints.add(new Timed(at, row));
                }
            } else if (row.environment() != null) {
                long at = Math.min(row.environment().observedAt(), safeNow);
                if (at >= recentFrom) recentPoints.add(new Timed(at, row));
                else if (at >= olderFrom) olderSamples.add(row.environment());
            } else if (row.event() != null && row.event().kind() != ActivityEvent.Kind.EXPLORE) {
                long at = Math.min(row.event().lastAt(), safeNow);
                if (at >= recentFrom) recentEvents.add(row.event());
                else if (at >= olderFrom) olderEvents.add(row.event());
            }
        }
        recentPoints.sort(Comparator.comparingLong(Timed::at));
        olderSamples.sort(Comparator.comparingLong(ActivityEnvironmentSample::observedAt));

        List<Segment> segments = foldFlicker(segments(recentPoints), recentGaps);
        List<ActivityEvent> unplaced = new ArrayList<>();
        for (ActivityEvent event : recentEvents) {
            long at = Math.min(event.lastAt(), safeNow);
            Segment owner = null;
            for (Segment segment : segments) {
                if (segment.firstAt > at) break;
                long trailing = at - segment.lastAt;
                boolean gapAfter = recentGaps.stream().anyMatch(gap -> gap > segment.lastAt && gap <= at);
                // An event within sampled coverage belongs to that segment; the 15 s grace only
                // applies to sparse tails after the last position sample, never to earlier time.
                if (at <= segment.lastAt || trailing <= SEGMENT_GAP_MS && !gapAfter) owner = segment;
            }
            if (owner == null) unplaced.add(event);
            else owner.events.add(event);
        }
        StringBuilder out = new StringBuilder(RECENT_HEADER).append('\n');
        List<String> notes = new ArrayList<>();
        if (state.paused()) notes.add("观察目前暂停");
        if (!state.events()) notes.add("没有服务端事件通道，事件来自客户端观察，可能不全");
        if (!state.environment()) notes.add("位置采样当前不可用或已过期");
        if (gaps > 0 || archive.incomplete()) notes.add("记录有中断或不完整");
        if (archive.evictedThrough() > olderFrom) notes.add("部分较早的记录已被清理");
        if (!notes.isEmpty()) out.append("（数据说明：").append(String.join("；", notes)).append("）\n");

        if (segments.isEmpty() && unplaced.isEmpty()) out.append("（这段时间没有记录）\n");
        if (!unplaced.isEmpty()) {
            out.append(segments.isEmpty() ? "- 没有位置记录的事件\n" : "- 没有对应位置的事件\n");
            out.append("  ").append(events(unplaced, n, MAX_SEGMENT_EVENTS)).append('\n');
        }
        int skip = Math.max(0, segments.size() - MAX_SEGMENTS);
        if (skip > 0) out.append("- （更早的 ").append(skip).append(" 段已省略）\n");
        for (int i = skip; i < segments.size(); i++) {
            Segment segment = segments.get(i);
            boolean last = i == segments.size() - 1;
            boolean current = last && state.environment() && safeNow - segment.lastAt <= SEGMENT_GAP_MS;
            out.append("- ").append(span(segment.firstAt, segment.lastAt, safeNow, current))
                    .append(" · ").append(place(segment.dimension, segment.biome, segment.structures, n))
                    .append("｜").append(movement(segment)).append('\n');
            if (!segment.events.isEmpty())
                out.append("  ").append(events(segment.events, n, MAX_SEGMENT_EVENTS)).append('\n');
        }

        String older = older(olderSamples, olderEvents, n);
        if (!older.isEmpty()) out.append(OLDER_HEADER).append('\n').append(older);
        return out.toString().strip();
    }

    /**
     * {@code text} cut to at most {@code max} code points: the older section goes first, then the
     * oldest segments one by one (with a note saying how many), and only then a plain cut. Empty when
     * {@code max} is too small to say anything useful.
     */
    public static String fit(String text, int max) {
        if (text == null || text.isBlank()) return "";
        if (codePoints(text) <= max) return text;
        if (max < 60) return "";
        int older = text.indexOf("\n" + OLDER_HEADER);
        if (older >= 0) {
            text = text.substring(0, older);
            if (codePoints(text) <= max) return text;
        }
        List<String> head = new ArrayList<>();
        List<List<String>> blocks = new ArrayList<>();
        int dropped = 0;
        for (String line : text.split("\n", -1)) {
            if (line.startsWith("- （更早的 ")) {
                dropped += omittedCount(line);
                continue;
            }
            if (line.startsWith("- ")) blocks.add(new ArrayList<>(List.of(line)));
            else if (blocks.isEmpty()) head.add(line);
            else blocks.get(blocks.size() - 1).add(line);
        }
        while (blocks.size() > 1) {
            blocks.remove(0);
            dropped++;
            String joined = join(head, blocks, dropped);
            if (codePoints(joined) <= max) return joined;
        }
        String joined = join(head, blocks, dropped);
        if (codePoints(joined) <= max) return joined;
        String mark = "…（后续省略）";
        return joined.substring(0, joined.offsetByCodePoints(0, max - codePoints(mark))) + mark;
    }

    // ---- segments ----

    private record Timed(long at, ActivityHistoryEntry row) { }

    private static final class Segment {
        final UUID session;
        final ActivityEvent.Source source;
        final String dimension;
        final boolean startsAfterDiscontinuity;
        String biome;
        List<String> structures;
        boolean structuresKnown;
        long firstAt, lastAt;
        double x0, y0, z0, x1, y1, z1;
        int samples, covered;
        final List<ActivityEvent> events = new ArrayList<>();

        Segment(UUID session, ActivityEnvironmentSample s, long at) {
            this.session = session;
            source = s.source();
            dimension = s.dimension();
            startsAfterDiscontinuity = s.discontinuity();
            biome = s.biome();
            structuresKnown = s.structureStatus() != ActivityEnvironmentSample.StructureStatus.UNKNOWN;
            structures = structuresKnown ? s.structures() : List.of();
            firstAt = at;
            x0 = s.x(); y0 = s.y(); z0 = s.z();
            extend(s, at);
        }


        void extend(ActivityEnvironmentSample s, long at) {
            lastAt = at;
            x1 = s.x(); y1 = s.y(); z1 = s.z();
            samples++;
            if (s.sky() == ActivityEnvironmentSample.Sky.OBSTRUCTED) covered++;
            if (!structuresKnown && s.structureStatus() != ActivityEnvironmentSample.StructureStatus.UNKNOWN) {
                structuresKnown = true;
                structures = s.structures();
            }
        }

        boolean continues(UUID rowSession, ActivityEnvironmentSample s, long at) {
            if (s.discontinuity() || !session.equals(rowSession) || source != s.source()) return false;
            if (at - lastAt > SEGMENT_GAP_MS) return false;
            if (!dimension.equals(s.dimension()) || !biome.equals(s.biome())) return false;
            boolean known = s.structureStatus() != ActivityEnvironmentSample.StructureStatus.UNKNOWN;
            if (!known) return true;
            // Unknown coverage so far: entering a structure still starts a segment of its own.
            return structuresKnown ? structures.equals(s.structures()) : s.structures().isEmpty();
        }

        boolean samePlace(Segment other) {
            return session.equals(other.session) && source == other.source && dimension.equals(other.dimension)
                    && biome.equals(other.biome) && structures.equals(other.structures);
        }
    }

    private static List<Segment> segments(List<Timed> points) {
        List<Segment> segments = new ArrayList<>();
        Segment current = null;
        for (Timed point : points) {
            ActivityHistoryEntry row = point.row();
            if (row.gap() != null) {
                current = null;
                continue;
            }
            ActivityEnvironmentSample sample = row.environment();
            if (current != null && current.continues(row.session(), sample, point.at())) {
                current.extend(sample, point.at());
            } else {
                current = new Segment(row.session(), sample, point.at());
                segments.add(current);
            }
        }
        return segments;
    }

    /** A, short B, A again within a few seconds: one stay in A that brushed past a border. */
    private static List<Segment> foldFlicker(List<Segment> segments, List<Long> gaps) {
        boolean changed = true;
        while (changed) {
            changed = false;
            for (int i = 1; i + 1 < segments.size(); i++) {
                Segment before = segments.get(i - 1), middle = segments.get(i), after = segments.get(i + 1);
                if (middle.startsAfterDiscontinuity || after.startsAfterDiscontinuity
                        || middle.lastAt - middle.firstAt >= FLICKER_MS || !before.samePlace(after)
                        || !before.session.equals(middle.session) || before.source != middle.source
                        || !before.dimension.equals(middle.dimension) || !middle.structures.isEmpty()
                        || middle.structuresKnown && !middle.structures.equals(before.structures)
                        || gaps.stream().anyMatch(gap -> gap > before.lastAt && gap <= after.firstAt)) continue;
                if (middle.firstAt - before.lastAt > SEGMENT_GAP_MS || after.firstAt - middle.lastAt > SEGMENT_GAP_MS)
                    continue;
                before.lastAt = after.lastAt;
                before.x1 = after.x1; before.y1 = after.y1; before.z1 = after.z1;
                before.samples += middle.samples + after.samples;
                before.covered += middle.covered + after.covered;
                segments.remove(i + 1);
                segments.remove(i);
                changed = true;
                break;
            }
        }
        return segments;
    }


    // ---- wording ----

    private static String span(long first, long last, long now, boolean current) {
        long a = minutes(now - first), b = minutes(now - last);
        if (current) return a == 0 ? "刚才到现在" : a + " 分钟前到现在";
        if (a == b) return a == 0 ? "刚才" : a + " 分钟前";
        return b == 0 ? a + " 分钟前到刚才" : a + "–" + b + " 分钟前";
    }

    private static long minutes(long millis) { return Math.max(0, millis) / 60_000L; }

    private static String place(String dimension, String biome, List<String> structures, Names n) {
        StringBuilder out = new StringBuilder(safe(n.dimension(dimension), dimension));
        if (!"unknown".equals(biome)) out.append(" · ").append(safe(n.biome(biome), biome));
        if (!structures.isEmpty()) {
            List<String> names = new ArrayList<>();
            for (int i = 0; i < Math.min(3, structures.size()); i++)
                names.add(safe(n.structure(structures.get(i)), structures.get(i)));
            out.append(" · 在").append(String.join("、", names)).append(structures.size() > 3 ? "等结构内" : "范围内");
        }
        return out.toString();
    }

    private static String movement(Segment s) {
        String start = position(s.x0, s.y0, s.z0);
        StringBuilder out = new StringBuilder();
        double dx = s.x1 - s.x0, dy = s.y1 - s.y0, dz = s.z1 - s.z0;
        double horizontal = Math.hypot(dx, dz);
        if (s.samples <= 1) out.append(start);
        else if (horizontal < 4 && Math.abs(dy) < 3) out.append(start).append(" 附近，基本没有移动");
        else {
            out.append(start).append(" → ").append(position(s.x1, s.y1, s.z1));
            List<String> parts = new ArrayList<>();
            if (horizontal >= 4) parts.add("向" + compass(dx, dz) + "直线约 " + Math.round(horizontal) + " 格");
            if (Math.abs(dy) >= 3) parts.add((dy > 0 ? "上升 " : "下降 ") + Math.round(Math.abs(dy)) + " 格");
            out.append("，").append(String.join("，", parts));
        }
        if (s.samples > 0 && s.covered * 2 >= s.samples) out.append("，头顶多数时候有遮挡");
        return out.toString();
    }

    private static String position(double x, double y, double z) {
        return "(" + Math.round(Math.floor(x)) + ", " + Math.round(Math.floor(y)) + ", " + Math.round(Math.floor(z)) + ")";
    }

    /** Eight-point compass; north is -Z and east is +X in Minecraft. */
    static String compass(double dx, double dz) {
        double angle = Math.toDegrees(Math.atan2(-dz, dx));
        int sector = (int) Math.floorMod(Math.round(angle / 45.0), 8L);
        return switch (sector) {
            case 0 -> "东";
            case 1 -> "东北";
            case 2 -> "北";
            case 3 -> "西北";
            case 4 -> "西";
            case 5 -> "西南";
            case 6 -> "南";
            default -> "东南";
        };
    }

    private record Key(ActivityEvent.Kind kind, String subject, ActivityEvent.Source source) { }

    private static String events(List<ActivityEvent> events, Names n, int limit) {
        Map<Key, long[]> totals = new LinkedHashMap<>();
        for (ActivityEvent event : events) {
            boolean nearby = event.kind() == ActivityEvent.Kind.KILL && event.source() == ActivityEvent.Source.CLIENT;
            Key key = new Key(event.kind(), event.subject(),
                    nearby ? ActivityEvent.Source.CLIENT : ActivityEvent.Source.SERVER);
            long[] sum = totals.computeIfAbsent(key, k -> new long[2]);
            sum[0] = saturating(sum[0], event.amount());
            sum[1] = saturating(sum[1], event.occurrences());
        }
        Map<ActivityEvent.Kind, Integer> rank = new EnumMap<>(ActivityEvent.Kind.class);
        for (int i = 0; i < EVENT_ORDER.size(); i++) rank.put(EVENT_ORDER.get(i), i);
        List<Map.Entry<Key, long[]>> ordered = new ArrayList<>(totals.entrySet());
        ordered.sort(Comparator.<Map.Entry<Key, long[]>>comparingInt(e -> rank.getOrDefault(e.getKey().kind(), 99))
                .thenComparing(e -> -value(e.getKey().kind(), e.getValue()))
                .thenComparing(e -> e.getKey().subject()));
        List<String> parts = new ArrayList<>();
        for (int i = 0; i < Math.min(limit, ordered.size()); i++) {
            Map.Entry<Key, long[]> entry = ordered.get(i);
            parts.add(event(entry.getKey(), value(entry.getKey().kind(), entry.getValue()), n));
        }
        String line = String.join("；", parts);
        if (ordered.size() > limit) line += "；另有 " + (ordered.size() - limit) + " 类";
        return line;
    }

    private static long value(ActivityEvent.Kind kind, long[] sum) {
        return switch (kind) {
            case BREAK, PICKUP, CRAFT, SMELT, PLACE -> Math.max(sum[0], sum[1]);
            default -> sum[1];
        };
    }

    private static String event(Key key, long count, Names n) {
        String thing = safe(n.thing(key.subject()), key.subject());
        String times = count(count);
        return switch (key.kind()) {
            case BREAK -> "破坏 " + thing + times;
            case PLACE -> "放置 " + thing + times;
            case PICKUP -> "捡起 " + thing + times;
            case CRAFT -> "合成 " + thing + times;
            case SMELT -> "从熔炉取出 " + thing + times;
            case KILL -> key.source() == ActivityEvent.Source.CLIENT
                    ? "附近有 " + thing + " 死亡" + times : "击杀 " + thing + times;
            case HURT -> "受伤" + times;
            case DEATH -> "死亡" + times;
            case OPEN -> "打开 " + thing + times;
            case EXPLORE -> "";
        };
    }

    private static String count(long value) {
        if (value >= ActivityEvent.MAX_COUNT) return " ×≥" + ActivityEvent.MAX_COUNT;
        return value <= 1 ? "" : " ×" + value;
    }

    private static long saturating(long a, long b) {
        long sum = a + Math.max(0, b);
        return sum < a || sum > ActivityEvent.MAX_COUNT ? ActivityEvent.MAX_COUNT : sum;
    }

    private static String older(List<ActivityEnvironmentSample> samples, List<ActivityEvent> events, Names n) {
        StringBuilder out = new StringBuilder();
        List<String> places = new ArrayList<>();
        String previous = null;
        for (ActivityEnvironmentSample sample : samples) {
            List<String> structures = sample.structureStatus() == ActivityEnvironmentSample.StructureStatus.UNKNOWN
                    ? List.of() : sample.structures();
            String place = place(sample.dimension(), sample.biome(), structures, n);
            if (place.equals(previous)) continue;
            previous = place;
            places.add(place);
        }
        if (!places.isEmpty()) {
            List<String> shown = places.size() <= MAX_OLDER_PLACES ? places
                    : places.subList(places.size() - MAX_OLDER_PLACES, places.size());
            out.append("去过（从早到晚）：");
            if (shown.size() < places.size()) out.append("…… → ");
            out.append(String.join(" → ", shown)).append('\n');
        }
        if (!events.isEmpty()) out.append("事件合计：").append(events(events, n, MAX_OLDER_EVENTS)).append('\n');
        return out.toString();
    }

    // ---- small helpers ----

    static String vanillaDimension(String id, String otherwise) {
        if (id == null) return otherwise;
        return switch (id.toLowerCase(Locale.ROOT)) {
            case "minecraft:overworld" -> "主世界";
            case "minecraft:the_nether" -> "下界";
            case "minecraft:the_end" -> "末地";
            default -> otherwise;
        };
    }

    private static String safe(String name, String id) {
        String value = name == null || name.isBlank() ? id : name;
        return value.replace('\n', ' ').replace('\r', ' ');
    }

    private static int omittedCount(String line) {
        String digits = line.replaceAll("[^0-9]", "");
        try { return digits.isEmpty() ? 0 : Integer.parseInt(digits); } catch (NumberFormatException e) { return 0; }
    }

    private static String join(List<String> head, List<List<String>> blocks, int dropped) {
        List<String> lines = new ArrayList<>(head);
        if (dropped > 0) lines.add("- （更早的 " + dropped + " 段已省略）");
        for (List<String> block : blocks) lines.addAll(block);
        return String.join("\n", lines).strip();
    }

    static int codePoints(String value) { return value.codePointCount(0, value.length()); }
}
