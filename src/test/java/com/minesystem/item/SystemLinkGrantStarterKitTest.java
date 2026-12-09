package com.minesystem.item;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.entity.player.Player;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * StarterKit (with addExistingItemsAfterKitSet=false) wipes items granted earlier during first-join
 * login. SystemLinkGrant must run onLogin at LOWEST priority, re-grant once at tick >= 40 if wiped on
 * an unlinked first join, and settle permanently so dropping/storing the terminal later at tick 80
 * never re-grants during gameplay.
 */
class SystemLinkGrantStarterKitTest {

    private static final class FakePlayer implements SystemLinkGrant.GrantTarget {
        final CompoundTag persistentData = new CompoundTag();
        boolean grantOnJoin = true;
        boolean carrying;
        int grants;

        @Override public boolean grantOnJoin() { return grantOnJoin; }
        @Override public boolean isLinked() { return TerminalLink.isLinked(persistentData); }
        @Override public boolean isInitialGrantSettled() { return TerminalLink.isInitialGrantSettled(persistentData); }
        @Override public void markInitialGrantSettled() { TerminalLink.markInitialGrantSettled(persistentData); }
        @Override public boolean carriesTerminal() { return carrying; }
        @Override public void grantTerminal() {
            if (!carrying) {
                carrying = true;
                grants++;
            }
        }
    }

    @Test
    void loginRunsAtLowestPriorityAndTickHandlerIsSubscribed() throws Exception {
        Method onLogin = SystemLinkGrant.class.getMethod("onLogin", PlayerEvent.PlayerLoggedInEvent.class);
        SubscribeEvent loginSub = onLogin.getAnnotation(SubscribeEvent.class);
        assertNotNull(loginSub, "onLogin must be subscribed");
        assertEquals(EventPriority.LOWEST, loginSub.priority(),
                "onLogin must run at LOWEST priority after normal StarterKit login handlers");

        Method onTick = SystemLinkGrant.class.getMethod("onPlayerTick", TickEvent.PlayerTickEvent.class);
        assertNotNull(onTick.getAnnotation(SubscribeEvent.class), "onPlayerTick must be subscribed");
    }

    @Test
    void starterKitWipeAfterLoginReGrantsOnceAtTick40AndNeverAgainAfterDropAtTick80() {
        FakePlayer player = new FakePlayer();

        // Tick 0: initial login grants terminal.
        SystemLinkGrant.handleLogin(player);
        assertTrue(player.carrying, "login grants initial terminal");
        assertEquals(1, player.grants);
        assertFalse(player.isInitialGrantSettled(), "not settled before tick 40");

        // StarterKit wipes player's inventory right after login (tick 0..5).
        player.carrying = false;

        // Ticks before 40 (or START phase at tick 40) do nothing yet.
        SystemLinkGrant.handlePlayerTick(TickEvent.Phase.END, 20, player);
        assertFalse(player.carrying, "before tick 40, settle check waits");
        SystemLinkGrant.handlePlayerTick(TickEvent.Phase.START, 40, player);
        assertFalse(player.carrying, "only END phase settles");

        // Tick 40 END: StarterKit wipe is detected, terminal is re-granted ONCE and settled.
        SystemLinkGrant.handlePlayerTick(TickEvent.Phase.END, 40, player);
        assertTrue(player.carrying, "tick 40 recovers terminal wiped by StarterKit");
        assertEquals(2, player.grants);
        assertTrue(player.isInitialGrantSettled(), "initial grant is now settled in persisted NBT");
        assertTrue(player.persistentData.getCompound(Player.PERSISTED_NBT_TAG)
                .getBoolean(TerminalLink.INITIAL_SETTLED_KEY));

        // Tick 80: player drops or stores terminal in a chest; must NEVER re-grant!
        player.carrying = false;
        SystemLinkGrant.handlePlayerTick(TickEvent.Phase.END, 80, player);
        SystemLinkGrant.handlePlayerTick(TickEvent.Phase.END, 200, player);
        assertFalse(player.carrying, "dropping terminal at tick 80 must not re-grant");
        assertEquals(2, player.grants);
    }

    @Test
    void linkedOrGrantDisabledPlayerSettlesWithoutGranting() {
        FakePlayer linked = new FakePlayer();
        TerminalLink.markLinked(linked.persistentData);
        assertTrue(linked.isInitialGrantSettled(), "marking linked also marks initial grant settled");
        SystemLinkGrant.handleLogin(linked);
        SystemLinkGrant.handlePlayerTick(TickEvent.Phase.END, 40, linked);
        assertFalse(linked.carrying);
        assertEquals(0, linked.grants);

        FakePlayer disabled = new FakePlayer();
        disabled.grantOnJoin = false;
        SystemLinkGrant.handleLogin(disabled);
        SystemLinkGrant.handlePlayerTick(TickEvent.Phase.END, 40, disabled);
        assertFalse(disabled.carrying);
        assertEquals(0, disabled.grants);
        assertTrue(disabled.isInitialGrantSettled(), "grantOnJoin=false settles cleanly at tick 40");
    }

    @Test
    void existingLinkReportReclaimsSpuriousLoginGrantSilentlyButPreservesCraftedSpare() throws Exception {
        Method onLogout = SystemLinkGrant.class.getMethod("onLogout", PlayerEvent.PlayerLoggedOutEvent.class);
        assertNotNull(onLogout.getAnnotation(SubscribeEvent.class), "onLogout must clear session grants");

        java.util.UUID playerId = java.util.UUID.randomUUID();
        CompoundTag nbt = new CompoundTag();
        SystemLinkGrant.markSessionGranted(playerId);
        assertTrue(SystemLinkGrant.hasSessionGrant(playerId));

        // Client already has an active save and sends consume=false: server silently reclaims the 1 login-granted terminal.
        assertEquals(TerminalLink.ReportAction.REMOVE_ONE_SILENT,
                TerminalLink.planReport(nbt, playerId, false));
        assertTrue(TerminalLink.isLinked(nbt));
        assertTrue(TerminalLink.isInitialGrantSettled(nbt));
        assertFalse(SystemLinkGrant.hasSessionGrant(playerId));

        // Subsequent join for an already-linked player with a crafted spare (no session grant) must NOT remove it.
        assertEquals(TerminalLink.ReportAction.NONE,
                TerminalLink.planReport(nbt, playerId, false));

        // Explicit first-link activation still removes all terminals and notifies.
        assertEquals(TerminalLink.ReportAction.REMOVE_ALL_AND_NOTIFY,
                TerminalLink.planReport(nbt, playerId, true));
    }

    @Test
    void reloggingAfterDroppingOrStoringTerminalNeverReGrantsWhenUnlinked() {
        FakePlayer player = new FakePlayer();

        // First join: granted once and settled at tick 40.
        SystemLinkGrant.handleLogin(player);
        assertTrue(player.carrying);
        assertEquals(1, player.grants);
        SystemLinkGrant.handlePlayerTick(TickEvent.Phase.END, 40, player);
        assertTrue(player.isInitialGrantSettled());
        assertEquals(1, player.grants);

        // Player drops or stores the terminal in a chest without linking, then logs out and rejoins repeatedly.
        player.carrying = false;
        for (int relog = 0; relog < 3; relog++) {
            SystemLinkGrant.handleLogin(player);
            SystemLinkGrant.handlePlayerTick(TickEvent.Phase.END, 40, player);
        }
        assertFalse(player.carrying, "relogging after initial grant settled must never re-grant a terminal");
        assertEquals(1, player.grants);
    }
}
