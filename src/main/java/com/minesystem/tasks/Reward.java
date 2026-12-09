package com.minesystem.tasks;

import com.google.gson.Gson;
import com.google.gson.JsonObject;

/**
 * What a quest gives when it is finished.
 *
 * <p>Shaped after FTB Quests' rewards, minus the kinds that need a server: an item, a
 * number of experience points, or simply something to read. A quest may carry several, each
 * granted once - the bookkeeping lives on the reward itself so "already given" cannot be
 * lost by a quest being rewritten.
 *
 * <p>Notice what is <em>not</em> here: a loot table, a choice of one from several, and a
 * command reward. Those are all server-side in FTB and cannot be honoured by a client-side
 * companion; offering them would be offering a button that does nothing.
 */
public class Reward {

    public static final String ITEM = "item";
    public static final String XP = "xp";
    /** Experience levels, which is a different thing from points and a different command. */
    public static final String XP_LEVELS = "xplevel";
    /**
     * A command run as the player.
     *
     * <p>Packs use these for everything that is not an item - a kit, a teleport, a scoreboard
     * entry - and FTB Quests has one too, with a permission level attached. It is safe by
     * construction here: the command goes through the player's own connection, so the server
     * validates it and an op-level command simply fails for a player who is not an op. Nothing
     * is escalated by us running it.
     */
    public static final String COMMAND = "command";
    /**
     * Shop points, credited by the server. {@code target} is the tier id and {@code note} its label;
     * on a quest the agent wrote, the amount is the server's, read from the pack's tier table.
     */
    public static final String POINTS = "points";
    /** No grant at all: a line the player reads, which is what rewards used to be. */
    public static final String TEXT = "text";

    private static final Gson GSON = new Gson();

    /** Stable id within the quest, so a granted reward stays granted. */
    public String id = "";
    /** item / xp / xplevel / command / text */
    public String type = TEXT;
    /** Item id for {@link #ITEM}, the command line for {@link #COMMAND}. */
    public String target = "";
    public int amount = 1;
    /** What to show for this reward, especially when it is only text. */
    public String note = "";
    /** Permission level a {@link #COMMAND} reward needs; 2 is FTB's default for one. */
    public int permissionLevel = 2;
    /**
     * Where this came from, when it was imported rather than written here.
     *
     * <p>Kept so an imported reward can be traced back to the file it was read from, and so the
     * original id is available when something has to be looked up in that file.
     */
    public String sourceId = "";
    /** When it was handed over; 0 means it still has to be. */
    public long claimedAt;

    public Reward() {
    }

    public Reward(String id, String type, String target, int amount, String note) {
        this.id = id;
        this.type = type == null || type.isBlank() ? TEXT : type.trim().toLowerCase();
        this.target = target == null ? "" : target;
        this.amount = Math.max(1, amount);
        this.note = note == null ? "" : note;
    }

    public boolean isClaimed() {
        return claimedAt > 0L;
    }

    /** True when this reward needs nothing from the world and is settled on sight. */
    public boolean isText() {
        return TEXT.equals(type);
    }

    /** True when handing this over means running a command. */
    public boolean isCommand() {
        return COMMAND.equals(type) || ITEM.equals(type) || XP.equals(type) || XP_LEVELS.equals(type);
    }

    /** A short human-readable form, used by the quest page and by the tools. */
    public String describe() {
        String detail = switch (type) {
            case ITEM -> com.minesystem.knowledge.KnowledgeSupport.displayName(target)
                    + (amount > 1 ? " x" + amount : "");
            case XP -> t("minesystem.task.reward.xp", amount);
            case XP_LEVELS -> t("minesystem.task.reward.levels", amount);
            case COMMAND -> note.isBlank() ? t("minesystem.task.reward.command", target) : note;
            case POINTS -> note.isBlank() ? t("minesystem.task.reward.points", amount)
                    : t("minesystem.task.reward.pointsTier", amount, note);
            default -> note.isBlank() ? t("minesystem.task.reward.none") : note;
        };
        return note.isBlank() || TEXT.equals(type) || COMMAND.equals(type) || POINTS.equals(type)
                ? detail : t("minesystem.task.reward.withNote", detail, note);
    }

    public JsonObject toJson() {
        return GSON.toJsonTree(this).getAsJsonObject();
    }

    /** Reward wording in the game's language (see {@link com.minesystem.knowledge.ReceiptText}). */
    private static String t(String key, Object... args) {
        return com.minesystem.knowledge.ReceiptText.t(key, args);
    }
}
