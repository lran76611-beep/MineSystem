package com.minesystem.client;

import com.minesystem.chat.ModTag;
import com.minesystem.chat.PanelLink;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Collects authoritative completions independently of optional proactive chatter. */
public final class CompletionBatch {
    private static final long WINDOW_MS = 5000;
    private static final int MAX_VISIBLE_ENTRIES = 3;
    private static final int MAX_BUFFERED_ENTRIES = 128;
    private static final int MAX_BUFFERED_REWARDS = 64;
    private static final int MAX_TITLE = 48;
    private static final int MAX_CHAPTER = 32;
    private static final int MAX_ACTOR = 24;
    private static final int MAX_KEY = 192;
    private static final Map<String, Entry> completions = new LinkedHashMap<>();
    private static final Map<String, String> rewards = new LinkedHashMap<>();
    private static long openedAt = -1;
    private static boolean moreCompletions;
    private static boolean moreRewards;

    private record Entry(String actor, String chapter, String title, String command) {}

    private CompletionBatch() {}

    public static void addQuest(String id, String title) {
        addQuest(id, title, "未记录", "");
    }

    public static void addQuest(String id, String title, String actor, String chapter) {
        // The HUD notice dock takes it while it is on screen; the chat line is then only written on request.
        if (NoticeFeed.quest(id, title, chapter, PanelLink.command(PanelLink.QUESTS, id), PanelLink.QUESTS)
                && !NoticeFeed.alsoChat()) return;
        addCompletion("task:" + id, actor, chapter, title, PanelLink.QUESTS, id, "", System.currentTimeMillis());
    }

    public static void addGoal(String id, String title) { addGoal(id, title, ""); }

    /** The old detail argument is intentionally ignored: completion notices stay concise. */
    public static void addGoal(String id, String title, String detail) {
        addGoal(id, title, "未记录", "", PanelLink.GOALS, id, "", System.currentTimeMillis());
    }

    public static void addGoal(String id, String title, String detail, String panel, String target) {
        addGoal(id, title, detail, panel, target, "");
    }

    public static void addGoal(String id, String title, String detail, String panel, String target, String goalSetId) {
        addGoal(id, title, "未记录", "", panel, target, goalSetId, System.currentTimeMillis());
    }

    /** Adds a goal notice with authoritative actor/chapter metadata and its owner-qualified destination. */
    public static void addGoal(String id, String title, String actor, String chapter,
                               String panel, String target, String goalSetId) {
        addGoal(id, title, actor, chapter, panel, target, goalSetId, false);
    }

    /** Adds a goal notice, optionally marking it as waiting for actual reward claims before clearing. */
    public static void addGoal(String id, String title, String actor, String chapter,
                               String panel, String target, String goalSetId, boolean needsClaim) {
        if (NoticeFeed.goal(id, title, chapter, PanelLink.command(PanelLink.GOALS, id, goalSetId), panel, target,
                goalSetId, goalLineDone(goalSetId), needsClaim) && !NoticeFeed.alsoChat()) return;
        addGoal(id, title, actor, chapter, panel, target, goalSetId, System.currentTimeMillis());
    }

    static void addGoal(String id, String title, String actor, String chapter,
                        String panel, String target, String goalSetId, long now) {
        String identity = (goalSetId == null ? "" : goalSetId) + "/" + (id == null ? "" : id);
        addCompletion("goal:" + identity, actor, chapter, title, panel, target, goalSetId, now);
    }

    /** Whether every goal of the named line is now complete, for the dock's bigger notice. */
    private static boolean goalLineDone(String goalSetId) {
        try {
            var set = com.minesystem.goals.GoalRegistry.find(goalSetId);
            var context = com.minesystem.AisysMod.companion();
            var state = context == null ? null : context.state();
            return set != null && state != null && state.goals() != null
                    && state.goals().completionPercent(set) >= 100;
        } catch (RuntimeException | LinkageError unavailable) {
            return false;
        }
    }

    public static void addReward(String id, String title) {
        add(rewards, id, title, System.currentTimeMillis());
    }

    private static void addCompletion(String key, String actor, String chapter, String title,
                                      String panel, String target, String goalSetId, long now) {
        if (key == null || key.endsWith(":" ) || key.endsWith("/")) return;
        String boundedKey = shortText(key, MAX_KEY, "");
        if (boundedKey.isBlank() || completions.containsKey(boundedKey)) return;
        if (completions.size() >= MAX_BUFFERED_ENTRIES) {
            moreCompletions = true;
            if (openedAt < 0) openedAt = now;
            return;
        }
        String command = PanelLink.command(panel, target, PanelLink.GOALS.equals(panel) ? goalSetId : "");
        if (command.length() > MAX_KEY) command = "";
        if (openedAt < 0) openedAt = now;
        completions.put(boundedKey, new Entry(shortText(actor, MAX_ACTOR, "未记录"),
                shortText(chapter, MAX_CHAPTER, ""), shortText(title, MAX_TITLE, "未命名项目"), command));
    }

    static void add(Map<String, String> bucket, String id, String title, long now) {
        if (id == null || id.isBlank()) return;
        String boundedId = shortText(id, MAX_KEY, "");
        if (boundedId.isBlank() || bucket.containsKey(boundedId)) return;
        if (bucket == rewards && bucket.size() >= MAX_BUFFERED_REWARDS) {
            moreRewards = true;
            if (openedAt < 0) openedAt = now;
            return;
        }
        if (openedAt < 0) openedAt = now;
        bucket.put(boundedId, shortText(title, 32, "未命名项目"));
    }

    public static void tick() {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.player == null) return;
        List<MutableComponent> notices = drainComponents(System.currentTimeMillis());
        if (!NoticeFeed.alsoChat()) return;
        for (MutableComponent notice : notices) {
            mc.player.sendSystemMessage(Component.literal(ModTag.prefix()).append(notice));
        }
    }

    /** Drains a ready batch as independently addressable chat notices. */
    static List<MutableComponent> drainComponents(long now) {
        if (!ready(now)) return List.of();
        List<MutableComponent> notices = new ArrayList<>();
        int visible = 0;
        for (Entry entry : completions.values()) {
            if (visible >= MAX_VISIBLE_ENTRIES) break;
            notices.add(renderCompletion(entry));
            visible++;
        }
        int omitted = Math.max(0, completions.size() - MAX_VISIBLE_ENTRIES);
        if (omitted > 0 || moreCompletions) {
            notices.add(Component.literal(moreCompletions ? "还有更多完成项" : "另有" + omitted + "项"));
        }
        int shownRewards = 0;
        for (String reward : rewards.values()) {
            if (shownRewards >= MAX_VISIBLE_ENTRIES) break;
            notices.add(Component.literal("奖励已到账：" + reward));
            shownRewards++;
        }
        int omittedRewards = Math.max(0, rewards.size() - MAX_VISIBLE_ENTRIES);
        if (omittedRewards > 0 || moreRewards) {
            notices.add(Component.literal(moreRewards ? "还有更多奖励已到账" : "另有" + omittedRewards + "项奖励已到账"));
        }
        clear();
        return notices;
    }

    /** Compatibility renderer: keeps each notice and its link adjacent, separated by line breaks. */
    static MutableComponent drainComponent(long now) {
        List<MutableComponent> notices = drainComponents(now);
        if (notices.isEmpty()) return null;
        MutableComponent combined = Component.empty();
        for (int i = 0; i < notices.size(); i++) {
            if (i > 0) combined.append(Component.literal("\n"));
            combined.append(notices.get(i));
        }
        return combined;
    }

    static String drain(long now) {
        if (!ready(now)) return "";
        String text = renderText();
        clear();
        return text;
    }

    private static MutableComponent renderCompletion(Entry entry) {
        MutableComponent line = Component.literal("已完成：" + entry.actor() + " · ");
        if (!entry.chapter().isBlank()) line.append(Component.literal(entry.chapter() + " · "));
        line.append(Component.literal("「" + entry.title() + "」"));
        if (!entry.command().isBlank()) {
            boolean direct = ClientQuestMirror.serverPresent();
            line.append(Component.literal(" [查看]").withStyle(style -> style
                    .withColor(ChatFormatting.GREEN).withUnderlined(true)
                    .withClickEvent(new ClickEvent(direct ? ClickEvent.Action.RUN_COMMAND
                            : ClickEvent.Action.SUGGEST_COMMAND, "/" + entry.command()))
                    .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT,
                            Component.literal(direct ? "打开对应任务或奖励页面" : "填入命令后按回车打开")))));
        }
        return line;
    }

    private static boolean ready(long now) {
        return openedAt >= 0 && now - openedAt >= WINDOW_MS;
    }

    private static String renderText() {
        StringBuilder text = new StringBuilder();
        int shown = 0;
        for (Entry entry : completions.values()) {
            if (shown >= MAX_VISIBLE_ENTRIES) break;
            appendNotice(text, "已完成：" + entry.actor() + " · "
                    + (entry.chapter().isBlank() ? "" : entry.chapter() + " · ")
                    + "「" + entry.title() + "」");
            shown++;
        }
        int omitted = Math.max(0, completions.size() - MAX_VISIBLE_ENTRIES);
        if (omitted > 0 || moreCompletions) {
            appendNotice(text, moreCompletions ? "还有更多完成项" : "另有" + omitted + "项");
        }
        int shownRewards = 0;
        for (String reward : rewards.values()) {
            if (shownRewards >= MAX_VISIBLE_ENTRIES) break;
            appendNotice(text, "奖励已到账：" + reward);
            shownRewards++;
        }
        int omittedRewards = Math.max(0, rewards.size() - MAX_VISIBLE_ENTRIES);
        if (omittedRewards > 0 || moreRewards) {
            appendNotice(text, moreRewards ? "还有更多奖励已到账" : "另有" + omittedRewards + "项奖励已到账");
        }
        return text.toString();
    }

    private static void appendNotice(StringBuilder text, String notice) {
        if (!text.isEmpty()) text.append('\n');
        text.append(notice);
    }

    private static String shortText(String value, int maxCodePoints, String fallback) {
        if (value == null || value.isBlank()) value = fallback;
        StringBuilder result = new StringBuilder();
        value.codePoints().filter(codePoint -> !Character.isISOControl(codePoint))
                .limit(maxCodePoints).forEach(result::appendCodePoint);
        return result.toString().isBlank() ? fallback : result.toString();
    }

    private static void clear() {
        completions.clear();
        rewards.clear();
        openedAt = -1;
        moreCompletions = false;
        moreRewards = false;
    }

    static void addQuest(String id, String title, long now) {
        addCompletion("task:" + id, "未记录", "", title, PanelLink.QUESTS, id, "", now);
    }

    static void addGoal(String id, String title, long now) {
        addGoal(id, title, "", now);
    }

    static void addGoal(String id, String title, String detail, long now) {
        addGoal(id, title, "未记录", "", PanelLink.GOALS, id, "", now);
    }

    static void addReward(String id, String title, long now) { add(rewards, id, title, now); }

    public static void reset() {
        clear();
        NoticeFeed.reset();
    }
}
