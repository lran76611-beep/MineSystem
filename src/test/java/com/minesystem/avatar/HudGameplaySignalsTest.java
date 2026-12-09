package com.minesystem.avatar;

import org.junit.jupiter.api.Test;
import java.nio.file.Files;
import java.nio.file.Path;
import static org.junit.jupiter.api.Assertions.*;

class HudGameplaySignalsTest {
    private final Object owner = new Object();
    private final Object player = new Object();
    private final HudGameplaySignals signals = new HudGameplaySignals();

    private HudGameplaySignals.Frame sample(int tick, int incoming, int outgoing, float health) {
        return signals.observe(owner, 0, player, tick, incoming, outgoing, health, 20, true);
    }

    @Test void rebindingDoesNotReplayHistoricalCombatOrLowHealth() {
        assertEquals(new HudGameplaySignals.Frame(false, false), sample(1000, 999, 998, 3));
        assertEquals(new HudGameplaySignals.Frame(false, false), sample(1001, 999, 998, 3));
    }

    @Test void actualAttackOrDamageHoldsForFiveQuietGameSeconds() {
        sample(100, 0, 0, 20);
        assertTrue(sample(101, 0, 101, 20).hold());
        assertTrue(sample(200, 0, 101, 20).hold());
        assertFalse(sample(201, 0, 101, 20).hold());
        assertTrue(sample(202, 202, 101, 19).hold());
        assertTrue(sample(301, 202, 101, 19).hold());
        assertFalse(sample(302, 202, 101, 19).hold());
    }

    @Test void environmentalDamageAlsoHoldsButHealingDoesNot() {
        sample(100, 0, 0, 20);
        assertTrue(sample(101, 0, 0, 18).hold());
        assertFalse(sample(201, 0, 0, 19).hold());
    }

    @Test void alertRequiresActualDamageCrossingLowHealthThresholdAndCanRearm() {
        sample(100, 0, 0, 20);
        assertTrue(sample(101, 0, 0, 5).lowHealthAlert());
        assertFalse(sample(102, 0, 0, 4).lowHealthAlert());
        assertFalse(sample(103, 0, 0, 6).lowHealthAlert());
        assertTrue(sample(104, 0, 0, 3).lowHealthAlert());
    }

    @Test void worldSlotHistoryAndRespawnChangesDiscardTheOldHold() {
        sample(100, 0, 0, 20);
        assertTrue(sample(101, 101, 0, 10).hold());
        assertFalse(signals.observe(new Object(), 0, player, 102, 101, 0, 4, 20, true).hold());
        assertFalse(signals.observe(owner, 1, player, 103, 101, 0, 4, 20, true).lowHealthAlert());
        assertFalse(signals.observe(owner, 1, new Object(), 1, 0, 0, 20, 20, true).hold());
        assertFalse(signals.observe(null, 0, null, 0, 0, 0, 0, 0, false).hold());
    }

    @Test void oldFutureAndInvalidObservationsDoNotInventCombat() {
        sample(1000, 0, 0, 20);
        assertFalse(sample(1001, 1, 5000, 20).hold());
        assertFalse(signals.observe(owner, 0, player, 1002, 1, 5000, Float.NaN, 20, true).hold());
        assertFalse(signals.observe(owner, 0, player, 1003, 1, 5000, 0, 20, false).lowHealthAlert());
    }

    @Test void productionTickUsesActualPlayerSignalsBeforeWorldEarlyReturn() throws Exception {
        String bridge = Files.readString(Path.of("src/main/java/com/minesystem/client/HudGameplayBridge.java"));
        assertTrue(bridge.contains("player.getLastHurtByMobTimestamp()"));
        assertTrue(bridge.contains("player.getLastHurtMobTimestamp()"));
        assertTrue(bridge.contains("store.historyEpoch()"));
        assertTrue(bridge.contains("hud.holdOrdinarySubtitles(frame.hold())"));
        assertTrue(bridge.contains("hud.showSubtitleAlert("));
        String keys = Files.readString(Path.of("src/main/java/com/minesystem/client/AisysKeyBindings.java"));
        assertTrue(keys.indexOf("HudGameplayBridge.tick(minecraft)") < keys.indexOf("if (minecraft.player == null || minecraft.level == null)"));
    }
}
