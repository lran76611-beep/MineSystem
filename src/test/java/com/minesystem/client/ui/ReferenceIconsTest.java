package com.minesystem.client.ui;

import com.minesystem.chat.reference.ChatReference;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ReferenceIconsTest {
    private static ChatReference reference(ChatReference.Kind kind, String id, String icon) {
        return ChatReference.of(kind, id, "test", "label", "", icon);
    }

    @Test
    void pureDescriptorsSelectOnlyValidatedRegistryTargetsAndVisibleFallbacks() {
        var item = ReferenceIcons.describe(reference(ChatReference.Kind.ITEM, "minecraft:stone", ""));
        assertEquals(new ReferenceIcons.Descriptor("item", "minecraft:stone", "marker"), item);
        assertEquals(new ReferenceIcons.Descriptor("block", "examplemod:decor/stone", "marker"),
                ReferenceIcons.describe(reference(ChatReference.Kind.BLOCK, "examplemod:decor/stone", "")));
        assertEquals(new ReferenceIcons.Descriptor("fluid", "examplemod:liquid", "marker"),
                ReferenceIcons.describe(reference(ChatReference.Kind.FLUID, "examplemod:liquid", "")));
        assertEquals(new ReferenceIcons.Descriptor("card", "examplemod:items/manual", "book"),
                ReferenceIcons.describe(reference(ChatReference.Kind.CARD, "card-id", "examplemod:items/manual")));
        assertEquals(new ReferenceIcons.Descriptor("card", "", "book"),
                ReferenceIcons.describe(reference(ChatReference.Kind.CARD, "card-id", "")));

        ChatReference unsafeItemId = ChatReference.of(ChatReference.Kind.ITEM, "https://example.invalid/icon.png",
                "registry", "literal label", "");
        assertEquals(new ReferenceIcons.Descriptor("item", "", "marker"), ReferenceIcons.describe(unsafeItemId));
        assertNull(ReferenceIcons.describe(reference(ChatReference.Kind.QUEST, "quest-id", "")));
        assertNull(ReferenceIcons.describe(reference(ChatReference.Kind.GOAL, "goal-id", "")));
    }

    @Test
    void appendBuildsFixedSizeNativeRendererDescriptorsWithoutRegistryReads() {
        Document document = new Document("test://reference-icons", false);
        Element parent = new Element(document, "div");
        ChatReference item = reference(ChatReference.Kind.ITEM, "minecraft:stone", "");
        ChatReference card = reference(ChatReference.Kind.CARD, "manual-card", "");

        ReferenceIcons.append(document, parent, item);
        ReferenceIcons.append(document, parent, card);
        ReferenceIcons.append(document, parent, reference(ChatReference.Kind.QUEST, "quest", ""));
        ReferenceIcons.append(document, parent, reference(ChatReference.Kind.GOAL, "goal", ""));

        assertEquals(2, parent.getChildren().size(), "TASK and GOAL references skip icon wrappers");
        Element itemWrapper = parent.getChildren().get(0);
        assertEquals("reference-icon", itemWrapper.getAttribute("class"));
        assertTrue(itemWrapper.getAttribute("style").contains("width:16px"));
        assertTrue(itemWrapper.getAttribute("style").contains("height:16px"));
        Element itemRenderer = itemWrapper.getChildren().get(0);
        assertInstanceOf(ReferenceIconElement.class, itemRenderer);
        assertEquals("item", itemRenderer.getAttribute("data-icon-kind"));
        assertEquals("minecraft:stone", itemRenderer.getAttribute("data-icon-id"));
        assertEquals("marker", itemRenderer.getAttribute("data-icon-fallback"));

        Element cardRenderer = parent.getChildren().get(1).getChildren().get(0);
        assertNotNull(cardRenderer);
        assertEquals("card", cardRenderer.getAttribute("data-icon-kind"));
        assertEquals("", cardRenderer.getAttribute("data-icon-id"));
        assertEquals("book", cardRenderer.getAttribute("data-icon-fallback"));
    }
    @Test
    void fluidTintMultipliesExistingColorAndAlphaWithoutMutatingDrawState() {
        float[] modulation = {0.5f, 0.25f, 1f, 0.4f};
        float[] result = ReferenceIcons.tint(0x804020ff, modulation);
        org.junit.jupiter.api.Assertions.assertArrayEquals(
                new float[] {64 / 255f * 0.5f, 32 / 255f * 0.25f, 1f, 128 / 255f * 0.4f}, result, 0.000001f);
        org.junit.jupiter.api.Assertions.assertArrayEquals(new float[] {0.5f, 0.25f, 1f, 0.4f}, modulation);
    }
    @Test
    void nativePaintAppliesAncestorTransformExactlyOnce() throws Exception {
        var document = ScreenThemeDomTest.page("chat", 640, 540);
        var previous = com.sighs.apricityui.spi.AuiServices.render();
        var vertices = new java.util.ArrayList<org.joml.Vector3f>();
        var capture = (com.sighs.apricityui.spi.AuiRenderService) java.lang.reflect.Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[] {com.sighs.apricityui.spi.AuiRenderService.class},
                (proxy, method, args) -> {
                    if (method.getName().equals("beginMesh")) return com.sighs.apricityui.spi.MeshBuilder.of(new Object());
                    if (method.getName().equals("emitVertex") && (int) args[5] == 0x45
                            && (int) args[6] == 0x3b && (int) args[7] == 0x35) {
                        vertices.add(((org.joml.Matrix4f) args[1]).transformPosition(
                                new org.joml.Vector3f((float) args[2], (float) args[3], (float) args[4])));
                    }
                    if (method.getReturnType() == boolean.class) return false;
                    if (method.getReturnType() == int.class) return 0;
                    if (method.getReturnType() == float.class) return 0f;
                    return null;
                });
        try (var ignored = Document.withContext(document)) {
            Element parent = document.getElementById(AisysChatUi.MESSAGES_ID);
            parent.setInlineStyleProperty("transform", "translate(13px,17px) scale(1.5)");
            ReferenceIcons.append(document, parent,
                    reference(ChatReference.Kind.ITEM, "missing-representation", ""));
            document.flushPendingStyleUpdates();
            document.commitRenderState();
            com.minesystem.client.ui.AuiDom.commitLayout(document);
            Element renderer = parent.querySelector(ReferenceIcons.RENDERER_TAG);
            var rect = com.sighs.apricityui.render.Rect.of(renderer);
            var position = rect.getBodyRectPosition();
            var transform = com.sighs.apricityui.render.Base.prepareWorldTransform(renderer);
            org.junit.jupiter.api.Assertions.assertFalse(transform.equals(new org.joml.Matrix4f()));
            var expected = transform.transformPosition(new org.joml.Vector3f((float) position.x, (float) position.y, 0));
            var expectedEnd = transform.transformPosition(new org.joml.Vector3f((float) position.x + 16, (float) position.y + 16, 0));
            com.sighs.apricityui.spi.AuiServices.setRender(capture);
            new com.sighs.apricityui.render.RenderNode.ElementPhaseNode(renderer,
                    com.sighs.apricityui.render.Base.RenderPhase.BODY).render(new com.mojang.blaze3d.vertex.PoseStack());
            assertTrue(vertices.size() >= 3, "capture the actual native missing-marker draw, not only DOM geometry");
            assertEquals(expected.x, vertices.get(0).x, 0.001, "ancestor translation is applied once");
            assertEquals(expected.y, vertices.get(0).y, 0.001);
            assertEquals(expectedEnd.x, vertices.get(2).x, 0.001, "ancestor scale is applied once");
            assertEquals(expectedEnd.y, vertices.get(2).y, 0.001);
        } finally {
            com.sighs.apricityui.render.Base.commitDraws();
            com.sighs.apricityui.spi.AuiServices.setRender(previous);
            document.disposeLifecycle();
            com.sighs.apricityui.layout.Size.clearViewportOverride();
            System.clearProperty("aui.test.viewport.width"); System.clearProperty("aui.test.viewport.height");
        }
    }
}
