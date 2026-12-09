package com.minesystem.agent;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import java.util.List;

/**
 * Progressive-disclosure tool that loads a full action guide (skill) on demand so the stable
 * system prompt only carries a tiny catalog.
 */
public final class SkillTool implements Tool {

    public static final String NAME = "load_skill";

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public String description() {
        return "Load a step-by-step action guide (skill) by name before multi-step lookups or complex workflows. "
                + "Choose a skill name listed under the system prompt's skill catalog; skip for casual chat.";
    }

    @Override
    public JsonObject parametersSchema() {
        JsonObject schema = new JsonObject();
        schema.addProperty("type", "object");
        JsonObject props = new JsonObject();
        JsonObject name = new JsonObject();
        name.addProperty("type", "string");
        name.addProperty("description", "Skill id from the catalog.");
        List<String> ids = SkillStore.onDemandIds();
        if (!ids.isEmpty()) {
            JsonArray values = new JsonArray();
            for (String id : ids) values.add(id);
            name.add("enum", values);
        }
        props.add("name", name);
        schema.add("properties", props);
        JsonArray required = new JsonArray();
        required.add("name");
        schema.add("required", required);
        return schema;
    }

    @Override
    public String execute(JsonObject args) {
        String wanted = args != null && args.has("name") && args.get("name").isJsonPrimitive()
                ? args.get("name").getAsString().trim() : "";
        if (wanted.isEmpty()) {
            return "Error: name is required. Available skills: " + String.join(", ", SkillStore.onDemandIds());
        }
        SkillStore.Skill skill = SkillStore.get(wanted);
        if (skill == null) {
            return "Error: unknown skill '" + wanted + "'. Available skills: "
                    + String.join(", ", SkillStore.onDemandIds());
        }
        return skill.body();
    }
}
