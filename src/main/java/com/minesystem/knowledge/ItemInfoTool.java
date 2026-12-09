package com.minesystem.knowledge;

import com.mojang.datafixers.util.Either;
import com.minesystem.agent.Tool;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.FormattedText;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.tooltip.TooltipComponent;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import net.minecraftforge.client.event.RenderTooltipEvent;
import net.minecraftforge.common.MinecraftForge;

import java.util.ArrayList;
import java.util.List;

/** Looks up registry item facts or one selected keyboard-state tooltip of a live stack. */
@OnlyIn(Dist.CLIENT)
public final class ItemInfoTool implements Tool {

    /** Tags read per item; the receipt names {@link #SHOWN_TAGS}, a card up to {@link #CARD_TAGS}. */
    private static final int MAX_TAGS = 64;
    private static final int SHOWN_TAGS = 8;
    private static final int CARD_TAGS = 24;
    private static final int CANDIDATE_LIMIT = 8;

    @Override public String name() { return "item_info"; }

    @Override public String description() {
        return "Look up an item by name/id (registry default instance) or a live inventory slot for its advanced tooltip. "
                + "Pass optional keys (e.g. [\"shift\"]) for a single tooltip capture with only those keys held. "
                + "Returns concise summary (name, id, mod, tags, tooltip) or matching candidates (if multiple match, ask again with its id); "
                + "set full_detail=true for all visible lines, as_card=true for a card.";
    }

    @Override public JsonObject parametersSchema() {
        JsonObject schema = new JsonObject();
        schema.addProperty("type", "object");
        JsonObject props = new JsonObject();
        JsonObject item = new JsonObject();
        item.addProperty("type", "string");
        item.addProperty("description", "Item id or localized name (use either item or slot).");
        props.add("item", item);
        JsonObject slot = new JsonObject();
        slot.addProperty("type", "string");
        slot.addProperty("description", "Live slot: mainhand, offhand, main:0..main:35, or armor:0..armor:3 (use either item or slot).");
        props.add("slot", slot);
        JsonObject keys = new JsonObject();
        keys.addProperty("type", "array");
        keys.addProperty("maxItems", TooltipKeys.MAX_KEYS);
        keys.addProperty("description", "Optional held keys (up to 8): shift/ctrl/alt/super (or left_/right_), a-z, 0-9, or common GLFW key names. Omitted or [] means none; Mouse keys unsupported.");
        JsonObject keyItem = new JsonObject();
        keyItem.addProperty("type", "string");
        keyItem.addProperty("maxLength", 32);
        keys.add("items", keyItem);
        props.add("keys", keys);
        Cards.addAsCardProperty(props);
        JsonObject fullDetail = new JsonObject();
        fullDetail.addProperty("type", "boolean");
        fullDetail.addProperty("description", "Return every visible tooltip line. Defaults to false; as_card does not change this.");
        props.add("full_detail", fullDetail);
        schema.add("properties", props);
        return schema;
    }

    @Override public String execute(JsonObject args) {
        String invalid = validateArgs(args);
        if (invalid != null) return invalid;
        String query = stringArg(args, "item");
        String selector = args.has("slot") ? args.get("slot").getAsString() : "";
        boolean bySlot = !selector.isEmpty();
        ItemTooltipSupport.Slot slot = bySlot ? ItemTooltipSupport.parseSlot(selector) : null;
        if (bySlot && slot == null) return ReceiptText.error("minesystem.receipt.item.error.slot", selector);
        TooltipKeys.Selection keys;
        try {
            keys = args.has("keys") ? TooltipKeys.parse(args.get("keys")) : TooltipKeys.empty();
        } catch (IllegalArgumentException invalidKeys) {
            return ReceiptText.error("minesystem.receipt.error.generic", invalidKeys.getMessage());
        }
        boolean asCard = Cards.wantsCard(args);
        boolean fullDetail = booleanArg(args, "full_detail");
        String[] advisedItem = {null};
        int[] advisedBaseline = {0};
        String output = KnowledgeSupport.onClientThread(() -> executeOnClientThread(query, selector, slot, bySlot,
                keys, asCard, fullDetail, advisedItem, advisedBaseline),
                ReceiptText.error("minesystem.receipt.item.error.failed"));
        if (advisedItem[0] != null) {
            com.minesystem.affinity.AdvicePublication.itemAdvised(advisedItem[0], advisedBaseline[0]);
        }
        return output;
    }

    private String executeOnClientThread(String query, String selector, ItemTooltipSupport.Slot slot,
                                         boolean bySlot, TooltipKeys.Selection keys,
                                         boolean asCard, boolean fullDetail,
                                         String[] advisedItem, int[] advisedBaseline) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null) return ReceiptText.error("minesystem.receipt.error.noClient");
        Object capturedLevel = minecraft.level;
        LocalPlayer capturedPlayer = minecraft.player;
        if (bySlot && (capturedLevel == null || capturedPlayer == null)) {
            return ReceiptText.error("minesystem.receipt.item.error.slotNeedsWorld");
        }
        if (!sameWorld(minecraft, capturedLevel, capturedPlayer)) {
            return ReceiptText.error("minesystem.receipt.error.worldChanged");
        }
        Facts facts;
        if (bySlot) {
            ItemStack selected = stackAt(capturedPlayer, slot);
            if (selected == null || selected.isEmpty()) {
                return ReceiptText.error("minesystem.receipt.item.error.slotEmpty", selector);
            }
            facts = facts(selected.copy(), true, selector, capturedPlayer, keys);
        } else {
            Item item = KnowledgeSupport.resolve(query);
            if (item == null) return ambiguousOrMissing(query);
            facts = facts(item.getDefaultInstance().copy(), false, "", capturedPlayer, keys);
        }
        if (!sameWorld(minecraft, capturedLevel, capturedPlayer)) {
            return ReceiptText.error("minesystem.receipt.error.worldChanged");
        }
        String text = format(facts, fullDetail);
        if (!asCard) {
            if (!bySlot && facts.id() != null && !facts.id().isBlank()) {
                advisedItem[0] = facts.id();
                advisedBaseline[0] = countInInventory(capturedPlayer, facts.id());
            }
            return text;
        }
        String card = cardFor(facts);
        if (!sameWorld(minecraft, capturedLevel, capturedPlayer)) {
            return ReceiptText.error("minesystem.receipt.error.worldChanged");
        }
        if (!bySlot && facts.id() != null && !facts.id().isBlank()) {
            advisedItem[0] = facts.id();
            advisedBaseline[0] = countInInventory(capturedPlayer, facts.id());
        }
        return text + card;
    }

    static int countInInventory(LocalPlayer player, String itemId) {
        if (player == null || itemId == null || itemId.isBlank()) return 0;
        String wanted = itemId.trim().toLowerCase(java.util.Locale.ROOT);
        int total = 0;
        Inventory inv = player.getInventory();
        for (ItemStack stack : inv.items) total += stackCountIfMatches(stack, wanted);
        for (ItemStack stack : inv.offhand) total += stackCountIfMatches(stack, wanted);
        for (ItemStack stack : inv.armor) total += stackCountIfMatches(stack, wanted);
        return total;
    }

    private static int stackCountIfMatches(ItemStack stack, String wantedLower) {
        if (stack == null || stack.isEmpty()) return 0;
        String id = KnowledgeSupport.idOf(stack.getItem());
        return id != null && wantedLower.equals(id.toLowerCase(java.util.Locale.ROOT)) ? stack.getCount() : 0;
    }

    private static String validateArgs(JsonObject args) {
        if (args == null) return ReceiptText.error("minesystem.receipt.item.error.neither");
        if (args.has("item") && !isString(args.get("item"))) return ReceiptText.error("minesystem.receipt.error.notString", "item");
        if (args.has("slot") && !isString(args.get("slot"))) return ReceiptText.error("minesystem.receipt.error.notString", "slot");
        if (args.has("full_detail") && !isBoolean(args.get("full_detail"))) return ReceiptText.error("minesystem.receipt.error.notBoolean", "full_detail");
        if (args.has("keys")) {
            try {
                TooltipKeys.parse(args.get("keys"));
            } catch (IllegalArgumentException invalidKeys) {
                return ReceiptText.error("minesystem.receipt.error.generic", invalidKeys.getMessage());
            }
        }
        boolean item = args.has("item") && !args.get("item").getAsString().isBlank();
        boolean slot = args.has("slot") && !args.get("slot").getAsString().isBlank();
        if (item && slot) return ReceiptText.error("minesystem.receipt.item.error.both");
        if (!item && !slot) return ReceiptText.error("minesystem.receipt.item.error.neither");
        return null;
    }

    private static boolean isString(JsonElement element) {
        return element != null && element.isJsonPrimitive() && element.getAsJsonPrimitive().isString();
    }

    private static boolean isBoolean(JsonElement element) {
        return element != null && element.isJsonPrimitive() && element.getAsJsonPrimitive().isBoolean();
    }

    private static String stringArg(JsonObject args, String key) {
        return args.has(key) && isString(args.get(key)) ? args.get(key).getAsString().trim() : "";
    }

    private static boolean booleanArg(JsonObject args, String key) {
        return args.has(key) && isBoolean(args.get(key)) && args.get(key).getAsBoolean();
    }

    private static boolean sameWorld(Minecraft minecraft, Object level, LocalPlayer player) {
        return minecraft.level == level && minecraft.player == player;
    }

    private static ItemStack stackAt(LocalPlayer player, ItemTooltipSupport.Slot slot) {
        Inventory inventory = player.getInventory();
        return switch (slot.kind()) {
            case MAIN_HAND -> inventory.getSelected();
            case OFF_HAND -> inventory.offhand.isEmpty() ? null : inventory.offhand.get(0);
            case MAIN -> slot.index() < inventory.items.size() ? inventory.items.get(slot.index()) : null;
            case ARMOR -> slot.index() < inventory.armor.size() ? inventory.armor.get(slot.index()) : null;
        };
    }

    private static String ambiguousOrMissing(String query) {
        List<Item> matches = KnowledgeSupport.candidates(query, CANDIDATE_LIMIT);
        if (matches.isEmpty()) return missing(query);
        List<String> labels = new ArrayList<>();
        for (Item item : matches) {
            labels.add(KnowledgeSupport.displayName(item) + " (" + KnowledgeSupport.idOf(item) + ")");
        }
        return candidateList(query, labels, KnowledgeSupport.candidateCount(query));
    }

    static String missing(String query) {
        return ReceiptText.t("minesystem.receipt.item.notFound", query);
    }

    /** Several items share the name: list them. Asking again with one ID is said in the description. */
    static String candidateList(String query, List<String> labels, int total) {
        Receipt receipt = Receipt.of(total > labels.size()
                ? ReceiptText.t("minesystem.receipt.item.candidates.part", query, total, labels.size())
                : ReceiptText.t("minesystem.receipt.item.candidates", query, total));
        for (String label : labels) receipt.row("- " + label);
        return receipt.build();
    }

    record Facts(String id, String name, String mod, int maxStack, boolean block,
                         List<String> tags, boolean actual, String selector, int count,
                         ItemTooltipSupport.Snapshot tooltip, TooltipKeys.Selection keys) {
    }

    private static Facts facts(ItemStack stack, boolean actual, String selector, LocalPlayer player,
                               TooltipKeys.Selection keys) {
        Item item = stack.getItem();
        String id = KnowledgeSupport.idOf(item);
        String namespace = id.contains(":") ? id.substring(0, id.indexOf(':')) : "minecraft";
        List<String> tags = new ArrayList<>();
        try (var stream = stack.getTags()) {
            stream.limit(MAX_TAGS).forEach(tag -> tags.add(tag.location().toString()));
        } catch (Throwable ignored) {
            // Tags are secondary metadata; the tooltip itself must still report its own status honestly.
        }
        long window = Minecraft.getInstance().getWindow().getWindow();
        ItemTooltipSupport.Snapshot tooltip = ItemTooltipSupport.collectSnapshot(window, keys,
                player == null
                        ? () -> ItemTooltipSupport.unavailable("No current player is available for the advanced tooltip.")
                        : () -> ItemTooltipSupport.collectAdvanced(stack,
                                flag -> stack.getTooltipLines(player, flag),
                                () -> stack.getTooltipImage().orElse(null), ItemInfoTool::gatherComponents));
        return new Facts(id, ItemTooltipSupport.visibleText(stack.getHoverName()), namespace, stack.getMaxStackSize(),
                stack.getItem() instanceof net.minecraft.world.item.BlockItem,
                List.copyOf(tags), actual, selector, stack.getCount(), tooltip, keys);
    }

    private static boolean gatherComponents(ItemStack stack, List<Either<FormattedText, TooltipComponent>> elements) {
        Minecraft minecraft = Minecraft.getInstance();
        RenderTooltipEvent.GatherComponents event = new RenderTooltipEvent.GatherComponents(
                stack, minecraft.getWindow().getGuiScaledWidth(),
                minecraft.getWindow().getGuiScaledHeight(), elements, -1);
        return MinecraftForge.EVENT_BUS.post(event) || event.isCanceled();
    }

    /** Head line, tags if any, then the tooltip; nothing is said about what is absent or normal. */
    static String format(Facts facts, boolean fullDetail) {
        StringBuilder head = new StringBuilder(ReceiptText.t("minesystem.receipt.item.head", facts.name(), facts.id(),
                modLabel(facts.mod()), facts.maxStack()));
        if (facts.actual()) head.append(ReceiptText.t("minesystem.receipt.item.head.slot", facts.selector(), facts.count()));
        if (facts.block()) head.append(ReceiptText.t("minesystem.receipt.item.head.block"));
        StringBuilder sb = new StringBuilder(head).append('\n');
        String tags = tagLine(facts.tags());
        if (!tags.isEmpty()) sb.append(tags).append('\n');
        sb.append(TooltipSummary.render(facts.tooltip(), facts.keys(), fullDetail));
        return sb.toString().trim();
    }

    static String modLabel(String namespace) {
        return "minecraft".equals(namespace) ? ReceiptText.t("minesystem.receipt.item.vanilla") : namespace;
    }

    static String tagLine(List<String> tags) {
        if (tags.isEmpty()) return "";
        String shown = String.join(", ", tags.subList(0, Math.min(SHOWN_TAGS, tags.size())));
        if (tags.size() > SHOWN_TAGS) shown += ReceiptText.t("minesystem.receipt.item.tags.more", tags.size() - SHOWN_TAGS);
        return Receipt.bound(ReceiptText.t("minesystem.receipt.item.tags", shown));
    }

    private static String cardFor(Facts facts) {
        try {
            List<KnowledgeCard.Section> sections = new ArrayList<>();
            List<String> basics = new ArrayList<>();
            basics.add("ID：" + facts.id());
            basics.add("来源：" + (facts.actual()
                    ? "槽位 " + facts.selector() + " 的背包实例，数量 " + facts.count()
                    : "注册表 DEFAULT INSTANCE（默认模板）"));
            basics.add("来自：" + facts.mod());
            basics.add("最大堆叠：" + facts.maxStack());
            basics.add(facts.block() ? "是方块" : "不是方块");
            sections.add(KnowledgeCard.Section.of("基本信息", basics));
            if (!facts.tags().isEmpty()) sections.add(KnowledgeCard.Section.of("标签",
                    facts.tags().subList(0, Math.min(CARD_TAGS, facts.tags().size()))));
            sections.add(KnowledgeCard.Section.of("提示摘要（keys: " + facts.keys().displayNames() + "）",
                    ItemTooltipSupport.cardSummary(facts.tooltip())));
            KnowledgeCard card = Cards.make(KnowledgeCard.KIND_ITEM, facts.name(),
                    "物品信息；高级提示卡片为有界摘要", facts.id(),
                    facts.actual() ? "当前背包槽位实例" : "游戏内物品注册表默认模板", sections,
                    CardTags.authorTags(List.of(facts.mod()), List.of()));
            return Cards.postedNote(card);
        } catch (RuntimeException e) {
            return "\n" + ReceiptText.t("minesystem.receipt.card.failed");
        }
    }
}
