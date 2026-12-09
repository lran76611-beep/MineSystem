package com.minesystem.agent;

import com.google.gson.JsonObject;
import java.time.LocalDateTime;

public class DemoTools {
    public static class TimeTool implements Tool {
        @Override public String name() { return "aisys_time"; }
        @Override public String description() { return "Get current system time and mod version."; }
        @Override public JsonObject parametersSchema() {
            JsonObject obj = new JsonObject();
            obj.addProperty("type", "object");
            obj.add("properties", new JsonObject());
            return obj;
        }
        @Override public String execute(JsonObject args) {
            return "now=" + LocalDateTime.now() + ", mod_version=" + modVersion();
        }

        /** Read from the mod container, not hardcoded: this string is shown to the model. */
        private static String modVersion() {
            try {
                return net.minecraftforge.fml.ModList.get().getModContainerById("minesystem")
                        .map(container -> container.getModInfo().getVersion().toString())
                        .orElse("unknown");
            } catch (Throwable t) {
                return "unknown";
            }
        }
    }

    public static class EchoTool implements Tool {
        @Override public String name() { return "aisys_echo"; }
        @Override public String description() { return "Echo back a message."; }
        @Override public JsonObject parametersSchema() {
            JsonObject obj = new JsonObject();
            obj.addProperty("type", "object");
            JsonObject props = new JsonObject();
            JsonObject msg = new JsonObject();
            msg.addProperty("type", "string");
            props.add("message", msg);
            obj.add("properties", props);
            return obj;
        }
        @Override public String execute(JsonObject args) {
            return args.has("message") ? args.get("message").getAsString() : "Empty";
        }
    }
}
