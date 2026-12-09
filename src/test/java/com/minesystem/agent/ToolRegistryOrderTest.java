package com.minesystem.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.google.gson.JsonObject;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * The tools array is part of the provider's cached prefix, so its order is request data rather than
 * an implementation detail. This test protects the authored registration order from drifting back
 * to HashMap bucket order or being changed by a later replacement.
 */
class ToolRegistryOrderTest {

    private static Tool tool(String name) {
        return new Tool() {
            @Override public String name() { return name; }
            @Override public String description() { return name; }
            @Override public JsonObject parametersSchema() { return new JsonObject(); }
            @Override public String execute(JsonObject args) { return name; }
        };
    }

    private static List<String> names(ToolRegistry registry) {
        return registry.toOpenAiTools().stream()
                .map(json -> json.getAsJsonObject("function").get("name").getAsString())
                .toList();
    }

    @Test
    void emittedToolsKeepRegistrationOrder() {
        ToolRegistry registry = new ToolRegistry();
        registry.register(tool("beta"));
        registry.register(tool("alpha"));
        registry.register(tool("gamma"));

        assertEquals(List.of("beta", "alpha", "gamma"), names(registry));
    }

    @Test
    void replacingAToolDoesNotMoveItsSlot() {
        ToolRegistry registry = new ToolRegistry();
        registry.register(tool("first"));
        registry.register(tool("second"));
        registry.register(tool("first"));

        assertEquals(List.of("first", "second"), names(registry));
    }
}
