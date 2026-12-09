package com.minesystem.world;

import com.minesystem.AisysMod;
import com.minesystem.activity.ActivityHistoryController;
import com.minesystem.activity.ActivityTimeline;
import com.minesystem.agent.Tool;
import com.minesystem.knowledge.KnowledgeSupport;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LightLayer;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.function.IntFunction;
import java.util.function.Supplier;

/**
 * On-demand snapshot of the player's live in-game surroundings, vitals, recent activity,
 * and recorded world journal entries. Replaces forcing these moving blocks into every
 * ordinary chat turn when the conversation does not depend on them.
 */
@OnlyIn(Dist.CLIENT)
public final class PlayerStatusTool implements Tool {

    static final int DEFAULT_JOURNAL_LIMIT = 8;
    static final int MIN_JOURNAL_LIMIT = 1;
    static final int MAX_JOURNAL_LIMIT = 20;
    static final int ACTIVITY_MAX_CHARS = 1200;

    private final Supplier<String> worldSupplier;
    private final Supplier<String> extraVitalsSupplier;
    private final Supplier<String> activitySupplier;
    private final IntFunction<List<String>> journalSupplier;

    public PlayerStatusTool() {
        this(PlayerStatusTool::defaultWorldSnapshot,
                PlayerStatusTool::defaultExtraVitals,
                PlayerStatusTool::defaultActivity,
                PlayerStatusTool::defaultJournal);
    }

    public PlayerStatusTool(Supplier<String> worldSupplier,
                            Supplier<String> extraVitalsSupplier,
                            Supplier<String> activitySupplier,
                            IntFunction<List<String>> journalSupplier) {
        this.worldSupplier = Objects.requireNonNull(worldSupplier, "worldSupplier");
        this.extraVitalsSupplier = Objects.requireNonNull(extraVitalsSupplier, "extraVitalsSupplier");
        this.activitySupplier = Objects.requireNonNull(activitySupplier, "activitySupplier");
        this.journalSupplier = Objects.requireNonNull(journalSupplier, "journalSupplier");
    }

    @Override
    public String name() {
        return "player_status";
    }

    @Override
    public String description() {
        return "Read the player's live in-game status on demand: current time/weather/biome, "
                + "dimension/coordinates/light, health/hunger/armor/XP/active status effects, "
                + "held items & hotbar overview, recent player activity timeline, and recent world journal entries. "
                + "Call this when the conversation involves the player's current surroundings, safety, coordinates, "
                + "weather/time, what they are holding or doing right now, or situational advice; skip it for casual chat "
                + "or general questions. Use 'list_inventory' for full inventory search or slot inspection.";
    }

    @Override
    public JsonObject parametersSchema() {
        JsonObject schema = new JsonObject();
        schema.addProperty("type", "object");
        JsonObject props = new JsonObject();

        JsonObject section = new JsonObject();
        section.addProperty("type", "string");
        JsonArray allowed = new JsonArray();
        for (String value : new String[]{"all", "now", "activity", "journal"}) {
            allowed.add(value);
        }
        section.add("enum", allowed);
        section.addProperty("description",
                "Which section to read: 'all' (default), 'now' (world/location/vitals/effects/held & hotbar), "
                        + "'activity' (recent activity timeline), or 'journal' (recent recorded world events).");
        props.add("section", section);

        JsonObject journalLimit = new JsonObject();
        journalLimit.addProperty("type", "integer");
        journalLimit.addProperty("minimum", MIN_JOURNAL_LIMIT);
        journalLimit.addProperty("maximum", MAX_JOURNAL_LIMIT);
        journalLimit.addProperty("description",
                "Number of recent journal entries when section is 'all' or 'journal' (default 8, clamped 1..20).");
        props.add("journal_limit", journalLimit);

        schema.add("properties", props);
        return schema;
    }

    @Override
    public String execute(JsonObject args) {
        String rawSection = strArg(args, "section");
        String section = rawSection.isEmpty() ? "all" : rawSection.toLowerCase(Locale.ROOT);
        if (!section.equals("all") && !section.equals("now")
                && !section.equals("activity") && !section.equals("journal")) {
            return "Error: unknown section '" + rawSection + "'; expected all, now, activity, or journal.";
        }

        int journalLimit = clamp(intArg(args, "journal_limit", DEFAULT_JOURNAL_LIMIT),
                MIN_JOURNAL_LIMIT, MAX_JOURNAL_LIMIT);

        List<String> blocks = new ArrayList<>();
        if (section.equals("all") || section.equals("now")) {
            blocks.add(renderNow());
        }
        if (section.equals("all") || section.equals("activity")) {
            blocks.add(renderActivity());
        }
        if (section.equals("all") || section.equals("journal")) {
            blocks.add(renderJournal(journalLimit));
        }
        return String.join("\n\n", blocks).strip();
    }

    private String renderNow() {
        String world = safeGet(worldSupplier);
        String extra = safeGet(extraVitalsSupplier);
        StringBuilder sb = new StringBuilder("## 当前状态\n");
        if (world.isEmpty() && extra.isEmpty()) {
            sb.append("（当前无可用世界或玩家实时状态）");
            return sb.toString();
        }
        if (!world.isEmpty()) {
            sb.append(world);
            if (!extra.isEmpty()) sb.append('\n');
        }
        if (!extra.isEmpty()) {
            sb.append(extra);
        }
        return sb.toString().strip();
    }

    private String renderActivity() {
        String raw = safeGet(activitySupplier);
        String fitted = raw.isEmpty() ? "" : ActivityTimeline.fit(raw, ACTIVITY_MAX_CHARS).strip();
        if (fitted.isEmpty()) {
            return "## 近期活动\n（暂无近期活动记录）";
        }
        return fitted.startsWith("## ") ? fitted : "## 近期活动\n" + fitted;
    }

    private String renderJournal(int limit) {
        List<String> lines;
        try {
            List<String> supplied = journalSupplier.apply(limit);
            lines = supplied == null ? List.of() : supplied;
        } catch (Throwable t) {
            lines = List.of();
        }
        List<String> clean = new ArrayList<>();
        int start = Math.max(0, lines.size() - limit);
        for (int i = start; i < lines.size(); i++) {
            String line = lines.get(i);
            if (line != null && !line.isBlank()) clean.add(line.strip());
        }
        if (clean.isEmpty()) {
            return "## 事件记录\n（暂无记录的事件）";
        }
        StringBuilder sb = new StringBuilder("## 事件记录（最近 ").append(clean.size()).append(" 条）\n");
        for (String line : clean) {
            sb.append("- ").append(line).append('\n');
        }
        return sb.toString().strip();
    }

    private static String safeGet(Supplier<String> supplier) {
        try {
            String value = supplier.get();
            return value == null ? "" : value.strip();
        } catch (Throwable t) {
            return "";
        }
    }

    private static String defaultWorldSnapshot() {
        try {
            String refreshed = KnowledgeSupport.onClientThread(() -> {
                WorldSnapshot.refresh();
                return WorldSnapshot.describe();
            }, null);
            if (refreshed != null) return refreshed;
            return WorldSnapshot.describe();
        } catch (Throwable t) {
            try {
                return WorldSnapshot.describe();
            } catch (Throwable ignored) {
                return "";
            }
        }
    }

    private static String defaultExtraVitals() {
        try {
            return KnowledgeSupport.onClientThread(() -> {
                Minecraft mc = Minecraft.getInstance();
                if (mc == null || mc.level == null || mc.player == null) return "";
                LocalPlayer player = mc.player;
                Level level = mc.level;

                StringBuilder sb = new StringBuilder();
                sb.append("生命 ").append(Math.round(player.getHealth())).append('/')
                        .append(Math.round(player.getMaxHealth()))
                        .append("，饥饿 ").append(player.getFoodData().getFoodLevel()).append("/20")
                        .append("，护甲 ").append(player.getArmorValue())
                        .append("，经验等级 ").append(player.experienceLevel);

                BlockPos pos = player.blockPosition();
                int blockLight = level.getBrightness(LightLayer.BLOCK, pos);
                int skyLight = level.getBrightness(LightLayer.SKY, pos);
                sb.append("\n光照：方块 ").append(blockLight).append(" / 天空 ").append(skyLight);

                Collection<MobEffectInstance> activeEffects = player.getActiveEffects();
                if (activeEffects == null || activeEffects.isEmpty()) {
                    sb.append("\n状态效果：无");
                } else {
                    List<String> effects = new ArrayList<>();
                    for (MobEffectInstance effect : activeEffects) {
                        if (effect == null || effect.getEffect() == null) continue;
                        String name = effectName(effect);
                        int amp = effect.getAmplifier();
                        int ticks = effect.getDuration();
                        String dur = ticks < 0 ? "永久" : (Math.max(0, ticks / 20) + "s");
                        effects.add(name + (amp > 0 ? " " + (amp + 1) + "级" : "") + "（" + dur + "）");
                    }
                    sb.append("\n状态效果：").append(effects.isEmpty() ? "无" : String.join("、", effects));
                }

                var inventory = player.getInventory();
                List<String> hotbar = new ArrayList<>();
                if (inventory != null && inventory.items != null) {
                    int selected = inventory.selected;
                    int bound = Math.min(9, inventory.items.size());
                    for (int slot = 0; slot < bound; slot++) {
                        ItemStack stack = inventory.items.get(slot);
                        if (stack == null || stack.isEmpty()) continue;
                        String marker = slot == selected ? "*" : "";
                        hotbar.add("[" + (slot + 1) + marker + "] " + stackName(stack) + "×" + stack.getCount());
                    }
                }
                sb.append("\n快捷栏：").append(hotbar.isEmpty() ? "空" : String.join("，", hotbar));
                return sb.toString();
            }, "");
        } catch (Throwable t) {
            return "";
        }
    }

    private static String effectName(MobEffectInstance effect) {
        try {
            String value = effect.getEffect().getDisplayName().getString();
            return value == null || value.isBlank() ? "未知效果" : value;
        } catch (Throwable t) {
            return "未知效果";
        }
    }

    private static String stackName(ItemStack stack) {
        try {
            String value = stack.getHoverName().getString();
            return value == null || value.isBlank() ? "未知物品" : value;
        } catch (Throwable t) {
            return "未知物品";
        }
    }

    private static String defaultActivity() {
        try {
            String captured = ActivityHistoryController.capture();
            return captured == null ? "" : captured;
        } catch (Throwable t) {
            return "";
        }
    }

    private static List<String> defaultJournal(int limit) {
        try {
            var companion = AisysMod.companion();
            if (companion == null || companion.state() == null || companion.state().journal() == null) {
                return List.of();
            }
            return companion.state().journal().recentLines(limit);
        } catch (Throwable t) {
            return List.of();
        }
    }

    private static String strArg(JsonObject args, String key) {
        if (args == null || !args.has(key) || args.get(key).isJsonNull()) return "";
        try {
            return args.get(key).getAsString().trim();
        } catch (RuntimeException e) {
            return "";
        }
    }

    private static int intArg(JsonObject args, String key, int fallback) {
        if (args == null || !args.has(key) || args.get(key).isJsonNull()) return fallback;
        try {
            if (!args.get(key).isJsonPrimitive() || !args.getAsJsonPrimitive(key).isNumber()) return fallback;
            return args.get(key).getAsInt();
        } catch (RuntimeException e) {
            return fallback;
        }
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }
}
