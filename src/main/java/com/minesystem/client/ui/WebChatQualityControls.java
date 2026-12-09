package com.minesystem.client.ui;

import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import com.sighs.apricityui.ui.Tooltip;
import net.minecraft.network.chat.Component;

import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** A session-only codec comparison, not a promise to raise the backend's raster resolution. */
public final class WebChatQualityControls {
    private WebChatQualityControls() { }

    public static void bind(Document document, BooleanSupplier available, BooleanSupplier lossless,
                            Consumer<Boolean> select, Supplier<String> diagnostics) {
        Element button = document.getElementById("webChatQuality");
        if (button == null) return;
        button.addEventListener("click", event -> {
            if (!available.getAsBoolean()) return;
            select.accept(!lossless.getAsBoolean());
            refresh(document, available.getAsBoolean(), lossless.getAsBoolean());
        });
        Tooltip.bind(button, () -> Component.translatable("minesystem.chat.web.quality").getString()
                + "\n" + diagnostics.get());
        refresh(document, available.getAsBoolean(), lossless.getAsBoolean());
    }

    public static void refresh(Document document, boolean available, boolean lossless) {
        if (document == null || document.isDisposed()) return;
        Element button = document.getElementById("webChatQuality");
        if (button == null) return;
        button.setInlineStyleProperty("display", available ? "flex" : "none");
        button.setInlineStyleProperty("align-items", "center");
        button.setInlineStyleProperty("justify-content", "center");
        button.setTextContent(Component.translatable("minesystem.chat.web."
                + (lossless ? "lossless" : "balanced")).getString());
        button.setAttribute("aria-label", Component.translatable("minesystem.chat.web.quality").getString());
        button.setAttribute("aria-pressed", Boolean.toString(lossless));
        AuiDom.touch(button);
    }
}
