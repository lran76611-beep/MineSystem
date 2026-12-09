package com.minesystem.journal;

import com.google.gson.Gson;
import com.google.gson.JsonObject;

/**
 * One recorded moment. The journal is what makes the "observer" persona's claim
 * to witness things literal: these entries are quotable back to the player.
 */
public class JournalEntry {

    private static final Gson GSON = new Gson();

    /** Event kinds, kept coarse so the journal stays readable. */
    public static final String FIRST_BIOME = "first_biome";
    public static final String FIRST_DIMENSION = "first_dimension";
    public static final String FIRST_CRAFT = "first_craft";
    public static final String QUEST_ACCEPTED = "quest_accepted";
    public static final String QUEST_DONE = "quest_done";
    public static final String QUEST_ABANDONED = "quest_abandoned";
    public static final String GOAL_DONE = "goal_done";
    public static final String DEATH = "death";
    public static final String RETURN = "return";
    public static final String MILESTONE = "milestone";

    public long at;
    public String type = "";
    public String subject = "";
    public String detail = "";

    public JournalEntry() {
    }

    public JournalEntry(String type, String subject, String detail) {
        this.at = System.currentTimeMillis();
        this.type = type;
        this.subject = subject;
        this.detail = detail;
    }

    /** One line for the prompt, e.g. "3天前 首次抵达 沙漠". */
    public String describe(long now) {
        String when = humanAge(now - at);
        StringBuilder sb = new StringBuilder();
        if (!when.isEmpty()) sb.append(when).append(' ');
        sb.append(kindLabel()).append(' ');
        if (subject != null && !subject.isBlank()) sb.append(subject);
        if (detail != null && !detail.isBlank()) sb.append("（").append(detail).append("）");
        return sb.toString().trim();
    }

    private String kindLabel() {
        return switch (type == null ? "" : type) {
            case FIRST_BIOME -> "首次抵达";
            case FIRST_DIMENSION -> "首次进入";
            case FIRST_CRAFT -> "首次合成";
            case QUEST_ACCEPTED -> "接下任务";
            case QUEST_DONE -> "完成任务";
            case QUEST_ABANDONED -> "放弃任务";
            case GOAL_DONE -> "达成目标";
            case DEATH -> "死亡";
            case RETURN -> "回来了";
            case MILESTONE -> "记录";
            default -> type;
        };
    }

    /** Coarse, relative time. Precision here would read as database output. */
    public static String humanAge(long millis) {
        if (millis < 0) return "";
        long minutes = millis / 60_000L;
        if (minutes < 2) return "刚刚";
        if (minutes < 60) return minutes + "分钟前";
        long hours = minutes / 60;
        if (hours < 24) return hours + "小时前";
        long days = hours / 24;
        if (days < 30) return days + "天前";
        long months = days / 30;
        return months + "个月前";
    }

    public JsonObject toJson() {
        return GSON.toJsonTree(this).getAsJsonObject();
    }

    public static JournalEntry fromJson(JsonObject obj) {
        JournalEntry entry = new JournalEntry();
        if (obj == null) return entry;
        if (obj.has("at") && !obj.get("at").isJsonNull()) entry.at = obj.get("at").getAsLong();
        if (obj.has("type") && !obj.get("type").isJsonNull()) entry.type = obj.get("type").getAsString();
        if (obj.has("subject") && !obj.get("subject").isJsonNull()) entry.subject = obj.get("subject").getAsString();
        if (obj.has("detail") && !obj.get("detail").isJsonNull()) entry.detail = obj.get("detail").getAsString();
        return entry;
    }
}
