package com.minesystem.voice;

import org.junit.jupiter.api.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class ReplySpeechHudOwnershipTest {
    @Test
    void sentenceCompletionCallbackWaitsForActualPlaybackEnd() throws Exception {
        ReplySpeechTest.FakePlayer player = new ReplySpeechTest.FakePlayer();
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch completed = new CountDownLatch(1);
        AtomicBoolean modelCompleted = new AtomicBoolean();
        ReplySpeech speech = new ReplySpeech(text -> TtsClient.Result.success(new byte[]{1}), player,
                new ReplySpeech.SentenceListener() { });
        try {
            var gate = speech.gate(new ReplySpeechTest.Recording(), new ReplySpeech.SentenceListener() {
                @Override public void onSentence(String text) { started.countDown(); }
                @Override public void onSentenceEnd(String text) { completed.countDown(); }
            });
            gate.onComplete("这一句足够长的内容。");
            modelCompleted.set(true);
            assertTrue(started.await(2, TimeUnit.SECONDS), "the sentence should reach playback");
            assertTrue(modelCompleted.get(), "model completion is independent of speech completion");
            assertEquals(1L, completed.getCount(), "audio is still playing, so subtitle ownership remains");
            player.playing = false;
            assertTrue(completed.await(2, TimeUnit.SECONDS), "the real playback end should release the sentence");
        } finally {
            player.playing = false;
            speech.shutdown();
        }
    }

    @Test
    void heldPlaybackWaitsAndReplaysTheInterruptedSentence() throws Exception {
        ReplySpeechTest.FakePlayer player = new ReplySpeechTest.FakePlayer();
        CountDownLatch firstStarted = new CountDownLatch(1);
        CountDownLatch replayStarted = new CountDownLatch(1);
        CountDownLatch completed = new CountDownLatch(1);
        AtomicInteger starts = new AtomicInteger();
        ReplySpeech speech = new ReplySpeech(text -> TtsClient.Result.success(new byte[]{1}), player,
                new ReplySpeech.SentenceListener() { });
        try {
            var gate = speech.gate(new ReplySpeechTest.Recording(), new ReplySpeech.SentenceListener() {
                @Override public void onSentence(String text) {
                    player.playing = true;
                    if (starts.incrementAndGet() == 1) firstStarted.countDown();
                    else replayStarted.countDown();
                }
                @Override public void onSentenceEnd(String text) { completed.countDown(); }
            });
            gate.onComplete("这一句足够长的内容。");
            assertTrue(firstStarted.await(2, TimeUnit.SECONDS), "the first sentence should start playing");
            assertEquals(1, starts.get());
            speech.setHeld(true);
            assertTrue(player.stops > 0, "holding stops the active clip");
            assertEquals(1L, completed.getCount(), "holding is not an audio-completion callback");
            assertEquals(1, player.played.size(), "the held sentence must wait before replay");
            speech.setHeld(false);
            assertTrue(replayStarted.await(2, TimeUnit.SECONDS), "release replays the interrupted sentence");
            assertEquals(2, player.played.size());
            assertEquals(1L, completed.getCount(), "replayed audio is still sounding");
            player.playing = false;
            assertTrue(completed.await(2, TimeUnit.SECONDS), "completion follows the replay's actual end");
        } finally {
            player.playing = false;
            speech.shutdown();
        }
    }
    @Test
    void manualNextSkipsTheCurrentClipWithoutFakingItsCompletion() throws Exception {
        ReplySpeechTest.FakePlayer player = new ReplySpeechTest.FakePlayer();
        CountDownLatch firstStarted = new CountDownLatch(1);
        CountDownLatch secondStarted = new CountDownLatch(1);
        CountDownLatch speechEnded = new CountDownLatch(1);
        var started = new java.util.concurrent.CopyOnWriteArrayList<String>();
        var completed = new java.util.concurrent.CopyOnWriteArrayList<String>();
        ReplySpeech speech = new ReplySpeech(text -> TtsClient.Result.success(new byte[]{1}), player,
                new ReplySpeech.SentenceListener() { });
        try {
            var gate = speech.gate(new ReplySpeechTest.Recording(), new ReplySpeech.SentenceListener() {
                @Override public void onSentence(String text) {
                    player.playing = true;
                    started.add(text);
                    if (started.size() == 1) firstStarted.countDown();
                    else secondStarted.countDown();
                }
                @Override public void onSentenceEnd(String text) { completed.add(text); }
                @Override public void onSpeechEnd(boolean spokeAudio) { speechEnded.countDown(); }
            });
            gate.onComplete("第一句确实足够长。第二句也确实足够长。");
            assertTrue(firstStarted.await(2, TimeUnit.SECONDS), "the first clip should start");
            assertTrue(speech.skipCurrentSentence(), "manual next should stop the active clip");
            assertTrue(secondStarted.await(2, TimeUnit.SECONDS), "the following clip should start");
            assertTrue(completed.isEmpty(), "skipping is not an actual playback-completion callback");
            player.playing = false;
            assertTrue(speechEnded.await(2, TimeUnit.SECONDS), "the reply should finish after its last clip");
            assertEquals(java.util.List.of(started.get(1)), completed,
                    "only the unskipped clip reports real completion");
        } finally {
            player.playing = false;
            speech.shutdown();
        }
    }
}
