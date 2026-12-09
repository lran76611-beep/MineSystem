package com.minesystem.client;

import com.minesystem.AisysMod;
import net.minecraft.client.Minecraft;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;

import com.minesystem.persona.Persona;
import com.minesystem.tasks.Quest;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.List;
import java.util.Locale;

/**
 * The radial menu: which panels exist, in which order, and which one a direction selects.
 *
 * <p>One held key instead of a key per panel. The panels wanted their own bindings, which filled
 * the controls list and forced the player to remember a collection of letters; a wheel is one letter
 * and a direction, and it scales as another panel is added.
 *
 * <p>The selection rule is a pure function of the mouse position, so it can be checked without a
 * screen: {@link #indexFor} takes the vector from the wheel's centre and the entry count.
 */
@OnlyIn(Dist.CLIENT)
public final class AisysRadial {

    /**
     * One panel on the wheel.
     *
     * @param id       stable key, used both for the glyph ({@link AisysRadialIcons}) and in tests
     * @param langKey  the name shown, from the lang files
     * @param colour   the entry's own colour, for its disc and glyph. One colour per panel is what makes the
     *                 wheel readable before anything is read: shape says which is which once known, colour
     *                 says it at a glance.
     * @param open     how to open the panel, called on the client thread after release
     */
    public record Entry(String id, String langKey, int colour, Runnable open) {
    }

    /**
     * The wheel's entries, clockwise from the top.
     *
     * <p>Ordered by how often they are wanted rather than by importance: chat first because it is the
     * one panel a player opens mid-play, then the two that show progress, then reference, then the two
     * settings panels.
     */
    public static final List<Entry> ENTRIES = List.of(
            new Entry("chat", "key.minesystem.chat", 0xFF4FB3D9,
                    () -> com.minesystem.client.ui.AuiPageTransition.navigate(AisysChatScreen::new, "")),
            new Entry("quests", "key.minesystem.quests", 0xFF5FC97E,
                    () -> com.minesystem.client.ui.AuiPageTransition.navigate(AisysQuestScreen::new, "")),
            new Entry("goals", "key.minesystem.goals", 0xFFE8685C,
                    () -> com.minesystem.client.ui.AuiPageTransition.navigate(AisysGoalsScreen::new, "")),
            new Entry("affinity", "key.minesystem.affinity", 0xFFE58C9B,
                    AisysAffinityScreen::open),
            new Entry("story", "key.minesystem.story", 0xFFE0B45B,
                    AisysStoryScreen::open),
            new Entry("cards", "key.minesystem.cards", 0xFFB98BE0,
                    AisysRadial::openCardsFromWheel),
            // One entry for the whole settings page, which is one screen with four tabs: the chat API,
            // the audio API, the unprompted-speech form and the HUD's own values. It used to be two
            // entries - one for the API tab and one for the unprompted-speech tab - so the same screen
            // appeared on the wheel twice and read as two settings panels. A tab is chosen inside the
            // page; the wheel is for choosing the page.
            new Entry("settings", "key.minesystem.settings", 0xFF7FA6C9,
                    () -> com.minesystem.client.ui.AuiPageTransition.navigate(AisysSettingsScreen::new, "")),
            // The persona screen is the root of the management chain - persona, then its runs, then
            // affinity - and it was reachable only through the system book and a back button. Putting the
            // root on the wheel makes the whole chain one gesture away.
            new Entry("persona", "key.minesystem.persona", 0xFFE87BA8, AisysPersonaScreen::open),
            // Spends the points quests pay; last, as the newest panel. Its icon is still to be drawn,
            // so the wheel draws its own fallback for it (AisysRadialIcons has no "shop" yet).
            new Entry("shop", "key.minesystem.shop", 0xFFD9A441, AisysShopScreen::open),
            new Entry("guide", "key.minesystem.guide", 0xFF45C4B0, AisysGuideScreen::open));

    /** How many entries the wheel has. */
    public static int size() {
        return ENTRIES.size();
    }

    /** Formats the compact count shown on a wheel entry, or an empty string when there is nothing new. */
    static String badgeLabel(int count) {
        if (count <= 0) return "";
        return count > 99 ? "99+" : Integer.toString(count);
    }

    /** Selects the unread source for the three entries that can receive a badge. */
    static int unreadCountFor(String id, int chat, int quests, int cards) {

        if ("chat".equals(id)) return Math.max(0, chat);
        if ("quests".equals(id)) return Math.max(0, quests);
        if ("cards".equals(id)) return Math.max(0, cards);
        return 0;
    }

    /** Human-facing panel meaning, distinct from stable implementation IDs such as "quests". */
    static String semanticFor(String id) {
        return switch (id == null ? "" : id) {
            case "chat" -> "chat";
            case "quests" -> "tasks";
            case "goals" -> "goals";
            case "affinity" -> "impression";
            case "story" -> "story";
            case "cards" -> "cards";
            case "settings" -> "settings";
            case "persona" -> "persona";
            case "shop" -> "shop";
            case "guide" -> "guide";
            default -> "";
        };
    }

    /** The semantic clockwise sequence derived from the actual production entry list. */
    static List<String> semanticOrder() {
        return ENTRIES.stream().map(entry -> semanticFor(entry.id())).toList();
    }

    /** Localization key for the selected entry's center explanation, or empty for an unknown id. */
    static String centerDescriptionKey(String id) {
        String semantic = semanticFor(id);
        return semantic.isEmpty() ? "" : "minesystem.radial.description." + semantic;
    }

    /** Only entries with real badge sources advertise a center badge. */
    static String centerBadgeLabel(String id, int count) {
        if (!"chat".equals(id) && !"quests".equals(id) && !"cards".equals(id)) return "";
        return badgeLabel(count);
    }
    /** Specific explanatory text for the actual source behind a center badge. */
    static String centerBadgeKey(String id) {
        return switch (id == null ? "" : id) {
            case "chat" -> "minesystem.radial.badge.chat";
            case "quests" -> "minesystem.radial.badge.quests";
            case "cards" -> "minesystem.radial.badge.cards";
            default -> "";
        };
    }

    /** Public designation only; the private true name is never a radial-menu label. */
    static String publicPersonaName(Persona persona) {
        if (persona == null) return "";
        String codename = persona.codename == null ? "" : persona.codename.strip();
        return !codename.isEmpty() ? codename : persona.name == null ? "" : persona.name.strip();
    }

    /** Normalizes state-backed counts to the menu's stable entry IDs. */
    static Map<String, Integer> badgeCounts(Map<String, Integer> counts) {
        Map<String, Integer> normalized = new LinkedHashMap<>();
        for (Entry entry : ENTRIES) {
            Integer value = counts == null ? null : counts.get(entry.id());
            normalized.put(entry.id(), Math.max(0, value == null ? 0 : value));
        }
        return Map.copyOf(normalized);
    }

    /** Number of actionable, unfinished tasks, using the server lifecycle timestamp as truth. */
    static int actionableQuestCount(List<Quest> quests) {
        if (quests == null || quests.isEmpty()) return 0;
        int count = 0;
        for (Quest quest : quests) {
            if (quest == null || quest.isAbandoned() || quest.doneAt > 0L) continue;
            if (prerequisitesDoneOnServer(quest, quests)) count++;
        }
        return count;
    }

    private static boolean prerequisitesDoneOnServer(Quest quest, List<Quest> quests) {
        if (quest.requires == null || quest.requires.isEmpty()) return true;
        int needed = quest.requiredCount();
        int satisfied = 0;
        for (String required : quest.requires) {
            Quest prerequisite = null;
            for (Quest candidate : quests) {
                if (candidate != null && required != null && required.equals(candidate.id)) {
                    prerequisite = candidate;
                    break;
                }
            }
            // A prerequisite removed from the current line no longer blocks this task.
            if (prerequisite == null || prerequisite.doneAt > 0L) {
                if (++satisfied >= needed) return true;
            }
        }
        return satisfied >= needed;
    }

    private AisysRadial() {
    }

    /**
     * The slice a direction points at, or -1 when the cursor is too close to the centre to choose.
     *
     * <p>Slot 0 is straight up and the indices advance clockwise, so "up" is always the first entry
     * whatever the count - which is what makes the layout predictable without a legend.
     *
     * <p>The dead zone is the point of this function: at the centre every direction is equally close,
     * so a careless release would pick a panel at random. Inside {@code deadZone} nothing is selected
     * and releasing opens nothing, which is also how a player cancels.
     *
     * @param dx       cursor x minus the wheel's centre x
     * @param dy       cursor y minus the wheel's centre y
     * @param count    entries on the wheel
     * @param deadZone radius, in the same units as dx/dy, inside which nothing is chosen
     * @return the entry index, or -1 for "no choice"
     */
    public static int indexFor(double dx, double dy, int count, double deadZone) {
        if (count <= 0) return -1;
        double distance = Math.sqrt(dx * dx + dy * dy);
        if (distance < deadZone) return -1;
        // atan2 measures from the positive x axis anticlockwise, and screen y grows downwards; the
        // wheel measures clockwise from straight up. Adding a quarter turn converts the first into the
        // second, and the sign works out without a further negation - checked against a real direction
        // (up is 0, right is a quarter of the way round), because getting it backwards silently makes
        // every direction open the neighbouring panel.
        double angle = Math.atan2(dy, dx);
        double fromTop = Math.toDegrees(angle) + 90.0;
        double clockwise = (fromTop % 360.0 + 360.0) % 360.0;
        double slice = 360.0 / count;
        // Rounding, not truncation, so a direction is chosen by the slice it is nearest to rather than
        // by which side of a boundary it fell on.
        int index = (int) Math.round(clockwise / slice) % count;
        return index;
    }

    /** The middle of a slice, in degrees clockwise from straight up. Used to place the labels. */
    public static double sliceCentreDegrees(int index, int count) {
        if (count <= 0) return 0.0;
        return (360.0 / count) * index;
    }

    /** Largest wheel edge in document pixels: the reference's 48rem at the pages' 9px rem. */
    public static final double MAX_WHEEL_SIZE = 432.0;
    /** The reference's proportions of the wheel edge. */
    public static final double NODE_RADIUS = 0.38, DEAD_ZONE = 0.13, NODE_SIZE = 0.155, HUB_SIZE = 0.34;
    /**
     * How far below the centre the lowest caption reaches, as a fraction of the wheel edge: ring radius,
     * the selected (1.16x) node's half, the caption gap and one caption line. Fitting this inside half the
     * viewport keeps the bottom caption on screen in short windows.
     */
    static final double VERTICAL_EXTENT = NODE_RADIUS + NODE_SIZE * 1.16 / 2.0 + 0.012 + 0.045;
    private static final double SAFE_MARGIN = 8.0;

    /**
     * One wheel, in AUI document pixels. The page is held at the fixed 2x scale, so these numbers are
     * the same physical size at every Minecraft GUI scale; only the window size changes them.
     *
     * <p>Font sizes keep a readable floor: at the smallest wheels the reference's proportional text would
     * drop below what a 2x document pixel can carry.
     */
    public record Wheel(double centerX, double centerY, double size, double radius, double deadZone,
                        double nodeSize, double hubSize, double avatarSize, double labelFont,
                        double titleFont, double descFont, double badgeSize, double badgeFont,
                        double keySize, double keyFont) {
        /** A node's centre, clockwise from straight up - the same convention {@link #indexFor} reads. */
        public double[] node(int index, int count) {
            if (count <= 0) return new double[]{centerX, centerY};
            double radians = Math.toRadians(sliceCentreDegrees(index, count) - 90.0);
            return new double[]{centerX + Math.cos(radians) * radius, centerY + Math.sin(radians) * radius};
        }
    }

    /** Fits the reference wheel (80vmin, at most 48rem) into a viewport, keeping every caption visible. */
    public static Wheel wheel(double viewportWidth, double viewportHeight) {
        double width = Double.isFinite(viewportWidth) && viewportWidth > 0 ? viewportWidth : 1.0;
        double height = Double.isFinite(viewportHeight) && viewportHeight > 0 ? viewportHeight : 1.0;
        double size = Math.min(0.8 * Math.min(width, height), MAX_WHEEL_SIZE);
        size = Math.min(size, Math.max(1.0, height / 2.0 - SAFE_MARGIN) / VERTICAL_EXTENT);
        size = Math.min(size, Math.max(1.0, width / 2.0 - SAFE_MARGIN) / (NODE_RADIUS + NODE_SIZE * 1.16 / 2.0));
        size = Math.max(1.0, size);
        return new Wheel(width / 2.0, height / 2.0, size, size * NODE_RADIUS, size * DEAD_ZONE,
                size * NODE_SIZE, size * HUB_SIZE, size * 0.085,
                Math.max(7.0, size * 0.026), Math.max(9.0, size * 0.036), Math.max(7.0, size * 0.022),
                Math.max(9.0, size * 0.04), Math.max(6.5, size * 0.024),
                Math.max(8.0, size * 0.032), Math.max(6.0, size * 0.018));
    }

    /** Short wheel caption (the reference's 对话/任务/...), distinct from the key-binding name. */
    static String labelKey(String id) {
        String semantic = semanticFor(id);
        return semantic.isEmpty() ? "" : "minesystem.radial.label." + semantic;
    }

    /** The highlighted wedge around (100,100) in a zero-origin viewBox; SVG here has no transform. */
    public static String wedgePath(int index, int count) {
        double centre = Math.toRadians(AisysRadial.sliceCentreDegrees(index, count) - 90.0);
        double half = Math.PI / Math.max(1, count);
        double r0 = 22, r1 = 98;
        return String.format(Locale.ROOT, "M %.2f %.2f L %.2f %.2f A %.0f %.0f 0 0 1 %.2f %.2f L %.2f %.2f A %.0f %.0f 0 0 0 %.2f %.2f Z",
                100 + Math.cos(centre - half) * r0, 100 + Math.sin(centre - half) * r0,
                100 + Math.cos(centre - half) * r1, 100 + Math.sin(centre - half) * r1,
                r1, r1, 100 + Math.cos(centre + half) * r1, 100 + Math.sin(centre + half) * r1,
                100 + Math.cos(centre + half) * r0, 100 + Math.sin(centre + half) * r0,
                r0, r0, 100 + Math.cos(centre - half) * r0, 100 + Math.sin(centre - half) * r0);
    }

    /** A filled round-ended beam: AUI skips zero-area path bounds for axis-aligned strokes. */
    public static String beamPath(int index, int count) {
        double a = Math.toRadians(AisysRadial.sliceCentreDegrees(index, count) - 90.0);
        double x0 = 100 + Math.cos(a) * 35, y0 = 100 + Math.sin(a) * 35;
        double x1 = 100 + Math.cos(a) * 60, y1 = 100 + Math.sin(a) * 60;
        double nx = -Math.sin(a) * 0.3, ny = Math.cos(a) * 0.3;
        return String.format(Locale.ROOT,
                "M %.2f %.2f L %.2f %.2f A 0.3 0.3 0 0 1 %.2f %.2f L %.2f %.2f A 0.3 0.3 0 0 1 %.2f %.2f Z",
                x0 - nx, y0 - ny, x1 - nx, y1 - ny, x1 + nx, y1 + ny,
                x0 + nx, y0 + ny, x0 - nx, y0 - ny);
    }

    /** True when the companion is online, so the wheel has something to open. */
    public static boolean available() {
        com.minesystem.state.CompanionContext context = AisysMod.companion();
        return context != null && context.isActivated();
    }

    /** Opens the entry at an index, if there is one. */
    public static void open(int index) {
        if (index < 0 || index >= ENTRIES.size()) return;
        ENTRIES.get(index).open().run();
    }

    /**
     * Opens the knowledge-card library from the radial wheel. When any card is unread or recently
     * mentioned, clears active search/tag filters and selects the most recent one so the player
     * lands straight on the card the wheel badge advertised.
     */
    static void openCardsFromWheel() {
        prepareCardsSelectionForWheel();
        com.minesystem.client.ui.AuiPageTransition.navigate(AisysCardsScreen::new, "");
    }

    static void prepareCardsSelectionForWheel() {
        List<com.minesystem.knowledge.KnowledgeCard> attention =
                com.minesystem.knowledge.CardStore.unreadCards();
        if (!attention.isEmpty()) {
            com.minesystem.client.ui.AisysCardsUi.setQuery("");
            com.minesystem.client.ui.AisysCardsUi.clearTags();
            com.minesystem.client.ui.AisysCardsUi.select(attention.get(0).id);
        }
    }
}
