package com.minesystem.client;

import com.minesystem.AisysMod;
import com.minesystem.client.ui.AisysGuideUi;
import com.minesystem.client.ui.AisysPageTheme;
import com.minesystem.client.ui.AuiPageTransition;
import com.minesystem.persona.Persona;
import com.minesystem.persona.PersonaRegistry;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import net.minecraft.client.Minecraft;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;

/** Lightweight 4-tab in-game usage guide, reachable directly from the K radial wheel. */
@OnlyIn(Dist.CLIENT)
public class AisysGuideScreen extends AisysGuiScreen {

    public static final String PAGE = "screens/guide.html";

    private AisysGuideUi.Section activeSection = AisysGuideUi.Section.BASICS;

    public AisysGuideScreen() {
        super(PAGE);
        setPauseGame(false);
        setShowDefaultBackground(false);
    }

    public static void open() {
        Minecraft.getInstance().execute(() -> AuiPageTransition.navigate(AisysGuideScreen::new, ""));
    }

    @Override
    protected void init() {
        super.init();
        Document document = getLinkedDocument();
        if (document == null || document.isDisposed()) return;
        if (!markDocumentInitialized(document)) return;

        String wheelKey = keyName(AisysKeyBindings.OPEN_WHEEL, "K");
        String voiceKey = keyName(AisysKeyBindings.PUSH_TO_TALK, "V");
        String personaName = activePublicName();

        AisysGuideUi.localizeChrome(document, wheelKey);
        AisysGuideUi.renderSection(document, activeSection, personaName, wheelKey, voiceKey);

        for (AisysGuideUi.Section section : AisysGuideUi.Section.values()) {
            Element tab = document.getElementById(section.buttonId);
            if (tab != null) {
                tab.addEventListener("click", event -> {
                    activeSection = section;
                    AisysGuideUi.renderSection(document, activeSection, activePublicName(),
                            keyName(AisysKeyBindings.OPEN_WHEEL, "K"), keyName(AisysKeyBindings.PUSH_TO_TALK, "V"));
                });
            }
        }

        Element themeToggle = document.getElementById("themeToggle");
        if (themeToggle != null) {
            themeToggle.addEventListener("click", event -> AisysGuideUi.renderSection(
                    document, activeSection, activePublicName(),
                    keyName(AisysKeyBindings.OPEN_WHEEL, "K"), keyName(AisysKeyBindings.PUSH_TO_TALK, "V")));
        }

        Element close = document.getElementById("close");
        if (close != null) close.addEventListener("click", event -> onClose());

        Element copyDsh = document.getElementById("guideCopyDsh");
        if (copyDsh != null) {
            copyDsh.addEventListener("click", event -> {
                try {
                    com.minesystem.dsh.DshPluginBundle.extractTo(
                            net.minecraftforge.fml.loading.FMLPaths.CONFIGDIR.get());
                    Minecraft.getInstance().keyboardHandler.setClipboard(
                            com.minesystem.dsh.DshBridgeDiscovery.installPrompt());
                    com.minesystem.client.ui.AuiDom.setText(document.getElementById("guideFootNote"),
                            net.minecraft.network.chat.Component.translatable("minesystem.guide.dsh.copied").getString());
                } catch (Throwable ignored) {
                }
            });
        }

        Element openChat = document.getElementById("guideOpenChat");
        if (openChat != null) openChat.addEventListener("click",
                event -> AuiPageTransition.navigate(AisysChatScreen::new, ""));

        Element openSettings = document.getElementById("guideOpenSettings");
        if (openSettings != null) openSettings.addEventListener("click",
                event -> AuiPageTransition.navigate(AisysSettingsScreen::new, ""));
    }

    private static String activePublicName() {
        var context = AisysMod.companion();
        var state = context == null ? null : context.state();
        Persona persona = PersonaRegistry.get(state == null ? null : state.personaId());
        return AisysRadial.publicPersonaName(persona);
    }

    private static String keyName(net.minecraft.client.KeyMapping mapping, String fallback) {
        if (mapping == null || mapping.isUnbound()) return fallback;
        String text = mapping.getTranslatedKeyMessage().getString();
        return text == null || text.isBlank() ? fallback : text;
    }
}
