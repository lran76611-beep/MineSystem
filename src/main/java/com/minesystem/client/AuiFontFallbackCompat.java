package com.minesystem.client;

import com.sighs.apricityui.render.Base;
import com.sighs.apricityui.spi.AuiClientService;
import com.sighs.apricityui.spi.AuiServices;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;

/**
 * Workaround for an ApricityUI 1.2.4 bug: text drawn through the vanilla-font
 * fallback corrupts the pending colour batch, so the fills in the same area
 * disappear while the text stays visible.
 *
 * <p>AUI accumulates rounded-rect fills in a shared vertex batch and submits it
 * with whatever shader is bound at submit time. The rasterised-text path flushes
 * that batch before it touches the shader ({@code ImageDrawer.innerBlit} calls
 * {@code Graph.endBatch()} first), but the fallback path does not — it goes
 * straight to {@code Font.drawInBatch}. So when a fill batch is still open and
 * any text on the page renders from the fallback, the fill vertices are later
 * submitted under the font shader, their vertex format no longer matches, and
 * every fill in that batch is dropped. Text is unaffected because it travels a
 * different pipeline, which is why the page shows text on a bare background.
 *
 * <p>Only the fallback path is affected, so the bug appears exactly when text
 * uses it: before the async raster finishes, and for any run whose font family
 * is not set. Because a dropped batch depends on where the flush boundary lands
 * relative to the shader change, the result flickers frame to frame rather than
 * failing permanently, and scrolling or refocusing can land on a good frame.
 *
 * <p>The fix mirrors what the rasterised path already does: commit the pending
 * geometry before the fallback font draw. Installed as a delegating client
 * service because the faulty call sits inside AUI and the SPI is public;
 * {@link AuiClientService} is registered once during AUI's own setup, so a
 * wrapper installed afterwards is not replaced.
 */
@OnlyIn(Dist.CLIENT)
public final class AuiFontFallbackCompat {

    private static boolean installed;

    private AuiFontFallbackCompat() {
    }

    /** Wraps the registered client service so fallback font draws flush first. */
    public static synchronized void install() {
        if (installed) return;
        AuiClientService original = AuiServices.client();
        if (original == null) return;
        if (Proxy.isProxyClass(original.getClass())
                && Proxy.getInvocationHandler(original) instanceof FlushBeforeFallbackFont) {
            installed = true;
            return;
        }

        AuiClientService wrapper = (AuiClientService) Proxy.newProxyInstance(
                AuiClientService.class.getClassLoader(),
                new Class<?>[]{AuiClientService.class},
                new FlushBeforeFallbackFont(original));
        AuiServices.setClient(wrapper);
        installed = true;
    }

    /** Delegates every call, flushing AUI's pending geometry before font draws. */
    private record FlushBeforeFallbackFont(AuiClientService delegate)
            implements java.lang.reflect.InvocationHandler {

        @Override
        public Object invoke(Object proxy, java.lang.reflect.Method method, Object[] args) throws Throwable {
            if ("drawDefaultFont".equals(method.getName())) {
                // Same boundary the rasterised-text path enforces in innerBlit.
                Base.commitDraws();
            }
            try {
                return method.invoke(delegate, args);
            } catch (InvocationTargetException e) {
                throw e.getCause();
            }
        }
    }
}
