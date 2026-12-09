package com.minesystem.client;

import com.mojang.blaze3d.vertex.VertexConsumer;
import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

class AmberLightingRenderTest {
    private record Vertex(float x, float y, float z, int color) {
        int alpha() { return color >>> 24; }
    }
    private static class Recorder implements VertexConsumer {
        final List<Vertex> vertices = new ArrayList<>();
        float x, y, z;
        int color;
        boolean fail;
        @Override public VertexConsumer vertex(double x, double y, double z) {
            if (fail) throw new IllegalStateException("synthetic vertex failure");
            this.x=(float)x; this.y=(float)y; this.z=(float)z; return this;
        }
        @Override public VertexConsumer color(int r,int g,int b,int a) { color=(a<<24)|(r<<16)|(g<<8)|b; return this; }
        @Override public void endVertex() { vertices.add(new Vertex(x,y,z,color)); }
        @Override public VertexConsumer uv(float u,float v) { return this; }
        @Override public VertexConsumer overlayCoords(int u,int v) { return this; }
        @Override public VertexConsumer uv2(int u,int v) { return this; }
        @Override public VertexConsumer normal(float x,float y,float z) { return this; }
        @Override public void defaultColor(int r,int g,int b,int a) { throw new AssertionError("no global colour state"); }
        @Override public void unsetDefaultColor() { throw new AssertionError("no global colour state"); }
    }
    private static Recorder mesh(int w,int h,AmberChatBackdrop.Mode mode,double seconds) {
        var recorder=new Recorder();
        AmberChatBackdrop.emitLighting(recorder,new Matrix4f(),w,h,mode,seconds);
        return recorder;
    }
    @Test void actualMeshHasAResolutionIndependentBoundAndConsistentWinding() {
        for(int[] size:new int[][]{{1,1},{320,180},{854,480},{3840,2160}}) {
            var vertices=mesh(size[0],size[1],AmberChatBackdrop.Mode.STATIC,0).vertices;
            assertEquals(1472,vertices.size(),"80 glow cells plus three 12x8 shafts, not per-pixel work");
            for(int i=0;i<vertices.size();i+=4) {
                var a=vertices.get(i);var b=vertices.get(i+1);var c=vertices.get(i+2);
                double winding=(b.x-a.x)*(c.y-a.y)-(b.y-a.y)*(c.x-a.x);
                assertTrue(winding<0,"all quads use the GUI fill winding");
                assertTrue(Float.isFinite(a.x)&&Float.isFinite(a.y));
            }
        }
        assertTrue(mesh(0,180,AmberChatBackdrop.Mode.FLOW,0).vertices.isEmpty());
    }
    @Test void shaftsFadeToTransparentAtBothEndsAndSidesWithSharedCornerColours() {
        var vertices=mesh(854,480,AmberChatBackdrop.Mode.STATIC,0).vertices;
        for(int beam=0;beam<3;beam++) {
            Map<List<Float>,Integer> shared=new HashMap<>();
            int peak=0;
            for(int segment=0;segment<12;segment++) for(int side=0;side<8;side++) {
                int first=320+beam*384+(segment*8+side)*4;
                for(int corner=0;corner<4;corner++) {
                    var v=vertices.get(first+corner);peak=Math.max(peak,v.alpha());
                    var prior=shared.putIfAbsent(List.of(v.x,v.y),v.color);
                    if(prior!=null) assertEquals(prior.intValue(),v.color,"neighbouring cells must not have colour seams");
                    if((segment==0 && corner<2)||(segment==11 && corner>=2)
                            ||(side==0 && (corner==0||corner==3))||(side==7 && (corner==1||corner==2)))
                        assertEquals(0,v.alpha(),"no rectangular outline or abrupt end caps");
                }
            }
            assertTrue(peak>=20 && peak<=45,"soft but visible shaft peak");
        }
        int upperRight=vertices.stream().filter(v->v.x>700&&v.y<10).mapToInt(Vertex::alpha).max().orElseThrow();
        int lowerLeft=vertices.stream().filter(v->v.x<10&&v.y>470).mapToInt(Vertex::alpha).max().orElseThrow();
        assertTrue(upperRight>lowerLeft+15,"broad illumination comes from the upper right");
    }
    @Test void renderedColoursBreatheButStaticVerticesAreIdenticalForEveryClock() {
        for(var mode:AmberChatBackdrop.Mode.values()) {
            var initial=mesh(854,480,mode,0).vertices;
            var later=mesh(854,480,mode,20).vertices;
            if(mode==AmberChatBackdrop.Mode.STATIC) assertEquals(initial,later);
            else {
                assertNotEquals(initial,later);
                for(int i=0;i<initial.size();i++) {
                    assertEquals(initial.get(i).x,later.get(i).x);
                    assertEquals(initial.get(i).y,later.get(i).y);
                }
            }
            for(double time:new double[]{Double.NaN,Double.POSITIVE_INFINITY,-1})
                assertEquals(initial,mesh(854,480,mode,time).vertices);
        }
    }
    @Test void productionVertexEmissionUsesCallerPoseWithoutMutatingIt() {
        var pose=new Matrix4f().translate(9,11,13);
        var before=new Matrix4f(pose);
        var recorder=new Recorder();
        AmberChatBackdrop.emitLighting(recorder,pose,854,480,AmberChatBackdrop.Mode.FLOW,1);
        assertEquals(before,pose);
        assertEquals(9,recorder.vertices.get(0).x);assertEquals(11,recorder.vertices.get(0).y);
        assertEquals(13,recorder.vertices.get(0).z);
        var failed=new Recorder();failed.fail=true;
        assertThrows(IllegalStateException.class,()->
                AmberChatBackdrop.emitLighting(failed,pose,854,480,AmberChatBackdrop.Mode.FLOW,0));
        assertEquals(before,pose,"mesh emission must not leak matrix changes even on failure");
    }
}
