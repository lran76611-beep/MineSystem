package com.minesystem.voice;

/**
 * Energy-gated speech segmentation for the always-on microphone: feeds one
 * loudness decision per fixed-size frame and answers when capture should start
 * and end. Pure state machine, no audio I/O, so the timing policy is testable
 * without a microphone.
 *
 * <p>Speech starts after {@code startFrames} consecutive loud frames (a burst
 * shorter than that is a click, not a word) and ends after {@code silenceFrames}
 * consecutive quiet ones (the pause between words must not cut a sentence).
 * The caller owns duration limits and minimum-length filtering.
 */
public class VoiceActivityDetector {

    /** The transition one frame produced. */
    public enum Event {
        NONE, START, END
    }

    private final int startFrames;
    private final int silenceFrames;
    private int loudRun;
    private int quietRun;
    private boolean capturing;

    public VoiceActivityDetector(int startFrames, int silenceFrames) {
        this.startFrames = Math.max(1, startFrames);
        this.silenceFrames = Math.max(1, silenceFrames);
    }

    public boolean capturing() {
        return capturing;
    }

    /**
     * Feeds one frame.
     *
     * @param loud true when the frame's energy is above the trigger threshold
     * @return the transition this frame produced, never null
     */
    public Event feed(boolean loud) {
        if (!capturing) {
            loudRun = loud ? loudRun + 1 : 0;
            if (loudRun >= startFrames) {
                capturing = true;
                quietRun = 0;
                return Event.START;
            }
            return Event.NONE;
        }
        quietRun = loud ? 0 : quietRun + 1;
        if (quietRun >= silenceFrames) {
            capturing = false;
            loudRun = 0;
            return Event.END;
        }
        return Event.NONE;
    }

    /** Drops the current segment without an END event (max length hit, playback gate). */
    public void reset() {
        capturing = false;
        loudRun = 0;
        quietRun = 0;
    }

    /** Frame count for a duration in milliseconds, rounded up. */
    public static int frames(int ms, int frameMs) {
        return Math.max(1, (ms + frameMs - 1) / frameMs);
    }
}
