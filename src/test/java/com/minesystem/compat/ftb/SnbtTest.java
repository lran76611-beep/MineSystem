package com.minesystem.compat.ftb;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import org.junit.jupiter.api.Test;

/**
 * The reader for FTB's SNBT dialect.
 *
 * <p>This exists because the game's own parser cannot read these files: FTB separates a compound's
 * fields with newlines and no commas, and vanilla's parser wants the comma - a real chapter file
 * fails at its second field. That was found by testing against the dialect rather than against
 * pretty JSON, so these tests are written the same way.
 */
class SnbtTest {

    @Test
    void fieldsMayBeSeparatedByNewlinesInsteadOfCommas() {
        // The one difference that matters: this is what a real FTB file looks like.
        CompoundTag tag = Snbt.parse("""
                {
                	id: "7942A6A571A4C5EB"
                	x: -3.5d
                	y: 0.0d
                	optional: true
                }
                """);
        assertEquals("7942A6A571A4C5EB", tag.getString("id"));
        assertEquals(-3.5, tag.getDouble("x"));
        assertEquals(0.0, tag.getDouble("y"));
        assertTrue(tag.getBoolean("optional"));
    }

    @Test
    void commasAndTrailingCommasAreAlsoAccepted() {
        CompoundTag tag = Snbt.parse("{ a: 1, b: \"two\", c: 3, }");
        assertEquals(1, tag.getInt("a"));
        assertEquals("two", tag.getString("b"));
        assertEquals(3, tag.getInt("c"));
    }

    @Test
    void commentsAreIgnored() {
        CompoundTag tag = Snbt.parse("""
                {
                	// this chapter was edited by hand
                	id: "ABC" // and this line says why
                	count: 4
                }
                """);
        assertEquals("ABC", tag.getString("id"));
        assertEquals(4, tag.getInt("count"));
    }

    @Test
    void numericSuffixesAndTypesAreKept() {
        CompoundTag tag = Snbt.parse("""
                {
                	long_value: 8L
                	int_value: 8
                	float_value: 1.5f
                	double_value: 1.5d
                	byte_value: 1b
                	plain_decimal: 2.25
                }
                """);
        assertEquals(Tag.TAG_LONG, tag.get("long_value").getId());
        assertEquals(Tag.TAG_INT, tag.get("int_value").getId(),
                "a bare integer stays an int, which is what FTB's counts rely on");
        assertEquals(Tag.TAG_FLOAT, tag.get("float_value").getId());
        assertEquals(Tag.TAG_DOUBLE, tag.get("double_value").getId());
        assertEquals(Tag.TAG_BYTE, tag.get("byte_value").getId());
        assertEquals(Tag.TAG_DOUBLE, tag.get("plain_decimal").getId());
        assertEquals(8L, tag.getLong("long_value"));
    }

    @Test
    void nestedCompoundsListsAndNamespacedKeysWork() {
        CompoundTag tag = Snbt.parse("""
                {
                	item: { count: 8, id: "minecraft:oak_log" }
                	dependencies: ["AAA", "BBB"]
                	tasks: [
                		{ id: "1", type: "item" }
                		{ id: "2", type: "kill" }
                	]
                	components: { "ftbquests:custom_data": { myKey: "myValue" } }
                }
                """);
        assertEquals("minecraft:oak_log", tag.getCompound("item").getString("id"));
        assertEquals(8, tag.getCompound("item").getInt("count"));

        ListTag dependencies = tag.getList("dependencies", Tag.TAG_STRING);
        assertEquals(2, dependencies.size());
        assertEquals("AAA", dependencies.getString(0));

        ListTag tasks = tag.getList("tasks", Tag.TAG_COMPOUND);
        assertEquals(2, tasks.size());
        assertEquals("kill", tasks.getCompound(1).getString("type"));

        // A quoted namespaced key, which is how custom data is written.
        assertEquals("myValue", tag.getCompound("components")
                .getCompound("ftbquests:custom_data").getString("myKey"));
    }

    @Test
    void anEmptyCompoundAndAnEmptyListParse() {
        assertEquals(0, Snbt.parse("{}").getAllKeys().size());
        assertEquals(0, Snbt.parse("{ tasks: [ ] }").getList("tasks", Tag.TAG_COMPOUND).size());
    }

    @Test
    void aBrokenFileIsRefusedRatherThanHalfRead() {
        // Half a file must never become half a quest: the caller skips what it cannot read.
        assertThrows(IllegalArgumentException.class, () -> Snbt.parse("{ id: \"ABC\" quests: [ { id: "));
        assertThrows(IllegalArgumentException.class, () -> Snbt.parse("{ id: \"unterminated }"));
        assertThrows(IllegalArgumentException.class, () -> Snbt.parse("not a compound"));
    }

    @Test
    void aMixedNumericListKeepsTheFirstElementsType() {
        // Not something FTB writes, but a list of numbers must not lose its entries to it.
        ListTag list = Snbt.parse("{ values: [ 1, 2L, 3 ] }").getList("values", Tag.TAG_INT);
        assertEquals(3, list.size());
        assertEquals(Tag.TAG_INT, list.getElementType());
        assertEquals(2, list.getInt(1));
    }
}