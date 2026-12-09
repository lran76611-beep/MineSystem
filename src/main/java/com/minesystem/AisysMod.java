package com.minesystem;

import com.minesystem.agent.AgentLoop;
import com.minesystem.avatar.HudAvatar;
import com.minesystem.voice.VoiceController;
import com.minesystem.agent.ToolRegistry;
import com.minesystem.chat.ChatStore;
import com.minesystem.client.AisysKeyBindings;
import com.minesystem.client.AuiFontFallbackCompat;
import com.minesystem.config.AisysConfig;
import com.minesystem.llm.LlmClient;
import com.minesystem.llm.LlmSources;
import com.minesystem.knowledge.ItemInfoTool;
import com.minesystem.knowledge.McModTool;
import com.minesystem.knowledge.RecipeTool;
import com.minesystem.knowledge.WikiTool;
import com.minesystem.tasks.QuestTools;
import com.mojang.logging.LogUtils;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.fml.ModLoadingContext;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent;
import net.minecraftforge.fml.event.lifecycle.FMLCommonSetupEvent;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import org.slf4j.Logger;

/**
 * MineSystem — an LLM "system" agent mod.
 */
@Mod(AisysMod.MODID)
public final class AisysMod
{
    public static final String MODID = "minesystem";
    private static final Logger LOGGER = LogUtils.getLogger();

    private static ToolRegistry toolRegistry;
    private static AgentLoop agentLoop;
    private static ChatStore chatStore;
    private static LlmSources sources;
    private static com.minesystem.voice.VoiceSettings voiceSettings;
    private static com.minesystem.proactive.ProactiveSettings proactiveSettings;
    private static com.minesystem.config.PromptSettings promptSettings;
    private static com.minesystem.proactive.ProactiveController proactive;
    private static com.minesystem.voice.TtsAdapterStore ttsAdapters;
    private static HudAvatar hudAvatar;
    private static com.minesystem.client.ReplyNotifier replyNotifier;
    private static VoiceController voice;
    private static com.minesystem.state.CompanionContext companionContext;

    /** Item registry for the single item this mod adds. */
    public static final net.minecraftforge.registries.DeferredRegister<net.minecraft.world.item.Item> ITEMS =
            net.minecraftforge.registries.DeferredRegister.create(
                    net.minecraftforge.registries.ForgeRegistries.Keys.ITEMS, MODID);

    public static final net.minecraftforge.registries.RegistryObject<net.minecraft.world.item.Item> SYSTEM_LINK =
            ITEMS.register("system_link", com.minesystem.item.SystemLinkItem::new);

    public AisysMod(FMLJavaModLoadingContext context)
    {
        IEventBus modBus = context.getModEventBus();

        // 注册 Config
        AisysConfig.register(context);
        // Pack-author switches for the system terminal, and the condition its recipe reads.
        context.registerConfig(net.minecraftforge.fml.config.ModConfig.Type.COMMON,
                com.minesystem.item.TerminalConfig.SPEC, "minesystem-common.toml");
        net.minecraftforge.common.crafting.CraftingHelper.register(
                com.minesystem.item.TerminalRecipeCondition.SERIALIZER);

        // Content registration.
        ITEMS.register(modBus);

        // Initialize the production tool registry; client tools are registered during client setup.
        toolRegistry = new ToolRegistry();
        modBus.addListener(this::commonSetup);

        // Client 专属初始化
        DistExecutor.unsafeRunWhenOn(Dist.CLIENT, () -> () -> {
            modBus.addListener(this::clientSetup);
            modBus.addListener(AisysKeyBindings::registerKeyMappings);
        });
        // No MinecraftForge.EVENT_BUS.register(this): this class has no @SubscribeEvent methods, and
        // registering makes Forge reflect over its getters, whose client-only return types crash a
        // dedicated server (DedicatedServerModInitTest).
    }

    private void commonSetup(FMLCommonSetupEvent event)
    {
        LOGGER.info("[minesystem] common setup — MineSystem v{}", MODID);
        // The network channel is registered on both sides. A dedicated server installs exactly
        // this and nothing else of the mod: it holds the quest definitions, the progress ledger and
        // the rewards, which is what the client cannot do for itself.
        event.enqueueWork(com.minesystem.net.AisysNetwork::register);
        event.enqueueWork(com.minesystem.net.ActivityNetwork::register);
        event.enqueueWork(com.minesystem.net.ActivityEnvironmentNetwork::register);
    }

    private void clientSetup(FMLClientSetupEvent event)
    {
        LOGGER.info("[minesystem] client setup — initializing AgentLoop");
        // AUI's vanilla-font fallback does not flush its pending colour batch, so
        // page fills vanish once text renders from the fallback. See the class doc.
        AuiFontFallbackCompat.install();
        // Custom elements AUI's own scan does not cover, and the card library.
        com.minesystem.knowledge.ItemIconElement.register();
        // Watches for a frozen client and dumps thread stacks when it sees one: a freeze cannot be
        // diagnosed from timestamps alone, which is what a save appearing to hang cost to learn.
        com.minesystem.diag.StallWatchdog.start();
        com.minesystem.knowledge.CardStore.init(
                net.minecraftforge.fml.loading.FMLPaths.CONFIGDIR.get()
                        .resolve("minesystem/cards").toFile());
        sources = new LlmSources();
        // Voice settings live in voice.json (edited in the API page's audio tab)
        // so keys never pass through Forge's config machinery and edits apply
        // without a restart; the TOML section seeds it exactly once, on first run.
        java.io.File voiceDir = net.minecraftforge.fml.loading.FMLPaths.CONFIGDIR.get()
                .resolve("minesystem").toFile();
        java.util.Map<String, String> voiceSeed = new java.util.HashMap<>();
        voiceSeed.put("voice.enabled", AisysConfig.VOICE_ENABLED.get().toString());
        voiceSeed.put("asr.base_url", AisysConfig.ASR_BASE_URL.get());
        voiceSeed.put("asr.api_key", AisysConfig.ASR_API_KEY.get());
        voiceSeed.put("asr.model", AisysConfig.ASR_MODEL.get());
        voiceSeed.put("asr.language", AisysConfig.ASR_LANGUAGE.get());
        voiceSeed.put("tts.enabled", AisysConfig.TTS_ENABLED.get().toString());
        voiceSeed.put("tts.base_url", AisysConfig.TTS_BASE_URL.get());
        voiceSeed.put("tts.api_key", AisysConfig.TTS_API_KEY.get());
        voiceSeed.put("tts.model", AisysConfig.TTS_MODEL.get());
        voiceSeed.put("tts.voice", AisysConfig.TTS_VOICE.get());
        voiceSeed.put("tts.format", AisysConfig.TTS_FORMAT.get());
        voiceSeed.put("tts.volume", AisysConfig.TTS_VOLUME.get().toString());
        voiceSettings = com.minesystem.voice.VoiceSettings.load(
                new java.io.File(voiceDir, "voice.json"), voiceSeed);
        // Cross-persona wording lives in prompts.json. Existing files are authoritative and are not overwritten.
        promptSettings = com.minesystem.config.PromptSettings.load(
                net.minecraftforge.fml.loading.FMLPaths.CONFIGDIR.get().toFile());
        com.minesystem.agent.SkillStore.load(
                net.minecraftforge.fml.loading.FMLPaths.CONFIGDIR.get().toFile());
        com.minesystem.affinity.AffinityStages.load(
                net.minecraftforge.fml.loading.FMLPaths.CONFIGDIR.get().toFile());
        // Whether the companion may speak first: who and how, in the persona; how
        // often and when to stay quiet, in proactive.json (live, like voice.json).
        proactiveSettings = com.minesystem.proactive.ProactiveSettings.load(
                net.minecraftforge.fml.loading.FMLPaths.CONFIGDIR.get().toFile());
        proactive = new com.minesystem.proactive.ProactiveController(proactiveSettings);
        ttsAdapters = new com.minesystem.voice.TtsAdapterStore(
                new java.io.File(voiceDir, "tts"));
        // Materialise the shipped personas as editable files now, rather than waiting for the
        // first time one happens to be read. "On first run the mod writes its personas out"
        // should not depend on the player saying something: without this the files would
        // appear only once a prompt was built or the HUD spoke a name.
        com.minesystem.persona.PersonaRegistry.seedPresets();
        // The clips ship as MP4 and are expanded into frames here, once, on a background
        // thread: Java has no H.264 decoder, the portrait needs individual frames, and the
        // same motion costs about eight times less space as video. It is worth a background
        // thread because it decodes 452 frames - measured at a few seconds, the clips being
        // decoded in parallel - and nothing waits on it: a clip without its frames simply
        // has no art yet, and the portrait falls back to the still until they are ready.
        Thread expander = new Thread(() -> {
            try {
                int clips = com.minesystem.persona.PersonaArt.expandAll();
                if (clips > 0) {
                    // Both caches hold the pre-expansion view, so both are dropped: the
                    // registry re-reads the personas and the stage re-resolves the art.
                    com.minesystem.persona.PersonaRegistry.invalidate();
                    com.minesystem.client.ui.AisysPortraitStage.invalidatePlan();
                }
            } catch (Throwable t) {
                LOGGER.warn("[minesystem] persona art expansion failed: {}", t.toString());
            }
        }, "Aisys-PersonaArt");
        expander.setDaemon(true);
        expander.start();
        companionContext = new com.minesystem.state.CompanionContext();
        companionContext.refresh();
        chatStore = companionContext.chatStore();
        LlmClient llmClient = new LlmClient();
        agentLoop = new AgentLoop(chatStore, toolRegistry, llmClient);

        hudAvatar = new HudAvatar();
        hudAvatar.init(chatStore);

        replyNotifier = new com.minesystem.client.ReplyNotifier();
        replyNotifier.attachTo(chatStore);

        voice = new VoiceController();
        voice.attachTo(chatStore);
        // Resume the always-on microphone if the stored settings left it on.
        voice.applyListenMode();
        // Keep the IME usable on our HTML pages when IMBlocker is installed.
        com.minesystem.client.AisysImeCompat.registerScreensWithImblocker();

        // Quest tools are client-side: they read the player inventory and a
        // client-scoped store, and the agent loop runs on the client.
        toolRegistry.register(new ItemInfoTool());
        toolRegistry.register(new com.minesystem.knowledge.ItemListTool());
        toolRegistry.register(new com.minesystem.knowledge.EnvironmentTool());
        toolRegistry.register(new com.minesystem.knowledge.InventoryTool());
        toolRegistry.register(new com.minesystem.knowledge.Cards.Make());
        toolRegistry.register(new com.minesystem.knowledge.Cards.Show());
        toolRegistry.register(new com.minesystem.knowledge.Cards.Find());
        toolRegistry.register(new RecipeTool());
        toolRegistry.register(new WikiTool());
        toolRegistry.register(new McModTool());

        // Persona / relationship / roadmap tools.
        toolRegistry.register(new com.minesystem.goals.GoalTools.Query());
        toolRegistry.register(new com.minesystem.goals.GoalGuidanceSkill());
        toolRegistry.register(new com.minesystem.goals.PackRouteTool());
        toolRegistry.register(new com.minesystem.goals.GoalTools.Confirm());
        toolRegistry.register(new com.minesystem.goals.GoalTools.ClaimReward());
        toolRegistry.register(new com.minesystem.affinity.AffinityTools.Query());
        toolRegistry.register(new com.minesystem.affinity.AffinityTools.Adjust());
        toolRegistry.register(new com.minesystem.chat.ChatTools.PinMessage());
        toolRegistry.register(new com.minesystem.chat.ChatTools.ListPinned());

        QuestTools.registerTools(toolRegistry);
        toolRegistry.register(new com.minesystem.goals.RecommendGoalTool());
        toolRegistry.register(new com.minesystem.tasks.RecommendQuestTool());
        toolRegistry.register(new com.minesystem.shop.QueryShopTool());
        toolRegistry.register(new com.minesystem.world.PlayerStatusTool());
        toolRegistry.register(new com.minesystem.agent.SkillTool());

        com.minesystem.dsh.DshPluginBundle.extractTo(
                net.minecraftforge.fml.loading.FMLPaths.CONFIGDIR.get());
        com.minesystem.dsh.ClientMcpHost.ensureStarted();
        installExtensionPoints();
    }

    /**
     * Lets other mods add their own recognizers and world facts.
     *
     * <p>Fired on the client because both registries are client-side: the companion
     * and its prompt only exist on a client. The events carry plain data and the
     * registries install it, so a listener never has to touch a class that may be
     * absent elsewhere.
     */
    private void installExtensionPoints() {
        try {
            com.minesystem.recognize.AisysRegisterRecognizersEvent recognizers =
                    new com.minesystem.recognize.AisysRegisterRecognizersEvent();
            MinecraftForge.EVENT_BUS.post(recognizers);
            for (com.minesystem.recognize.GameplayRecognizer recognizer : recognizers.pending()) {
                com.minesystem.recognize.RecognitionRegistry.register(recognizer);
            }

            com.minesystem.world.AisysRegisterWorldFactsEvent facts =
                    new com.minesystem.world.AisysRegisterWorldFactsEvent();
            MinecraftForge.EVENT_BUS.post(facts);
            for (com.minesystem.world.WorldFactProvider provider : facts.pending()) {
                com.minesystem.world.WorldSnapshot.register(provider);
            }
        } catch (Throwable t) {
            // A third-party registration problem must not stop the client starting.
            LOGGER.warn("[minesystem] extension registration failed: {}", t.toString());
        }
    }

    public static ToolRegistry getToolRegistry() {
        return toolRegistry;
    }

    public static AgentLoop getAgentLoop() {
        return agentLoop;
    }

    public static ChatStore getChatStore() {
        return chatStore;
    }

    public static LlmSources getSources() {
        return sources;
    }

    public static com.minesystem.voice.VoiceSettings getVoiceSettings() {
        return voiceSettings;
    }

    public static com.minesystem.voice.TtsAdapterStore getTtsAdapters() {
        return ttsAdapters;
    }

    public static com.minesystem.proactive.ProactiveSettings getProactiveSettings() {
        return proactiveSettings;
    }

    public static com.minesystem.config.PromptSettings getPromptSettings() {
        return promptSettings;
    }

    public static com.minesystem.proactive.ProactiveController getProactive() {
        return proactive;
    }

    public static HudAvatar getHudAvatar() {
        return hudAvatar;
    }

    public static VoiceController getVoice() {
        return voice;
    }

    public static com.minesystem.client.ReplyNotifier getReplyNotifier() {
        return replyNotifier;
    }

    public static com.minesystem.state.CompanionContext companion() {
        return companionContext;
    }

    /** Called on the client after the local world deletion has succeeded. */
    public static void onLocalWorldDeleted(java.nio.file.Path world) {
        if (companionContext == null || !companionContext.forgetDeletedWorld(world)) return;
        bindChatStore(companionContext.chatStore());
        if (hudAvatar != null) hudAvatar.hide();
    }

    /**
     * Rebinds world-scoped state when the player changes worlds. Called from the
     * client tick; cheap when nothing changed.
     */
    public static void refreshCompanionBinding() {
        if (companionContext == null) return;
        if (!companionContext.refresh()) return;
        // A modpack that ships FTB Quests gets its quest line read here, before anything asks
        // for the quests: the import is a file comparison, so doing it on every world load costs
        // a few stat calls and keeps the line in step with the pack.
        refreshFtbImport();
        // Rebind even an inactive world so consumers cannot retain the departing world's log,
        // pending model work or speech. Presentation remains hidden until explicit activation.
        bindChatStore(companionContext.chatStore());
        com.minesystem.dsh.ClientMcpHost.refreshMetadata();
        if (!companionContext.isActivated()) {
            if (hudAvatar != null) hudAvatar.hide();
            return;
        }
    }

    /**
     * Reads a modpack's FTB quests into our own quest line, if they are there and have changed.
     *
     * <p>Wrapped so a pack with an odd quest file cannot stop the mod from loading: the import is
     * a convenience, and the quest system stands without it.
     */
    private static void refreshFtbImport() {
        // Deliberately nothing. The import writes a goal set, and a goal set belongs to the world's
        // side: the server owns what a reward may be paid for, so it owns the criteria too. Doing it
        // here as well would give one file two writers, and on a server the pack's chapter files are
        // not even on the client's disk. See QuestServerEvents, which imports at server start.
    }

    /**
     * Points every consumer of the conversation at {@code store}: the agent's
     * history, the HUD's bubble, the notifier and the {@link #chatStore} field the
     * screens read.
     *
     * <p>This exists because those consumers used to be repointed by hand, and one
     * of them was missed: switching slots updated the agent, HUD and notifier but
     * not the field the chat page reads, so the page rendered a stale (usually
     * empty) log while replies were written to the real one — reopening the
     * conversation showed no history. Every rebind goes through here now.
     */
    public static void bindChatStore(ChatStore store) {
        if (store == null) return;
        if (chatStore != store && voice != null) voice.onChatStoreChanged();
        chatStore = store;
        // The silence timer follows the conversation; a new save is a new session
        // for the unprompted-speech budget as well.
        if (proactive != null) {
            proactive.attachTo(store);
        }
        if (agentLoop != null) agentLoop.rebindChatStore(store);
        if (hudAvatar != null) hudAvatar.rebindStore(store);
        if (replyNotifier != null) replyNotifier.attachTo(store);
    }
}
