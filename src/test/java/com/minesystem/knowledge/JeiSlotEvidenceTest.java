package com.minesystem.knowledge;

import mezz.jei.api.gui.ingredient.IRecipeSlotView;
import mezz.jei.api.ingredients.IIngredientHelper;
import mezz.jei.api.ingredients.IIngredientType;
import mezz.jei.api.ingredients.ITypedIngredient;
import mezz.jei.api.recipe.RecipeIngredientRole;
import mezz.jei.api.runtime.IIngredientManager;
import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class JeiSlotEvidenceTest {
    private static IRecipeSlotView slot(RecipeIngredientRole role, String name, List<ITypedIngredient<?>> ingredients,
                                        boolean brokenRole, boolean brokenName, boolean brokenIngredients) {
        return proxy(IRecipeSlotView.class, (p, method, args) -> switch (method.getName()) {
            case "getRole" -> { if (brokenRole) throw new IllegalStateException(); yield role; }
            case "getSlotName" -> { if (brokenName) throw new IllegalStateException(); yield Optional.ofNullable(name); }
            case "getAllIngredients" -> { if (brokenIngredients) throw new IllegalStateException(); yield ingredients.stream(); }
            default -> null;
        });
    }

    @SuppressWarnings("unchecked")
    private static <T> T proxy(Class<T> type, java.lang.reflect.InvocationHandler handler) {
        return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class[]{type}, handler);
    }

    private static final IIngredientType<String> CUSTOM = new IIngredientType<>() {
        @Override public Class<? extends String> getIngredientClass() { return String.class; }
        @Override public String getUid() { return "example:pressure"; }
    };

    @SuppressWarnings("unchecked")
    private static ITypedIngredient<String> typed(String value) {
        return proxy(ITypedIngredient.class, (p, m, a) -> switch (m.getName()) {
            case "getType" -> CUSTOM;
            case "getIngredient" -> { if (value.equals("broken")) throw new IllegalStateException(); yield value; }
            default -> null;
        });
    }

    private static IIngredientManager manager(boolean brokenName) {
        IIngredientHelper<?> helper = proxy(IIngredientHelper.class, (p, m, a) -> switch (m.getName()) {
            case "getDisplayName" -> { if (brokenName) throw new IllegalStateException(); yield "Pressure"; }
            case "getUniqueId" -> "pressure:7:variant";
            case "getResourceLocation" -> ResourceLocation.tryParse("example:pressure");
            case "getAmount" -> 7L;
            default -> null;
        });
        return proxy(IIngredientManager.class, (p, m, a) -> m.getName().equals("getIngredientHelper") ? helper : null);
    }

    @Test
    void realJeiSlotAdapterPreservesMixedRolesDuplicatesEmptyCustomAndBrokenSiblings() {
        var item = typed("item");
        var custom = typed("custom");
        var broken = typed("broken");
        var slots = List.of(
                slot(RecipeIngredientRole.INPUT, "input", List.of(item), false, false, false),
                slot(RecipeIngredientRole.INPUT, "duplicate", List.of(item), false, false, false),
                slot(RecipeIngredientRole.OUTPUT, "output", List.of(item), false, false, false),
                slot(RecipeIngredientRole.CATALYST, "tool", List.of(custom), false, false, false),
                slot(RecipeIngredientRole.RENDER_ONLY, "visual", List.of(), false, false, false),
                slot(RecipeIngredientRole.INPUT, "empty", List.of(), false, false, false),
                slot(RecipeIngredientRole.INPUT, "broken-role", List.of(item), true, false, false),
                slot(RecipeIngredientRole.OUTPUT, "broken-name", List.of(item), false, true, false),
                slot(RecipeIngredientRole.INPUT, "broken-values", List.of(), false, false, true),
                slot(RecipeIngredientRole.INPUT, "ingredient-sibling", List.of(broken, item), false, false, false));
        var captured = JeiSlotEvidence.capture(slots, ingredient -> {
            ingredient.getIngredient();
            if (ingredient == custom) return JeiSlotEvidence.ingredient(manager(false), ingredient);
            return new RecipeQuery.RawIngredient("actual-api-uid", "supported", "Iron", "minecraft:iron_ingot", "minecraft:iron_ingot", 1L,
                    new RecipeQuery.Value(RecipeQuery.Kind.ITEM, "minecraft:iron_ingot", 1));
        });
        assertEquals(10, captured.slots().size());
        assertEquals(List.of(0,1,2,3,4,5,6,7,8,9), captured.slots().stream().map(RecipeQuery.RawSlot::ordinal).toList());
        assertEquals("CATALYST", captured.slots().get(3).role());
        assertEquals("RENDER_ONLY", captured.slots().get(4).role());
        assertEquals("empty", captured.slots().get(5).status());
        assertEquals("unreadable-role", captured.slots().get(6).status());
        assertEquals("unreadable-name", captured.slots().get(7).status());
        assertEquals("unreadable-ingredients", captured.slots().get(8).status());
        assertEquals("unreadable", captured.slots().get(9).alternatives().get(0).status());
        assertEquals("supported", captured.slots().get(9).alternatives().get(1).status());
        assertEquals(5, captured.inputs().size());
        assertEquals(2, captured.outputs().size());
        assertFalse(captured.inputsComplete());
        assertEquals("pressure:7:variant", captured.slots().get(3).alternatives().get(0).uniqueId());
        assertEquals(7L, captured.slots().get(3).alternatives().get(0).amount());
        String rendered = String.join("\n", RecipeQuery.describeRawLayouts(List.of(new RecipeQuery.RawLayout("example:category", "neutral", captured.slots()))));
        assertTrue(rendered.contains("slot #9 [INPUT] ingredient-sibling"));
        assertTrue(rendered.contains("pressure:7:variant"));
        assertTrue(rendered.contains("[RENDER_ONLY] visual"));
    }

    @Test
    void helperFailuresKeepOtherMetadataAndDoNotInventConsumableAmounts() {
        var raw = JeiSlotEvidence.ingredient(manager(true), typed("custom"));
        assertTrue(raw.status().contains("name"));
        assertEquals("pressure:7:variant", raw.uniqueId());
        assertEquals(7L, raw.amount());
        assertNull(raw.value());
        var captured = JeiSlotEvidence.capture(List.of(slot(RecipeIngredientRole.INPUT, "custom", List.of(typed("custom")), false, false, false)),
                value -> JeiSlotEvidence.ingredient(manager(false), value));
        assertFalse(captured.inputsComplete());
        assertTrue(captured.inputs().get(0).choices().isEmpty());
    }

    @Test
    void getterFailureIsNotOverwrittenByAnEmptyIngredientStream() {
        var captured = JeiSlotEvidence.capture(List.of(slot(null, "", List.of(), true, true, false)), i -> null);
        assertTrue(captured.slots().get(0).status().contains("unreadable-role"));
        assertTrue(captured.slots().get(0).status().contains("unreadable-name"));
    }

    @Test
    void productionAcquisitionPrefersNeutralAndFallsBackOnEmptyOrFailure() {
        AtomicInteger focusedCalls = new AtomicInteger();
        java.util.function.Supplier<Optional<String>> focused = () -> { focusedCalls.incrementAndGet(); return Optional.of("focused"); };
        assertEquals("neutral", JeiSlotEvidence.acquire(() -> Optional.of("neutral"), focused, s -> true).layout());
        assertEquals(0, focusedCalls.get());
        assertEquals("focused", JeiSlotEvidence.acquire(Optional::empty, focused, s -> true).layout());
        assertEquals("focused", JeiSlotEvidence.acquire(() -> Optional.of("empty"), focused, s -> false).layout());
        var failed = JeiSlotEvidence.acquire(() -> { throw new IllegalStateException(); }, focused, s -> true);
        assertEquals("focused", failed.layout());
        assertTrue(failed.acquisition().contains("failed"));
        assertNull(JeiSlotEvidence.acquire(Optional::<String>empty, Optional::<String>empty, s -> true).layout());
    }
}
