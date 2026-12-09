package com.minesystem.persona;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.logging.LogUtils;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import org.jcodec.api.FrameGrab;
import org.jcodec.common.io.ByteBufferSeekableByteChannel;
import org.jcodec.common.io.SeekableByteChannel;
import org.jcodec.common.model.ColorSpace;
import org.jcodec.common.model.Picture;
import org.jcodec.common.model.Rect;
import org.jcodec.scale.AWTUtil;
import org.jcodec.scale.Yuv420pToRgb;
import org.slf4j.Logger;

import javax.annotation.Nullable;
import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageOutputStream;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Expands a persona's clips from the MP4 it ships as into the frame sequence the
 * portrait actually plays.
 *
 * <p>This exists because the two formats want opposite things. The runtime needs
 * individually decodable frames — Java ships no H.264 decoder, and frames are decoded
 * one at a time, uploaded, and dropped, which is what keeps memory at one frame instead
 * of the 1.4 GB the whole set would take as raw pixels. Shipping them that way costs
 * about 92 MB of JPEG per character; the same motion in H.264 is about 15 MB, because
 * these clips are small, slow movements between nearly identical frames.
 *
 * <p>The clips ship as MP4 and are expanded once on the player's machine. It is a pure
 * sequential decode — the whole file, top to bottom — so no keyframe density is needed
 * and the smallest ordinary encode will do.
 *
 * <p>How the encode is done matters more than how much it costs, and the difference is
 * invisible until it is measured. JCodec is an incomplete H.264 implementation: it does
 * not reconstruct B-frames the way the reference decoder does. Encoded with B-frames,
 * each expanded frame carried about 6/255 of decode noise against only about 4/255 of
 * real motion between frames, and a noise level that EXCEEDS the signal reads as a
 * portrait that never stops trembling. Two changes fix it, and the sizes stay modest:
 * B-frames off (they are the part JCodec gets wrong) and the source's fingerprint
 * recorded so a changed clip is re-expanded rather than quietly kept.
 *
 * <p>An interruption is safe by construction. Frames are written first and
 * {@code clip.json} last, and the runtime treats a clip without {@code clip.json} as
 * absent, so a half-written clip is simply not seen and is redone on the next launch.
 */
@OnlyIn(Dist.CLIENT)
public final class PersonaArt {

    private static final Logger LOGGER = LogUtils.getLogger();

    /** Where a bundled persona's own assets live inside the jar. */
    private static final String BUILT_IN_DIR = "/assets/minesystem/personas/";
    private static final String CLIP_JSON = "clip.json";
    private static final String FRAME_FORMAT = "f%04d.jpg";
    private static final String MP4 = ".mp4";
    /** Records which source produced the frames, so a changed clip is re-expanded. */
    private static final String SOURCE = "source";

    /**
     * JPEG quality for the expanded frames.
     *
     * <p>Matches the value the frames were exported with by hand, so an expanded persona
     * is the same size and quality as one that shipped as frames: measured 94 MB expanded
     * against 92 MB for the hand-exported set, the difference being the JDK encoder's
     * tables rather than a different setting.
     */
    private static final float JPEG_QUALITY = 0.92f;

    private PersonaArt() {
    }

    /**
     * Expands every persona's clips that are missing or stale.
     *
     * <p>Clips are independent and decoding one is a single-threaded CPU cost of a few
     * seconds, so they are expanded concurrently: on a six-core machine a persona's four
     * clips take about as long as its longest one rather than the sum, which is the
     * difference between roughly ten seconds and forty on the first launch.
     *
     * @return how many clips were actually expanded
     */
    public static int expandAll() {
        return expandAll(PersonaRegistry.all().values());
    }

    /**
     * Expands the given personas' clips concurrently.
     *
     * <p>Separate from {@link #expandAll()} so the concurrency can be exercised without a
     * live config directory.
     */
    static int expandAll(Collection<Persona> personas) {
        List<Object[]> jobs = new ArrayList<>();   // {persona, dir, clipDir}
        for (Persona persona : personas) {
            for (Object[] job : jobsFor(persona)) jobs.add(job);
        }
        if (jobs.isEmpty()) return 0;

        int threads = Math.max(1, Math.min(jobs.size(), Runtime.getRuntime().availableProcessors()));
        ExecutorService pool = Executors.newFixedThreadPool(threads, runnable -> {
            Thread thread = new Thread(runnable, "Aisys-PersonaArt");
            thread.setDaemon(true);
            return thread;
        });
        AtomicInteger expanded = new AtomicInteger();
        try {
            List<Future<?>> futures = new ArrayList<>();
            for (Object[] job : jobs) {
                futures.add(pool.submit(() -> {
                    if (expandClip((Persona) job[0], (String) job[1], (File) job[2])) {
                        expanded.incrementAndGet();
                    }
                }));
            }
            for (Future<?> future : futures) {
                try {
                    future.get();
                } catch (Exception e) {
                    LOGGER.warn("[minesystem] persona art job did not finish: {}", e.toString());
                }
            }
        } finally {
            pool.shutdown();
        }
        return expanded.get();
    }

    /**
     * Expands one persona's clips sequentially; the entry point for a caller that wants a
     * single persona done, such as a test.
     *
     * @return how many clips were actually expanded
     */
    public static int expand(Persona persona) {
        int expanded = 0;
        for (Object[] job : jobsFor(persona)) {
            if (expandClip((Persona) job[0], (String) job[1], (File) job[2])) expanded++;
        }
        return expanded;
    }

    /** Every clip of a persona, as {persona, dir, clipDir}. */
    private static List<Object[]> jobsFor(Persona persona) {
        List<Object[]> jobs = new ArrayList<>();
        if (persona == null) return jobs;
        File home = persona.home() == null ? null : persona.home().toFile();
        if (home == null || persona.expressions == null || persona.expressions.isEmpty()) return jobs;

        String animationDir = persona.animationDir == null || persona.animationDir.isBlank()
                ? "animations" : persona.animationDir;
        File animations = new File(home, animationDir);
        for (String dir : persona.expressions.values()) {
            if (dir == null || dir.isBlank()) continue;
            jobs.add(new Object[]{persona, dir, new File(animations, dir)});
        }
        return jobs;
    }

    /**
     * Decodes one clip into numbered frames plus its descriptor, unless it is already the
     * frames its source produces.
     *
     * <p>Stale frames are cleared before writing. A run interrupted partway leaves a prefix
     * of the sequence, and without clearing it the retry would write frames past that point
     * and then declare the clip complete on a mix of two runs.
     *
     * @return true when frames were written, false when the clip was already up to date or
     *         unusable
     */
    static boolean expandClip(Persona persona, String dir, File clipDir) {
        try {
            Source source = source(persona, dir);
            if (source == null) {
                // Nothing to expand from. Not an error: a persona may legitimately ship no
                // clip for an expression it declares.
                return false;
            }
            if (isCurrent(clipDir, source.fingerprint())) return false;

            if (!clipDir.isDirectory() && !clipDir.mkdirs()) {
                LOGGER.warn("[minesystem] cannot create clip folder {}", clipDir);
                return false;
            }
            clearStale(clipDir);

            long startedAt = System.currentTimeMillis();
            int frames = 0;
            double seconds = 0;
            int width = 0;
            int height = 0;

            try (SeekableByteChannel channel =
                         ByteBufferSeekableByteChannel.readFromByteBuffer(ByteBuffer.wrap(source.bytes()))) {
                FrameGrab grab = FrameGrab.createFrameGrab(channel);
                if (grab.getVideoTrack().getMeta() != null) {
                    seconds = grab.getVideoTrack().getMeta().getTotalDuration();
                }
                Picture picture;
                while ((picture = grab.getNativeFrame()) != null) {
                    BufferedImage image = toImage(picture);
                    if (image == null) break;
                    if (!writeJpeg(image, new File(clipDir, String.format(FRAME_FORMAT, frames)))) break;
                    if (frames == 0) {
                        // The frame size is the clip's own, so the runtime never has to be told
                        // it separately and the two cannot disagree.
                        width = image.getWidth();
                        height = image.getHeight();
                    }
                    frames++;
                }
            }

            if (frames == 0 || width <= 0 || height <= 0) {
                LOGGER.warn("[minesystem] clip '{}' decoded no usable frames", dir);
                return false;
            }

            // Written last, and that ordering is the interruption safety: the runtime
            // decides a clip is playable by its descriptor, so it is never seen half-decoded.
            writeClipJson(new File(clipDir, CLIP_JSON), frames, seconds, width, height,
                    source.fingerprint());
            LOGGER.info("[minesystem] expanded clip '{}' to {} frames ({}x{}) in {} ms",
                    dir, frames, width, height, System.currentTimeMillis() - startedAt);
            return true;
        } catch (Throwable t) {
            // One bad clip must not cost the others, and must never reach the caller: this
            // runs off the loading path, and a failure is only missing art.
            LOGGER.warn("[minesystem] could not expand clip '{}': {}", dir, t.toString());
            return false;
        }
    }

    /**
     * Whether the frames on disk are the ones the given source produces.
     *
     * <p>Checked against a fingerprint rather than mere presence, because the clips ship
     * inside the jar: a mod update changes the source while the expanded frames sit
     * untouched, and without this the player would keep the old art forever with nothing in
     * the log to say why. The frames are derived data nobody edits, so regenerating them is
     * safe — unlike the persona descriptor, which is never rewritten.
     */
    private static boolean isCurrent(File clipDir, String fingerprint) {
        JsonObject clip = readJson(new File(clipDir, CLIP_JSON));
        if (clip == null) return false;
        if (!fingerprint.equals(str(clip, SOURCE, ""))) return false;

        // The descriptor claims frames; check the last one is really there, so a run that
        // died between writing the frames and finishing is not mistaken for complete.
        int steps = intOr(clip, "steps", 0);
        return steps > 0 && new File(clipDir, String.format(FRAME_FORMAT, steps - 1)).isFile();
    }

    /** Removes frames and the descriptor, so a retry cannot mix two runs. */
    private static void clearStale(File clipDir) {
        File[] stale = clipDir.listFiles((d, n) -> n.endsWith(".jpg") || n.equals(CLIP_JSON));
        if (stale == null) return;
        for (File file : stale) {
            if (!file.delete()) LOGGER.warn("[minesystem] cannot clear stale {}", file);
        }
    }

    /** A clip's source bytes and the fingerprint that notices when they change. */
    private record Source(byte[] bytes, String fingerprint) {
    }

    /**
     * The clip's MP4: the persona's own file first, then the copy in the jar.
     *
     * <p>Disk before jar so an author can drop a replacement next to the persona and have
     * it win, which is the same precedence every other persona asset follows.
     */
    @Nullable
    private static Source source(Persona persona, String dir) throws Exception {
        File home = persona.home() == null ? null : persona.home().toFile();
        if (home == null) return null;

        String animationDir = persona.animationDir == null || persona.animationDir.isBlank()
                ? "animations" : persona.animationDir;
        File onDisk = new File(new File(home, animationDir), dir + MP4);
        if (onDisk.isFile()) {
            return new Source(Files.readAllBytes(onDisk.toPath()),
                    "file:" + onDisk.length() + ":" + onDisk.lastModified());
        }

        String resource = BUILT_IN_DIR + persona.id + "/" + animationDir + "/" + dir + MP4;
        try (InputStream in = PersonaArt.class.getResourceAsStream(resource)) {
            if (in == null) return null;
            byte[] bytes = in.readAllBytes();
            // Size only, because a jar entry has no meaningful timestamp of its own. Two
            // different encodes of one clip are not the same length in practice, and a
            // coincidental match would cost a stale portrait rather than a crash.
            return new Source(bytes, "jar:" + bytes.length);
        }
    }

    /**
     * The decoder's YUV output as an image.
     *
     * <p>Converted through the library's own transform rather than a hand-written matrix. A
     * first attempt did the arithmetic by hand and produced a cyan cast (mean RGB 22/192/195
     * against the source's 131/102/90) while still decoding every frame without complaint —
     * exactly the failure a "did it decode?" check cannot see.
     */
    @Nullable
    private static BufferedImage toImage(Picture source) {
        try {
            Rect crop = source.getCrop();
            int width = crop == null ? source.getWidth() : crop.getWidth();
            int height = crop == null ? source.getHeight() : crop.getHeight();
            Picture out = Picture.create(width, height, ColorSpace.RGB);
            new Yuv420pToRgb().transform(source, out);
            return AWTUtil.toBufferedImage(out);
        } catch (Throwable t) {
            LOGGER.warn("[minesystem] cannot convert a decoded frame: {}", t.toString());
            return null;
        }
    }

    private static boolean writeJpeg(BufferedImage image, File out) {
        Iterator<ImageWriter> writers = ImageIO.getImageWritersByFormatName("jpeg");
        if (!writers.hasNext()) return false;
        ImageWriter writer = writers.next();
        ImageWriteParam param = writer.getDefaultWriteParam();
        param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
        param.setCompressionQuality(JPEG_QUALITY);
        try (ImageOutputStream stream = ImageIO.createImageOutputStream(out)) {
            writer.setOutput(stream);
            writer.write(null, new IIOImage(image, null, null), param);
            return true;
        } catch (Exception e) {
            LOGGER.warn("[minesystem] cannot write frame {}: {}", out, e.toString());
            return false;
        } finally {
            writer.dispose();
        }
    }

    /** Writes the descriptor the runtime reads: frame count, length, size and source. */
    private static void writeClipJson(File out, int frames, double seconds, int width, int height,
                                      String source) throws Exception {
        String json = "{\n"
                + "  \"steps\": " + frames + ",\n"
                + "  \"duration\": \"" + Math.max(1, Math.round(seconds * 1000)) + "ms\",\n"
                + "  \"width\": " + width + ",\n"
                + "  \"height\": " + height + ",\n"
                + "  \"" + SOURCE + "\": \"" + source + "\"\n"
                + "}\n";
        Files.writeString(out.toPath(), json);
    }

    @Nullable
    private static JsonObject readJson(File file) {
        try {
            return JsonParser.parseString(Files.readString(file.toPath())).getAsJsonObject();
        } catch (Exception e) {
            return null;
        }
    }

    private static String str(JsonObject object, String key, String fallback) {
        try {
            return object.has(key) ? object.get(key).getAsString() : fallback;
        } catch (Exception e) {
            return fallback;
        }
    }

    private static int intOr(JsonObject object, String key, int fallback) {
        try {
            return object.has(key) ? object.get(key).getAsInt() : fallback;
        } catch (Exception e) {
            return fallback;
        }
    }
}
