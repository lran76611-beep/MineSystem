package com.minesystem.client.ui;

import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import com.sighs.apricityui.layout.Size;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Exercises native layout of the full notice & quick-chat Opus switch stack at representative GUI widths. */
class SettingsNoticeLayoutRegressionTest {
    @AfterEach
    void clearViewport() {
        Size.clearViewportOverride();
        System.clearProperty("aui.test.viewport.width");
        System.clearProperty("aui.test.viewport.height");
    }

    @Test
    void allInterfaceSwitchesStayCompactAndNeverOverlapLabelsAcrossGuiWidths() throws Exception {
        for (int width : List.of(360, 640, 1000)) {
            Document document = ScreenThemeDomTest.page("settings", width, 720);
            try {
                AisysSettingsUi.localize(document);
                AisysSettingsUi.showTab(document, AisysSettingsUi.Tab.INTERFACE);
                AisysSettingsUi.paintInterfaceChoices(document);
                document.flushPendingStyleUpdates();
                Document.runWithContext(document, () -> {
                    document.commitRenderState();
                    com.minesystem.client.ui.AuiDom.commitLayout(document);
                });

                assertEquals(9, AisysSettingsUi.IFACE_NOTICE_FIELDS.length);
                for (String[] field : AisysSettingsUi.IFACE_NOTICE_FIELDS) {
                    Element checkbox = document.getElementById(field[0]);
                    Element label = document.getElementById(field[1]);
                    Element sw = document.getElementById(AisysSettingsUi.noticeSwitchId(field[0]));
                    assertNotNull(checkbox, field[0]);
                    assertNotNull(label, field[1]);
                    assertNotNull(sw, AisysSettingsUi.noticeSwitchId(field[0]));
                    var swBox = sw.getBoundingClientRect();
                    var lblBox = label.getBoundingClientRect();
                    assertTrue(swBox.width >= 20 && swBox.width <= 40 && swBox.height >= 12 && swBox.height <= 24,
                            "switch stays pill-sized at " + width + " for " + field[0] + ": " + swBox.width + "x" + swBox.height);
                    assertTrue(lblBox.width > 0 && lblBox.height > 0,
                            "label has positive geometry at " + width + " for " + field[1]);
                    assertTrue(lblBox.right <= swBox.left + 0.5,
                            "label must never overlap switch at " + width + " for " + field[1]
                                    + ": label=" + lblBox.right + " switch=" + swBox.left);
                }

                // Toggling a switch updates its backing checkbox cleanly.
                boolean before = document.getElementById("ifaceComposer").isChecked();
                AisysSettingsUi.toggleInterfaceSwitch(document, "ifaceComposer");
                assertEquals(!before, document.getElementById("ifaceComposer").isChecked());
            } finally {
                document.disposeLifecycle();
            }
        }
    }
}
