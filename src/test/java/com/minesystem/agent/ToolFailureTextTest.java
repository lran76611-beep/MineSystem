package com.minesystem.agent;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

/**
 * A failed tool call must say why.
 *
 * <p>The transcript shows each tool call as an expandable row whose body is the tool's
 * return value, so a blank or opaque failure leaves the player looking at a call with
 * nothing under it — unable to tell a failure from a tool that simply had nothing to say.
 * The same string is what the model reads, and it cannot recover either.
 */
class ToolFailureTextTest {

    /** A trivial tool that returns {@code reply}, registered under {@code name}. */
    private static ToolRegistry registryWith(String name, String reply) {
        ToolRegistry registry = new ToolRegistry();
        registry.register(new Tool() {
            @Override public String name() { return name; }
            @Override public String description() { return ""; }
            @Override public JsonObject parametersSchema() { return new JsonObject(); }
            @Override public String execute(JsonObject args) { return reply; }
        });
        return registry;
    }

    /** Registers under a chosen name, since Tool.name() is what the registry keys on. */
    private record Named(String name, Tool delegate) implements Tool {
        @Override public String name() { return name; }
        @Override public String description() { return delegate.description(); }
        @Override public JsonObject parametersSchema() { return delegate.parametersSchema(); }
        @Override public String execute(JsonObject args) { return delegate.execute(args); }
    }

    private static Tool throwing() {
        return new Tool() {
            @Override public String name() { return "boom"; }
            @Override public String description() { return ""; }
            @Override public JsonObject parametersSchema() { return new JsonObject(); }
            @Override public String execute(JsonObject args) { throw new IllegalStateException("boom"); }
        };
    }

    private static Tool throwingWithoutMessage() {
        return new Tool() {
            @Override public String name() { return "boom"; }
            @Override public String description() { return ""; }
            @Override public JsonObject parametersSchema() { return new JsonObject(); }
            @Override public String execute(JsonObject args) { throw new ArithmeticException(); }
        };
    }

    @Test
    void anUnknownToolNamesWhatIsRegistered() {
        ToolRegistry registry = registryWith("known_tool", "ok");
        String result = registry.execute("missing_tool", "{}");

        assertTrue(result.startsWith("Error"), result);
        assertTrue(result.contains("missing_tool"), "must name what was asked for: " + result);
        assertTrue(result.contains("known_tool"), "must list what exists instead: " + result);
    }

    @Test
    void malformedArgumentsSayWhatArrived() {
        ToolRegistry registry = registryWith("t", "ok");
        String result = registry.execute("t", "not json at all");

        assertTrue(result.startsWith("Error"), result);
        assertTrue(result.contains("not json at all"), "must quote the offending input: " + result);
    }

    @Test
    void aThrownExceptionIsReportedWithItsTypeAndMessage() {
        String result = new ToolRegistry() {{
            register(new Named("boom", ToolFailureTextTest.throwing()));
        }}.execute("boom", "{}");

        assertTrue(result.contains("IllegalStateException"), result);
        assertTrue(result.contains("boom"), "the exception message must survive: " + result);
    }

    @Test
    void anExceptionWithoutAMessageStillReportsItsType() {
        // getMessage() can be null; the report must not degrade to "Error: 'x' failed (null)".
        String result = new ToolRegistry() {{
            register(new Named("boom", ToolFailureTextTest.throwingWithoutMessage()));
        }}.execute("boom", "{}");

        assertTrue(result.contains("ArithmeticException"), result);
        assertFalse(result.contains("null"), "a null message must not be printed: " + result);
    }

    @Test
    void aFailureIsNeverEmpty() {
        // The property that matters for the UI: whatever goes wrong, there is text.
        ToolRegistry registry = new ToolRegistry();
        registry.register(new Named("boom", throwing()));
        for (String args : new String[]{"{}", "not json", "[]", "null", ""}) {
            String result = registry.execute("boom", args);
            assertFalse(result == null || result.isBlank(),
                    "empty failure text for args '" + args + "'");
        }
        assertFalse(registry.execute("nope", "{}").isBlank());
    }
}
