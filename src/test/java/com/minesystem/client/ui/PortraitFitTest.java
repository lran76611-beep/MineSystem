package com.minesystem.client.ui;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/** The chat portrait keeps the art's proportions instead of stretching it to the frame. */
class PortraitFitTest {
    @Test void theArtIsFittedCentredAtItsOwnAspect() {
        double aspect = 720.0 / 1143.0;
        double[] tall = AisysPortraitStage.fitBox(300, 300, aspect);
        assertEquals(300, tall[3], 1e-9, "a wide slot is filled top to bottom");
        assertEquals(300 * aspect, tall[2], 1e-9);
        assertEquals((300 - 300 * aspect) / 2, tall[0], 1e-9, "and centred across");
        double[] narrow = AisysPortraitStage.fitBox(100, 400, aspect);
        assertEquals(100, narrow[2], 1e-9, "a narrow slot is filled side to side");
        assertEquals(100 / aspect, narrow[3], 1e-9);
        assertEquals((400 - 100 / aspect) / 2, narrow[1], 1e-9);
        assertEquals(narrow[2] / narrow[3], aspect, 1e-9, "never stretched");
        assertArrayEquals(new double[]{0, 0, 50, 60}, AisysPortraitStage.fitBox(50, 60, Double.NaN), 1e-9);
    }

    @Test void theFrameIsSizedToTheArtWithinTheRowLimits() {
        double aspect = 0.63;
        assertEquals(400 * 0.63 + 12, AisysPortraitStage.frameWidth(400, 12, 1000, aspect), 1e-9);
        assertEquals(1000 * AisysPortraitStage.FRAME_MAX_SHARE, AisysPortraitStage.frameWidth(900, 12, 1000, aspect), 1e-9,
                "a very tall window does not let the art crowd out the conversation");
        assertEquals(1000 * AisysPortraitStage.FRAME_MIN_SHARE, AisysPortraitStage.frameWidth(100, 12, 1000, aspect), 1e-9);
    }

    @Test void theStageFitsEveryFrameAndForgetsTheAspectWithThePage() throws Exception {
        String stage = Files.readString(Path.of("src/main/java/com/minesystem/client/ui/AisysPortraitStage.java"));
        int tick = stage.indexOf("public static void tick(Document document)");
        assertTrue(stage.indexOf("fitArt(document, layers);", tick) > tick, "fitted on every rendered frame");
        assertTrue(stage.contains("ASPECT.remove(document);"));
    }
}
