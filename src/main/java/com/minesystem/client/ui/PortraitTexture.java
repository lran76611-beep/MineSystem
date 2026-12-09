package com.minesystem.client.ui;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.logging.LogUtils;
import com.sighs.apricityui.spi.AuiServices;
import com.sighs.apricityui.spi.TextureKey;

import javax.annotation.Nullable;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import org.slf4j.Logger;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.util.function.IntFunction;

/**
 * Plays one portrait clip into a texture the page can draw.
 *
 * <p>This exists because of how the alternative performs. A sprite strip puts every
 * frame in one texture, so its width is frames x frame width and is capped by the
 * GPU's limit — that is what forces a low frame count or a small frame. A canvas
 * avoids the cap but is redrawn through the framework's pixel path, which writes
 * the image into a {@code NativeImage} one setPixelRGBA call at a time; at 720x1143
 * that is over eight hundred thousand calls per frame, on the render thread, which
 * is felt as stutter no matter how capable the GPU is.
 *
 * <p>A texture has neither problem. The frame is decoded by Minecraft's own image
 * loader ({@code NativeImage.read}, backed by stb_image) and handed to the GPU with
 * a single bulk {@code upload}, so the per-frame CPU cost does not scale with the
 * pixel count the way a pixel loop does, and only ever one frame is resident. The
 * frame size is therefore free to be whatever the source is.
 *
 * <p>Decode is off the render thread; the upload must not be, since it touches the
 * GL context. Decoding straight into a {@code NativeImage} suits that split: it is
 * off-heap native memory, so it can be handed from the worker to the render thread
 * without copying or GC pressure, and it is exactly what the upload wants.
 */
@OnlyIn(Dist.CLIENT)
public final class PortraitTexture {

    private static final Logger LOGGER = LogUtils.getLogger();

    /** The clip's name, used only to build a stable texture key. */
    private final String id;
    /** Opens one frame by index, or returns null when it is not there. */
    private final FrameSource frames;
    private final int steps;
    private final long durationMs;
    private final boolean loop;

    /** The texture to draw, and the key the page refers to it by. */
    private final Object texture;
    private final String src;

    /** Decoded frame waiting to be uploaded, and the index it belongs to. */
    private volatile NativeImage decoded;
    private volatile int decodedIndex = -1;
    private volatile int requestedIndex = -1;
    /** Incremented on restart() so an in-flight decode from an earlier run is discarded. */
    private int generation;

    /**
     * The image uploaded last frame. Held rather than closed immediately after the
     * upload: some drivers consume the source buffer lazily, so releasing it the
     * instant the call returns can leave the GPU reading freed memory, which shows
     * up as a torn or partly-garbage frame. Keeping it one frame costs 3 MB and
     * removes that race; it is released on the following upload.
     */
    private NativeImage previous;

    /** Set once the first frame has been uploaded, so the page can reveal the layer. */
    private boolean ready;

    private int cursor = -1;
    private long startedAt;

    private Thread worker;
    private volatile boolean running = true;

    /**
     * Largest frame that will be allocated, per side and in total.
     *
     * <p>A declared size comes from a clip descriptor that a persona author writes
     * by hand, so a typo must not be able to take the game down: allocating a huge
     * {@code NativeImage} is an OutOfMemoryError, not an exception that can be
     * caught and ignored. 4096 per side and 16M pixels is far beyond any plausible
     * portrait while still being safely allocatable.
     */
    private static final int MAX_DIMENSION = 4096;
    private static final long MAX_PIXELS = 4096L * 4096L;

    /**
     * Creates a clip's texture, or returns null if it cannot be created.
     *
     * <p>Never throws. A missing or broken clip has to degrade to "this expression is
     * unavailable" rather than to a failed screen or a crash — the caller already
     * skips nulls, and a portrait is never worth taking the game down for.
     */
    @Nullable
    /**
     * Opens the bytes of one frame.
     *
     * <p>A functional interface rather than a directory path so the caller decides
     * where the art lives: the frames sit beside the persona's descriptor now, on
     * disk, and the texture player has no business knowing that.
     */
    @FunctionalInterface
    public interface FrameSource {
        InputStream open(int index) throws Exception;
    }

    @Nullable
    public static PortraitTexture create(String id, FrameSource frames, int steps, long durationMs,
                                         boolean loop, int width, int height) {
        if (width <= 0 || height <= 0
                || width > MAX_DIMENSION || height > MAX_DIMENSION
                || (long) width * height > MAX_PIXELS) {
            LOGGER.warn("[minesystem] refusing portrait clip '{}': implausible frame size {}x{}",
                    id, width, height);
            return null;
        }
        try {
            return new PortraitTexture(id, frames, steps, durationMs, loop, width, height);
        } catch (Throwable t) {
            // Includes OutOfMemoryError from the allocation and any GL/registry
            // failure. Either way the answer is the same: this clip is unusable.
            LOGGER.warn("[minesystem] cannot create portrait clip '{}' ({}x{}): {}",
                    id, width, height, t.toString());
            return null;
        }
    }

    private PortraitTexture(String id, FrameSource frames, int steps, long durationMs, boolean loop,
                            int width, int height) {
        this.id = id;
        this.frames = frames;
        this.steps = Math.max(1, steps);
        this.durationMs = Math.max(1, durationMs);
        this.loop = loop;

        // A blank image of the right size creates the texture; its contents are
        // replaced by the first upload. Sizing it correctly up front means the
        // element has a stable intrinsic size from the start.
        NativeImage blank = new NativeImage(NativeImage.Format.RGBA, width, height, false);
        TextureKey key = AuiServices.resources().locationOf("aisys-portrait/" + id);
        Object created = AuiServices.render().createDynamicTexture(key.value(), blank, true);
        if (created == null) {
            blank.close();
            throw new IllegalStateException("dynamic texture creation returned null");
        }
        this.texture = created;
        AuiServices.render().registerTexture(texture, AuiServices.resources().textureLocation(key));
        this.src = String.valueOf(AuiServices.resources().textureLocation(key));
        blank.close();
    }

    /** The {@code src} the {@code <texture>} element should point at. */
    public String src() {
        return src;
    }

    /** True once at least one frame is on the GPU, so it is safe to show. */
    public boolean isReady() {
        return ready;
    }

    public int frameAt(long nowMs) {
        if (startedAt == 0L) return -1;
        long elapsed = Math.max(0L, nowMs - startedAt);
        long index = elapsed * steps / durationMs;
        // A looping clip must wrap: clamping would freeze it on the last frame once
        // a pass had played. A one-shot holds its last frame, which for an
        // expression clip is the expression itself.
        return loop ? (int) (index % steps) : (int) Math.min(steps - 1, index);
    }

    public void restart(long nowMs) {
        synchronized (this) {
            if (!running) return;
            generation++;
            startedAt = nowMs;
            cursor = -1;
            requestedIndex = -1;
            if (decoded != null) {
                decoded.close();
                decoded = null;
            }
            decodedIndex = -1;
        }
    }

    /**
     * True once a one-shot clip has played through to its last frame.
     *
     * <p>A one-shot holds its last frame deliberately — for an expression clip that frame
     * is the expression itself — so nothing in the clip says when to move on. The caller
     * needs to know when it has stopped advancing, to decide to return to the resting pose.
     * A looping clip never finishes.
     */
    public boolean hasFinished(long nowMs) {
        return isFinished(startedAt, durationMs, loop, nowMs);
    }

    /**
     * The rule behind {@link #hasFinished}, separated so it can be tested without a
     * texture: constructing a clip needs the loader and a GL context.
     *
     * @param startedAt  when the clip was restarted, or 0 when it has never played
     */
    static boolean isFinished(long startedAt, long durationMs, boolean loop, long nowMs) {
        if (loop || startedAt == 0L) return false;
        return nowMs - startedAt >= durationMs;
    }

    /**
     * Whether a decoded frame is due to be uploaded at {@code targetIndex}.
     *
     * <p>Accepts both an exact match and a slightly late frame behind the playhead so a slow UI
     * frame (e.g. expanding a chat tool disclosure) never livelocks the portrait at 0 FPS while
     * still holding an early lookahead-prefetched frame until its timestamp arrives.
     */
    static boolean isDecodedFrameDue(int decodedIndex, int targetIndex, int cursor, int steps, boolean loop) {
        if (decodedIndex < 0 || targetIndex < 0 || steps <= 0 || decodedIndex == cursor) return false;
        if (decodedIndex == targetIndex) return true;
        if (!loop) return decodedIndex < targetIndex;
        int behind = Math.floorMod(targetIndex - decodedIndex, steps);
        return behind > 0 && behind * 2 < steps;
    }

    /** Next frame to decode ahead of time once {@code currentIndex} is on screen, or -1 if none. */
    static int nextFrameIndex(int currentIndex, int steps, boolean loop) {
        if (currentIndex < 0 || steps <= 1) return -1;
        if (loop) return (currentIndex + 1) % steps;
        return currentIndex + 1 < steps ? currentIndex + 1 : -1;
    }

    /**
     * Uploads the frame for the given time, if it has been decoded.
     *
     * <p>Must be called on the render thread. Uploads any ready frame that is at or behind the
     * playhead so transient render-thread spikes cannot livelock playback, and prefetches the next
     * frame as soon as the current frame is on the GPU so decode latency stays off the critical path.
     */
    public boolean pump(long nowMs) {
        if (!running) return false;
        int index = frameAt(nowMs);
        if (index < 0) return false;

        NativeImage image = null;
        int imageIndex = -1;
        synchronized (this) {
            if (!running) return false;
            if (decoded != null && isDecodedFrameDue(decodedIndex, index, cursor, steps, loop)) {
                image = decoded;
                imageIndex = decodedIndex;
                decoded = null;
                decodedIndex = -1;
            }
        }

        if (image != null) {
            // Flush any geometry already submitted that samples this texture before
            // changing its contents. AUI batches draws, so without this the batch
            // built earlier in the frame can be stitched together from a mix of the
            // old and new frame — a horizontal seam across the portrait.
            com.sighs.apricityui.render.Base.commitDraws();

            // Upload with linear filtering. The last argument is not just a hint: it
            // sets GL_TEXTURE_MIN/MAG_FILTER on the texture, so passing false
            // switches the portrait to nearest-neighbour. The art is displayed at
            // very close to its natural size but not exactly it, and at anything
            // other than 1:1 nearest sampling makes contained line art break up and
            // crawl as it moves — which reads as tearing.
            AuiServices.render().uploadTextureRegion(texture, image, 0, 0,
                    image.getWidth(), image.getHeight(), true);

            // Release the frame uploaded last time, not this one; see `previous`.
            if (previous != null) previous.close();
            previous = image;

            cursor = imageIndex;
            ready = true;
            if (imageIndex != index) {
                request(index);
            } else {
                int next = nextFrameIndex(index, steps, loop);
                if (next >= 0) request(next);
            }
            return true;
        }

        if (index != cursor) {
            request(index);
        } else {
            int next = nextFrameIndex(index, steps, loop);
            if (next >= 0) request(next);
        }
        return false;
    }

    /** True when the playhead has moved on and the worker should fetch a new frame. */
    private boolean needsFrame(int index) {
        return index >= 0 && index != cursor && index != requestedIndex && index != decodedIndex;
    }

    private void request(int index) {
        if (!running || !needsFrame(index)) return;
        synchronized (this) {
            if (!running || !needsFrame(index)) return;
            requestedIndex = index;
            if (worker == null || !worker.isAlive()) {
                worker = new Thread(this::run, "Aisys-PortraitDecode");
                worker.setDaemon(true);
                worker.start();
            }
            notifyAll();
        }
    }

    private void run() {
        while (running) {
            int index;
            int jobGeneration;
            synchronized (this) {
                if (!running) return;
                index = requestedIndex;
                jobGeneration = generation;
                requestedIndex = -1;
                if (index < 0) {
                    try {
                        wait(500L);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                    continue;
                }
            }
            NativeImage image = load(index);
            if (image == null) continue;
            synchronized (this) {
                // Closing cannot cancel a native decode already in progress. Retire its
                // late result here instead of publishing it into an abandoned or restarted player.
                if (!running || jobGeneration != generation) {
                    image.close();
                    if (!running) return;
                    continue;
                }
                // Drop a frame that arrived after the playhead moved past it; keeping
                // it would just delay the one actually wanted.
                if (decoded != null) decoded.close();
                decoded = image;
                decodedIndex = index;
            }
        }
    }

    private NativeImage load(int index) {
        try (InputStream stream = frames.open(index)) {
            if (stream == null) return null;
            byte[] bytes = stream.readAllBytes();
            // Native decode (stb_image), not ImageIO: no intermediate BufferedImage,
            // and the result is already in the format the upload consumes.
            return NativeImage.read(new ByteArrayInputStream(bytes));
        } catch (Exception e) {
            LOGGER.warn("[minesystem] portrait frame unreadable: {} #{}", id, index, e);
            return null;
        }
    }

    /** Stops the worker and releases the texture, when the stage is torn down. */
    public void close() {
        synchronized (this) {
            if (!running) return;
            running = false;
            requestedIndex = -1;
            if (worker != null) worker.interrupt();
            notifyAll();
            if (decoded != null) {
                decoded.close();
                decoded = null;
            }
            if (previous != null) {
                previous.close();
                previous = null;
            }
        }
        try {
            AuiServices.render().closeTexture(texture);
        } catch (Exception ignored) {
            // The texture manager may already be gone during shutdown.
        }
    }
}
