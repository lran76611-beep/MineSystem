package com.minesystem.client;

import com.minesystem.client.ui.AisysRadialUi;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.layout.Position;
import com.sighs.apricityui.layout.Size;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** Actual screen callbacks with synthetic pointer/close providers, not physical GLFW input. */
class AisysRadialInputTest {
    @Test
    void clickUsesItsOwnCoordinatesEvenBeforeTheNextRender() throws Exception {
        for (int guiScale : new int[]{2, 3, 4}) {
            try (Fixture f = new Fixture(guiScale)) {
                // Last render highlighted up; a right-side click arrives before another render.
                set(f.screen, "highlighted", 0);
                double[] right = f.wheel.node(2, AisysRadial.size());
                assertTrue(f.screen.mouseClicked(right[0] * f.renderScale, right[1] * f.renderScale, 0));
                assertEquals(List.of(2), f.screen.chosen, "event coordinates choose the current sector, not last frame's up");
            }
            try (Fixture f = new Fixture(guiScale)) {
                set(f.screen, "highlighted", -1);
                double[] right = f.wheel.node(2, AisysRadial.size());
                assertTrue(f.screen.mouseClicked(right[0] * f.renderScale, right[1] * f.renderScale, 0));
                assertEquals(List.of(2), f.screen.chosen, "moving out of the dead zone needs no intervening render");
            }
            try (Fixture f = new Fixture(guiScale)) {
                set(f.screen, "highlighted", 0);
                f.screen.mouseClicked(f.wheel.centerX() * f.renderScale, f.wheel.centerY() * f.renderScale, 0);
                assertTrue(f.screen.chosen.isEmpty(), "clicking the center must not confirm a stale sector");
            }
        }
    }

    @Test
    void rawReleaseSamplesTheCurrentPointerAndTheDeadZone() throws Exception {
        try (Fixture f = new Fixture(3)) {
            set(f.screen, "highlighted", 0);
            double[] right = f.wheel.node(2, AisysRadial.size());
            f.document.pointer = new Position(right[0], right[1]);
            f.screen.releaseIfKeyUp(true);
            assertTrue(f.screen.chosen.isEmpty(), "held key does not resolve");
            f.screen.releaseIfKeyUp(false);
            assertEquals(List.of(2), f.screen.chosen, "release resamples the pointer instead of last render's index");
        }
        try (Fixture f = new Fixture(4)) {
            set(f.screen, "highlighted", 0);
            f.document.pointer = new Position(f.wheel.centerX(), f.wheel.centerY());
            f.screen.releaseIfKeyUp(false);
            assertEquals(List.of(-1), f.screen.chosen, "moving back to center cancels even before another render");
        }
    }

    @Test
    void numberKeysChooseDirectlyAndEscapeCancels() throws Exception {
        for (int index = 0; index < AisysRadial.size(); index++) {
            try (Fixture f = new Fixture(3)) {
                assertTrue(f.screen.keyPressed(49 + index, 0, 0));
                assertEquals(List.of(index), f.screen.chosen);
            }
        }
        try (Fixture f = new Fixture(3)) {
            set(f.screen, "highlighted", 2);
            assertTrue(f.screen.keyPressed(256, 0, 0));
            assertEquals(List.of(-1), f.screen.chosen, "Escape cancels rather than confirming the highlighted entry");
        }
    }

    private static void set(AisysRadialScreen screen, String field, Object value) throws Exception {
        Field f = AisysRadialScreen.class.getDeclaredField(field);
        f.setAccessible(true); f.set(screen, value);
    }

    private static final class Fixture implements AutoCloseable {
        final PointerDocument document = new PointerDocument();
        final RecordingScreen screen = new RecordingScreen(document);
        final AisysRadial.Wheel wheel = AisysRadial.wheel(960, 540);
        final double renderScale;
        Fixture(int guiScale) throws Exception {
            Size.clearViewportOverride();
            renderScale = 2.0 / guiScale;
            document.setViewportTransform(renderScale, renderScale, 0, 0);
            set(screen, "wheel", wheel);
            // This callback fixture starts after native page construction, with stable geometry.
            // Production DOM construction/resize is covered separately by RadialDomTest.
            set(screen, "builtWidth", 960.0);
            set(screen, "builtHeight", 540.0);
        }
        @Override public void close() { document.disposeLifecycle(); Size.clearViewportOverride(); }
    }

    private static final class PointerDocument extends Document {
        Position pointer = new Position(480, 270);
        PointerDocument() { super("test://radial-event", false); }
        @Override public Position getMouseDocumentPosition() { return pointer; }
        @Override public Size getViewportSize() { return new Size(960, 540); }
    }

    private static final class RecordingScreen extends AisysRadialScreen {
        final Document document;
        final List<Integer> chosen = new ArrayList<>();
        RecordingScreen(Document document) {
            super(null, new AisysRadialUi(List.of(), id -> null, () -> null), Map.of());
            this.document = document;
        }
        @Override public Document getLinkedDocument() { return document; }
        @Override void resolve(int index) { chosen.add(index); }
    }
}
