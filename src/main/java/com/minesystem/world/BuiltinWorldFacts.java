package com.minesystem.world;

import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LightLayer;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * The world facts that ship with the mod.
 *
 * <p>Kept deliberately terse. Everything here is prepended to every system prompt,
 * so each line is spending context on every turn; the goal is the few facts that
 * change what the companion would sensibly say, not a dump of world state. Anything
 * that is better fetched on demand belongs in a tool instead.
 */
@OnlyIn(Dist.CLIENT)
final class BuiltinWorldFacts {

    private BuiltinWorldFacts() {
    }

    /**
     * A biome or dimension id as the player reads it ({@code biome.minecraft.plains} → "平原"); a
     * modded id keeps the id after the name, and an id without a name is shown as it is.
     */
    static String named(String prefix, String id) {
        try {
            net.minecraft.resources.ResourceLocation key = net.minecraft.resources.ResourceLocation.tryParse(id);
            if (key == null) return id;
            String lang = prefix + "." + key.getNamespace() + "." + key.getPath().replace('/', '.');
            net.minecraft.locale.Language language = net.minecraft.locale.Language.getInstance();
            if (language == null || !language.has(lang)) return id;
            String name = language.getOrDefault(lang);
            return "minecraft".equals(key.getNamespace()) ? name : name + "（" + id + "）";
        } catch (Throwable unavailable) {
            return id;
        }
    }

    static List<WorldFactProvider> all() {
        return List.of(
                new TimeAndWeather(),
                new Place(),
                new PlayerVitals(),
                new HeldItems());
    }

    /** Time of day, weather and light, so "it's getting dark" is available. */
    private static final class TimeAndWeather implements WorldFactProvider {
        @Override
        public String id() {
            return "time_weather";
        }

        @Override
        public int priority() {
            return 10;
        }

        @Override
        public String describe(WorldFactContext context) {
            Level level = context.level();
            if (level == null) return null;

            long dayTime = level.getDayTime() % 24000L;
            String phase = dayPhase(dayTime);
            StringBuilder sb = new StringBuilder("现在是").append(phase);
            sb.append("（第 ").append(level.getDayTime() / 24000L + 1).append(" 天）");

            if (level.isThundering()) sb.append("，雷雨");
            else if (level.isRaining()) sb.append("，下雨");
            else sb.append("，无降水");

            String biome = context.biomeId();
            if (!biome.isBlank()) sb.append("，群系 ").append(named("biome", biome));

            return sb.toString();
        }

        private static String dayPhase(long dayTime) {
            if (dayTime < 6000) return "清晨";
            if (dayTime < 12000) return "白天";
            if (dayTime < 13800) return "傍晚";
            if (dayTime < 22200) return "夜晚";
            return "深夜";
        }
    }

    /** Where the player is, at a granularity worth mentioning. */
    private static final class Place implements WorldFactProvider {
        @Override
        public String id() {
            return "place";
        }

        @Override
        public int priority() {
            return 20;
        }

        @Override
        public String describe(WorldFactContext context) {
            BlockPos pos = context.position();
            String dimension = context.dimensionId();
            if (dimension.isBlank()) return null;

            String label = switch (dimension.toLowerCase(Locale.ROOT)) {
                case "minecraft:overworld" -> "主世界";
                case "minecraft:the_nether" -> "下界";
                case "minecraft:the_end" -> "末地";
                default -> named("dimension", dimension);
            };
            return "玩家在" + label + "（X " + pos.getX() + " Y " + pos.getY()
                    + " Z " + pos.getZ() + "）";
        }
    }

    /** Only the vitals that would change what the companion says or suggests. */
    private static final class PlayerVitals implements WorldFactProvider {
        @Override
        public String id() {
            return "vitals";
        }

        @Override
        public int priority() {
            return 30;
        }

        @Override
        public String describe(WorldFactContext context) {
            LocalPlayer player = context.player();
            if (player == null) return null;

            List<String> notes = new ArrayList<>();
            float health = player.getHealth();
            float max = player.getMaxHealth();
            if (health <= max * 0.35f) notes.add("血量偏低（" + Math.round(health) + "/" + Math.round(max) + "）");
            if (player.getFoodData().getFoodLevel() <= 6) notes.add("很饿");

            Level level = context.level();
            if (level != null) {
                BlockPos pos = player.blockPosition();
                boolean dark = level.getBrightness(LightLayer.BLOCK, pos) < 4;
                boolean night = level.getDayTime() % 24000L >= 13000L;
                if (level.canSeeSky(pos) && night && dark) notes.add("在露天野外过夜");
                if (player.isInWater() && player.getAirSupply() < 100) notes.add("快憋不住气了");
                if (level.getFluidState(pos).is(FluidTags.LAVA)) notes.add("正在岩浆里");
            }

            if (notes.isEmpty()) return null;
            return "玩家状态：" + String.join("、", notes);
        }
    }

    /** What is in hand, which is usually what a question is about. */
    private static final class HeldItems implements WorldFactProvider {
        @Override
        public String id() {
            return "held";
        }

        @Override
        public int priority() {
            return 40;
        }

        @Override
        public String describe(WorldFactContext context) {
            LocalPlayer player = context.player();
            if (player == null) return null;

            ItemStack main = player.getMainHandItem();
            ItemStack off = player.getOffhandItem();
            List<String> parts = new ArrayList<>();
            if (!main.isEmpty()) parts.add(name(main) + "×" + main.getCount());
            if (!off.isEmpty()) parts.add("副手 " + name(off) + "×" + off.getCount());
            if (parts.isEmpty()) return "玩家空手";
            return "手持：" + String.join("，", parts);
        }

        private static String name(ItemStack stack) {
            try {
                return stack.getHoverName().getString();
            } catch (Throwable t) {
                return "未知物品";
            }
        }
    }
}
