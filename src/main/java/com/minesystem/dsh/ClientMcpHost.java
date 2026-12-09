package com.minesystem.dsh;

import com.minesystem.AisysMod;
import com.minesystem.agent.AgentLoop;
import com.minesystem.agent.ToolRegistry;
import com.minesystem.chat.ChatStore;
import com.minesystem.config.AisysConfig;
import com.minesystem.knowledge.CardStore;
import com.minesystem.knowledge.Cards;
import com.minesystem.knowledge.KnowledgeCard;
import com.minesystem.state.CompanionContext;
import com.minesystem.voice.VoiceController;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.logging.LogUtils;
import net.minecraft.client.Minecraft;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import net.minecraftforge.fml.ModList;
import org.slf4j.Logger;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Client-side lifecycle host for {@link LocalMcpServer}, wiring all 9 Minecraft MCP tools
 * (including {@code mc_speak}, {@code mc_send_chat}, and {@code mc_publish_card}) to the live mod.
 */
@OnlyIn(Dist.CLIENT)
public final class ClientMcpHost {

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final Object LOCK = new Object();
    private static final AtomicBoolean SHUTDOWN_HOOK_ADDED = new AtomicBoolean();
    private static LocalMcpServer server;

    private ClientMcpHost() {
    }

    /** Starts the loopback MCP server on the client when enabled in config. */
    public static void ensureStarted() {
        if (!mcpEnabled()) {
            stop();
            return;
        }
        synchronized (LOCK) {
            if (server != null) {
                server.refreshDiscovery();
                return;
            }
            try {
                server = new LocalMcpServer(
                        DshBridgeDiscovery.mcMcpDiscoveryFile(),
                        toolDescriptors(),
                        ClientMcpHost::handleTool,
                        ClientMcpHost::currentHealth);
                if (SHUTDOWN_HOOK_ADDED.compareAndSet(false, true)) {
                    Runtime.getRuntime().addShutdownHook(new Thread(ClientMcpHost::stop, "Aisys-McpShutdown"));
                }
                LOGGER.info("[minesystem] Local MCP server listening on {}", server.mcpUrl());
            } catch (Exception failure) {
                LOGGER.warn("[minesystem] failed to start local MCP server: {}", failure.toString());
            }
        }
    }

    /** Refreshes the discovery metadata when world or companion activation state changes. */
    public static void refreshMetadata() {
        synchronized (LOCK) {
            if (server != null) server.refreshDiscovery();
        }
    }

    public static void stop() {
        synchronized (LOCK) {
            if (server != null) {
                server.close();
                server = null;
            }
        }
    }

    public static boolean isRunning() {
        synchronized (LOCK) {
            return server != null;
        }
    }

    private static boolean mcpEnabled() {
        try {
            return AisysConfig.DSH_MCP_ENABLED.get();
        } catch (Throwable notLoaded) {
            return true;
        }
    }

    private static LocalMcpServer.HealthStatus currentHealth() {
        String version = "";
        try {
            version = ModList.get().getModContainerById(AisysMod.MODID)
                    .map(c -> c.getModInfo().getVersion().toString()).orElse("");
        } catch (Throwable ignored) {
        }
        CompanionContext ctx = AisysMod.companion();
        boolean activated = ctx != null && ctx.isActivated();
        String world = "";
        try {
            world = CompanionContext.worldKey();
            if (world == null) world = "";
        } catch (Throwable ignored) {
        }
        return new LocalMcpServer.HealthStatus(version, world, activated);
    }

    /** Shared tool schema definitions exposed by {@code tools/list}. */
    public static List<LocalMcpServer.ToolDescriptor> toolDescriptors() {
        return List.of(
                new LocalMcpServer.ToolDescriptor(
                        "mc_get_status",
                        "Read current Minecraft player status (health, hunger, coordinates, dimension, biome, companion persona).",
                        objectSchema()),
                new LocalMcpServer.ToolDescriptor(
                        "mc_get_inventory",
                        "Read current Minecraft player inventory, held items, and armor summary.",
                        objectSchema("filter", "string", "Optional item name or ID keyword filter")),
                new LocalMcpServer.ToolDescriptor(
                        "mc_get_quests_and_goals",
                        "Read current tracked quest, active quests, goal line progress, and unclaimed reward hints.",
                        objectSchema("status", "string", "Optional: active, done, or all (default active)")),
                new LocalMcpServer.ToolDescriptor(
                        "mc_search_cards",
                        "Search saved Minecraft knowledge cards with multi-term ranking.",
                        objectSchema("query", "string", "Search query (empty lists latest cards)",
                                "limit", "number", "Max cards to return (default 10)")),
                new LocalMcpServer.ToolDescriptor(
                        "mc_get_card",
                        "Read full structured body of a Minecraft knowledge card by ID.",
                        objectSchemaRequired(List.of("id"), "id", "string", "Knowledge card ID")),
                new LocalMcpServer.ToolDescriptor(
                        "mc_lookup_recipe",
                        "Query real recipes and item facts from the running Minecraft modpack.",
                        objectSchemaRequired(List.of("query"), "query", "string", "Item name or registry ID")),
                new LocalMcpServer.ToolDescriptor(
                        "mc_publish_card",
                        "Create, update, or mention a knowledge card in Minecraft (highlights the K radial wheel badge).",
                        publishCardSchema()),
                new LocalMcpServer.ToolDescriptor(
                        "mc_speak",
                        "Speak directly inside Minecraft as the companion (shows HUD subtitle, expression, optional TTS voice, and writes to chat log).",
                        objectSchemaRequired(List.of("text"), "text", "string", "Reply text to display/speak in Minecraft")),
                new LocalMcpServer.ToolDescriptor(
                        "mc_send_chat",
                        "Send a user message to the in-game companion, running its native dialogue/planning loop and returning the reply.",
                        objectSchemaRequired(List.of("message"), "message", "string", "Message to send to the in-game companion",
                                "timeout_ms", "number", "Optional timeout in ms (default 45000)"))
        );
    }

    private static LocalMcpServer.ToolResult handleTool(String name, JsonObject args) {
        return switch (name) {
            case "mc_get_status" -> runRegisteredTool("player_status", new JsonObject());
            case "mc_get_inventory" -> {
                JsonObject toolArgs = new JsonObject();
                String filter = str(args, "filter");
                if (filter.isBlank()) filter = str(args, "search");
                if (!filter.isBlank()) toolArgs.addProperty("search", filter);
                yield runRegisteredTool("list_inventory", toolArgs);
            }
            case "mc_get_quests_and_goals" -> handleQuestsAndGoals(args);
            case "mc_search_cards" -> handleSearchCards(args);
            case "mc_get_card" -> handleGetCard(args);
            case "mc_lookup_recipe" -> handleLookupRecipe(args);
            case "mc_publish_card" -> handlePublishCard(args);
            case "mc_speak" -> handleSpeak(args);
            case "mc_send_chat" -> handleSendChat(args);
            default -> LocalMcpServer.ToolResult.error("Unknown Minecraft MCP tool: " + name);
        };
    }

    private static LocalMcpServer.ToolResult runRegisteredTool(String toolName, JsonObject args) {
        if (!inWorld()) {
            return LocalMcpServer.ToolResult.error("玩家当前尚未进入 Minecraft 存档，请先进入游戏世界。");
        }
        ToolRegistry registry = AisysMod.getToolRegistry();
        if (registry == null) {
            return LocalMcpServer.ToolResult.error("模组工具注册表尚未初始化。");
        }
        String result = registry.execute(toolName, args == null ? "{}" : args.toString());
        return LocalMcpServer.ToolResult.ok(result);
    }

    private static LocalMcpServer.ToolResult handleQuestsAndGoals(JsonObject args) {
        if (!inWorld()) {
            return LocalMcpServer.ToolResult.error("玩家当前尚未进入 Minecraft 存档，请先进入游戏世界。");
        }
        ToolRegistry registry = AisysMod.getToolRegistry();
        if (registry == null) return LocalMcpServer.ToolResult.error("模组工具注册表尚未初始化。");
        JsonObject questArgs = new JsonObject();
        String status = str(args, "status");
        if (!status.isBlank()) questArgs.addProperty("status", status);
        String quests = registry.execute("query_quests", questArgs.toString());
        String goals = registry.execute("query_goals", "{}");
        return LocalMcpServer.ToolResult.ok("【任务】\n" + quests + "\n\n【目标路线】\n" + goals);
    }

    private static LocalMcpServer.ToolResult handleSearchCards(JsonObject args) {
        String query = str(args, "query");
        int limit = 10;
        if (args.has("limit") && args.get("limit").isJsonPrimitive()) {
            try { limit = Math.max(1, Math.min(30, args.get("limit").getAsInt())); } catch (Exception ignored) { }
        }
        List<KnowledgeCard> cards = CardStore.search(query);
        if (cards.isEmpty()) {
            return LocalMcpServer.ToolResult.ok(query.isBlank() ? "知识卡库目前为空。" : "没有匹配「" + query + "」的知识卡。");
        }
        StringBuilder sb = new StringBuilder();
        int shown = Math.min(limit, cards.size());
        sb.append("共找到 ").append(cards.size()).append(" 张知识卡（显示前 ").append(shown).append(" 张）：\n");
        for (int i = 0; i < shown; i++) {
            KnowledgeCard c = cards.get(i);
            CardStore.ReadState st = CardStore.readState(c);
            sb.append("- [").append(c.id).append("] ").append(c.title)
                    .append("（").append(st.name().toLowerCase(Locale.ROOT)).append("）");
            if (c.summary != null && !c.summary.isBlank()) sb.append("：").append(c.summary);
            sb.append('\n');
        }
        return LocalMcpServer.ToolResult.ok(sb.toString().strip());
    }

    private static LocalMcpServer.ToolResult handleGetCard(JsonObject args) {
        String id = str(args, "id");
        if (id.isBlank()) return LocalMcpServer.ToolResult.error("缺少参数 id。");
        KnowledgeCard card = CardStore.get(id);
        if (card == null) return LocalMcpServer.ToolResult.error("找不到知识卡：" + id);
        return LocalMcpServer.ToolResult.ok("[" + card.id + "] " + card.title + "\n" + Cards.formatBody(card));
    }

    private static LocalMcpServer.ToolResult handleLookupRecipe(JsonObject args) {
        if (!inWorld()) {
            return LocalMcpServer.ToolResult.error("查整合包真实配方需要先进入 Minecraft 存档。");
        }
        String query = str(args, "query");
        if (query.isBlank()) return LocalMcpServer.ToolResult.error("缺少参数 query。");
        ToolRegistry registry = AisysMod.getToolRegistry();
        if (registry == null) return LocalMcpServer.ToolResult.error("模组工具注册表尚未初始化。");
        JsonObject recipeArgs = new JsonObject();
        recipeArgs.addProperty("output", query);
        String recipeOut = registry.execute("find_recipes", recipeArgs.toString());
        JsonObject itemArgs = new JsonObject();
        itemArgs.addProperty("item", query);
        String itemOut = registry.execute("item_info", itemArgs.toString());
        return LocalMcpServer.ToolResult.ok("【配方查询】\n" + recipeOut + "\n\n【物品信息】\n" + itemOut);
    }

    private static LocalMcpServer.ToolResult handlePublishCard(JsonObject args) {
        String action = str(args, "action").toLowerCase(Locale.ROOT);
        String id = str(args, "id");
        String title = str(args, "title");
        String summary = str(args, "summary");
        String body = str(args, "body");
        String kind = str(args, "kind");
        String icon = str(args, "icon");
        List<String> tags = new ArrayList<>();
        if (args.has("tags") && args.get("tags").isJsonArray()) {
            for (JsonElement el : args.getAsJsonArray("tags")) {
                if (el != null && el.isJsonPrimitive()) {
                    String t = el.getAsString().strip();
                    if (!t.isEmpty()) tags.add(t);
                }
            }
        }

        if (action.isEmpty()) {
            if (!id.isBlank() && body.isBlank() && summary.isBlank()) action = "mention";
            else if (!id.isBlank()) action = "update";
            else action = "create";
        }

        if ("mention".equals(action)) {
            if (id.isBlank()) return LocalMcpServer.ToolResult.error("mention 操作需要提供已有知识卡的 id。");
            KnowledgeCard card = Cards.deliverExistingCard(id);
            if (card == null) return LocalMcpServer.ToolResult.error("找不到知识卡：" + id);
            return LocalMcpServer.ToolResult.ok("已在游戏内提及知识卡「" + card.title + "」[" + card.id + "]，K 键轮盘已点亮提示角标。");
        }

        List<KnowledgeCard.Section> sections = new ArrayList<>();
        if (!body.isBlank()) {
            sections.add(KnowledgeCard.Section.prose("详情", body));
        }

        if ("update".equals(action)) {
            if (id.isBlank()) return LocalMcpServer.ToolResult.error("update 操作需要提供已有知识卡的 id。");
            KnowledgeCard existing = CardStore.get(id);
            if (existing == null) return LocalMcpServer.ToolResult.error("找不到要更新的知识卡：" + id);
            String nextSummary = summary.isBlank() ? existing.summary : summary;
            List<KnowledgeCard.Section> nextSections = sections.isEmpty() ? existing.sections : sections;
            List<String> nextTags = tags.isEmpty() ? existing.tags : tags;
            KnowledgeCard updated = Cards.update(id, kind, title, nextSummary, icon, "DSH", nextSections, nextTags);
            if (updated == null) return LocalMcpServer.ToolResult.error("找不到要更新的知识卡：" + id);
            return LocalMcpServer.ToolResult.ok("已原地更新知识卡「" + updated.title + "」[" + updated.id + "]，游戏内已标记为更新。");
        }

        if (title.isBlank()) return LocalMcpServer.ToolResult.error("创建新知识卡需要提供 title。");
        KnowledgeCard created = Cards.make(
                kind.isBlank() ? KnowledgeCard.KIND_NOTE : kind,
                title,
                summary.isBlank() ? title : summary,
                icon,
                "DSH",
                sections,
                tags);
        return LocalMcpServer.ToolResult.ok("已创建并推送知识卡「" + created.title + "」[" + created.id + "]，K 键轮盘已亮起未读角标。");
    }

    private static LocalMcpServer.ToolResult handleSpeak(JsonObject args) {
        String text = str(args, "text");
        if (text.isBlank()) return LocalMcpServer.ToolResult.error("缺少要播报的 text 内容。");
        if (!isCompanionReady()) {
            return LocalMcpServer.ToolResult.error("当前尚未进入已激活系统的存档，无法在游戏内播报。");
        }
        ChatStore store = AisysMod.getChatStore();
        if (store == null) return LocalMcpServer.ToolResult.error("聊天存储不可用。");

        JsonObject msg = new JsonObject();
        msg.addProperty("role", "assistant");
        msg.addProperty("content", text);
        msg.addProperty("_source", "dsh");
        store.add(msg);

        VoiceController voice = AisysMod.getVoice();
        if (voice != null) {
            AgentLoop.AgentCallback gated = voice.gateReply(new AgentLoop.AgentCallback() {
                @Override public void onChunk(String delta) { }
                @Override public void onComplete(String fullText) { }
                @Override public void onError(String error) { }
            });
            gated.onChunk(text);
            gated.onComplete(text);
        }
        return LocalMcpServer.ToolResult.ok("已在游戏内以系统身份回复并显示 HUD 字幕：" + text);
    }

    private static LocalMcpServer.ToolResult handleSendChat(JsonObject args) {
        String message = str(args, "message");
        if (message.isBlank()) return LocalMcpServer.ToolResult.error("缺少参数 message。");
        if (!isCompanionReady()) {
            return LocalMcpServer.ToolResult.error("当前尚未进入已激活系统的存档，无法向游戏内系统发话。");
        }
        AgentLoop loop = AisysMod.getAgentLoop();
        if (loop == null) return LocalMcpServer.ToolResult.error("游戏内系统对话引擎尚未初始化。");

        long timeoutMs = 45_000L;
        if (args.has("timeout_ms") && args.get("timeout_ms").isJsonPrimitive()) {
            try {
                timeoutMs = Math.max(5_000L, Math.min(120_000L, args.get("timeout_ms").getAsLong()));
            } catch (Exception ignored) { }
        }

        CompletableFuture<LocalMcpServer.ToolResult> future = new CompletableFuture<>();
        AgentLoop.AgentCallback rawCb = new AgentLoop.AgentCallback() {
            @Override public void onChunk(String delta) { }
            @Override public void onComplete(String fullText) {
                future.complete(LocalMcpServer.ToolResult.ok(
                        fullText == null || fullText.isBlank() ? "（系统已完成响应）" : fullText));
            }
            @Override public void onTruncated(String partial) {
                future.complete(LocalMcpServer.ToolResult.ok(
                        partial == null || partial.isBlank() ? "（系统回复被截断）" : partial));
            }
            @Override public void onError(String error) {
                future.complete(LocalMcpServer.ToolResult.error("系统回复失败：" + error));
            }
        };
        VoiceController voice = AisysMod.getVoice();
        AgentLoop.AgentCallback callback = voice != null ? voice.gateReply(rawCb) : rawCb;

        loop.sendUserMessage(message, callback);
        try {
            return future.get(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (TimeoutException timeout) {
            return LocalMcpServer.ToolResult.ok("已向游戏内系统发出消息，系统仍在思考/查资料中，回复会直接显示在游戏内。");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return LocalMcpServer.ToolResult.error("等待游戏内系统回复时被中断。");
        } catch (Exception failure) {
            return LocalMcpServer.ToolResult.error("等待游戏内系统回复失败：" + failure.getMessage());
        }
    }

    private static boolean inWorld() {
        try {
            Minecraft mc = Minecraft.getInstance();
            return mc != null && mc.player != null && mc.level != null;
        } catch (Throwable unavailable) {
            return false;
        }
    }

    private static boolean isCompanionReady() {
        CompanionContext ctx = AisysMod.companion();
        return inWorld() && ctx != null && ctx.isActivated();
    }

    private static String str(JsonObject obj, String key) {
        return obj != null && obj.has(key) && obj.get(key).isJsonPrimitive() ? obj.get(key).getAsString().strip() : "";
    }

    private static JsonObject objectSchema(String... kvTriples) {
        return objectSchemaRequired(List.of(), kvTriples);
    }

    private static JsonObject objectSchemaRequired(List<String> required, String... kvTriples) {
        JsonObject schema = new JsonObject();
        schema.addProperty("type", "object");
        JsonObject props = new JsonObject();
        for (int i = 0; i + 2 < kvTriples.length; i += 3) {
            JsonObject p = new JsonObject();
            p.addProperty("type", kvTriples[i + 1]);
            p.addProperty("description", kvTriples[i + 2]);
            props.add(kvTriples[i], p);
        }
        schema.add("properties", props);
        if (required != null && !required.isEmpty()) {
            JsonArray req = new JsonArray();
            for (String r : required) req.add(r);
            schema.add("required", req);
        }
        return schema;
    }

    private static JsonObject publishCardSchema() {
        JsonObject schema = objectSchema(
                "action", "string", "create, update, or mention",
                "id", "string", "Existing card ID (required for update/mention)",
                "kind", "string", "item, mob, structure, event, enchantment, potion, or mechanic",
                "title", "string", "Card title",
                "summary", "string", "One-line conclusion summary",
                "body", "string", "Structured multi-line body",
                "icon", "string", "Optional item ID icon (e.g. minecraft:iron_ingot)");
        JsonObject tags = new JsonObject();
        tags.addProperty("type", "array");
        JsonObject items = new JsonObject();
        items.addProperty("type", "string");
        tags.add("items", items);
        tags.addProperty("description", "Optional tags");
        schema.getAsJsonObject("properties").add("tags", tags);
        return schema;
    }
}
