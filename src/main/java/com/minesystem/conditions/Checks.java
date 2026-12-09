package com.minesystem.conditions;

import com.mojang.logging.LogUtils;
import net.minecraft.advancements.Advancement;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.event.entity.living.LivingDeathEvent;
import net.minecraftforge.event.entity.player.AdvancementEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.event.level.BlockEvent;
import org.slf4j.Logger;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The condition kinds the engine knows, and how each one is detected.
 *
 * <p>Every kind is checked the way its own nature allows, which is the lesson taken from
 * FTB Quests' task types: a state ("have 64 stone") is polled, because there is no event
 * for holding something; a count ("kill 10 zombies", "craft 4 planks") is credited from
 * events, because nothing in the world reports a historical count; a fact ("been to the
 * nether", "earned the achievement") is a flag that only needs to be seen once.
 *
 * <p>An unknown id resolves to {@link #MANUAL}, which has no mechanism at all and waits for
 * an explicit confirmation. Failing that way round matters: a typo in a goal file must not
 * produce a condition that quietly completes itself.
 */
public final class Checks {

    private static final Logger LOGGER = LogUtils.getLogger();

    /** The id used for anything that has no way to be detected on its own. */
    public static final String MANUAL = "manual";

    public static final String COLLECT = "collect";
    public static final String CRAFT = "craft";
    public static final String SMELT = "smelt";
    public static final String KILL = "kill";
    public static final String PLACE = "place";
    public static final String VISIT = "visit";
    public static final String ADVANCEMENT = "advancement";
    public static final String XP = "xp";

    private static final Map<String, ConditionCheck> CHECKS = new LinkedHashMap<>();

    private Checks() {
    }

    static {
        register(new ManualCheck());
        register(new CollectCheck());
        register(new CraftCheck());
        register(new SmeltCheck());
        register(new KillCheck());
        register(new PlaceCheck());
        register(new VisitCheck());
        register(new AdvancementCheck());
        register(new XpCheck());
    }

    private static void register(ConditionCheck check) {
        CHECKS.put(check.id(), check);
    }

    /**
     * The check for an id. The former step kinds {@code chat} and {@code custom} land on
     * {@link #MANUAL}, which is what they effectively always were.
     */
    public static ConditionCheck of(String type) {
        String key = type == null ? "" : type.trim().toLowerCase();
        ConditionCheck check = CHECKS.get(key);
        return check != null ? check : CHECKS.get(MANUAL);
    }

    /** Ids that have a mechanism, for diagnostics and for validating authored data. */
    public static java.util.Set<String> detectedIds() {
        java.util.Set<String> ids = new java.util.LinkedHashSet<>();
        for (ConditionCheck check : CHECKS.values()) {
            if (isDetected(check.id())) ids.add(check.id());
        }
        return ids;
    }

    /** True when this kind can be advanced by a gameplay event. */
    public static boolean isEventDriven(ConditionCheck check) {
        return check != null && check.eventDriven();
    }

    /** True when the type has any mechanism at all (i.e. it is not manual). */
    public static boolean isDetected(String type) {
        return !MANUAL.equals(of(type).id());
    }

    // ---- kinds -------------------------------------------------------------

    /** No mechanism: confirmed by the player or by the model, never by the world. */
    private static final class ManualCheck implements ConditionCheck {
        @Override public String id() { return MANUAL; }
        @Override public ConditionKind kind() { return ConditionKind.FLAG; }
    }

    /**
     * "Have N of something". Polled, and progress keeps the highest count ever seen, so
     * spending the stone later does not undo the step. Tags and bare names are accepted
     * because that is how the goal files are written.
     */
    private static final class CollectCheck implements ConditionCheck {
        @Override public String id() { return COLLECT; }
        @Override public ConditionKind kind() { return ConditionKind.STATE; }
        @Override public int pollSeconds() { return 1; }

        @Override public long observe(Player player, String target) {
            if (player == null) return 0;
            return Targets.countItemsCached(player, target, () -> Targets.countItems(player, target));
        }
    }

    /** Crafting, credited by the result stack - a recipe of 4 planks counts as 4. */
    private static final class CraftCheck implements ConditionCheck {
        @Override public String id() { return CRAFT; }
        @Override public ConditionKind kind() { return ConditionKind.COUNTER; }

        @Override public long credit(Object event, Player player, String target) {
            if (!(event instanceof PlayerEvent.ItemCraftedEvent crafted)
                    || player == null || crafted.getEntity() != player) return 0;
            return creditStack(crafted.getCrafting(), target);
        }
    }

    /** Smelting, credited the same way. */
    private static final class SmeltCheck implements ConditionCheck {
        @Override public String id() { return SMELT; }
        @Override public ConditionKind kind() { return ConditionKind.COUNTER; }

        @Override public long credit(Object event, Player player, String target) {
            if (!(event instanceof PlayerEvent.ItemSmeltedEvent smelted)
                    || player == null || smelted.getEntity() != player) return 0;
            return creditStack(smelted.getSmelting(), target);
        }
    }

    private static long creditStack(ItemStack stack, String target) {
        return Targets.matchesItem(stack, target) ? stack.getCount() : 0;
    }

    /**
     * Kills, credited to the player who struck the blow. Mobs killed by anything else -
     * falling, fire, another mob - are not credited, which is also how FTB treats them.
     */
    private static final class KillCheck implements ConditionCheck {
        @Override public String id() { return KILL; }
        @Override public ConditionKind kind() { return ConditionKind.COUNTER; }

        @Override public long credit(Object event, Player player, String target) {
            if (!(event instanceof LivingDeathEvent death) || death.isCanceled() || player == null) return 0;
            LivingEntity dead = death.getEntity();
            if (dead instanceof Player) return 0;
            net.minecraft.world.entity.Entity attacker = death.getSource().getEntity();
            if (!(attacker instanceof Player)) {
                net.minecraft.world.entity.Entity direct = death.getSource().getDirectEntity();
                if (direct instanceof net.minecraft.world.entity.projectile.Projectile projectile)
                    attacker = projectile.getOwner();
            }
            if (!(attacker instanceof Player killer) || killer != player) return 0;
            return Targets.matchesEntity(dead, target) ? 1 : 0;
        }
    }

    /** Blocks placed, credited to whoever placed them. */
    private static final class PlaceCheck implements ConditionCheck {
        @Override public String id() { return PLACE; }
        @Override public ConditionKind kind() { return ConditionKind.COUNTER; }

        @Override public long credit(Object event, Player player, String target) {
            if (!(event instanceof BlockEvent.EntityPlaceEvent place)) return 0;
            if (!(place.getEntity() instanceof Player placer)) return 0;
            if (player == null || placer != player) return 0;
            return Targets.matchesBlock(place.getPlacedBlock(), target) ? 1 : 0;
        }
    }

    /**
     * Being somewhere: a dimension, a biome fragment, or a depth. A flag rather than a
     * counter - arriving twice is the same fact as arriving once. Polled as well as
     * credited, because a dimension the player is already standing in when a step is
     * created would otherwise never be noticed.
     */
    private static final class VisitCheck implements ConditionCheck {
        @Override public String id() { return VISIT; }
        @Override public ConditionKind kind() { return ConditionKind.FLAG; }
        @Override public int pollSeconds() { return 1; }

        @Override public long observe(Player player, String target) {
            return Targets.matchesVisit(player, target) ? 1 : 0;
        }
    }

    /**
     * An advancement, optionally naming a criterion ({@code ns:path#criterion}).
     *
     * <p>Credited from the earn event, and also from the progress event so a criterion the
     * player completed as part of a larger advancement is not missed. FTB's advancement task
     * works the same way.
     */
    private static final class AdvancementCheck implements ConditionCheck {
        @Override public String id() { return ADVANCEMENT; }
        @Override public ConditionKind kind() { return ConditionKind.FLAG; }
        @Override public boolean eventDriven() { return true; }

        @Override public long credit(Object event, Player player, String target) {
            if (!(event instanceof AdvancementEvent advancement)
                    || player == null || advancement.getEntity() != player) return 0;
            String spec = target == null ? "" : target.trim();
            String criterion = "";
            int hash = spec.indexOf('#');
            if (hash >= 0) {
                criterion = spec.substring(hash + 1).trim();
                spec = spec.substring(0, hash).trim();
            }

            Advancement earned = advancement.getAdvancement();
            if (earned == null) return 0;
            String id = earnedId(earned);
            if (id == null || !id.equalsIgnoreCase(spec)) return 0;

            if (criterion.isEmpty()) return 1;
            // A named criterion is only satisfied when that criterion is the one done.
            if (advancement instanceof AdvancementEvent.AdvancementProgressEvent progress) {
                return criterion.equals(progress.getCriterionName()) ? 1 : 0;
            }
            return 0;
        }

        private static String earnedId(Advancement advancement) {
            try {
                return advancement.getId().toString();
            } catch (Throwable t) {
                LOGGER.debug("[minesystem] advancement id unavailable: {}", t.toString());
                return null;
            }
        }
    }

    /**
     * Experience points earned, credited as they are picked up.
     *
     * <p>A counter, not a state: total XP is a running total the player has accumulated, and
     * re-reading it as a level's worth would go backwards every time they enchanted something.
     * FTB's xp task works the same way, which is why this exists at all - it is one of the
     * kinds an imported pack is most likely to ask for.
     */
    private static final class XpCheck implements ConditionCheck {
        @Override public String id() { return XP; }
        @Override public ConditionKind kind() { return ConditionKind.COUNTER; }

        @Override public long credit(Object event, Player player, String target) {
            if (!(event instanceof net.minecraftforge.event.entity.player.PlayerXpEvent.PickupXp pickup)
                    || player == null || pickup.getEntity() != player) return 0;
            net.minecraft.world.entity.ExperienceOrb orb = pickup.getOrb();
            return orb == null ? 0 : orb.getValue();
        }
    }
}
