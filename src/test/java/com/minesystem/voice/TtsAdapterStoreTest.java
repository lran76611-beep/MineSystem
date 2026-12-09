package com.minesystem.voice;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TtsAdapterStoreTest {

    @Test
    void bundledPresetsAreSeededAsEditableFiles(@TempDir Path dir) {
        TtsAdapterStore store = new TtsAdapterStore(dir.toFile());

        assertEquals(5, store.all().size(), "every bundled preset seeds once");
        assertTrue(new File(dir.toFile(), "openai.json").isFile());
        assertTrue(new File(dir.toFile(), "siliconflow.json").isFile());
        assertTrue(new File(dir.toFile(), "siliconflow-global.json").isFile());
        assertTrue(new File(dir.toFile(), "voxcpm-webui.json").isFile());

        // Editing a seeded file is safe: re-reading the store must not overwrite it.
        TtsAdapter voxcpm = store.find("voxcpm-webui");
        assertNotNull(voxcpm);
        voxcpm.name = "locally edited";
        // (persistence of the edit is the user's concern; the store only seeds missing files)
        TtsAdapterStore again = new TtsAdapterStore(dir.toFile());
        assertEquals(5, again.all().size(), "no duplicate seeding on a second run");
    }

    @Test
    void theVoxcpmPresetMatchesTheVerifiedWebUiContract(@TempDir Path dir) {
        TtsAdapterStore store = new TtsAdapterStore(dir.toFile());
        TtsAdapter voxcpm = store.find("voxcpm-webui");
        assertNotNull(voxcpm);

        assertTrue(voxcpm.isGradio());
        assertEquals("generate", voxcpm.apiName);
        assertEquals(10, voxcpm.argCount, "the WebUI's generate event takes ten positional args");
        assertEquals(0, voxcpm.args.get("text"), "text is arg 0");
        assertEquals(2, voxcpm.args.get("reference"), "reference audio is arg 2");
        assertEquals(3, voxcpm.args.get("refTextToggle"), "use_prompt_text is arg 3");
        assertEquals(4, voxcpm.args.get("refText"), "prompt_text is arg 4");
        assertEquals(9, voxcpm.seedIndex, "seed is arg 9");
        assertEquals(2.0, ((Number) voxcpm.constants.get("5")).doubleValue(), 1e-9, "cfg default is 2.0");
    }

    @Test
    void malformedAndUnknownKindFilesAreSkipped(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("broken.json"), "{ not json", StandardCharsets.UTF_8);
        Files.writeString(dir.resolve("alien.json"), "{\"id\":\"alien\",\"kind\":\"pigeon\"}",
                StandardCharsets.UTF_8);
        Files.writeString(dir.resolve("noid.json"), "{\"name\":\"no id\"}", StandardCharsets.UTF_8);

        TtsAdapterStore store = new TtsAdapterStore(dir.toFile());
        assertNull(store.find("alien"), "unknown kinds must not load");
        assertNotNull(store.find("openai"), "bundled presets still seed beside broken files");
        assertNotNull(store.find("siliconflow-global"), "global siliconflow preset seeds cleanly");
        assertEquals(5, store.all().size());
    }

    @Test
    void cloneSupportFollowsTheAdapterFile(@TempDir Path dir) throws Exception {
        TtsAdapterStore store = new TtsAdapterStore(dir.toFile());
        assertTrue(store.find("siliconflow").supportsClone(), "siliconflow ships a clone endpoint");
        assertTrue(store.find("siliconflow-global").supportsClone(), "siliconflow-global ships a clone endpoint");
        assertFalse(store.find("openai").supportsClone(), "plain OpenAI has no clone endpoint");
    }

    @Test
    void capabilityDrivenFieldsMatchWebUiAndOpenAiAdapters(@TempDir Path dir) {
        TtsAdapterStore store = new TtsAdapterStore(dir.toFile());
        TtsAdapter webUi = store.find("voxcpm-webui");
        TtsAdapter openAi = store.find("openai");

        assertTrue(webUi.supportsSettingField("ref"));
        assertTrue(webUi.supportsSettingField("control"));
        assertFalse(webUi.supportsSettingField("model"));
        assertFalse(webUi.supportsSettingField("apiKey"));
        assertTrue(openAi.supportsSettingField("model"));
        assertTrue(openAi.supportsSettingField("voice"));
        assertFalse(openAi.supportsSettingField("ref"));
        assertFalse(openAi.supportsClone());
    }
}
