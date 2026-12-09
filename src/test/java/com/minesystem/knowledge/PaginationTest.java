package com.minesystem.knowledge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Paging exists so a large result cannot flood the prompt, but the failure mode it
 * guards against is subtler than size: if a page does not say the rest exists, the
 * model answers confidently from a partial view. These tests pin both halves — the
 * window is bounded, and the note makes the remainder reachable.
 */
class PaginationTest {

    private static Pagination firstPage() {
        return Pagination.of(new JsonObject());
    }

    private static Pagination at(int offset, int limit) {
        JsonObject args = new JsonObject();
        args.addProperty("offset", offset);
        args.addProperty("limit", limit);
        return Pagination.of(args);
    }

    @Test
    void windowIsBoundedAndSaysNothingWhenEverythingFits() {
        List<String> items = new ArrayList<>();
        for (int i = 0; i < 3; i++) items.add("item-" + i);

        Pagination page = firstPage();
        assertEquals(items, page.window(items));
        assertEquals("", page.note(items.size()), "a full result set needs no note");
    }

    @Test
    void noteNamesTheTotalAndTheNextOffset() {
        List<String> items = new ArrayList<>();
        for (int i = 0; i < 30; i++) items.add("item-" + i);

        Pagination page = firstPage();
        assertEquals(12, page.window(items).size());
        String note = page.note(items.size());
        assertTrue(note.contains("30 total"), note);
        assertTrue(note.contains("offset=12"), note);
    }

    @Test
    void aBadLimitCannotUndoThePoint() {
        assertTrue(at(0, 100000).window(range(1000)).size() <= Pagination.MAX_PAGE_SIZE);
        assertTrue(at(0, -5).window(range(1000)).size() >= 1, "a nonsensical limit still answers");
    }

    @Test
    void aBadOffsetFallsBackToTheFirstPageRatherThanFailing() {
        JsonObject args = new JsonObject();
        args.addProperty("offset", "not a number");
        args.addProperty("limit", "also not a number");
        Pagination page = Pagination.of(args);
        assertEquals(0, page.offset());
        assertEquals(Pagination.PAGE_SIZE, page.limit());
    }

    @Test
    void offsetPastTheEndYieldsAnEmptyPageNotAnException() {
        Pagination page = at(9999, 12);
        assertTrue(page.window(range(30)).isEmpty());
        assertTrue(page.note(30).contains("30 total"));
    }

    /**
     * The window backs up to a sentence boundary, so the note must resume from the
     * text actually shown. Reporting the nominal page size instead would leave the
     * trimmed characters in a gap no page ever covers.
     */
    @Test
    void textNoteResumesFromWhereTheTextActuallyStopped() {
        // A sentence length that does not divide the page size, so the nominal cut
        // lands mid-sentence and the backup has to move.
        StringBuilder prose = new StringBuilder();
        while (prose.length() < 2000) prose.append("一二三四五六。");
        String text = prose.toString();

        Pagination page = at(0, 6);           // 600 chars nominal
        String shown = page.textWindow(text);
        assertTrue(shown.length() < 600, "the window should have backed up to a boundary");
        assertTrue(shown.endsWith("。"), shown.substring(Math.max(0, shown.length() - 4)));
        assertTrue(page.textNote(text.length(), shown.length()).contains("offset=" + shown.length()));
    }

    @Test
    void everyTextPageIsContiguousAndCoversTheWholeText() {
        StringBuilder prose = new StringBuilder();
        while (prose.length() < 3000) prose.append("句子结束。");
        String text = prose.toString();

        StringBuilder rebuilt = new StringBuilder();
        Pagination page = at(0, 6);
        for (int guard = 0; guard < 50; guard++) {
            String shown = page.textWindow(text);
            if (shown.isEmpty()) break;
            rebuilt.append(shown);
            int from = page.offset();
            if (from + shown.length() >= text.length()) break;
            page = at(from + shown.length(), 6);
        }
        assertEquals(text, rebuilt.toString(), "walking the pages must reconstruct the text with no gap");
    }

    @Test
    void aShortTextHasNoNoteAndIsReturnedWhole() {
        Pagination page = firstPage();
        String text = "很短的一段。";
        assertEquals(text, page.textWindow(text));
        assertEquals("", page.textNote(text.length(), text.length()));
    }

    @Test
    void schemaAdvertisesThePagingArguments() {
        JsonObject props = new JsonObject();
        Pagination.addProperties(props);
        assertTrue(props.has("offset"));
        assertTrue(props.has("limit"));
        assertFalse(props.get("offset").getAsJsonObject().get("description").getAsString().isBlank());
    }

    private static List<String> range(int n) {
        List<String> out = new ArrayList<>();
        for (int i = 0; i < n; i++) out.add("item-" + i);
        return out;
    }
}
