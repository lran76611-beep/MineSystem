package com.minesystem.client.ui;

import com.minesystem.chat.reference.ChatReference;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;

/** Adds bounded, registry-backed snapshots to native reference chips. */
@OnlyIn(Dist.CLIENT)
public final class ReferenceIcons {
    public static final String WRAPPER_CLASS = "reference-icon";
    static final String RENDERER_TAG = "reference-icon-renderer";
    private static final String FIXED_SIZE_STYLE =
            "width:16px;height:16px;min-width:16px;min-height:16px;display:inline-flex;flex:none;overflow:hidden;vertical-align:middle";
    private static boolean registered;

    private ReferenceIcons() { }

    /** A pure rendering decision; resource ids are always validated before reaching the DOM. */
    public record Descriptor(String kind, String resourceId, String fallback) { }

    /** Returns null for reference kinds which do not have an icon. */
    public static Descriptor describe(ChatReference reference) {
        if (reference == null) return null;
        return switch (reference.kind()) {
            case ITEM, BLOCK, FLUID -> new Descriptor(reference.kind().key(),
                    ChatReference.safeIconId(reference.id()), "marker");
            case CARD -> new Descriptor(reference.kind().key(),
                    ChatReference.safeIconId(reference.icon()), "book");
            case QUEST, GOAL -> null;
        };
    }

    /** Appends a fixed-size native-rendered icon, or nothing for TASK/GOAL-style references. */
    public static void append(Document document, Element parent, ChatReference reference) {
        Descriptor descriptor = describe(reference);
        if (document == null || parent == null || descriptor == null) return;
        ensureRegistered();

        Element wrapper = document.createElement("span");
        wrapper.setAttribute("class", WRAPPER_CLASS);
        wrapper.setAttribute("style", FIXED_SIZE_STYLE);
        wrapper.setAttribute("aria-hidden", "true");

        Element renderer = document.createElement(RENDERER_TAG);
        renderer.setAttribute("class", "reference-icon-renderer");
        renderer.setAttribute("style", "width:16px;height:16px;display:block;flex:none");
        renderer.setAttribute("data-icon-kind", descriptor.kind());
        renderer.setAttribute("data-icon-id", descriptor.resourceId());
        renderer.setAttribute("data-icon-fallback", descriptor.fallback());
        wrapper.appendChild(renderer);
        parent.appendChild(wrapper);
    }

    /** Preserve the active draw modulation while applying Forge's ARGB fluid tint. */
    static float[] tint(int argb, float[] modulation) {
        return new float[] {
                ((argb >>> 16) & 0xff) / 255f * modulation[0],
                ((argb >>> 8) & 0xff) / 255f * modulation[1],
                (argb & 0xff) / 255f * modulation[2],
                ((argb >>> 24) & 0xff) / 255f * modulation[3]
        };
    }

    private static synchronized void ensureRegistered() {
        if (registered) return;
        Element.register(RENDERER_TAG, (document, tag) -> new ReferenceIconElement(document));
        registered = true;
    }
}
