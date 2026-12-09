package com.minesystem.agent;

import com.google.gson.*;
import java.util.*;

public class ToolRegistry {
    /**
     * Registration order, kept on purpose.
     *
     * <p>This was a HashMap, and the emitted order was then bucket order - a function of the name
     * hashes and the table size. It happened to be reproducible across runs, which is worse than
     * random: the order was arbitrary and looked stable, so nothing said that adding a twenty-fifth
     * tool resizes the table and reshuffles every request's tools array. That array is part of the
     * provider's cached prefix and its order is compared, not ignored (measured: the same two tools
     * in one order reported 1,920 cached tokens, the other order 1,792), so a reshuffle is a
     * full-price conversation for every player who updates.
     *
     * <p>Registration order rather than alphabetical because it is authored in one place, and a
     * tool that only registers when JEI or FTB Quests is installed then leaves its own slot empty
     * instead of moving every tool after it.
     */
    private final Map<String, Tool> tools = new LinkedHashMap<>();
    private static final Gson GSON = new Gson();

    public void register(Tool t) {
        tools.put(t.name(), t);
    }

    public List<JsonObject> toOpenAiTools() {
        List<JsonObject> list = new ArrayList<>();
        for (Tool t : tools.values()) {
            list.add(toOpenAiTool(t));
        }
        return list;
    }

    /** Serializes only the named registered tools, preserving registration order. */
    public List<JsonObject> toOpenAiTools(String... names) {
        if (names == null || names.length == 0) return List.of();
        Set<String> wanted = new HashSet<>(Arrays.asList(names));
        List<JsonObject> list = new ArrayList<>();
        for (Tool t : tools.values()) {
            if (wanted.contains(t.name())) list.add(toOpenAiTool(t));
        }
        return list;
    }

    public static JsonObject toOpenAiTool(Tool t) {
        JsonObject wrapper = new JsonObject();
        wrapper.addProperty("type", "function");
        JsonObject fn = new JsonObject();
        fn.addProperty("name", t.name());
        fn.addProperty("description", t.description());
        fn.add("parameters", t.parametersSchema());
        wrapper.add("function", fn);
        return wrapper;
    }

    /**
     * Runs a tool, always returning something a reader can act on.
     *
     * <p>Every failure path produces a non-empty explanation. That matters beyond the
     * model: the chat transcript shows a tool call as an expandable row whose body is this
     * string, so a blank return would leave the player looking at a call with nothing
     * under it and no way to tell whether it failed or simply said nothing.
     */
    public String execute(String name, String argsJson) {
        Tool t = tools.get(name);
        if (t == null) {
            // Two readers: the model corrects itself from this, and the transcript shows it to the
            // player, so it says the same thing in both languages.
            return "Error: 没有名为 '" + name + "' 的工具。可用的有："
                    + String.join(", ", new TreeSet<>(tools.keySet()));
        }
        JsonObject args = com.minesystem.llm.ToolArguments.first(argsJson);
        if (args == null) {
            // The shape of what arrived is described, never quoted: an error message carrying a
            // malformed payload back to the model is how a parse failure turned into an HTTP 500 on
            // the next request, and the player saw nothing at all.
            return "Error: '" + name + "' 的参数无法解析为 JSON 对象："
                    + com.minesystem.llm.ToolArguments.describe(argsJson);
        }
        try {
            String result = t.execute(args);
            return result == null ? "" : result;
        } catch (Exception e) {
            return "Error: '" + name + "' 执行失败（" + describe(e) + "）。";
        }
    }

    /** Type plus message: an exception with a null message must still say something. */
    private static String describe(Throwable t) {
        String message = t.getMessage();
        return message == null || message.isBlank()
                ? t.getClass().getSimpleName()
                : t.getClass().getSimpleName() + ": " + message;
    }

}
