package com.minesystem.client;

import com.minesystem.client.ui.AisysChatUi;
import com.sighs.apricityui.element.Body;
import com.sighs.apricityui.element.Head;
import com.sighs.apricityui.element.Html;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** DOM branches used when the chat screen attaches to an already-running reply. */
class AisysChatAttachmentDomTest {

    private static Document page() {
        Document document = new Document("test://chat-attachment", false);
        document.documentElement = new Html(document);
        document.head = new Head(document);
        document.body = new Body(document);
        document.documentElement.appendChild(document.head);
        document.documentElement.appendChild(document.body);

        Element messages = new Element(document, "div");
        messages.setAttribute("id", AisysChatUi.MESSAGES_ID);
        document.body.appendChild(messages);
        return document;
    }

    @Test
    void anAttachBeforeTheFirstTokenCreatesTheThinkingRow() {
        Element row = AisysChatScreen.appendAttachedReply(page(), "");

        assertNotNull(row);
        assertTrue(row.getAttribute("class").contains("thinking"));
        assertNotNull(firstChildWithClass(row, "dots"));
    }

    @Test
    void anAttachWithExistingTextRestoresAReplyBubble() {
        Element row = AisysChatScreen.appendAttachedReply(page(), "已经到达的回复");

        assertNotNull(row);
        assertTrue(row.getAttribute("class").contains("ai"));
        assertFalse(row.getAttribute("class").contains("thinking"));
        assertTrue(row.getTextContent().contains("已经到达的回复"));
    }
    private static Element firstChildWithClass(Element parent, String className) {
        for (Element child : parent.getChildren()) {
            String classes = child.getAttribute("class");
            if (classes != null && classes.contains(className)) return child;
        }
        return null;
    }
}
