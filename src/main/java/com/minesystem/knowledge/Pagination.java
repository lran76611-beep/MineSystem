package com.minesystem.knowledge;

import com.google.gson.JsonObject;

import java.util.List;

/**
 * Windowing for tools that can produce more results than belong in a prompt.
 *
 * <p>Tools here search whole registries, so a query like "what uses iron" can match
 * hundreds of recipes. Returning all of them is not an option — it would flood the
 * context and crowd out the conversation — but truncating silently is worse than
 * either: the model has no way to know the rest exists, so it answers as if it had
 * seen everything, and the player gets a confident partial answer.
 *
 * <p>So a page is returned along with a line saying how many there are and how to ask
 * for the next one. The model can then choose: answer from the page, request more, or
 * put the lot on a card where the player can browse it.
 *
 * <p>Every tool that searches uses the same argument name and the same wording, so the
 * pattern is learned once.
 */
public final class Pagination {

    /** Results per page. Enough to be useful, small enough not to crowd a prompt. */
    public static final int PAGE_SIZE = 12;

    /** Hard ceiling on a requested page, so a large limit cannot undo the point. */
    public static final int MAX_PAGE_SIZE = 40;

    private final int offset;
    private final int limit;

    private Pagination(int offset, int limit) {
        this.offset = offset;
        this.limit = limit;
    }

    /**
     * Reads {@code offset} and {@code limit} from a tool's arguments.
     *
     * <p>Negative or unparsable values fall back to the first page rather than to an
     * error: this is a convenience argument, and refusing to answer because the model
     * passed a bad offset would be a poor trade.
     */
    public static Pagination of(JsonObject args) {
        return new Pagination(intArg(args, "offset", 0), intArg(args, "limit", PAGE_SIZE));
    }

    private static int intArg(JsonObject args, String key, int fallback) {
        try {
            if (args == null || !args.has(key) || args.get(key).isJsonNull()) return fallback;
            return args.get(key).getAsInt();
        } catch (RuntimeException e) {
            return fallback;
        }
    }

    /** Index of the first item of this page. */
    public int offset() {
        return offset;
    }

    /** How many items this page may hold. */
    public int limit() {
        return Math.max(1, Math.min(MAX_PAGE_SIZE, limit));
    }

    /** The window of {@code list} this page covers, clamped to its bounds. */
    public <T> List<T> window(List<T> list) {
        if (list == null || list.isEmpty()) return List.of();
        int from = Math.max(0, Math.min(offset, list.size()));
        int to = Math.min(list.size(), from + limit());
        return list.subList(from, to);
    }

    /**
     * A closing line describing where this page sits, or an empty string when the
     * whole result set fit.
     *
     * <p>Written to be actionable: it says the total and the exact call for the next
     * page, because "…and 40 more" without a way to see them is the truncation this
     * exists to avoid.
     */
    public String note(int total) {
        if (total <= 0) return "";
        int from = Math.max(0, Math.min(offset, total));
        int to = Math.min(total, from + limit());
        if (from == 0 && to >= total) return "";   // everything fits; nothing to say
        if (from >= total) return "\n" + ReceiptText.t("minesystem.receipt.page.past", offset, total);

        // One line: where this page sits and the exact call for the next one. How to page, and that a
        // narrower query beats paging through everything, is said once in the tool descriptions.
        return "\n" + (to < total
                ? ReceiptText.t("minesystem.receipt.page.next", from + 1, to, total, to)
                : ReceiptText.t("minesystem.receipt.page.last", from + 1, to, total));
    }

    /**
     * A slice of one long text, for tools whose result is prose rather than a list.
     *
     * <p>A page of article text is the same problem as a page of results: truncating
     * loses the rest with no way to ask for it. The cut is moved to the nearest
     * paragraph or sentence boundary so a page does not end mid-word.
     *
     * @return the slice, never longer than the page's limit characters
     */
    public String textWindow(String text) {
        if (text == null || text.isEmpty()) return "";
        int from = Math.max(0, Math.min(offset, text.length()));
        int to = Math.min(text.length(), from + textChars());
        String slice = text.substring(from, to);
        if (to < text.length()) {
            // Back up to a natural break so the page does not end mid-sentence.
            int boundary = lastBoundary(slice);
            if (boundary > slice.length() / 2) slice = slice.substring(0, boundary);
        }
        return slice;
    }

    /** Characters per text page; larger than a list page because prose needs room. */
    private int textChars() {
        return Math.max(200, Math.min(4000, limit() * 100));
    }

    private static int lastBoundary(String slice) {
        for (String mark : new String[]{"\n", "。", ". ", "！", "？", "! ", "? "}) {
            int at = slice.lastIndexOf(mark);
            if (at > 0) return at + mark.length();
        }
        return slice.length();
    }

    /**
     * A closing line for a text page: where this slice sits, and how to get more.
     *
     * <p>{@code shown} is the length actually emitted by {@link #textWindow}, not the
     * nominal page size: the window backs up to a sentence boundary, and the next
     * offset must resume from where the text really stopped, or the characters between
     * the boundary and the nominal cut would be unreachable from every page.
     */
    public String textNote(int total, int shown) {
        if (total <= 0) return "";
        int from = Math.max(0, Math.min(offset, total));
        int to = Math.min(total, from + Math.max(0, shown));
        if (from == 0 && to >= total) return "";
        return "\n" + (to < total
                ? ReceiptText.t("minesystem.receipt.text.next", from, to, total, to)
                : ReceiptText.t("minesystem.receipt.text.last", from, to, total));
    }

    /** Adds the standard paging arguments to a tool's schema. */
    public static void addProperties(JsonObject props) {
        JsonObject offset = new JsonObject();
        offset.addProperty("type", "integer");
        offset.addProperty("description",
                "Skip this many results. Use the value the previous reply suggested to see more.");
        props.add("offset", offset);

        JsonObject limit = new JsonObject();
        limit.addProperty("type", "integer");
        limit.addProperty("description", "Results per page (default " + PAGE_SIZE + ").");
        props.add("limit", limit);
    }
}
