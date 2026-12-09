package com.minesystem.knowledge;

import mezz.jei.api.gui.builder.ITooltipBuilder;
import mezz.jei.api.gui.ingredient.IRecipeSlotDrawable;
import mezz.jei.api.ingredients.ITypedIngredient;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.FormattedText;
import net.minecraft.world.inventory.tooltip.TooltipComponent;

import java.util.AbstractList;
import java.util.ArrayList;
import java.util.List;
import java.util.RandomAccess;
import java.util.function.Function;

/** JEI/Minecraft adapter. Returned snapshots are pure RecipeQuery.TooltipEvidence values. */
final class JeiTooltipEvidence {
    private JeiTooltipEvidence() { }

    static RecipeQuery.TooltipEvidence capture(IRecipeSlotDrawable drawable, RecipeQuery.RawIngredient displayed,
            Function<ITypedIngredient<?>, RecipeQuery.RawIngredient> ingredientReader) {
        if (drawable == null) return new RecipeQuery.TooltipEvidence("unsupported-not-drawable", displayed, null, List.of());
        Collector collector = new Collector();
        String status = "captured";
        try { drawable.getTooltip(collector); }
        catch (Throwable failure) { status = "partial-callback-failure:" + failure.getClass().getSimpleName(); }
        RecipeQuery.RawIngredient associated = null;
        if (collector.associated != null) {
            try {
                associated = ingredientReader.apply(collector.associated);
                if (associated == null) associated = new RecipeQuery.RawIngredient("unknown", "unreadable-associated", "", "", "", null);
            }
            catch (Throwable ignored) { associated = new RecipeQuery.RawIngredient("unknown", "unreadable-associated", "", "", "", null); }
        }
        return new RecipeQuery.TooltipEvidence(status, displayed, associated, collector.snapshot());
    }

    static RecipeQuery.TooltipEvidence failure(String status, RecipeQuery.RawIngredient displayed) {
        return new RecipeQuery.TooltipEvidence(status, displayed, null, List.of());
    }

    private static final class Collector implements ITooltipBuilder {
        private final List<RecipeQuery.TooltipEntry> entries = new ArrayList<>();
        private final List<Component> legacyValues = new ArrayList<>();
        private ITypedIngredient<?> associated;
        private final List<Component> legacy = new LegacyView();

        @Override public void add(FormattedText text) {
            Component component;
            if (text instanceof Component value) component = value;
            else if (text == null) component = Component.empty();
            else {
                var combined = Component.empty();
                text.visit((style, fragment) -> {
                    combined.append(Component.literal(fragment).withStyle(style));
                    return java.util.Optional.empty();
                }, net.minecraft.network.chat.Style.EMPTY);
                component = combined;
            }
            entries.add(textEntry(component));
            legacyValues.add(component);
        }
        @Override public void addAll(java.util.Collection<? extends FormattedText> values) {
            for (FormattedText value : values) add(value);
        }
        @Override public void add(TooltipComponent component) {
            entries.add(new RecipeQuery.TooltipEntry("non-text", "", "",
                    component == null ? "unknown" : component.getClass().getName(), "opaque-unsupported"));
        }
        @Override public void setIngredient(ITypedIngredient<?> ingredient) { associated = ingredient; }
        @Override public List<Component> toLegacyToComponents() { return legacy; }
        @Override public void removeAll(List<Component> components) {
            if (components != null && !components.isEmpty()) legacy.removeIf(components::contains);
        }
        List<RecipeQuery.TooltipEntry> snapshot() {
            // Components are mutable: snapshot only after callbacks have finished editing them.
            List<RecipeQuery.TooltipEntry> result = new ArrayList<>();
            int textIndex = 0;
            for (RecipeQuery.TooltipEntry entry : entries) {
                if (!entry.kind().equals("text")) { result.add(entry); continue; }
                try { result.add(textEntry(legacyValues.get(textIndex))); }
                catch (Throwable failure) { result.add(new RecipeQuery.TooltipEntry("text", entry.text(),
                        entry.componentJson(), "", "partial-text-snapshot-failure")); }
                textIndex++;
            }
            return List.copyOf(result);
        }

        private static RecipeQuery.TooltipEntry textEntry(FormattedText formatted) {
            if (formatted == null) return new RecipeQuery.TooltipEntry("text", "", "", "", "unreadable");
            if (formatted instanceof Component component) {
                String json = "";
                try { json = Component.Serializer.toJson(component); } catch (Throwable ignored) { }
                return new RecipeQuery.TooltipEntry("text", component.getString(), json, "",
                        json.isEmpty() ? "text-only" : "component-json");
            }
            return new RecipeQuery.TooltipEntry("text", formatted.getString(), "", "", "formatted-text-only");
        }

        /** Mutable live projection: legacy edits update the same ordered evidence collected by rich calls. */
        private final class LegacyView extends AbstractList<Component> implements RandomAccess {
            private List<Integer> positions() {
                List<Integer> result = new ArrayList<>();
                for (int i = 0; i < entries.size(); i++) if (entries.get(i).kind().equals("text")) result.add(i);
                return result;
            }
            @Override public int size() { return legacyValues.size(); }
            @Override public Component get(int index) { return legacyValues.get(index); }
            @Override public Component set(int index, Component value) {
                int at = positions().get(index);
                Component old = legacyValues.set(index, value);
                entries.set(at, textEntry(value));
                return old;
            }
            @Override public void add(int index, Component value) {
                List<Integer> textPositions = positions();
                if (index < 0 || index > textPositions.size()) throw new IndexOutOfBoundsException(index);
                int at = index < textPositions.size() ? textPositions.get(index) : entries.size();
                legacyValues.add(index, value);
                entries.add(at, textEntry(value));
                modCount++;
            }
            @Override public Component remove(int index) {
                int at = positions().get(index);
                Component old = legacyValues.remove(index);
                entries.remove(at);
                modCount++;
                return old;
            }
        }
    }
}
