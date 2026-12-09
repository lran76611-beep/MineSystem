package com.minesystem.client.webchat;

import org.junit.jupiter.api.Test;
import java.nio.charset.StandardCharsets;
import static org.junit.jupiter.api.Assertions.*;

class WebChatOpusParityTest {
    private String resource(String name) throws Exception {
        try (var stream = getClass().getResourceAsStream("/assets/minesystem/webchat/" + name)) {
            assertNotNull(stream);
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
    @Test void preservesReferenceProportionsInsteadOfAnotherCompactRedesign() throws Exception {
        String css = resource("chat.css");
        for (String contract : new String[]{"max-width:min(46rem,100%)", "max-width:min(34rem,100%)",
                "padding:1rem 1.4rem 1.05rem", "line-height:1.85", "letter-spacing:.02em",
                "border-radius:.35rem 1.2rem 1.2rem 1.2rem", "padding:.9rem 1rem .8rem 1.2rem",
                "max-height:12rem;overflow-y:auto", "animation:rise .3s ease-out", "prefers-reduced-motion:reduce"}) {
            assertTrue(css.contains(contract), contract);
        }
        assertFalse(css.contains("scroll-behavior:smooth"), "history compensation must remain immediate");
        assertTrue(css.contains(".tool-label.tool-failure-label { color:var(--red); }"), "failure ink must win over ordinary tool labels");
    }
    @Test void ringUsesRealNumericUsageAndKeepsTooltipKeyboardContract() throws Exception {
        String html = resource("index.html"), js = resource("chat.js");
        assertTrue(html.contains("pathLength=\"100\""));
        assertTrue(html.contains("aria-describedby=\"context-tooltip\""));
        assertTrue(js.contains("context.style.setProperty('--usage-pct', usagePct)"));
        assertFalse(html.contains("DEMO"));
        assertFalse(html.contains("<canvas"));
    }
    @Test void scrollAnimationHasExplicitReaderAndLifecycleEscapePaths() throws Exception {
        String js = resource("chat.js");
        assertTrue(js.contains("'anchor', true"));
        assertTrue(js.contains("'follow', initial"));
        assertTrue(js.contains("log.addEventListener('pointerdown', handToReader"));
        assertTrue(js.contains("visibilitychange"));
        assertTrue(js.contains("reducedMotion.addEventListener('change'"));
        assertTrue(js.contains("Math.abs(delta) < 40"));
        assertTrue(js.contains("previousKeys.has(row.dataset.nodeKey)"));
    }
}
