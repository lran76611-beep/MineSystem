package com.minesystem.server;

import com.minesystem.AisysMod;
import com.minesystem.chat.ModTag;
import com.minesystem.chat.PanelLink;
import com.minesystem.net.AisysNetwork;
import com.minesystem.net.OpenPanelPacket;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.network.PacketDistributor;

/**
 * The server's half of a notice link: it turns a click into an instruction back to the client.
 *
 * <p>It has to exist because a clicked chat line is <em>not</em> run by the client. The click goes
 * to {@code ClientPacketListener.sendUnsignedCommand} - a command packet to the server - and
 * Forge's client-command interception covers only {@code sendCommand}, the path a command takes
 * when the player types it and presses Enter. So {@code /minesystempanel} is registered on both sides:
 * the client's copy opens a panel when the command is typed or suggested, and this copy answers a
 * click by telling the clicking player's own client to open it.
 *
 * <p>Unprivileged on purpose. This opens a page on the screen of the player who asked for it and
 * changes nothing in the world, so a permission level would only mean a notice link that works for
 * an operator and not for anyone else. Nothing arriving here is trusted either: the panel name and
 * the id are checked on the client, and an unknown one is ignored rather than acted on.
 */
@Mod.EventBusSubscriber(modid = AisysMod.MODID)
public final class PanelRelayCommands {

    private PanelRelayCommands() {
    }

    @SubscribeEvent
    public static void register(RegisterCommandsEvent event) {
        CommandDispatcher<CommandSourceStack> dispatcher = event.getDispatcher();
        dispatcher.register(Commands.literal(PanelLink.COMMAND_ROOT)
                .then(Commands.argument("panel", StringArgumentType.word())
                        .executes(PanelRelayCommands::relay)
                        .then(Commands.argument("id", StringArgumentType.string())
                                .executes(PanelRelayCommands::relay)
                                .then(Commands.argument("goalSetId", StringArgumentType.string())
                                        .executes(PanelRelayCommands::relay)))));
    }

    /**
     * Sends the named panel back to the player who ran the command.
     *
     * <p>The id is optional and read leniently: a node without a context for the argument is not an
     * error here, it is the command being run without one.
     */
    private static int relay(CommandContext<CommandSourceStack> ctx) {
        ServerPlayer player = ctx.getSource().getPlayer();
        if (player == null) {
            // A console has no screen to open a page on, and saying so beats a silent no-op.
            // The mod's tag, not the companion's: a dedicated server has no persona to ask, and
            // this line is about the command rather than about her.
            ctx.getSource().sendFailure(Component.literal(
                    ModTag.prefix() + "该命令需要由玩家执行。"));
            return 0;
        }
        String panel = StringArgumentType.getString(ctx, "panel");
        String id = "";
        try {
            id = StringArgumentType.getString(ctx, "id");
        } catch (IllegalArgumentException noIdGiven) {
            // No entry named: the panel opens at its default view, which is a legitimate request.
        }
        String goalSetId = "";
        try {
            goalSetId = StringArgumentType.getString(ctx, "goalSetId");
        } catch (IllegalArgumentException noSetGiven) {
            // Legacy links have only a node id and retain their previous behavior.
        }
        if (!goalSetId.isEmpty() && !PanelLink.GOALS.equals(panel)) return 0;
        AisysNetwork.CHANNEL_INSTANCE.send(PacketDistributor.PLAYER.with(() -> player),
                new OpenPanelPacket(panel, id, goalSetId));
        return 1;
    }
}
