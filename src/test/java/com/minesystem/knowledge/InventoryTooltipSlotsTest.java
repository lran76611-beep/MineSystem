package com.minesystem.knowledge;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Pure presentation tests: duplicate registry ids stay addressable in instance mode, totals still group. */
class InventoryTooltipSlotsTest {

    @Test
    void bySlotRowsKeepSameIdAndSameNameInstancesDistinct() {
        List<String[]> raw = List.of(
                new String[]{"example:tool", "Custom tool", "1", "main:0"},
                new String[]{"example:tool", "Custom tool", "1", "main:8"},
                new String[]{"example:tool", "Second custom tool", "1", "armor:2"});

        List<String[]> rows = InventoryTool.rowsForDisplay(raw, "example:tool", true);
        assertEquals(3, rows.size());
        assertEquals(List.of("main:0", "main:8", "armor:2"), rows.stream().map(row -> row[3]).toList());
        assertNotSame(rows.get(0), rows.get(1));
    }

    @Test
    void groupedModeContinuesToMergeSameIdCounts() {
        List<String[]> raw = List.of(
                new String[]{"example:tool", "Custom tool", "2", "main:0"},
                new String[]{"example:tool", "Custom tool", "3", "main:8"},
                new String[]{"example:other", "Other", "4", "offhand"});

        List<String[]> grouped = InventoryTool.rowsForDisplay(raw, null, false);
        assertEquals(2, grouped.size());
        String[] tools = grouped.stream().filter(row -> row[0].equals("example:tool")).findFirst().orElseThrow();
        assertEquals("5", tools[2]);
        assertEquals("main:0", tools[3]);
    }
    @Test
    void itemInfoSchemaDeclaresOptionalSelectedKeysProperty() {
        var schema = new ItemInfoTool().parametersSchema();
        var properties = schema.getAsJsonObject("properties");
        assertTrue(properties.has("keys"), "0.15.104 has no selected-key schema field");
        var required = schema.getAsJsonArray("required");
        assertTrue(required == null || !required.toString().contains("\"keys\""),
                "keys remain optional; omitted means no simulated keys and physical modifiers are not inherited");
    }
}
