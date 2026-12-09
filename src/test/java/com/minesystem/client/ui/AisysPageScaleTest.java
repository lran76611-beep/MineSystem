package com.minesystem.client.ui;

import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.viewport.ApricityViewport;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class AisysPageScaleTest {
    @Test
    void compensatesGlobalScaleIncludingTheFrameworkCap() {
        for (double scale : new double[]{1, 1.5, 2, 3, 4, 5, 6, 8}) {
            double zoom = AisysPageScale.zoomForGuiScale(scale);
            assertEquals(2, Math.min(scale, 5) * zoom, 1e-9);
            assertTrue(zoom >= 0.4 && zoom <= 2);
        }
    }

    @Test
    void invalidInputsUseTheUnitBase() {
        for (double scale : new double[]{0, -2, 0.5, Double.NaN,
                Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY}) {
            assertEquals(2, AisysPageScale.zoomForGuiScale(scale));
        }
    }

    @Test
    void realAuiZoomKeepsDrawingScissorsAndCoordinatesTogether() throws Exception {
        // Exercise AUI's actual zoom implementation, without creating a native GLFW window.
        Method applyZoom = ApricityViewport.class.getDeclaredMethod("applyZoom", ApricityViewport.class, double.class);
        applyZoom.setAccessible(true);
        for (double global : new double[]{1, 1.5, 2, 3, 4, 5, 6, 8}) {
            for (int[] size : new int[][]{{1920, 1080}, {2560, 1440}, {854, 480}, {3840, 2160}}) {
                double base = Math.min(global, 5);
                ApricityViewport original = new ApricityViewport((int) Math.round(size[0] / base),
                        (int) Math.round(size[1] / base), (float) (base / global), base);
                ApricityViewport fixed = (ApricityViewport) applyZoom.invoke(null, original,
                        AisysPageScale.zoomForGuiScale(global));
                assertEquals(2, fixed.scissorScale(), 1e-9);
                assertEquals(2, fixed.renderScale() * global, 1e-6);
                assertEquals(size[0] / 2.0, fixed.layoutWidth(), 2);
                assertEquals(size[1] / 2.0, fixed.layoutHeight(), 2);
                double documentX = 73.25;
                double guiX = documentX * fixed.renderScale();
                assertEquals(documentX, guiX / fixed.renderScale(), 1e-9);
            }
        }
    }

    @Test
    void calibrationIsIdempotentAndHandlesReplacementAndDisposal() {
        AisysPageScale.apply(null, 2);
        TrackingDocument first = new TrackingDocument();
        AisysPageScale.apply(first, 4);
        assertEquals(0.5, first.getViewport().zoom());
        for (int i = 0; i < 100; i++) AisysPageScale.apply(first, 4);
        assertEquals(1, first.updates);
        AisysPageScale.apply(first, 6);
        assertEquals(0.4, first.getViewport().zoom());
        assertEquals(2, first.updates);
        first.disposed = true;
        AisysPageScale.apply(first, 1);
        assertEquals(2, first.updates);
        TrackingDocument replacement = new TrackingDocument();
        AisysPageScale.apply(replacement, 1);
        assertEquals(2, replacement.getViewport().zoom());
    }

    @Test
    void frameworkAllowsProgrammaticZoomButDisablesUserZoom() {
        var state = new ApricityViewport.Spec("gui", Map.of(), 1, 0.25, 4, 0.1, false).createState();
        assertFalse(state.canUserScale());
        assertFalse(state.zoomIn());
        assertFalse(state.zoomOut());
        assertTrue(state.setZoom(0.4));
        assertEquals(0.4, state.zoom());
        assertTrue(state.setZoom(4));
        assertEquals(4, state.zoom());
    }

    @Test
    void adaptiveScaleCoversStandardResolutionsUltrawideAndUserPresets() throws Exception {
        // Auto physical scales across common desktop, laptop, 2K, 4K, and ultrawide displays.
        assertEquals(1.0, AisysPageScale.autoPhysicalScale(854, 480), 1e-9);
        assertEquals(1.25, AisysPageScale.autoPhysicalScale(1280, 720), 1e-9);
        assertEquals(1.25, AisysPageScale.autoPhysicalScale(1366, 768), 1e-9);
        assertEquals(1.5, AisysPageScale.autoPhysicalScale(1600, 900), 1e-9);
        assertEquals(2.0, AisysPageScale.autoPhysicalScale(1920, 1080), 1e-9);
        assertEquals(2.0, AisysPageScale.autoPhysicalScale(2560, 1080), 1e-9);
        assertEquals(2.5, AisysPageScale.autoPhysicalScale(2560, 1440), 1e-9);
        assertEquals(2.5, AisysPageScale.autoPhysicalScale(3440, 1440), 1e-9);
        assertEquals(4.0, AisysPageScale.autoPhysicalScale(3840, 2160), 1e-9);

        // On 2560x1440, user presets scale smoothly around 2.5x.
        assertEquals(2.125, AisysPageScale.targetPhysicalScale(2560, 1440, "small"), 1e-9);
        assertEquals(2.5, AisysPageScale.targetPhysicalScale(2560, 1440, "auto"), 1e-9);
        assertEquals(2.875, AisysPageScale.targetPhysicalScale(2560, 1440, "large"), 1e-9);
        assertEquals(3.25, AisysPageScale.targetPhysicalScale(2560, 1440, "xlarge"), 1e-9);

        // Safety floor prevents xlarge on a small 854x480 window from crushing logical viewport below 640x360.
        assertTrue(854.0 / AisysPageScale.targetPhysicalScale(854, 480, "xlarge") >= 640.0 - 1e-6);
        assertTrue(480.0 / AisysPageScale.targetPhysicalScale(854, 480, "xlarge") >= 360.0 - 1e-6);

        // Real AUI viewport math on 4K at GUI scale 1 reaches 4.0x (960x540 logical) without clipping at max-zoom=4.
        Method applyZoom = ApricityViewport.class.getDeclaredMethod("applyZoom", ApricityViewport.class, double.class);
        applyZoom.setAccessible(true);
        ApricityViewport raw4k = new ApricityViewport(3840, 2160, 1.0f, 1.0);
        ApricityViewport scaled4k = (ApricityViewport) applyZoom.invoke(null, raw4k,
                AisysPageScale.zoomForViewport(1.0, 3840, 2160, "auto"));
        assertEquals(4.0, scaled4k.scissorScale(), 1e-9);
        assertEquals(960, scaled4k.layoutWidth(), 2);
        assertEquals(540, scaled4k.layoutHeight(), 2);

        // On 2560x1440 at MC Auto (guiScale=5), adaptive zoom produces 2.5x (1024x576 logical).
        ApricityViewport raw2k = new ApricityViewport(512, 288, 1.0f, 5.0);
        ApricityViewport scaled2k = (ApricityViewport) applyZoom.invoke(null, raw2k,
                AisysPageScale.zoomForViewport(5.0, 2560, 1440, "auto"));
        assertEquals(2.5, scaled2k.scissorScale(), 1e-9);
        assertEquals(1024, scaled2k.layoutWidth(), 2);
        assertEquals(576, scaled2k.layoutHeight(), 2);
    }

    @Test
    void allNinePagesUseOnlyTheLocalPolicyAndNativeChatIsDefault() throws Exception {
        Path source = Path.of("src/main/java/com/minesystem/client");
        String[] screens = {"Chat", "Settings", "Goals", "Saves", "Persona", "Cards", "Story", "Quest", "Affinity"};
        String[] pages = {"chat", "settings", "goals", "saves", "personas", "cards", "story", "quests", "affinity"};
        for (int i = 0; i < screens.length; i++) {
            String screenSource = Files.readString(source.resolve("Aisys" + screens[i] + "Screen.java"));
            if (screens[i].equals("Story")) {
                assertTrue(screenSource.contains("AisysAffinityScreen::openStory"), "story uses the shared local-scale host");
                assertTrue(Files.readString(source.resolve("AisysAffinityScreen.java")).contains("extends AisysGuiScreen"));
            } else assertTrue(screenSource.contains("extends AisysGuiScreen"), screens[i]);
            String page = Files.readString(Path.of("src/main/resources/assets/apricityui/apricity/screens/" + pages[i] + ".html"));
            assertTrue(page.contains("mode=gui,zoom=1,min-zoom=0.25,max-zoom=4,user-scalable=false"), pages[i]);
        }
        String host = Files.readString(source.resolve("AisysGuiScreen.java"));
        assertFalse(host.contains("options"));
        assertFalse(host.contains("setGuiScale"));
        assertTrue(host.contains("super.init();"));
        assertTrue(host.contains("lockPageScale();"));
        String chat = Files.readString(source.resolve("AisysChatScreen.java"));
        assertTrue(chat.contains("preferWebChat = false"));
        assertFalse(chat.contains("preferWebChat = true"), "removed web trial entry cannot opt in");
    }

    private static final class TrackingDocument extends Document {
        private ApricityViewport viewport = new ApricityViewport(640, 360, 1, 1, 1);
        private int updates;
        private boolean disposed;
        TrackingDocument() { super("test://local-scale", false); }
        @Override public boolean isDisposed() { return disposed; }
        @Override public ApricityViewport getViewport() { return viewport; }
        @Override public boolean setViewportZoom(double zoom) {
            updates++;
            viewport = new ApricityViewport(640, 360, 1, 1, zoom);
            return true;
        }
    }
}
