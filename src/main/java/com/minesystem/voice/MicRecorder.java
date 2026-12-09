package com.minesystem.voice;

import com.mojang.logging.LogUtils;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import org.slf4j.Logger;

import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.DataLine;
import javax.sound.sampled.Mixer;
import javax.sound.sampled.TargetDataLine;
import java.io.ByteArrayOutputStream;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.function.BooleanSupplier;
import java.util.function.IntConsumer;

/**
 * Microphone capture via {@code javax.sound.sampled} (JDK, no extra dependency).
 *
 * <p>The portrait the rest of the voice pipeline speaks is 16 kHz mono 16-bit
 * PCM, but plenty of microphones (headsets, Bluetooth, virtual devices) do not
 * open a line in that exact format - on such hardware the capture failed with
 * "line with format ... not supported" and every input mode was dead. Capture
 * therefore opens the first format the device actually supports (16k mono
 * preferred, then common stereo/rate combinations) and converts the stream:
 * channels are averaged down and the result resampled to 16 kHz mono by linear
 * interpolation. Everything downstream - the energy VAD, the WAV wrapping, the
 * transcription endpoints - sees the same 16 kHz mono bytes regardless.
 *
 * <p>Two capture modes share this class. Push-to-talk ({@link #record}) opens
 * the line for a fixed window. Always-on listening ({@link #startListening})
 * keeps the line open and segments speech by energy: a few loud frames start a
 * segment, enough quiet frames end it, and everything before the first loud
 * frame is kept from a rolling pre-roll buffer so the first word is not
 * clipped. Segments are dropped while the gate (playback) says the speaker
 * would only hear the companion's own voice.
 */
@OnlyIn(Dist.CLIENT)
public final class MicRecorder {

    private static final Logger LOGGER = LogUtils.getLogger();

    /** 16 kHz, 16-bit, mono, signed, little-endian — what the pipeline consumes. */
    public static final AudioFormat FORMAT =
            new AudioFormat(16_000f, 16, 1, true, false);

    /** Detection runs on 20 ms frames: 320 samples, small enough to catch word starts. */
    static final int FRAME_MS = 20;
    static final int FRAME_BYTES = 640;

    /** Capture formats, most preferred first; the first one the device opens wins. */
    private static final AudioFormat[] CAPTURE_CANDIDATES = {
            FORMAT,
            format(16_000, 2),
            format(48_000, 1), format(48_000, 2),
            format(44_100, 1), format(44_100, 2),
            format(24_000, 1), format(24_000, 2),
            format(96_000, 1), format(96_000, 2),
            format(22_050, 1), format(22_050, 2),
    };

    private static AudioFormat format(int rate, int channels) {
        return new AudioFormat(rate, 16, channels, true, false);
    }

    /** Tunables of the always-on segmentation, from the audio page's listen section. */
    public record ListenParams(int silenceMs, int minSpeechMs, int energyThreshold,
                               int preRollMs, int maxSeconds) {
    }

    /** Receives one finished utterance as WAV bytes, on the listen thread. */
    public interface SegmentListener {
        void onSegment(byte[] wav);
    }

    private volatile boolean recording;
    private TargetDataLine line;

    private volatile boolean listening;
    private volatile boolean capturingSpeech;
    private TargetDataLine listenLine;

    private volatile boolean metering;
    private TargetDataLine meterLine;
    private Thread meterThread;
    private Thread listenThread;

    public boolean isRecording() {
        return recording;
    }

    public boolean isListening() {
        return listening;
    }

    /** True while a speech segment is being captured (for the "listening" HUD hint). */
    public boolean isCapturingSpeech() {
        return capturingSpeech;
    }

    /**
     * Opens a capture line in the first format the device supports. The plain
     * default-device route is tried first, and then every mixer explicitly:
     * third-party {@code javax.sound} providers on the classpath can poison the
     * default routing (every format refused at once), while the JDK's own
     * capture mixers are perfectly healthy - seen in production.
     *
     * @return the opened, started line, or null when no format works
     */
    private TargetDataLine openCaptureLine() {
        TargetDataLine viaDefault = tryFormats(null);
        if (viaDefault != null) return viaDefault;
        for (Mixer.Info info : AudioSystem.getMixerInfo()) {
            TargetDataLine viaMixer = tryFormats(AudioSystem.getMixer(info));
            if (viaMixer != null) {
                LOGGER.info("[minesystem] capture via mixer '{}'", info.getName());
                return viaMixer;
            }
        }
        LOGGER.warn("[minesystem] no usable microphone format on any mixer ({} known)",
                AudioSystem.getMixerInfo().length);
        return null;
    }

    /**
     * Tries every capture format on one mixer (or the default routing when
     * null). A line that was handed out but failed to open is closed before the
     * next attempt - an abandoned handle can hold the device and turn the rest
     * of the sweep into cascading failures.
     */
    private TargetDataLine tryFormats(Mixer mixer) {
        for (AudioFormat candidate : CAPTURE_CANDIDATES) {
            DataLine.Info info = new DataLine.Info(TargetDataLine.class, candidate);
            try {
                TargetDataLine target = mixer == null
                        ? (TargetDataLine) AudioSystem.getLine(info)
                        : (TargetDataLine) mixer.getLine(info);
                try {
                    if (!target.isOpen() && !(mixer == null ? AudioSystem.isLineSupported(info) : mixer.isLineSupported(info))) {
                        target.close();
                        continue;
                    }
                    target.open(candidate);
                    target.start();
                    return target;
                } catch (Exception e) {
                    LOGGER.debug("[minesystem] microphone refused {} : {}", candidate, e.toString());
                    try {
                        target.close();
                    } catch (Exception ignored) {
                        // Best effort; the sweep continues on the next format.
                    }
                }
            } catch (Throwable t) {
                LOGGER.debug("[minesystem] microphone line probe failed: {}", t.toString());
            }
        }
        return null;
    }

    /**
     * Records for at most {@code maxSeconds}, or until {@link #stop()}.
     *
     * @return WAV bytes at 16 kHz mono, or null when no capture line could be opened.
     */
    public byte[] record(int maxSeconds) {
        if (metering || listening) return null;
        TargetDataLine target = openCaptureLine();
        if (target == null) return null;
        try {
            line = target;
            recording = true;
            ByteArrayOutputStream pcm = new ByteArrayOutputStream();
            byte[] buffer = new byte[4096];
            long deadline = System.currentTimeMillis() + maxSeconds * 1000L;
            while (recording && System.currentTimeMillis() < deadline) {
                int read = target.read(buffer, 0, buffer.length);
                if (read > 0) pcm.write(buffer, 0, read);
            }
            target.stop();
            recording = false;
            byte[] mono16k = toMono16k(pcm.toByteArray(), target.getFormat());
            if (mono16k.length == 0) return null;
            return wav(mono16k);
        } catch (Exception e) {
            recording = false;
            LOGGER.warn("[minesystem] microphone capture failed: {}", e.toString());
            return null;
        } finally {
            line = null;
            try {
                target.close();
            } catch (Exception ignored) {
                // Already stopping; closing twice is harmless.
            }
        }
    }

    /** Starts a microphone-only RMS meter. It never creates audio segments or invokes ASR. */
    public synchronized boolean startLevelMeter(IntConsumer listener) {
        if (listener == null || metering || listening || recording) return false;
        metering = true;
        meterThread = new Thread(() -> {
            TargetDataLine target = null;
            try {
                target = openCaptureLine();
                synchronized (MicRecorder.this) {
                    if (!metering) {
                        if (target != null) target.close();
                        return;
                    }
                    meterLine = target;
                }
                if (target == null) return;
                byte[] frame = new byte[2048];
                while (metering) {
                    int count = target.read(frame, 0, frame.length);
                    if (count > 0 && metering) listener.accept(rms(frame, count));
                }
            } catch (Throwable t) {
                LOGGER.debug("[minesystem] microphone level test ended: {}", t.toString());
            } finally {
                synchronized (MicRecorder.this) {
                    metering = false;
                    meterLine = null;
                    meterThread = null;
                }
                if (target != null) {
                    try {
                        target.stop();
                        target.close();
                    } catch (Exception ignored) {
                        // The input line may already have been closed by stopLevelMeter().
                    }
                }
            }
        }, "Aisys-MicLevelTest");
        meterThread.setDaemon(true);
        meterThread.start();
        return true;
    }

    /** Stops and releases a user-requested microphone level test. */
    public synchronized void stopLevelMeter() {
        metering = false;
        TargetDataLine target = meterLine;
        Thread thread = meterThread;
        meterLine = null;
        if (target != null) {
            try {
                target.stop();
                target.close();
            } catch (Exception ignored) {
                // Best-effort release; the meter thread also checks the flag.
            }
        }
        if (thread != null && thread != Thread.currentThread()) {
            try {
                thread.join(1000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    public boolean isMetering() {
        return metering;
    }

    /**
     * Opens the microphone continuously and hands finished speech segments to
     * {@code listener}. Does nothing when already listening or when no capture
     * line can be opened.
     *
     * @param gate called before every frame; while it returns false (playback
     *             is audible) detection pauses and any open segment is dropped,
     *             so the companion never transcribes its own voice
     */
    public synchronized void startListening(ListenParams params, BooleanSupplier gate,
                                            SegmentListener listener) {
        if (listening) return;
        TargetDataLine target = openCaptureLine();
        if (target == null) return;
        listenLine = target;
        listening = true;
        listenThread = new Thread(() -> listenLoop(target, target.getFormat(), params, gate, listener),
                "Aisys-VoiceListen");
        listenThread.setDaemon(true);
        listenThread.start();
    }

    public synchronized void stopListening() {
        listening = false;
        capturingSpeech = false;
        Thread thread = listenThread;
        listenThread = null;
        TargetDataLine target = listenLine;
        listenLine = null;
        if (target != null) {
            try {
                target.stop();
                target.close();
            } catch (Exception ignored) {
                // The listen thread also notices the flag; this is best-effort.
            }
        }
        if (thread != null) {
            try {
                thread.join(1000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private void listenLoop(TargetDataLine source, AudioFormat srcFormat, ListenParams params,
                            BooleanSupplier gate, SegmentListener listener) {
        VoiceActivityDetector detector = new VoiceActivityDetector(
                VoiceActivityDetector.frames(60, FRAME_MS),
                VoiceActivityDetector.frames(params.silenceMs(), FRAME_MS));
        int preRollFrames = VoiceActivityDetector.frames(params.preRollMs(), FRAME_MS);
        ArrayDeque<byte[]> preRoll = new ArrayDeque<>(preRollFrames + 1);
        ByteArrayOutputStream segment = new ByteArrayOutputStream();
        long capturedMs = 0;
        Resampler resampler = new Resampler((int) srcFormat.getSampleRate());
        byte[] chunk = new byte[4096];
        short[] pending = new short[0];

        while (listening) {
            int read = source.read(chunk, 0, chunk.length);
            if (read <= 0) continue;

            boolean open = gate.getAsBoolean();
            if (!open) {
                if (detector.capturing()) {
                    detector.reset();
                    segment.reset();
                    capturedMs = 0;
                    capturingSpeech = false;
                }
                resampler.discard();
                continue;
            }

            resampler.add(chunk, read, srcFormat.getChannels());
            short[] fresh;
            while ((fresh = resampler.take()) != null) {
                pending = concat(pending, fresh);
                while (pending.length >= FRAME_BYTES / 2) {
                    byte[] frame = samplesToBytes(pending, 0, FRAME_BYTES / 2);
                    int rest = pending.length - FRAME_BYTES / 2;
                    short[] carried = new short[rest];
                    System.arraycopy(pending, FRAME_BYTES / 2, carried, 0, rest);
                    pending = carried;

                    boolean loud = rms(frame, frame.length) >= params.energyThreshold();
                    VoiceActivityDetector.Event event = detector.feed(loud);
                    if (event == VoiceActivityDetector.Event.START) {
                        segment.reset();
                        for (byte[] held : preRoll) segment.write(held, 0, held.length);
                        segment.write(frame, 0, frame.length);
                        capturedMs = params.preRollMs() + FRAME_MS;
                        capturingSpeech = true;
                    } else if (detector.capturing()) {
                        segment.write(frame, 0, frame.length);
                        capturedMs += FRAME_MS;
                        if (capturedMs >= params.maxSeconds() * 1000L) {
                            detector.reset();
                            finish(segment, capturedMs, params, listener);
                        }
                    } else if (event == VoiceActivityDetector.Event.END) {
                        finish(segment, capturedMs, params, listener);
                    }

                    preRoll.addLast(frame);
                    while (preRoll.size() > preRollFrames) preRoll.removeFirst();
                }
            }
        }
        capturingSpeech = false;
    }

    /** Delivers the segment when it is long enough to be speech, then clears the buffer. */
    private void finish(ByteArrayOutputStream segment, long capturedMs,
                        ListenParams params, SegmentListener listener) {
        capturingSpeech = false;
        byte[] pcm = segment.toByteArray();
        segment.reset();
        if (capturedMs < params.minSpeechMs()) return;
        try {
            listener.onSegment(wav(pcm));
        } catch (Exception e) {
            LOGGER.warn("[minesystem] segment handling failed: {}", e.toString());
        }
    }

    private static short[] concat(short[] head, short[] tail) {
        short[] out = new short[head.length + tail.length];
        System.arraycopy(head, 0, out, 0, head.length);
        System.arraycopy(tail, 0, out, head.length, tail.length);
        return out;
    }

    /** 16-bit LE samples in [from, from+count) as little-endian bytes. */
    static byte[] samplesToBytes(short[] samples, int from, int count) {
        byte[] out = new byte[count * 2];
        for (int i = 0; i < count; i++) {
            out[i * 2] = (byte) (samples[from + i] & 0xFF);
            out[i * 2 + 1] = (byte) ((samples[from + i] >> 8) & 0xFF);
        }
        return out;
    }

    /** RMS energy of 16-bit little-endian samples in [from, from+len). */
    static int rms(byte[] pcm, int len) {
        if (len < 2) return 0;
        long sum = 0;
        int samples = len / 2;
        for (int i = 0; i + 1 < len; i += 2) {
            int sample = (short) ((pcm[i] & 0xFF) | (pcm[i + 1] << 8));
            sum += (long) sample * sample;
        }
        return (int) Math.sqrt(sum / Math.max(1, samples));
    }

    /** Downmixes raw interleaved capture PCM to 16 kHz mono bytes, for whole-buffer capture. */
    static byte[] toMono16k(byte[] raw, AudioFormat src) {
        Resampler resampler = new Resampler((int) src.getSampleRate());
        resampler.add(raw, raw.length, src.getChannels());
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        short[] part;
        while ((part = resampler.take()) != null) {
            out.write(samplesToBytes(part, 0, part.length), 0, part.length * 2);
        }
        return out.toByteArray();
    }

    /**
     * Streaming channel-downmix plus linear resampler to 16 kHz mono. Feed it
     * raw interleaved capture bytes; it hands back 16 kHz mono samples as the
     * fractional read cursor allows. The cursor survives across takes, so chunk
     * boundaries do not distort the stream.
     */
    static final class Resampler {
        private final double ratio;   // source samples per output sample
        private short[] buf = new short[8192];
        private int len = 0;
        private double cursor = 0;    // read position in source samples

        Resampler(int srcRate) {
            this.ratio = Math.max(1.0 / 64, srcRate / 16_000.0);
        }

        synchronized void add(byte[] pcm, int byteLen, int channels) {
            int frames = byteLen / (2 * Math.max(1, channels));
            if (frames <= 0) return;
            ensure(len + frames);
            for (int i = 0; i < frames; i++) {
                int sum = 0;
                for (int c = 0; c < channels; c++) {
                    int at = (i * channels + c) * 2;
                    sum += (short) ((pcm[at] & 0xFF) | (pcm[at + 1] << 8));
                }
                buf[len++] = (short) (sum / channels);
            }
        }

        synchronized void discard() {
            dropConsumed();
            len = 0;
            cursor = 0;
        }

        /** Next batch of 16 kHz mono samples (up to 320), or null when less than one is ready. */
        synchronized short[] take() {
            int count = (int) Math.floor((len - 1 - cursor) / ratio + 1e-9) + 1;
            if (count <= 0) return null;
            count = Math.min(count, 320);
            short[] out = new short[count];
            for (int i = 0; i < count; i++) {
                int i0 = (int) cursor;
                double frac = cursor - i0;
                int i1 = Math.min(i0 + 1, len - 1);
                out[i] = (short) Math.round(buf[i0] + (buf[i1] - buf[i0]) * frac);
                cursor += ratio;
            }
            dropConsumed();
            return out;
        }

        private void dropConsumed() {
            int drop = Math.min((int) cursor, len);
            if (drop <= 0) return;
            System.arraycopy(buf, drop, buf, 0, len - drop);
            len -= drop;
            cursor -= drop;
        }

        private void ensure(int needed) {
            if (needed <= buf.length) return;
            buf = Arrays.copyOf(buf, Math.max(needed, buf.length * 2));
        }
    }

    /** Signals the capture loop to finish early. */
    public void stop() {
        recording = false;
        TargetDataLine current = line;
        if (current != null) {
            try {
                current.stop();
                current.flush();
            } catch (Exception ignored) {
                // Stopping is best-effort; the record loop also checks the flag.
            }
        }
    }

    /** Wraps raw 16 kHz mono PCM in a minimal 44-byte RIFF/WAVE header. */
    static byte[] wav(byte[] pcm) {
        int dataLen = pcm.length;
        int channels = FORMAT.getChannels();
        int sampleRate = (int) FORMAT.getSampleRate();
        int bits = FORMAT.getSampleSizeInBits();
        int byteRate = sampleRate * channels * bits / 8;
        int blockAlign = channels * bits / 8;

        byte[] out = new byte[44 + dataLen];
        writeAscii(out, 0, "RIFF");
        writeInt(out, 4, 36 + dataLen);
        writeAscii(out, 8, "WAVE");
        writeAscii(out, 12, "fmt ");
        writeInt(out, 16, 16);           // PCM chunk size
        writeShort(out, 20, 1);          // format = PCM
        writeShort(out, 22, channels);
        writeInt(out, 24, sampleRate);
        writeInt(out, 28, byteRate);
        writeShort(out, 32, blockAlign);
        writeShort(out, 34, bits);
        writeAscii(out, 36, "data");
        writeInt(out, 40, dataLen);
        System.arraycopy(pcm, 0, out, 44, dataLen);
        return out;
    }

    private static void writeAscii(byte[] out, int at, String value) {
        for (int i = 0; i < value.length(); i++) out[at + i] = (byte) value.charAt(i);
    }

    private static void writeInt(byte[] out, int at, int value) {
        out[at] = (byte) (value & 0xFF);
        out[at + 1] = (byte) ((value >> 8) & 0xFF);
        out[at + 2] = (byte) ((value >> 16) & 0xFF);
        out[at + 3] = (byte) ((value >> 24) & 0xFF);
    }

    private static void writeShort(byte[] out, int at, int value) {
        out[at] = (byte) (value & 0xFF);
        out[at + 1] = (byte) ((value >> 8) & 0xFF);
    }
}
