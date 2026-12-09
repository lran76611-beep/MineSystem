package com.minesystem.chat;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Unwraps literal tool-call text leaked by models — legacy {@code [调用工具 speak({...})]},
 * DeepSeek DSML ({@code <｜DSML｜invoke name="speak">...}), Anthropic-style XML
 * ({@code <function_calls><invoke ...>}), and Qwen/Hermes {@code <tool_call>{...}</tool_call>} —
 * back into natural speech, and strips leaked non-{@code speak} blocks plus any stray/malformed
 * tool-call markup tags (such as {@code </｜｜DSML｜｜ parameter>}).
 */
public final class PseudoToolCallText {

    private static final Pattern HEADER = Pattern.compile("\\[\\s*调用工具\\s+([A-Za-z0-9_.-]+)\\s*\\(");
    private static final Pattern VALID_EXPRESSION = Pattern.compile("^[A-Za-z0-9_-]+$");
    private static final Pattern LEADING_EXPRESSION_TAG = Pattern.compile("^\\s*\\[\\s*[eE]\\s*:[^\\]]*]");
    private static final Pattern BLANK_LINES = Pattern.compile("\\r?\\n\\s*\\r?\\n+");

    /** DeepSeek DSML / XML invoke & parameter tags (tolerates full-width ｜, ASCII |, repeated bars, extra spaces). */
    private static final Pattern XML_INVOKE_OPEN = Pattern.compile(
            "(?is)<\\s*(?:[｜|]+\\s*DSML\\s*[｜|]+\\s*)?invoke\\s+[^>]*\\bname\\s*=\\s*[\"']([^\"']+)[\"'][^>]*>");
    private static final Pattern XML_INVOKE_CLOSE = Pattern.compile(
            "(?is)</\\s*(?:[｜|]+\\s*DSML\\s*[｜|]+\\s*)?invoke\\s*>");
    private static final Pattern XML_FUNCTION_CALLS_CLOSE = Pattern.compile(
            "(?is)</\\s*(?:[｜|]+\\s*DSML\\s*[｜|]+\\s*)?function_calls\\s*>");
    private static final Pattern XML_PARAM_OPEN = Pattern.compile(
            "(?is)<\\s*(?:[｜|]+\\s*DSML\\s*[｜|]+\\s*)?parameter\\s+[^>]*\\bname\\s*=\\s*[\"']([^\"']+)[\"'][^>]*>");
    private static final Pattern XML_PARAM_CLOSE = Pattern.compile(
            "(?is)</\\s*(?:[｜|]+\\s*DSML\\s*[｜|]+\\s*)?parameter\\s*>");

    /** Qwen / Hermes / MiniMax JSON tool_call block. */
    private static final Pattern TOOL_CALL_JSON_BLOCK = Pattern.compile(
            "(?is)<\\s*(?:minimax:)?tool_call(?:\\s+[^>]*)?>\\s*(.*?)\\s*</\\s*(?:minimax:)?tool_call\\s*>");

    /** Stray/orphaned/malformed tool-call markup patterns stripped in the final pass. */
    private static final Pattern STRAY_DSML_TAG = Pattern.compile(
            "(?is)</?\\s*[｜|]+\\s*DSML\\s*[｜|]+[^>]*>");
    private static final Pattern STRAY_DSML_TRUNCATED_TAIL = Pattern.compile(
            "(?is)</?\\s*[｜|]+\\s*DSML\\b[^\\r\\n]*$");
    private static final Pattern STRAY_DS_TOOL_TOKEN = Pattern.compile(
            "(?is)</?\\s*[｜|]+\\s*tool[_\\u2581][^>]*>");
    private static final Pattern STRAY_XML_WRAPPER = Pattern.compile(
            "(?is)</?\\s*(?:function_calls|tool_call|tool_calls|minimax:tool_call)(?:\\s+[^>]*)?>");
    private static final Pattern STRAY_XML_NAMED_OPEN = Pattern.compile(
            "(?is)<\\s*(?:invoke|parameter)\\s+[^>]*\\bname\\s*=\\s*[\"'][^\"']*[\"'][^>]*>");
    private static final Pattern STRAY_XML_CLOSE = Pattern.compile(
            "(?is)</\\s*(?:invoke|parameter)\\s*>");

    private PseudoToolCallText() {
    }

    public static boolean containsPseudoToolCall(String raw) {
        return raw != null && (raw.contains("调用工具") || containsToolMarkup(raw));
    }

    /** True when {@code raw} contains leaked DSML, DeepSeek tool tokens, or XML tool-call markup. */
    public static boolean containsToolMarkup(String raw) {
        if (raw == null || raw.isEmpty() || raw.indexOf('<') < 0) return false;
        return STRAY_DSML_TAG.matcher(raw).find()
                || STRAY_DSML_TRUNCATED_TAIL.matcher(raw).find()
                || STRAY_DS_TOOL_TOKEN.matcher(raw).find()
                || STRAY_XML_WRAPPER.matcher(raw).find()
                || STRAY_XML_NAMED_OPEN.matcher(raw).find()
                || STRAY_XML_CLOSE.matcher(raw).find();
    }

    /** Strips any stray or malformed tool-call XML/DSML tags without disturbing normal prose. */
    public static String stripStrayToolMarkup(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        if (raw.indexOf('<') < 0) return raw;
        String out = STRAY_DSML_TAG.matcher(raw).replaceAll("");
        out = STRAY_DSML_TRUNCATED_TAIL.matcher(out).replaceAll("");
        out = STRAY_DS_TOOL_TOKEN.matcher(out).replaceAll("");
        out = STRAY_XML_WRAPPER.matcher(out).replaceAll("");
        out = STRAY_XML_NAMED_OPEN.matcher(out).replaceAll("");
        out = STRAY_XML_CLOSE.matcher(out).replaceAll("");
        return out.strip();
    }

    /** Unwraps pseudo-{@code speak} calls and attaches a leading {@code [e:expression]} tag when valid. */
    public static String unwrapWithExpression(String raw) {
        return unwrap(raw, true);
    }

    /** Unwraps pseudo-{@code speak} calls to plain spoken text without adding expression tags. */
    public static String unwrapPlainText(String raw) {
        return unwrap(raw, false);
    }

    private static String unwrap(String raw, boolean includeExpression) {
        if (raw == null || raw.isEmpty() || !containsPseudoToolCall(raw)) {
            return raw == null ? "" : raw;
        }
        String[] firstExpression = {null};
        String current = raw;
        if (current.contains("调用工具")) {
            current = unwrapBracketCalls(current, includeExpression, firstExpression);
        }
        if (current.indexOf('<') >= 0) {
            current = unwrapXmlInvocations(current, includeExpression, firstExpression);
            current = unwrapToolCallJsonBlocks(current, includeExpression, firstExpression);
            current = unwrapOrphanXmlParams(current, includeExpression, firstExpression);
            current = stripStrayToolMarkup(current);
        }
        String result = current.strip();
        if (includeExpression && firstExpression[0] != null && !result.isEmpty()
                && !LEADING_EXPRESSION_TAG.matcher(result).find()) {
            result = "[e:" + firstExpression[0] + "] " + result;
        }
        return result;
    }

    private static String unwrapBracketCalls(String raw, boolean includeExpression, String[] firstExpression) {
        StringBuilder out = new StringBuilder(raw.length());
        int pos = 0;
        Matcher matcher = HEADER.matcher(raw);
        while (pos < raw.length() && matcher.find(pos)) {
            out.append(raw, pos, matcher.start());
            String toolName = matcher.group(1);
            int argsStart = matcher.end();
            int argsEnd = findMatchingParen(raw, argsStart);
            if (argsEnd < 0) {
                out.append(raw, matcher.start(), raw.length());
                pos = raw.length();
                break;
            }
            int closeBracket = argsEnd + 1;
            while (closeBracket < raw.length() && Character.isWhitespace(raw.charAt(closeBracket))) {
                closeBracket++;
            }
            if (closeBracket >= raw.length() || raw.charAt(closeBracket) != ']') {
                out.append(raw, matcher.start(), argsEnd + 1);
                pos = argsEnd + 1;
                continue;
            }
            String block = raw.substring(matcher.start(), closeBracket + 1);
            String argsRaw = raw.substring(argsStart, argsEnd).trim();
            if ("speak".equals(toolName)) {
                ParsedSpeak parsed = parseSpeak(argsRaw);
                if (parsed == null) {
                    out.append(block);
                } else {
                    recordSpeak(out, parsed, includeExpression, firstExpression);
                }
            }
            // Non-speak [调用工具 <name>(...)] fragments are stripped silently.
            pos = closeBracket + 1;
        }
        if (pos < raw.length()) {
            out.append(raw, pos, raw.length());
        }
        return out.toString();
    }

    private static String unwrapXmlInvocations(String raw, boolean includeExpression, String[] firstExpression) {
        Matcher open = XML_INVOKE_OPEN.matcher(raw);
        if (!open.find()) return raw;
        StringBuilder out = new StringBuilder(raw.length());
        int pos = 0;
        open.reset();
        while (pos < raw.length() && open.find(pos)) {
            out.append(raw, pos, open.start());
            String toolName = open.group(1) == null ? "" : open.group(1).strip();
            int bodyStart = open.end();
            int bodyEnd = raw.length();
            int nextPos = raw.length();

            Matcher close = XML_INVOKE_CLOSE.matcher(raw);
            if (close.find(bodyStart)) {
                bodyEnd = close.start();
                nextPos = close.end();
            }
            // Guard against a missing </invoke> swallowing the next <invoke> or </function_calls>.
            Matcher nextOpen = XML_INVOKE_OPEN.matcher(raw);
            if (nextOpen.find(bodyStart) && nextOpen.start() < bodyEnd) {
                bodyEnd = nextOpen.start();
                nextPos = nextOpen.start();
            }
            Matcher fcClose = XML_FUNCTION_CALLS_CLOSE.matcher(raw);
            if (fcClose.find(bodyStart) && fcClose.start() < bodyEnd) {
                bodyEnd = fcClose.start();
                nextPos = fcClose.end();
            }

            if ("speak".equalsIgnoreCase(toolName)) {
                ParsedSpeak parsed = parseXmlSpeakBody(raw.substring(bodyStart, bodyEnd));
                if (parsed != null) {
                    recordSpeak(out, parsed, includeExpression, firstExpression);
                }
            }
            // Non-speak XML/DSML invoke blocks are stripped silently.
            pos = nextPos;
        }
        if (pos < raw.length()) {
            out.append(raw, pos, raw.length());
        }
        return out.toString();
    }

    private static ParsedSpeak parseXmlSpeakBody(String body) {
        if (body == null || body.isBlank()) return null;
        String text = null;
        String expression = null;
        Matcher open = XML_PARAM_OPEN.matcher(body);
        int pos = 0;
        while (pos < body.length() && open.find(pos)) {
            String paramName = open.group(1) == null ? "" : open.group(1).strip();
            int valStart = open.end();
            int valEnd = body.length();
            int nextPos = body.length();

            Matcher close = XML_PARAM_CLOSE.matcher(body);
            if (close.find(valStart)) {
                valEnd = close.start();
                nextPos = close.end();
            }
            Matcher nextOpen = XML_PARAM_OPEN.matcher(body);
            if (nextOpen.find(valStart) && nextOpen.start() < valEnd) {
                valEnd = nextOpen.start();
                nextPos = nextOpen.start();
            }

            String val = stripStrayToolMarkup(body.substring(valStart, valEnd)).strip();
            if ("text".equalsIgnoreCase(paramName) && !val.isEmpty()) {
                // Keep multi-paragraph unwrapped speech intact through ReplySanitizer.
                text = collapseBlankLines(val);
            } else if ("expression".equalsIgnoreCase(paramName) && VALID_EXPRESSION.matcher(val).matches()) {
                expression = val;
            }
            pos = nextPos;
        }
        return text == null || text.isEmpty() ? null : new ParsedSpeak(expression, text);
    }

    private static String unwrapToolCallJsonBlocks(String raw, boolean includeExpression, String[] firstExpression) {
        Matcher m = TOOL_CALL_JSON_BLOCK.matcher(raw);
        if (!m.find()) return raw;
        StringBuilder out = new StringBuilder(raw.length());
        int pos = 0;
        m.reset();
        while (pos < raw.length() && m.find(pos)) {
            out.append(raw, pos, m.start());
            String payload = m.group(1) == null ? "" : m.group(1).strip();
            try {
                JsonElement el = JsonParser.parseString(payload);
                if (el.isJsonObject()) {
                    JsonObject obj = el.getAsJsonObject();
                    String name = obj.has("name") && obj.get("name").isJsonPrimitive()
                            ? obj.get("name").getAsString().strip() : "";
                    if ("speak".equalsIgnoreCase(name)) {
                        JsonElement argsEl = obj.has("arguments") ? obj.get("arguments") : obj.get("parameters");
                        String argsJson = argsEl == null || argsEl.isJsonNull() ? ""
                                : argsEl.isJsonPrimitive() ? argsEl.getAsString() : argsEl.toString();
                        ParsedSpeak parsed = parseSpeak(argsJson);
                        if (parsed != null) {
                            recordSpeak(out, new ParsedSpeak(parsed.expression(), collapseBlankLines(parsed.text())),
                                    includeExpression, firstExpression);
                        }
                    }
                    // Non-speak <tool_call> JSON blocks are stripped silently.
                }
            } catch (RuntimeException malformed) {
                // Malformed <tool_call> payload is dropped rather than leaked raw to the player.
            }
            pos = m.end();
        }
        if (pos < raw.length()) {
            out.append(raw, pos, raw.length());
        }
        return out.toString();
    }

    /** Handles orphaned {@code <...parameter name="...">value</...parameter>} blocks left after a gateway drop-out. */
    private static String unwrapOrphanXmlParams(String raw, boolean includeExpression, String[] firstExpression) {
        Matcher open = XML_PARAM_OPEN.matcher(raw);
        if (!open.find()) return raw;
        StringBuilder out = new StringBuilder(raw.length());
        int pos = 0;
        open.reset();
        while (pos < raw.length() && open.find(pos)) {
            out.append(raw, pos, open.start());
            String paramName = open.group(1) == null ? "" : open.group(1).strip();
            int valStart = open.end();
            int valEnd = raw.length();
            int nextPos = raw.length();

            Matcher close = XML_PARAM_CLOSE.matcher(raw);
            if (close.find(valStart)) {
                valEnd = close.start();
                nextPos = close.end();
            }
            Matcher nextOpen = XML_PARAM_OPEN.matcher(raw);
            if (nextOpen.find(valStart) && nextOpen.start() < valEnd) {
                valEnd = nextOpen.start();
                nextPos = nextOpen.start();
            }
            Matcher invClose = XML_INVOKE_CLOSE.matcher(raw);
            if (invClose.find(valStart) && invClose.start() < valEnd) {
                valEnd = invClose.start();
                nextPos = invClose.end();
            }
            Matcher fcClose = XML_FUNCTION_CALLS_CLOSE.matcher(raw);
            if (fcClose.find(valStart) && fcClose.start() < valEnd) {
                valEnd = fcClose.start();
                nextPos = fcClose.end();
            }

            String val = stripStrayToolMarkup(raw.substring(valStart, valEnd)).strip();
            if ("text".equalsIgnoreCase(paramName) && !val.isEmpty()) {
                appendLine(out, collapseBlankLines(val));
            } else if ("expression".equalsIgnoreCase(paramName) && includeExpression
                    && firstExpression[0] == null && VALID_EXPRESSION.matcher(val).matches()) {
                firstExpression[0] = val;
            }
            // Non-text orphaned parameters (e.g. expression/final/query/item) are stripped silently.
            pos = nextPos;
        }
        if (pos < raw.length()) {
            out.append(raw, pos, raw.length());
        }
        return out.toString();
    }

    private static void recordSpeak(StringBuilder out, ParsedSpeak parsed,
                                    boolean includeExpression, String[] firstExpression) {
        if (includeExpression && firstExpression[0] == null && parsed.expression() != null) {
            firstExpression[0] = parsed.expression();
        }
        if (!parsed.text().isEmpty()) {
            appendLine(out, parsed.text());
        }
    }

    private static String collapseBlankLines(String text) {
        return text == null ? "" : BLANK_LINES.matcher(text).replaceAll("\n").strip();
    }

    private static int findMatchingParen(String text, int start) {
        int depth = 1;
        boolean inString = false;
        boolean escaped = false;
        for (int i = start; i < text.length(); i++) {
            char c = text.charAt(i);
            if (inString) {
                if (escaped) {
                    escaped = false;
                } else if (c == '\\') {
                    escaped = true;
                } else if (c == '"') {
                    inString = false;
                }
            } else {
                if (c == '"') {
                    inString = true;
                } else if (c == '(') {
                    depth++;
                } else if (c == ')') {
                    depth--;
                    if (depth == 0) {
                        return i;
                    }
                }
            }
        }
        return -1;
    }

    private record ParsedSpeak(String expression, String text) { }

    private static ParsedSpeak parseSpeak(String argsRaw) {
        if (argsRaw == null || argsRaw.isEmpty()) return null;
        try {
            JsonElement parsed = JsonParser.parseString(argsRaw);
            if (!parsed.isJsonObject()) return null;
            JsonObject obj = parsed.getAsJsonObject();
            if (!obj.has("text") || !obj.get("text").isJsonPrimitive()) return null;
            String text = stripStrayToolMarkup(obj.get("text").getAsString());
            String expression = null;
            if (obj.has("expression") && obj.get("expression").isJsonPrimitive()) {
                String candidate = obj.get("expression").getAsString().trim();
                if (VALID_EXPRESSION.matcher(candidate).matches()) {
                    expression = candidate;
                }
            }
            return new ParsedSpeak(expression, text);
        } catch (RuntimeException malformed) {
            return null;
        }
    }

    private static void appendLine(StringBuilder out, String text) {
        if (!out.isEmpty() && !Character.isWhitespace(out.charAt(out.length() - 1))
                && !Character.isWhitespace(text.charAt(0))) {
            out.append('\n');
        }
        out.append(text);
    }
}
