package com.minesystem.agent;

import com.minesystem.knowledge.ReceiptText;
import com.minesystem.persona.Persona;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * {@code speak}: the only way she says anything to the player.
 *
 * <p>The reply used to be whatever text the model wrote last, and that channel is the one every
 * model is trained to fill as an assistant summing up what it did. Speaking through a call makes
 * talking an act she chooses, puts the voice instructions right where the words are written, and
 * leaves the model's own closing text as a draft nobody sees.
 *
 * <p>Not a {@link Tool}: the agent loop runs it itself, because what it does - stream to the bubble
 * and the voice, count against the turn's limit, possibly end the turn - is the loop's business.
 * Its wording lives here rather than in {@code prompts.json} or the persona, for the same reason as
 * {@link ToolReceiptRules}: both are player-editable, and the rules of the channel must hold anyway.
 */
public final class SpeakTool {

    public static final String NAME = "speak";
    private static final java.util.regex.Pattern LEADING_TAG = java.util.regex.Pattern.compile("^\\[e:([^]]*)]\\s*");
    public static final int DEFAULT_LIMIT = 5;
    public static final int MIN_LIMIT = 1;
    public static final int MAX_LIMIT = 10;

    /** One line she says. */
    public record Line(String expression, String text, boolean last) { }

    private SpeakTool() {
    }

    /** The configured limit, or the default when the config is not loaded (tests, early startup). */
    public static int limit() {
        try {
            int value = com.minesystem.config.AisysConfig.SPEAK_LIMIT.get();
            return Math.max(MIN_LIMIT, Math.min(MAX_LIMIT, value));
        } catch (RuntimeException | LinkageError notLoaded) {
            return DEFAULT_LIMIT;
        }
    }

    public static String description(int limit) {
        return "这是你开口说话的唯一方式：text 就是你当面对用户说的话，用户只会看到、听到这里的内容，"
                + "你在别处写的文字用户看不到。用你自己的口吻说，不是写报告：不列清单，不复述工具结果，挑你在意的说。"
                + "expression 选这句话时你的表情。每轮至少开口一次，最多 " + limit + " 次，第 " + limit
                + " 次之后本轮自动结束。final 填 true 表示这是最后一句：本轮立刻结束，之后不能再调用任何工具。"
                + "所以建任务、改任务、追踪任务、完成步骤这类事，要在最后一句之前做完，或者和最后一句放在同一批调用里；"
                + "要先说一句、再去查或改东西时，final 填 false。";
    }

    /**
     * The tool as it is declared to the model.
     *
     * @param expressions the persona's expressions, which become the enum; empty or null leaves the
     *                    field free text, which the loop then ignores unless it names one
     */
    public static JsonObject declaration(Map<String, String> expressions, int limit) {
        JsonObject properties = new JsonObject();
        // Declared before the text so a streaming model writes it first and the bubble can wear it.
        JsonObject expression = new JsonObject();
        expression.addProperty("type", "string");
        expression.addProperty("description", "说这句话时你的表情");
        if (expressions != null && !expressions.isEmpty()) {
            JsonArray names = new JsonArray();
            for (String name : expressions.keySet()) names.add(name);
            expression.add("enum", names);
        }
        properties.add("expression", expression);
        JsonObject text = new JsonObject();
        text.addProperty("type", "string");
        text.addProperty("description", "你说出口的话，原样显示并朗读");
        properties.add("text", text);
        JsonObject last = new JsonObject();
        last.addProperty("type", "boolean");
        last.addProperty("description", "这是不是本轮最后一句。true 之后本轮立刻结束，不能再调用工具；还有事要办就填 false。不填视为 true");
        properties.add("final", last);

        JsonObject parameters = new JsonObject();
        parameters.addProperty("type", "object");
        parameters.add("properties", properties);
        JsonArray required = new JsonArray();
        required.add("expression");
        required.add("text");
        parameters.add("required", required);

        JsonObject function = new JsonObject();
        function.addProperty("name", NAME);
        function.addProperty("description", description(limit));
        function.add("parameters", parameters);
        JsonObject wrapper = new JsonObject();
        wrapper.addProperty("type", "function");
        wrapper.add("function", function);
        return wrapper;
    }

    /** The persona's declaration, or one without an expression list. */
    public static JsonObject declaration(Persona persona, int limit) {
        return declaration(persona == null ? null : persona.expressions, limit);
    }

    /**
     * The system prompt's section on how she speaks.
     *
     * <p>Short, and placed with the voice: the tool's own description says the mechanics, and this
     * says only what the model must believe before its first word - nothing else it writes is seen.
     */
    public static String promptSection(int limit) {
        return "\n# 怎么开口\n"
                + "只能通过 speak 说话（别处的文字用户看不到），每轮至少开口一次，最多 " + limit + " 次。"
                + "答应办事就调对应工具，光说出来不算做了；先办事再以 final=true 收尾。\n";
    }

    /**
     * Reads one call's arguments.
     *
     * @return the line, or null when there is nothing to say
     */
    public static Line read(JsonObject args, Map<String, String> expressions) {
        if (args == null) return null;
        String rawText = string(args, "text");
        String text = (com.minesystem.chat.PseudoToolCallText.containsToolMarkup(rawText)
                ? com.minesystem.chat.PseudoToolCallText.unwrapPlainText(rawText)
                : rawText).strip();
        String expression = string(args, "expression").strip();
        // A model used to the old format may still open with a tag; it becomes the expression
        // when none was chosen, and never reaches the bubble as text.
        java.util.regex.Matcher tag = LEADING_TAG.matcher(text);
        if (tag.find()) {
            if (expression.isEmpty()) expression = tag.group(1).strip();
            text = text.substring(tag.end()).strip();
        }
        // One line is one bubble: a newline inside it would read as the start of the next.
        text = text.replaceAll("\\s*\\R\\s*", " ");
        if (text.isEmpty()) return null;
        if (expressions != null && !expressions.isEmpty() && !expressions.containsKey(expression)) expression = "";
        boolean last = true;
        JsonElement flag = args.get("final");
        if (flag != null && flag.isJsonPrimitive()) {
            try {
                last = flag.getAsJsonPrimitive().isBoolean() ? flag.getAsBoolean()
                        : !"false".equalsIgnoreCase(flag.getAsString().strip());
            } catch (RuntimeException ignored) {
                last = true;
            }
        }
        return new Line(expression, text, last);
    }

    /**
     * The lines of one turn as the single reply everything downstream reads: the first line's
     * expression as the leading tag, one line each. A blank line would read as "a paragraph, then
     * the real reply" to {@code ReplySanitizer}, which keeps only the last block.
     */
    public static String reply(List<Line> lines) {
        return join(lineReplies(lines));
    }

    /** Each line as a reply of its own: its expression tag, then its words. Stored one per bubble. */
    public static List<String> lineReplies(List<Line> lines) {
        List<String> out = new ArrayList<>();
        if (lines == null) return out;
        for (Line line : lines) {
            if (line == null || line.text().isBlank()) continue;
            String expression = line.expression();
            out.add((expression == null || expression.isBlank() ? "" : "[e:" + expression + "] ") + line.text().strip());
        }
        return out;
    }

    /**
     * Line replies as the one text a turn-level reader gets - the HUD, the voice, the callbacks:
     * the first keeps its tag, the rest follow on new lines without theirs, since only a leading
     * tag is read anywhere and a later one would be shown or spoken as words.
     */
    public static String join(List<String> lineReplies) {
        if (lineReplies == null || lineReplies.isEmpty()) return "";
        StringBuilder out = new StringBuilder(lineReplies.get(0));
        for (int i = 1; i < lineReplies.size(); i++) {
            out.append('\n').append(LEADING_TAG.matcher(lineReplies.get(i)).replaceFirst(""));
        }
        return out.toString();
    }

    /** The result the model reads back for a line it said. */
    public static String spokenReceipt(int count, int limit) {
        return ReceiptText.t("minesystem.receipt.speak.spoken", count, limit);
    }

    public static String emptyReceipt() {
        return ReceiptText.error("minesystem.receipt.speak.empty");
    }

    public static String limitReceipt(int limit) {
        return ReceiptText.error("minesystem.receipt.speak.limit", limit);
    }

    /** For background planning, which shares the tools but has no one to talk to. */
    public static String backgroundReceipt() {
        return ReceiptText.error("minesystem.receipt.speak.background");
    }

    /**
     * What a stored assistant message said through speak, one line each, or empty.
     *
     * <p>For readers of the model's view of the history - the summary and the opening-variety note -
     * which no longer see the joined display copy and must find her words in the calls.
     */
    public static String spokenText(JsonObject message) {
        if (message == null || !message.has("tool_calls") || !message.get("tool_calls").isJsonArray()) return "";
        List<String> lines = new ArrayList<>();
        for (JsonElement element : message.getAsJsonArray("tool_calls")) {
            if (!element.isJsonObject()) continue;
            JsonObject function = element.getAsJsonObject().has("function")
                    && element.getAsJsonObject().get("function").isJsonObject()
                    ? element.getAsJsonObject().getAsJsonObject("function") : null;
            if (function == null || !NAME.equals(string(function, "name"))) continue;
            Line line = read(com.minesystem.llm.ToolArguments.first(string(function, "arguments")), null);
            if (line != null) lines.add(line.text());
        }
        return String.join("\n", lines);
    }

    /** The one-off instruction for the forced request after a turn that never spoke. */
    public static final String FORCE_INSTRUCTION = "你刚才没有开口，用户什么也没看到。现在用 speak 把你想对用户说的话说出来。";

    private static String string(JsonObject args, String key) {
        JsonElement element = args.get(key);
        if (element == null || element.isJsonNull() || !element.isJsonPrimitive()) return "";
        try {
            return element.getAsString();
        } catch (RuntimeException e) {
            return "";
        }
    }
}
