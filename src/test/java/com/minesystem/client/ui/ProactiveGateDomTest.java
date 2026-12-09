package com.minesystem.client.ui;

import com.minesystem.affinity.Affinity;
import com.minesystem.persona.Persona;
import com.google.gson.JsonParser;
import com.sighs.apricityui.init.Document;
import net.minecraft.locale.Language;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Production settings DOM and renderer, with synthetic effective affinity snapshots. */
class ProactiveGateDomTest {
    @Test void numericReadoutIsExactAndUnavailableAffinityIsNotZero() throws Exception {
        Language previousLanguage = Language.getInstance();
        try {
            for (String locale : List.of("en_us", "zh_cn")) {
                var translations = JsonParser.parseString(Files.readString(Path.of(
                        "src/main/resources/assets/minesystem/lang/" + locale + ".json"))).getAsJsonObject();
                Language.inject(new Language() {
                    @Override public String getOrDefault(String key) { return getOrDefault(key, key); }
                    @Override public String getOrDefault(String key, String fallback) {
                        return translations.has(key) ? translations.get(key).getAsString() : fallback;
                    }
                    @Override public boolean has(String key) { return translations.has(key); }
                    @Override public boolean isDefaultRightToLeft() { return false; }
                    @Override public net.minecraft.util.FormattedCharSequence getVisualOrder(
                            net.minecraft.network.chat.FormattedText text) {
                        return net.minecraft.util.FormattedCharSequence.forward(
                                text.getString(), net.minecraft.network.chat.Style.EMPTY);
                    }
                });
                Document document = ScreenThemeDomTest.page("settings", 1000);
                try (var context = Document.withContext(document)) {
                    Persona persona = new Persona();
                    persona.codename = "Synthetic companion";
                    persona.proactive.enabled = true;
                    Persona.Proactive.Gate gate = new Persona.Proactive.Gate();
                    gate.dimension = Affinity.CLOSENESS;
                    gate.minTier = Affinity.HIGH;
                    gate.minValue = 0;
                    persona.proactive.affinityGates.add(gate);
                    AisysProactiveUi.showPersonaState(document, persona, null);
                    String numeric = readout(document);
                    assertTrue(numeric.contains("≥0"), numeric);
                    assertTrue(numeric.contains(locale.equals("en_us") ? "affinity unavailable" : "当前好感数据不可用"), numeric);
                    assertFalse(numeric.contains(locale.equals("en_us") ? "(met)" : "（已满足）"), numeric);
                    Affinity affinity = new Affinity();
                    AisysProactiveUi.showPersonaState(document, persona, affinity);
                    assertTrue(readout(document).contains(locale.equals("en_us") ? "(met)" : "（已满足）"));
                    affinity.set(Affinity.CLOSENESS, -1);
                    AisysProactiveUi.showPersonaState(document, persona, affinity);
                    assertTrue(readout(document).contains(locale.equals("en_us") ? "(met)" : "（已满足）"));
                    gate.minValue = null;
                    affinity.set(Affinity.CLOSENESS, 54);
                    AisysProactiveUi.showPersonaState(document, persona, affinity);
                    String legacy = readout(document);
                    assertFalse(legacy.contains("≥0"), legacy);
                    assertTrue(legacy.contains(translations.get("minesystem.affinity.tier.high").getAsString()), legacy);
                    assertTrue(legacy.contains(locale.equals("en_us") ? "(not met)" : "（未满足）"), legacy);
                    affinity.set(Affinity.CLOSENESS, 55);
                    AisysProactiveUi.showPersonaState(document, persona, affinity);
                    assertTrue(readout(document).contains(locale.equals("en_us") ? "(met)" : "（已满足）"));
                } finally { document.disposeLifecycle(); }
            }
        } finally {
            Language.inject(previousLanguage);
            System.clearProperty("aui.test.viewport.width");
            System.clearProperty("aui.test.viewport.height");
            com.sighs.apricityui.layout.Size.clearViewportOverride();
        }
    }

    private static String readout(Document document) {
        return document.getElementById(AisysProactiveUi.PERSONA_READOUT_ID).getTextContent();
    }
}
