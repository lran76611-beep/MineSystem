package com.minesystem.voice;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A line she says is read out as soon as it is said, and is not read again at the turn's end. */
class ReplySpeechLinesTest {

    private static boolean await(java.util.function.BooleanSupplier condition) throws InterruptedException {
        for (int i = 0; i < 250 && !condition.getAsBoolean(); i++) Thread.sleep(20);
        return condition.getAsBoolean();
    }

    @Test void aFinishedLineIsSpokenBeforeTheTurnEndsAndOnlyOnce() throws Exception {
        ReplySpeechTest.FakePlayer player = new ReplySpeechTest.FakePlayer();
        player.playing = false;   // every clip ends at once
        List<String> synthesized = new CopyOnWriteArrayList<>();
        ReplySpeech speech = new ReplySpeech(text -> {
            synthesized.add(text.strip());
            return TtsClient.Result.success(new byte[]{1});
        }, player, null);
        try {
            ReplySpeechTest.Recording out = new ReplySpeechTest.Recording();
            var gate = speech.gate(out);
            gate.onChunk("[e:idle] 等等，我翻翻。");
            gate.onLineEnd("[e:idle] 等等，我翻翻。");
            assertTrue(await(() -> synthesized.contains("等等，我翻翻。")), "read out while she is still working");
            gate.onChunk("\n找到了，在下界。");
            gate.onComplete("[e:idle] 等等，我翻翻。\n找到了，在下界。");
            assertTrue(await(() -> synthesized.contains("找到了，在下界。")));
            Thread.sleep(200);
            assertEquals(List.of("等等，我翻翻。", "找到了，在下界。"), synthesized, "the first line is not read twice");
            assertEquals("[e:idle] 等等，我翻翻。\n找到了，在下界。", out.completed);
        } finally {
            speech.shutdown();
        }
    }

    @Test void skippingLinesKeepsWhatFollows() {
        assertEquals("二\n三", ReplySpeech.afterLines("[e:idle] 一\n二\n三", 1));
        assertEquals("", ReplySpeech.afterLines("一", 1));
        assertEquals("一", ReplySpeech.afterLines("一", 0));
    }
}
