package com.minesystem.agent;

import com.minesystem.knowledge.ReceiptText;
import com.google.gson.JsonParser;
import net.minecraft.locale.Language;
import org.junit.jupiter.api.Test;
import java.nio.file.Files;
import java.nio.file.Path;
import static org.junit.jupiter.api.Assertions.*;

class LocalizedPlanningLookupTest {
    @Test void shippedEmptyReceiptsStopInBothLanguagesButSharedTitlePrefixesRemainProductive() throws Exception {
        Language previous = Language.getInstance();
        try {
            for (String locale : new String[]{"en_us", "zh_cn"}) {
                install(locale);
                for (String key : new String[]{"wiki.none", "wiki.empty", "mcmod.noResults", "mcmod.noMod", "mcmod.noEntries"}) {
                    String fullKey = "minesystem.receipt." + key;
                    String empty = ReceiptText.t(fullKey, "fixture", "fixture-two");
                    PlanningLookupGuard guard = new PlanningLookupGuard();
                    assertTrue(ReceiptText.startsWithPhrase(empty + "\nSource: fixture", fullKey));
                    assertFalse(guard.after("wiki_query", empty));
                    assertFalse(guard.after("wiki_query", empty));
                    assertTrue(guard.after("wiki_query", empty), locale + ": " + key);
                }
                PlanningLookupGuard productive = new PlanningLookupGuard();
                for (int i = 0; i < 6; i++) {
                    assertFalse(productive.after("wiki_query", "Error: fixture"));
                    assertFalse(productive.after("wiki_query", "Error: fixture"));
                    assertFalse(productive.after("wiki_query", "Wiki page editing\nA useful article."));
                    assertFalse(productive.after("wiki_query", "Wiki 页面「编辑帮助」\n这是有效正文。"));
                }
                assertFalse(ReceiptText.startsWithPhrase("Wiki page editing\nA useful article.",
                        "minesystem.receipt.wiki.empty"));
                assertFalse(ReceiptText.startsWithPhrase("Wiki 页面「编辑帮助」\n这是有效正文。",
                        "minesystem.receipt.wiki.empty"));
            }
        } finally { Language.inject(previous); }
    }

    private static void install(String locale) throws Exception {
        var translations = JsonParser.parseString(Files.readString(Path.of(
                "src/main/resources/assets/minesystem/lang/" + locale + ".json"))).getAsJsonObject();
        Language.inject(new Language() {
            @Override public String getOrDefault(String key) { return getOrDefault(key, key); }
            @Override public String getOrDefault(String key, String fallback) {
                return translations.has(key) ? translations.get(key).getAsString() : fallback;
            }
            @Override public boolean has(String key) { return translations.has(key); }
            @Override public boolean isDefaultRightToLeft() { return false; }
            @Override public net.minecraft.util.FormattedCharSequence getVisualOrder(net.minecraft.network.chat.FormattedText text) {
                return net.minecraft.util.FormattedCharSequence.forward(text.getString(), net.minecraft.network.chat.Style.EMPTY);
            }
        });
    }
}
