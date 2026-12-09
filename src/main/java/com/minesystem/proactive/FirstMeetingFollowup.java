package com.minesystem.proactive;

import java.util.Objects;

/**
 * Session-only handoff from a completed greeting to its separate situation message.
 * Tickets stop delayed voice callbacks from reviving work after a slot/persona change;
 * retries keep only the follow-up pending, never the already delivered greeting.
 */
final class FirstMeetingFollowup {
    private Object binding;
    private String personaId;
    private long generation;
    private boolean ready;
    private boolean sending;

    synchronized long start(Object binding, String personaId) {
        reset();
        this.binding = Objects.requireNonNull(binding);
        this.personaId = personaId;
        return generation;
    }

    synchronized boolean isCurrent(long ticket) {
        return binding != null && ticket == generation;
    }

    synchronized void greetingCompleted(long ticket) {
        if (isCurrent(ticket)) ready = true;
    }

    synchronized boolean pending(Object binding, String personaId) {
        if (this.binding != null && (!Objects.equals(this.binding, binding) || !Objects.equals(this.personaId, personaId))) {
            reset();
        }
        return ready && !sending;
    }

    synchronized long ticket() {
        return generation;
    }

    synchronized boolean beginSituation(long ticket) {
        if (!isCurrent(ticket) || !ready || sending) return false;
        sending = true;
        return true;
    }

    synchronized void situationFailed(long ticket) {
        if (isCurrent(ticket)) sending = false;
    }

    synchronized void finish(long ticket) {
        if (isCurrent(ticket)) reset();
    }

    synchronized void reset() {
        generation++;
        binding = null;
        personaId = null;
        ready = false;
        sending = false;
    }
}
