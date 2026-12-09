package com.minesystem.knowledge;

import com.minesystem.mixin.tooltip.TooltipInputMixin;
import com.minesystem.mixin.tooltip.TooltipScreenMixin;
import com.mojang.datafixers.util.Either;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.FormattedText;
import net.minecraft.world.inventory.tooltip.TooltipComponent;
import net.minecraft.world.item.TooltipFlag;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

class ItemTooltipShiftTest {
    private static final long WINDOW = 0x1234L;

    @Test
    void oneSelectedKeyScopeWrapsSourceImageAndMutableGatherExactlyOnce() {
        List<String> calls = new ArrayList<>();
        TooltipComponent image = new TooltipComponent() { };
        TooltipKeys.Selection keys = TooltipKeys.parseNames(List.of("shift", "ctrl", "c"));

        ItemTooltipSupport.Snapshot snapshot = ItemTooltipSupport.collectSnapshot(WINDOW, keys, () -> {
            calls.add("collector");
            return ItemTooltipSupport.collectAdvanced(null, flag -> {
                assertSame(TooltipFlag.ADVANCED, flag);
                calls.add("source");
                assertEquals(Optional.of(true), TooltipQueryContext.screenShiftOverride(WINDOW));
                assertEquals(Optional.of(true), TooltipQueryContext.screenModifierOverride(WINDOW, TooltipKeys.Modifier.CTRL));
                assertEquals(Optional.of(true), TooltipQueryContext.keyDownOverride(WINDOW, 67));
                assertEquals(Optional.of(false), TooltipQueryContext.keyDownOverride(WINDOW, 65));
                return List.of(Component.literal("source line"));
            }, () -> {
                calls.add("image");
                return image;
            }, (stack, elements) -> {
                calls.add("gather");
                assertSame(image, elements.get(1).right().orElseThrow());
                elements.add(Either.left(Component.literal("gathered line")));
                return false;
            });
        });

        assertEquals(List.of("collector", "source", "image", "gather"), calls);
        assertEquals(ItemTooltipSupport.Status.COMPLETE, snapshot.status());
        assertEquals(List.of("source line", "gathered line"), snapshot.lines());
        assertEquals(List.of(image.getClass().getName()), snapshot.visualTypes());
        assertTrue(TooltipQueryContext.activeWindow().isEmpty());
        assertEquals(Optional.empty(), TooltipQueryContext.keyDownOverride(WINDOW, 67));
    }

    @Test
    void collectorFailureIsOneErrorAndAlwaysRestoresThePriorScope() {
        int[] calls = {0};
        var outer = TooltipKeys.parseNames(List.of("v"));
        TooltipQueryContext.withKeys(WINDOW + 1, outer, () -> {
            ItemTooltipSupport.Snapshot error = ItemTooltipSupport.collectSnapshot(WINDOW,
                    TooltipKeys.parseNames(List.of("shift")), () -> {
                        calls[0]++;
                        assertEquals(Optional.of(true), TooltipQueryContext.screenShiftOverride(WINDOW));
                        throw new IllegalStateException("single capture failure");
                    });
            assertEquals(ItemTooltipSupport.Status.ERROR, error.status());
            assertTrue(error.detail().contains("single capture failure"));
            assertEquals(1, calls[0]);
            assertEquals(Optional.of(WINDOW + 1), Optional.of(TooltipQueryContext.activeWindow().orElseThrow()));
            assertEquals(Optional.of(true), TooltipQueryContext.keyDownOverride(WINDOW + 1, 86));
            return null;
        });
        assertTrue(TooltipQueryContext.activeWindow().isEmpty());
    }

    @Test
    void cardSummaryBoundsTheSelectedSnapshotWithoutChangingCollectedLines() {
        String longText = "😀".repeat(900);
        ItemTooltipSupport.Snapshot snapshot = new ItemTooltipSupport.Snapshot(ItemTooltipSupport.Status.COMPLETE,
                List.of(longText, "second", "third", "fourth"), List.of(), "", List.of());
        List<String> summary = ItemTooltipSupport.cardSummary(snapshot);
        assertTrue(summary.get(0).contains("采集完成"));
        assertEquals(3, summary.subList(1, 4).size());
        assertEquals(400, summary.get(1).codePointCount(0, summary.get(1).length()));
        assertTrue(summary.get(1).endsWith("…"));
        assertEquals(List.of("second", "third"), summary.subList(2, 4));
        assertTrue(summary.get(4).contains("另有1行"));
        assertEquals(longText, snapshot.lines().get(0), "card limiting must not mutate the snapshot");

        List<String> failed = ItemTooltipSupport.cardSummary(ItemTooltipSupport.error("not complete"));
        assertTrue(failed.get(0).contains("ERROR"));
        assertTrue(failed.get(0).contains("结果不完整"));
        assertFalse(String.join(" ", failed).contains("采集完成"));
    }

    @Test
    void productionRoutesUseOneSelectedSnapshotAndKeepSlotOrDefaultProvenance() throws Exception {
        String source = Files.readString(Path.of("src/main/java/com/minesystem/knowledge/ItemInfoTool.java"));
        String presentation = Files.readString(Path.of("src/main/java/com/minesystem/knowledge/TooltipSummary.java"));
        assertTrue(source.contains("facts(selected.copy(), true, selector, capturedPlayer, keys)"));
        assertTrue(source.contains("facts(item.getDefaultInstance().copy(), false, \"\", capturedPlayer, keys)"));
        assertTrue(source.contains("collectSnapshot(window, keys,"));
        assertFalse(source.contains("collectShiftSnapshots"));
        assertTrue(source.contains("collectAdvanced(stack,"));
        assertTrue(source.contains("TooltipSummary.render(facts.tooltip(), facts.keys(), fullDetail)"));
        assertTrue(source.contains("提示摘要（keys: "));
        assertTrue(presentation.contains("minesystem.receipt.item.full\", keys.displayNames()"));
        assertTrue(presentation.contains("minesystem.receipt.item.tips.keys\", keys.displayNames()"));
        assertFalse(presentation.contains("NORMAL (Shift=false)"));
        assertFalse(presentation.contains("SHIFT EXPANDED (Shift=true)"));
        assertTrue(source.contains("keys, asCard, fullDetail"));
    }

    @Test
    void actualRawInputMixinOverridesSelectedAndUnselectedSupportedKeysOnlyInTargetWindow() throws Exception {
        Method input = TooltipInputMixin.class.getDeclaredMethod("aisys$tooltipKey", long.class, int.class,
                CallbackInfoReturnable.class);
        input.setAccessible(true);
        CallbackInfoReturnable<Boolean> outside = callback("outside");
        invoke(input, WINDOW, 67, outside);
        assertFalse(outside.isCancelled());

        TooltipQueryContext.withKeys(WINDOW, TooltipKeys.parseNames(List.of("c")), () -> {
            CallbackInfoReturnable<Boolean> selected = callback("selected");
            invoke(input, WINDOW, 67, selected);
            assertTrue(selected.isCancelled());
            assertTrue(selected.getReturnValue());

            for (int key : new int[]{65, 340, 341}) {
                CallbackInfoReturnable<Boolean> unselected = callback("unselected-" + key);
                invoke(input, WINDOW, key, unselected);
                assertTrue(unselected.isCancelled(), "supported unselected key " + key + " must not leak physical state");
                assertFalse(unselected.getReturnValue());
            }
            CallbackInfoReturnable<Boolean> otherWindow = callback("other-window");
            invoke(input, WINDOW + 1, 67, otherWindow);
            assertFalse(otherWindow.isCancelled());
            CallbackInfoReturnable<Boolean> mouseButton = callback("mouse");
            invoke(input, WINDOW, 0, mouseButton);
            assertFalse(mouseButton.isCancelled(), "mouse state is not a supported keyboard name");
            return null;
        });

        assertMixinSelector(TooltipInputMixin.class, "aisys$tooltipKey",
                new String[]{"isKeyDown(JI)Z", "m_84830_(JI)Z"}, com.mojang.blaze3d.platform.InputConstants.class);
    }

    @Test
    void screenModifierMixinTargetsVerifiedMojmapAndSrgMethods() throws Exception {
        assertMixinSelector(TooltipScreenMixin.class, "aisys$tooltipShift",
                new String[]{"hasShiftDown()Z", "m_96638_()Z"}, Screen.class);
        assertMixinSelector(TooltipScreenMixin.class, "aisys$tooltipControl",
                new String[]{"hasControlDown()Z", "m_96637_()Z"}, Screen.class);
        assertMixinSelector(TooltipScreenMixin.class, "aisys$tooltipAlt",
                new String[]{"hasAltDown()Z", "m_96639_()Z"}, Screen.class);
    }

    private static CallbackInfoReturnable<Boolean> callback(String id) {
        return new CallbackInfoReturnable<>(id, true, false);
    }

    private static void invoke(Method method, Object... args) {
        try { method.invoke(null, args); }
        catch (ReflectiveOperationException failure) { throw new AssertionError(failure); }
    }

    private static void assertMixinSelector(Class<?> mixinClass, String callbackName, String[] selectors,
                                            Class<?> target) throws Exception {
        ClassNode node = new ClassNode();
        try (var input = mixinClass.getResourceAsStream("/" + mixinClass.getName().replace('.', '/') + ".class")) {
            assertNotNull(input);
            new ClassReader(input).accept(node, ClassReader.SKIP_CODE);
        }
        AnnotationNode mixin = annotation(node.visibleAnnotations, node.invisibleAnnotations,
                "Lorg/spongepowered/asm/mixin/Mixin;");
        assertEquals(List.of(Type.getType(target)), value(mixin, "value"));
        assertEquals(false, value(mixin, "remap"));
        var callback = node.methods.stream().filter(method -> method.name.equals(callbackName)).findFirst().orElseThrow();
        AnnotationNode inject = annotation(callback.visibleAnnotations, callback.invisibleAnnotations,
                "Lorg/spongepowered/asm/mixin/injection/Inject;");
        assertEquals(List.of(selectors), value(inject, "method"));
        var at = (List<?>) value(inject, "at");
        assertEquals("HEAD", value((AnnotationNode) at.get(0), "value"));
        assertEquals(true, value(inject, "cancellable"));
        assertEquals(false, value(inject, "remap"));
        assertEquals(1, value(inject, "require"));
    }

    private static AnnotationNode annotation(List<AnnotationNode> visible, List<AnnotationNode> invisible, String descriptor) {
        return java.util.stream.Stream.concat(visible == null ? java.util.stream.Stream.empty() : visible.stream(),
                invisible == null ? java.util.stream.Stream.empty() : invisible.stream())
                .filter(node -> node.desc.equals(descriptor)).findFirst().orElseThrow();
    }

    private static Object value(AnnotationNode node, String name) {
        for (int i = 0; i < node.values.size(); i += 2) {
            if (node.values.get(i).equals(name)) return node.values.get(i + 1);
        }
        throw new AssertionError("Missing annotation value " + name);
    }
}
