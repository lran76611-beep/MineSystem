package com.minesystem.knowledge;

import net.minecraft.core.RegistryAccess;
import net.minecraft.world.item.ItemStack;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class RecipeOutputsTest {
    private static final class OutputShape {
        private ItemStack getOutput() { return null; }
        private ItemStack getOutput(RegistryAccess access) { return null; }
    }

    private static final class RegistryOutput {
        RegistryAccess seen;
        private Object getOutput(RegistryAccess access) { seen = access; return null; }
    }

    @Test
    void supportedValuesSurviveAnUnsupportedNeighborWithIncompleteReceipt() {
        // Exercise the production evidence fold, not fabricated Minecraft/Forge registries.
        List<Object> values = new ArrayList<>();
        values.add("known output");
        values.add(new Object());
        values.add(null);
        RecipeOutputs.Values<String> flattened = RecipeOutputs.flattenValues(values, String.class, value -> true);
        assertEquals(List.of("known output"), flattened.values(), "partial readable evidence is retained");
        assertFalse(flattened.complete(), "an unsupported member cannot be reported as absence");
    }

    @Test
    void unsupportedAccessorResultIsIncompleteRatherThanAuthoritativeEmpty() {
        RecipeOutputs.Flattened flattened = RecipeOutputs.flatten(new Object());
        assertTrue(flattened.stacks().isEmpty());
        assertFalse(flattened.complete());
        assertTrue(RecipeOutputs.flatten(null).complete(), "a null result is a known empty value");
    }

    @Test
    void reflectionLookupSeparatesArityAndCachesNegativeLookupsPerRecipeClass() {
        Class<?> type = OutputShape.class;
        Method noArguments = RecipeOutputs.find(type, "getOutput", new Class<?>[0]);
        Method withRegistry = RecipeOutputs.find(type, "getOutput", new Class<?>[]{RegistryAccess.class});
        assertNotNull(noArguments);
        assertNotNull(withRegistry);
        assertNotSame(noArguments, withRegistry);
        assertSame(noArguments, RecipeOutputs.find(type, "GETOUTPUT", new Class<?>[0]));
        assertNull(RecipeOutputs.find(type, "missingOutput", new Class<?>[0]));
        assertNull(RecipeOutputs.find(type, "missingOutput", new Class<?>[0]));
    }

    @Test
    void nullOutputCollectionMemberKeepsKnownValuesButMarksTheResultIncomplete() {
        List<Object> values = new ArrayList<>();
        values.add("known output");
        values.add(null);
        RecipeOutputs.Values<String> flattened = RecipeOutputs.flattenValues(values, String.class, value -> true);
        assertEquals(List.of("known output"), flattened.values());
        assertFalse(flattened.complete(), "a missing member cannot turn partial evidence into a complete result");
    }

    @Test
    void filteredEmptyValuesRemainCompleteAndBrokenIteratorsRetainPriorEvidence() {
        assertTrue(RecipeOutputs.flattenValues(List.of(""), String.class, value -> !value.isEmpty()).complete());
        Iterable<Object> broken = () -> new java.util.Iterator<>() {
            int cursor;
            public boolean hasNext() { return true; }
            public Object next() {
                if (cursor++ == 0) return "known output";
                throw new IllegalStateException("modded iterator failed");
            }
        };
        var partial = RecipeOutputs.flattenValues(broken, String.class, value -> true);
        assertEquals(List.of("known output"), partial.values());
        assertFalse(partial.complete());
    }

    @Test
    void registryArgumentReachesTheReflectedAccessor() throws Exception {
        RegistryAccess registries = (RegistryAccess) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{RegistryAccess.class}, (proxy, method, args) -> null);
        RegistryOutput output = new RegistryOutput();
        Method invoke = RecipeOutputs.class.getDeclaredMethod("invoke",
                Object.class, String.class, RegistryAccess.class);
        invoke.setAccessible(true);
        // Match the one-argument dispatch used by of(), without initializing Recipe's default fields.
        invoke.invoke(null, output, "getOutput", registries);
        assertSame(registries, output.seen, "the one-argument fallback must receive the captured registry access");
    }
}
