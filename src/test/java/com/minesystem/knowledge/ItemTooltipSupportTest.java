package com.minesystem.knowledge;

import com.mojang.datafixers.util.Either;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.FormattedText;
import net.minecraft.world.inventory.tooltip.TooltipComponent;
import net.minecraft.world.item.TooltipFlag;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Offline tests for the production slot parser and shared advanced/gathered tooltip pipeline. */
class ItemTooltipSupportTest {

    @Test
    void parsesOnlyCanonicalDocumentedInventorySelectors() {
        assertEquals("mainhand", ItemTooltipSupport.parseSlot("mainhand").selector());
        assertEquals("offhand", ItemTooltipSupport.parseSlot("offhand").selector());
        assertEquals(0, ItemTooltipSupport.parseSlot("main:0").index());
        assertEquals(35, ItemTooltipSupport.parseSlot("main:35").index());
        assertEquals(0, ItemTooltipSupport.parseSlot("armor:0").index());
        assertEquals(3, ItemTooltipSupport.parseSlot("armor:3").index());
        for (String invalid : new String[]{null, "", " main:0", "main:0 ", "Main:0", "main:-1",
                "main:36", "main:1.0", "main:+1", "main:", "main:00", "main:2147483648",
                "armor:-1", "armor:4", "offhand:0", "mainhand:0"}) {
            assertNull(ItemTooltipSupport.parseSlot(invalid), invalid);
        }
    }

    @Test
    void advancedSourceAndMutableGatheredEventPreserveTextWhileReportingImages() {
        Component styled = Component.literal("same").withStyle(style -> style.withBold(true));
        List<Component> base = List.of(Component.literal("title"), Component.literal(""), styled,
                Component.literal("same"));
        TooltipComponent image = new TooltipComponent() { };
        ItemTooltipSupport.Snapshot snapshot = ItemTooltipSupport.collectAdvanced(null, flag -> {
            assertSame(TooltipFlag.ADVANCED, flag, "production collector must request advanced detail");
            return base;
        }, () -> image, (stack, elements) -> {
            assertSame(image, elements.get(1).right().orElseThrow(), "image follows the title");
            assertSame(styled, elements.get(3).left().orElseThrow(), "the event receives the original styled component");
            Either<FormattedText, TooltipComponent> title = elements.remove(0);
            elements.remove(0); // A render handler may remove a visual component.
            elements.add(0, Either.left(Component.literal("mod-added")));
            elements.add(title); // Reordering is preserved in the final textual list.
            return false;
        });

        assertEquals(ItemTooltipSupport.Status.COMPLETE, snapshot.status());
        assertEquals(List.of("mod-added", "", "same", "same", "title"), snapshot.lines());
        assertTrue(snapshot.visualTypes().isEmpty(),
                "the final mutable Forge gather list is authoritative for visual components");
    }

    @Test
    void cancellationErrorsAndEmptySuccessRemainDistinct() {
        ItemTooltipSupport.TooltipLines empty = flag -> List.of();
        ItemTooltipSupport.Snapshot canceled = ItemTooltipSupport.collectAdvanced(null, empty, () -> null,
                (stack, elements) -> true);
        ItemTooltipSupport.Snapshot failed = ItemTooltipSupport.collectAdvanced(null, empty, () -> null,
                (stack, elements) -> { throw new IllegalStateException("test hook failure"); });
        ItemTooltipSupport.Snapshot unavailable = ItemTooltipSupport.collectAdvanced(null, null, () -> null,
                (stack, elements) -> false);
        ItemTooltipSupport.Snapshot completeEmpty = ItemTooltipSupport.collectAdvanced(null, empty, () -> null,
                (stack, elements) -> false);

        assertEquals(ItemTooltipSupport.Status.CANCELLED, canceled.status());
        assertTrue(canceled.lines().isEmpty());
        assertEquals(ItemTooltipSupport.Status.ERROR, failed.status());
        assertTrue(failed.detail().contains("test hook failure"));
        assertEquals(ItemTooltipSupport.Status.UNAVAILABLE, unavailable.status());
        assertEquals(ItemTooltipSupport.Status.COMPLETE, completeEmpty.status());
        assertTrue(completeEmpty.lines().isEmpty());
    }

    @Test
    void independentCollectorsReturnTheirOwnInstanceTextWithoutIdCaching() {
        ItemTooltipSupport.Snapshot first = snapshotFor("first instance");
        ItemTooltipSupport.Snapshot second = snapshotFor("second instance");
        assertEquals(List.of("first instance"), first.lines());
        assertEquals(List.of("second instance"), second.lines());
    }

    private static ItemTooltipSupport.Snapshot snapshotFor(String value) {
        return ItemTooltipSupport.collectAdvanced(null, flag -> List.of(Component.literal(value)),
                () -> null, (stack, elements) -> false);
    }

    @Test
    void numberedFormattingRetainsBlankAndDuplicateTextLines() {
        StringBuilder formatted = new StringBuilder();
        ItemTooltipSupport.appendNumberedLines(formatted, List.of("", "same", "same"));
        assertEquals("  [1] \n  [2] same\n  [3] same\n", formatted.toString());
    }
}
