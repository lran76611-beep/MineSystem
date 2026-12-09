package com.minesystem.voice;

import org.junit.jupiter.api.Test;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import static org.junit.jupiter.api.Assertions.*;

class ReplySpeechLifecycleTest {
    @Test void replyCallbacksStayWithTheirOwnListener() throws Exception {
        var shared = new ReplySpeechTest.Listener();
        var scoped = new ReplySpeechTest.Listener();
        CountDownLatch ended = new CountDownLatch(1);
        java.util.concurrent.atomic.AtomicReference<String> text = new java.util.concurrent.atomic.AtomicReference<>();
        var player = new ReplySpeechTest.FakePlayer();
        player.playing = false;
        ReplySpeech speech = new ReplySpeech(value -> TtsClient.Result.success(new byte[]{1}),
                player, shared);
        var gate = speech.gate(new ReplySpeechTest.Recording(), new ReplySpeech.SentenceListener() {
            @Override public void onTextEnd(String value) { text.set(value); }
            @Override public void onSentence(String value) { scoped.onSentence(value); }
            @Override public void onSpeechEnd(boolean heard) { scoped.onSpeechEnd(heard); ended.countDown(); }
        });
        gate.onComplete("这一条回复。");
        assertEquals("这一条回复。", text.get());
        assertTrue(ended.await(2, TimeUnit.SECONDS));
        assertNull(shared.endedWithAudio);
        assertNotNull(scoped.endedWithAudio);
        speech.shutdown();
    }

    @Test void firstReplyEndingDoesNotReleaseSecondReply() throws Exception {
        CountDownLatch ended = new CountDownLatch(1);
        var player = new ReplySpeechTest.FakePlayer();
        player.playing = false;
        ReplySpeech speech = new ReplySpeech(text -> TtsClient.Result.success(new byte[]{1}), player,
                new ReplySpeech.SentenceListener() {
                    @Override public void onSpeechEnd(boolean heard) { ended.countDown(); }
                });
        var first = speech.gate(new ReplySpeechTest.Recording());
        var second = speech.gate(new ReplySpeechTest.Recording());
        first.onComplete("第一句。");
        assertTrue(ended.await(2, TimeUnit.SECONDS));
        assertTrue(speech.isHolding());
        second.onCancelled("");
        assertFalse(speech.isHolding());
        speech.shutdown();
    }

    @Test void playbackFailureEndsSpeechAndKeepsCompletedText() throws Exception {
        CountDownLatch ended = new CountDownLatch(1);
        var player = new ReplySpeechTest.FakePlayer() {
            @Override public void play(byte[] audio) { throw new IllegalStateException("no device"); }
        };
        var listener = new ReplySpeechTest.Listener() {
            @Override public void onSpeechEnd(boolean heard) {
                super.onSpeechEnd(heard);
                ended.countDown();
            }
        };
        ReplySpeech speech = new ReplySpeech(text -> TtsClient.Result.success(new byte[]{1}), player, listener);
        var out = new ReplySpeechTest.Recording();
        var gate = speech.gate(out);
        gate.onComplete("这段文字会完整保留。下一句话也会保留。");
        assertNotNull(out.completed);
        assertTrue(ended.await(2, TimeUnit.SECONDS));
        assertEquals(1, listener.failures);
        assertFalse(listener.endedWithAudio);
        assertFalse(speech.isHolding());
        speech.shutdown();
    }
    @Test void bindingChangeCancelsOldSpeechButPreservesTextAndNewReplies() throws Exception {
        CountDownLatch played = new CountDownLatch(1);
        var listener = new ReplySpeechTest.Listener();
        ReplySpeech speech = new ReplySpeech(text -> TtsClient.Result.success(new byte[]{1}),
                new ReplySpeechTest.FakePlayer(), listener);
        try {
            var oldText = new ReplySpeechTest.Recording();
            var old = speech.gate(oldText);
            old.onChunk("旧会话");
            speech.cancelReplies();
            assertFalse(speech.isHolding());
            old.onComplete("旧会话仍保存完整文字。");
            assertEquals("旧会话仍保存完整文字。", oldText.completed);
            assertFalse(speech.isHolding());
            var next = speech.gate(new ReplySpeechTest.Recording(), new ReplySpeech.SentenceListener() {
                @Override public void onSpeechEnd(boolean heard) { if (heard) played.countDown(); }
            });
            next.onComplete("新会话可以朗读。");
            assertTrue(played.await(2, TimeUnit.SECONDS));
        } finally {
            speech.shutdown();
        }
    }
}
