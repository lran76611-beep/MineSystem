package com.minesystem.client.ui;

import com.minesystem.client.AmberChatBackdrop.Mode;
import com.sighs.apricityui.event.Event;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class AmberSkyControlsTest {
    @AfterEach void clear() {
        System.clearProperty("aui.test.viewport.width");
        System.clearProperty("aui.test.viewport.height");
    }
    @Test void segmentedModesCenterLocalizedLabelsInsideEachPill() throws Exception {
        var previous = net.minecraft.locale.Language.getInstance();
        try {
            for (String locale : new String[]{"zh_cn", "en_us"}) {
                var translations = com.google.gson.JsonParser.parseString(java.nio.file.Files.readString(
                        java.nio.file.Path.of("src/main/resources/assets/minesystem/lang/"+locale+".json"))).getAsJsonObject();
                net.minecraft.locale.Language.inject(new net.minecraft.locale.Language() {
                    @Override public String getOrDefault(String key) { return translations.has(key) ? translations.get(key).getAsString() : key; }
                    @Override public String getOrDefault(String key, String fallback) { return translations.has(key) ? translations.get(key).getAsString() : fallback; }
                    @Override public boolean has(String key) { return translations.has(key); }
                    @Override public boolean isDefaultRightToLeft() { return false; }
                    @Override public net.minecraft.util.FormattedCharSequence getVisualOrder(net.minecraft.network.chat.FormattedText text) {
                        return net.minecraft.util.FormattedCharSequence.forward(text.getString(),net.minecraft.network.chat.Style.EMPTY);
                    }
                });
                for (int width : new int[]{320,480,854}) {
                    var doc=ScreenThemeDomTest.page("chat",width);
                    try (var context = com.sighs.apricityui.init.Document.withContext(doc)) {
                    AmberSkyControls.bind(doc,Mode.FLOW,mode->{});
                    doc.commitRenderState(); com.minesystem.client.ui.AuiDom.commitLayout(doc);
                    assertSame(doc.body.querySelector(".bar"), doc.getElementById("skyModes").getParentElement());
                    for(var mode:Mode.values()) {
                        var button=doc.getElementById(AmberSkyControls.id(mode));
                        var label=button.querySelector(".sky-mode-label");
                        assertNotNull(label);
                        assertEquals(label.getTextContent(),button.getAttribute("aria-label"));
                        assertFalse(label.getTextContent().startsWith("minesystem."));
                        assertEquals("flex",button.getComputedStyle().get("display"));
                        assertEquals("center",button.getComputedStyle().get("align-items"));
                        assertEquals("center",button.getComputedStyle().get("justify-content"));
                        var outer=button.getBoundingClientRect(); var text=label.getBoundingClientRect();
                        assertTrue(text.height>0 && text.width>0);
                        assertTrue(text.top>=outer.top && text.bottom<=outer.bottom,locale+" text inside pill");
                        assertEquals(outer.top+outer.height/2,text.top+text.height/2,.6,locale+" vertical label centre");
                        assertEquals(outer.left+outer.width/2,text.left+text.width/2,.6,locale+" horizontal label centre");
                    }
                    }
                }
            }
        } finally {
            net.minecraft.locale.Language.inject(previous);
        }
    }
    @Test void switchingEveryModeLeavesTranscriptAndScrollAlone() throws Exception {
        var doc=ScreenThemeDomTest.page("chat",854);
        var row=AisysChatUi.appendMessage(doc,"ai","unchanged history");
        var messages=doc.getElementById("messages");
        int count=messages.getChildren().size();
        Mode[] selected={Mode.FLOW};
        AmberSkyControls.bind(doc,Mode.FLOW,mode->selected[0]=mode);
        for(var mode:Mode.values()) {
            var button=doc.getElementById(AmberSkyControls.id(mode));
            button.dispatchEvent(new Event(button,"click",true));
            assertEquals(mode,selected[0]);
            assertEquals("true",button.getAttribute("aria-pressed"));
            assertTrue(button.getAttribute("class").contains("active"));
            for (var candidate : Mode.values()) {
                var pill=doc.getElementById(AmberSkyControls.id(candidate));
                assertEquals(candidate==mode?"#eceef6":"#a3aac2",pill.querySelector(".sky-mode-label").getComputedStyle().get("color"));
            }
            for(var other:Mode.values()) if(other!=mode)
                assertEquals("false",doc.getElementById(AmberSkyControls.id(other)).getAttribute("aria-pressed"));
            assertEquals(count,messages.getChildren().size());
            assertSame(row,messages.getChildren().get(count-1));
            assertEquals("unchanged history",row.getTextContent());
        }
        AmberSkyControls.bind(doc,Mode.STATIC,mode->{});
        assertEquals("true",doc.getElementById("skySTATIC").getAttribute("aria-pressed"));
    }
    @Test void switchesAndEssentialControlsStayInsideSmallGuiBounds() throws Exception {
        for(int[] viewport:new int[][]{{320,180},{384,216},{480,270},{512,288},{854,480},{1280,720}}) {
            int w=viewport[0],h=viewport[1];
            var doc=ScreenThemeDomTest.page("chat",w);
            try (var context = com.sighs.apricityui.init.Document.withContext(doc)) {
            System.setProperty("aui.test.viewport.height",Integer.toString(h));
            doc.body.setInlineStyleProperty("height",h+"px");
            doc.body.getChildren().get(0).setInlineStyleProperty("height",h+"px");
            AisysChatUi.setStatus(doc,"思考中…");
            doc.commitRenderState(); com.minesystem.client.ui.AuiDom.commitLayout(doc);
            double previousRight=-1;
            for(String id:new String[]{"skyFLOW","skyBREATHE","skyDRAW","skySTATIC","close"}) {
                var box=doc.getElementById(id).getBoundingClientRect();
                assertTrue(box.width>0 && box.height>0,id+" visible at "+w);
                assertTrue(box.left>=previousRight-1,id+" overlaps at "+w);
                assertTrue(box.left>=0 && box.right<=w,id+" horizontal bounds at "+w+": "+box.right);
                assertTrue(box.top>=0 && box.bottom<=h,id+" vertical bounds");
                previousRight=box.right;
            }
            for(String id:new String[]{"input","send","messages"}) {
                var box=doc.getElementById(id).getBoundingClientRect();
                assertTrue(box.width>0 && box.height>0,id);
                assertTrue(box.right<=w+1 && box.bottom<=h+1,id+" overflow");
            }
            }
        }
    }
}
