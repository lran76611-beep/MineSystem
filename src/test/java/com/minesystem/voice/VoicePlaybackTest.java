package com.minesystem.voice;

import org.junit.jupiter.api.Test;

import javax.sound.sampled.AudioInputStream;
import javax.sound.sampled.UnsupportedAudioFileException;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The MP3 decode path, which replaced the JavaSound SPI.
 *
 * <p>mp3spi was removed because shading it puts {@code org/tritonus/**} and
 * {@code javazoom/spi} into the jar, and any other mod carrying the same library then
 * collides: ModLauncher turns every jar into a JPMS module, and two modules exporting one
 * package is a fatal ResolutionException before the game starts. That is not hypothetical -
 * it is what made this mod unlaunchable next to another mod bundling the same code.
 * jlayer is now called directly.
 *
 * <p>This pins the decoder, because no unit test can open an audio line: the assertion is
 * on the decoded PCM. A wrong API call would otherwise surface as silence in-game, which
 * is indistinguishable from a missing device, an empty key or a failed request. Nothing
 * here touches an audio device, so it runs headless.
 */
class VoicePlaybackTest {

    /** A 0.5s tone, generated once and small enough to keep in the repository. */
    private static final String FIXTURE = "/fixtures/tone.mp3";

    @Test
    void mp3DecodesToPcm() throws Exception {
        byte[] pcm = decode(fixture());
        assertNotNull(pcm, "the shipped mp3 must decode through jlayer");
        assertTrue(pcm.length > 0, "decoded audio must not be empty");
        // Two bytes per sample is the shape the rest of the pipeline assumes.
        assertTrue(pcm.length % 2 == 0, "PCM16 must be a whole number of samples");
        // A 0.5s tone at any plausible rate is well over a tenth of a second; this catches a
        // decoder that returns a token amount and calls it success.
        assertTrue(pcm.length > 8000, "expected real audio, got " + pcm.length + " bytes");
    }

    @Test
    void theJdkIsNotHandlingMp3Itself() throws Exception {
        // With mp3spi gone the JDK must reject MP3, and jlayer must be the thing that reads
        // it. If this ever starts passing, the SPI came back with the shading it drags in.
        try (InputStream in = new java.io.ByteArrayInputStream(fixture())) {
            javax.sound.sampled.AudioSystem.getAudioInputStream(in);
            assertTrue(false, "the JDK should not read MP3 once the SPI is removed");
        } catch (UnsupportedAudioFileException expected) {
            // This is the state we want.
        }
    }

    @Test
    void aNonAudioPayloadIsRejectedRatherThanPlayedAsNoise() throws Exception {
        // A reply that came back as an HTML error page, or a truncated download. Playing it
        // would be loud noise; the contract is to report a failure instead.
        assertNull(decode("this is not audio at all".getBytes(StandardCharsets.UTF_8)),
                "non-audio must not decode to something playable");
    }

    @Test
    void aTruncatedMp3DoesNotThrow() throws Exception {
        byte[] mp3 = fixture();
        byte[] half = java.util.Arrays.copyOf(mp3, mp3.length / 2);
        // Whatever it returns, it must return: a malformed clip is not worth a crash.
        decode(half);
    }

    // ---- harness -----------------------------------------------------------

    /**
     * Drives the private decode path and reads the PCM out.
     *
     * <p>Reflective because the alternative is a public method that exists only for the
     * test, which is worse than the reflection.
     */
    private static byte[] decode(byte[] audio) throws Exception {
        Method open = VoicePlayback.class.getDeclaredMethod("open", byte[].class);
        open.setAccessible(true);
        Object stream = open.invoke(null, (Object) audio);
        if (stream == null) return null;
        try (AudioInputStream in = (AudioInputStream) stream) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int read;
            while ((read = in.read(buffer)) > 0) out.write(buffer, 0, read);
            return out.toByteArray();
        }
    }

    private static byte[] fixture() throws Exception {
        try (InputStream in = VoicePlaybackTest.class.getResourceAsStream(FIXTURE)) {
            assertNotNull(in, "test fixture missing: " + FIXTURE);
            return in.readAllBytes();
        }
    }
}
