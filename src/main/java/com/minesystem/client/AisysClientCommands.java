package com.minesystem.client;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.minesystem.chat.CompanionTag;
import com.minesystem.chat.ModTag;
import com.minesystem.AisysMod;
import com.minesystem.agent.AgentLoop;
import com.minesystem.config.AisysConfig;
import com.minesystem.llm.ProviderSpec;
import net.minecraft.client.Minecraft;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import net.minecraftforge.client.event.RegisterClientCommandsEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

@OnlyIn(Dist.CLIENT)
@Mod.EventBusSubscriber(modid = AisysMod.MODID, value = Dist.CLIENT)
public class AisysClientCommands {

    /**
     * Plays a local audio file and reports the outcome in chat.
     *
     * <p>A relative path is taken from the game directory, so a file dropped there is
     * addressable by name alone. The result is reported rather than only logged: the point
     * is to tell "playback works" apart from "the file was not found", and a player cannot
     * read the log from inside the game.
     */
    /** Pushes stored listen settings into the running voice controller. */
    private static void syncListenMode() {
        com.minesystem.voice.VoiceController voice = com.minesystem.AisysMod.getVoice();
        if (voice != null) voice.applyListenMode();
    }

    private static int playLocalFile(com.mojang.brigadier.context.CommandContext<
            CommandSourceStack> ctx, String raw) {
        com.minesystem.voice.VoiceController voice = AisysMod.getVoice();
        if (voice == null) {
            ctx.getSource().sendFailure(Component.literal(CompanionTag.prefix() + "Voice unavailable."));
            return 0;
        }
        java.io.File file = new java.io.File(raw);
        if (!file.isAbsolute()) {
            file = new java.io.File(
                    net.minecraftforge.fml.loading.FMLPaths.GAMEDIR.get().toFile(), raw);
        }
        if (!file.isFile()) {
            ctx.getSource().sendFailure(Component.literal(CompanionTag.prefix() + "找不到文件: " + file));
            return 0;
        }
        com.minesystem.voice.VoiceSettings settings = com.minesystem.AisysMod.getVoiceSettings();
        float volume = settings == null ? 1.0f : (float) settings.tts.volume;
        String error = voice.playFile(file, volume);
        if (error.isEmpty()) {
            ctx.getSource().sendSystemMessage(Component.literal(
                    CompanionTag.prefix() + "正在播放 " + file.getName()));
            return 1;
        }
        ctx.getSource().sendFailure(Component.literal(CompanionTag.prefix() + "播放失败: " + error));
        return 0;
    }

    @SubscribeEvent
    public static void register(RegisterClientCommandsEvent event) {
        CommandDispatcher<CommandSourceStack> dispatcher = event.getDispatcher();

        // Every /minesystem subcommand requires an activated companion: nothing to talk
        // to, nothing to show, before a persona and slot are chosen.
        dispatcher.register(Commands.literal("minesystem")
                .requires(source -> com.minesystem.AisysMod.companion() != null
                        && com.minesystem.AisysMod.companion().isActivated())
                .then(Commands.literal("chat")
                        .executes(ctx -> {
                            Minecraft.getInstance().setScreen(new AisysChatScreen());
                            return 1;
                        }))
                .then(Commands.literal("quests")
                        .executes(ctx -> {
                            Minecraft.getInstance().setScreen(new AisysQuestScreen());
                            return 1;
                        }))
                .then(Commands.literal("goals")
                        .executes(ctx -> {
                            Minecraft.getInstance().setScreen(new AisysGoalsScreen());
                            return 1;
                        }))
                .then(Commands.literal("affinity")
                        .executes(ctx -> {
                            com.minesystem.state.CompanionState state =
                                    com.minesystem.AisysMod.companion() == null
                                            ? null : com.minesystem.AisysMod.companion().state();
                            if (state == null) {
                                ctx.getSource().sendFailure(Component.literal(CompanionTag.prefix() + "state unavailable"));
                                return 0;
                            }
                            StringBuilder sb = new StringBuilder(CompanionTag.prefix() + "印象：");
                            for (String dimension : com.minesystem.affinity.Affinity.DIMENSIONS) {
                                sb.append(dimension).append('=')
                                        .append(state.affinity().get(dimension)).append(' ');
                            }
                            ctx.getSource().sendSystemMessage(Component.literal(sb.toString().trim()));
                            return 1;
                        }))
                .then(Commands.literal("link")
                        .executes(ctx -> {
                            if (ctx.getSource().getEntity() instanceof net.minecraft.server.level.ServerPlayer player) {
                                com.minesystem.item.SystemLinkItem.grant(player);
                                return 1;
                            }
                            ctx.getSource().sendFailure(Component.literal(CompanionTag.prefix() + "只能由玩家执行。"));
                            return 0;
                        }))
                .then(Commands.literal("voice")
                        .executes(ctx -> {
                            com.minesystem.voice.VoiceController voice =
                                    com.minesystem.AisysMod.getVoice();
                            if (voice == null) {
                                ctx.getSource().sendFailure(Component.literal(CompanionTag.prefix() + "Voice unavailable."));
                                return 0;
                            }
                            com.minesystem.voice.VoiceSettings settings =
                                    com.minesystem.AisysMod.getVoiceSettings();
                            if (settings == null) {
                                ctx.getSource().sendFailure(Component.literal(
                                        CompanionTag.prefix() + "Voice settings unavailable."));
                                return 0;
                            }
                            boolean nowOn = !settings.voiceEnabled;
                            settings.voiceEnabled = nowOn;
                            settings.save();
                            syncListenMode();
                            ctx.getSource().sendSystemMessage(Component.literal(
                                    CompanionTag.prefix() + "Voice " + (nowOn ? "on" : "off")
                                            + " (push-to-talk: V)"));
                            return 1;
                        })
                        .then(Commands.literal("on").executes(ctx -> {
                            com.minesystem.voice.VoiceSettings settings =
                                    com.minesystem.AisysMod.getVoiceSettings();
                            if (settings != null) {
                                settings.voiceEnabled = true;
                                settings.save();
                                syncListenMode();
                            }
                            ctx.getSource().sendSystemMessage(Component.literal(CompanionTag.prefix() + "Voice on"));
                            return 1;
                        }))
                        .then(Commands.literal("off").executes(ctx -> {
                            com.minesystem.voice.VoiceSettings settings =
                                    com.minesystem.AisysMod.getVoiceSettings();
                            if (settings != null) {
                                settings.voiceEnabled = false;
                                settings.save();
                                syncListenMode();
                            }
                            ctx.getSource().sendSystemMessage(Component.literal(CompanionTag.prefix() + "Voice off"));
                            return 1;
                        }))
                        .then(Commands.literal("stop").executes(ctx -> {
                            com.minesystem.voice.VoiceController voice =
                                    com.minesystem.AisysMod.getVoice();
                            if (voice != null) {
                                voice.playback().stop();
                                ctx.getSource().sendSystemMessage(Component.literal(CompanionTag.prefix() + "Playback stopped."));
                            }
                            return 1;
                        }))
                        // Two deliberate test entry points. The voice loop is
                        // record -> transcribe -> reply -> speak, and a fault in any step
                        // looks identical to a fault in the last one; these isolate it.
                        //
                        // play: the last step alone, so no endpoint, key or microphone is
                        //       needed, and an mp3 here proves the bundled decoder rather
                        //       than the JDK's WAV reader.
                        // speak: the last two steps, to check a configured TTS without
                        //        speaking into a microphone.
                        .then(Commands.literal("play")
                                .then(Commands.argument("file", StringArgumentType.greedyString())
                                        .executes(ctx -> playLocalFile(ctx,
                                                StringArgumentType.getString(ctx, "file")))))
                        .then(Commands.literal("speak")
                                .then(Commands.argument("text", StringArgumentType.greedyString())
                                        .executes(ctx -> {
                                            String text = StringArgumentType.getString(ctx, "text");
                                            com.minesystem.voice.VoiceController voice = AisysMod.getVoice();
                                            com.minesystem.voice.VoiceSettings settings =
                                                    com.minesystem.AisysMod.getVoiceSettings();
                                            if (voice == null || settings == null) {
                                                ctx.getSource().sendFailure(Component.literal(CompanionTag.prefix() + "Voice unavailable."));
                                                return 0;
                                            }
                                            // Settings are live (voice.json, edited in the API page's
                                            // audio tab); name the missing piece rather than letting it
                                            // fail later as an HTTP error that reads like a server fault.
                                            if (!settings.tts.enabled) {
                                                ctx.getSource().sendFailure(Component.literal(
                                                        CompanionTag.prefix() + "TTS 关闭中。在 API 页面的「音频 API」打开语音合成即可。"));
                                                return 0;
                                            }
                                            if (settings.tts.apiKey == null || settings.tts.apiKey.isBlank()) {
                                                ctx.getSource().sendFailure(Component.literal(
                                                        CompanionTag.prefix() + "TTS 未填 API Key。在 API 页面的「音频 API」填写即可，无需重启。"));
                                                return 0;
                                            }
                                            voice.speak(text);
                                            String format = settings.tts.format;
                                            ctx.getSource().sendSystemMessage(Component.literal(
                                                    CompanionTag.prefix() + "合成中：" + settings.tts.model
                                                            + "（格式 " + format + "）"
                                                            + ("mp3".equalsIgnoreCase(format)
                                                                    ? "，走自带解码器"
                                                                    : "，走 JDK 解码器")));
                                            return 1;
                                        }))))
                .then(Commands.literal("hud")
                        .executes(ctx -> {
                            com.minesystem.avatar.HudAvatar hud =
                                    com.minesystem.AisysMod.getHudAvatar();
                            if (hud == null) {
                                ctx.getSource().sendFailure(Component.literal(CompanionTag.prefix() + "HUD unavailable."));
                                return 0;
                            }
                            boolean on = hud.toggle();
                            ctx.getSource().sendSystemMessage(Component.literal(CompanionTag.prefix() + "HUD " + (on ? "on" : "off")));
                            return 1;
                        })
                        .then(Commands.literal("on").executes(ctx -> setHud(ctx, true)))
                        .then(Commands.literal("off").executes(ctx -> setHud(ctx, false))))
                // One page, two names. "settings" is what the page is; "sources" is what this command
                // was called before the settings page absorbed the API tab, and it is in older notes.
                .then(Commands.literal("settings").executes(ctx -> openSettings()))
                .then(Commands.literal("sources").executes(ctx -> openSettings()))
                // The recipe index cannot read every modded machine recipe, and a recipe that
                // cannot be read is a question the companion will answer wrongly. This is where
                // that becomes visible instead of looking like a pack with no such recipe.
                .then(Commands.literal("recipes")
                        .then(Commands.literal("diagnose")
                                .executes(ctx -> {
                                    com.minesystem.knowledge.KnowledgeSupport.onClientThread(() -> {
                                        for (String line : com.minesystem.knowledge.RecipeTool
                                                .diagnose().split("\n")) {
                                            ctx.getSource().sendSystemMessage(Component.literal(CompanionTag.prefix() + line));
                                        }
                                        return null;
                                    }, null);
                                    return 1;
                                })))
                .then(Commands.literal("status")
                        .executes(ctx -> {
                            ProviderSpec spec = AisysConfig.resolved();
                            boolean hasKey = spec.apiKey() != null && !spec.apiKey().isBlank();
                            String keyStatus = hasKey ? "minesystem.status.ok" : "minesystem.status.nokey";
                            ctx.getSource().sendSystemMessage(Component.literal(ModTag.prefix())
                                    .append(Component.literal(" Source: " + spec.provider()
                                            + " | Protocol: " + spec.protocol()
                                            + " | Model: " + spec.model()
                                            + " | API Key: "))
                                    .append(Component.translatable(keyStatus)));
                            return 1;
                        }))
                .then(Commands.literal("say")
                        .then(Commands.argument("text", StringArgumentType.greedyString())
                                .executes(ctx -> {
                                    String text = StringArgumentType.getString(ctx, "text");
                                    AgentLoop loop = AisysMod.getAgentLoop();
                                    if (loop == null) {
                                        ctx.getSource().sendFailure(Component.literal(CompanionTag.prefix() + "AgentLoop is not initialized."));
                                        return 0;
                                    }

                                    ctx.getSource().sendSystemMessage(Component.literal(CompanionTag.prefix() + "Thinking..."));

                                    com.minesystem.voice.VoiceController voiceCtrl = AisysMod.getVoice();
                                    AgentLoop.AgentCallback display = new AgentLoop.AgentCallback() {
                                        @Override
                                        public void onChunk(String delta) {
                                            Minecraft.getInstance().execute(() -> {
                                                if (Minecraft.getInstance().player != null) {
                                                    Minecraft.getInstance().player.sendSystemMessage(Component.literal(CompanionTag.prefix() + "chunk " + delta));
                                                }
                                            });
                                        }

                                        @Override
                                        public void onComplete(String fullText) {
                                            Minecraft.getInstance().execute(() -> {
                                                if (Minecraft.getInstance().player != null) {
                                                    Minecraft.getInstance().player.sendSystemMessage(Component.literal("----------------------------------------"));
                                                    Minecraft.getInstance().player.sendSystemMessage(Component.literal(CompanionTag.prefix() + fullText));
                                                    Minecraft.getInstance().player.sendSystemMessage(Component.literal("----------------------------------------"));
                                                }
                                            });
                                        }

                                        @Override
                                        public void onError(String error) {
                                            Minecraft.getInstance().execute(() -> {
                                                if (Minecraft.getInstance().player != null) {
                                                    Minecraft.getInstance().player.sendSystemMessage(Component.literal(CompanionTag.prefix() + "错误: " + error));
                                                }
                                            });
                                        }
                                        @Override
                                        public void onCancelled(String partial) {
                                            onError("已取消");
                                        }

                                        @Override
                                        public void onTruncated(String partial) {
                                            onError("输出已截断");
                                        }
                                    };
                                    loop.sendUserMessage(text, voiceCtrl == null ? display : voiceCtrl.gateReply(display));

                                    return 1;
                                }))
                        .executes(ctx -> {
                            ctx.getSource().sendFailure(Component.translatable("minesystem.command.say.usage"));
                            return 0;
                        }))
                .then(Commands.literal("clear")
                        .executes(ctx -> clearConversation(ctx)))
        );

        // A root of its own, matching the server's, and deliberately not a branch of /aisys.
        //
        // Two reasons. A clicked chat line is sent to the server as a command packet - Forge
        // intercepts only the typed path - so /minesystempanel has to exist on both halves, and /aisys
        // is the player's own command, registered client-side only. And this one carries no
        // "companion activated" requirement, because a notice is only ever sent by a companion that
        // is already online, and the suggested-command fallback has to work when it is.
        dispatcher.register(Commands.literal(com.minesystem.chat.PanelLink.COMMAND_ROOT)
                .then(Commands.argument("panel", StringArgumentType.word())
                        .executes(ctx -> openPanel(ctx, StringArgumentType.getString(ctx, "panel"), ""))
                        .then(Commands.argument("id", StringArgumentType.string())
                                .executes(ctx -> openPanel(ctx,
                                        StringArgumentType.getString(ctx, "panel"),
                                        StringArgumentType.getString(ctx, "id")))
                                .then(Commands.argument("goalSetId", StringArgumentType.string())
                                        .executes(ctx -> openPanel(ctx,
                                                StringArgumentType.getString(ctx, "panel"),
                                                StringArgumentType.getString(ctx, "id"),
                                                StringArgumentType.getString(ctx, "goalSetId")))))));
    }

    /**
     * Forgets the conversation, in memory and on disk.
     *
     * <p>Exists as a command rather than only as a file deletion because the window is
     * held in memory: removing the log while the client runs would leave the loaded
     * history in place and the file would simply be rewritten from it. Clearing has to
     * go through the store to reach both.
     *
     * <p>Refuses mid-reply: the in-flight turn would write its own messages back into
     * the store it is reading from, so the result would be a half-cleared conversation
     * rather than an empty one.
     */
    private static int clearConversation(com.mojang.brigadier.context.CommandContext<CommandSourceStack> ctx) {
        AgentLoop loop = AisysMod.getAgentLoop();
        if (loop != null && loop.isBusy()) {
            ctx.getSource().sendFailure(Component.literal(CompanionTag.prefix() + "正在回复中，先停止再清空。"));
            return 0;
        }
        com.minesystem.chat.ChatStore store = AisysMod.getChatStore();
        if (store == null) {
            ctx.getSource().sendFailure(Component.literal(CompanionTag.prefix() + "对话尚未绑定到世界。"));
            return 0;
        }
        boolean ok = store.clearAll();
        // Clearing a store also ends its presentation session, even though its object stays the same.
        var voice = AisysMod.getVoice();
        if (voice != null) voice.onChatStoreChanged();
        var hud = AisysMod.getHudAvatar();
        if (hud != null) {
            hud.rebindStore(null);
            hud.rebindStore(store);
        }
        // The summary and the cache accounting are readings taken from the conversation, so they go
        // with it: otherwise the next request still carries a summary of what was just deleted.
        if (loop != null) loop.forgetConversation();
        // The chat page may be open and still showing the old transcript; dropping to the
        // world forces it to rebuild from the now-empty store next time it opens.
        if (ok && Minecraft.getInstance().screen instanceof AisysChatScreen) {
            Minecraft.getInstance().setScreen(null);
        }
        ctx.getSource().sendSystemMessage(Component.literal(ok
                ? CompanionTag.prefix() + "对话已清空。"
                : CompanionTag.prefix() + "内存已清空，但日志文件删除失败，请查看日志。"));
        return ok ? 1 : 0;
    }

    private static int setHud(com.mojang.brigadier.context.CommandContext<CommandSourceStack> ctx,
                              boolean on) {
        com.minesystem.avatar.HudAvatar hud = com.minesystem.AisysMod.getHudAvatar();
        if (hud == null) {
            ctx.getSource().sendFailure(Component.literal(CompanionTag.prefix() + "HUD unavailable."));
            return 0;
        }
        hud.setEnabled(on);
        ctx.getSource().sendSystemMessage(Component.literal(CompanionTag.prefix() + "HUD " + (on ? "on" : "off")));
        return 1;
    }

    /**
     * Opens a panel by name, the client half of {@code /minesystempanel}.
     *
     * <p>Typing the command reaches this directly (Forge runs the client copy of a typed command);
     * a clicked chat line reaches it through the server's relay instead. Both end up here, so the
     * two paths cannot drift apart.
     *
     * <p>An unknown name is refused with a message rather than ignored: it can only come from a
     * typo or a hand-edited notice, and silence would look like the command had done nothing.
     */
    private static int openPanel(com.mojang.brigadier.context.CommandContext<CommandSourceStack> ctx,
                                 String panel, String id) {
        return openPanel(ctx, panel, id, "");
    }

    private static int openPanel(com.mojang.brigadier.context.CommandContext<CommandSourceStack> ctx,
                                 String panel, String id, String goalSetId) {
        if (!com.minesystem.chat.PanelLink.isPanel(panel)) {
            // The name arrives as a string, so an unknown one is a typo or a hand-edited notice.
            // Naming the three that exist beats a command that looks like it did nothing.
            ctx.getSource().sendFailure(Component.literal(ModTag.prefix() + panel + "? "
                    + com.minesystem.chat.PanelLink.CARDS + " / "
                    + com.minesystem.chat.PanelLink.QUESTS + " / "
                    + com.minesystem.chat.PanelLink.GOALS));
            return 0;
        }
        if (goalSetId != null && !goalSetId.isBlank()
                && !com.minesystem.chat.PanelLink.GOALS.equals(panel)) return 0;
        com.minesystem.client.AisysPanels.open(panel, id, goalSetId);
        return 1;
    }

    /** Opens the settings page. Shared by the command's two names. */
    private static int openSettings() {
        Minecraft.getInstance().setScreen(new AisysSettingsScreen());
        return 1;
    }
}
