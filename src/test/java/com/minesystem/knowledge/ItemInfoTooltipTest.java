package com.minesystem.knowledge;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** The model must be able to request the actual instance and one explicit keyboard state. */
class ItemInfoTooltipTest {
    @Test
    void preciseSlotIsDiscoverableInTheToolSchema() {
        JsonObject properties = new ItemInfoTool().parametersSchema().getAsJsonObject("properties");
        assertTrue(properties.has("slot"), "an item id cannot identify two differently enchanted stacks");
        assertEquals("string", properties.getAsJsonObject("slot").get("type").getAsString());
        String help = properties.getAsJsonObject("slot").get("description").getAsString();
        assertTrue(help.contains("mainhand"));
        assertTrue(help.contains("main:0"));
        assertTrue(help.contains("armor:0"));
        assertTrue(help.contains("offhand"));
    }

    @Test
    void aSlotOnlyRequestDoesNotRequireARegistryItemName() {
        JsonArray required = new ItemInfoTool().parametersSchema().getAsJsonArray("required");
        assertTrue(required == null || !required.toString().contains("\"item\""),
                "a custom named inventory stack must be selectable without guessing its registry item");
    }

    @Test
    void toolDirectionsDistinguishAdvancedTooltipAndDefaultInstance() {
        String help = new ItemInfoTool().description().toLowerCase(java.util.Locale.ROOT);
        assertTrue(help.contains("tooltip"));
        assertTrue(help.contains("advanced"));
        assertTrue(help.contains("default"));
        assertTrue(help.contains("slot"));
        assertTrue(help.contains("single tooltip capture"));
    }

    @Test
    void inventoryDirectionsExposeUnmergedInstancesForTooltipLookup() {
        String help = new InventoryTool().description().toLowerCase(java.util.Locale.ROOT);
        assertTrue(help.contains("item_info"));
        assertTrue(help.contains("slot"));
        assertTrue(help.contains("instance"));
    }

    @Test
    void missingSelectionIsRejectedBeforeAccessingMinecraft() {
        assertTrue(new ItemInfoTool().execute(new JsonObject()).startsWith("Error"));
    }

    @Test
    void conflictingSelectionIsRejectedBeforeAccessingMinecraft() {
        JsonObject args = new JsonObject();
        args.addProperty("item", "minecraft:diamond_sword");
        args.addProperty("slot", "mainhand");
        assertTrue(new ItemInfoTool().execute(args).startsWith("Error"));
    }

    @Test
    void selectorsAreStrictStringsRatherThanCoercedJsonValues() {
        for (String key : java.util.List.of("item", "slot")) {
            for (String value : java.util.List.of("4", "true", "[]", "{}")) {
                JsonObject args = new JsonObject();
                args.add(key, JsonParser.parseString(value));
                assertTrue(new ItemInfoTool().execute(args).startsWith("Error"), key + "=" + value);
            }
        }
    }

    @Test
    void selectedKeysAreAnOptionalBoundedStringArrayAndAreNegativeCompatibleWith104() {
        JsonObject properties = new ItemInfoTool().parametersSchema().getAsJsonObject("properties");
        assertTrue(properties.has("keys"), "0.15.104 has no selected-key schema property");
        JsonObject keys = properties.getAsJsonObject("keys");
        assertEquals("array", keys.get("type").getAsString());
        assertEquals(8, keys.get("maxItems").getAsInt());
        assertEquals("string", keys.getAsJsonObject("items").get("type").getAsString());
        assertFalse(new ItemInfoTool().parametersSchema().getAsJsonArray("required") != null
                && new ItemInfoTool().parametersSchema().getAsJsonArray("required").toString().contains("keys"));
        String guidance = keys.get("description").getAsString();
        assertTrue(guidance.contains("Omitted or [] means none"));
        assertTrue(guidance.contains("Mouse keys"));
    }

    @Test
    void invalidKeysIncludingNullNonStringAndUnsupportedMouseFailBeforeCollection() {
        for (String value : java.util.List.of("null", "\"shift\"", "[null]", "[1]", "[\"mouse1\"]",
                "[\"unknown_glfw_key\"]", "[\"shift\",\"ctrl\",\"alt\",\"super\",\"a\",\"b\",\"c\",\"d\",\"e\"]")) {
            JsonObject args = new JsonObject();
            args.addProperty("item", "minecraft:stone");
            args.add("keys", JsonParser.parseString(value));
            assertTrue(new ItemInfoTool().execute(args).startsWith("Error: 'keys"), value);
        }
    }

    @Test
    void obfuscatedRunsDoNotRevealTheirUnderlyingText() {
        var line = net.minecraft.network.chat.Component.literal("可见说明 ")
                .append(net.minecraft.network.chat.Component.literal("hidden-lore-secret")
                        .withStyle(net.minecraft.ChatFormatting.OBFUSCATED));
        var snapshot = ItemTooltipSupport.collectAdvanced(null,
                flag -> java.util.List.of(line), () -> null, (stack, elements) -> false);
        assertEquals(ItemTooltipSupport.Status.COMPLETE, snapshot.status());
        String output = String.join("\n", snapshot.lines());
        assertTrue(output.contains("可见说明"));
        assertFalse(output.contains("hidden-lore-secret"),
                "obfuscated source characters are not legible inventory tooltip information");
        String rendered = TooltipSummary.render(snapshot, TooltipKeys.empty(), true);
        assertFalse(rendered.contains("hidden-lore-secret"));
        assertTrue(rendered.contains("[混淆文字]"));
    }

    @Test
    void legacyObfuscationIsMaskedAndResetRestoresVisibleText() {
        assertEquals("开始[混淆文字]结束", ItemTooltipSupport.visibleText(
                net.minecraft.network.chat.Component.literal("开始\u00a7ksecret\u00a7r结束")));
    }

    @Test
    void colorAndLegacyFormattingStayInlineWithTheirVisibleRuns() {
        var mixed = net.minecraft.network.chat.Component.literal("plain ")
                .append(net.minecraft.network.chat.Component.literal("red")
                        .withStyle(style -> style.withColor(net.minecraft.ChatFormatting.RED).withBold(true)));
        var snapshot = ItemTooltipSupport.collectAdvanced(null,
                flag -> java.util.List.of(mixed, net.minecraft.network.chat.Component.literal("legacy §cRED§r reset")),
                () -> null, (stack, elements) -> false);
        String output = TooltipSummary.render(snapshot, TooltipKeys.empty(), true);
        assertTrue(output.contains("[1] plain red [UTF-16 6..9: color=red, bold]"), output);
        assertTrue(output.contains("legacy RED reset [UTF-16 7..10: color=red]"), output);
        String summary = TooltipSummary.render(snapshot, TooltipKeys.empty(), false);
        assertTrue(summary.contains("plain red [UTF-16 6..9: color=red, bold]"));
        List<String> card = ItemTooltipSupport.cardSummary(snapshot);
        assertTrue(card.get(1).contains("plain red [UTF-16 6..9: color=red, bold]"));
        assertTrue(card.get(2).contains("legacy RED reset [UTF-16 7..10: color=red]"));
    }

    @Test
    void visibleStyleMetadataDoesNotSerializeHoverOrClickPayloads() {
        var line = net.minecraft.network.chat.Component.literal("有色说明").withStyle(style -> style
                .withColor(net.minecraft.ChatFormatting.RED).withBold(true).withItalic(true)
                .withHoverEvent(new net.minecraft.network.chat.HoverEvent(
                        net.minecraft.network.chat.HoverEvent.Action.SHOW_TEXT,
                        net.minecraft.network.chat.Component.literal("never-serialize-hidden-hover")))
                .withClickEvent(new net.minecraft.network.chat.ClickEvent(
                        net.minecraft.network.chat.ClickEvent.Action.RUN_COMMAND, "/never-serialize-command")));
        var snapshot = ItemTooltipSupport.collectAdvanced(null,
                flag -> java.util.List.of(line), () -> null, (stack, elements) -> false);
        assertEquals(java.util.List.of("有色说明"), snapshot.lines());
        String output = TooltipSummary.render(snapshot, TooltipKeys.empty(), true);
        assertTrue(output.contains("有色说明 [color=red, bold, italic]"));
        assertFalse((output + snapshot.lines()).contains("never-serialize"));
        assertFalse(output.contains("/never-serialize-command"));
    }

    @Test
    void longTextAndSupplementaryCharactersAreNotSilentlyClipped() {
        String content = "完整😀".repeat(2200);
        var snapshot = ItemTooltipSupport.collectAdvanced(null,
                flag -> java.util.List.of(net.minecraft.network.chat.Component.literal(content)),
                () -> null, (stack, elements) -> false);
        assertEquals(ItemTooltipSupport.Status.COMPLETE, snapshot.status());
        assertEquals(java.util.List.of(content), snapshot.lines());
        String full = TooltipSummary.render(snapshot, TooltipKeys.empty(), true);
        assertTrue(full.contains(content));
    }

    @Test
    void cardExcerptIsBoundedWithoutChangingFullTooltipOrSplittingEmoji() {
        String content = "😀".repeat(900);
        var snapshot = ItemTooltipSupport.collectAdvanced(null,
                flag -> java.util.List.of(net.minecraft.network.chat.Component.literal(content)),
                () -> null, (stack, elements) -> false);
        assertEquals("😀".repeat(400) + "…", ItemTooltipSupport.cardExcerptLine(snapshot.lines().get(0)));
        assertEquals(java.util.List.of(content), snapshot.lines());
        assertEquals("😀".repeat(400), ItemTooltipSupport.cardExcerptLine("😀".repeat(400)));
    }

    @Test
    void fullDetailIsAnExplicitBooleanOptInAndCardsDoNotForceIt() {
        JsonObject properties = new ItemInfoTool().parametersSchema().getAsJsonObject("properties");
        assertEquals("boolean", properties.getAsJsonObject("full_detail").get("type").getAsString());
        String guidance = properties.getAsJsonObject("full_detail").get("description").getAsString();
        assertTrue(guidance.contains("Defaults to false"));
        assertTrue(guidance.contains("as_card does not change this"));
        assertTrue(new ItemInfoTool().description().contains("full_detail=true"));
    }

    @Test
    void nonBooleanFullDetailIsRejectedBeforeMinecraftAccess() {
        JsonObject args = new JsonObject();
        args.addProperty("item", "minecraft:stone");
        args.addProperty("full_detail", "true");
        assertTrue(new ItemInfoTool().execute(args).startsWith("Error: 'full_detail' must be a boolean."));
    }
}
