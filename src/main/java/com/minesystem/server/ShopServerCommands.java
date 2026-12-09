package com.minesystem.server;

import com.minesystem.AisysMod;
import com.minesystem.chat.ModTag;
import com.minesystem.shop.ShopService;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.LongArgumentType;
import com.mojang.brigadier.context.CommandContext;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.EntityArgument;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

import java.util.List;

/**
 * Operator commands for the shop, under the server's own {@code /minesystemserver}.
 *
 * <pre>
 * /minesystemserver shop reload                                re-read config/minesystem/shop and resend it
 * /minesystemserver points &lt;player&gt; get                         a balance
 * /minesystemserver points &lt;player&gt; add|take|set &lt;amount&gt;       change one, for testing or to compensate
 * </pre>
 */
@Mod.EventBusSubscriber(modid = AisysMod.MODID)
public final class ShopServerCommands {

    private ShopServerCommands() {
    }

    @SubscribeEvent
    public static void register(RegisterCommandsEvent event) {
        CommandDispatcher<CommandSourceStack> dispatcher = event.getDispatcher();
        dispatcher.register(Commands.literal("minesystemserver")
                .requires(source -> source.hasPermission(2))
                .then(Commands.literal("shop")
                        .then(Commands.literal("reload").executes(ShopServerCommands::reload)))
                .then(Commands.literal("points")
                        .then(Commands.argument("player", EntityArgument.player())
                                .then(Commands.literal("get").executes(ctx -> points(ctx, "get")))
                                .then(Commands.literal("add").then(amount("add")))
                                .then(Commands.literal("take").then(amount("take")))
                                .then(Commands.literal("set").then(amount("set"))))));
    }

    private static com.mojang.brigadier.builder.RequiredArgumentBuilder<CommandSourceStack, Long> amount(String op) {
        return Commands.argument("amount", LongArgumentType.longArg(0, 1_000_000_000L))
                .executes(ctx -> points(ctx, op));
    }

    private static int reload(CommandContext<CommandSourceStack> ctx) {
        List<String> problems = ShopService.reload();
        ShopService.syncAll(ctx.getSource().getServer());
        ctx.getSource().sendSystemMessage(Component.literal(ModTag.prefix() + "已重新读取商店配置"
                + (problems.isEmpty() ? "，没有发现问题。" : "，发现 " + problems.size() + " 个问题：")));
        for (String problem : problems.subList(0, Math.min(20, problems.size())))
            ctx.getSource().sendSystemMessage(Component.literal("  - " + problem));
        if (problems.size() > 20)
            ctx.getSource().sendSystemMessage(Component.literal("  ……其余 " + (problems.size() - 20) + " 个见服务端日志"));
        return 1;
    }

    private static int points(CommandContext<CommandSourceStack> ctx, String op) throws com.mojang.brigadier.exceptions.CommandSyntaxException {
        ServerPlayer target = EntityArgument.getPlayer(ctx, "player");
        var server = ctx.getSource().getServer();
        long value = "get".equals(op) ? 0 : LongArgumentType.getLong(ctx, "amount");
        long balance = switch (op) {
            case "add" -> ShopService.adjust(server, target, value, "admin", "");
            case "take" -> ShopService.adjust(server, target, -value, "admin", "");
            case "set" -> ShopService.set(server, target, value);
            default -> ShopService.balance(server, target);
        };
        ctx.getSource().sendSystemMessage(Component.literal(ModTag.prefix()
                + target.getName().getString() + " 的系统积分：" + balance));
        return 1;
    }
}
