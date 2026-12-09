package com.minesystem.tasks;

import com.mojang.logging.LogUtils;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import org.slf4j.Logger;

/**
 * Hands a quest's rewards over.
 *
 * <p>The awkward part of a client-side companion: giving a player an item is the server's
 * job, and this mod has no server half. The only route that does not desync the world is to
 * ask the server the way a player would - the {@code /give} and {@code /xp} commands - which
 * needs the permission to run them. So a reward is either granted, or left waiting with the
 * reason attached; it is never faked, because a stack of items conjured into the client's
 * copy of the inventory would vanish at the next server sync and take the player's trust
 * with it.
 *
 * <p>The decision - what would be run, and whether it can be - is a pure function
 * ({@link #plan}), so the rules can be checked without a client. {@link #grant} is the part
 * that touches the world.
 */
@OnlyIn(Dist.CLIENT)
public final class RewardGrant {

    private static final Logger LOGGER = LogUtils.getLogger();

    /** Permission level needed to run a give/xp command. */
    private static final int COMMAND_PERMISSION = 2;

    private RewardGrant() {
    }

    /** The outcome of one reward. */
    public enum Outcome {
        /** Handed over. */
        GRANTED,
        /** Nothing to hand over: a text reward, or one already granted. */
        SETTLED,
        /** Wanted, but this player may not run the command that would deliver it. */
        NO_PERMISSION,
        /** The item id is not a real item, so there is nothing to give. */
        UNKNOWN_TARGET,
        /** Wanted and deliverable, but not yet asked for. */
        PENDING,
        /** The other side has no quest authority, so nothing here can be paid at all. */
        NO_SERVER
    }

    /**
     * What a reward amounts to, without touching anything.
     *
     * @param command the command that would deliver it, or null for a text reward
     * @param outcome what would happen: {@code PENDING} when everything is in place
     */
    public record Plan(String command, Outcome outcome) {
    }

    /**
     * Works out what a reward needs, given whether the player may run commands and how to tell
     * whether an item id is real.
     *
     * <p>Split from the granting so the rules - which reward type becomes which command, what
     * an unknown item means, that a text reward needs nothing - are testable on their own. The
     * item check is passed in rather than looked up here because a registry lookup needs a
     * running game, and a rule that can only be checked in-game is a rule nobody checks.
     *
     * @param itemKnown true when an item id exists in the registry
     */
    public static Plan plan(Reward reward, boolean canRunCommands, java.util.function.Predicate<String> itemKnown) {
        if (reward == null) return new Plan(null, Outcome.SETTLED);
        if (reward.isClaimed()) return new Plan(null, Outcome.SETTLED);
        if (reward.isText()) return new Plan(null, Outcome.SETTLED);

        if (Reward.ITEM.equals(reward.type)) {
            if (reward.target == null || reward.target.isBlank() || !itemKnown.test(reward.target)) {
                return new Plan(null, Outcome.UNKNOWN_TARGET);
            }
            if (!canRunCommands) return new Plan(null, Outcome.NO_PERMISSION);
            return new Plan("give @s " + reward.target + " " + reward.amount, Outcome.PENDING);
        }

        if (Reward.XP.equals(reward.type)) {
            if (!canRunCommands) return new Plan(null, Outcome.NO_PERMISSION);
            return new Plan("xp add @s " + reward.amount, Outcome.PENDING);
        }

        if (Reward.XP_LEVELS.equals(reward.type)) {
            if (!canRunCommands) return new Plan(null, Outcome.NO_PERMISSION);
            return new Plan("xp add @s " + reward.amount + " levels", Outcome.PENDING);
        }

        if (Reward.COMMAND.equals(reward.type)) {
            if (reward.target == null || reward.target.isBlank()) {
                return new Plan(null, Outcome.UNKNOWN_TARGET);
            }
            if (!canRunCommands) return new Plan(null, Outcome.NO_PERMISSION);
            // Leading slash is how a pack writes a command; the dispatcher wants it without.
            String command = reward.target.startsWith("/")
                    ? reward.target.substring(1) : reward.target;
            if (command.isBlank()) return new Plan(null, Outcome.UNKNOWN_TARGET);
            return new Plan(command, Outcome.PENDING);
        }

        // An unknown reward kind is not a thing to guess at: it stays waiting rather than
        // silently turning into nothing.
        return new Plan(null, Outcome.PENDING);
    }

    /** The real plan, against the live item registry. */
    public static Plan plan(Reward reward, boolean canRunCommands) {
        return plan(reward, canRunCommands, RewardGrant::isKnownItem);
    }

    private static boolean isKnownItem(String id) {
        try {
            return com.minesystem.knowledge.KnowledgeSupport.byId(id) != null;
        } catch (Throwable t) {
            // No registry to ask (world not loaded): treat the target as unknown rather than
            // granting something that does not exist.
            return false;
        }
    }

    /**
     * Asks the server to pay a reward.
     *
     * <p>This class no longer pays anything. It used to run {@code /give} through the player's own
     * connection, which worked only for a player with cheats enabled, did nothing on a server that
     * did not grant them, and left the server with no record of what had been promised. Paying a
     * reward means moving an item, and items belong to the server - so the request goes there and
     * the answer comes back as a {@code RewardResultPacket}.
     *
     * <p>What is kept here is the part that is pure: {@link #plan} still says what a reward would
     * come to and why it might not, which is what the pages use to explain a debt, and what the
     * server's own executor mirrors.
     *
     * @return what is known locally; the truth arrives asynchronously, so this is a "sent"/"cannot
     *         send" answer rather than the outcome
     */
    public static Outcome request(String questId, Reward reward) {
        if (reward == null) return Outcome.SETTLED;
        if (reward.isClaimed()) return Outcome.SETTLED;
        if (reward.isText()) return Outcome.SETTLED;
        // Nothing can be paid by a server that is not there, and saying so beats a silent failure.
        if (!com.minesystem.client.ClientQuestAuthority.canReachServer()) {
            return Outcome.NO_SERVER;
        }
        com.minesystem.client.ClientQuestAuthority.claimReward(questId, reward.id);
        return Outcome.PENDING;
    }

    /**
     * Whether rewards can be paid at all, which is now a question about the other side.
     *
     * <p>This replaced a check for cheat permission: the server pays its own rewards, so a player
     * no longer has to enable cheats to be given what a quest promised.
     */
    public static boolean canPay() {
        return com.minesystem.client.ClientQuestAuthority.canReachServer();
    }

    /** A line explaining why a reward is still waiting, for the quest page and the tools. */
    public static String explain(Outcome outcome) {
        return switch (outcome) {
            case GRANTED -> "已发放";
            case SETTLED -> "";
            case NO_PERMISSION -> "待领取：需要开启作弊或管理员权限才能发放";
            case NO_SERVER -> "待领取：" + com.minesystem.client.ClientQuestMirror.absentReason();
            case UNKNOWN_TARGET -> "待领取：物品 id 无法解析";
            case PENDING -> "待领取";
        };
    }
}