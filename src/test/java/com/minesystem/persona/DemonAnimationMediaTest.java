package com.minesystem.persona;

import org.jcodec.api.FrameGrab;
import org.jcodec.common.io.NIOUtils;
import org.jcodec.common.io.SeekableByteChannel;
import org.jcodec.common.model.Picture;
import org.jcodec.common.model.Rect;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.ImageIO;
import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioInputStream;
import javax.sound.sampled.AudioSystem;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertTrue;

/** Headless checks for demon media resources; no rendering or game startup. */
class DemonAnimationMediaTest {
    private static final String[] CLIPS = {"idle", "flustered", "serious", "excited", "wistful"};

    @Test
    void everyBundledClipDecodesAllFramesWithTheRuntimeVisibleCrop(@TempDir Path temp) throws Exception {
        Map<String, Integer> decodedFrames = new LinkedHashMap<>();
        Map<String, Double> durations = new LinkedHashMap<>();
        for (String clip : CLIPS) {
            String resource = "/assets/minesystem/personas/demon/animations/" + clip + ".mp4";
            Path video = temp.resolve(clip + ".mp4");
            try (InputStream input = DemonAnimationMediaTest.class.getResourceAsStream(resource)) {
                assertTrue(input != null, "missing bundled clip " + resource);
                Files.copy(input, video);
            }

            int frames = 0;
            try (SeekableByteChannel channel = NIOUtils.readableChannel(video.toFile())) {
                FrameGrab grab = FrameGrab.createFrameGrab(channel);
                var metadata = grab.getVideoTrack().getMeta();
                assertTrue(metadata != null && metadata.getTotalDuration() > 0,
                        clip + " has no positive video duration");
                durations.put(clip, metadata.getTotalDuration());
                Picture frame;
                while ((frame = grab.getNativeFrame()) != null) {
                    Rect crop = frame.getCrop();
                    int visibleWidth = crop == null ? frame.getWidth() : crop.getWidth();
                    int visibleHeight = crop == null ? frame.getHeight() : crop.getHeight();
                    // H.264 stores macroblock-padded coded frames (e.g. 720x1152); the crop is
                    // what PersonaArt.toImage uses when writing the frames shown at runtime.
                    assertTrue(visibleWidth == 720 && (visibleHeight == 1142 || visibleHeight == 1143),
                            clip + " visible crop is " + visibleWidth + "x" + visibleHeight
                                    + " (coded frame " + frame.getWidth() + "x" + frame.getHeight() + ")");
                    frames++;
                }
            }
            assertTrue(frames > 0, clip + " decoded no frames");
            decodedFrames.put(clip, frames);
            Files.delete(video);
        }
        assertTrue(decodedFrames.keySet().containsAll(java.util.List.of(CLIPS)));
        assertTrue(durations.keySet().containsAll(java.util.List.of(CLIPS)));
        assertTrue(decodedFrames.values().stream().mapToInt(Integer::intValue).sum() > 0,
                "the aggregate decode must contain frames");
    }

    @Test
    void demonPortraitAndReferenceAudioMetadataMatchTheirDeclaredAssets() throws Exception {
        try (InputStream input = DemonAnimationMediaTest.class.getResourceAsStream(
                "/assets/minesystem/personas/demon/portraits/avatar.png")) {
            assertTrue(input != null, "missing demon avatar");
            BufferedImage avatar = ImageIO.read(input);
            assertTrue(avatar != null && avatar.getWidth() == 256 && avatar.getHeight() == 256,
                    "avatar must decode as 256x256");
        }
        try (InputStream input = DemonAnimationMediaTest.class.getResourceAsStream(
                "/assets/minesystem/personas/demon/portraits/still.png")) {
            assertTrue(input != null, "missing demon still");
            BufferedImage still = ImageIO.read(input);
            assertTrue(still != null && still.getWidth() == 720 && still.getHeight() == 1143,
                    "still must decode as 720x1143");
        }
        try (InputStream input = DemonAnimationMediaTest.class.getResourceAsStream(
                "/assets/minesystem/personas/demon/reference/prompt.wav")) {
            assertTrue(input != null, "missing demon reference WAV");
            try (AudioInputStream audio = AudioSystem.getAudioInputStream(
                    new ByteArrayInputStream(input.readAllBytes()))) {
                AudioFormat format = audio.getFormat();
                assertTrue(Math.round(format.getSampleRate()) == 48000,
                        "reference must be 48 kHz, got " + format.getSampleRate());
                assertTrue(format.getChannels() == 1, "reference must be mono");
                assertTrue(audio.getFrameLength() > 0, "reference audio must have frames");
            }
        }
    }
}
