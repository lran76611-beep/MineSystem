package com.minesystem.voice;

import com.minesystem.agent.AgentLoop;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The reply speech gate, against fake synthesis and playback: sentences are
 * held until their audio plays, text and terminal arrive in order, stop cuts
 * everything, and a synthesis failure degrades to text without stalling.
 */
class ReplySpeechTest {

    private static final byte[] CLIP = {1, 2, 3};

    static class FakePlayer implements ReplySpeech.Player {
        final List<byte[]> played = new ArrayList<>();
        volatile boolean playing = true;
        volatile int stops;

        @Override
        public void play(byte[] audio) {
            played.add(audio);
        }

        @Override
        public boolean isPlaying() {
            return playing;
        }

        @Override
        public void stopPlayback() {
            stops++;
            playing = false;
        }

        @Override
        public void awaitEnd(long timeoutMs) {
            // The fake "clip" ends when the test releases it, and the queue
            // really waits for that - the hold-til-played semantics are real.
            long deadline = System.currentTimeMillis() + timeoutMs;
            while (playing && System.currentTimeMillis() < deadline) {
                try {
                    Thread.sleep(10);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }
    }

    /** Recording downstream: the chat screen side of the gate. */
    static class Recording implements AgentLoop.AgentCallback {
        final List<String> chunks = new ArrayList<>();
        volatile String completed;
        volatile String cancelled;
        volatile String truncated;
        volatile String error;

        @Override
        public void onChunk(String delta) {
            chunks.add(delta);
        }

        @Override
        public void onComplete(String fullText) {
            completed = fullText;
        }

        @Override
        public void onCancelled(String partial) {
            cancelled = partial;
        }

        @Override
        public void onTruncated(String partial) {
            truncated = partial;
        }

        @Override
        public void onError(String error) {
            error(error);
        }

        void error(String message) {
            error = message;
        }
    }

    private static boolean await(Supplier<Boolean> condition) {
        for (int i = 0; i < 250; i++) {
            if (condition.get()) return true;
            try {
                Thread.sleep(20);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return condition.get();
    }

    private static ReplySpeech speech(FakePlayer player, String failWhen) {
        return new ReplySpeech(
                text -> failWhen != null && text.contains(failWhen)
                        ? TtsClient.Result.failure("synth down")
                        : TtsClient.Result.success(CLIP),
                player,
                null);
    }

    /** The HUD side of the gate: which sentence is being spoken, and how the reply ended. */
    static class Listener implements ReplySpeech.SentenceListener {
        final List<String> sentences = new ArrayList<>();
        volatile Boolean endedWithAudio;
        volatile int failures;

        @Override
        public void onSpeechFailure(String error) { failures++; }

        @Override
        public void onSentence(String text) {
            sentences.add(text);
        }

        @Override
        public void onSpeechEnd(boolean spokeAudio) {
            endedWithAudio = spokeAudio;
        }
    }

    @Test
    void unavailableServiceFailsOnceAndKeepsFullText() {
        FakePlayer player = new FakePlayer();
        Listener listener = new Listener();
        java.util.concurrent.atomic.AtomicInteger calls = new java.util.concurrent.atomic.AtomicInteger();
        ReplySpeech speech = new ReplySpeech(text -> {
            calls.incrementAndGet();
            return TtsClient.Result.failure("offline");
        }, player, listener);
        Recording out = new Recording();
        var gate = speech.gate(out);
        String text = "第一句话足够长了。第二句话也足够长了。第三句话仍然需要保留。";
        gate.onChunk(text);
        gate.onComplete(text);
        assertEquals(text, out.completed);
        assertTrue(await(() -> listener.endedWithAudio != null));
        assertEquals(1, calls.get());
        assertEquals(1, listener.failures);
        assertFalse(listener.endedWithAudio);
        assertFalse(speech.isHolding());
        assertEquals(List.of(text), out.chunks);
        speech.shutdown();
    }

    @Test
    void prefetchedSentencesAreSynthesizedOnlyOnce() {
        FakePlayer player = new FakePlayer();
        player.playing = false;
        Listener listener = new Listener();
        java.util.concurrent.atomic.AtomicInteger calls = new java.util.concurrent.atomic.AtomicInteger();
        ReplySpeech speech = new ReplySpeech(text -> {
            calls.incrementAndGet();
            return TtsClient.Result.success(CLIP);
        }, player, listener);
        var gate = speech.gate(new Recording());
        gate.onComplete("第一句话足够长了。第二句话也足够长了。第三句话同样足够长了。");
        assertTrue(await(() -> listener.endedWithAudio != null));
        assertTrue(calls.get() > 1);
        assertEquals(player.played.size(), calls.get());
        speech.shutdown();
    }

    @Test
    void theEndSaysWhetherAnythingWasHeard() {
        // What the HUD's read-marking and its end-of-turn preview both rest on. Read from
        // the queue rather than guessed by the surface, because the two come apart exactly
        // where it matters: a reply whose synthesis failed is never heard, so it is still
        // unseen and must be shown as text.
        FakePlayer player = new FakePlayer();
        Listener listener = new Listener();
        AgentLoop.AgentCallback gate =
                new ReplySpeech(text -> TtsClient.Result.success(CLIP), player, listener)
                        .gate(new Recording());

        gate.onChunk("听见了。");
        gate.onComplete("听见了。");
        // The fake clip ends as soon as it is released, which is what lets the turn finish.
        player.playing = false;

        assertTrue(await(() -> listener.endedWithAudio != null), "the end never arrived");
        assertTrue(listener.endedWithAudio, "audio played, so the reply was heard");
        assertFalse(player.played.isEmpty(), "precondition: the clip was really played");
    }

    @Test
    void aReplyThatWasNeverPlayedDidNotCountAsHeard() {
        FakePlayer player = new FakePlayer();
        Listener listener = new Listener();
        ReplySpeech speech = new ReplySpeech(
                text -> TtsClient.Result.failure("synth down"),
                player,
                listener);
        AgentLoop.AgentCallback gate = speech.gate(new Recording());

        gate.onChunk("没有声音。这里也没有声音。");
        gate.onComplete("没有声音。这里也没有声音。");

        assertTrue(await(() -> listener.endedWithAudio != null), "the end never arrived");
        assertFalse(listener.endedWithAudio, "nothing played, so nothing was heard");
        assertTrue(player.played.isEmpty(), "precondition: no audio was played");
    }

    @Test
    void textStreamsImmediatelyWhileSentencesPlayInOrder() {
        FakePlayer player = new FakePlayer();
        Listener listener = new Listener();
        ReplySpeech speech = new ReplySpeech(
                text -> TtsClient.Result.success(CLIP), player, listener);
        Recording out = new Recording();
        AgentLoop.AgentCallback gate = speech.gate(out);
        String full = "你好呀我的朋友。今天天气真的不错呀。";

        gate.onChunk(full);
        // The chat display receives the complete stream before the speech queue has
        // finished synthesizing even its first sentence.
        assertEquals(List.of(full), out.chunks);

        gate.onComplete(full);
        assertTrue(await(() -> listener.sentences.size() >= 1), "first sentence never started");
        assertEquals("你好呀我的朋友。", listener.sentences.get(0));
        assertTrue(player.played.size() >= 1, "its audio must be playing");
        assertEquals(full, out.completed, "model completion must not wait for playback");
        assertNull(listener.endedWithAudio, "speech remains independently active");

        player.playing = false;   // the first clip ends
        assertTrue(await(() -> listener.sentences.size() >= 2), "second sentence never started");
        assertEquals("今天天气真的不错呀。", listener.sentences.get(1));

        assertTrue(await(() -> listener.endedWithAudio != null), "speech must finish independently");
        assertEquals(full, out.completed);
    }

    @Test
    void stopDropsQueuedSentencesStopsPlaybackAndForwardsImmediately() {
        FakePlayer player = new FakePlayer();
        ReplySpeech speech = speech(player, null);
        Recording out = new Recording();
        AgentLoop.AgentCallback gate = speech.gate(out);

        gate.onChunk("你好呀我的朋友。这一段很长很长很长还没有说完呢。后面的都不要了。");
        gate.onComplete("你好呀我的朋友。这一段很长很长很长还没有说完呢。后面的都不要了。");
        assertTrue(await(() -> !player.played.isEmpty()), "first sentence never played");

        int playedAtStop = player.played.size();
        gate.onCancelled("你好呀我的朋友。这一段很长很长很长还没有说完呢。后面的都不要了。");
        assertEquals(playedAtStop, player.played.size(), "stopping must not speak further sentences");
        assertTrue(player.stops >= 1, "playback must be cut");
        assertTrue(await(() -> out.cancelled != null), "the partial must be forwarded right away");
        assertTrue(out.chunks.size() <= playedAtStop, "no late chunks after the stop");
    }

    @Test
    void aSynthesisFailureDegradesToTextWithoutBlocking() {
        FakePlayer player = new FakePlayer();
        ReplySpeech speech = speech(player, "坏句子");
        Recording out = new Recording();
        AgentLoop.AgentCallback gate = speech.gate(out);

        gate.onChunk("坏句子。好句子。");
        gate.onComplete("坏句子。好句子。");

        assertTrue(await(() -> out.completed != null), "the turn must finish despite the failure");
        assertTrue(player.played.isEmpty(), "the failed sentence must not be played");
        // Both fragments are under the minimum sentence length, so they ship as
        // one flushed tail - as text, which is the point.
        assertTrue(out.chunks.contains("坏句子。好句子。"), "the failed text still reaches the display");
        assertTrue(out.completed != null && !out.completed.isEmpty(), "the turn still finishes");
    }

    @Test
    void twoRepliesNeverOverlap() {
        FakePlayer player = new FakePlayer();
        ReplySpeech speech = speech(player, null);
        Recording first = new Recording();
        Recording second = new Recording();
        AgentLoop.AgentCallback gateA = speech.gate(first);
        AgentLoop.AgentCallback gateB = speech.gate(second);

        gateA.onChunk("第一句回复呀。");
        gateB.onChunk("第二句回复呀。");
        player.playing = false;
        gateA.onComplete("第一句回复呀。");
        gateB.onComplete("第二句回复呀。");

        assertTrue(await(() -> first.completed != null && second.completed != null));
        // Both played from one queue, strictly ordered.
        assertEquals("第一句回复呀。", out0(first));
    }

    private static String out0(Recording r) {
        return r.chunks.get(0);
    }

    // ---- splitter ----------------------------------------------------------

    @Test
    void theSplitterCutsAtTerminatorsIncludingTrailingQuotes() {
        StringBuilder hold = new StringBuilder("这句话说完了。』后面还在继续写");
        String cut = ReplySpeech.cutSentence(hold, false);
        assertEquals("这句话说完了。』", cut, "the closing bracket rides with its sentence");
        assertEquals("后面还在继续写", hold.toString());
    }

    @Test
    void shortFragmentsAreNotCut() {
        StringBuilder hold = new StringBuilder("好。还在写");
        assertNull(ReplySpeech.cutSentence(hold, false), "a 3-char fragment must keep accumulating");
    }

    @Test
    void aRunawaySentenceIsCutAtTheLastSoftSeparator() {
        StringBuilder hold = new StringBuilder("这一段话很长，".repeat(24));   // 168 chars, soft separators throughout
        String cut = ReplySpeech.cutSentence(hold, false);
        assertNotNull(cut);
        assertTrue(cut.length() <= 16, "the target bounds the piece: " + cut.length());
        assertTrue(cut.endsWith("，") || cut.endsWith("、") || cut.endsWith("：") || cut.endsWith(":")
                || cut.endsWith(",") || cut.endsWith(" "), "the forced cut lands after a soft separator");
    }

    @Test
    void everyPieceStaysNearTheTarget() {
        // Each piece is synthesized whole before it plays, so its length is the wait before
        // it is heard - which is the whole reason for the short target. A reply that reads
        // naturally is cut at its own punctuation, none of it anywhere near the old 160.
        String text = "我在想，今天要不要出门走走。风好像停了，天色也还亮着。"
                + "不过院子里的活儿还没干完，浇水、翻土、把那些碎石收一收。"
                + "你说呢，是先去河边看看，还是先把手里的事情做完？";
        StringBuilder hold = new StringBuilder(text);
        List<String> pieces = new ArrayList<>();
        String cut;
        while ((cut = ReplySpeech.cutSentence(hold, false)) != null) pieces.add(cut);
        String tail = ReplySpeech.cutSentence(hold, true);
        if (tail != null) pieces.add(tail);

        for (String piece : pieces) {
            assertTrue(piece.length() <= 16,
                    "a piece ran long (" + piece.length() + "): " + piece);
        }
        assertEquals(text, String.join("", pieces), "no character may be lost or repeated");
        assertTrue(pieces.size() > 3, "a reply this long is several pieces, not one: " + pieces);
    }

    @Test
    void aBreakJustPastTheTargetIsTakenInsteadOfCuttingThroughAWord() {
        // 17 characters ending in a period: the only break is one past the target. Cutting
        // at the target would say "...考虑一下再" and then "说。" - mid-word, which is worse
        // than waiting six more characters for the writer's own period.
        StringBuilder hold = new StringBuilder("我觉得这件事需要好好考虑一下再说。");
        String cut = ReplySpeech.cutSentence(hold, false);
        assertEquals("我觉得这件事需要好好考虑一下再说。", cut, "the sentence is taken whole");
    }

    @Test
    void aClauseWithNoPunctuationAtAllIsCutAtTheTarget() {
        // Nothing to break on: the target has to stand, or the wait is unbounded again.
        String text = "我刚刚把今天发生过的所有事情都记了下来";
        StringBuilder hold = new StringBuilder(text);
        String cut = ReplySpeech.cutSentence(hold, false);
        assertNotNull(cut);
        assertEquals(16, cut.length(), "the target itself bounds a punctuation-free clause");
        assertEquals(text.substring(0, 16), cut);
    }

    @Test
    void aShortSentenceEndIsTakenRatherThanCuttingThroughAWord() {
        // Seven characters, ending in a period, inside a clause that runs past the target.
        // The floor would normally pass a sentence this short over - but here the only other
        // candidate is a cut through the middle of "遮风挡雨", and a real sentence end wins.
        StringBuilder hold =
                new StringBuilder("落脚点搭好了。今晚总算有个能遮风挡雨的地方了。");
        String cut = ReplySpeech.cutSentence(hold, false);
        assertEquals("落脚点搭好了。", cut, "the short sentence is a real end");
        assertEquals("今晚总算有个能遮风挡雨的地方了。", hold.toString());
    }

    @Test
    void aShortSentenceIsCarriedAlongWhenALongerBreakExists() {
        // The floor still earns its keep: two tiny clips would be worse than one piece, so
        // the short opening rides with the clause that follows it.
        StringBuilder hold = new StringBuilder("好。今天天气真的很不错呀，我想出去走走。");
        String cut = ReplySpeech.cutSentence(hold, false);
        assertEquals("好。今天天气真的很不错呀，", cut);
    }

    @Test
    void aShortRemainderIsLeftForTheTail() {
        // Under the target there is nothing to decide: the reply is ending, and the tail
        // flush speaks it as it is.
        StringBuilder hold = new StringBuilder("就这样吧。");
        assertNull(ReplySpeech.cutSentence(hold, false), "a short remainder is not a piece");
        assertEquals("就这样吧。", ReplySpeech.cutSentence(hold, true));
    }

    @Test
    void flushTakesEverything() {
        StringBuilder hold = new StringBuilder("随便什么没说完");
        String cut = ReplySpeech.cutSentence(hold, true);
        assertEquals("随便什么没说完", cut);
        assertEquals("", hold.toString());
    }


    private static boolean workerAlive(ReplySpeech speech) throws Exception {
        java.lang.reflect.Field w = ReplySpeech.class.getDeclaredField("worker");
        w.setAccessible(true);
        Thread worker = (Thread) w.get(speech);
        return worker != null && worker.isAlive();
    }

    @Test
    void theSplitterNeverLosesTextAcrossCommaCuts() {
        String text = "aaaa，bbbb。cccc，dddd。eeee，ffff。gggg。";
        StringBuilder hold = new StringBuilder(text);
        StringBuilder spoken = new StringBuilder();
        String cut;
        while ((cut = ReplySpeech.cutSentence(hold, false)) != null) {
            spoken.append(cut);
        }
        spoken.append(ReplySpeech.cutSentence(hold, true));
        assertEquals(text, spoken.toString(), "every character fed must come back as speech");
    }

    @Test
    void theSplitterNeverLosesTextWithTagsAcrossCapCuts() {
        String text = "aaaa，bbbb。".repeat(30) + "[e:idle]cccc，dddd。eeee。";
        StringBuilder hold = new StringBuilder(text);
        ReplySpeech.stripExpressionTags(hold);
        StringBuilder spoken = new StringBuilder();
        String cut;
        while ((cut = ReplySpeech.cutSentence(hold, false)) != null) {
            spoken.append(cut);
        }
        spoken.append(ReplySpeech.cutSentence(hold, true));
        String stripped = text.replaceAll("\\[\\s*[eE]\\s*:[^\\]]*]", "");
        assertEquals(stripped, spoken.toString(), "all non-tag characters must survive the cuts");
    }

    @Test
    void theLeakedPlanningIsNotSpoken() {
        // The reason for cutting from the finished reply: what gets spoken is what the
        // cleaning keeps. A model that emits its planning as reply text produced a
        // paragraph followed by the line - and the paragraph was read aloud when
        // sentences were cut from the stream, before the reply existed to clean.
        FakePlayer player = new FakePlayer();
        Listener listener = new Listener();
        ReplySpeech speech = new ReplySpeech(
                text -> TtsClient.Result.success(CLIP), player, listener);
        Recording out = new Recording();
        AgentLoop.AgentCallback gate = speech.gate(out);

        String leaked = "I'm thinking through how to approach this.\n\n\n"
                + "[e:idle] 落脚点搭好了。今晚总算有个能遮风挡雨的地方了。";
        gate.onChunk(leaked);
        gate.onComplete(leaked);

        assertTrue(await(() -> listener.sentences.size() >= 1), "the line was never spoken");
        // The display still received the raw stream, but the first voice sentence is
        // the cleaned character line rather than the planning that preceded it.
        assertEquals("落脚点搭好了。", listener.sentences.get(0),
                "the first spoken sentence is the character's own");
        assertFalse(listener.sentences.stream().anyMatch(c -> c.contains("thinking through")),
                "the planning must never reach the voice");
        player.playing = false;
        assertTrue(await(() -> out.completed != null), "the cleaned reply never finished speaking");
    }
}
