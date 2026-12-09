package com.minesystem.client.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * A failed request has to reach the player as one sentence.
 *
 * <p>Written from a real failure on screen: an HTTP 500 from the model provider was shown verbatim,
 * so the chat carried a full provider error body -
 * {@code {"error":{"message":"upstream error: do request failed","type":"new_api_error",
 * "param":"","code":"do_request_failed"}}; request id ...}. The status and the provider's message
 * are what a player can use; the rest is JSON they cannot act on.
 *
 * <p>The fixtures are the real strings, copied from that session's log.
 */
class ErrorSummaryTest {

    /** Verbatim from the log of the session that prompted this. */
    private static final String PROVIDER_500 =
            "HTTP 500 from LLM (http://m5.ctymc.cn:23345/v1/chat/completions): "
                    + "{\"error\":{\"message\":\"upstream error: do request failed "
                    + "(request id: 202609171542198736504868268d9d6k35OAijo)\","
                    + "\"type\":\"new_api_error\",\"param\":\"\",\"code\":\"do_request_failed\"}}";

    @Test
    void aProviderErrorBodyIsNotShownToThePlayer() {
        String summary = AisysChatUi.summariseError(PROVIDER_500);

        assertFalse(summary.contains("{"),
                "no JSON may reach the chat bubble: " + summary);
        assertFalse(summary.contains("new_api_error"), summary);
        assertFalse(summary.contains("do_request_failed"), summary);
        // The status stays: it is the one part that says whose fault it is and whether retrying helps.
        assertTrue(summary.contains("500"), summary);
    }

    @Test
    void aRequestIdIsNotPartOfTheSentence() {
        // This provider puts a request id inside its own message, and it was long enough to fill the
        // summary on its own: the first version read
        // "HTTP 500：模型服务暂时不可用（upstream error: do request failed (request id: 2026…"
        // with the useful words pushed out. The id stays in the log, where a support ticket reads it.
        String summary = AisysChatUi.summariseError(PROVIDER_500);

        assertFalse(summary.contains("request id"), summary);
        assertFalse(summary.contains("202609171542198736504868268d9d6"), summary);
        // What the provider actually said, however, must survive.
        assertTrue(summary.contains("do request failed"), summary);
        // And no dangling bracket or stray whitespace from the removal.
        assertFalse(summary.contains("(") && !summary.contains("）"), "unbalanced brackets: " + summary);
    }

    @Test
    void theStatusIsExplainedRatherThanRestated() {
        // "HTTP 500" alone tells a player nothing they can do anything with.
        assertTrue(AisysChatUi.summariseError(PROVIDER_500).contains("模型服务暂时不可用"),
                AisysChatUi.summariseError(PROVIDER_500));
        // A rejected key is the failure the player has to fix themselves, so it must say so.
        assertTrue(AisysChatUi.summariseError(
                        "HTTP 401 from LLM (http://x/v1): {\"error\":{\"message\":\"invalid key\"}}")
                .contains("密钥"), "a 401 must point at the key");
        assertTrue(AisysChatUi.summariseError(
                        "HTTP 429 from LLM (http://x/v1): {\"error\":{\"message\":\"rate\"}}")
                .contains("频繁"), "a 429 must point at rate or quota");
    }

    @Test
    void aConnectionFailureIsNamedRatherThanQuoted() {
        // These never had a body to show, so the detail was the Java exception's own wording.
        String timeout = AisysChatUi.summariseError(
                "java.net.SocketTimeoutException: Connect timed out");
        assertTrue(timeout.contains("超时"), timeout);
        assertFalse(timeout.contains("java.net"), "no Java internals: " + timeout);

        String refused = AisysChatUi.summariseError(
                "java.net.ConnectException: Connection refused: no further information");
        assertTrue(refused.contains("连不上"), refused);

        String dns = AisysChatUi.summariseError(
                "java.net.UnknownHostException: m5.example.invalid");
        assertTrue(dns.contains("域名"), dns);
    }

    @Test
    void anUnrecognisedFailureIsShortenedButStillSaysSomething() {
        // Nothing matches, so the detail is all there is - but it still may not be a wall of text.
        String long_ = "x".repeat(1000);
        String summary = AisysChatUi.summariseError(long_);
        assertTrue(summary.length() <= 161, "shortened, got " + summary.length());
        assertTrue(summary.endsWith("…"), summary);

        assertEquals("未知错误", AisysChatUi.summariseError(null));
        assertEquals("未知错误", AisysChatUi.summariseError("   "));
    }

    @Test
    void theProviderMessageIsKeptWhenItFits() {
        // The provider's own words can be the useful part ("invalid model"), so they ride along -
        // shortened, and only when the body actually has them.
        String withMessage = AisysChatUi.summariseError(
                "HTTP 400 from LLM (http://x/v1): {\"error\":{\"message\":\"invalid model name\"}}");
        assertTrue(withMessage.contains("invalid model name"), withMessage);

        // And its absence is not an error: a bare body still produces a sentence.
        String bare = AisysChatUi.summariseError("HTTP 503 from LLM (http://x/v1): ");
        assertTrue(bare.contains("503"), bare);
        assertFalse(bare.contains("（）"), "no empty parentheses: " + bare);
    }

    @Test
    void aStreamThatDiesMidwayIsNamed() {
        // No status and no response body to read: when the connection drops under the reader, the
        // provider never gets to explain, so the reader's own words are all there is. They reached
        // the player as Java internals before this.
        String closed = AisysChatUi.summariseError("java.io.IOException: closed");
        assertTrue(closed.contains("断了"), closed);
        assertFalse(closed.contains("java.io"), "no Java internals: " + closed);

        String reset = AisysChatUi.summariseError("java.net.SocketException: Connection reset");
        assertTrue(reset.contains("断了"), reset);

        // A timeout is a different thing and keeps its own sentence: one says retry now, the other
        // says the service is not answering at all.
        String timeout = AisysChatUi.summariseError(
                "java.net.http.HttpTimeoutException: request timed out");
        assertTrue(timeout.contains("超时"), timeout);
    }

    @Test
    void aFailedTurnAlwaysLeavesSomethingToRead() {
        // The bug this exists for: the bubble on the failure path is the "thinking" placeholder,
        // and the page marked it as an error without replacing its text - so the failure was on
        // screen as a red 思考中 while the reason it had just computed was dropped. The rule is
        // only that the bubble never ends up blank, and that an error already formatted is not
        // wrapped a second time.
        assertEquals("[错误] 模型服务响应超时", AisysChatUi.failureText("[错误] 模型服务响应超时"));
        assertFalse(AisysChatUi.failureText(null).isBlank());
        assertFalse(AisysChatUi.failureText("   ").isBlank());
        assertEquals(AisysChatUi.failureText(null), AisysChatUi.failureText("   "));
    }

    @Test
    void aConnectTimeoutNamesTheNetworkRatherThanTheService() {
        // Verbatim from the session this was found in. Every outbound connection the machine made
        // failed in the same two-minute window - Forge's version check fourteen times, Citadel and
        // Quark fetching their funding data, Supplementaries reaching GitHub, Cyclops Core - all of
        // them with this, while the model's own endpoint answered normally before and after. The
        // mod's request went out in the middle of that window and never came back.
        String machineWide = AisysChatUi.summariseError(
                "java.net.ConnectException: Connection timed out: connect");
        assertTrue(machineWide.contains("连不上"), machineWide);

        // What our own client throws for the same condition: a connect timeout, which is one word
        // away from a slow answer - and that word is the whole diagnosis, because it says whose end
        // of the connection is broken.
        String ours = AisysChatUi.summariseError(
                "java.net.http.HttpConnectTimeoutException: HTTP connect timed out");
        assertTrue(ours.contains("连不上"),
                "a connect timeout is the network, not the service: " + ours);

        // And an answer that is merely slow keeps its own sentence, so the two cannot be confused.
        String slow = AisysChatUi.summariseError(
                "java.net.http.HttpTimeoutException: request timed out");
        assertTrue(slow.contains("响应超时"), slow);
        assertFalse(slow.contains("连不上"), slow);
    }
}