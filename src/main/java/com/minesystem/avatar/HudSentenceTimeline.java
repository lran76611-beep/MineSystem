package com.minesystem.avatar;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

/** Deterministic, bounded sentence queue shared by streamed replies and the native HUD. */
public final class HudSentenceTimeline {
    public record Line(long replyId, int index, String text, boolean alert) { }

    /**
     * The longest subtitle page. A 64-character sentence did not fit the strip and was drawn on two lines; the
     * user asked for short subtitles instead, so a long sentence becomes pages of about even length.
     */
    static final int MAX_SENTENCE_CODEPOINTS = 30;
    private static final int MIN_MERGE_CODEPOINTS = 6;
    private static final int MAX_QUEUED_LINES = 256;
    /** Backlog caps when pausing timed subtitles behind a covering screen: AFK pile-ups are dropped. */
    static final int MAX_SCREEN_RESUME_LINES = 12;
    static final int MAX_SCREEN_RESUME_REPLIES = 2;
    static final long MAX_SCREEN_PAUSE_MS = 180_000L;
    private static final String TERMINATORS = "。！？!?；;\n";
    private static final String CLOSERS = "」』”\"）)》〉】〕'";

    /** Speech clip boundaries shared with {@code ReplySpeech}: one spoken clip is one read-aloud subtitle line. */
    private static final int SPEECH_MIN_SENTENCE = 8;
    private static final int SPEECH_MAX_SENTENCE = 16;
    private static final int SPEECH_CUT_GRACE = 6;

    private final Deque<Line> queue = new ArrayDeque<>();
    private final StringBuilder buffer = new StringBuilder();
    /** Reply IDs that must finish playing (e.g. first-meeting self-introduction) despite screen-pause backlogs. */
    private final java.util.Set<Long> protectedReplies = new java.util.HashSet<>();
    private Line current;
    private Line shortCarry;
    private Line interrupted;
    private long interruptedRemaining;
    private long replyId;
    private int nextIndex;
    private long startedAt;
    private long remaining;
    private int lastSpeed = 8;
    /** The full dwell of the line on screen, for the subtitle's draining progress bar. */
    private long lineTotal;
    private long interruptedTotal;
    private long lastMinimum = 1600L;
    private boolean streaming;
    private boolean speechDriven;
    private boolean paused;
    private boolean screenPaused;
    private long screenPausedAt;
    private boolean speechFallback;
    private boolean held;

    /** Marks a reply (such as the first-meeting self-introduction) as protected so backlog caps never drop it. */
    public void protectReply(long id) {
        if (id != 0L) protectedReplies.add(id);
    }

    public boolean isProtectedReply(long id) {
        return id != 0L && protectedReplies.contains(id);
    }

    /** True when any active, queued, carried, interrupted, or streaming line belongs to a protected reply. */
    public boolean hasProtectedContent() {
        if (isProtectedLine(current) || isProtectedLine(shortCarry) || isProtectedLine(interrupted)) return true;
        for (Line line : queue) if (isProtectedLine(line)) return true;
        return isProtectedReply(replyId) && (streaming || buffer.length() > 0);
    }

    public void begin(long id, boolean ttsDriven) {
        // A different reply used to wipe the timeline, cutting off earlier timed lines that were still waiting
        // or on screen. Unfinished timed lines now stay in order and the new reply queues behind them (FIFO).
        // Speech-driven replies own their progression through audio callbacks, so they are not carried over.
        boolean wasScreenPaused = screenPaused;
        long wasScreenPausedAt = screenPausedAt;
        java.util.Set<Long> keptProtected = protectedReplies.isEmpty()
                ? java.util.Set.of() : new java.util.HashSet<>(protectedReplies);
        boolean carry = id != replyId && replyId != 0L && !speechDriven && !ttsDriven
                && (current != null || !queue.isEmpty() || shortCarry != null || buffer.length() > 0);
        Line keptCurrent = null;
        List<Line> kept = null;
        long keptStarted = 0L, keptRemaining = 0L, keptTotal = 0L, keptInterruptedRemaining = 0L, keptInterruptedTotal = 0L;
        Line keptInterrupted = null;
        boolean keptPaused = false;
        if (carry) {
            for (String sentence : extract(true)) queueSentence(sentence, true);
            if (shortCarry != null) {
                queueBounded(shortCarry);
                shortCarry = null;
            }
            keptCurrent = current;
            keptStarted = startedAt;
            keptRemaining = remaining;
            keptTotal = lineTotal;
            keptInterrupted = interrupted;
            keptInterruptedRemaining = interruptedRemaining;
            keptInterruptedTotal = interruptedTotal;
            keptPaused = paused;
            kept = new ArrayList<>(queue);
        }
        clear();
        screenPaused = wasScreenPaused;
        screenPausedAt = wasScreenPausedAt;
        replyId = id;
        streaming = true;
        speechDriven = ttsDriven;
        if (carry) {
            current = keptCurrent;
            startedAt = keptStarted;
            remaining = keptRemaining;
            lineTotal = keptTotal;
            interrupted = keptInterrupted;
            interruptedRemaining = keptInterruptedRemaining;
            interruptedTotal = keptInterruptedTotal;
            paused = keptPaused;
            queue.addAll(kept);
        }
        if (!keptProtected.isEmpty()) {
            protectedReplies.addAll(keptProtected);
            pruneCompletedProtected();
        }
    }

    /**
     * Replaces only lines belonging to {@code id} when its authoritative terminal text differs from
     * its streamed text, preserving any earlier timed reply still playing or queued ahead of it.
     */
    public void replaceReply(long id, boolean ttsDriven) {
        if (ttsDriven || speechDriven) {
            begin(id, ttsDriven);
            return;
        }
        boolean wasScreenPaused = screenPaused;
        long wasScreenPausedAt = screenPausedAt;
        java.util.Set<Long> keptProtected = protectedReplies.isEmpty()
                ? java.util.Set.of() : new java.util.HashSet<>(protectedReplies);
        Line keptCurrent = current != null && current.replyId() != id ? current : null;
        long keptStarted = startedAt, keptRemaining = remaining, keptTotal = lineTotal;
        Line keptInterrupted = interrupted != null && interrupted.replyId() != id ? interrupted : null;
        long keptInterruptedRemaining = interruptedRemaining, keptInterruptedTotal = interruptedTotal;
        Line keptShortCarry = shortCarry != null && shortCarry.replyId() != id ? shortCarry : null;
        boolean keptPaused = paused;
        List<Line> kept = new ArrayList<>();
        for (Line line : queue) {
            if (line.replyId() != id) kept.add(line);
        }
        boolean keepEarlier = keptCurrent != null || !kept.isEmpty() || keptShortCarry != null || keptInterrupted != null;
        clear();
        screenPaused = wasScreenPaused;
        screenPausedAt = wasScreenPausedAt;
        replyId = id;
        streaming = true;
        speechDriven = false;
        if (keepEarlier) {
            current = keptCurrent;
            if (keptCurrent != null) {
                startedAt = keptStarted;
                remaining = keptRemaining;
                lineTotal = keptTotal;
            }
            interrupted = keptInterrupted;
            if (keptInterrupted != null) {
                interruptedRemaining = keptInterruptedRemaining;
                interruptedTotal = keptInterruptedTotal;
            }
            shortCarry = keptShortCarry;
            paused = keptPaused;
            queue.addAll(kept);
        }
        if (!keptProtected.isEmpty()) {
            protectedReplies.addAll(keptProtected);
            pruneCompletedProtected();
        }
    }

    /** Cancels only lines belonging to {@code id}, leaving earlier replies (such as a protected greeting) intact. */
    public void cancelReply(long id) {
        if (id == 0L) return;
        protectedReplies.remove(id);
        if (current != null && !current.alert() && current.replyId() == id) {
            current = null;
            remaining = 0L;
            lineTotal = 0L;
        }
        queue.removeIf(line -> !line.alert() && line.replyId() == id);
        if (shortCarry != null && shortCarry.replyId() == id) shortCarry = null;
        if (interrupted != null && interrupted.replyId() == id) {
            interrupted = null;
            interruptedRemaining = 0L;
            interruptedTotal = 0L;
        }
        if (replyId == id) {
            buffer.setLength(0);
            streaming = false;
        }
        pruneCompletedProtected();
    }

    /** Appends arbitrary UTF-16 fragments without splitting a supplementary code point. */
    public void append(String delta, long now, int speed, long minDwellMillis) {
        if (!streaming || delta == null || delta.isEmpty()) return;
        rememberTiming(speed, minDwellMillis);
        buffer.append(delta);
        if (speechDriven) {
            for (String clip : extractSpeech(false)) queueSpeechSentence(clip);
        } else {
            for (String sentence : extract(false)) queueSentence(sentence, false);
            advance(now, lastSpeed, lastMinimum);
        }
    }

    /** Flushes the final partial sentence exactly once. */
    public void end(long now, int speed, long minDwellMillis) {
        if (!streaming) return;
        rememberTiming(speed, minDwellMillis);
        if (speechDriven) {
            for (String clip : extractSpeech(true)) queueSpeechSentence(clip);
        } else {
            for (String sentence : extract(true)) queueSentence(sentence, true);
            if (shortCarry != null) {
                queueBounded(shortCarry);
                shortCarry = null;
            }
        }
        streaming = false;
        if (!speechDriven) advance(now, lastSpeed, lastMinimum);
    }

    /** Timed advancement is disabled for TTS; actual speech callbacks own those transitions. */
    public boolean tick(long now, int speed, long minDwellMillis) {
        rememberTiming(speed, minDwellMillis);
        if (currentIsAlert() && now - startedAt >= remaining) {
            current = null;
            if (hasQueuedAlert()) advance(now, lastSpeed, lastMinimum);
            else resumeInterrupted(now, lastSpeed, lastMinimum);
            return true;
        }
        if (held || ((paused || screenPaused) && !currentIsAlert()) || speechDriven) return false;
        if (current != null && now - startedAt < remaining) return false;
        return advance(now, lastSpeed, lastMinimum);
    }
    public void speechSentence(String text) {
        if (text == null || text.isBlank() || currentIsAlert()) return;
        speechDriven = true;
        speechFallback = false;
        String spoken = text.strip();
        current = new Line(replyId, speechLineIndex(spoken), spoken, false);
        startedAt = 0L;
        remaining = 0L;
        lineTotal = 0L;
    }

    /** Actual clip completion is observed; keep the last spoken line visible for a short dwell. */
    public void speechSentenceEnd(String text) {
        speechSentenceEnd(text, System.currentTimeMillis(), lastSpeed, lastMinimum);
    }

    public void speechSentenceEnd(String text, long now, int speed, long minDwellMillis) {
        if (current == null || current.alert() || text == null || !current.text().equals(text.strip())) return;
        consumeQueuedPrefix(text.strip());
        rememberTiming(speed, minDwellMillis);
        startedAt = now;
        remaining = dwell(current.text(), lastSpeed, lastMinimum);
        lineTotal = remaining;
    }

    /** A manual skip does not invent progress; the next TTS sentence callback selects the next line. */
    public boolean skipSpeechSentence() {
        if (!speechDriven || current == null || current.alert()) return false;
        consumeQueuedPrefix(current.text());
        current = null;
        remaining = 0L;
        return true;
    }
    /** Successful speech owns progression; text fallback is retained only when no audio played. */
    public void speechEnd(boolean spokeAudio) {
        if (spokeAudio) {
            queue.clear();
            shortCarry = null;
            buffer.setLength(0);
            speechFallback = false;
        }
        if (!speechFallback && !spokeAudio && !currentIsAlert()) current = null;
        speechDriven = false;
    }

    /** Converts a failed TTS reply to the timed subtitle fallback. */
    public boolean speechFailure(long now, int speed, long minDwellMillis) {
        speechDriven = false;
        speechFallback = true;
        rememberTiming(speed, minDwellMillis);
        if (!currentIsAlert()) current = null;
        return advance(now, lastSpeed, lastMinimum);
    }

    /** Manual next works while paused; timed advancement remains paused. */
    public boolean next(long now, int speed, long minDwellMillis) {
        if (currentIsAlert()) {
            current = null;
            if (hasQueuedAlert()) advance(now, speed, minDwellMillis);
            else resumeInterrupted(now, speed, minDwellMillis);
            return true;
        }
        if (held || speechDriven) return false;
        current = null;
        remaining = 0L;
        if (paused) {
            Line next = null;
            for (var iterator = queue.iterator(); iterator.hasNext();) {
                Line candidate = iterator.next();
                if (candidate.alert()) { next = candidate; iterator.remove(); break; }
            }
            if (next == null) next = queue.pollFirst();
            if (next == null) return false;
            current = next;
            startedAt = now;
            remaining = dwell(next.text(), speed, minDwellMillis);
            lineTotal = remaining;
            return true;
        }
        return advance(now, speed, minDwellMillis);
    }

    /** Pauses timed subtitles and exposes pause state for TTS ownership as well. */
    public boolean togglePause(long now) {
        paused = !paused;
        if (!speechDriven && !screenPaused && paused && current != null && !current.alert()) {
            remaining = Math.max(0L, remaining - Math.max(0L, now - startedAt));
        } else if (!speechDriven && !screenPaused && !paused && current != null && !current.alert()) {
            startedAt = now;
        }
        return paused;
    }

    /**
     * Pauses non-TTS timed subtitles while a covering screen hides the HUD, and resumes smoothly
     * when the player returns. If the player stayed away too long or too many lines/replies piled up
     * (AFK), drops the stale ordinary lines instead of replaying a wall of old subtitles.
     *
     * @return true if stale ordinary lines were dropped due to AFK / backlog overflow
     */
    public boolean setScreenPaused(boolean covered, long now) {
        if (covered) {
            if (!screenPaused) {
                screenPaused = true;
                screenPausedAt = now;
                if (!speechDriven && !paused && !held && current != null && !current.alert()) {
                    remaining = Math.max(0L, remaining - Math.max(0L, now - startedAt));
                }
            }
            if (!speechDriven && hasBacklogOverflow(now)) {
                clearOrdinary();
                return true;
            }
            return false;
        }
        if (!screenPaused) return false;
        long pauseDuration = Math.max(0L, now - screenPausedAt);
        boolean overflow = !speechDriven && hasUnprotectedOrdinaryContent()
                && (pauseDuration > MAX_SCREEN_PAUSE_MS || exceedsBacklogCaps());
        screenPaused = false;
        screenPausedAt = 0L;
        if (overflow) {
            clearOrdinary();
        }
        if (!speechDriven && !paused && !held) {
            if (current != null && !current.alert()) startedAt = now;
            else if (current == null) advance(now, lastSpeed, lastMinimum);
        }
        return overflow;
    }

    /**
     * Drops queued and active unprotected non-alert timed lines (e.g. when already read in Chat or AFK-overflowed).
     * Protected replies (such as the first-meeting self-introduction) are always preserved so they finish speaking.
     */
    public void clearOrdinary() {
        if (current != null && !current.alert() && !isProtectedLine(current)) {
            current = null;
            remaining = 0L;
            lineTotal = 0L;
        }
        queue.removeIf(line -> !line.alert() && !isProtectedLine(line));
        if (shortCarry != null && !isProtectedLine(shortCarry)) shortCarry = null;
        if (interrupted != null && !isProtectedLine(interrupted)) {
            interrupted = null;
            interruptedRemaining = 0L;
            interruptedTotal = 0L;
        }
        if (!isProtectedReply(replyId)) {
            buffer.setLength(0);
            if (!speechDriven) streaming = false;
            long remainingProtected = lastProtectedReplyId();
            if (remainingProtected != 0L) replyId = remainingProtected;
        }
        pruneCompletedProtected();
    }

    private long lastProtectedReplyId() {
        long last = 0L;
        if (isProtectedLine(current)) last = current.replyId();
        if (isProtectedLine(interrupted)) last = interrupted.replyId();
        for (Line line : queue) if (isProtectedLine(line)) last = line.replyId();
        if (isProtectedLine(shortCarry)) last = shortCarry.replyId();
        return last;
    }

    private boolean isProtectedLine(Line line) {
        return line != null && !line.alert() && isProtectedReply(line.replyId());
    }

    private boolean hasUnprotectedOrdinaryContent() {
        if (current != null && !current.alert() && !isProtectedLine(current)) return true;
        if (shortCarry != null && !isProtectedLine(shortCarry)) return true;
        if (interrupted != null && !isProtectedLine(interrupted)) return true;
        if (buffer.length() > 0 && !isProtectedReply(replyId)) return true;
        for (Line line : queue) if (!line.alert() && !isProtectedLine(line)) return true;
        return false;
    }

    private int pendingUnprotectedOrdinaryLines() {
        int n = 0;
        if (current != null && !current.alert() && !isProtectedLine(current)) n++;
        for (Line line : queue) if (!line.alert() && !isProtectedLine(line)) n++;
        if (shortCarry != null && !isProtectedLine(shortCarry)) n++;
        if (interrupted != null && !isProtectedLine(interrupted)) n++;
        if (buffer.length() > 0 && !isProtectedReply(replyId)) n++;
        return n;
    }

    private int distinctPendingUnprotectedOrdinaryReplies() {
        java.util.HashSet<Long> ids = new java.util.HashSet<>();
        if (current != null && !current.alert() && current.replyId() != 0L && !isProtectedLine(current)) ids.add(current.replyId());
        for (Line line : queue) if (!line.alert() && line.replyId() != 0L && !isProtectedLine(line)) ids.add(line.replyId());
        if (shortCarry != null && shortCarry.replyId() != 0L && !isProtectedLine(shortCarry)) ids.add(shortCarry.replyId());
        if (interrupted != null && interrupted.replyId() != 0L && !isProtectedLine(interrupted)) ids.add(interrupted.replyId());
        if (buffer.length() > 0 && replyId != 0L && !isProtectedReply(replyId)) ids.add(replyId);
        return ids.size();
    }

    private boolean exceedsBacklogCaps() {
        return pendingUnprotectedOrdinaryLines() > MAX_SCREEN_RESUME_LINES
                || distinctPendingUnprotectedOrdinaryReplies() > MAX_SCREEN_RESUME_REPLIES;
    }

    private boolean hasBacklogOverflow(long now) {
        return hasUnprotectedOrdinaryContent() && (exceedsBacklogCaps()
                || (screenPaused && now - screenPausedAt > MAX_SCREEN_PAUSE_MS));
    }

    private void pruneCompletedProtected() {
        if (protectedReplies.isEmpty()) return;
        java.util.Set<Long> active = new java.util.HashSet<>();
        if (current != null && !current.alert()) active.add(current.replyId());
        for (Line line : queue) if (!line.alert()) active.add(line.replyId());
        if (shortCarry != null) active.add(shortCarry.replyId());
        if (interrupted != null) active.add(interrupted.replyId());
        if (replyId != 0L && (streaming || buffer.length() > 0)) active.add(replyId);
        protectedReplies.retainAll(active);
    }

    /** Holds ordinary replies; queued alerts remain eligible. No combat detector is implied. */
    public void hold(boolean value, long now) {
        held = value;
        if (value && current != null && !current.alert()) {
            if (!speechDriven && !paused) remaining = Math.max(0L, remaining - Math.max(0L, now - startedAt));
            queue.addFirst(current);
            current = null;
        } else if (!value && current == null && !speechDriven) {
            advance(now, lastSpeed, lastMinimum);
        }
    }

    /** A visible alert interrupts an ordinary line and resumes it afterwards. */
    public void alert(String text, long now, int speed, long minDwellMillis) {
        if (text == null || text.isBlank()) return;
        rememberTiming(speed, minDwellMillis);
        if (current != null && !current.alert()) {
            interrupted = current;
            interruptedRemaining = speechDriven ? 0L : paused ? remaining
                    : Math.max(0L, remaining - Math.max(0L, now - startedAt));
            interruptedTotal = lineTotal;
            current = null;
        }
        List<String> parts = splitLong(text.strip());
        for (int i = parts.size() - 1; i >= 0; i--) {
            queue.addFirst(new Line(replyId, nextIndex++, parts.get(i), true));
        }
        advance(now, lastSpeed, lastMinimum);
    }


    /**
     * True once reply {@code id} has been presented to the end: its text has ended, nothing of it is
     * on screen, queued, carried, buffered or interrupted, and no speech still owns it. A cleared or
     * replaced timeline belongs to another id and never qualifies.
     */
    public boolean presentedAll(long id) {
        return id != 0L && replyId == id && !streaming && !speechDriven && current == null
                && queue.isEmpty() && shortCarry == null && interrupted == null && buffer.length() == 0;
    }

    public Line current() { return current; }

    /** The line on screen and how far through its dwell it is, to carry over a rebuild ({@link #resumeAt}). */
    public record Position(Line line, long startedAt, long remaining, long lineTotal) { }

    public Position position() {
        return current == null || current.alert() ? null : new Position(current, startedAt, remaining, lineTotal);
    }

    /**
     * After the reply was rebuilt from its final text, goes back to the line that was on screen: the lines
     * before it are dropped as already shown, and that line keeps its number and its place in the dwell, so
     * the subtitle carries on instead of typing the reply out again from its first sentence. Nothing changes
     * when the line is not in the rebuilt reply, or while speech drives the lines. True when it resumed.
     */
    public boolean resumeAt(Position was) {
        if (was == null || was.line() == null || speechDriven || currentIsAlert()) return false;
        String text = was.line().text().strip();
        List<Line> lines = new ArrayList<>();
        if (current != null) lines.add(current);
        lines.addAll(queue);
        int at = -1;
        for (int i = 0; i < lines.size(); i++) {
            Line line = lines.get(i);
            if (line.alert()) break;
            if (line.text().strip().equals(text)) { at = i; break; }
        }
        if (at < 0) return false;
        Line found = lines.get(at);
        // The rebuilt lines are numbered from 0 again; the one on screen keeps its number, the rest follow it.
        List<Line> rest = new ArrayList<>();
        int index = was.line().index();
        for (int i = at + 1; i < lines.size(); i++) {
            Line line = lines.get(i);
            rest.add(line.alert() ? line : new Line(line.replyId(), ++index, line.text(), false));
        }
        queue.clear();
        queue.addAll(rest);
        if (shortCarry != null) shortCarry = new Line(shortCarry.replyId(), ++index, shortCarry.text(), false);
        nextIndex = Math.max(nextIndex, index + 1);
        current = new Line(found.replyId(), was.line().index(), found.text(), false);
        startedAt = was.startedAt();
        remaining = was.remaining();
        lineTotal = was.lineTotal();
        return true;
    }

    /**
     * How much of the current line's time is left, 1.0 down to 0.0, for the subtitle's draining bar:
     * it empties as the line's dwell runs out and the next line takes its place. Ordinary lines hold still while paused or held;
     * alerts keep their own timer. A speech-owned ordinary reply stays full because its audio duration is unknown; 0 when nothing is showing.
     */
    public double remainingFraction(long now) {
        if (current == null) return 0.0;
        if ((speechDriven && !current.alert()) || lineTotal <= 0L) return 1.0;
        boolean frozen = !current.alert() && (held || paused || screenPaused);
        long left = frozen ? remaining : Math.max(0L, remaining - Math.max(0L, now - startedAt));
        return Math.max(0.0, Math.min(1.0, (double) left / lineTotal));
    }

    /** True while the reply's text is still arriving, so the sentence count is not final. */
    public boolean streaming() { return streaming; }
    public boolean paused() { return paused; }
    public boolean screenPaused() { return screenPaused; }
    public boolean held() { return held; }
    public boolean speechDriven() { return speechDriven; }
    boolean speechFallback() { return speechFallback; }
    void markSpeechFallback() { speechFallback = true; }
    public boolean alerting() { return currentIsAlert(); }
    public int queuedCount() {
        int queued = queue.size() + (shortCarry == null ? 0 : 1);
        // Speech callbacks select a sentence before its completion consumes the generated queue entry.
        // Do not count that currently displayed entry twice in the subtitle's total.
        if (speechDriven && current != null && !current.alert() && !queue.isEmpty()
                && queue.peekFirst().index() == current.index()) queued--;
        return Math.max(0, queued);
    }

    public void clear() {
        queue.clear();
        protectedReplies.clear();
        buffer.setLength(0);
        current = null;
        shortCarry = null;
        interrupted = null;
        interruptedRemaining = 0L;
        replyId = 0L;
        nextIndex = 0;
        streaming = false;
        speechDriven = false;
        speechFallback = false;
        paused = false;
        screenPaused = false;
        screenPausedAt = 0L;
        held = false;
        remaining = 0L;
        lineTotal = 0L;
        interruptedTotal = 0L;
    }


    private boolean currentIsAlert() { return current != null && current.alert(); }

    private boolean advance(long now, int speed, long minDwellMillis) {
        boolean blocked = held || paused || screenPaused || speechDriven;
        if (currentIsAlert() || (blocked && !hasQueuedAlert())) return false;
        if (current != null && !current.alert() && !blocked
                && now - startedAt < remaining) return false;
        Line next = null;
        if (blocked) {
            for (var iterator = queue.iterator(); iterator.hasNext();) {
                Line candidate = iterator.next();
                if (candidate.alert()) { next = candidate; iterator.remove(); break; }
            }
        } else {
            next = queue.pollFirst();
        }
        if (next == null) {
            if (current != null && !current.alert()) current = null;
            pruneCompletedProtected();
            return false;
        }
        current = next;
        startedAt = now;
        remaining = next.alert() ? dwell(next.text(), speed, minDwellMillis)
                : dwell(next.text(), speed, minDwellMillis);
        lineTotal = remaining;
        pruneCompletedProtected();
        return true;
    }

    private void resumeInterrupted(long now, int speed, long minDwellMillis) {
        if (interrupted == null) {
            // A TTS reply may be between clips when an alert arrives. Its queued text
            // is not the playback owner; wait for the next real sentence callback.
            if (!speechDriven) advance(now, speed, minDwellMillis);
            return;
        }
        Line resume = interrupted;
        interrupted = null;
        if (held) {
            queue.addFirst(resume);
            return;
        }
        current = resume;
        remaining = Math.max(0L, interruptedRemaining);
        lineTotal = Math.max(remaining, interruptedTotal);
        startedAt = now;
    }


    private boolean hasQueuedAlert() {
        for (Line line : queue) if (line.alert()) return true;
        return false;
    }

    private void rememberTiming(int speed, long minimum) {
        lastSpeed = Math.max(4, Math.min(16, speed));
        lastMinimum = Math.max(0L, minimum);
    }

    private static long dwell(String text, int speed, long minimum) {
        return dwellMillis(text.codePointCount(0, text.length()), speed, minimum);
    }

    /** How long a sentence of {@code points} code points stays up; the settings page quotes this. */
    public static long dwellMillis(int points, int speed, long minimum) {
        int cps = Math.max(4, Math.min(16, speed));
        return Math.max(Math.max(0L, minimum), (long) Math.ceil(Math.max(0, points) * 1000.0 / cps) + 600L);
    }

    private void queueSentence(String sentence, boolean force) {
        String trimmed = sentence.strip();
        if (trimmed.isEmpty()) return;
        Line line = new Line(replyId, nextIndex++, trimmed, false);
        if (shortCarry != null) {
            if (codePoints(shortCarry.text()) < MIN_MERGE_CODEPOINTS) {
                line = new Line(replyId, line.index(), shortCarry.text() + line.text(), false);
            } else queueBounded(shortCarry);
            shortCarry = null;
        }
        if (!force && codePoints(line.text()) < MIN_MERGE_CODEPOINTS) shortCarry = line;
        else queueBounded(line);
    }

    private void queueSpeechSentence(String clip) {
        String trimmed = clip.strip();
        if (trimmed.isEmpty()) return;
        queueBounded(new Line(replyId, nextIndex++, trimmed, false));
    }

    private void queueBounded(Line line) {
        if (queue.size() < MAX_QUEUED_LINES) {
            queue.addLast(line);
            return;
        }
        // Preserve the complete reply when the sentence-count cap is reached by coalescing its tail.
        Line tail = queue.peekLast();
        if (tail != null && !tail.alert() && !line.alert()) {
            queue.removeLast();
            queue.addLast(new Line(tail.replyId(), tail.index(), tail.text() + line.text(), false));
        }
    }

    /** Reuses generated sentence positions when TTS reports text already queued from the model stream. */
    private int speechLineIndex(String spoken) {
        int skipped = 0;
        for (Line queued : queue) {
            if (queued.alert()) break;
            if (queued.text().equals(spoken) || queued.text().startsWith(spoken) || spoken.startsWith(queued.text())) {
                for (int i = 0; i < skipped; i++) queue.removeFirst();
                return queued.index();
            }
            skipped++;
        }
        if (queue.isEmpty() && buffer.length() > 0) {
            stripExpressionTags(buffer);
            int lead = 0;
            while (lead < buffer.length() && Character.isWhitespace(buffer.charAt(lead))) lead++;
            if (buffer.substring(lead).startsWith(spoken)) {
                buffer.delete(0, lead + spoken.length());
            }
        }
        return nextIndex++;
    }

    /** Removes only text whose real TTS clip completed, leaving an honest fallback suffix. */
    private void consumeQueuedPrefix(String spoken) {
        String rest = spoken;
        while (!rest.isEmpty() && !queue.isEmpty()) {
            Line first = queue.peekFirst();
            if (first.alert()) return;
            String queued = first.text();
            if (rest.startsWith(queued)) {
                queue.removeFirst();
                rest = rest.substring(queued.length()).stripLeading();
            } else if (queued.startsWith(rest)) {
                queue.removeFirst();
                String tail = queued.substring(rest.length()).stripLeading();
                if (!tail.isEmpty()) queue.addFirst(new Line(first.replyId(), first.index(), tail, false));
                return;
            } else {
                return;
            }
        }
    }

    /** A terminator and any closing quotation/bracket remain together across chunks. */
    private List<String> extract(boolean flush) {
        List<String> out = new ArrayList<>();
        int start = 0;
        for (int i = 0; i < buffer.length();) {
            int cp = buffer.codePointAt(i);
            int end = i + Character.charCount(cp);
            if (cp <= Character.MAX_VALUE && TERMINATORS.indexOf((char) cp) >= 0) {
                while (end < buffer.length()) {
                    int close = buffer.codePointAt(end);
                    if (close > Character.MAX_VALUE || CLOSERS.indexOf((char) close) < 0) break;
                    end += Character.charCount(close);
                }
                if (end == buffer.length() && !flush) break;
                out.addAll(splitLong(buffer.substring(start, end)));
                start = end;
                i = end;
            } else i = end;
        }
        if (flush && start < buffer.length()) {
            out.addAll(splitLong(buffer.substring(start)));
            start = buffer.length();
        }
        if (start > 0) buffer.delete(0, start);
        return out;
    }

    /**
     * Pages of at most {@link #MAX_SENTENCE_CODEPOINTS}, as many as needed and of about even length, each cut
     * after punctuation near its even length when there is some, so no page is left with two or three
     * characters. Package-private for tests.
     */
    static List<String> splitLong(String value) {
        List<String> out = new ArrayList<>();
        String rest = value.strip();
        while (codePoints(rest) > MAX_SENTENCE_CODEPOINTS) {
            int total = codePoints(rest);
            int pages = (total + MAX_SENTENCE_CODEPOINTS - 1) / MAX_SENTENCE_CODEPOINTS;
            int even = (total + pages - 1) / pages;
            int hard = offsetByCodePoints(rest, MAX_SENTENCE_CODEPOINTS);
            int from = offsetByCodePoints(rest, Math.max(1, even * 2 / 3));
            int to = offsetByCodePoints(rest, Math.min(MAX_SENTENCE_CODEPOINTS, even + even / 4));
            int cut = lastSoftBreak(rest, from, to);
            if (cut <= 0) cut = lastSoftBreak(rest, from, hard);
            if (cut <= 0) cut = offsetByCodePoints(rest, even);
            out.add(rest.substring(0, cut).strip());
            rest = rest.substring(cut).stripLeading();
        }
        if (!rest.isEmpty()) out.add(rest);
        return out;
    }

    private static int lastSoftBreak(String text, int from, int to) {
        int result = -1;
        for (int i = from; i < to;) {
            int cp = text.codePointAt(i);
            int next = i + Character.charCount(cp);
            if (Character.isWhitespace(cp) || cp == '，' || cp == ',' || cp == '、' || cp == '：' || cp == ':'
                    || (cp == '—' && (next >= text.length() || text.charAt(next) != '—'))) result = next;
            i = next;
        }
        return result;
    }

    private static int offsetByCodePoints(String text, int count) {
        return text.offsetByCodePoints(0, Math.min(count, codePoints(text)));
    }
    private static int codePoints(String text) { return text.codePointCount(0, text.length()); }

    // ---- speech clip splitting (shared with ReplySpeech, pure & server/headless-safe) ----

    private List<String> extractSpeech(boolean flush) {
        stripExpressionTags(buffer);
        List<String> out = new ArrayList<>();
        while (buffer.length() > 0) {
            if (!flush && speechSafeCutLimit(buffer) <= SPEECH_MAX_SENTENCE + SPEECH_CUT_GRACE) break;
            String cut = cutSpeechSentence(buffer, false);
            if (cut == null) break;
            out.add(cut);
        }
        if (flush && buffer.length() > 0) {
            String tail = cutSpeechSentence(buffer, true);
            if (tail != null) out.add(tail);
        }
        return out;
    }

    /**
     * Splits a reply into the exact clips spoken by {@code ReplySpeech}, keeping pure string logic free of
     * client/audio dependencies so {@code HudSentenceTimeline} and {@code ReplySpeech} never drift apart.
     */
    public static List<String> splitSpeechSentences(String text) {
        List<String> clips = new ArrayList<>();
        if (text == null || text.isBlank()) return clips;
        StringBuilder hold = prepareSpeechBuffer(text);
        String sentence;
        while ((sentence = cutSpeechSentence(hold, false)) != null) {
            if (!sentence.isBlank()) clips.add(sentence);
        }
        String tail = cutSpeechSentence(hold, true);
        if (tail != null && !tail.isBlank()) clips.add(tail);
        return clips;
    }

    public static StringBuilder prepareSpeechBuffer(String text) {
        String cleaned = com.minesystem.chat.ReplySanitizer.clean(text);
        StringBuilder hold = new StringBuilder(cleaned);
        boolean leadingTag = hasLeadingExpressionTag(hold);
        stripExpressionTags(hold);
        if (leadingTag) {
            int ws = 0;
            while (ws < hold.length() && Character.isWhitespace(hold.charAt(ws))) ws++;
            if (ws > 0) hold.delete(0, ws);
        }
        return hold;
    }

    private static boolean hasLeadingExpressionTag(StringBuilder hold) {
        if (hold.length() == 0 || hold.charAt(0) != '[') return false;
        int end = hold.indexOf("]");
        return end > 0 && hold.substring(0, end + 1).matches("\\[\\s*[eE]\\s*:[^\\]]*\\]");
    }

    public static String cutSpeechSentence(StringBuilder hold, boolean flush) {
        int length = hold.length();
        if (length == 0) return null;
        int limit = speechSafeCutLimit(hold);
        if (flush) return takeSpeech(hold, Math.min(length, limit));

        int shortest = -1;
        for (int i = 0; i < length; i++) {
            if (!isSpeechTerminator(hold.charAt(i))) continue;
            int end = i + 1;
            while (end < length && isSpeechCloser(hold.charAt(end))) end++;
            if (end > SPEECH_MAX_SENTENCE || end > limit) break;
            if (end < SPEECH_MIN_SENTENCE) {
                shortest = end;
                continue;
            }
            return takeSpeech(hold, end);
        }

        int soft = lastSpeechSoftSeparator(hold, SPEECH_MIN_SENTENCE, Math.min(SPEECH_MAX_SENTENCE, limit));
        if (soft > SPEECH_MIN_SENTENCE) return takeSpeech(hold, soft);

        int late = lastSpeechBreak(hold, SPEECH_MAX_SENTENCE, Math.min(SPEECH_MAX_SENTENCE + SPEECH_CUT_GRACE, limit));
        if (late > SPEECH_MAX_SENTENCE) return takeSpeech(hold, late);

        int end = Math.min(SPEECH_MAX_SENTENCE, limit);
        if (end <= 0 || length <= end) return null;
        if (shortest > 0) return takeSpeech(hold, shortest);
        if (end > 1 && Character.isHighSurrogate(hold.charAt(end - 1))
                && Character.isLowSurrogate(hold.charAt(end))) {
            end--;
        }
        return takeSpeech(hold, end);
    }

    public static void stripExpressionTags(StringBuilder hold) {
        int start = hold.indexOf("[");
        while (start >= 0) {
            int end = hold.indexOf("]", start);
            if (end < 0) return;
            String tag = hold.substring(start, end + 1);
            if (tag.matches("\\[\\s*[eE]\\s*:[^\\]]*\\]")) {
                hold.delete(start, end + 1);
                start = hold.indexOf("[", start);
            } else {
                start = hold.indexOf("[", end);
            }
        }
    }

    private static int speechSafeCutLimit(StringBuilder hold) {
        int lastOpen = hold.lastIndexOf("[");
        if (lastOpen < 0) return hold.length();
        int lastClose = hold.lastIndexOf("]");
        if (lastClose > lastOpen) return hold.length();
        return lastOpen;
    }

    private static boolean isSpeechTerminator(char c) {
        return c == '。' || c == '！' || c == '？' || c == '!' || c == '?'
                || c == '…' || c == '；' || c == ';' || c == '\n';
    }

    private static boolean isSpeechCloser(char c) {
        return c == '”' || c == '’' || c == '」' || c == '』' || c == '）' || c == ')'
                || c == '》' || c == '〉' || c == '】' || c == '〕' || c == '"' || c == '\'';
    }

    private static boolean isSpeechSoftSeparator(char c) {
        return c == '，' || c == ',' || c == '、' || c == '：' || c == ':' || c == ' ';
    }

    private static int lastSpeechSoftSeparator(CharSequence text, int from, int to) {
        for (int i = Math.min(to, text.length()) - 1; i > from; i--) {
            if (isSpeechSoftSeparator(text.charAt(i))) return i + 1;
        }
        return -1;
    }

    private static int lastSpeechBreak(CharSequence text, int from, int to) {
        int length = Math.min(text.length(), to);
        int best = -1;
        for (int i = from; i < length; i++) {
            char c = text.charAt(i);
            if (isSpeechSoftSeparator(c)) {
                best = i + 1;
                continue;
            }
            if (!isSpeechTerminator(c)) continue;
            int end = i + 1;
            while (end < text.length() && isSpeechCloser(text.charAt(end))) end++;
            if (end <= to) best = end;
        }
        return best;
    }

    private static String takeSpeech(StringBuilder hold, int count) {
        String cut = hold.substring(0, count);
        hold.delete(0, count);
        return cut;
    }
}
