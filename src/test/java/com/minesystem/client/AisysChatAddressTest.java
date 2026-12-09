package com.minesystem.client;

import com.minesystem.persona.Persona;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Address parsing for {@code @name} in the chat box.
 *
 * <p>Two things are worth pinning down here. The first is that ordinary chat must
 * be left alone: this hooks the key that sends every message a player types, so a
 * false positive means their message silently never reaches anyone. The second is
 * the name boundary — {@code @观测者} matching inside a longer word would intercept
 * lines that only look like an address.
 */
class AisysChatAddressTest {

    private static Persona persona() {
        Persona persona = new Persona();
        persona.codename = "观测者";
        persona.name = "观测者";
        persona.realName = "星見 澪";
        persona.realNameFacet = "真名";
        persona.aliases = new String[]{"小观"};

        Persona.Facet named = new Persona.Facet();
        named.title = "真名";
        named.requires.put("closeness", 80);
        persona.facets.add(named);
        return persona;
    }

    /** Mirrors trySend's matching, without the Minecraft-bound send. */
    private static String match(Persona persona, Map<String, Integer> affinity, String draft) {
        List<String> names = persona.knownNames(affinity);
        names.sort((a, b) -> Integer.compare(b.length(), a.length()));
        String trimmed = draft.strip();
        if (trimmed.isEmpty() || trimmed.charAt(0) != '@') return null;
        String lower = trimmed.toLowerCase();
        for (String name : names) {
            String prefix = "@" + name.toLowerCase();
            if (!lower.startsWith(prefix)) continue;
            String rest = trimmed.substring(prefix.length());
            if (!rest.isEmpty() && !(Character.isWhitespace(rest.charAt(0))
                    || rest.charAt(0) == '，' || rest.charAt(0) == ','
                    || rest.charAt(0) == '：' || rest.charAt(0) == ':')) continue;
            String message = rest.strip();
            while (!message.isEmpty() && (Character.isWhitespace(message.charAt(0))
                    || message.charAt(0) == '，' || message.charAt(0) == ','
                    || message.charAt(0) == '：' || message.charAt(0) == ':')) {
                message = message.substring(1).strip();
            }
            return message;
        }
        return null;
    }

    @Test
    void plainChatIsNeverIntercepted() {
        Persona persona = persona();
        Map<String, Integer> affinity = Map.of("closeness", 0);
        // The common case by far, and the one that must not regress.
        assertEquals(null, match(persona, affinity, "hello everyone"));
        assertEquals(null, match(persona, affinity, "where is the iron"));
        // A name mentioned mid-sentence is not an address.
        assertEquals(null, match(persona, affinity, "I told 观测者 about it"));
    }

    @Test
    void anAddressedLineIsMatchedAndTheNameStripped() {
        Persona persona = persona();
        Map<String, Integer> affinity = Map.of("closeness", 0);
        assertEquals("在吗", match(persona, affinity, "@观测者 在吗"));
        assertEquals("在吗", match(persona, affinity, "@观测者，在吗"));
        assertEquals("", match(persona, affinity, "@观测者"),
                "addressing with nothing after the name is still an address");
    }

    @Test
    void aNamePrefixOfALongerWordIsNotAnAddress() {
        Persona persona = persona();
        Map<String, Integer> affinity = Map.of("closeness", 0);
        // "@观测者甲" must not be read as an address to 观测者 with the rest "甲".
        assertEquals(null, match(persona, affinity, "@观测者甲乙丙"));
    }

    @Test
    void theRealNameOnlyWorksOnceItIsUnlocked() {
        Persona persona = persona();

        // Untold: the player cannot address her by it, so it is not merely ignored
        // as a name — the line is ordinary chat.
        assertEquals(null, match(persona, Map.of("closeness", 0), "@星見 澪 在吗"));

        // Told: now it works.
        assertEquals("在吗", match(persona, Map.of("closeness", 85), "@星見 澪 在吗"));
    }

    @Test
    void aliasesWork() {
        Persona persona = persona();
        assertEquals("过来", match(persona, Map.of("closeness", 0), "@小观 过来"));
    }

    @Test
    void addressingDetectionAndFragment() {
        assertTrue(AisysChatAddress.isAddressing("@观测"));
        assertTrue(AisysChatAddress.isAddressing("  @观"));
        assertFalse(AisysChatAddress.isAddressing("hello"));
        assertEquals("观测", AisysChatAddress.addressFragment("@观测 你好"));
        assertEquals("小观", AisysChatAddress.addressFragment("  @小观，来"));
    }

    @Test
    void theSuggestionPopupShowsOnlyWhileTheNameIsBeingTyped() {
        // The popup's visibility rule. Getting this wrong is either an invisible
        // feature (never shows) or a panel covering the chat while someone types an
        // ordinary message (shows when it should not).
        assertTrue(AisysChatAddress.isTypingName("@"));
        assertTrue(AisysChatAddress.isTypingName("@观"));
        assertTrue(AisysChatAddress.isTypingName("  @观测者"));

        // Once the name is settled the list should get out of the way.
        assertFalse(AisysChatAddress.isTypingName("@观测者 你好"));
        assertFalse(AisysChatAddress.isTypingName("@观测者，你好"));
        assertFalse(AisysChatAddress.isTypingName("@观测者:你好"));

        // Ordinary chat never shows it.
        assertFalse(AisysChatAddress.isTypingName("hello"));
        assertFalse(AisysChatAddress.isTypingName(""));
        assertFalse(AisysChatAddress.isTypingName(null));
        // An email-like line is not an address, but it does start with a name-like
        // run; the popup may show and simply find no matches, which is harmless.
        assertTrue(AisysChatAddress.isTypingName("@example.com"));
    }
    @Test
    void completionSuppliesTheBoundaryBeforeTheUserTypesTheQuestion() {
        String completed = AisysChatAddress.completedAddress("  @观", "观测者");
        assertEquals("@观测者 ", completed);
        assertFalse(AisysChatAddress.isTypingName(completed));
        assertEquals("在吗", match(persona(), Map.of(), completed + "在吗"));
        assertEquals("@观测者 ", AisysChatAddress.completedAddress("@", "观测者"));
    }

    @Test
    void completionPreservesExistingSeparatorsAndMessage() {
        assertEquals("@观测者  在吗", AisysChatAddress.completedAddress("@观  在吗", "观测者"));
        assertEquals("@观测者，在吗", AisysChatAddress.completedAddress("@观，在吗", "观测者"));
        assertEquals("@观测者:在吗", AisysChatAddress.completedAddress("@观:在吗", "观测者"));
    }

    @Test
    void trailingDraftAfterCompletionStripsAddressAndLeadingSeparators() {
        assertEquals("", AisysChatAddress.trailingDraftAfterCompletion("@"));
        assertEquals("", AisysChatAddress.trailingDraftAfterCompletion("@观"));
        assertEquals("", AisysChatAddress.trailingDraftAfterCompletion("  @观测者  "));
        assertEquals("在吗", AisysChatAddress.trailingDraftAfterCompletion("@观 在吗"));
        assertEquals("在吗", AisysChatAddress.trailingDraftAfterCompletion("@观，在吗"));
        assertEquals("帮我看看", AisysChatAddress.trailingDraftAfterCompletion("  @小观: 帮我看看 "));
        assertEquals("", AisysChatAddress.trailingDraftAfterCompletion("hello"));
        assertEquals("", AisysChatAddress.trailingDraftAfterCompletion(null));
    }

    @Test
    void acceptingSuggestionHandsOffToQuickChatUsingPersonaKnownNames() throws Exception {
        String source = java.nio.file.Files.readString(
                java.nio.file.Path.of("src/main/java/com/minesystem/client/AisysChatAddress.java"));
        assertTrue(source.contains("knownNames()"),
                "suggestions must come from the persona's live codename / unlocked real name list");
        assertTrue(source.contains("shouldOpenQuickChatOnComplete()")
                        && source.contains("Minecraft.getInstance().setScreen(new HudComposeScreen(false))"),
                "completing the companion name closes vanilla chat and opens HudComposeScreen");
        assertFalse(source.contains("\"@AI\""),
                "must not hardcode a literal @AI token instead of the persona's codename/real name");
    }
}
