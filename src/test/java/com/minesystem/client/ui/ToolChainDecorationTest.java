package com.minesystem.client.ui;

import com.minesystem.chat.TranscriptPlan;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class ToolChainDecorationTest {
    private record Painted(org.joml.Vector3f from, org.joml.Vector3f to, int color) {}
    private static class RecordingGraphics extends net.minecraft.client.gui.GuiGraphics {
        java.util.ArrayList<Painted> painted;
        int flushes;
        boolean failFill;
        RecordingGraphics() { super(null, null); }
        com.mojang.blaze3d.vertex.PoseStack recordedPose;
        @Override public com.mojang.blaze3d.vertex.PoseStack pose() { return recordedPose; }
        static RecordingGraphics create() throws ReflectiveOperationException {
            // GuiGraphics's constructor initializes ItemStack and the game registries.
            // Skip it only in this recording test; all paint entry calls are real.
            var field = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
            field.setAccessible(true);
            var unsafe = (sun.misc.Unsafe) field.get(null);
            var result = (RecordingGraphics) unsafe.allocateInstance(RecordingGraphics.class);
            result.painted = new java.util.ArrayList<>();
            result.recordedPose = new com.mojang.blaze3d.vertex.PoseStack();
            return result;
        }
        @Override public void flush() { flushes++; }
        @Override public void fill(int left, int top, int right, int bottom, int color) {
            if (failFill) throw new IllegalStateException("synthetic draw failure");
            var matrix = pose().last().pose();
            painted.add(new Painted(matrix.transformPosition(new org.joml.Vector3f(left, top, 0)),
                    matrix.transformPosition(new org.joml.Vector3f(right, bottom, 0)), color));
        }
    }

    @AfterEach void clear() {
        System.clearProperty("aui.test.viewport.width");
        System.clearProperty("aui.test.viewport.height");
    }
    @Test void dashesHaveRealGapsAndClipWithoutChangingPhase() {
        var full=ToolChainDecoration.dashes(10,0,24,0,0,100,100);
        assertEquals(List.of(new ToolChainDecoration.Dash(10,0,4),new ToolChainDecoration.Dash(10,7,11),
                new ToolChainDecoration.Dash(10,14,18),new ToolChainDecoration.Dash(10,21,24)),full);
        assertEquals(List.of(new ToolChainDecoration.Dash(10,3,4),new ToolChainDecoration.Dash(10,7,10)),
                ToolChainDecoration.dashes(10,0,24,0,3,100,10));
        assertTrue(ToolChainDecoration.dashes(-1,0,24,0,0,100,100).isEmpty());
        assertTrue(ToolChainDecoration.dashes(10,24,0,0,0,100,100).isEmpty());
        assertTrue(ToolChainDecoration.dashes(10,0,24,0,30,100,100).isEmpty());
        assertTrue(ToolChainDecoration.dashes(Double.NaN,0,24,0,0,100,100).isEmpty());
    }
    @Test void fullStrokesAreLongerThanGapsAndFractionalScrollKeepsTheirPhase() {
        var full=ToolChainDecoration.dashes(10,1.25,30,0,0,100,100);
        assertEquals(List.of(new ToolChainDecoration.Dash(10,2,5),new ToolChainDecoration.Dash(10,9,12),
                new ToolChainDecoration.Dash(10,16,19),new ToolChainDecoration.Dash(10,23,26)),full);
        assertEquals(full.subList(1,3),ToolChainDecoration.dashes(10,1.25,30,0,8,100,21));
        for(var dash:ToolChainDecoration.dashes(10,0,28,0,0,100,100))
            assertEquals(4,dash.bottom()-dash.top(),"unclipped stroke must read as a dash, not a dot");
    }
    @Test void onlyExpandedAdjacentToolsHaveRailsAndOutputKeepsItsOwnLazyBody() throws Exception {
        for(int width:new int[]{320,480,854}) {
            var doc=ScreenThemeDomTest.page("chat",width);
            try (var context = com.sighs.apricityui.init.Document.withContext(doc)) {
            AisysChatUi.renderEntries(doc,List.of(new TranscriptPlan.Tool("lookup","Error: not found",100L),
                    new TranscriptPlan.Tool("retry","line\n".repeat(20),200L),
                    new TranscriptPlan.Tool("result","ok",300L)),null);
            doc.commitRenderState(); com.minesystem.client.ui.AuiDom.commitLayout(doc);
            assertTrue(ToolChainDecoration.visibleDashes(doc).isEmpty());
            var group=doc.getElementById("messages").getChildren().get(0);
            group.querySelector(".tool-group-head").click();
            DisclosureTestFrames.finish(doc);
            doc.commitRenderState(); com.minesystem.client.ui.AuiDom.commitLayout(doc);
            var dashes=ToolChainDecoration.visibleDashes(doc);
            assertFalse(dashes.isEmpty(),"expanded real AUI coordinates produce rails at "+width
                    + " view=" + doc.getElementById("messages").getBoundingClientRect()
                    + " stars=" + group.querySelectorAll(".tool-star").stream()
                    .map(star -> star.getBoundingClientRect().toString()).toList());
            var rows=group.querySelectorAll(".tool-group-item");
            assertEquals("",rows.get(1).querySelector(".tool-body").getTextContent());
            var last=rows.get(2).querySelector(".tool-star").getBoundingClientRect();
            for(var dash:dashes) assertTrue(dash.bottom()<=last.top+last.height/2-3);
            rows.get(1).querySelector(".tool-head").click();
            DisclosureTestFrames.finish(doc);
            doc.commitRenderState(); com.minesystem.client.ui.AuiDom.commitLayout(doc);
            assertEquals("line\n".repeat(20),rows.get(1).querySelector(".tool-body").getTextContent());
            var view=doc.getElementById("messages").getBoundingClientRect();
            for(var dash:ToolChainDecoration.visibleDashes(doc)) {
                assertTrue(dash.top()>=view.top && dash.bottom()<=view.bottom);
                assertTrue(dash.x()>=view.left && dash.x()+1<=view.right);
            }
            group.querySelector(".tool-group-head").click();
            DisclosureTestFrames.finish(doc);
            assertTrue(ToolChainDecoration.visibleDashes(doc).isEmpty());
            }
        }
    }
    @Test void singletonGroupsHaveNoDanglingRails() throws Exception {
        var doc=ScreenThemeDomTest.page("chat",480);
        AisysChatUi.renderEntries(doc,List.of(new TranscriptPlan.Tool("single","ok")),null);
        doc.getElementById("messages").querySelector(".tool-group-head").click();
        DisclosureTestFrames.finish(doc);
        doc.commitRenderState(); com.minesystem.client.ui.AuiDom.commitLayout(doc);
        assertTrue(ToolChainDecoration.visibleDashes(doc).isEmpty());
    }
    @Test void explicitFailureDetectionNeverSearchesArbitraryPayloadText() {
        assertTrue(AisysChatUi.isExplicitToolFailure("Error: execution failed"));
        assertTrue(AisysChatUi.isExplicitToolFailure("  Error: execution failed"));
        for(String text:new String[]{"","ok","{broken json","{\"data\":{\"error\":\"domain fact\"}}",
                "No Error: present", "HTTP 503; retry succeeded","errors: 0","（这个工具没有返回内容）"})
            assertFalse(AisysChatUi.isExplicitToolFailure(text),text);
        assertFalse(AisysChatUi.isExplicitToolFailure(null));
    }
    @Test void actualDrawEntryUsesDocumentScaleForegroundDepthAndFlushes() throws Exception {
        var doc = ScreenThemeDomTest.page("chat",854);
        AisysChatUi.renderEntries(doc,List.of(new TranscriptPlan.Tool("first","ok"),new TranscriptPlan.Tool("second","ok")),null);
        doc.getElementById("messages").querySelector(".tool-group-head").click();
        DisclosureTestFrames.finish(doc);
        doc.commitRenderState(); com.minesystem.client.ui.AuiDom.commitLayout(doc);
        var viewport = com.sighs.apricityui.init.Document.class.getDeclaredField("viewport");
        viewport.setAccessible(true);
        for (float scale : new float[]{.5f, 1, 1.5f}) {
            viewport.set(doc,new com.sighs.apricityui.viewport.ApricityViewport(854,360,scale,1));
            var graphics = RecordingGraphics.create();
            graphics.pose().translate(9,11,13);
            var before = new org.joml.Matrix4f(graphics.pose().last().pose());
            var dashes = ToolChainDecoration.visibleDashes(doc);
            assertFalse(dashes.isEmpty());
            ToolChainDecoration.render(graphics,doc);
            assertEquals(dashes.size(),graphics.painted.size(),"actual fill calls, not just planned geometry");
            assertEquals(2,graphics.flushes);
            assertTrue(graphics.painted.stream().anyMatch(paint ->
                    paint.to.y()-paint.from.y() >= 3*scale-1e-4),"long strokes survive document scaling");
            for (int i=0;i<dashes.size();i++) {
                var dash=dashes.get(i); var paint=graphics.painted.get(i);
                assertEquals(9+dash.x()*scale,paint.from.x(),1e-4);
                assertEquals(11+dash.top()*scale,paint.from.y(),1e-4);
                assertEquals(scale,paint.to.x()-paint.from.x(),1e-4);
                assertEquals(13+com.sighs.apricityui.render.Base.getFlatOverlayZ(),paint.from.z(),1e-4);
                assertEquals(0x807E96C2,paint.color);
            }
            assertEquals(before,graphics.pose().last().pose(),"foreground transform must be restored");
        }
    }
    @Test void failedDrawRestoresPoseAndCollapsedGroupDoesNotStartABatch() throws Exception {
        var doc=ScreenThemeDomTest.page("chat",480);
        AisysChatUi.renderEntries(doc,List.of(new TranscriptPlan.Tool("first","ok"),new TranscriptPlan.Tool("second","ok")),null);
        doc.commitRenderState(); com.minesystem.client.ui.AuiDom.commitLayout(doc);
        var graphics=RecordingGraphics.create();
        ToolChainDecoration.render(graphics,doc);
        assertEquals(0,graphics.flushes);
        doc.getElementById("messages").querySelector(".tool-group-head").click();
        DisclosureTestFrames.finish(doc);
        doc.commitRenderState(); com.minesystem.client.ui.AuiDom.commitLayout(doc);
        graphics.failFill=true;
        var before=new org.joml.Matrix4f(graphics.pose().last().pose());
        assertThrows(IllegalStateException.class,()->ToolChainDecoration.render(graphics,doc));
        assertEquals(before,graphics.pose().last().pose());
        assertEquals(2,graphics.flushes);
    }
    @Test void overlayRailsStayInsideTheAnimatedDisclosureOnEveryFrame() throws Exception {
        var doc = ScreenThemeDomTest.page("chat", 854);
        try (var context = com.sighs.apricityui.init.Document.withContext(doc)) {
            AisysChatUi.renderEntries(doc, List.of(new TranscriptPlan.Tool("one", "A"),
                    new TranscriptPlan.Tool("two", "B"), new TranscriptPlan.Tool("three", "C")), null);
            doc.commitRenderState(); com.minesystem.client.ui.AuiDom.commitLayout(doc);
            var group = doc.getElementById("messages").getChildren().get(0);
            var head = group.querySelector(".tool-group-head");
            var clip = group.querySelector(".disclosure-clip");
            for (double start : new double[]{0, 1000}) {
                head.click();
                for (int elapsed : new int[]{0, 30, 60, 90, 120, 150, 180, 220}) {
                    AisysDisclosure.frameAt(doc, start + elapsed);
                    doc.commitRenderState(); com.minesystem.client.ui.AuiDom.commitLayout(doc);
                    var box = clip.getBoundingClientRect();
                    for (var dash : ToolChainDecoration.visibleDashes(doc)) {
                        assertTrue(dash.top() >= box.top, "rail above animated scissor");
                        assertTrue(dash.bottom() <= box.bottom, "rail below animated scissor");
                    }
                }
            }
            assertTrue(ToolChainDecoration.visibleDashes(doc).isEmpty(), "no rails after close");
        }
    }
    @Test void railsFadeWithTheContentInsteadOfPoppingOverItsEntrance() throws Exception {
        var doc = ScreenThemeDomTest.page("chat", 854);
        try (var context = com.sighs.apricityui.init.Document.withContext(doc)) {
            AisysChatUi.renderEntries(doc, List.of(new TranscriptPlan.Tool("one", "A"),
                    new TranscriptPlan.Tool("two", "B"), new TranscriptPlan.Tool("three", "C")), null);
            doc.commitRenderState(); com.minesystem.client.ui.AuiDom.commitLayout(doc);
            var group = doc.getElementById("messages").getChildren().get(0);
            group.querySelector(".tool-group-head").click();
            AisysDisclosure.frameAt(doc, 1000);
            doc.commitRenderState(); com.minesystem.client.ui.AuiDom.commitLayout(doc);
            assertTrue(ToolChainDecoration.visibleDashes(doc).isEmpty(), "invisible content has no opaque overlay");
            AisysDisclosure.frameAt(doc, 1110);
            doc.commitRenderState(); com.minesystem.client.ui.AuiDom.commitLayout(doc);
            var middle = ToolChainDecoration.visibleDashes(doc);
            assertFalse(middle.isEmpty());
            for (var dash : middle) assertTrue(dash.alpha() > 0 && dash.alpha() < 0x80);
            var graphics = RecordingGraphics.create();
            ToolChainDecoration.render(graphics, doc);
            assertEquals(middle.size(), graphics.painted.size());
            for (int i = 0; i < middle.size(); i++)
                assertEquals(middle.get(i).alpha(), graphics.painted.get(i).color() >>> 24);
            AisysDisclosure.frameAt(doc, 1300);
            doc.commitRenderState(); com.minesystem.client.ui.AuiDom.commitLayout(doc);
            assertTrue(ToolChainDecoration.visibleDashes(doc).stream().allMatch(dash -> dash.alpha() == 0x80));
        }
    }
}
