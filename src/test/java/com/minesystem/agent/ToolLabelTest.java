package com.minesystem.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * The status line is player-facing, so a tool must never show its raw snake_case
 * name. These tests pin the mapping for every registered tool and the argument
 * extraction that makes the label specific.
 */
class ToolLabelTest {

    private static final String[] REGISTERED = {
        "item_info", "list_items", "pack_info", "list_inventory", "player_status",
        "find_recipes", "wiki_query", "mcmod_query",
        "find_cards", "show_card",
        "query_goals", "confirm_goal", "query_affinity", "adjust_affinity",
        "pin_message", "list_pinned",
        "create_quest", "query_quests", "update_quest", "complete_step",
    };

    @Test
    void everyRegisteredToolHasAChineseLabel() {
        for (String tool : REGISTERED) {
            String label = AgentLoop.toolLabel(tool, "{}");
            assertFalse(label.startsWith("调用 "),
                    "tool '" + tool + "' fell through to the raw-name default: " + label);
            assertTrue(label.chars().anyMatch(c -> c > 0x2E00),
                    "tool '" + tool + "' label is not Chinese: " + label);
        }
    }

    @Test
    void subjectIsAppendedWhenAnArgumentIsPresent() {
        assertEquals("查询物品：铁锭", AgentLoop.toolLabel("item_info", "{\"item\":\"铁锭\"}"));
        assertEquals("列物品清单：minecraft:planks",
                AgentLoop.toolLabel("list_items", "{\"tag\":\"minecraft:planks\"}"));
        assertEquals("查配方：橡木木板",
                AgentLoop.toolLabel("find_recipes", "{\"output\":\"橡木木板\"}"));
    }

    @Test
    void anItemIdThatCannotBeNamedStaysAsGiven() {
        // Outside the game the registry is unavailable; the id is shown rather than nothing.
        assertEquals("查配方：create:water_wheel",
                AgentLoop.toolLabel("find_recipes", "{\"output\":\"create:water_wheel\"}"));
        assertEquals("铁锭", AgentLoop.readableSubject(" 铁锭 "));
        assertEquals("#forge:ingots", AgentLoop.readableSubject("#forge:ingots"));
    }

    @Test
    void malformedArgumentsCostTheSubjectNotTheLabel() {
        assertEquals("查配方", AgentLoop.toolLabel("find_recipes", "not json"));
        assertEquals("查配方", AgentLoop.toolLabel("find_recipes", null));
        assertEquals("查配方", AgentLoop.toolLabel("find_recipes", "{\"output\":\"\"}"));
    }

    @Test
    void modOutranksSearchSoTheLabelNamesTheRealSubject() {
        // list_items(mod=aether, search=sapling) used to label itself "列物品清单：sapling",
        // naming the filter rather than what was being filtered.
        assertEquals("列物品清单：aether",
                AgentLoop.toolLabel("list_items", "{\"mod\":\"aether\",\"search\":\"sapling\"}"));
    }

    @Test
    void itemFieldsUseLocalizedNamesWhileTagsAndSearchesStayLiteral() {
        java.util.function.Function<String, String> names = id -> "水车";
        assertEquals("查询物品：水车", AgentLoop.toolLabel("item_info", "{\"item\":\"create:water_wheel\"}", names));
        assertEquals("查配方：水车", AgentLoop.toolLabel("find_recipes", "{\"output\":\"create:water_wheel\"}", names));
        assertEquals("查配方：水车", AgentLoop.toolLabel("find_recipes", "{\"ingredient\":\"create:water_wheel\"}", names));
        assertEquals("列物品清单：#forge:ingots",
                AgentLoop.toolLabel("list_items", "{\"tag\":\"#forge:ingots\"}", names));
        assertEquals("列物品清单：minecraft:gear",
                AgentLoop.toolLabel("list_items", "{\"search\":\"minecraft:gear\"}", names));
        assertEquals("查配方：水车",
                AgentLoop.toolLabel("find_recipes", "{\"output\":\"item:create:water_wheel\"}", names));
    }

    @Test
    void unknownOrUnavailableItemNamesFallBackToTheOriginalValue() {
        assertEquals("查配方：unknown:machine_part",
                AgentLoop.toolLabel("find_recipes", "{\"output\":\"unknown:machine_part\"}", id -> id));
        assertEquals("查配方：unknown:machine_part",
                AgentLoop.toolLabel("find_recipes", "{\"output\":\"unknown:machine_part\"}", id -> " "));
        assertEquals("查配方：unknown:machine_part",
                AgentLoop.toolLabel("find_recipes", "{\"output\":\"unknown:machine_part\"}", id -> {
                    throw new IllegalStateException("registry unavailable");
                }));
        assertEquals("查配方：item:unknown:machine_part",
                AgentLoop.toolLabel("find_recipes", "{\"output\":\"item:unknown:machine_part\"}", id -> id));
    }

    @Test
    void productionNameResolverUsesStackHoverNameAndRetainsUnavailableFallback() throws Exception {
        String source = java.nio.file.Files.readString(java.nio.file.Path.of(
                "src/main/java/com/minesystem/agent/AgentLoop.java"));
        assertTrue(source.contains("hoverName(new net.minecraft.world.item.ItemStack("));
        assertTrue(source.contains("stack.getHoverName().getString()"));
        assertFalse(source.contains("getDescriptionId()"));
        // Source contract only: actual modded hover names require a loaded game registry.
        assertEquals("unknown:item", AgentLoop.hoverName(null, "unknown:item"));
    }

}
