package com.minesystem.client.ui;

import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import com.sighs.apricityui.spi.AuiServices;
import com.sighs.apricityui.spi.AuiRenderService;
import java.lang.reflect.Proxy;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ChatPortraitShutdownTest {
    @AfterEach void clear() {
        System.clearProperty("aui.test.viewport.width");
        System.clearProperty("aui.test.viewport.height");
    }

    // Allocate only the player shell: no Minecraft GL/bootstrap or native images are used.
    private static PortraitTexture shell() throws Exception {
        var field=sun.misc.Unsafe.class.getDeclaredField("theUnsafe");field.setAccessible(true);
        var player=(PortraitTexture)((sun.misc.Unsafe)field.get(null)).allocateInstance(PortraitTexture.class);
        set(player,"running",true);
        set(player,"requestedIndex",-1);
        set(player,"decodedIndex",-1);
        set(player,"cursor",-1);
        return player;
    }
    private static void set(Object object,String name,Object value) throws Exception {
        var field=PortraitTexture.class.getDeclaredField(name);field.setAccessible(true);field.set(object,value);
    }
    private static Object get(Object object,String name) throws Exception {
        var field=PortraitTexture.class.getDeclaredField(name);field.setAccessible(true);return field.get(object);
    }
    @SuppressWarnings("unchecked") private static <T> T stageMap(String name) throws Exception {
        var field=AisysPortraitStage.class.getDeclaredField(name);field.setAccessible(true);return (T)field.get(null);
    }
    private static AuiRenderService recording(AtomicInteger closes) {
        return (AuiRenderService)Proxy.newProxyInstance(AuiRenderService.class.getClassLoader(),new Class<?>[]{AuiRenderService.class},(proxy,method,args)->{
            if(method.getName().equals("closeTexture"))closes.incrementAndGet();
            if(method.getReturnType()==boolean.class)return false;
            if(method.getReturnType()==int.class)return 0;
            if(method.getReturnType()==float.class)return 0f;
            if(method.getReturnType()==double.class)return 0d;
            return null;
        });
    }

    @Test void uninstallClosesOnlyItsDocumentAndCanBeRepeatedBeforeReinstall() throws Exception {
        var original=AuiServices.render();var closes=new AtomicInteger();AuiServices.setRender(recording(closes));
        var doc=ScreenThemeDomTest.page("chat",480);var other=ScreenThemeDomTest.page("chat",480);
        Map<Element,PortraitTexture> clips=stageMap("CLIPS");
        Map<Document,String> showing=stageMap("SHOWING"),resting=stageMap("RESTING");
        Map<Element,Long> fades=stageMap("FADE_DONE");Set<Element> instant=stageMap("PENDING_INSTANT");
        var art=new Element(doc,"texture");art.setAttribute("class","portrait-art");
        var layers=new Element(doc,"div");layers.setAttribute("id","portraitLayers");layers.appendChild(art);
        var portrait=doc.getElementById("portrait");portrait.appendChild(layers);
        var player=shell();var foreign=shell();var foreignArt=new Element(other,"texture");
        clips.put(art,player);clips.put(foreignArt,foreign);showing.put(doc,"idle");resting.put(doc,"idle");
        fades.put(layers,Long.MAX_VALUE);instant.add(layers);
        try {
            AisysPortraitStage.uninstall(doc);
            assertEquals(1,closes.get());assertEquals(false,get(player,"running"));
            assertFalse(clips.containsKey(art));assertSame(foreign,clips.get(foreignArt));
            assertFalse(showing.containsKey(doc));assertFalse(resting.containsKey(doc));
            assertFalse(fades.containsKey(layers));assertFalse(instant.contains(layers));
            assertNull(doc.getElementById("portraitLayers"));assertSame(portrait,doc.getElementById("portrait"));
            AisysPortraitStage.uninstall(doc);assertEquals(1,closes.get());
            var replacement=new Element(doc,"div");replacement.setAttribute("id","portraitLayers");portrait.appendChild(replacement);
            assertSame(replacement,doc.getElementById("portraitLayers"));
            AisysPortraitStage.forget(doc);assertNull(doc.getElementById("portraitLayers"));
        } finally { AisysPortraitStage.forget(doc);AisysPortraitStage.forget(other);AuiServices.setRender(original); }
    }

    @Test void closingAnInFlightDecoderStopsRequestsAndDoesNotRestartIt() throws Exception {
        var original=AuiServices.render();var closes=new AtomicInteger();AuiServices.setRender(recording(closes));
        var player=shell();var entered=new CountDownLatch(1);var release=new CountDownLatch(1);var opens=new AtomicInteger();
        set(player,"frames",(PortraitTexture.FrameSource)index->{opens.incrementAndGet();entered.countDown();release.await();return null;});
        var request=PortraitTexture.class.getDeclaredMethod("request",int.class);request.setAccessible(true);
        try {
            request.invoke(player,0);assertTrue(entered.await(2,TimeUnit.SECONDS));
            var worker=(Thread)get(player,"worker");
            player.close();release.countDown();worker.join(2000);
            assertFalse(worker.isAlive());assertEquals(1,closes.get());
            request.invoke(player,1);player.restart(1000);assertFalse(player.pump(1001));player.close();
            assertEquals(1,opens.get());assertEquals(1,closes.get());assertSame(worker,get(player,"worker"));
            assertNull(get(player,"decoded"));
        } finally {release.countDown();player.close();AuiServices.setRender(original);}
    }
}
