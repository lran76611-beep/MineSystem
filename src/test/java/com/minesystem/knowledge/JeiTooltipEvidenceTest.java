package com.minesystem.knowledge;

import mezz.jei.api.gui.ingredient.IRecipeSlotDrawable;
import mezz.jei.api.ingredients.IIngredientType;
import mezz.jei.api.ingredients.ITypedIngredient;
import mezz.jei.api.recipe.RecipeIngredientRole;
import net.minecraft.network.chat.Component;
import net.minecraft.ChatFormatting;
import net.minecraft.world.inventory.tooltip.TooltipComponent;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

class JeiTooltipEvidenceTest {
    private static final IIngredientType<String> TYPE = new IIngredientType<>() {
        @Override public Class<? extends String> getIngredientClass() { return String.class; }
        @Override public String getUid() { return "test:string"; }
    };
    @SuppressWarnings("unchecked") private static <T> T proxy(Class<T> type, java.lang.reflect.InvocationHandler h) {
        return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class[]{type}, h);
    }
    @SuppressWarnings("unchecked") private static ITypedIngredient<?> typed(String value) {
        return proxy(ITypedIngredient.class, (p, m, a) -> switch (m.getName()) {
            case "getType" -> TYPE;
            case "getIngredient" -> value;
            default -> null;
        });
    }
    private static RecipeQuery.RawIngredient raw(String name) {
        return new RecipeQuery.RawIngredient("test:string", "supported", name, "test:" + name, "test:" + name, 1L,
                new RecipeQuery.Value(RecipeQuery.Kind.OTHER, "test:" + name, 1));
    }
    private static IRecipeSlotDrawable drawable(ITypedIngredient<?> shown, List<ITypedIngredient<?>> all,
                                                  java.util.function.Consumer<mezz.jei.api.gui.builder.ITooltipBuilder> callback) {
        return proxy(IRecipeSlotDrawable.class, (p, m, a) -> switch (m.getName()) {
            case "getRole" -> RecipeIngredientRole.OUTPUT;
            case "getSlotName" -> Optional.of("result");
            case "getDisplayedIngredient" -> Optional.ofNullable(shown);
            case "getAllIngredients" -> all.stream();
            case "getTooltip" -> { if (a != null && a.length == 1) callback.accept((mezz.jei.api.gui.builder.ITooltipBuilder) a[0]); yield null; }
            case "isEmpty" -> all.isEmpty();
            case "toString" -> "tooltip-test-slot";
            default -> null;
        });
    }
    private static RecipeQuery.RawIngredient read(ITypedIngredient<?> value) { return raw((String) value.getIngredient()); }

    @Test void productionCapturePreservesLegacyInsertSetRemoveAndRichOrdering() {
        IRecipeSlotDrawable slot = drawable(typed("display"), List.of(typed("display"), typed("alternative")), builder -> {
            builder.add(Component.literal("before").withStyle(ChatFormatting.GOLD));
            builder.add(Component.literal("remove me"));
            builder.add(proxy(TooltipComponent.class, (p, m, a) -> null));
            List<Component> legacy = builder.toLegacyToComponents();
            legacy.add(1, Component.literal("inserted").withStyle(ChatFormatting.RED));
            legacy.set(0, Component.translatable("tooltip.test.localized").withStyle(ChatFormatting.BLUE));
            legacy.remove(2);
            builder.add(Component.literal("after"));
            builder.setIngredient(typed("associated"));
        });
        var captured = JeiSlotEvidence.capture(List.of(slot), JeiTooltipEvidenceTest::read);
        var tooltip = captured.slots().get(0).tooltip();
        assertEquals("test:display", tooltip.displayed().resourceLocation());
        assertEquals("test:associated", tooltip.associated().resourceLocation());
        assertEquals(List.of("text", "text", "non-text", "text"), tooltip.entries().stream().map(RecipeQuery.TooltipEntry::kind).toList());
        assertTrue(tooltip.entries().get(0).componentJson().contains("translate"));
        assertTrue(tooltip.entries().get(0).componentJson().contains("color"));
        assertEquals("tooltip.test.localized", tooltip.entries().get(0).text());
        assertEquals("inserted", tooltip.entries().get(1).text());
        assertEquals("after", tooltip.entries().get(3).text());
        assertEquals("test:alternative", captured.slots().get(0).alternatives().get(1).resourceLocation());
        assertEquals(1, captured.slots().size());
        assertTrue(RecipeQuery.describeRawLayouts(List.of(new RecipeQuery.RawLayout("test:cat", "neutral", captured.slots())))
                .get(1).contains("tooltip[captured]"));
    }

    @Test void callbackFailureKeepsPartialEvidenceAndOpaqueComponentIsExplicit() {
        var slot = drawable(typed("shown"), List.of(typed("shown")), builder -> {
            builder.add(Component.literal("chance: 1/4"));
            builder.add(proxy(TooltipComponent.class, (p, m, a) -> null));
            throw new IllegalStateException("callback");
        });
        var captured = JeiSlotEvidence.capture(List.of(slot), JeiTooltipEvidenceTest::read);
        var tooltip = captured.slots().get(0).tooltip();
        assertTrue(tooltip.status().startsWith("partial-callback-failure"));
        assertEquals(2, tooltip.entries().size());
        assertEquals("opaque-unsupported", tooltip.entries().get(1).status());
        assertTrue(RecipeQuery.describeRawLayouts(List.of(new RecipeQuery.RawLayout("t:c", "neutral", captured.slots())))
                .get(1).contains("opaque"));
    }

    @Test void repeatedOutputSlotsKeepTheirIndependentChanceText() {
        var first = drawable(typed("same"), List.of(typed("same")), b -> b.add(Component.literal("chance 1/5")));
        var second = drawable(typed("same"), List.of(typed("same")), b -> b.add(Component.literal("chance 1/2")));
        var captured = JeiSlotEvidence.capture(List.of(first, second), JeiTooltipEvidenceTest::read);
        assertEquals(List.of("chance 1/5", "chance 1/2"), captured.slots().stream()
                .map(s -> s.tooltip().entries().get(0).text()).toList());
    }

    @Test void captureSeparatesCurrentDisplayFromAlternativesAndHandlesNonDrawableSlots() {
        var view = proxy(mezz.jei.api.gui.ingredient.IRecipeSlotView.class, (p, m, a) -> switch (m.getName()) {
            case "getRole" -> RecipeIngredientRole.INPUT;
            case "getSlotName" -> Optional.empty();
            case "getDisplayedIngredient" -> Optional.of(typed("current"));
            case "getAllIngredients" -> List.of(typed("current"), typed("other")).stream();
            default -> null;
        });
        var captured = JeiSlotEvidence.capture(List.of(view), JeiTooltipEvidenceTest::read);
        assertTrue(captured.inputsComplete(), "unavailable tooltip evidence must not lower recipe ingredient completeness");
        assertEquals("unsupported-not-drawable", captured.slots().get(0).tooltip().status());
        assertEquals("test:current", captured.slots().get(0).tooltip().displayed().resourceLocation());
        assertEquals(List.of("test:current", "test:other"), captured.slots().get(0).alternatives().stream()
                .map(RecipeQuery.RawIngredient::resourceLocation).toList());
        assertThrows(UnsupportedOperationException.class, () -> captured.slots().get(0).tooltip().entries().add(
                new RecipeQuery.TooltipEntry("text", "bad", "", "", "supported")));
    }

    @Test void tooltipEvidenceSurvivesNativeJeiMergeAndProductionTextAndCardProjection() {
        var tooltip = new RecipeQuery.TooltipEvidence("captured", raw("display"), null,
                List.of(new RecipeQuery.TooltipEntry("text", "chance 1/7", "{}", "", "component-json")));
        var rawSlot = new RecipeQuery.RawSlot(0, "OUTPUT", "", "readable", List.of(raw("display")), tooltip);
        var layout = new RecipeQuery.RawLayout("test:category", "neutral", List.of(rawSlot));
        var output = new RecipeQuery.Slot(List.of(new RecipeQuery.Value(RecipeQuery.Kind.OTHER, "test:output", 1)), null, true);
        var nativeRecipe = new RecipeQuery.Recipe("recipe:test:r", "test:r", "test:type", "", List.of(), List.of(output), "", true, true, false, List.of());
        var jeiRecipe = new RecipeQuery.Recipe("recipe:test:r", "test:r", "test:type", "", List.of(), List.of(output), "", true, true, true, List.of(), List.of(layout));
        var merged = RecipeQuery.merge(List.of(nativeRecipe), List.of(jeiRecipe)).get(0);
        // By default only the chance reaches the receipt; the slot evidence comes with detail=true.
        String compact = RecipeTool.render(List.of(merged), List.of(), null, null, Pagination.of(null));
        assertTrue(compact.contains("chance 1/7"), compact);
        assertFalse(compact.contains("component-json"), compact);
        assertFalse(compact.contains("Layout "), compact);
        String rendered = RecipeTool.render(List.of(merged), List.of(), null, null, Pagination.of(null), true);
        assertTrue(rendered.contains("{id: test:r}"), rendered);
        assertTrue(rendered.contains("component-json={}"));
        assertTrue(rendered.contains("chance 1/7"));
        assertTrue(rendered.contains("current-display=test:string[supported] display"));
        assertTrue(RecipeTool.cardSlotLines(merged, true).stream().anyMatch(line -> line.contains("chance 1/7") && line.contains("component-json={}")));
    }

    @Test void displayedFailureDoesNotSuppressTooltipOrLaterSlots() {
        var broken = proxy(IRecipeSlotDrawable.class, (p, m, a) -> switch (m.getName()) {
            case "getRole" -> RecipeIngredientRole.OUTPUT;
            case "getSlotName" -> Optional.empty();
            case "getDisplayedIngredient" -> throw new IllegalStateException("display");
            case "getAllIngredients" -> List.of(typed("result")).stream();
            case "getTooltip" -> { ((mezz.jei.api.gui.builder.ITooltipBuilder) a[0]).add(Component.literal("概率 <1%")); yield null; }
            default -> null;
        });
        var later = drawable(typed("later"), List.of(typed("later")), b -> b.add(Component.literal("later tooltip")));
        var captured = JeiSlotEvidence.capture(List.of(broken, later), JeiTooltipEvidenceTest::read);
        assertEquals("unreadable-displayed-ingredient", captured.slots().get(0).tooltip().displayed().status());
        assertEquals("概率 <1%", captured.slots().get(0).tooltip().entries().get(0).text());
        assertEquals("later tooltip", captured.slots().get(1).tooltip().entries().get(0).text());
        assertTrue(captured.outputsComplete());
    }

    @Test void finalSnapshotRetainsInPlaceComponentEditsAndFormattedTextStyle() {
        var mutable = Component.literal("before");
        var slot = drawable(typed("shown"), List.of(typed("shown")), b -> {
            b.add(mutable);
            mutable.append(" after").withStyle(ChatFormatting.RED);
            b.add(net.minecraft.network.chat.FormattedText.of("带样式", net.minecraft.network.chat.Style.EMPTY.withBold(true)));
        });
        var tooltip = JeiSlotEvidence.capture(List.of(slot), JeiTooltipEvidenceTest::read).slots().get(0).tooltip();
        assertEquals("before after", tooltip.entries().get(0).text());
        assertTrue(tooltip.entries().get(0).componentJson().contains("red"));
        assertTrue(tooltip.entries().get(1).componentJson().contains("bold"));
        mutable.append(" outside snapshot");
        assertEquals("before after", tooltip.entries().get(0).text());
    }
}
