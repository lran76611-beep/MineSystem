package com.minesystem.client.webchat;

import com.google.gson.JsonObject;
import com.sighs.apricityui.element.Iframe;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import com.minesystem.client.ui.AuiDom;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** Owns one screen's browser and capability server. Never owns the agent or persistent data. */
public final class WebChatTrial implements AutoCloseable {
    private final Document document;
    private final Element main;
    private final Iframe frame;
    private final WebChatServer server;
    private final BooleanSupplier valid;
    private final Supplier<JsonObject> snapshot;
    private final Consumer<JsonObject> action;
    private final Runnable fallback;
    private final Map<Element, String> visibility = new LinkedHashMap<>();
    private final String oldPosition;
    private final long started = System.nanoTime();
    private long nextPublish;
    private long revision;
    private JsonObject lastState;
    private boolean closed;
    private boolean activated;

    public WebChatTrial(Document document, BooleanSupplier valid, Supplier<JsonObject> snapshot,
                        Consumer<JsonObject> action, Runnable fallback) throws IOException {
        this.document = document;
        this.valid = valid;
        this.snapshot = snapshot;
        this.action = action;
        this.fallback = fallback;
        main = document.querySelector(".main");
        if (main == null) throw new IOException("Missing chat container");
        oldPosition = main.getInlineStylePropertyValue("position");
        frame = new Iframe(document);
        frame.setAttribute("id", "webChatFrame");
        frame.setAttribute("title", "Web chat");
        frame.setAttribute("capture", "auto");
        frame.setInlineStyleCssText("position:absolute;left:0;top:0;width:100%;height:100%;"
                + "display:block;border:0;z-index:3;visibility:hidden;background:#171c33;");
        server = new WebChatServer();
        try {
            publish();
            main.setInlineStyleProperty("position", "relative");
            Document.runWithContext(document, () -> main.appendChild(frame));
            frame.setAttribute("src", server.uri());
            AuiDom.childrenChanged(main);
        } catch (Throwable failure) {
            close();
            throw new IOException("Could not start chat WebView", failure);
        }
    }

    public boolean activated() { return activated && !closed; }

    /** Codec choice cannot raise AUI's raster cap. It must not recreate the page or its draft. */
    public void setLossless(boolean lossless) {
        if (!closed) frame.setAttribute("capture", lossless ? "lossless" : "auto");
    }

    /** Native diagnostic counters only; never exposes the capability URL or conversation. */
    public String renderStatus() { return closed ? "closed" : frame.status(); }

    public void tick() {
        if (closed) return;
        if (!valid.getAsBoolean() || document.isDisposed()) {
            fallback.run();
            return;
        }
        for (JsonObject command : server.drainActions()) {
            if (closed || !valid.getAsBoolean()) break;
            action.accept(command);
        }
        if (closed) return;
        long now = System.nanoTime();
        // A controller-ready flag alone cannot prove that our page and JS actually loaded.
        if (!activated && server.lastStateReadNanos() > 0) {
            for (Element child : main.getChildren()) if (child != frame) {
                visibility.put(child, child.getInlineStylePropertyValue("visibility"));
                child.setInlineStyleProperty("visibility", "hidden");
            }
            frame.setInlineStyleProperty("visibility", "visible");
            activated = true;
            AuiDom.childrenChanged(main);
        }
        if (frame.status().startsWith("unavailable:")
                || (!activated && now - started > 15_000_000_000L)
                || (activated && now - server.lastStateReadNanos() > 10_000_000_000L)) {
            fallback.run();
            return;
        }
        if (now >= nextPublish) {
            publish();
            nextPublish = now + 100_000_000L;
        }
    }

    private void publish() {
        JsonObject state = snapshot.get();
        // Unchanged rows are shared immutable projections; equality avoids serializing the full log.
        if (state.equals(lastState)) return;
        lastState = state;
        JsonObject published = new JsonObject();
        state.entrySet().forEach(entry -> published.add(entry.getKey(), entry.getValue()));
        published.addProperty("revision", ++revision);
        server.publish(published.toString(), revision);
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        // Preserve acknowledged drafts on a same-screen fallback, but never replay queued sends/stops.
        if (!document.isDisposed() && valid.getAsBoolean()) {
            for (JsonObject command : server.drainActions())
                if ("draft".equals(command.get("type").getAsString())) action.accept(command);
        }
        server.close();
        frame.removeAttribute("src");
        if (!document.isDisposed()) {
            Document.runWithContext(document, frame::remove);
            visibility.forEach((element, value) -> restore(element, "visibility", value));
            restore(main, "position", oldPosition);
            AuiDom.childrenChanged(main);
        }
        visibility.clear();
    }

    private static void restore(Element element, String property, String value) {
        if (value == null || value.isBlank()) element.removeInlineStyleProperty(property);
        else element.setInlineStyleProperty(property, value);
    }
}
