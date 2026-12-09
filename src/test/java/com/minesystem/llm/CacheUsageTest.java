package com.minesystem.llm;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The provider's cache is invisible unless its accounting is read.
 *
 * <p>The chunk that carries it arrives with an empty {@code choices} array - the shape the stream
 * loop skipped as "not a delta" - so the numbers were being received and dropped. Measured against
 * the configured source: the same 1,776-token prompt sent twice reported 1,536 cached and 240
 * missing on the second call, and answered in half the time.
 */
class CacheUsageTest {

    /**
     * Verbatim from a real streamed reply: the last chunk carries no choices and all the numbers.
     */
    private static final String REAL_USAGE = "{\"id\":\"x\",\"object\":\"chat.completion.chunk\","
            + "\"created\":1,\"model\":\"m\",\"choices\":[],\"usage\":{\"prompt_tokens\":1776,"
            + "\"completion_tokens\":8,\"total_tokens\":1784,"
            + "\"prompt_tokens_details\":{\"cached_tokens\":1536},"
            + "\"completion_tokens_details\":{\"reasoning_tokens\":8},"
            + "\"prompt_cache_hit_tokens\":1536,\"prompt_cache_miss_tokens\":240}}";

    @Test
    void theRealAccountingIsRead() {
        LlmClient.Usage usage = ChatProtocol.parseUsage(json(REAL_USAGE).getAsJsonObject("usage"));

        assertTrue(usage.reported());
        assertTrue(usage.cacheReported());
        assertEquals(1776, usage.prompt());
        assertEquals(8, usage.completion());
        assertEquals(1536, usage.cached());
        assertEquals(240, usage.miss());
        assertEquals(0.865, usage.hitRate(), 0.001, "1536 of 1776");
    }

    @Test
    void anEndpointThatReportsNoCacheSaysSoRatherThanZero() {
        // The relay serving the other configured source answers with a usage object that has no
        // cache fields at all. Printed as a hit rate that is a working cache read as broken.
        LlmClient.Usage usage = ChatProtocol.parseUsage(
                json("{\"prompt_tokens\":2235,\"completion_tokens\":98,\"total_tokens\":2333}"));

        assertTrue(usage.reported(), "the tokens still count");
        assertFalse(usage.cacheReported(), "but the cache is unknown, not empty");
        assertEquals(-1, usage.cached());
        assertEquals(-1, usage.miss());
        assertEquals(-1, usage.hitRate(), "unknown must not be arithmetic");
    }

    @Test
    void theOpenAiSpellingIsUnderstood() {
        LlmClient.Usage usage = ChatProtocol.parseUsage(json(
                "{\"prompt_tokens\":100,\"completion_tokens\":5,"
                        + "\"prompt_tokens_details\":{\"cached_tokens\":64}}"));

        assertEquals(64, usage.cached());
        assertEquals(36, usage.miss(), "the miss is what the prompt did not cover");
        assertEquals(0.64, usage.hitRate(), 0.001);
    }

    @Test
    void theAnthropicSpellingIsUnderstood() {
        // input_tokens counts only what was not served from cache, so the prompt is the sum.
        LlmClient.Usage usage = ChatProtocol.parseUsage(json(
                "{\"input_tokens\":100,\"output_tokens\":5,\"cache_read_input_tokens\":900}"));

        assertEquals(1000, usage.prompt());
        assertEquals(5, usage.completion());
        assertEquals(900, usage.cached());
        assertEquals(100, usage.miss());
    }

    @Test
    void anthropicCountsTheCacheWriteInThePrompt() {
        // A prompt written into the cache and never read back: input_tokens excludes the write, so
        // the total is the sum. Zero hits is a measurement here, not an unknown.
        LlmClient.Usage usage = ChatProtocol.parseUsage(json(
                "{\"input_tokens\":100,\"output_tokens\":5,\"cache_creation_input_tokens\":900}"));

        assertEquals(1000, usage.prompt(), "100 input + 900 written");
        assertEquals(5, usage.completion());
        assertEquals(0, usage.cached(), "nothing came back out of the cache");
        assertEquals(1000, usage.miss(), "the write is part of what was not served from cache");
        assertEquals(0.0, usage.hitRate(), 1e-9);
    }

    @Test
    void anthropicAddsReadsAndWritesToThePrompt() {
        // The shape of a first hit after a write: both cache counters reported at once.
        LlmClient.Usage usage = ChatProtocol.parseUsage(json(
                "{\"input_tokens\":100,\"output_tokens\":5,"
                        + "\"cache_read_input_tokens\":900,\"cache_creation_input_tokens\":200}"));

        assertEquals(1200, usage.prompt(), "100 uncached + 900 read + 200 written");
        assertEquals(900, usage.cached());
        assertEquals(300, usage.miss(), "the uncached ask plus the write");
        assertEquals(0.75, usage.hitRate(), 1e-9);
    }

    @Test
    void anOpenAiPromptIsNotSummedWithTheAnthropicCounters() {
        // prompt_tokens is the whole prompt, so a relay that also emits Anthropic's counter names
        // must not have them added a second time.
        LlmClient.Usage usage = ChatProtocol.parseUsage(json(
                "{\"prompt_tokens\":1200,\"completion_tokens\":5,"
                        + "\"cache_read_input_tokens\":900,\"cache_creation_input_tokens\":200}"));

        assertEquals(1200, usage.prompt(), "not 1200 + 900 + 200");
        assertEquals(900, usage.cached());
        assertEquals(300, usage.miss());
        assertEquals(0.75, usage.hitRate(), 1e-9);
    }

    @Test
    void negativeAnthropicCountersAreReadAsZero() {
        // Relays send -1 for "not applicable"; a negative count would print as a negative miss.
        LlmClient.Usage usage = ChatProtocol.parseUsage(json(
                "{\"input_tokens\":50,\"output_tokens\":5,"
                        + "\"cache_read_input_tokens\":-5,\"cache_creation_input_tokens\":-7}"));

        assertEquals(50, usage.prompt());
        assertEquals(0, usage.cached());
        assertEquals(50, usage.miss());
        assertEquals(0.0, usage.hitRate(), 1e-9);
    }

    @Test
    void aStreamedReplyKeepsTheAccountingItReceives() throws Exception {
        String stream = "data: {\"choices\":[{\"delta\":{\"content\":\"1\"}}]}\n\n"
                + "data: " + REAL_USAGE + "\n\n"
                + "data: [DONE]\n\n";

        AtomicInteger chunks = new AtomicInteger();
        LlmClient.ChatResult result = new OpenAiChatProtocol().parseStream(
                streamOf(stream), delta -> chunks.incrementAndGet());

        assertEquals("1", result.content());
        assertEquals(1, chunks.get(), "the empty-choices chunk must not be mistaken for text");
        assertEquals(1536, result.usage().cached(), "the numbers survive the round trip");
        assertEquals(1776, result.usage().prompt());
    }

    @Test
    void anthropicSplitsItsAccountingAcrossTwoEvents() throws Exception {
        String stream = "event: message_start\n"
                + "data: {\"type\":\"message_start\",\"message\":{\"usage\":"
                + "{\"input_tokens\":120,\"cache_read_input_tokens\":1000,\"output_tokens\":1}}}\n\n"
                + "event: message_delta\n"
                + "data: {\"type\":\"message_delta\",\"delta\":{\"stop_reason\":\"end_turn\"},"
                + "\"usage\":{\"output_tokens\":42}}\n\n";

        LlmClient.ChatResult result = new AnthropicMessagesProtocol().parseStream(streamOf(stream), null);

        assertEquals(1120, result.usage().prompt(),
                "input tokens plus what the cache served; saw " + result.usage());
        assertEquals(42, result.usage().completion(), "the answer arrives with the delta");
        assertEquals(1000, result.usage().cached());
    }

    @Test
    void anthropicStreamKeepsTheCacheWrite() throws Exception {
        // The counters ride on message_start and only output_tokens is merged in later, so the
        // write has to survive that merge for the prompt to add up.
        String stream = "event: message_start\n"
                + "data: {\"type\":\"message_start\",\"message\":{\"usage\":"
                + "{\"input_tokens\":120,\"cache_read_input_tokens\":1000,"
                + "\"cache_creation_input_tokens\":200,\"output_tokens\":1}}}\n\n"
                + "event: message_delta\n"
                + "data: {\"type\":\"message_delta\",\"delta\":{\"stop_reason\":\"end_turn\"},"
                + "\"usage\":{\"output_tokens\":42}}\n\n";

        LlmClient.ChatResult result = new AnthropicMessagesProtocol().parseStream(streamOf(stream), null);

        assertEquals(1320, result.usage().prompt(),
                "120 input + 1000 read + 200 written; saw " + result.usage());
        assertEquals(1000, result.usage().cached());
        assertEquals(320, result.usage().miss());
        assertEquals(0.7576, result.usage().hitRate(), 0.0001);
    }

    private static JsonObject json(String raw) {
        return JsonParser.parseString(raw).getAsJsonObject();
    }

    private static InputStream streamOf(String sse) {
        return new ByteArrayInputStream(sse.getBytes(StandardCharsets.UTF_8));
    }
}
