package com.minesystem.client;

import com.minesystem.AisysMod;
import com.minesystem.agent.AgentLoop;
import com.minesystem.persona.Persona;
import com.minesystem.persona.PersonaRegistry;
import com.minesystem.state.CompanionState;
import com.mojang.logging.LogUtils;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import net.minecraftforge.client.event.ScreenEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Lets the player address the companion from the ordinary chat box.
 *
 * <p>Chat is where a player already types, so needing to open a mod screen to say
 * anything to the companion is a needless step. Typing {@code @} followed by one of
 * the companion's names sends the rest of the line to her instead of to chat.
 *
 * <p>Interception happens at the chat screen's key handling rather than by
 * rewriting the message. Forge's {@code ClientChatEvent} would be the obvious hook,
 * but in 1.20.1 the client send path is {@code ChatScreen} calling straight into the
 * connection, so that event never fires for a player typing normally. Catching the
 * submit key is therefore the reliable point, and it is the same layer Forge itself
 * patches.
 *
 * <p>Only a leading {@code @name} is consumed. Everything else — including a line
 * that merely mentions someone — is left to vanilla, so ordinary chat is untouched.
 */
@OnlyIn(Dist.CLIENT)
@Mod.EventBusSubscriber(modid = AisysMod.MODID, value = Dist.CLIENT)
public final class AisysChatAddress {

    private static final Logger LOGGER = LogUtils.getLogger();

    private AisysChatAddress() {
    }

    /**
     * Enter sends chat.
     *
     * <p>Cancelling the event stops {@code ChatScreen} from submitting, which is
     * what keeps the addressed line out of public chat.
     */
    @SubscribeEvent
    public static void onKeyPressed(ScreenEvent.KeyPressed.Pre event) {
        if (!(event.getScreen() instanceof ChatScreen chat)) return;
        if (event.getKeyCode() != GLFW.GLFW_KEY_ENTER
                && event.getKeyCode() != GLFW.GLFW_KEY_KP_ENTER) return;

        // Shift+Enter is a newline in some chat mods; leave those alone.
        if ((event.getModifiers() & GLFW.GLFW_MOD_SHIFT) != 0) return;

        EditBox input = inputBox(chat);
        if (input == null) return;
        String draft = input.getValue();
        if (!trySend(draft)) return;

        // Clear the box before cancelling, or the addressed line stays on screen
        // after it has already been sent.
        input.setValue("");
        event.setCanceled(true);

        // Cancelling also suppresses what vanilla does next, which is to close the
        // chat screen. Sending a chat line closes it, so an addressed line has to
        // close it too or the box would sit there looking like nothing was sent.
        Minecraft.getInstance().setScreen(null);
    }

    /**
     * The chat screen's input field, which is protected.
     *
     * <p>Reached reflectively because there is no accessor. Guarded and cached: the
     * field name is stable under official mappings, but a mismatch must only mean
     * addressing does not work, never that the chat screen throws on every keypress.
     */
    private static java.lang.reflect.Field cachedInputField;

    private static EditBox inputBox(ChatScreen chat) {
        try {
            if (cachedInputField == null) {
                // Production runs under SRG names, dev under official ones: try
                // both, cache whichever this environment answers to. A miss here
                // must only mean addressing does not work, never that the chat
                // screen throws on every keypress.
                for (String name : new String[] {"input", "f_95573_"}) {
                    try {
                        java.lang.reflect.Field field = ChatScreen.class.getDeclaredField(name);
                        field.setAccessible(true);
                        cachedInputField = field;
                        break;
                    } catch (NoSuchFieldException ignored) {
                        // Next naming.
                    }
                }
            }
            if (cachedInputField != null) {
                return (EditBox) cachedInputField.get(chat);
            }
            for (var child : chat.children()) {
                if (child instanceof EditBox box) return box;
            }
            return null;
        } catch (Throwable t) {
            LOGGER.warn("[minesystem] cannot read the chat input field: {}", t.toString());
            return null;
        }
    }

    @SubscribeEvent
    public static void onScreenClosing(ScreenEvent.Closing event) {
        if (event.getScreen() instanceof ChatScreen) {
            suggestions = List.of();
            suggestionFragment = "";
            suggestionIndex = 0;
        }
    }

    /**
     * The suggestion list shown while a name is being typed.
     *
     * <p>A popup appears as soon as the line starts with {@code @}, rather than
     * waiting for a completion keypress. The names are the whole point of the
     * feature and a player cannot guess them: the codename is invented, and the true
     * name is a reveal. Showing them on {@code @} is what makes addressing
     * discoverable instead of an easter egg.
     *
     * <p>State lives here rather than on the screen because a chat screen is
     * short-lived and there is only ever one open; the list is rebuilt from the draft
     * each frame, so it cannot go stale against the input box.
     */
    private static List<String> suggestions = List.of();
    private static int suggestionIndex;
    /** The fragment the current highlight was chosen under, to detect edits. */
    private static String suggestionFragment = "";

    /** Rebuilds the candidate list for the current draft. Cheap; called per frame. */
    private static void refreshSuggestions(String draft) {
        if (!isTypingName(draft)) {
            suggestions = List.of();
            suggestionFragment = "";
            return;
        }
        String fragment = addressFragment(draft);
        if (!fragment.equals(suggestionFragment)) {
            // The typed text changed, so any previous highlight is meaningless.
            suggestionIndex = 0;
            suggestionFragment = fragment;
        }

        List<String> matches = new ArrayList<>();
        for (String name : knownNames()) {
            if (name.toLowerCase(Locale.ROOT).startsWith(fragment.toLowerCase(Locale.ROOT))) {
                matches.add(name);
            }
        }
        suggestions = matches;
        if (suggestionIndex >= suggestions.size()) suggestionIndex = 0;
    }

    /**
     * True while the player is still typing the name: the line starts with {@code @}
     * and no separator has been reached. Once a space or comma is typed the name is
     * settled, and the list should get out of the way.
     */
    public static boolean isTypingName(String draft) {
        if (draft == null) return false;
        String trimmed = draft.stripLeading();
        if (trimmed.isEmpty() || trimmed.charAt(0) != '@') return false;
        String rest = trimmed.substring(1);
        for (int i = 0; i < rest.length(); i++) {
            if (isBoundary(rest.charAt(i))) return false;
        }
        return true;
    }

    /** Up/down move the highlight; Tab accepts it. Enter still sends, as in vanilla. */
    @SubscribeEvent
    public static void onSuggestionKeys(ScreenEvent.KeyPressed.Pre event) {
        if (!(event.getScreen() instanceof ChatScreen chat)) return;
        if (suggestions.isEmpty()) return;

        EditBox input = inputBox(chat);
        if (input == null) return;
        refreshSuggestions(input.getValue());
        if (suggestions.isEmpty()) return;

        int key = event.getKeyCode();
        if (key == GLFW.GLFW_KEY_DOWN) {
            suggestionIndex = (suggestionIndex + 1) % suggestions.size();
            event.setCanceled(true);
        } else if (key == GLFW.GLFW_KEY_UP) {
            suggestionIndex = (suggestionIndex - 1 + suggestions.size()) % suggestions.size();
            event.setCanceled(true);
        } else if (key == GLFW.GLFW_KEY_TAB) {
            acceptSuggestion(input);
            // Stop vanilla's own completion from also firing on this keypress.
            event.setCanceled(true);
        } else if (key == GLFW.GLFW_KEY_ESCAPE) {
            // Dismiss without touching the text, so Escape still closes the chat on
            // a second press.
            suggestions = List.of();
        }
    }

    /**
     * Accepts the highlighted companion name (codename, alias, or unlocked real name).
     *
     * <p>When the quick-chat composer is enabled, completing the companion's name closes vanilla
     * chat and hands off immediately to {@link HudComposeScreen} (carrying over any trailing text
     * after the {@code @} token). When the quick-chat composer is turned off in settings, falls back
     * to completing {@code @name } inline inside vanilla chat.
     */
    private static void acceptSuggestion(EditBox input) {
        if (suggestions.isEmpty()) return;
        int index = Math.max(0, Math.min(suggestionIndex, suggestions.size() - 1));
        String chosen = suggestions.get(index);
        String rawDraft = input.getValue();
        suggestions = List.of();
        suggestionFragment = "";
        suggestionIndex = 0;
        if (shouldOpenQuickChatOnComplete()) {
            String trailing = trailingDraftAfterCompletion(rawDraft);
            input.setValue("");
            if (!trailing.isEmpty()) {
                var store = AisysMod.getChatStore();
                if (store != null) ChatDrafts.remember(store, trailing);
            }
            Minecraft.getInstance().setScreen(new HudComposeScreen(false));
            return;
        }
        input.setValue(completedAddress(rawDraft, chosen));
        input.setCursorPosition(input.getValue().length());
    }

    /** Extracts any message text already present after the {@code @fragment} and its separator. */
    static String trailingDraftAfterCompletion(String draft) {
        if (draft == null) return "";
        String stripped = draft.stripLeading();
        if (stripped.isEmpty() || stripped.charAt(0) != '@') return "";
        String fragment = addressFragment(draft);
        String afterName = stripped.substring(Math.min(stripped.length(), 1 + fragment.length()));
        String rest = afterName.strip();
        while (!rest.isEmpty() && isBoundary(rest.charAt(0))) {
            rest = rest.substring(1).strip();
        }
        return rest;
    }

    private static boolean shouldOpenQuickChatOnComplete() {
        var context = AisysMod.companion();
        if (context == null || !context.isActivated()) return false;
        try {
            return Boolean.TRUE.equals(com.minesystem.config.AisysConfig.HUD_COMPOSER.get());
        } catch (RuntimeException notLoaded) {
            return true;
        }
    }

    /** Completion supplies the boundary required by the private-message parser. */
    static String completedAddress(String draft, String chosen) {
        String fragment = addressFragment(draft);
        String afterName = draft.stripLeading().substring(1 + fragment.length());
        String separator = afterName.isEmpty() || !isBoundary(afterName.charAt(0)) ? " " : "";
        return "@" + chosen + separator + afterName;
    }

    /** The panel geometry, shared by the draw and the click handler. */
    private static int[] suggestionPanel(EditBox input, net.minecraft.client.gui.Font font) {
        int lineHeight = 11;
        int padding = 3;
        int width = 40;
        for (String name : suggestions) width = Math.max(width, font.width("@" + name));
        width += padding * 2 + 6;   // room for the highlight bar
        int height = suggestions.size() * lineHeight + padding * 2;
        int x = Math.max(2, input.getX());
        int y = Math.max(2, input.getY() - height - 2);
        return new int[]{x, y, width, height, lineHeight, padding};
    }

    /**
     * Draws the candidate list above the input box.
     *
     * <p>Drawn from the render event rather than by replacing the chat screen: the
     * vanilla screen stays in charge of everything else and this only adds a panel.
     * The position comes from the input box, so it follows the field at any screen
     * size or GUI scale.
     */
    @SubscribeEvent
    public static void onRender(ScreenEvent.Render.Post event) {
        if (!(event.getScreen() instanceof ChatScreen chat)) return;
        EditBox input = inputBox(chat);
        if (input == null) return;

        refreshSuggestions(input.getValue());
        if (suggestions.isEmpty()) return;

        net.minecraft.client.gui.Font font = Minecraft.getInstance().font;
        if (font == null) return;
        net.minecraft.client.gui.GuiGraphics graphics = event.getGuiGraphics();

        int[] panel = suggestionPanel(input, font);
        int x = panel[0], y = panel[1], width = panel[2], height = panel[3];
        int lineHeight = panel[4], padding = panel[5];

        graphics.fill(x, y, x + width, y + height, 0xB0101010);
        graphics.fill(x, y, x + 1, y + height, 0xFFA99BC4);

        for (int i = 0; i < suggestions.size(); i++) {
            int rowY = y + padding + i * lineHeight;
            boolean selected = i == suggestionIndex;
            if (selected) {
                graphics.fill(x + 1, rowY - 1, x + width - 1, rowY + lineHeight - 1, 0x60A99BC4);
            }
            int colour = selected ? 0xFFFFFFFF : 0xFFCFC8D8;
            graphics.drawString(font, "@" + suggestions.get(i), x + padding + 2, rowY, colour, false);
        }
    }

    /** Clicking a candidate accepts it; the popup invites the mouse. */
    @SubscribeEvent
    public static void onSuggestionClick(ScreenEvent.MouseButtonPressed.Pre event) {
        if (!(event.getScreen() instanceof ChatScreen chat)) return;
        if (suggestions.isEmpty()) return;
        EditBox input = inputBox(chat);
        if (input == null) return;

        net.minecraft.client.gui.Font font = Minecraft.getInstance().font;
        if (font == null) return;

        int[] panel = suggestionPanel(input, font);
        int x = panel[0], y = panel[1], width = panel[2], height = panel[3];
        int lineHeight = panel[4], padding = panel[5];

        double mouseX = event.getMouseX();
        double mouseY = event.getMouseY();
        if (mouseX < x || mouseX > x + width || mouseY < y || mouseY > y + height) return;

        int row = (int) ((mouseY - y - padding) / lineHeight);
        if (row < 0 || row >= suggestions.size()) return;
        suggestionIndex = row;
        acceptSuggestion(input);
        event.setCanceled(true);
    }

    /**
     * The longest prefix shared by every candidate, for a completion with no
     * highlighted entry to take.
     */
    private static String commonPrefix(List<String> values) {
        String prefix = values.get(0);
        for (String value : values) {
            int limit = Math.min(prefix.length(), value.length());
            int i = 0;
            while (i < limit && prefix.charAt(i) == value.charAt(i)) i++;
            prefix = prefix.substring(0, i);
            if (prefix.isEmpty()) break;
        }
        return prefix;
    }

    /**
     * Sends the message to the companion when it is addressed to her.
     *
     * @return true when the message was addressed to her and has been handed over,
     * so the caller should stop vanilla from also sending it
     */
    public static boolean trySend(String draft) {
        if (draft == null) return false;
        String trimmed = draft.strip();
        if (trimmed.isEmpty() || trimmed.charAt(0) != '@') return false;

        Persona persona = currentPersona();
        if (persona == null) return false;

        List<String> names = knownNames(persona);
        // Longest first, so "@观测者二号" is not read as "@观测者" with a suffix.
        names.sort((a, b) -> Integer.compare(b.length(), a.length()));

        String lower = trimmed.toLowerCase(Locale.ROOT);
        for (String name : names) {
            if (name.isEmpty()) continue;
            String prefix = "@" + name.toLowerCase(Locale.ROOT);
            if (!lower.startsWith(prefix)) continue;

            // Require a boundary so a name cannot be a prefix of an ordinary word.
            String rest = trimmed.substring(prefix.length());
            if (!rest.isEmpty() && !isBoundary(rest.charAt(0))) continue;

            // Drop the separator too: "@观测者，在吗" should send "在吗", not "，在吗".
            String message = rest.strip();
            while (!message.isEmpty() && isBoundary(message.charAt(0))) {
                message = message.substring(1).strip();
            }
            if (message.isEmpty()) {
                // Addressing her and saying nothing is a valid "are you there".
                message = "（叫了你一声）";
            }
            send(message);
            return true;
        }
        return false;
    }

    /** True for the separators that may follow a name: space, comma, colon. */
    private static boolean isBoundary(char c) {
        return Character.isWhitespace(c) || c == '，' || c == ',' || c == '：' || c == ':';
    }

    private static void send(String message) {
        // No activation, no companion: addressing one would talk to nobody.
        var context = AisysMod.companion();
        if (context == null || !context.isActivated()) return;
        AgentLoop loop = AisysMod.getAgentLoop();
        if (loop == null) {
            LOGGER.warn("[minesystem] addressed in chat but the agent loop is not ready");
            return;
        }
        LOGGER.info("[minesystem] chat address: {}", message);
        // The chat screen already owns the "thinking" HUD state via ChatStore, so
        // nothing else has to be signalled here.
        // The reply is spoken like any other: the gate holds the text for the
        // voice and releases each sentence as its audio starts (the HUD subtitles
        // it; the vanilla chat box is closed by the time the words arrive).
        com.minesystem.voice.VoiceController voice = AisysMod.getVoice();
        AgentLoop.AgentCallback display = new AgentLoop.AgentCallback() {
            @Override
            public void onChunk(String delta) {
            }

            @Override
            public void onComplete(String fullText) {
            }

            @Override
            public void onError(String error) {
                LOGGER.warn("[minesystem] addressed reply failed: {}", error);
            }
        };
        loop.sendUserMessage(message, voice == null ? display : voice.gateReply(display));
    }

    private static Persona currentPersona() {
        try {
            CompanionState state = AisysMod.companion() == null ? null : AisysMod.companion().state();
            if (state == null) return null;
            return PersonaRegistry.get(state.personaId());
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * Names that can be used right now. Reads the live relationship so the true name
     * appears only once it has been given — the same gate the persona prompt uses,
     * so what the player can type and what the character acknowledges cannot drift
     * apart.
     */
    public static List<String> knownNames(Persona persona) {
        if (persona == null) return List.of();
        java.util.Map<String, Integer> affinity = new java.util.LinkedHashMap<>();
        try {
            CompanionState state = AisysMod.companion() == null ? null : AisysMod.companion().state();
            if (state != null) return state.knownNames(persona);
        } catch (Throwable ignored) {
            // Fall through with an empty relationship: only public names are usable.
        }
        return persona.knownNames(affinity);
    }

    /** Convenience for the completion popup: names for the currently bound persona. */
    public static List<String> knownNames() {
        return knownNames(currentPersona());
    }

    /** True when the player is typing an address, used to drive suggestions. */
    public static boolean isAddressing(String draft) {
        return draft != null && draft.stripLeading().startsWith("@");
    }

    /** The text after {@code @} that has been typed so far, for filtering. */
    public static String addressFragment(String draft) {
        if (draft == null) return "";
        String trimmed = draft.stripLeading();
        if (trimmed.isEmpty() || trimmed.charAt(0) != '@') return "";
        String rest = trimmed.substring(1);
        int cut = rest.length();
        for (int i = 0; i < rest.length(); i++) {
            if (isBoundary(rest.charAt(i))) {
                cut = i;
                break;
            }
        }
        return rest.substring(0, cut);
    }

    /** Minecraft instance helper kept out of the hot path above. */
    static Minecraft minecraft() {
        return Minecraft.getInstance();
    }
}
