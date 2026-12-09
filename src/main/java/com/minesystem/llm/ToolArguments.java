package com.minesystem.llm;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonSyntaxException;
import com.mojang.logging.LogUtils;
import org.slf4j.Logger;

import java.util.ArrayList;
import java.util.List;

/**
 * Reads the arguments a model sent for a tool call, including the malformed ways it does that.
 *
 * <p>Written because of a real answer that failed: a model sent two JSON objects glued together,
 * {@code {"mod":"ars_nouveau","search":"lectern"}{"mod":"ars_nouveau","search":"storage"}}, intending
 * two lookups in one call. Gson parses strictly and refused it, the tool reported the whole string back
 * as an error, that error went into the model's context, and the next request came back HTTP 500 -
 * so the player saw nothing at all. Three things were wrong and only the first is the model's:
 *
 * <ul>
 *   <li>a concatenation of objects is a shape models produce deliberately, and it means "these
 *       arguments, twice" - so it is read as several calls rather than rejected;</li>
 *   <li>an error message must never carry a malformed payload back to the model: quoting the thing
 *       that broke parsing is how a parse error escalates into a failed request;</li>
 *   <li>so what is returned here is always a parseable object or a short explanation, never the raw
 *       text.</li>
 * </ul>
 */
public final class ToolArguments {

    private static final Logger LOGGER = LogUtils.getLogger();
    /** How many glued objects to accept before deciding the model is looping. */
    private static final int MAX_PIECES = 8;

    private ToolArguments() {
    }

    /** The arguments as one object, or null when the text cannot be read as any object. */
    public static JsonObject first(String arguments) {
        List<JsonObject> all = all(arguments);
        return all.isEmpty() ? null : all.get(0);
    }

    /**
     * Every object the text contains, in order.
     *
     * <p>An empty or blank argument is one empty object - a tool with no parameters is called with
     * nothing to say, which is not an error. A single object is itself. Several objects in a row are
     * the calls the model meant to make.
     */
    public static List<JsonObject> all(String arguments) {
        List<JsonObject> result = new ArrayList<>();
        if (arguments == null || arguments.isBlank()) {
            result.add(new JsonObject());
            return result;
        }

        String text = arguments.trim();
        int at = 0;
        while (at < text.length() && result.size() < MAX_PIECES) {
            // Skip whatever separates the pieces: whitespace, or a comma some models add.
            while (at < text.length()
                    && (Character.isWhitespace(text.charAt(at)) || text.charAt(at) == ',')) {
                at++;
            }
            if (at >= text.length()) break;

            JsonElement parsed = readOne(text.substring(at));
            if (parsed == null || !parsed.isJsonObject()) {
                // Not a run of objects - either one object with something appended, or text that is not
                // JSON at all. Either way the whole thing is offered as one object, and if that fails
                // there is nothing to read.
                JsonElement whole = tryParse(text);
                if (whole != null && whole.isJsonObject()) {
                    result.clear();
                    result.add(whole.getAsJsonObject());
                    return result;
                }
                return result;
            }
            JsonObject object = parsed.getAsJsonObject();
            result.add(object);
            at += consumedLength(text.substring(at), object);
        }
        if (result.size() >= MAX_PIECES) {
            LOGGER.debug("[minesystem] tool arguments held more than {} objects; using the first",
                    MAX_PIECES);
        }
        return result;
    }

    /** Parses one object at the start of the text, tolerating anything trailing after it. */
    private static JsonElement readOne(String text) {
        JsonElement lenient = tryParseLenient(text);
        if (lenient != null) return lenient;
        // A trailing fragment defeats even lenient mode, so the object's own extent is measured and
        // only that part parsed - which is what makes a concatenation readable.
        int end = endOfFirstObject(text);
        if (end <= 0) return null;
        return tryParse(text.substring(0, end));
    }

    /** How many characters the object occupies at the start of the text. */
    private static int consumedLength(String text, JsonObject parsed) {
        int end = endOfFirstObject(text);
        if (end > 0) return end;
        // Could not measure it: fall back to the serialized length, which is accurate for a plain
        // object and only ever used to advance past what was just read.
        return Math.max(1, parsed.toString().length());
    }

    /**
     * The index just past the first complete object, or -1.
     *
     * <p>Brace counting, but only outside strings, so a brace inside a search term cannot end the
     * object early.
     */
    private static int endOfFirstObject(String text) {
        int depth = 0;
        boolean inString = false;
        boolean escaped = false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (inString) {
                if (escaped) escaped = false;
                else if (c == '\\') escaped = true;
                else if (c == '"') inString = false;
                continue;
            }
            if (c == '"') inString = true;
            else if (c == '{') depth++;
            else if (c == '}') {
                depth--;
                if (depth == 0) return i + 1;
                if (depth < 0) return -1;
            }
        }
        return -1;
    }

    private static JsonElement tryParse(String text) {
        try {
            return JsonParser.parseString(text);
        } catch (JsonSyntaxException e) {
            return null;
        }
    }

    private static JsonElement tryParseLenient(String text) {
        try (com.google.gson.stream.JsonReader reader =
                     new com.google.gson.stream.JsonReader(new java.io.StringReader(text))) {
            reader.setLenient(true);
            JsonElement element = com.google.gson.internal.Streams.parse(reader);
            return reader.peek() == com.google.gson.stream.JsonToken.END_DOCUMENT ? element : null;
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * A short, safe description of what was received, for an error the model will read.
     *
     * <p>Deliberately not the payload. The failure this exists to prevent put a malformed JSON string
     * into the model's context, and the very next request died with HTTP 500 - an error message has to
     * be something the model can act on, and a wall of broken JSON is not.
     */
    public static String describe(String arguments) {
        if (arguments == null || arguments.isBlank()) return "（空）";
        String trimmed = arguments.trim();
        // A SHORT opening only, and never the whole thing. The point is to let the model recognise what
        // it sent - a few characters and the shape are enough for that - while keeping the message small
        // and clean. Quoting the payload in full is what the original error did, and it was followed by
        // HTTP 500 on the next request.
        String head = trimmed.length() > 24 ? trimmed.substring(0, 24) + "…" : trimmed;
        return "收到 " + trimmed.length() + " 个字符，开头是 " + head.replace("\"", "'");
    }
}
