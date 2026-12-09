package com.minesystem.llm;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import java.util.List;

/**
 * Reading the arguments a model sent, including the malformed ways it does that.
 *
 * <p>Every case here comes from something a model actually produced or from a real failure. The one
 * that prompted the class is first: a model glued two argument objects together meaning two lookups,
 * Gson refused it, the tool quoted the whole string back as an error, that error entered the model's
 * context, and the next request died with HTTP 500 - so the player saw neither the lookup nor an
 * explanation.
 */
class ToolArgumentsTest {

    /** Verbatim from the log, which is where this shape was found. */
    private static final String TWO_LOOKUPS =
            "{\"mod\":\"ars_nouveau\",\"search\":\"lectern\"}{\"mod\":\"ars_nouveau\",\"search\":\"storage\"}";

    @Test
    void twoObjectsInARowAreTwoArguments() {
        // The failure itself. Not an error: the model meant two calls, and running both is what it
        // asked for.
        List<JsonObject> sets = ToolArguments.all(TWO_LOOKUPS);
        assertEquals(2, sets.size(), "a glued pair is two argument sets");

        assertEquals("ars_nouveau", sets.get(0).get("mod").getAsString());
        assertEquals("lectern", sets.get(0).get("search").getAsString());
        assertEquals("ars_nouveau", sets.get(1).get("mod").getAsString());
        assertEquals("storage", sets.get(1).get("search").getAsString(),
                "and the second object's values are not merged into the first");
    }

    @Test
    void theRawStringIsNeverWhatWasReported() {
        // The escalation this exists to prevent: an error message carrying malformed JSON back into
        // the model's context. What is offered instead is a shape a reader can act on.
        String described = ToolArguments.describe(TWO_LOOKUPS);
        // Short, and carrying no double quotes. The model still recognises what it sent from the shape
        // and the length; what it does not get is a payload to choke on, which is how a parse error
        // became a failed request.
        assertTrue(described.length() < 80, "the description stays short: " + described.length());
        assertFalse(described.contains("\""), "and carries no JSON quoting: " + described);
        assertTrue(described.contains(String.valueOf(TWO_LOOKUPS.length())),
                "it does say how much arrived: " + described);
        // The opening, not a particular word from it: how much is shown is up to the limit, and pinning
        // a word that happens to fall inside it would make this test fail the next time the limit moved
        // for an unrelated reason.
        assertTrue(described.contains("收到"), described);
        assertTrue(described.contains("ars_nouveau"),
                "and shows the beginning, which is the useful part: " + described);
        assertFalse(described.contains("storage"),
                "while stopping well short of the whole thing: " + described);
    }

    // ---- the ordinary shapes ------------------------------------------------

    @Test
    void aSingleObjectIsItself() {
        List<JsonObject> sets = ToolArguments.all("{\"a\":1}");
        assertEquals(1, sets.size());
        assertEquals(1, sets.get(0).get("a").getAsInt());
        assertNotNull(ToolArguments.first("{\"a\":1}"));
    }

    @Test
    void anEmptyArgumentIsOneEmptyObject() {
        // A tool with no parameters is called with nothing to say. That is not an error, and treating
        // it as one would break every no-argument tool.
        for (String empty : new String[]{null, "", "   ", "{}"}) {
            List<JsonObject> sets = ToolArguments.all(empty);
            assertEquals(1, sets.size(), "(" + empty + ") is one empty set");
            assertTrue(sets.get(0).entrySet().isEmpty(), "(" + empty + ") has no fields");
        }
    }

    @Test
    void whitespaceAndCommasBetweenObjectsAreIgnored() {
        // Some models separate the pieces; the separator is not part of either.
        List<JsonObject> spaced = ToolArguments.all("{\"a\":1} {\"b\":2}");
        assertEquals(2, spaced.size());
        assertEquals(1, spaced.get(0).get("a").getAsInt());
        assertEquals(2, spaced.get(1).get("b").getAsInt());
    }

    @Test
    void aBraceInsideAStringDoesNotEndTheObject() {
        // A search term may contain braces, and counting braces without watching strings would end the
        // object in the middle of its own value - silently truncating the arguments.
        List<JsonObject> sets = ToolArguments.all("{\"search\":\"a}b{c\"}{\"search\":\"second\"}");
        assertEquals(2, sets.size(), "the brace in the value did not split the object");
        assertEquals("a}b{c", sets.get(0).get("search").getAsString());
        assertEquals("second", sets.get(1).get("search").getAsString());
    }

    @Test
    void anEscapedQuoteDoesNotEndTheString() {
        List<JsonObject> sets = ToolArguments.all("{\"text\":\"say \\\"hi\\\"\"}{\"b\":2}");
        assertEquals(2, sets.size());
        assertEquals("say \"hi\"", sets.get(0).get("text").getAsString());
        assertEquals(2, sets.get(1).get("b").getAsInt());
    }

    @Test
    void threeObjectsAreThree() {
        List<JsonObject> sets = ToolArguments.all("{\"n\":1}{\"n\":2}{\"n\":3}");
        assertEquals(3, sets.size());
        assertEquals(1, sets.get(0).get("n").getAsInt());
        assertEquals(3, sets.get(2).get("n").getAsInt());
    }

    // ---- what must still be refused ----------------------------------------

    @Test
    void textThatIsNotJsonIsRefused() {
        // Refusing is still right for something with no object at all: there is nothing to run, and
        // inventing an empty call would send the tool a request nobody made.
        for (String notJson : new String[]{"not json at all", "[1,2,3]", "\"just a string\"", "42"}) {
            assertTrue(ToolArguments.all(notJson).isEmpty(), "(" + notJson + ") is not arguments");
            assertNull(ToolArguments.first(notJson));
        }
    }

    @Test
    void anUnterminatedObjectIsRefused() {
        // A truncated call is a truncated call: running it on a guess would use arguments the model
        // never finished writing.
        assertTrue(ToolArguments.all("{\"a\":1").isEmpty());
        assertTrue(ToolArguments.all("{\"a\":").isEmpty());
    }

    @Test
    void aRunawayLoopIsBounded() {
        // A model repeating an object is not going to stop by itself, and every repeat would be another
        // tool call against the world. Bounded, and the first of them is still run.
        StringBuilder many = new StringBuilder();
        for (int i = 0; i < 40; i++) many.append("{\"n\":").append(i).append('}');

        List<JsonObject> sets = ToolArguments.all(many.toString());
        assertTrue(sets.size() <= 8, "a runaway run is capped: " + sets.size());
        assertTrue(sets.size() > 1, "but the repeats it did send are honoured: " + sets.size());
        assertEquals(0, sets.get(0).get("n").getAsInt());
    }
}
