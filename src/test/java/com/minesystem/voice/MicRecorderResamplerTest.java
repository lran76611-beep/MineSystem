package com.minesystem.voice;

import org.junit.jupiter.api.Test;

import javax.sound.sampled.AudioFormat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The capture-format conversion: a microphone that only opens at 48 kHz stereo
 * must still yield the same 16 kHz mono stream the pipeline expects.
 */
class MicRecorderResamplerTest {

    private static final AudioFormat STEREO_48K = new AudioFormat(48_000f, 16, 2, true, false);
    private static final AudioFormat MONO_16K = MicRecorder.FORMAT;

    @Test
    void ratioOnePassesSamplesThroughUnchanged() {
        MicRecorder.Resampler resampler = new MicRecorder.Resampler(16_000);
        short[] samples = {100, -200, 3000, -4000, 5, 6, 7, 8, 9, 10};
        resampler.add(MicRecorder.samplesToBytes(samples, 0, samples.length), samples.length * 2, 1);

        short[] out = resampler.take();
        assertNotNull(out);
        for (int i = 0; i < samples.length; i++) {
            assertEquals(samples[i], out[i], "sample " + i);
        }
    }

    @Test
    void stereoDownmixesToMonoAndResamples48kTo16k() {
        MicRecorder.Resampler resampler = new MicRecorder.Resampler(48_000);
        // 4800 stereo frames at 48 kHz = 1600 output samples at 16 kHz.
        int frames = 4800;
        byte[] pcm = new byte[frames * 4];
        for (int i = 0; i < frames; i++) {
            short value = 1000;
            pcm[i * 4] = (byte) (value & 0xFF);
            pcm[i * 4 + 1] = (byte) ((value >> 8) & 0xFF);
            pcm[i * 4 + 2] = (byte) (value & 0xFF);          // same on both channels
            pcm[i * 4 + 3] = (byte) ((value >> 8) & 0xFF);
        }
        resampler.add(pcm, pcm.length, 2);

        int total = 0;
        short[] part;
        while ((part = resampler.take()) != null) {
            for (short sample : part) {
                assertEquals(1000, sample, "constant stereo input must stay constant through the mixdown");
            }
            total += part.length;
        }
        assertEquals(1600, total, "48000 -> 16000 produces exactly one third");
    }

    @Test
    void oppositeChannelsAverageToSilence() {
        MicRecorder.Resampler resampler = new MicRecorder.Resampler(48_000);
        byte[] pcm = new byte[4800 * 4];
        for (int i = 0; i < 4800; i++) {
            pcm[i * 4] = (byte) 0xE8; pcm[i * 4 + 1] = 0x03;   // 1000 LE
            pcm[i * 4 + 2] = 0x18; pcm[i * 4 + 3] = (byte) 0xFC; // -1000 LE
        }
        resampler.add(pcm, pcm.length, 2);
        short[] part = resampler.take();
        assertNotNull(part);
        for (short sample : part) {
            assertEquals(0, sample, "opposite channels must cancel");
        }
    }

    @Test
    void takeReturnsNullWhenTheSourceIsExhausted() {
        MicRecorder.Resampler resampler = new MicRecorder.Resampler(48_000);
        assertNull(resampler.take(), "nothing fed: nothing out");

        // Two source samples at 48 kHz cover exactly one output sample (position 0);
        // the next one (position 3) has no source behind it and must not be invented.
        resampler.add(new byte[4], 4, 1);
        assertEquals(0, resampler.take()[0]);
        assertNull(resampler.take(), "the source is exhausted after that one sample");
    }

    @Test
    void toMono16kYieldsWavShapedMonoPcm() {
        byte[] pcm = new byte[4800 * 4];   // 4800 stereo frames at 48 kHz
        byte[] mono = MicRecorder.toMono16k(pcm, STEREO_48K);
        assertEquals(1600 * 2, mono.length, "one 16-bit sample per output frame");
        byte[] wav = MicRecorder.wav(mono);
        assertEquals(44 + mono.length, wav.length, "44-byte header plus the data");
        assertEquals(16_000, (wav[24] & 0xFF) | (wav[25] << 8), "sample rate 16000 in the header");
    }
}
