package com.minesystem.client.ui;

import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;

/** Tiny native vectors, not font glyphs or externally decoded SVG images. */
final class NativeUiIcons {
    private NativeUiIcons() { }

    static Element chevron(Document document, String classes) {
        Element svg = AuiDom.create(document, "svg", classes + " disclosure-chevron");
        svg.setAttribute("viewBox", "0 0 16 16");
        svg.setAttribute("width", "10");
        svg.setAttribute("height", "10");
        svg.setAttribute("fill", "none");
        svg.setAttribute("stroke", "currentColor");
        svg.setAttribute("stroke-width", "2");
        svg.setAttribute("stroke-linecap", "round");
        svg.setAttribute("stroke-linejoin", "round");
        svg.setAttribute("aria-hidden", "true");
        Element path = AuiDom.create(document, "path", null);
        path.setAttribute("d", "M 6 3 L 11 8 L 6 13");
        Document.runWithContext(document, () -> svg.appendChild(path));
        return svg;
    }
}
