package com.minesystem.voice;

import com.mojang.logging.LogUtils;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import org.slf4j.Logger;

import javax.annotation.Nullable;
import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioInputStream;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.Clip;
import javax.sound.sampled.DataLine;
import javax.sound.sampled.UnsupportedAudioFileException;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;

/**
 * Plays synthesized speech.
 *
 * <p>Two decode paths, and neither of them is a JavaSound SPI. WAV is read by the JDK
 * through {@code AudioSystem}; MP3 is decoded by jlayer, called directly. The obvious
 * alternative - bundling mp3spi so {@code AudioSystem} handles MP3 too - would drag in
 * unrelated {@code org/tritonus/**} and {@code javazoom/spi} packages. The build privately
 * relocates the decoder to {@code com/minesystem/internal/jlayer/**}, allowing other
 * mods to carry their own JLayer copy without a JPMS split-package failure.
 *
 * <p>No Minecraft sound event is involved — the clip is owned by this class, which also
 * means it keeps playing independently of the game's own sound system.
 */
@OnlyIn(Dist.CLIENT)
public final class VoicePlayback {

    private static final Logger LOGGER = LogUtils.getLogger();

    private volatile Clip clip;

    /**
     * Decodes and starts playback.
     *
     * @return a human-readable error, or an empty string on success.
     */
    /** Counts down when the current clip has actually finished sounding. */
    private final java.util.concurrent.atomic.AtomicReference<java.util.concurrent.CountDownLatch> ended =
            new java.util.concurrent.atomic.AtomicReference<>();

    public String play(byte[] audio, float volume) {
        if (audio == null || audio.length == 0) return "no audio";
        stop();

        try {
            AudioInputStream stream = open(audio);
            if (stream == null) return "unsupported audio format";
            try (AudioInputStream open = stream) {
                AudioFormat format = open.getFormat();
                DataLine.Info info = new DataLine.Info(Clip.class, format);
                if (!AudioSystem.isLineSupported(info)) {
                    // Convert to plain PCM16 if the device will not take the decoded format.
                    float rate = format.getSampleRate() > 0 ? format.getSampleRate() : 24_000f;
                    AudioFormat target = new AudioFormat(
                            AudioFormat.Encoding.PCM_SIGNED, rate, 16,
                            format.getChannels() > 0 ? format.getChannels() : 1, 2, rate, false);
                    return playConverted(open, target, volume);
                }

                Clip created = (Clip) AudioSystem.getLine(info);
                created.open(open);
                created.setFramePosition(0);
                applyVolume(created, volume);
                // The STOP event fires when the clip has actually finished sounding -
                // a far more reliable "the line is done" than polling isRunning().
                java.util.concurrent.CountDownLatch myEnd = new java.util.concurrent.CountDownLatch(1);
                created.addLineListener(e -> {
                    if (e.getType() == javax.sound.sampled.LineEvent.Type.STOP
                            || e.getType() == javax.sound.sampled.LineEvent.Type.CLOSE) {
                        myEnd.countDown();
                    }
                });
                ended.set(myEnd);
                created.start();
                clip = created;
                return "";
            }
        } catch (Exception e) {
            LOGGER.warn("[minesystem] audio playback failed: {}", e.toString());
            return e.getClass().getSimpleName() + ": " + e.getMessage();
        }
    }

    /**
     * Opens the audio as a stream, or null when neither decoder recognizes it.
     *
     * <p>The JDK reads WAV and nothing else that matters here, so anything it rejects is
     * offered to the MP3 decoder rather than given up on.
     */
    @Nullable
    private static AudioInputStream open(byte[] audio) throws Exception {
        try {
            return AudioSystem.getAudioInputStream(new ByteArrayInputStream(audio));
        } catch (UnsupportedAudioFileException notPcm) {
            return decodeMp3(audio);
        }
    }

    /**
     * Decodes MP3 to PCM16 through jlayer.
     *
     * <p>Collected into a byte array rather than streamed: the source is already a byte
     * array of a few hundred kilobytes, and a Clip wants its length up front anyway.
     */
    @Nullable
    private static AudioInputStream decodeMp3(byte[] audio) throws Exception {
        javazoom.jl.decoder.Bitstream bitstream =
                new javazoom.jl.decoder.Bitstream(new ByteArrayInputStream(audio));
        try {
            javazoom.jl.decoder.Decoder decoder = new javazoom.jl.decoder.Decoder();
            ByteArrayOutputStream pcm = new ByteArrayOutputStream(audio.length * 4);
            AudioFormat format = null;

            javazoom.jl.decoder.Header header;
            while ((header = bitstream.readFrame()) != null) {
                javazoom.jl.decoder.SampleBuffer frame =
                        (javazoom.jl.decoder.SampleBuffer) decoder.decodeFrame(header, bitstream);
                if (frame == null) continue;
                if (format == null) {
                    int channels = frame.getChannelCount();
                    format = new AudioFormat(header.frequency(), 16,
                            channels > 0 ? channels : 1, true, false);
                }
                short[] samples = frame.getBuffer();
                int count = frame.getBufferLength();
                for (int i = 0; i < count; i++) {
                    pcm.write(samples[i] & 0xff);
                    pcm.write((samples[i] >> 8) & 0xff);
                }
                bitstream.closeFrame();
            }

            byte[] data = pcm.toByteArray();
            if (format == null || data.length == 0) return null;
            return new AudioInputStream(new ByteArrayInputStream(data), format,
                    data.length / format.getFrameSize());
        } finally {
            try {
                bitstream.close();
            } catch (Exception ignored) {
                // Closing the source is best-effort.
            }
        }
    }

    private String playConverted(AudioInputStream source, AudioFormat target, float volume) {
        try (AudioInputStream converted = AudioSystem.getAudioInputStream(target, source)) {
            DataLine.Info info = new DataLine.Info(Clip.class, target);
            if (!AudioSystem.isLineSupported(info)) return "unsupported audio format";

            Clip created = (Clip) AudioSystem.getLine(info);
            created.open(converted);
            created.setFramePosition(0);
            applyVolume(created, volume);
            created.start();
            clip = created;
            return "";
        } catch (Exception e) {
            LOGGER.warn("[minesystem] audio conversion failed: {}", e.toString());
            return e.getClass().getSimpleName() + ": " + e.getMessage();
        }
    }

    /** Volume control is optional: some lines expose no MASTER_GAIN. */
    private static void applyVolume(Clip target, float volume) {
        try {
            if (target.isControlSupported(javax.sound.sampled.FloatControl.Type.MASTER_GAIN)) {
                var gain = (javax.sound.sampled.FloatControl) target.getControl(
                        javax.sound.sampled.FloatControl.Type.MASTER_GAIN);
                float clamped = Math.max(0.0f, Math.min(1.0f, volume));
                // 1.0 -> 0 dB, quieter values fall off logarithmically.
                float db = clamped <= 0.0001f ? -80.0f : (float) (20.0 * Math.log10(clamped));
                gain.setValue(Math.max(-80.0f, Math.min(6.0f, db)));
            }
        } catch (Exception ignored) {
            // Volume is a nicety; playback continues at the line's default.
        }
    }

    public void stop() {
        Clip current = clip;
        clip = null;
        if (current == null) return;
        try {
            current.stop();
            current.flush();
            current.close();
        } catch (Exception ignored) {
            // Closing is best-effort.
        }
    }

    public boolean isPlaying() {
        Clip current = clip;
        return current != null && current.isRunning();
    }

    /**
     * Blocks until the current clip has actually finished sounding (its STOP
     * event), or the timeout passes. The queue that sequences sentences waits
     * on this rather than on isRunning(): a later sentence must never cut the
     * one before it.
     */
    public void awaitEnd(long timeoutMs) {
        java.util.concurrent.CountDownLatch myEnd = ended.get();
        if (myEnd == null) return;
        try {
            myEnd.await(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
