package com.minesystem.client;

import com.minesystem.AisysMod;
import com.minesystem.item.SystemLinkItem;
import com.minesystem.net.AisysNetwork;
import com.minesystem.net.TerminalLinkedPacket;
import com.minesystem.persona.Persona;
import com.minesystem.persona.PersonaRegistry;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Random;

/**
 * The system terminal calling out before the link (docs/HANDOFF_FIRST_LINK.md).
 *
 * <p>While the player has not linked the system and carries a terminal anywhere in their inventory, every
 * 40-90 seconds one loaded persona that wrote {@link Persona#summons} calls through it for about four
 * seconds. With no screen open the line shows as a subtitle signed "？？？" ({@link TerminalSummonsOverlay});
 * with the player's own inventory open only the item itself calls (its screen, waveform and slot glow,
 * drawn by {@link TerminalItemRenderer} and {@link TerminalDecorator}); any other screen skips the call. An
 * unanswered call leaves a dot on the slot until the terminal is used. Subtitles only, no voice.
 *
 * <p>Everything here is client state read by the item's renderers; nothing is saved.
 */
@OnlyIn(Dist.CLIENT)
@Mod.EventBusSubscriber(modid = AisysMod.MODID, value = Dist.CLIENT)
public final class TerminalSummons {

    /** How long one call lasts: the subtitle, the fast wobble and the calling screen. */
    public static final long CALL_MS = 4200L;
    static final long FIRST_MIN_MS = 10_000L, FIRST_MAX_MS = 20_000L;
    static final long NEXT_MIN_MS = 40_000L, NEXT_MAX_MS = 90_000L;
    /** A call this recent still counts as "the one who just called" on the first-link page. */
    static final long RECENT_CALLER_MS = 180_000L;
    static final int MAX_LINE = 60;

    private static final Random RANDOM = new Random();
    private static final TerminalSummonsOverlay OVERLAY = new TerminalSummonsOverlay();

    private static long nextAt;
    private static long callingUntil;
    private static boolean missed;
    private static boolean calledThisSession;
    private static boolean preLink;
    private static String lastLine = "";
    private static String lastCallerId;
    private static long lastCallAt;
    /** The world key whose link was already reported to the server. */
    private static String reportedFor;

    private TerminalSummons() {
    }

    // ---- read by the renderers and the first-link page ----------------------------------------------

    /** True while a terminal should behave as unlinked: wobble, call, glow. */
    public static boolean preLink() {
        return preLink;
    }

    public static boolean calling() {
        return preLink && System.currentTimeMillis() < callingUntil;
    }

    public static boolean missed() {
        return preLink && missed;
    }

    /** The GUI wobble: ±8°, 2.4 s a cycle, 0.9 s while calling. 0 once linked. */
    public static float wobbleDegrees() {
        if (!preLink) return 0f;
        double period = calling() ? 900.0 : 2400.0;
        double phase = (System.currentTimeMillis() % (long) period) / period;
        return (float) (8.0 * Math.sin(phase * Math.PI * 2.0));
    }

    /** The persona that called in the last few minutes, or null. */
    public static String recentCallerId() {
        return lastCallerId != null && System.currentTimeMillis() - lastCallAt < RECENT_CALLER_MS ? lastCallerId : null;
    }

    /** The player used the terminal: the call is answered. */
    public static void answered() {
        missed = false;
        callingUntil = 0L;
        OVERLAY.hide();
    }

    /** The link was just made on this client; the page reports it with the consuming packet itself. */
    public static void linked(String worldKey) {
        answered();
        reportedFor = worldKey;
        preLink = false;
    }

    // ---- the clock ------------------------------------------------------------------------------------

    @SubscribeEvent
    public static void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END) return;
        try {
            tick(Minecraft.getInstance());
        } catch (RuntimeException e) {
            // Never let a decoration take the client tick down.
            preLink = false;
            OVERLAY.hide();
        }
    }

    @SubscribeEvent
    public static void onLoggingOut(ClientPlayerNetworkEvent.LoggingOut event) {
        reset();
    }

    static void reset() {
        nextAt = 0L;
        callingUntil = 0L;
        missed = false;
        calledThisSession = false;
        preLink = false;
        lastCallerId = null;
        lastCallAt = 0L;
        reportedFor = null;
        OVERLAY.hide();
    }

    private static void tick(Minecraft minecraft) {
        LocalPlayer player = minecraft.player;
        var context = AisysMod.companion();
        if (player == null || minecraft.level == null || context == null) {
            preLink = false;
            OVERLAY.hide();
            return;
        }
        long now = System.currentTimeMillis();
        if (context.isActivated()) {
            preLink = false;
            callingUntil = 0L;
            missed = false;
            OVERLAY.hide();
            reportLinkOnce(context.boundWorldKey(), context.migratedLegacyFor(context.boundWorldKey()));
            return;
        }
        preLink = true;
        OVERLAY.tick(now, minecraft.screen != null || minecraft.options.hideGui);
        if (!SystemLinkItem.carries(player)) {
            nextAt = 0L;
            callingUntil = 0L;
            return;
        }
        if (callingUntil != 0L && now >= callingUntil) {
            callingUntil = 0L;
            missed = true;
        }
        if (nextAt == 0L) {
            nextAt = now + (calledThisSession ? delay(NEXT_MIN_MS, NEXT_MAX_MS) : delay(FIRST_MIN_MS, FIRST_MAX_MS));
            return;
        }
        if (now < nextAt || callingUntil != 0L) return;
        nextAt = now + delay(NEXT_MIN_MS, NEXT_MAX_MS);
        Screen screen = minecraft.screen;
        boolean ownInventory = screen instanceof InventoryScreen || screen instanceof CreativeModeInventoryScreen;
        if (screen != null && !ownInventory) return;
        Call call = pick(callers(), lastLine, RANDOM);
        if (call == null) return;
        calledThisSession = true;
        lastLine = call.line();
        lastCallerId = call.personaId();
        lastCallAt = now;
        callingUntil = now + CALL_MS;
        if (screen == null && !minecraft.options.hideGui) OVERLAY.show(call.line(), !withinReach(player.getInventory()), now);
    }

    /** Tells the server once per world that this player is linked, so it stops handing out terminals. */
    private static void reportLinkOnce(String worldKey, boolean migratedLegacy) {
        if (worldKey == null || Objects.equals(worldKey, reportedFor) || !ClientQuestMirror.serverPresent()) return;
        reportedFor = worldKey;
        sendLinked(shouldConsumeOnExistingLinkReport(migratedLegacy, ClientQuestMirror.serverPlayerLinked()));
    }

    /**
     * When the server supports per-player link reporting (0.15.234+), it silently reclaims any
     * login-granted terminal on {@code consume=false} without touching crafted spares. Against an
     * older server that omitted link status, a one-time legacy save migration requests consumption
     * so a spurious login terminal does not linger on an already-activated save.
     */
    static boolean shouldConsumeOnExistingLinkReport(boolean migratedLegacy, Boolean serverPlayerLinked) {
        return migratedLegacy && serverPlayerLinked == null;
    }

    /** Sends the link report; {@code consume} removes the player's terminals on the server. */
    public static void sendLinked(boolean consume) {
        if (!ClientQuestMirror.serverPresent()) return;
        try {
            AisysNetwork.CHANNEL_INSTANCE.sendToServer(new TerminalLinkedPacket(consume));
        } catch (RuntimeException e) {
            com.mojang.logging.LogUtils.getLogger().warn("[minesystem] terminal link report not sent: {}", e.toString());
        }
    }

    /** Hotbar or offhand: where the player would see it without opening the inventory. */
    static boolean withinReach(Inventory inventory) {
        for (int i = 0; i < Inventory.getSelectionSize() && i < inventory.items.size(); i++) {
            if (inventory.items.get(i).getItem() instanceof SystemLinkItem) return true;
        }
        for (ItemStack stack : inventory.offhand) {
            if (stack.getItem() instanceof SystemLinkItem) return true;
        }
        return false;
    }

    private static long delay(long min, long max) {
        return min + (long) (RANDOM.nextDouble() * (max - min));
    }

    // ---- choosing a line ------------------------------------------------------------------------------

    record Caller(String personaId, List<String> lines) { }

    record Call(String personaId, String line) { }

    /** Loaded personas with at least one usable call line. */
    static List<Caller> callers() {
        List<Caller> callers = new ArrayList<>();
        for (Persona persona : PersonaRegistry.all().values()) {
            List<String> lines = usableLines(persona == null ? null : persona.summons);
            if (persona != null && persona.id != null && !lines.isEmpty()) callers.add(new Caller(persona.id, lines));
        }
        return callers;
    }

    /** Trimmed, non-blank lines, each cut to {@link #MAX_LINE} code points. */
    static List<String> usableLines(String[] raw) {
        List<String> lines = new ArrayList<>();
        if (raw == null) return lines;
        for (String line : raw) {
            if (line == null || line.isBlank()) continue;
            String clean = line.strip().replaceAll("\\s+", " ");
            if (clean.codePointCount(0, clean.length()) > MAX_LINE)
                clean = clean.substring(0, clean.offsetByCodePoints(0, MAX_LINE)) + "…";
            lines.add(clean);
        }
        return lines;
    }

    /** A random persona, then a random line of its own; never the same line twice in a row when avoidable. */
    static Call pick(List<Caller> callers, String previous, Random random) {
        if (callers == null || callers.isEmpty()) return null;
        int total = callers.stream().mapToInt(caller -> caller.lines().size()).sum();
        for (int attempt = 0; attempt < 8; attempt++) {
            Caller caller = callers.get(random.nextInt(callers.size()));
            String line = caller.lines().get(random.nextInt(caller.lines().size()));
            if (!line.equals(previous) || total <= 1) return new Call(caller.personaId(), line);
        }
        for (Caller caller : callers) {
            for (String line : caller.lines()) if (!line.equals(previous)) return new Call(caller.personaId(), line);
        }
        Caller first = callers.get(0);
        return new Call(first.personaId(), first.lines().get(0));
    }
}
