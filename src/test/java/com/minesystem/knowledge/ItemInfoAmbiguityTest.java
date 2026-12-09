package com.minesystem.knowledge;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * "Not found" and "matched several" are different answers and must not be confused.
 *
 * <p>The case that prompted this: 「蛙明灯」 matches no single item because the Chinese
 * name covers three blocks (ochre/verdant/pearlescent froglight). The tool used to
 * report "Item not found", so the model apologised and speculated about translation
 * differences while the answer sat within reach. A family name must produce candidates.
 */
class ItemInfoAmbiguityTest {

    @Test
    void nothingMatchedReadsAsAbsent() {
        assertTrue(ItemInfoTool.missing("完全不存在的东西").contains("not found"));
    }

    @Test
    void aFamilyNameListsCandidatesInsteadOfClaimingAbsence() {
        String text = ItemInfoTool.candidateList("蛙明灯",
                List.of("赭色蛙明灯 (minecraft:ochre_froglight)",
                        "青翠蛙明灯 (minecraft:verdant_froglight)",
                        "珠光蛙明灯 (minecraft:pearlescent_froglight)"),
                3);

        assertFalse(text.contains("not found"), "an existing item must not read as absent: " + text);
        assertTrue(text.contains("ochre_froglight"), text);
        assertTrue(text.contains("verdant_froglight"), text);
        assertTrue(text.contains("pearlescent_froglight"), text);
        assertTrue(text.contains("matches 3 items"), text);
    }

    @Test
    void itAsksWhichOneRatherThanGuessing() {
        String text = ItemInfoTool.candidateList("蛙明灯",
                List.of("赭色蛙明灯 (minecraft:ochre_froglight)"), 3);
        // Narrowing it down is asked for once, in the description, rather than in every list.
        assertTrue(new ItemInfoTool().description().contains("ask again with its id"));
        // More matched than were listed, so the reply must not imply the list is complete.
        assertTrue(text.contains("the first 1"), text);
    }

    @Test
    void aCompleteListDoesNotSayThereAreMore() {
        String text = ItemInfoTool.candidateList("蛙明灯",
                List.of("赭色蛙明灯 (minecraft:ochre_froglight)"), 1);
        assertFalse(text.contains("the first"), "a complete list must not imply truncation: " + text);
    }
}
