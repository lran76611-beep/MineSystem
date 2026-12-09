package com.minesystem.knowledge;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.*;

class TooltipQueryContextTest {
    @Test
    void scopedKeysOverrideSelectedAndUnselectedKeyboardCodesOnlyForTargetWindow() {
        assertEquals(Optional.empty(), TooltipQueryContext.screenShiftOverride());
        assertEquals(OptionalLong.empty(), TooltipQueryContext.activeWindow());
        assertEquals(Optional.empty(), TooltipQueryContext.keyDownOverride(101L, 340));

        TooltipKeys.Selection selected = TooltipKeys.parseNames(List.of("shift", "ctrl", "c"));
        TooltipQueryContext.withKeys(101L, selected, () -> {
            assertEquals(Optional.of(true), TooltipQueryContext.screenShiftOverride());
            assertEquals(Optional.of(true), TooltipQueryContext.screenShiftOverride(101L));
            assertEquals(Optional.of(true), TooltipQueryContext.screenModifierOverride(101L, TooltipKeys.Modifier.CTRL));
            assertEquals(Optional.of(false), TooltipQueryContext.screenModifierOverride(101L, TooltipKeys.Modifier.ALT));
            assertEquals(OptionalLong.of(101L), TooltipQueryContext.activeWindow());
            assertEquals(Optional.of(true), TooltipQueryContext.keyDownOverride(101L, 340));
            assertEquals(Optional.of(true), TooltipQueryContext.keyDownOverride(101L, 345));
            assertEquals(Optional.of(true), TooltipQueryContext.keyDownOverride(101L, 67));
            assertEquals(Optional.of(false), TooltipQueryContext.keyDownOverride(101L, 65));
            assertEquals(Optional.empty(), TooltipQueryContext.keyDownOverride(102L, 67));
            assertEquals(Optional.empty(), TooltipQueryContext.screenShiftOverride(102L));
            for (int key : new int[]{-1, 0, 400, 512}) {
                assertEquals(Optional.empty(), TooltipQueryContext.keyDownOverride(101L, key), "key " + key);
            }

            TooltipQueryContext.withKeys(202L, TooltipKeys.parseNames(List.of("alt", "v")), () -> {
                assertEquals(Optional.of(false), TooltipQueryContext.screenShiftOverride());
                assertEquals(Optional.of(true), TooltipQueryContext.screenModifierOverride(202L, TooltipKeys.Modifier.ALT));
                assertEquals(OptionalLong.of(202L), TooltipQueryContext.activeWindow());
                assertEquals(Optional.of(true), TooltipQueryContext.keyDownOverride(202L, 86));
                assertEquals(Optional.of(false), TooltipQueryContext.keyDownOverride(202L, 67));
                assertEquals(Optional.empty(), TooltipQueryContext.keyDownOverride(101L, 67));
                return null;
            });

            assertEquals(Optional.of(true), TooltipQueryContext.screenShiftOverride());
            assertEquals(OptionalLong.of(101L), TooltipQueryContext.activeWindow());
            assertEquals(Optional.of(false), TooltipQueryContext.keyDownOverride(101L, 86));
            return null;
        });

        assertEquals(Optional.empty(), TooltipQueryContext.screenShiftOverride());
        assertEquals(OptionalLong.empty(), TooltipQueryContext.activeWindow());
        assertEquals(Optional.empty(), TooltipQueryContext.keyDownOverride(101L, 340));
    }

    @Test
    void emptySelectionForcesAllSupportedModifiersAndKeysFalseWithinScope() {
        TooltipQueryContext.withKeys(303L, TooltipKeys.empty(), () -> {
            for (int key : new int[]{340, 341, 342, 343, 65, 67, 86, 256, 314}) {
                assertEquals(Optional.of(false), TooltipQueryContext.keyDownOverride(303L, key), "key " + key);
            }
            for (TooltipKeys.Modifier modifier : TooltipKeys.Modifier.values()) {
                assertEquals(Optional.of(false), TooltipQueryContext.screenModifierOverride(303L, modifier));
            }
            assertEquals(Optional.empty(), TooltipQueryContext.keyDownOverride(304L, 340));
            return null;
        });
    }

    @Test
    void contextIsIsolatedToItsThreadAndNotInheritedByAChild() {
        TooltipQueryContext.withKeys(404L, TooltipKeys.parseNames(List.of("shift", "a")), () -> {
            CompletableFuture<Boolean> otherThread = CompletableFuture.supplyAsync(() ->
                    TooltipQueryContext.screenShiftOverride().isEmpty()
                            && TooltipQueryContext.activeWindow().isEmpty()
                            && TooltipQueryContext.keyDownOverride(404L, 340).isEmpty());
            assertTrue(otherThread.join());
            assertEquals(Optional.of(true), TooltipQueryContext.screenShiftOverride());
            return null;
        });
        assertCleanThreadLocal();
    }

    @Test
    void withShiftCompatibilityAndNestedOrExceptionalScopesRestorePreviousState() {
        TooltipQueryContext.withShift(505L, false, () -> {
            assertEquals(Optional.of(false), TooltipQueryContext.screenShiftOverride());
            assertEquals(Optional.of(false), TooltipQueryContext.keyDownOverride(505L, 340));
            TooltipQueryContext.withShift(506L, true, () -> {
                assertEquals(Optional.of(true), TooltipQueryContext.screenShiftOverride());
                assertEquals(Optional.of(true), TooltipQueryContext.keyDownOverride(506L, 344));
                return null;
            });
            assertEquals(Optional.of(false), TooltipQueryContext.screenShiftOverride());
            return null;
        });

        RuntimeException failure = new RuntimeException("scope failure");
        TooltipQueryContext.withKeys(601L, TooltipKeys.parseNames(List.of("v")), () -> {
            assertSame(failure, assertThrows(RuntimeException.class,
                    () -> TooltipQueryContext.withKeys(602L, TooltipKeys.parseNames(List.of("shift")), () -> {
                        assertEquals(Optional.of(true), TooltipQueryContext.screenShiftOverride());
                        assertEquals(Optional.of(true), TooltipQueryContext.keyDownOverride(602L, 340));
                        throw failure;
                    })));
            assertEquals(Optional.of(false), TooltipQueryContext.screenShiftOverride());
            assertEquals(OptionalLong.of(601L), TooltipQueryContext.activeWindow());
            assertEquals(Optional.of(true), TooltipQueryContext.keyDownOverride(601L, 86));
            return null;
        });
        assertCleanThreadLocal();

        assertSame(failure, assertThrows(RuntimeException.class,
                () -> TooltipQueryContext.withKeys(603L, TooltipKeys.empty(), () -> { throw failure; })));
        assertEquals(Optional.empty(), TooltipQueryContext.screenShiftOverride());
        assertCleanThreadLocal();
    }

    private static void assertCleanThreadLocal() {
        try {
            Field field = TooltipQueryContext.class.getDeclaredField("ACTIVE");
            field.setAccessible(true);
            assertNull(((ThreadLocal<?>) field.get(null)).get(), "the ThreadLocal entry is removed after the outer scope");
        } catch (ReflectiveOperationException failure) {
            fail(failure);
        }
    }
}
