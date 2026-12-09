package com.minesystem.server;

import com.minesystem.tasks.Reward;
import com.mojang.logging.LogUtils;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import org.slf4j.Logger;

/**
 * Hands a reward to a player, on the server, without a command.
 *
 * <p>This is the heart of why the mod needed a server half. Inventories belong to the server, so
 * paying a reward means putting the stack in the player's inventory here - exactly what
 * {@code SystemLinkItem.grant} already did for the one item this mod shipped. The previous route
 * (running {@code /give} through the player's own connection) worked only for a player with cheats
 * enabled, did nothing at all on a server that did not grant them, and left the server with no
 * record of what any quest had promised.
 *
 * <p>A command reward is the one kind that has to go through the dispatcher, because only a command
 * can express it. That is safe by construction: it runs as the player, so the server decides
 * whether they may - and a refusal is reported rather than swallowed.
 */
public final class ServerRewards {

    private static final Logger LOGGER = LogUtils.getLogger();

    /** What became of one reward. */
    public enum Outcome {
        GRANTED,
        /** Nothing to hand over: a text reward, or one already paid. */
        SETTLED,
        /** The item id is not an item, so there is nothing to give. */
        UNKNOWN_TARGET,
        /** A command reward the player is not allowed to run. */
        NO_PERMISSION,
        /** Tried and failed for a reason worth reporting. */
        FAILED
    }

    private ServerRewards() {
    }

    /**
     * Pays one reward.
     *
     * <p>Must run on the server thread: it moves items.
     */
    public static Outcome grant(ServerPlayer player, Reward reward) {
        if (player == null || reward == null) return Outcome.FAILED;
        if (reward.sourceId != null && !reward.sourceId.isBlank()) return Outcome.NO_PERMISSION;
        if (reward.isText()) return Outcome.SETTLED;

        return switch (reward.type) {
            case Reward.ITEM -> giveItem(player, reward);
            case Reward.XP -> {
                player.giveExperiencePoints(reward.amount);
                LOGGER.info("[minesystem] granted {} xp to {}", reward.amount, player.getName().getString());
                yield Outcome.GRANTED;
            }
            case Reward.XP_LEVELS -> {
                player.giveExperienceLevels(reward.amount);
                LOGGER.info("[minesystem] granted {} levels to {}", reward.amount, player.getName().getString());
                yield Outcome.GRANTED;
            }
            case Reward.COMMAND -> runCommand(player, reward);
            // Shop points: written by a pack author on a goal or quest, or resolved by the server
            // from its tier table on a quest the agent wrote (see ShopRules.settleAgentRewards).
            case Reward.POINTS -> com.minesystem.shop.ShopService.grantPoints(player, reward.amount, "reward", reward.note);
            // A kind we do not know is not something to guess at: it stays unpaid and says so.
            default -> Outcome.FAILED;
        };
    }

    /**
     * Puts an item in the player's inventory, dropping it if there is no room.
     *
     * <p>Dropping rather than failing: a full inventory must not eat a reward the player earned,
     * and an item on the ground at their feet is the same reward with the same owner.
     */
    private static Outcome giveItem(ServerPlayer player, Reward reward) {
        Item item = com.minesystem.knowledge.KnowledgeSupport.byId(reward.target);
        if (item == null) return Outcome.UNKNOWN_TARGET;

        int remaining = Math.max(1, reward.amount);
        // Handed over in stack-sized pieces so an amount larger than one stack arrives whole.
        while (remaining > 0) {
            int size = Math.min(remaining, new ItemStack(item).getMaxStackSize());
            ItemStack stack = new ItemStack(item, size);
            if (!player.getInventory().add(stack)) player.drop(stack, false);
            remaining -= size;
        }
        LOGGER.info("[minesystem] granted {} x{} to {}",
                reward.target, reward.amount, player.getName().getString());
        return Outcome.GRANTED;
    }

    /** Runs a command reward as the player, so the server decides whether they may. */
    private static Outcome runCommand(ServerPlayer player, Reward reward) {
        String command = reward.target == null ? "" : reward.target.trim();
        if (command.startsWith("/")) command = command.substring(1);
        if (command.isBlank()) return Outcome.UNKNOWN_TARGET;

        MinecraftServer server = player.getServer();
        if (server == null) return Outcome.FAILED;
        try {
            // As the player, with output suppressed: a command reward should not spam their chat.
            // If they may not run it, the dispatcher refuses - which is the answer we want, rather
            // than the reward failing silently or being run with more authority than they have.
            server.getCommands().performPrefixedCommand(
                    player.createCommandSourceStack().withSuppressedOutput(), command);
            LOGGER.info("[minesystem] ran reward command '{}' for {}",
                    command, player.getName().getString());
            return Outcome.GRANTED;
        } catch (Throwable t) {
            LOGGER.warn("[minesystem] reward command '{}' failed: {}", command, t.toString());
            return Outcome.NO_PERMISSION;
        }
    }

    /** A line for the player explaining an outcome, in their language. */
    public static String explain(Outcome outcome) {
        return switch (outcome) {
            case GRANTED -> "已发放";
            case SETTLED -> "";
            case UNKNOWN_TARGET -> "未发放：奖励的物品 id 无法解析";
            case NO_PERMISSION -> "未发放：该指令需要更高权限";
            case FAILED -> "未发放：发放失败";
        };
    }
}