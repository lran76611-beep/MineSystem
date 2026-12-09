package com.minesystem.client;

import com.minesystem.client.ui.AisysSettingsUi;
import com.minesystem.llm.ChatProtocol;
import com.minesystem.llm.LlmSource;
import com.minesystem.llm.SourcePresets;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FirstLinkCustomProtocolTest {

    private static final Path FIRST_LINK_SCREEN = Path.of("src/main/java/com/minesystem/client/AisysFirstLinkScreen.java");
    private static final Path FIRST_LINK_HTML = Path.of("src/main/resources/assets/apricityui/apricity/screens/firstlink.html");
    private static final Path SETTINGS_SCREEN = Path.of("src/main/java/com/minesystem/client/AisysSettingsScreen.java");
    private static final Path SETTINGS_HTML = Path.of("src/main/resources/assets/apricityui/apricity/screens/settings.html");
    private static final Path LANG = Path.of("src/main/resources/assets/minesystem/lang");

    @Test
    void claudeProviderIsOfferedInFirstLink() {
        AisysFirstLinkScreen.Provider claude = AisysFirstLinkScreen.Provider.of(SourcePresets.CLAUDE.key());
        assertNotNull(claude, "CLAUDE provider must be registered in FirstLink");
        assertEquals("claude", claude.id);
        assertEquals(SourcePresets.CLAUDE, claude.preset);
        assertFalse(claude.hasTutorial);
    }

    @Test
    void draftTracksAndCopiesCustomProtocol() {
        AisysFirstLinkScreen.Draft from = new AisysFirstLinkScreen.Draft();
        assertEquals(ChatProtocol.OPENAI_CHAT, from.customProtocol);
        from.provider = AisysFirstLinkScreen.Provider.CUSTOM;
        from.customProtocol = ChatProtocol.ANTHROPIC_MESSAGES;
        from.baseUrl = "https://relay.example.com/v1";

        AisysFirstLinkScreen.Draft to = new AisysFirstLinkScreen.Draft();
        AisysFirstLinkScreen.copy(from, to);
        assertEquals(ChatProtocol.ANTHROPIC_MESSAGES, to.customProtocol);

        LlmSource probed = AisysFirstLinkScreen.probe(
                AisysFirstLinkScreen.Provider.CUSTOM, ChatProtocol.ANTHROPIC_MESSAGES,
                "sk-test", "https://relay.example.com/v1", "claude-3-7-sonnet");
        assertEquals(ChatProtocol.ANTHROPIC_MESSAGES, probed.protocol);
    }

    @Test
    void previewEndpointResolvesAllProtocolsAndLiteralHashMode() {
        // Bare host adds /v1
        assertEquals("https://api.example.com/v1/chat/completions",
                AisysSettingsUi.previewEndpoint(ChatProtocol.OPENAI_CHAT, "https://api.example.com", "gpt-4o"));
        assertEquals("https://api.example.com/v1/models",
                AisysSettingsUi.previewModelsEndpoint(ChatProtocol.OPENAI_CHAT, "https://api.example.com"));

        // Strips duplicate suffix
        assertEquals("https://api.example.com/v1/chat/completions",
                AisysSettingsUi.previewEndpoint(ChatProtocol.OPENAI_CHAT, "https://api.example.com/v1/chat/completions/", "gpt-4o"));
        assertEquals("https://api.example.com/v1/responses",
                AisysSettingsUi.previewEndpoint(ChatProtocol.OPENAI_RESPONSES, "https://api.example.com/v1/responses", "gpt-4.1"));
        assertEquals("https://api.example.com/v1/messages",
                AisysSettingsUi.previewEndpoint(ChatProtocol.ANTHROPIC_MESSAGES, "https://api.example.com/v1/messages", "claude-3-7-sonnet"));

        // Gemini native
        assertEquals("https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:streamGenerateContent?alt=sse",
                AisysSettingsUi.previewEndpoint(ChatProtocol.GEMINI, "https://generativelanguage.googleapis.com", "gemini-2.5-flash"));
        assertEquals("https://generativelanguage.googleapis.com/v1beta/models",
                AisysSettingsUi.previewModelsEndpoint(ChatProtocol.GEMINI, "https://generativelanguage.googleapis.com"));

        // Trailing # uses literal chat URL and derives /models by stripping pasted tail
        assertEquals("https://proxy.example.com/custom/chat",
                AisysSettingsUi.previewEndpoint(ChatProtocol.OPENAI_CHAT, "https://proxy.example.com/custom/chat#", "any"));
        assertEquals("https://proxy.example.com/custom/chat/models",
                AisysSettingsUi.previewModelsEndpoint(ChatProtocol.OPENAI_CHAT, "https://proxy.example.com/custom/chat#"));
        assertEquals("https://proxy.example.com/v1/models",
                AisysSettingsUi.previewModelsEndpoint(ChatProtocol.OPENAI_CHAT, "https://proxy.example.com/v1/chat/completions#"));

        // Cross-protocol pasted tail stripping
        assertEquals("https://api.robinsonai.shop/v1/chat/completions",
                AisysSettingsUi.previewEndpoint(ChatProtocol.OPENAI_CHAT, "https://api.robinsonai.shop/v1/messages", "gpt-4o"));

        // /v1beta on non-Gemini normalizes to /v1
        assertEquals("https://relay.example.com/v1/chat/completions",
                AisysSettingsUi.previewEndpoint(ChatProtocol.OPENAI_CHAT, "https://relay.example.com/v1beta", "gpt-4o"));

        // DeepSeek bare host preserves root without /v1
        assertEquals("https://api.deepseek.com/chat/completions",
                AisysSettingsUi.previewEndpoint(ChatProtocol.OPENAI_CHAT, "https://api.deepseek.com", "deepseek-chat"));
    }

    @Test
    void htmlAndSettingsContractsIncludeProtocolSelectorAndPreviews() throws Exception {
        String flHtml = Files.readString(FIRST_LINK_HTML, StandardCharsets.UTF_8);
        assertTrue(flHtml.contains("id=\"customProtocolLabel\""));
        assertTrue(flHtml.contains("id=\"customProtocols\""));
        assertTrue(flHtml.contains("id=\"urlPreview\""));
        assertTrue(flHtml.indexOf("id=\"customProtocols\"") < flHtml.indexOf("id=\"baseUrl\""),
                "customProtocols must appear above baseUrl inside #custom");
        assertTrue(flHtml.indexOf("id=\"baseUrl\"") < flHtml.indexOf("id=\"urlPreview\""),
                "urlPreview must appear below baseUrl inside #custom");

        String stHtml = Files.readString(SETTINGS_HTML, StandardCharsets.UTF_8);
        assertTrue(stHtml.contains("id=\"baseUrlNote\""));
        assertTrue(stHtml.indexOf("id=\"baseUrl\"") < stHtml.indexOf("id=\"baseUrlNote\""));
        assertTrue(Arrays.asList(AisysSettingsUi.CHAT_ONLY_IDS).contains("baseUrlNote"),
                "baseUrlNote must be in CHAT_ONLY_IDS");

        String flScreen = Files.readString(FIRST_LINK_SCREEN, StandardCharsets.UTF_8);
        assertTrue(flScreen.contains("DRAFT.customProtocol"), "FirstLink must persist customProtocol on Draft");
        assertTrue(flScreen.contains("target.protocol ="), "FirstLink test() must save custom protocol onto target");
        assertTrue(flScreen.contains("DRAFT.baseUrl = active.baseUrl"),
                "adoptExistingSource must populate baseUrl for editable recovery");

        String stScreen = Files.readString(SETTINGS_SCREEN, StandardCharsets.UTF_8);
        int testIdx = stScreen.indexOf("private void testConnection(Document document)");
        int testApply = stScreen.indexOf("AisysSettingsUi.applyForm(document, editing)", testIdx);
        int testCommit = stScreen.indexOf("commit(document, AisysSettingsUi.Tab.CHAT)", testIdx);
        assertTrue(testIdx > 0 && testApply > testIdx && testApply < testCommit,
                "testConnection must call applyForm before commit");

        int fetchIdx = stScreen.indexOf("private void fetchModels(Document document, LlmSources sources)");
        int fetchApply = stScreen.indexOf("AisysSettingsUi.applyForm(document, editing)", fetchIdx);
        int fetchCommit = stScreen.indexOf("commit(document, AisysSettingsUi.Tab.CHAT)", fetchIdx);
        assertTrue(fetchIdx > 0 && fetchApply > fetchIdx && fetchApply < fetchCommit,
                "fetchModels must call applyForm before commit");
    }

    @Test
    void bothLanguagesContainAllNewFirstLinkAndSettingsKeys() throws Exception {
        List<String> required = List.of(
                "minesystem.firstlink.provider.claude",
                "minesystem.firstlink.guide.claude.title",
                "minesystem.firstlink.guide.claude.1",
                "minesystem.firstlink.guide.claude.2",
                "minesystem.firstlink.guide.claude.3",
                "minesystem.firstlink.model.protocol",
                "minesystem.firstlink.model.urlPreview",
                "minesystem.firstlink.model.urlLiteralTip",
                "minesystem.firstlink.protocol.openai_chat",
                "minesystem.firstlink.protocol.openai_responses",
                "minesystem.firstlink.protocol.anthropic_messages",
                "minesystem.firstlink.protocol.gemini",
                "minesystem.sources.baseUrlPreview",
                "minesystem.sources.baseUrlTip"
        );
        for (String file : new String[]{"zh_cn.json", "en_us.json"}) {
            JsonObject lang = JsonParser.parseString(Files.readString(LANG.resolve(file), StandardCharsets.UTF_8)).getAsJsonObject();
            List<String> missing = new ArrayList<>();
            for (String key : required) {
                if (!lang.has(key) || lang.get(key).getAsString().isBlank()) missing.add(key);
            }
            assertTrue(missing.isEmpty(), file + " lacks " + missing);
        }
    }
}
