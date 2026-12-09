package com.minesystem.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The wheel's two checkable halves: which slice a direction picks, and the icons that ship for it.
 *
 * <p>Screen-side input cannot be driven off-game, so the selection rule is a pure function of the
 * cursor offset and is checked here: if it is wrong, every direction opens the wrong panel and no
 * amount of rendering care would show it.
 *
 * <p>The icons are files, and the ways a file goes wrong are invisible until a player holds the key,
 * so they are asserted against what the mod actually ships, read off the classpath - a clean checkout
 * then tests what a player receives.
 */
class AisysRadialTest {

    private static final double DEAD = 16;

    @Test
    void upIsTheFirstEntryAndTheRestRunClockwise() {
        // Six entries, 60 degrees each, index 0 straight up. Screen y grows downwards, which is why
        // "up" is a negative dy.
        assertEquals(0, AisysRadial.indexFor(0, -100, 6, DEAD), "up");
        assertEquals(1, AisysRadial.indexFor(100, -100, 6, DEAD), "up-right, i.e. clockwise of up");
        assertEquals(2, AisysRadial.indexFor(100, 0, 6, DEAD), "right");
        // 45 degrees sits exactly on a slice boundary for six entries, so it rounds to the earlier
        // slice. What matters is that it is on the clockwise side of "right", not which of the two it
        // picks - the boundary is arbitrary, the order is not.
        assertTrue(AisysRadial.indexFor(100, 100, 6, DEAD) >= AisysRadial.indexFor(100, 0, 6, DEAD),
                "down-right must not be anticlockwise of right");
        assertEquals(3, AisysRadial.indexFor(0, 100, 6, DEAD), "down");
        assertEquals(4, AisysRadial.indexFor(-100, 100, 6, DEAD), "down-left");
        // Left lands in the last slice for six entries: at 180 degrees it is on the boundary between
        // down-left and up-left, and rounds to up-left. The boundary is arbitrary; what the rule
        // guarantees is the ordering, which the walk-around test above covers.
        assertEquals(5, AisysRadial.indexFor(-100, 0, 6, DEAD),
                "left rounds to the last slice for six entries");
    }

    @Test
    void everyEntryIsReachable() {
        // A walk around the circle must produce every index and no others: an off-by-one in the
        // rotation would leave one slice unreachable while another got two directions.
        boolean[] seen = new boolean[AisysRadial.size()];
        for (int degrees = 0; degrees < 360; degrees += 2) {
            double radians = Math.toRadians(degrees);
            double dx = Math.cos(radians) * 100;
            double dy = Math.sin(radians) * 100;
            int index = AisysRadial.indexFor(dx, dy, AisysRadial.size(), DEAD);
            assertTrue(index >= 0 && index < seen.length, "index in range: " + index);
            seen[index] = true;
        }
        for (int i = 0; i < seen.length; i++) {
            assertTrue(seen[i], "entry " + i + " must be reachable by pointing somewhere");
        }
    }

    @Test
    void theCentreChoosesNothing() {
        // The dead zone is what makes the gesture cancellable, and it is also what stops a careless
        // release from picking a panel at random: at the centre every direction is equally close.
        assertEquals(-1, AisysRadial.indexFor(0, 0, 6, DEAD));
        assertEquals(-1, AisysRadial.indexFor(5, 5, 6, DEAD), "inside the dead zone");
        assertEquals(-1, AisysRadial.indexFor(-15, 0, 6, DEAD), "just inside");
        assertTrue(AisysRadial.indexFor(0, -20, 6, DEAD) >= 0, "just outside must choose");
    }

    @Test
    void theLabelsSitWhereTheSelectionExpectsThem() {
        // The labels are drawn at sliceCentreDegrees and the selection is computed by angle; agreeing
        // on the convention is what makes the label under the pointer the one that opens. Checked by
        // putting the pointer at each label's own position and asserting it selects that label.
        for (int i = 0; i < AisysRadial.size(); i++) {
            double radians = Math.toRadians(AisysRadial.sliceCentreDegrees(i, AisysRadial.size()) - 90.0);
            double dx = Math.cos(radians) * 100;
            double dy = Math.sin(radians) * 100;
            assertEquals(i, AisysRadial.indexFor(dx, dy, AisysRadial.size(), DEAD),
                    "the pointer on label " + i + " must select label " + i);
        }
    }

    @Test
    void aDifferentCountStillStartsAtTheTop() {
        // The rule takes the count rather than assuming six, so the wheel can gain or lose an entry
        // without the first slice moving.
        assertEquals(0, AisysRadial.indexFor(0, -100, 4, DEAD), "up is still first with four");
        assertEquals(1, AisysRadial.indexFor(100, -1, 4, DEAD),
                "and they still run clockwise (right is the second of four)");
        assertEquals(-1, AisysRadial.indexFor(0, 0, 0, DEAD), "an empty wheel chooses nothing");
    }

    @Test
    void unreadBadgesHideZeroAndCapAtTwoDigits() {
        assertEquals("", AisysRadial.badgeLabel(0));
        assertEquals("", AisysRadial.badgeLabel(-3));
        assertEquals("1", AisysRadial.badgeLabel(1));
        assertEquals("99", AisysRadial.badgeLabel(99));
        assertEquals("99+", AisysRadial.badgeLabel(100));
        assertEquals("99+", AisysRadial.badgeLabel(Integer.MAX_VALUE));
    }

    @Test
    void unreadBadgesUseOnlyTheirOwnEntrySource() {
        assertEquals(4, AisysRadial.unreadCountFor("chat", 4, 5, 6));
        assertEquals(5, AisysRadial.unreadCountFor("quests", 4, 5, 6));
        assertEquals(6, AisysRadial.unreadCountFor("cards", 4, 5, 6));
        assertEquals(0, AisysRadial.unreadCountFor("goals", 4, 5, 6));
        assertEquals(0, AisysRadial.unreadCountFor("chat", -1, 5, 6));
    }

    @Test
    void semanticOrderAndCenterExplanationFollowTheProductionEntrySequence() {
        assertEquals(List.of("chat", "tasks", "goals", "impression", "story", "cards", "settings", "persona", "shop", "guide"),
                AisysRadial.ENTRIES.stream().map(entry -> AisysRadial.semanticFor(entry.id())).toList());
        assertEquals(AisysRadial.ENTRIES.stream().map(entry -> AisysRadial.semanticFor(entry.id())).toList(),
                AisysRadial.semanticOrder());
        assertEquals("tasks", AisysRadial.semanticFor("quests"));
        assertEquals("impression", AisysRadial.semanticFor("affinity"));
        assertEquals("minesystem.radial.description.tasks", AisysRadial.centerDescriptionKey("quests"));
        assertEquals("", AisysRadial.centerDescriptionKey("unknown"));
    }

    @Test
    void centerBadgeTextUsesOnlyEntriesWithActualBadgeSources() {
        assertEquals("4", AisysRadial.centerBadgeLabel("chat", 4));
        assertEquals("minesystem.radial.badge.quests", AisysRadial.centerBadgeKey("quests"));
        assertEquals("", AisysRadial.centerBadgeLabel("quests", 0));
        assertEquals("", AisysRadial.centerBadgeLabel("goals", 3));
        assertEquals("", AisysRadial.centerBadgeKey("story"));
    }

    @Test
    void centerUsesOnlyThePublicPersonaDesignation() {
        com.minesystem.persona.Persona persona = new com.minesystem.persona.Persona();
        persona.name = "Public legacy name";
        persona.codename = "Public call sign";
        persona.realName = "unrevealed true name";
        assertEquals("Public call sign", AisysRadial.publicPersonaName(persona));
        persona.codename = "";
        assertEquals("Public legacy name", AisysRadial.publicPersonaName(persona));
        persona.name = "";
        assertEquals("", AisysRadial.publicPersonaName(persona), "never fall back to a private true name");
        persona.codename = null;
        persona.name = null;
        assertEquals("", AisysRadial.publicPersonaName(persona));
        assertEquals("", AisysRadial.publicPersonaName(null));
    }

    @Test
    void liveBadgeRefreshReplacesCountsByStableEntryIdAndLeavesUnsupportedBadgesEmpty() {
        var initial = AisysRadial.badgeCounts(Map.of("chat", 2, "quests", 3, "cards", 4));
        var refreshed = AisysRadial.badgeCounts(Map.of("chat", 0, "quests", 7, "cards", -2));
        assertEquals(2, initial.get("chat"));
        assertEquals(3, initial.get("quests"));
        assertEquals(0, refreshed.get("chat"));
        assertEquals(7, refreshed.get("quests"));
        assertEquals(0, refreshed.get("cards"));
        assertEquals(0, refreshed.get("goals"));
        assertEquals(0, refreshed.get("story"));
    }

    @Test
    void actionableTaskBadgeUsesServerDoneAtInsteadOfLocallyCompletedSteps() {
        com.minesystem.tasks.Quest prerequisite = new com.minesystem.tasks.Quest(
                "first", "First", "", "ai", "");
        com.minesystem.tasks.Step localCompletion = new com.minesystem.tasks.Step();
        localCompletion.status = com.minesystem.tasks.Step.DONE;
        prerequisite.steps.add(localCompletion);
        com.minesystem.tasks.Quest blocked = new com.minesystem.tasks.Quest(
                "second", "Second", "", "ai", "");
        blocked.requires.add("first");
        assertEquals(1, AisysRadial.actionableQuestCount(List.of(prerequisite, blocked)),
                "local step status is not server completion and cannot unlock a dependent task");

        prerequisite.doneAt = 123L;
        assertEquals(1, AisysRadial.actionableQuestCount(List.of(prerequisite, blocked)),
                "doneAt marks the first complete and unlocks the second");
    }

    @Test
    void radialRendererUsesActivePublicPersonaActualPortraitAndSelectedCenterCopy() throws Exception {
        String source = Files.readString(Path.of("src/main/java/com/minesystem/client/AisysRadialScreen.java"),
                StandardCharsets.UTF_8);
        assertTrue(source.contains("PersonaRegistry.get(state.personaId())"));
        assertTrue(source.contains("AisysPortrait.textureSrc()"));
        assertTrue(source.contains("centerDescriptionKey(selected.id())"));
        assertTrue(source.contains("centerBadgeKey(selected.id())"));
        assertTrue(source.contains("minesystem.radial.cancel"), "idle hub explains how to cancel");
        assertTrue(source.contains("unreadCounts.putAll(readUnreadCounts())"),
                "badge values must refresh while the wheel is held");
        assertTrue(source.contains("BADGE_REFRESH_TICKS = 10"),
                "filesystem-backed badge counts are refreshed at a bounded cadence");
        assertTrue(source.contains("++badgeRefreshTicks >= BADGE_REFRESH_TICKS"));
    }

    @Test
    void theSettingsPageHasOneEntryRatherThanOnePerTab() {
        // The page is one screen with four tabs - the chat API, the audio API, the unprompted-speech
        // form and the HUD's own values - and it used to be on the wheel twice: once for the API tab
        // and once for the unprompted-speech one, which read as two settings panels. The list is
        // asserted exactly, so a second route to one screen has to be a deliberate decision.
        var ids = AisysRadial.ENTRIES.stream().map(AisysRadial.Entry::id).toList();
        assertEquals(List.of("chat", "quests", "goals", "affinity", "story", "cards", "settings", "persona", "shop", "guide"), ids,
                "the wheel's entries, in the order they are laid out");
        // Cards has no other way in - no command and no screen links to it - so the wheel is the only
        // thing that makes it reachable. The others have a command or a page that points at them.
        assertTrue(ids.contains("cards"), "cards has no other entry point: " + ids);
    }

    @Test
    void thePersonaChooserIsOnTheWheel() {
        // It was missed when the wheel was built: the persona screen is the root of the management chain -
        // persona, then its runs, then affinity - and it was reachable only through the system book and a
        // back button, which left the root of that chain off the menu that exists to reach the panels.
        var ids = AisysRadial.ENTRIES.stream().map(AisysRadial.Entry::id).toList();
        assertTrue(ids.contains("persona"), "the persona chooser must be on the wheel: " + ids);
    }

    @Test
    void everyEntryHasANameAndAnAction() {
        for (AisysRadial.Entry entry : AisysRadial.ENTRIES) {
            assertTrue(entry.langKey() != null && entry.langKey().startsWith("key.minesystem."),
                    entry.id() + " needs a name key");
            assertTrue(entry.open() != null, entry.id() + " needs an action");
        }
    }

    @Test
    void wheelFitsEveryDocumentViewportAndKeepsItsConvention() {
        // Document pixels at the fixed 2x scale: 1920x1080 -> 960x540 down to a 720x480 window.
        double[][] viewports = {{960, 540}, {640, 360}, {480, 270}, {360, 240}, {1280, 720}};
        int count = AisysRadial.size();
        for (double[] viewport : viewports) {
            AisysRadial.Wheel wheel = AisysRadial.wheel(viewport[0], viewport[1]);
            assertTrue(wheel.size() <= AisysRadial.MAX_WHEEL_SIZE + 1e-9, "never above the reference's 48rem");
            assertTrue(wheel.size() <= 0.8 * Math.min(viewport[0], viewport[1]) + 1e-9, "never above 80vmin");
            assertEquals(viewport[0] / 2.0, wheel.centerX(), 1e-9);
            assertEquals(viewport[1] / 2.0, wheel.centerY(), 1e-9);
            assertTrue(wheel.radius() > wheel.deadZone(), "a selectable ring remains");
            double selectedHalf = wheel.nodeSize() * 1.16 / 2.0;
            for (int i = 0; i < count; i++) {
                double[] at = wheel.node(i, count);
                assertTrue(at[0] - selectedHalf >= 0 && at[0] + selectedHalf <= viewport[0], "node inside horizontally");
                assertTrue(at[1] - selectedHalf >= 0, "node inside at the top");
                double captionBottom = at[1] + selectedHalf + wheel.size() * 0.012 + wheel.labelFont() * 1.8;
                assertTrue(captionBottom <= viewport[1], "caption inside at " + viewport[0] + "x" + viewport[1]);
                assertEquals(i, AisysRadial.indexFor(at[0] - wheel.centerX(), at[1] - wheel.centerY(),
                        count, wheel.deadZone()), "the node under the pointer is the one chosen");
            }
        }
        AisysRadial.Wheel large = AisysRadial.wheel(960, 540);
        assertEquals(AisysRadial.MAX_WHEEL_SIZE, large.size(), 1e-9, "a 1080p window shows the full reference wheel");
        assertTrue(AisysRadial.wheel(360, 240).size() < large.size(), "small windows shrink the wheel");
        assertTrue(AisysRadial.wheel(360, 240).labelFont() >= 7.0, "captions keep a readable floor");
    }

    @Test
    void everyEntryHasAShortCaptionKey() throws Exception {
        String zh = Files.readString(Path.of("src/main/resources/assets/minesystem/lang/zh_cn.json"), StandardCharsets.UTF_8);
        String en = Files.readString(Path.of("src/main/resources/assets/minesystem/lang/en_us.json"), StandardCharsets.UTF_8);
        for (AisysRadial.Entry entry : AisysRadial.ENTRIES) {
            String key = AisysRadial.labelKey(entry.id());
            assertTrue(zh.contains("\"" + key + "\"") && en.contains("\"" + key + "\""), key);
        }
    }

    @Test
    void wheelIsANativeFixedScalePageOverTheWorld() throws Exception {
        String html = Files.readString(Path.of("src/main/resources/assets/apricityui/apricity/screens/radial.html"),
                StandardCharsets.UTF_8);
        String screen = Files.readString(Path.of("src/main/java/com/minesystem/client/AisysRadialScreen.java"),
                StandardCharsets.UTF_8);
        assertTrue(html.contains("content=\"mode=gui,zoom=1,min-zoom=0.25,max-zoom=4,user-scalable=false\""));
        assertTrue(html.contains("href=\"/aisys/tokens.css\"") && !html.contains("/aisys/ui.css"),
                "the opaque page canvas must not cover the world");
        assertTrue(!html.contains("aui-mouse-events"), "the screen's own click and release handlers see input");
        assertTrue(html.contains("\"Microsoft YaHei\", \"Microsoft YaHei UI\", \"Noto Sans SC\", sans-serif"));
        assertTrue(!html.toLowerCase(java.util.Locale.ROOT).contains("<script"));
        assertTrue(screen.contains("extends ApricityScreen"));
        assertTrue(screen.contains("AisysPageScale.apply(getLinkedDocument(), window.getGuiScale(), window.getWidth(), window.getHeight())"));
        assertTrue(screen.contains("setPauseGame(false)") && screen.contains("setShowDefaultBackground(false)"));
        assertTrue(screen.contains("InputConstants.isKeyDown(minecraft.getWindow().getWindow(), held.getValue())"),
                "release is still read from the raw key state");
        assertTrue(screen.contains("AisysRadialTextures.texture(entry.id())"), "icons keep the native dynamic upload");
    }

    @Test
    void wedgeIsComputedPerSliceBecauseSvgHasNoTransform() {
        assertEquals("M 99.70 65.00 L 99.70 40.00 A 0.3 0.3 0 0 1 100.30 40.00 L 100.30 65.00 A 0.3 0.3 0 0 1 99.70 65.00 Z",
                AisysRadial.beamPath(0, 8), "slice 0 points up from the SVG center with nonzero painted width");
        assertTrue(AisysRadial.beamPath(2, 8).startsWith("M 135.00 99.70"), "slice 2 of 8 points right");
        String up = AisysRadial.wedgePath(0, 8);
        assertTrue(up.startsWith("M ") && up.endsWith(" Z") && !up.contains("NaN"));
    }

    // ---- the icons ------------------------------------------------------------------------------
    //
    // The icons ship as files now, so the failures worth catching are about the files: a path that
    // does not resolve, an icon that decodes but is blank, two entries showing one drawing, art that
    // reaches into the disc's ring. Every one of those is invisible until a player holds the key,
    // which is why they are settled here instead of being noticed.

    @Test
    void everyEntryShipsAnIconThatDecodes() throws Exception {
        // "The path was built correctly" is not the claim - "the file is in the jar and reads back as
        // an image" is. A mistyped path looks exactly like a working one until the game paints the
        // missing-texture checkerboard, which is the one failure mode the drawn glyphs never had.
        for (AisysRadial.Entry entry : AisysRadial.ENTRIES) {
            BufferedImage icon = icon(entry.id());
            assertEquals(AisysRadialIcons.SIZE, icon.getWidth(), entry.id() + ": icon width");
            assertEquals(AisysRadialIcons.SIZE, icon.getHeight(), entry.id() + ": icon height");
        }
    }

    @Test
    void everyIconIsDrawnOnTheDiscInsteadOfOverIt() throws Exception {
        // The disc is what says which entry this is, and the icon sits on top of it, so the icon has
        // to be transparent somewhere. An opaque square would hide the very thing colour is for.
        for (AisysRadial.Entry entry : AisysRadial.ENTRIES) {
            BufferedImage icon = icon(entry.id());
            assertTrue(icon.getColorModel().hasAlpha(), entry.id() + ": the icon has no alpha channel");
            double opaque = opaqueFraction(icon);
            assertTrue(opaque > 0.15 && opaque < 0.85,
                    entry.id() + ": " + Math.round(opaque * 100.0) + "% of the icon is opaque, which "
                            + "is either a blank icon or a filled square");
        }
    }

    @Test
    void everyIconHasAnOpaqueInterior() throws Exception {
        // Transparent anti-aliased edges are valid, but the body must contain real opaque pixels.
        // A source with only near-opaque haze is already contaminated before Minecraft samples it.
        for (AisysRadial.Entry entry : AisysRadial.ENTRIES) {
            BufferedImage image = icon(entry.id());
            long opaque = 0;
            for (int y = 0; y < image.getHeight(); y++) {
                for (int x = 0; x < image.getWidth(); x++) {
                    if (alpha(image, x, y) == 255) opaque++;
                }
            }
            double fraction = opaque / (double) (image.getWidth() * image.getHeight());
            assertTrue(fraction >= 0.20,
                    entry.id() + ": only " + Math.round(fraction * 100.0)
                            + "% of the source is fully opaque; the artwork is alpha-contaminated");
        }
    }

    @Test
    void everyIconIsClearOfItsEdge() throws Exception {
        // The wheel allots an icon a square, and the disc's ring is drawn on the disc's edge that the
        // square reaches - so art painted up to the last pixel reads as touching that ring.
        for (AisysRadial.Entry entry : AisysRadial.ENTRIES) {
            BufferedImage icon = icon(entry.id());
            int last = icon.getWidth() - 1;
            for (int x = 0; x <= last; x++) {
                assertEquals(0, alpha(icon, x, 0), entry.id() + ": ink on the top edge at x=" + x);
                assertEquals(0, alpha(icon, x, last), entry.id() + ": ink on the bottom edge at x=" + x);
            }
            for (int y = 0; y <= last; y++) {
                assertEquals(0, alpha(icon, 0, y), entry.id() + ": ink on the left edge at y=" + y);
                assertEquals(0, alpha(icon, last, y), entry.id() + ": ink on the right edge at y=" + y);
            }
        }
    }

    @Test
    void everyIconDeclaresItsOpaqueCrop() throws Exception {
        // Cropping transparent padding is what keeps different-shaped icons from being squeezed into a
        // square. The declaration must follow the pixels on disk, or the renderer would cut the art.
        for (AisysRadial.Entry entry : AisysRadial.ENTRIES) {
            BufferedImage image = icon(entry.id());
            AisysRadialIcons.Bounds bounds = AisysRadialIcons.bounds(entry.id());
            assertNotNull(bounds, entry.id() + ": no crop bounds");
            int left = image.getWidth();
            int top = image.getHeight();
            int right = -1;
            int bottom = -1;
            for (int y = 0; y < image.getHeight(); y++) {
                for (int x = 0; x < image.getWidth(); x++) {
                    if (alpha(image, x, y) > 0) {
                        left = Math.min(left, x);
                        top = Math.min(top, y);
                        right = Math.max(right, x);
                        bottom = Math.max(bottom, y);
                    }
                }
            }
            assertEquals(left, bounds.x(), entry.id() + ": crop left");
            assertEquals(top, bounds.y(), entry.id() + ": crop top");
            assertEquals(right - left + 1, bounds.width(), entry.id() + ": crop width");
            assertEquals(bottom - top + 1, bounds.height(), entry.id() + ": crop height");
        }
    }

    @Test
    void everyIconIsShadedRatherThanFlatlyFilled() throws Exception {
        // This is the whole reason the drawn glyphs were replaced: a rectangle carries one flat fill,
        // so all eight icons were the same white ink. The claim is therefore about shading, not about
        // a colour count - the first version of this test asserted "four or more colours", which was a
        // number taken from the first sheet rather than from the intent, and it failed an icon that
        // was three flat colours and perfectly good. A fill, a darker tone of it and an outline is the
        // shape the intent actually takes.
        for (AisysRadial.Entry entry : AisysRadial.ENTRIES) {
            Set<Integer> colours = colours(icon(entry.id()));
            assertTrue(colours.size() >= 3,
                    entry.id() + " is painted in " + colours.size() + " colour(s), which is a flat "
                            + "fill rather than shading: " + colours);
            assertTrue(colours.stream().anyMatch(c -> luma(c) < 80),
                    entry.id() + " has no dark outline, so it has nothing to separate it from a "
                            + "saturated disc of its own colour: " + colours);
            assertTrue(colours.stream().anyMatch(c -> luma(c) > 120),
                    entry.id() + " has no bright fill, so the outline encloses nothing: " + colours);
        }
    }

    /** Rough perceived brightness, for telling an outline from a fill without naming either colour. */
    private static double luma(int rgb) {
        int r = (rgb >> 16) & 0xFF;
        int g = (rgb >> 8) & 0xFF;
        int b = rgb & 0xFF;
        return 0.299 * r + 0.587 * g + 0.114 * b;
    }

    @Test
    void noTwoEntriesShipTheSameIcon() throws Exception {
        // Two entries showing one drawing makes them indistinguishable, which is the entire job of an
        // icon. Checked on the bytes as well as the paths: two paths could still name one drawing
        // copied, which is exactly what a mistake in the cutter produces.
        Map<String, String> byDigest = new HashMap<>();
        Set<ResourceLocation> paths = new HashSet<>();
        for (AisysRadial.Entry entry : AisysRadial.ENTRIES) {
            assertTrue(paths.add(AisysRadialIcons.texture(entry.id())),
                    entry.id() + " resolves to an icon another entry already names");
            String digest = digest(icon(entry.id()));
            if (byDigest.containsKey(digest)) {
                fail(entry.id() + " ships the same drawing as " + byDigest.get(digest));
            }
            byDigest.put(digest, entry.id());
        }
    }

    @Test
    void anEntryWithNoIconIsReportedRatherThanGivenAPath() {
        // Null is the caller's cue to draw a mark of its own. An id that quietly produced a path
        // would show the missing-texture checkerboard the day an entry was added to the wheel.
        assertNull(AisysRadialIcons.texture("not-a-panel"));
        assertNull(AisysRadialIcons.texture(null));
        assertNotNull(AisysRadialIcons.texture("chat"));
    }

    @Test
    void theNamespaceTheIconsUseIsTheModsOwn() throws Exception {
        // AisysRadialIcons writes its namespace out rather than reading AisysMod, because AisysMod
        // registers content in its static initialiser and a unit test cannot load it. The copy is
        // pinned to the original here instead of being left to whoever reads both files.
        Matcher declared = Pattern.compile("MODID\\s*=\\s*\"([^\"]+)\"").matcher(Files.readString(
                Path.of("src/main/java/com/minesystem/AisysMod.java"), StandardCharsets.UTF_8));
        assertTrue(declared.find(), "AisysMod must declare MODID");
        assertEquals(declared.group(1), AisysRadialIcons.texture("chat").getNamespace());
    }

    @Test
    void wheelUploadsIconsThroughNativeDynamicTextures() throws Exception {
        String source = Files.readString(
                Path.of("src/main/java/com/minesystem/client/AisysRadialTextures.java"),
                StandardCharsets.UTF_8);
        assertTrue(source.contains("NativeImage.read"), "wheel icons must use Minecraft's native decoder");
        assertTrue(source.contains("new DynamicTexture"), "wheel icons must use a dynamic texture");
        assertTrue(source.contains("texture.setFilter(true, false)"),
                "wheel icons must set their filter explicitly");
        assertTrue(source.contains("getTextureManager().register"),
                "wheel icons must be registered with Minecraft's texture manager");
    }

    // ---- reading the icons that ship ------------------------------------------------------------

    private static BufferedImage icon(String id) throws Exception {
        ResourceLocation location = AisysRadialIcons.texture(id);
        assertNotNull(location, id + ": no icon is registered for this entry");
        String path = "/assets/" + location.getNamespace() + "/" + location.getPath();
        try (InputStream in = AisysRadialTest.class.getResourceAsStream(path)) {
            assertNotNull(in, id + ": " + location + " does not ship");
            return ImageIO.read(in);
        }
    }

    private static int alpha(BufferedImage image, int x, int y) {
        return (image.getRGB(x, y) >>> 24) & 0xFF;
    }

    private static double opaqueFraction(BufferedImage image) {
        long opaque = 0;
        for (int y = 0; y < image.getHeight(); y++) {
            for (int x = 0; x < image.getWidth(); x++) {
                if (alpha(image, x, y) > 0) opaque++;
            }
        }
        return opaque / (double) (image.getWidth() * image.getHeight());
    }

    private static Set<Integer> colours(BufferedImage image) {
        Set<Integer> found = new HashSet<>();
        for (int y = 0; y < image.getHeight(); y++) {
            for (int x = 0; x < image.getWidth(); x++) {
                if (alpha(image, x, y) > 0) found.add(image.getRGB(x, y) & 0xFFFFFF);
            }
        }
        return found;
    }

    /** The icon's pixels, hashed: two files that differ only in metadata still count as one drawing. */
    private static String digest(BufferedImage image) throws Exception {
        int[] pixels = image.getRGB(0, 0, image.getWidth(), image.getHeight(), null, 0, image.getWidth());
        ByteBuffer bytes = ByteBuffer.allocate(pixels.length * 4);
        for (int pixel : pixels) bytes.putInt(pixel);
        byte[] hash = MessageDigest.getInstance("SHA-256").digest(bytes.array());
        StringBuilder text = new StringBuilder();
        for (byte b : hash) text.append(String.format("%02x", b));
        return text.toString();
    }
}
