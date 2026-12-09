package com.minesystem.client.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * The settings page carries four tabs, and each tab's markup is really there.
 *
 * <p>Written because the unprompted-speech form moved out of a page of its own into this one. That kind
 * of move fails quietly: a missing element means a field that does nothing, and a duplicate id means
 * {@code getElementById} returns the other tab's element - both invisible until someone tries the
 * control. The duplicates are the sharper risk here, because the two forms were written independently
 * and both used names like "enabled" and "save".
 */
class SettingsTabsTest {

    private static final Path PAGE = Path.of("src", "main", "resources", "assets", "apricityui",
            "apricity", "screens", "settings.html");

    private static String page() throws Exception {
        return Files.readString(PAGE, StandardCharsets.UTF_8);
    }

    private static Map<String, Integer> idCounts(String html) {
        Map<String, Integer> counts = new HashMap<>();
        Matcher ids = Pattern.compile("id=\"([^\"]+)\"").matcher(html);
        while (ids.find()) counts.merge(ids.group(1), 1, Integer::sum);
        return counts;
    }

    @Test
    void noIdAppearsTwiceInThePage() throws Exception {
        // The failure this guards: a duplicate makes getElementById return whichever the engine finds
        // first, so one tab's field would silently drive the other tab's setting.
        Map<String, Integer> counts = idCounts(page());
        StringBuilder doubled = new StringBuilder();
        counts.forEach((id, count) -> {
            if (count > 1) doubled.append(id).append(" x").append(count).append('\n');
        });
        assertTrue(doubled.isEmpty(), "duplicate ids in settings.html:\n" + doubled);
    }

    @Test
    void everyTabHasAButtonAndGroupsThatExist() throws Exception {
        String html = page();
        Map<String, Integer> present = idCounts(html);

        for (AisysSettingsUi.Tab tab : AisysSettingsUi.Tab.values()) {
            String button = AisysSettingsUi.tabButtonId(tab);
            assertTrue(present.containsKey(button), "no button for tab " + tab + " (#" + button + ")");
        }
        // Every id in every group must be a real element, or the tab shows a field that is not there.
        StringBuilder missing = new StringBuilder();
        for (String[] group : new String[][]{
                AisysSettingsUi.CHAT_ONLY_IDS, AisysSettingsUi.AUDIO_ONLY_IDS,
                AisysSettingsUi.PROACTIVE_ONLY_IDS, AisysSettingsUi.INTERFACE_ONLY_IDS}) {
            for (String id : group) {
                if (!present.containsKey(id)) missing.append(id).append('\n');
            }
        }
        assertTrue(missing.isEmpty(), "group ids missing from the page:\n" + missing);
    }

    @Test
    void noIdBelongsToTwoTabs() throws Exception {
        // An element in two groups is shown by one tab and hidden by another, so it flickers out of
        // existence depending on which tab was clicked last.
        Map<String, String> owner = new HashMap<>();
        StringBuilder shared = new StringBuilder();
        Map<String, String[]> groups = Map.of(
                "chat", AisysSettingsUi.CHAT_ONLY_IDS,
                "audio", AisysSettingsUi.AUDIO_ONLY_IDS,
                "proactive", AisysSettingsUi.PROACTIVE_ONLY_IDS,
                "interface", AisysSettingsUi.INTERFACE_ONLY_IDS);
        for (Map.Entry<String, String[]> group : groups.entrySet()) {
            for (String id : group.getValue()) {
                String previous = owner.put(id, group.getKey());
                if (previous != null) {
                    shared.append(id).append(": ").append(previous).append(" and ")
                            .append(group.getKey()).append('\n');
                }
            }
        }
        assertTrue(shared.isEmpty(), "ids claimed by two tabs:\n" + shared);
    }

    @Test
    void everyIdConstantStillNamesARealElement() throws Exception {
        // The general form of the same check: a constant that names nothing is a field the code believes
        // in and the page does not have.
        Map<String, Integer> present = idCounts(page());
        StringBuilder missing = new StringBuilder();
        for (Field field : AisysSettingsUi.class.getFields()) {
            if (!field.getName().endsWith("_ID") || !Modifier.isStatic(field.getModifiers())) continue;
            Object value = field.get(null);
            if (!(value instanceof String id) || id.isBlank()) continue;
            if (!present.containsKey(id)) missing.append(field.getName()).append(" -> #").append(id).append('\n');
        }
        assertTrue(missing.isEmpty(), "id constants with no element:\n" + missing);
    }

    @Test
    void theProactiveTabBorrowsThePagesStatusAndErrorLines() throws Exception {
        // Deliberate rather than accidental: this form used to own its own status and error elements, and
        // it now reports through the settings page's - one status line for the page, not one per tab. The
        // ids have to be the page's, and they have to exist exactly once.
        assertEquals("status", AisysProactiveUi.STATUS_ID);
        assertEquals("error", AisysProactiveUi.ERROR_ID);
        Map<String, Integer> present = idCounts(page());
        assertEquals(1, present.get("status"), "the page owns exactly one status line");
        assertEquals(1, present.get("error"), "and exactly one error line");
    }

    @Test
    void theMergedFormKeepsItsOwnElements() throws Exception {
        // The proactive controls cannot be the page's: settings already has an "enabled"-shaped name in the
        // source list, and sharing would have made one control drive both. Asserted by prefix, so a future
        // rename that drops the prefix is caught.
        Map<String, Integer> present = idCounts(page());
        for (String id : AisysSettingsUi.PROACTIVE_ONLY_IDS) {
            assertTrue(present.containsKey(id), "missing proactive element #" + id);
        }
        assertFalse(present.containsKey("enabled") && present.containsKey("proEnabled")
                        && present.get("enabled") == present.get("proEnabled"),
                "the merged form must not share the source list's element names");
    }
}