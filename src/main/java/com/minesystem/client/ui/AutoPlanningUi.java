package com.minesystem.client.ui;

import com.minesystem.AisysMod;
import com.minesystem.goals.PackRouteTool;
import com.minesystem.state.CompanionState;
import com.sighs.apricityui.init.Element;
import net.minecraft.network.chat.Component;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;

import java.io.IOException;

/** Shared client UI helper for reading, toggling, and rendering the per-slot auto-planning flag. */
@OnlyIn(Dist.CLIENT)
public final class AutoPlanningUi {

    public enum Status {
        ENABLED,
        PAUSED,
        UNAVAILABLE
    }

    private AutoPlanningUi() {
    }

    /** Reads the current auto-planning state without ever creating, repairing, or overwriting pack-route.json. */
    public static Status readStatus(CompanionState state) {
        if (state == null || state.isReadOnly()) {
            return Status.UNAVAILABLE;
        }
        try {
            return PackRouteTool.store(state).snapshot().paused() ? Status.PAUSED : Status.ENABLED;
        } catch (IOException | RuntimeException unavailable) {
            return Status.UNAVAILABLE;
        }
    }

    /** Explicitly enables or pauses auto-planning for the given slot, cancelling any active analysis when paused. */
    public static boolean setEnabled(CompanionState state, boolean enabled) {
        if (state == null || state.isReadOnly()) {
            return false;
        }
        try {
            var store = PackRouteTool.store(state);
            var snap = store.snapshot();
            boolean paused = !enabled;
            boolean updated = store.update(snap.revision(), snap.summary(), snap.fingerprint(), paused);
            if (!updated) {
                snap = store.snapshot();
                updated = store.update(snap.revision(), snap.summary(), snap.fingerprint(), paused);
            }
            if (updated && !enabled) {
                try {
                    var loop = AisysMod.getAgentLoop();
                    if (loop != null) {
                        loop.cancelPackAnalysis();
                        loop.cancelActivePlanning();
                    }
                } catch (RuntimeException | LinkageError ignored) {
                    // Headless unit tests may not have Minecraft registries bootstrapped for AisysMod.<clinit>.
                }
            }
            return updated;
        } catch (IOException | RuntimeException failed) {
            return false;
        }
    }

    /** Toggles auto-planning on an explicit user click and returns the resulting status. */
    public static Status toggle(CompanionState state) {
        Status current = readStatus(state);
        if (current == Status.UNAVAILABLE) {
            return Status.UNAVAILABLE;
        }
        boolean targetEnabled = current == Status.PAUSED;
        if (!setEnabled(state, targetEnabled)) {
            return Status.UNAVAILABLE;
        }
        return targetEnabled ? Status.ENABLED : Status.PAUSED;
    }

    /** Paints a toggle button's label, active class, pressed state, and disabled state. */
    public static void paintButton(Element button, Status status) {
        if (button == null) {
            return;
        }
        Status effective = status == null ? Status.UNAVAILABLE : status;
        String key = switch (effective) {
            case ENABLED -> "minesystem.autoplan.toggle.on";
            case PAUSED -> "minesystem.autoplan.toggle.off";
            case UNAVAILABLE -> "minesystem.autoplan.toggle.unavailable";
        };
        String tipKey = switch (effective) {
            case ENABLED -> "minesystem.autoplan.tip.on";
            case PAUSED -> "minesystem.autoplan.tip.off";
            case UNAVAILABLE -> "minesystem.autoplan.tip.unavailable";
        };
        if (effective == Status.ENABLED) {
            button.getClassList().add("primary");
        } else {
            button.getClassList().remove("primary");
        }
        button.setAttribute("aria-pressed", effective == Status.ENABLED ? "true" : "false");
        button.setAttribute("title", Component.translatable(tipKey).getString());
        if (effective == Status.UNAVAILABLE) {
            button.setAttribute("disabled", "disabled");
        } else {
            button.removeAttribute("disabled");
        }
        AuiDom.setText(button, Component.translatable(key).getString());
        com.minesystem.client.ui.AuiDom.recomputeStyleSelf(button);
    }
}
