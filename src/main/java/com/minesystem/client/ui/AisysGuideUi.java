package com.minesystem.client.ui;

import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import net.minecraft.network.chat.Component;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;

import java.util.List;

/** DOM renderer for the lightweight 4-tab in-game usage guide ({@code screens/guide.html}). */
@OnlyIn(Dist.CLIENT)
public final class AisysGuideUi {

    public enum Section {
        BASICS("guideTabBasics", "minesystem.guide.tab.basics"),
        PROGRESS("guideTabProgress", "minesystem.guide.tab.progress"),
        BOND("guideTabBond", "minesystem.guide.tab.bond"),
        VOICE("guideTabVoice", "minesystem.guide.tab.voice"),
        DSH("guideTabDsh", "minesystem.guide.tab.dsh");

        public final String buttonId;
        public final String labelKey;

        Section(String buttonId, String labelKey) {
            this.buttonId = buttonId;
            this.labelKey = labelKey;
        }
    }

    public record Card(String badge, String title, String body) {
    }

    private AisysGuideUi() {
    }

    public static void localizeChrome(Document document, String wheelKey) {
        if (document == null || document.isDisposed()) return;
        AuiDom.setText(document.getElementById("guideTitle"),
                Component.translatable("minesystem.guide.title").getString());
        AuiDom.setText(document.getElementById("guideSubtitle"),
                Component.translatable("minesystem.guide.subtitle").getString());
        for (Section section : Section.values()) {
            AuiDom.setText(document.getElementById(section.buttonId),
                    Component.translatable(section.labelKey).getString());
        }
        AuiDom.setText(document.getElementById("guideFootNote"),
                Component.translatable("minesystem.guide.footNote", safeKey(wheelKey, "K")).getString());
        AuiDom.setText(document.getElementById("guideCopyDsh"),
                Component.translatable("minesystem.guide.copyDsh").getString());
        AuiDom.setText(document.getElementById("guideOpenChat"),
                Component.translatable("minesystem.guide.openChat").getString());
        AuiDom.setText(document.getElementById("guideOpenSettings"),
                Component.translatable("minesystem.guide.openSettings").getString());
    }

    public static void renderSection(Document document, Section section,
                                     String personaName, String wheelKey, String voiceKey) {
        if (document == null || document.isDisposed()) return;
        Section active = section == null ? Section.BASICS : section;
        boolean dark = AisysPageTheme.isNight(document);
        for (Section candidate : Section.values()) {
            Element tab = document.getElementById(candidate.buttonId);
            if (tab == null) continue;
            boolean on = candidate == active;
            tab.setAttribute("aria-selected", Boolean.toString(on));
            tab.setInlineStyleProperty("background", on ? (dark ? "#2d354a" : "#f4efe4") : "transparent");
            tab.setInlineStyleProperty("border-color", on ? "#d9a441" : (dark ? "#3a4259" : "#d8d1c5"));
            tab.setInlineStyleProperty("color", on ? (dark ? "#f5e3b3" : "#6f4a11") : (dark ? "#aeb6cc" : "#5e5768"));
            AuiDom.touch(tab);
        }

        Element cards = document.getElementById("guideCards");
        if (cards == null) return;
        List<Card> items = cardsFor(active, personaName, wheelKey, voiceKey);
        try (Document.ContextScope ignored = Document.withContext(document)) {
            cards.setTextContent("");
            for (Card item : items) {
                Element card = AuiDom.create(document, "div", "guide-card");
                Element head = AuiDom.create(document, "div", "guide-card-head");
                Element badge = AuiDom.create(document, "span", "guide-badge");
                badge.setTextContent(item.badge());
                Element title = AuiDom.create(document, "span", "guide-card-title");
                title.setTextContent(item.title());
                Element body = AuiDom.create(document, "div", "guide-card-text");
                body.setTextContent(item.body());
                head.appendChild(badge);
                head.appendChild(title);
                card.appendChild(head);
                card.appendChild(body);
                cards.appendChild(card);
            }
            AuiDom.childrenChanged(cards);
        }
    }

    public static List<Card> cardsFor(Section section, String personaName, String wheelKey, String voiceKey) {
        String name = (personaName == null || personaName.isBlank())
                ? Component.translatable("minesystem.guide.defaultName").getString()
                : personaName.trim();
        String wheel = safeKey(wheelKey, "K");
        String voice = safeKey(voiceKey, "V");
        return switch (section) {
            case BASICS -> List.of(
                    new Card("01",
                            Component.translatable("minesystem.guide.basics.call.title").getString(),
                            Component.translatable("minesystem.guide.basics.call.body", name, name).getString()),
                    new Card("02",
                            Component.translatable("minesystem.guide.basics.wheel.title", wheel).getString(),
                            Component.translatable("minesystem.guide.basics.wheel.body", wheel).getString()),
                    new Card("03",
                            Component.translatable("minesystem.guide.basics.hud.title").getString(),
                            Component.translatable("minesystem.guide.basics.hud.body").getString())
            );
            case PROGRESS -> List.of(
                    new Card("01",
                            Component.translatable("minesystem.guide.progress.route.title").getString(),
                            Component.translatable("minesystem.guide.progress.route.body").getString()),
                    new Card("02",
                            Component.translatable("minesystem.guide.progress.plan.title").getString(),
                            Component.translatable("minesystem.guide.progress.plan.body").getString()),
                    new Card("03",
                            Component.translatable("minesystem.guide.progress.reward.title").getString(),
                            Component.translatable("minesystem.guide.progress.reward.body").getString())
            );
            case BOND -> List.of(
                    new Card("01",
                            Component.translatable("minesystem.guide.bond.affinity.title").getString(),
                            Component.translatable("minesystem.guide.bond.affinity.body").getString()),
                    new Card("02",
                            Component.translatable("minesystem.guide.bond.shop.title").getString(),
                            Component.translatable("minesystem.guide.bond.shop.body").getString()),
                    new Card("03",
                            Component.translatable("minesystem.guide.bond.persona.title").getString(),
                            Component.translatable("minesystem.guide.bond.persona.body").getString())
            );
            case VOICE -> List.of(
                    new Card("01",
                            Component.translatable("minesystem.guide.voice.cn.title").getString(),
                            Component.translatable("minesystem.guide.voice.cn.body").getString()),
                    new Card("02",
                            Component.translatable("minesystem.guide.voice.global.title", voice).getString(),
                            Component.translatable("minesystem.guide.voice.global.body", voice).getString()),
                    new Card("03",
                            Component.translatable("minesystem.guide.voice.tips.title").getString(),
                            Component.translatable("minesystem.guide.voice.tips.body").getString())
            );
            case DSH -> List.of(
                    new Card("01",
                            Component.translatable("minesystem.guide.dsh.reuse.title").getString(),
                            Component.translatable("minesystem.guide.dsh.reuse.body").getString()),
                    new Card("02",
                            Component.translatable("minesystem.guide.dsh.mcp.title").getString(),
                            Component.translatable("minesystem.guide.dsh.mcp.body", wheel).getString()),
                    new Card("03",
                            Component.translatable("minesystem.guide.dsh.setup.title").getString(),
                            Component.translatable("minesystem.guide.dsh.setup.body",
                                    com.minesystem.dsh.DshBridgeDiscovery.installPrompt()).getString())
            );
        };
    }

    private static String safeKey(String key, String fallback) {
        return key == null || key.isBlank() ? fallback : key.trim();
    }
}
