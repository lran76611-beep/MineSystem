package com.minesystem.server;

import com.minesystem.AisysMod;
import com.minesystem.chat.ModTag;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.logging.LogUtils;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import org.slf4j.Logger;

/**
 * The server-side view: what quests the server knows and what it has paid.
 *
 * <p>Deliberately a different command from the client's {@code /aisys}, which is about the
 * companion. This one is about the server's half - the definitions it holds and the ledger it keeps
 * - and it is what an operator needs when a player reports that a reward did not arrive. Without it
 * the only way to answer "did the server pay it?" would be to read a file in the world save.
 *
 * <p>Requires permission level 2, the same as any other command that reports on players.
 */
@Mod.EventBusSubscriber(modid = AisysMod.MODID)
public final class QuestServerCommands {

    private static final Logger LOGGER = LogUtils.getLogger();

    private QuestServerCommands() {
    }

    @SubscribeEvent
    public static void register(RegisterCommandsEvent event) {
        CommandDispatcher<CommandSourceStack> dispatcher = event.getDispatcher();
        dispatcher.register(Commands.literal("minesystemserver")
                .requires(source -> source.hasPermission(2))
                .then(Commands.literal("quests")
                        .executes(ctx -> {
                            ServerPlayer player = ctx.getSource().getPlayer();
                            if (player == null) {
                                ctx.getSource().sendFailure(Component.literal(
                                        ModTag.prefix() + "该命令需要由玩家执行（进度是按玩家记的）。"));
                                return 0;
                            }
                            var summary = QuestAuthority.summary(player);
                            ctx.getSource().sendSystemMessage(Component.literal(
                                    ModTag.prefix() + "服务端任务：" + summary.get("quests").getAsInt() + " 条"
                                            + "，已完成 " + summary.get("completed").getAsInt()
                                            + "，已发放奖励 " + summary.get("paid").getAsInt()
                                            + "，智能体自建 " + summary.get("custom").getAsInt()));
                            return 1;
                        })
                        .then(Commands.literal("reload")
                                .executes(ctx -> {
                                    // The definitions are read from disk, so a pack author editing a
                                    // line expects it to apply without a restart.
                                    com.minesystem.tasks.QuestLines.invalidate();
                                    ServerPlayer player = ctx.getSource().getPlayer();
                                    if (player != null) QuestAuthority.sync(player);
                                    ctx.getSource().sendSystemMessage(Component.literal(
                                            ModTag.prefix() + "已重新读取任务线。"));
                                    LOGGER.info("[minesystem] quest lines reloaded by command");
                                    return 1;
                                })))
                .then(Commands.literal("sync")
                        .executes(ctx -> {
                            ServerPlayer player = ctx.getSource().getPlayer();
                            if (player == null) {
                                ctx.getSource().sendFailure(Component.literal(ModTag.prefix() + "需要由玩家执行。"));
                                return 0;
                            }
                            QuestAuthority.sync(player);
                            ctx.getSource().sendSystemMessage(Component.literal(
                                    ModTag.prefix() + "已重新同步任务与进度。"));
                            return 1;
                        })));
    }
}