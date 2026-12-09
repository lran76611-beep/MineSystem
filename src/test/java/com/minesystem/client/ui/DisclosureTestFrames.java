package com.minesystem.client.ui;

import com.sighs.apricityui.init.Document;

/** Existing contracts assert settled geometry; motion tests inspect the intermediate frames. */
final class DisclosureTestFrames {
    private static double clock = 1_000_000_000_000_000.0;
    private DisclosureTestFrames() { }

    static void finish(Document document) {
        clock += 10000;
        AisysDisclosure.frameAt(document, clock);
        AisysDisclosure.frameAt(document, clock + 1000);
        document.commitRenderState();
        com.minesystem.client.ui.AuiDom.commitLayout(document);
    }
}
