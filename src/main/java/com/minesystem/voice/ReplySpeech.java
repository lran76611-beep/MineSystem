package com.minesystem.voice;

import net.minecraftforge.api.distmarker.Dist;
import com.minesystem.agent.AgentLoop;
import net.minecraftforge.api.distmarker.OnlyIn;

import java.util.ArrayDeque;
import java.util.Iterator;
import java.util.concurrent.LinkedBlockingDeque;

/**
 * Speech-out for agent replies: streamed reply text is forwarded to the display immediately,
 * while a copy is held, cut into sentences, and spoken one after another. The display therefore
 * remains a complete live transcript even though audio starts one sentence at a time.
 *
 * <p>One instance owns a single player thread and a single shared queue: two
 * replies arriving back to back are spoken strictly in order and never
 * overlap. Each call to {@link #gate} wraps one reply's callback; the wrapper
 * forwards chunks and the model terminal immediately, while a cleaned copy is
 * held for sentence synthesis. Speech remains an independent presentation
 * lifecycle and can finish after the model turn is complete.
 *
 * <p>Cancelling (the stop button) drops the reply's queued sentences, stops
 * playback, and forwards the partial immediately. A synthesis failure ends speech
 * for that reply and reports one text fallback; the complete model text and terminal
 * callback never depend on the voice service.
 *
 */
@OnlyIn(Dist.CLIENT)
public final class ReplySpeech {

    /** Synthesizes one sentence; failures are allowed and degrade to text-only. */
    public interface Synth {
        TtsClient.Result speak(String text);
    }

    /** Playback seam so tests can run without audio hardware. */
    public interface Player {
        void play(byte[] audio);

        boolean isPlaying();

        void stopPlayback();

        /**
         * Blocks until the currently playing audio has actually finished
         * sounding. The queue advances only after this returns, so a later
         * sentence can never cut the one before it.
         */
        void awaitEnd(long timeoutMs);
    }

    /**
     * Reports the sentence actually sent to playback and the real end of each clip.
     * Speech callbacks arrive on the worker; model completion uses the model thread.
     */
    public interface SentenceListener {
        /** Called at model completion, before the independent speech queue starts. */
        default void onTextEnd(String text) { }

        /** Called when model completion is replaced by cancellation or failure. */
        default void onTextCancelled(String partial) { }

        default void onSentence(String text) { }

        /** Called only after the current audio clip signals its actual end. */
        default void onSentenceEnd(String text) { }

        /** Called once when all speech work for one reply has ended. */
        default void onSpeechEnd(boolean spokeAudio) { }

        /** Called at most once per reply when synthesis cannot produce audio. */
        default void onSpeechFailure(String error) { }
    }


    /** The shortest piece worth speaking on its own, when a longer break is on offer. */
    private static final int MIN_SENTENCE = 8;
    /**
     * The longest piece aimed for, in characters.
     *
     * <p>Each clip is synthesized in full before it can play, so this bounds how long the
     * voice waits before it starts: generation runs at roughly 0.17 s per character, and
     * a sentence is heard only after all of it exists. The old 160 was read as "one long
     * sentence", which meant a twenty-second wait before the first word.
     */
    private static final int MAX_SENTENCE = 16;
    /**
     * How far past {@link #MAX_SENTENCE} a real break may be taken instead of cutting at
     * the target.
     *
     * <p>Without it, a sentence whose only punctuation sits just past the target is cut
     * mid-word - "...考虑一下再" then "说。" - which sounds worse than waiting a few more
     * characters for the writer's own comma or period. This is why the target is a target
     * and not a wall.
     */
    private static final int CUT_GRACE = 6;
    /** Upper bound for waiting on one sentence's audio; far beyond any real clip. */
    private static final long CLIP_TIMEOUT_MS = 300_000;

    private final Synth synth;
    private final Player player;
    private final SentenceListener listener;
    private final Object lock = new Object();
    /** Chars of the current reply already spoken - surfaces polling the loop's full text clip to this. */
    private volatile int releasedChars;
    private final java.util.Set<Gate> activeGates = new java.util.HashSet<>();

    /** Speech occupancy is independent of model generation and includes queued replies. */
    public boolean isHolding() {
        synchronized (lock) { return !activeGates.isEmpty(); }
    }
    /** Skips the active sentence, including synthesis gaps before it starts playing. */
    public boolean skipCurrentSentence() {
        synchronized (lock) {
            if (current == null) return false;
            current.skipRequested = true;
            if (player.isPlaying()) player.stopPlayback();
            lock.notifyAll();
            return true;
        }
    }

    /** Stops ordinary playback during an alert/hold and replays its current sentence afterwards. */
    public void setHeld(boolean value) {
        synchronized (lock) {
            held = value;
            if (value && current != null && player.isPlaying()) {
                current.replayAfterHold = true;
                player.stopPlayback();
            }
            lock.notifyAll();
        }
    }

    private boolean awaitUnheld(Job job) {
        synchronized (lock) {
            while (held && !job.owner.aborted && !shutdown && !job.skipRequested) {
                try {
                    lock.wait();
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    return false;
                }
            }
            return !job.owner.aborted && !shutdown && !job.skipRequested;
        }
    }

    private final LinkedBlockingDeque<Job> queue = new LinkedBlockingDeque<>();
    private Thread worker;
    private volatile boolean shutdown;
    private Job current;
    private boolean held;

    private static final class Job {
        final Gate owner;
        final String text;
        byte[] audio;
        String error;
        boolean synthesized;
        boolean startedPlayback;
        volatile boolean replayAfterHold;
        volatile boolean skipRequested;

        Job(Gate owner, String text) {
            this.owner = owner;
            this.text = text;
        }
    }

    public ReplySpeech(Synth synth, Player player, SentenceListener listener) {
        this.synth = synth;
        this.player = player;
        this.listener = listener;
    }

    private void sentenceStarted(Gate gate, String text) {
        if (gate.listener != null) gate.listener.onSentence(text);
    }

    private void sentenceStreamEnded(Gate gate) {
        if (gate.listener != null) gate.listener.onSpeechEnd(gate.heardAudio && !gate.speechFailed && !gate.aborted);
    }

    // ---- gate --------------------------------------------------------------

    /** The per-reply callback wrapper. One instance per sent message. */
    private final class Gate implements AgentLoop.AgentCallback {
        private final AgentLoop.AgentCallback downstream;
        private final SentenceListener listener;
        private final StringBuilder hold = new StringBuilder();
        private volatile boolean aborted;
        private volatile boolean agentDone;
        private boolean speechReady;
        private boolean speechEnded;
        private int pendingJobs;
        private volatile boolean speechFailed;
        private String pendingSpeechFailure;
        private boolean heardAudio;
        /** Lines already queued as each was said; the turn's end speaks only what follows them. */
        private int linesQueued;

        Gate(AgentLoop.AgentCallback downstream, SentenceListener listener) {
            this.downstream = downstream;
            this.listener = listener;
        }

        @Override
        public void onChunk(String delta) {
            if (delta == null || delta.isEmpty()) return;
            synchronized (lock) {
                if (!aborted && !agentDone) {
                    // Keep a private copy for sentence splitting, but do not gate the
                    // display. Chat pages and HUD viewers need the complete stream even
                    // when the voice queue has not reached the sentence yet.
                    hold.append(delta);
                }
            }
            downstream.onChunk(delta);
        }

        /** Voice reads the turn as one text; only the display cares where a line begins. */
        @Override
        public void onLineBreak(String expression) {
            downstream.onLineBreak(expression);
        }

        /**
         * A line she said is finished: it is read out now, while she may still be working, rather
         * than with the rest of the turn at its end.
         */
        @Override
        public void onLineEnd(String line) {
            synchronized (lock) {
                if (!aborted && !agentDone && !shutdown && line != null && !line.isBlank()) {
                    linesQueued++;
                    enqueueText(line);
                }
            }
            downstream.onLineEnd(line);
        }

        @Override
        public void onComplete(String fullText) {
            downstream.onComplete(fullText);
            if (listener != null) listener.onTextEnd(fullText);
            finishTurn(fullText);
            synchronized (lock) {
                speechReady = true;
                drainIfDone();
            }
        }

        @Override
        public void onTruncated(String partial) {
            downstream.onTruncated(partial);
            if (listener != null) listener.onTextEnd(partial);
            finishTurn(partial);
            synchronized (lock) {
                speechReady = true;
                drainIfDone();
            }
        }

        @Override
        public void onCancelled(String partial) {
            // Stop means stop: queued speech is dropped while the partial remains in chat.
            if (listener != null) listener.onTextCancelled(partial);
            abort();
            downstream.onCancelled(partial);
        }

        @Override
        public void onError(String error) {
            if (listener != null) listener.onTextCancelled("");
            abort();
            downstream.onError(error);
        }


        /**
         * Splits the finished reply into sentences and queues them in order.
         *
         * <p>By now the whole reply exists, so the same cleaning the transcript gets
         * can be applied first - the expression tag anchors it, which is exactly the
         * information a fragment could not provide. The tag itself is then removed
         * (it drives the portrait, not the voice) and the remaining text is cut.
         */
        private void finishTurn(String fullText) {
            synchronized (lock) {
                if (aborted || agentDone || shutdown) return;
                agentDone = true;
                String reply = fullText != null && !fullText.isBlank() ? fullText : hold.toString();
                hold.setLength(0);
                // The turn's text is its lines, one per line; those already read out are skipped.
                enqueueText(afterLines(reply, linesQueued));
            }
        }

        /** Cleans a piece of the reply, drops its expression tags and queues its sentences. Under {@link #lock}. */
        private void enqueueText(String text) {
            for (String clip : splitSentences(text)) {
                enqueue(clip);
            }
        }

        private void enqueue(String text) {
            synchronized (lock) {
                pendingJobs++;
                queue.add(new Job(this, text));
                kick();
            }
        }

        /** Speech completion is independent of the already-forwarded model terminal. */
        private void drainIfDone() {
            if (speechEnded || !speechReady || pendingJobs > 0 || aborted) return;
            speechEnded = true;
            releasedChars = Integer.MAX_VALUE;   // the reply is fully spoken; viewers may show it all
            activeGates.remove(this);
            sentenceStreamEnded(this);
        }

        private void onJobDone() {
            synchronized (lock) {
                pendingJobs--;
                drainIfDone();
            }
        }

        private void abort() {
            synchronized (lock) {
                if (aborted || speechEnded) return;
                aborted = true;
                speechEnded = true;
                activeGates.remove(this);
                queue.removeIf(job -> job.owner == this);
                if (current != null && current.owner == this) player.stopPlayback();
                sentenceStreamEnded(this);
            }
        }
        private void failSpeech(String error) {
            synchronized (lock) {
                if (speechFailed || aborted || shutdown) return;
                speechFailed = true;
                if (current != null && current.startedPlayback && player.isPlaying()) {
                    pendingSpeechFailure = error;
                    return;
                }
                if (listener != null) listener.onSpeechFailure(error);
            }
        }
    }

    /**
     * Wraps a reply's callback so its text streams to the display immediately while
     * speech remains sentence-by-sentence with an independent completion callback.
     */
    public AgentLoop.AgentCallback gate(AgentLoop.AgentCallback downstream) {
        return gate(downstream, listener);
    }

    /** Binds speech callbacks to the conversation that submitted this reply. */
    public AgentLoop.AgentCallback gate(AgentLoop.AgentCallback downstream, SentenceListener replyListener) {
        synchronized (lock) {
            releasedChars = 0;
            Gate gate = new Gate(downstream, replyListener);
            if (!shutdown) activeGates.add(gate);
            return gate;
        }
    }

    /** How many characters have reached sentence playback so far. */
    public int releasedChars() {
        return releasedChars;
    }

    // ---- worker ------------------------------------------------------------

    private void kick() {
        if (worker != null && worker.isAlive()) return;
        worker = new Thread(this::drain, "Aisys-ReplySpeech");
        worker.setDaemon(true);
        worker.start();
    }

    private void drain() {
        while (true) {
            Job job;
            synchronized (lock) {
                job = queue.pollFirst();
                if (job == null) {
                    current = null;
                    if (Thread.currentThread() == worker) worker = null;
                    if (queue.isEmpty()) return;
                    continue;
                }
                current = job;
            }
            boolean replay = false;
            try {
                if (!awaitUnheld(job)) {
                    job.owner.onJobDone();
                    continue;
                }
                synthesize(job);
                if (!awaitUnheld(job)) {
                    job.owner.onJobDone();
                    continue;
                }
                deliver(job);
                prefetchNext();
                awaitClipEnd(job);
                synchronized (lock) {
                    replay = job.replayAfterHold && !job.skipRequested && !job.owner.aborted && !shutdown;
                    if (replay) {
                        job.replayAfterHold = false;
                        queue.addFirst(job);
                    }
                    }
            } catch (Throwable failure) {
                job.owner.failSpeech(failure.toString());
            }
            if (replay) continue;
            job.owner.onJobDone();
            if (shutdown) return;
        }
    }

    /**
     * While a sentence is being spoken there is dead synthesis time: the next
     * queued sentence is synthesized now, so when the clip ends the next one
     * starts immediately instead of after a few seconds of silence. The audio
     * lands on the queued job; a gate that aborts mid-synthesis simply never
     * plays it.
     */
    private void prefetchNext() {
        Job next;
        synchronized (lock) {
            next = queue.peekFirst();
        }
        if (next == null || next.audio != null || next.owner.aborted) return;
        synthesize(next);
    }

    private void synthesize(Job job) {
        if (job.synthesized || job.owner.aborted || job.owner.speechFailed || shutdown) return;
        job.synthesized = true;
        try {
            TtsClient.Result result = synth.speak(job.text);
            if (result != null && result.ok() && result.audio() != null && result.audio().length > 0)
                job.audio = result.audio();
            else job.error = result == null ? "朗读未返回音频" : result.error();
        } catch (Throwable t) {
            job.error = t.toString();
        }
        if (job.audio == null) job.owner.failSpeech(job.error == null ? "朗读未返回音频" : job.error);
    }

    /** Marks the sentence for the HUD and starts its audio; the model text has already streamed. */
    private void deliver(Job job) {
        synchronized (lock) {
            if (job.owner.aborted || job.owner.speechFailed || shutdown || job.audio == null
                    || job.skipRequested) return;
            if (held) {
                job.replayAfterHold = true;
                return;
            }
            player.play(job.audio);
            job.startedPlayback = true;
            job.owner.heardAudio = true;
            releasedChars += job.text.length();
            sentenceStarted(job.owner, job.text.stripLeading());
        }
    }

    private void awaitClipEnd(Job job) {
        if (job.audio == null || job.skipRequested) return;
        player.awaitEnd(CLIP_TIMEOUT_MS);
        synchronized (lock) {
            if (!job.owner.aborted && !shutdown && !job.skipRequested && !job.replayAfterHold
                    && !player.isPlaying() && job.owner.listener != null) {
                job.owner.listener.onSentenceEnd(job.text.stripLeading());
            }
            reportPendingSpeechFailures();
        }
    }

    private void reportPendingSpeechFailures() {
        if (player.isPlaying()) return;
        for (Gate gate : java.util.List.copyOf(activeGates)) {
            String error = gate.pendingSpeechFailure;
            if (error == null) continue;
            gate.pendingSpeechFailure = null;
            if (!gate.aborted && gate.listener != null) gate.listener.onSpeechFailure(error);
        }
    }

    /** Invalidates old conversation audio without stopping text generation or the worker. */
    public void cancelReplies() {
        synchronized (lock) {
            held = false;
            for (Gate gate : java.util.List.copyOf(activeGates)) gate.abort();
            queue.clear();
            releasedChars = 0;
            player.stopPlayback();
            lock.notifyAll();
        }
    }

    /** Empties the queue and stops playback; used when the whole system goes down. */
    public void shutdown() {
        shutdown = true;
        synchronized (lock) {
            held = false;
            for (Gate gate : java.util.List.copyOf(activeGates)) gate.abort();
            queue.clear();
            lock.notifyAll();
        }
        player.stopPlayback();
        Thread thread = worker;
        if (thread != null) thread.interrupt();
    }



    // ---- sentence splitting ------------------------------------------------

    /**
     * Cuts one speakable piece off the front of the buffer.
     *
     * <p>Each piece is synthesized whole before any of it plays, so the piece length IS the
     * wait before that piece is heard - hence the short target. The break is chosen in this
     * order, so a natural place to breathe is used whenever one exists near the target:
     *
     * <ol>
     *   <li>the first terminator (period, exclamation, question, ellipsis, semicolon,
     *       newline) at or past {@code MIN_SENTENCE} and within the target, including any
     *       closing quotes or brackets after it;</li>
     *   <li>otherwise the last soft separator (comma-family or space) within the target,
     *       so the voice keeps a natural place to breathe;</li>
     *   <li>otherwise, just past the target within {@code CUT_GRACE} - a break the writer
     *       put there beats cutting through a word;</li>
     *   <li>otherwise, the last terminator that fits the target even though it is under the
     *       floor: a short sentence is a real end, and at this target it is often the only
     *       one there is;</li>
     *   <li>otherwise at the target itself: a clause with no punctuation at all still has
     *       to be spoken.</li>
     * </ol>
     *
     * <p>{@code flush} simply takes everything, which is what ends a reply.
     *
     * @return the cut piece, or null when nothing speakable is ready yet
     */
    static String cutSentence(StringBuilder hold, boolean flush) {
        return com.minesystem.avatar.HudSentenceTimeline.cutSpeechSentence(hold, flush);
    }

    /**
     * A finished reply as the clips the voice speaks, in order: the same rule {@link #cutSentence}
     * applies to a stream, applied to the whole text at once.
     *
     * <p>The read-aloud subtitle is one line per clip, so its "n / total" must be counted with this -
     * the subtitle's own page splitter breaks sentences differently (a page may be three clips), and
     * the count was then smaller than the number of clips that were actually spoken. Pure, so the
     * HUD can count without a client.
     */
    public static java.util.List<String> splitSentences(String text) {
        return com.minesystem.avatar.HudSentenceTimeline.splitSpeechSentences(text);
    }

    /** {@code text} without its first {@code lines} lines. */
    static String afterLines(String text, int lines) {
        if (text == null || lines <= 0) return text;
        int at = 0;
        for (int i = 0; i < lines; i++) {
            int next = text.indexOf('\n', at);
            if (next < 0) return "";
            at = next + 1;
        }
        return text.substring(at);
    }

    static void stripExpressionTags(StringBuilder hold) {
        com.minesystem.avatar.HudSentenceTimeline.stripExpressionTags(hold);
    }
}
