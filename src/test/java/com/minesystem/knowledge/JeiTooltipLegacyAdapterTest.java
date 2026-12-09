package com.minesystem.knowledge;

import mezz.jei.api.gui.ingredient.IRecipeSlotTooltipCallback;
import mezz.jei.api.gui.ingredient.IRecipeSlotDrawable;
import mezz.jei.api.ingredients.ITypedIngredient;
import net.minecraft.network.chat.Component;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;

class JeiTooltipLegacyAdapterTest {
    @Test void jeiLegacyDefaultAdapterAppliesMutatedCopyViaRemoveAllThenAddAll() {
        IRecipeSlotDrawable slot = (IRecipeSlotDrawable) java.lang.reflect.Proxy.newProxyInstance(
                IRecipeSlotDrawable.class.getClassLoader(), new Class[]{IRecipeSlotDrawable.class}, (p, m, a) -> switch (m.getName()) {
                    case "getRole" -> mezz.jei.api.recipe.RecipeIngredientRole.OUTPUT;
                    case "getSlotName" -> Optional.empty();
                    case "getDisplayedIngredient" -> Optional.empty();
                    case "getAllIngredients" -> java.util.stream.Stream.<ITypedIngredient<?>>empty();
                    case "getTooltip" -> {
                        if (a != null && a.length == 1) {
                            var builder = (mezz.jei.api.gui.builder.ITooltipBuilder) a[0];
                            builder.add(Component.literal("base"));
                            builder.add(Component.literal("remove me"));
                            new IRecipeSlotTooltipCallback() {
                                @Override public void onTooltip(mezz.jei.api.gui.ingredient.IRecipeSlotView view,
                                                                List<Component> lines) {
                                    lines.add(1, Component.literal("probability 1/9"));
                                    lines.set(0, Component.translatable("tooltip.test.localized"));
                                    lines.remove(2);
                                }
                            }.onRichTooltip(slotProxy(p), builder);
                        }
                        yield null;
                    }
                    default -> null;
                });
        var captured = JeiSlotEvidence.capture(List.of(slot), typed -> null);
        assertEquals(List.of("tooltip.test.localized", "probability 1/9"), captured.slots().get(0)
                .tooltip().entries().stream().map(RecipeQuery.TooltipEntry::text).toList());
    }

    private static IRecipeSlotDrawable slotProxy(Object proxy) { return (IRecipeSlotDrawable) proxy; }
}
