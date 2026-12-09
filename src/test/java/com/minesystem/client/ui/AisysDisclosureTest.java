package com.minesystem.client.ui;

import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import com.sighs.apricityui.render.Drawer;
import com.sighs.apricityui.style.Text;
import net.minecraft.network.chat.Component;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class AisysDisclosureTest {

    @AfterEach
    void clearViewport() {
        System.clearProperty("aui.test.viewport.width");
        System.clearProperty("aui.test.viewport.height");
    }

    private static final class Parts {
        final Element entry;
        final Element head;
        final Element chevron;
        final Element body;
        final Element clip;
        final Element spacer;
        final Element content;

        Parts(Element entry, Element head, Element chevron, Element body, Element clip,
              Element spacer, Element content) {
            this.entry = entry;
            this.head = head;
            this.chevron = chevron;
            this.body = body;
            this.clip = clip;
            this.spacer = spacer;
            this.content = content;
        }
    }

    private static Parts disclosure(Document document, Element messages, Runnable beforeOpen) {
        Element entry = AuiDom.create(document, "div", "msg disclosure-test");
        Element head = AuiDom.create(document, "div", "disclosure-head");
        Element title = AuiDom.create(document, "span", "disclosure-title");
        title.setTextContent("Keep this heading");
        head.setAttribute("title", "initial title");
        Element chevron = new Element(document, "svg");
        Element body = AuiDom.create(document, "div", "preserved-body");
        body.setInlineStyleProperty("padding", "8px");
        body.setInlineStyleProperty("margin", "5px");
        Document.runWithContext(document, () -> {
            head.appendChild(title);
            head.appendChild(chevron);
            entry.appendChild(head);
        });
        Element clip = AisysDisclosure.wrap(document, head, chevron, body, messages, beforeOpen);
        assertNotNull(clip);
        Element spacer = clip.querySelector(".disclosure-spacer");
        Element content = clip.querySelector(".disclosure-content");
        assertNotNull(spacer);
        assertNotNull(content);
        Document.runWithContext(document, () -> {
            entry.appendChild(clip);
            messages.appendChild(entry);
        });
        return new Parts(entry, head, chevron, body, clip, spacer, content);
    }

    private static void commit(Document document) {
        try (var context = Document.withContext(document)) {
            document.flushPendingStyleUpdates();
            document.commitRenderState();
            com.minesystem.client.ui.AuiDom.commitLayout(document);
        }
    }

    private static double inlinePixels(Element element, String property) {
        String value = element.getInlineStylePropertyValue(property);
        return Double.parseDouble(value.substring(0, value.length() - 2));
    }

    private static double opacity(Element content) {
        return Double.parseDouble(content.getInlineStylePropertyValue("opacity"));
    }

    private static double translateY(Element content) {
        String value = content.getInlineStylePropertyValue("transform");
        assertTrue(value.startsWith("translateY(") && value.endsWith("px)"), value);
        return Double.parseDouble(value.substring(11, value.length() - 3));
    }

    private static double angle(Element chevron) {
        String value = chevron.getInlineStylePropertyValue("transform");
        assertTrue(value.startsWith("rotate(") && value.endsWith("deg)"), value);
        return Double.parseDouble(value.substring(7, value.length() - 4));
    }

    @Test
    void numericFramesCompleteCloseAndAutoReopenWithoutLosingLazyContentOrOtherRows() throws Exception {
        Document document = ScreenThemeDomTest.page("chat", 854);
        Element messages = document.getElementById(AisysChatUi.MESSAGES_ID);
        Element before = AuiDom.create(document, "div", "unrelated-row");
        before.setTextContent("before disclosure");
        Element after = AuiDom.create(document, "div", "unrelated-row");
        after.setTextContent("after disclosure");
        Document.runWithContext(document, () -> messages.appendChild(before));

        AtomicInteger loads = new AtomicInteger();
        boolean[] loaded = {false};
        Parts[] holder = new Parts[1];
        Parts parts = disclosure(document, messages, () -> {
            if (!loaded[0]) {
                holder[0].body.setTextContent("lazy result\nretained after collapse");
                loaded[0] = true;
                loads.incrementAndGet();
            }
        });
        holder[0] = parts;
        Document.runWithContext(document, () -> messages.appendChild(after));

        assertEquals("none", parts.body.getInlineStylePropertyValue("display"));
        assertEquals("none", parts.clip.getInlineStylePropertyValue("display"));
        assertEquals("", parts.body.getTextContent());
        assertEquals("8px", parts.body.getInlineStylePropertyValue("padding"));
        assertEquals("5px", parts.body.getInlineStylePropertyValue("margin"));
        assertEquals("Keep this heading", parts.head.querySelector(".disclosure-title").getTextContent());
        assertEquals("false", parts.head.getAttribute("aria-expanded"));
        assertEquals(Component.translatable("minesystem.chat.card.expand").getString(),
                parts.head.getAttribute("aria-label"));
        assertEquals(Component.translatable("minesystem.chat.card.expand").getString(),
                parts.head.getAttribute("title"));

        parts.head.click();
        assertEquals(1, loads.get());
        assertEquals("true", parts.head.getAttribute("aria-expanded"));
        assertEquals(Component.translatable("minesystem.chat.card.collapse").getString(),
                parts.head.getAttribute("aria-label"));
        assertEquals(Component.translatable("minesystem.chat.card.collapse").getString(),
                parts.head.getAttribute("title"));
        assertEquals("lazy result\nretained after collapse", parts.body.getTextContent());
        assertEquals("block", parts.body.getInlineStylePropertyValue("display"));
        assertEquals("block", parts.clip.getInlineStylePropertyValue("display"));
        assertEquals("none", parts.clip.getInlineStylePropertyValue("pointer-events"));
        assertEquals("none", parts.content.getInlineStylePropertyValue("pointer-events"));
        AisysDisclosure.frameAt(document, 1000.0);
        commit(document);
        assertEquals(0.0, opacity(parts.content), 0.001);
        assertEquals(2.0, translateY(parts.content), 0.001);
        AisysDisclosure.frameAt(document, 1090.0);
        commit(document);
        double middle = inlinePixels(parts.spacer, "height");
        double middleAngle = angle(parts.chevron);
        double middleOpacity = opacity(parts.content);
        double middleOffset = translateY(parts.content);
        assertTrue(middle > 0.0, "height advances from its pinned closed value");
        assertTrue(middleAngle > 0.0 && middleAngle < 90.0, "chevron rotates with the height");
        assertTrue(middleOpacity > 0.0 && middleOpacity < 1.0, "content fades in smoothly");
        assertTrue(middleOffset >= -0.6 && middleOffset <= 2.0,
                "content motion stays within its subtle entrance range");
        AisysDisclosure.frameAt(document, 1220.0);
        commit(document);
        assertEquals("auto", parts.clip.getInlineStylePropertyValue("height"));
        assertEquals(90.0, angle(parts.chevron), 0.001);
        assertEquals(1.0, opacity(parts.content), 0.001);
        assertEquals(0.0, translateY(parts.content), 0.001);
        assertNotEquals("none", parts.clip.getInlineStylePropertyValue("pointer-events"));
        assertNotEquals("none", parts.content.getInlineStylePropertyValue("pointer-events"));
        double fullyOpenHeight = parts.clip.getBoundingClientRect().height;
        assertTrue(fullyOpenHeight > middle, "final auto height is complete and unclipped");

        parts.head.click();
        assertEquals("none", parts.clip.getInlineStylePropertyValue("pointer-events"));
        assertEquals("none", parts.content.getInlineStylePropertyValue("pointer-events"));
        AisysDisclosure.frameAt(document, 2000.0);
        AisysDisclosure.frameAt(document, 2090.0);
        commit(document);
        assertTrue(inlinePixels(parts.spacer, "height") < fullyOpenHeight);
        assertTrue(angle(parts.chevron) < 90.0);
        double closingOpacity = opacity(parts.content);
        double closingOffset = translateY(parts.content);
        assertTrue(closingOpacity > 0.0 && closingOpacity < 1.0, "close fades the plane out");
        assertTrue(closingOffset < 0.0 && closingOffset > -2.0, "close lifts the plane subtly");
        AisysDisclosure.frameAt(document, 2220.0);
        commit(document);
        assertEquals("none", parts.body.getInlineStylePropertyValue("display"));
        assertEquals("none", parts.clip.getInlineStylePropertyValue("display"));
        assertEquals(0.0, parts.clip.getBoundingClientRect().height, 0.001,
                "completed closed disclosure occupies no layout height");
        assertEquals(0.0, opacity(parts.content), 0.001);
        assertEquals(-2.0, translateY(parts.content), 0.001);
        assertEquals("lazy result\nretained after collapse", parts.body.getTextContent(),
                "collapsing does not remove body content");
        assertEquals("Keep this heading", parts.head.querySelector(".disclosure-title").getTextContent(), "visible header text is untouched");

        parts.head.click();
        assertEquals(1, loads.get(), "the caller's loaded-once guard remains in control");
        AisysDisclosure.frameAt(document, 3000.0);
        AisysDisclosure.frameAt(document, 3220.0);
        commit(document);
        assertEquals("auto", parts.clip.getInlineStylePropertyValue("height"));
        assertEquals("block", parts.body.getInlineStylePropertyValue("display"));
        assertTrue(parts.clip.getBoundingClientRect().height > 0.0);
        assertSame(before, messages.getChildren().get(0));
        assertSame(parts.entry, messages.getChildren().get(1));
        assertSame(after, messages.getChildren().get(2));
        assertEquals("before disclosure", before.getTextContent());
        assertEquals("after disclosure", after.getTextContent());
    }

    @Test
    void rapidReverseKeepsHeightAngleOpacityAndTranslationContinuous() throws Exception {
        Document document = ScreenThemeDomTest.page("chat", 854);
        Element messages = document.getElementById(AisysChatUi.MESSAGES_ID);
        AtomicInteger lazyLoad = new AtomicInteger();
        boolean[] loaded = {false};
        Parts[] holder = new Parts[1];
        Parts parts = disclosure(document, messages, () -> {
            if (!loaded[0]) {
                holder[0].body.setTextContent("A multi-line result\nthat grows beyond its heading.");
                loaded[0] = true;
                lazyLoad.incrementAndGet();
            }
        });
        holder[0] = parts;
        parts.head.click();
        AisysDisclosure.frameAt(document, 10.0);
        AisysDisclosure.frameAt(document, 60.0);
        double pinnedHeight = inlinePixels(parts.spacer, "height");
        double pinnedAngle = angle(parts.chevron);
        double pinnedOpacity = opacity(parts.content);
        double pinnedOffset = translateY(parts.content);
        assertTrue(pinnedHeight > 0.0 && pinnedAngle > 0.0);
        assertTrue(pinnedOpacity > 0.0 && pinnedOpacity < 1.0);

        parts.head.click();
        assertEquals(pinnedHeight, inlinePixels(parts.spacer, "height"), 0.001);
        assertEquals(pinnedAngle, angle(parts.chevron), 0.001);
        assertEquals(pinnedOpacity, opacity(parts.content), 0.001);
        assertEquals(pinnedOffset, translateY(parts.content), 0.001);
        AisysDisclosure.frameAt(document, 1000.0);
        assertEquals(pinnedHeight, inlinePixels(parts.spacer, "height"), 0.001,
                "the first frame establishes the reverse animation start");
        AisysDisclosure.frameAt(document, 1040.0);
        assertTrue(inlinePixels(parts.spacer, "height") < pinnedHeight);
        double reversedHeight = inlinePixels(parts.spacer, "height");
        double reversedAngle = angle(parts.chevron);
        double reversedOpacity = opacity(parts.content);
        double reversedOffset = translateY(parts.content);

        parts.head.click();
        assertEquals(reversedHeight, inlinePixels(parts.spacer, "height"), 0.001);
        assertEquals(reversedAngle, angle(parts.chevron), 0.001);
        assertEquals(reversedOpacity, opacity(parts.content), 0.001);
        assertEquals(reversedOffset, translateY(parts.content), 0.001);
        AisysDisclosure.frameAt(document, 2000.0);
        AisysDisclosure.frameAt(document, 2220.0);
        commit(document);
        assertEquals("auto", parts.clip.getInlineStylePropertyValue("height"));
        assertEquals("A multi-line result\nthat grows beyond its heading.", parts.body.getTextContent());
        assertEquals(1, lazyLoad.get(), "caller loaded-once policy is preserved across reversals");
        assertEquals(1.0, opacity(parts.content), 0.001);
        assertEquals(0.0, translateY(parts.content), 0.001);
    }

    @Test
    void intermediateSpacerFramesAndDocumentCommitPreserveTextAndWrappedCache() throws Exception {
        Document document = ScreenThemeDomTest.page("chat", 854);
        Element messages = document.getElementById(AisysChatUi.MESSAGES_ID);
        Parts parts = disclosure(document, messages, null);
        parts.body.setTextContent("A long paragraph with enough words to wrap in the disclosure body.");
        parts.head.click();
        AisysDisclosure.frameAt(document, 100.0);
        commit(document);

        Text originalText = Text.of(parts.body);
        Text.wrapCached(parts.body, originalText);
        Object originalWrapped = parts.body.getRenderer().wrappedText.get();
        assertNotNull(originalText);
        assertNotNull(originalWrapped);
        messages.clearDirtyFlags();

        AisysDisclosure.frameAt(document, 200.0);
        assertFalse(messages.hasDirtyFlag(Drawer.RELAYOUT),
                "the animator must not explicitly mark the transcript for RELAYOUT");
        commit(document);
        Text afterFrame = Text.of(parts.body);
        Text.wrapCached(parts.body, afterFrame);
        assertSame(originalText, afterFrame, "the body Text object survives spacer layout");
        assertSame(originalWrapped, parts.body.getRenderer().wrappedText.get(),
                "height animation on the empty spacer must not clear wrappedText");
    }


    @Test
    void openAutoHeightTracksNestedGrowthAndResize() throws Exception {
        Document document = ScreenThemeDomTest.page("chat", 854);
        Element messages = document.getElementById(AisysChatUi.MESSAGES_ID);
        Element content = AuiDom.create(document, "div", "initial-content");
        content.setTextContent("nested content");
        Parts parts = disclosure(document, messages, null);
        Document.runWithContext(document, () -> parts.body.appendChild(content));
        parts.head.click();
        AisysDisclosure.frameAt(document, 0.0);
        AisysDisclosure.frameAt(document, 220.0);
        commit(document);
        double shortHeight = parts.clip.getBoundingClientRect().height;

        Element nested = AuiDom.create(document, "div", "nested-growth");
        nested.setInlineStyleProperty("height", "80px");
        Document.runWithContext(document, () -> parts.body.appendChild(nested));
        commit(document);
        double grownHeight = parts.clip.getBoundingClientRect().height;
        assertTrue(grownHeight >= shortHeight + 79.0,
                "natural auto height includes descendants added after the opening animation");
        nested.setInlineStyleProperty("height", "140px");
        commit(document);
        assertTrue(parts.clip.getBoundingClientRect().height >= grownHeight + 59.0,
                "the open clip follows subsequent content resizing without a maximum-height cap");
        assertEquals("auto", parts.clip.getInlineStylePropertyValue("height"));
    }

    @Test
    void reducedMotionIsImmediateAndRemovedOrDisposedDocumentsAreHarmless() throws Exception {
        Document document = ScreenThemeDomTest.page("chat", 854);
        Element root = document.documentElement;
        root.setAttribute("class", "custom-root motion-reduced theme-dark");
        Element messages = document.getElementById(AisysChatUi.MESSAGES_ID);
        Parts[] holder = new Parts[1];
        Parts reduced = disclosure(document, messages, () -> holder[0].body.setTextContent("instant"));
        holder[0] = reduced;
        reduced.head.click();
        assertEquals("auto", reduced.clip.getInlineStylePropertyValue("height"));
        assertEquals("block", reduced.clip.getInlineStylePropertyValue("display"));
        assertEquals(90.0, angle(reduced.chevron), 0.001);
        assertEquals(1.0, opacity(reduced.content), 0.001);
        assertEquals("custom-root motion-reduced theme-dark", root.getAttribute("class"),
                "motion preference handling must retain unrelated root flags");

        Document activeDocument = ScreenThemeDomTest.page("chat", 854);
        Element activeMessages = activeDocument.getElementById(AisysChatUi.MESSAGES_ID);
        Parts detached = disclosure(activeDocument, activeMessages, () -> { });
        detached.head.click();
        AisysDisclosure.frameAt(activeDocument, 10.0);
        Document.runWithContext(activeDocument, () -> activeMessages.removeChild(detached.entry));
        assertDoesNotThrow(() -> AisysDisclosure.frameAt(activeDocument, 20.0));
        assertDoesNotThrow(detached.head::click);
        activeDocument.disposeLifecycle();
        assertDoesNotThrow(() -> AisysDisclosure.frameAt(activeDocument, 30.0));

        Document disposedDocument = ScreenThemeDomTest.page("chat", 854);
        Element disposedMessages = disposedDocument.getElementById(AisysChatUi.MESSAGES_ID);
        Parts inFlight = disclosure(disposedDocument, disposedMessages, () -> { });
        inFlight.head.click();
        AisysDisclosure.frameAt(disposedDocument, 40.0);
        disposedDocument.disposeLifecycle();
        assertDoesNotThrow(() -> AisysDisclosure.frameAt(disposedDocument, 50.0));
    }
}
