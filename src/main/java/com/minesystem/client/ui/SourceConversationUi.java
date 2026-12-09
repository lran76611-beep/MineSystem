package com.minesystem.client.ui;

import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import net.minecraft.network.chat.Component;

/** Read-only source navigation deliberately has no composer or send controls. */
public final class SourceConversationUi {
    private SourceConversationUi() { }

    public static void prepare(Document document, Runnable latest, Runnable close) {
        AisysChatUi.localize(document);
        Document.runWithContext(document, () -> {
            for (String id : new String[]{"composer", "portrait", "skyModes", "webChatQuality"}) {
                Element element = document.getElementById(id);
                if (element != null && element.parentElement != null) element.parentElement.removeChild(element);
            }
            Element messages = document.getElementById(AisysChatUi.MESSAGES_ID);
            if (messages != null && messages.parentElement != null) {
                Element bar = AuiDom.create(document, "div", "source-conversation-nav");
                bar.setInlineStyleProperty("display", "flex");
                bar.setInlineStyleProperty("align-items", "center");
                bar.setInlineStyleProperty("gap", "8px");
                Element label = AuiDom.create(document, "span", "hint");
                label.setTextContent(Component.translatable("minesystem.chat.source.readonly").getString());
                Element button = AuiDom.create(document, "button", "btn");
                button.setAttribute("id", "sourceLatest");
                button.setTextContent(Component.translatable("minesystem.chat.source.latest").getString());
                button.addEventListener("click", event -> latest.run());
                bar.appendChild(label);
                bar.appendChild(button);
                messages.parentElement.insertBefore(bar, messages);
                AuiDom.inserted(bar);
            }
        });
        Element closeButton = document.getElementById(AisysChatUi.CLOSE_ID);
        if (closeButton != null) closeButton.addEventListener("click", event -> close.run());
        AisysChatUi.setStatusKey(document, "minesystem.chat.source.loading");
    }
}
