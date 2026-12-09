package com.minesystem.llm;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * A source's kept model list, and the separation of a source from its type.
 *
 * <p>Written from a reported problem: the management page conflated the type of an API source with
 * the source itself, and the models could only be chosen from a dropdown fed by the last fetch. Two
 * things follow from that, and both are checked here.
 *
 * <p>The first is that the type is an attribute. A source used to be created from a template and take
 * the template's name, so two DeepSeek sources were both called "DeepSeek", and the template selector
 * sat permanently above the list - which made the column read as a list of vendors rather than of the
 * player's endpoints.
 *
 * <p>The second is that the model list is the player's, not the endpoint's. A fetched catalog is a
 * snapshot that gets replaced wholesale; the list has to survive that, and has to be editable by hand
 * so a model the endpoint does not advertise can still be used.
 */
class SourceModelListTest {

    private static ModelInfo model(String id, Integer context) {
        ModelInfo info = new ModelInfo(id);
        info.contextLength = context;
        return info;
    }

    // ---- the list is the player's -----------------------------------------

    @Test
    void aHandAddedModelIsKept() {
        // The case a dropdown could not express at all: a model the endpoint never listed - an alias,
        // or one behind a different path - must still be selectable.
        LlmSource source = new LlmSource("s1", "我的中转", "custom", ChatProtocol.OPENAI_CHAT, "http://x/v1");
        source.addModel("my-provider/private-alias");

        assertEquals(1, source.models().size());
        assertNotNull(source.findModel("my-provider/private-alias"));
        // Not fetched, so it is not in the cache either - that is what "manual" means.
        assertNull(source.cachedModel("my-provider/private-alias"));
    }

    @Test
    void fetchingMergesAndDoesNotDiscardThePlayersEntries() {
        // A fetch is a refresh, not a reset. Replacing the list is what made a curated list impossible
        // to keep: every press of the button threw away whatever had been added by hand.
        LlmSource source = new LlmSource("s1", "中转", "custom", ChatProtocol.OPENAI_CHAT, "http://x/v1");
        source.addModel("hand-picked");
        source.addModel("deepseek-chat");

        int added = source.mergeFetched(List.of(model("deepseek-chat", 64000), model("brand-new", null)));

        assertEquals(1, added, "only the id the list did not have is new");
        assertEquals(3, source.models().size());
        assertNotNull(source.findModel("hand-picked"), "the hand-added entry must survive");
        // An id already kept takes the endpoint's facts without being duplicated.
        assertEquals(64000, source.findModel("deepseek-chat").contextLength);
    }

    @Test
    void aKeptNameIsNotOverwrittenByAFetch() {
        // The name is the player's presentation of the row; the endpoint's facts fill in around it.
        LlmSource source = new LlmSource("s1", "中转", "custom", ChatProtocol.OPENAI_CHAT, "http://x/v1");
        ModelInfo renamed = model("deepseek-chat", null);
        renamed.name = "主力模型";
        source.models().add(renamed);

        ModelInfo fetched = model("deepseek-chat", 128000);
        fetched.name = "deepseek-chat";
        source.mergeFetched(List.of(fetched));

        assertEquals(1, source.models().size());
        assertEquals("主力模型", source.findModel("deepseek-chat").name,
                "a rename must survive a fetch");
        assertEquals(128000, source.findModel("deepseek-chat").contextLength,
                "but the metadata is refreshed");
    }

    @Test
    void aRemovedModelDoesNotComeBackOnTheNextFetch() {
        // Without this the delete button is a lie: fetching merges the catalog, so anything removed
        // returned immediately and the removal looked broken.
        LlmSource source = new LlmSource("s1", "中转", "custom", ChatProtocol.OPENAI_CHAT, "http://x/v1");
        source.mergeFetched(List.of(model("keep", null), model("annoying", null)));
        assertTrue(source.removeModel("annoying"));

        source.mergeFetched(List.of(model("keep", null), model("annoying", null)));

        assertNull(source.findModel("annoying"), "the removal must hold across fetches");
        assertNotNull(source.findModel("keep"));
    }

    @Test
    void addingAnIdByHandBringsItBackAfterARemoval() {
        // The record of a removal must not be permanent: the player asking for the id again is a
        // change of mind, and requiring a file edit would be absurd.
        LlmSource source = new LlmSource("s1", "中转", "custom", ChatProtocol.OPENAI_CHAT, "http://x/v1");
        source.mergeFetched(List.of(model("again", null)));
        source.removeModel("again");
        source.mergeFetched(List.of(model("again", null)));
        assertNull(source.findModel("again"), "still removed");

        source.addModel("again");
        assertNotNull(source.findModel("again"), "adding it by hand must work");
        // And it is no longer suppressed, so a later fetch may refresh its metadata.
        assertFalse(source.dismissedModels().contains("again"));
    }

    @Test
    void removingTheSelectedModelMovesTheSelection() {
        // A selection that outlived its entry would leave the agent asking for a model the player had
        // deleted, and the list showing nothing selected.
        LlmSource source = new LlmSource("s1", "中转", "custom", ChatProtocol.OPENAI_CHAT, "http://x/v1");
        source.mergeFetched(List.of(model("first", null), model("second", null)));
        source.currentModel = "first";

        source.removeModel("first");

        assertEquals("second", source.currentModel);
        assertEquals(1, source.models().size());
    }

    @Test
    void removingTheLastModelLeavesNoSelection() {
        LlmSource source = new LlmSource("s1", "中转", "custom", ChatProtocol.OPENAI_CHAT, "http://x/v1");
        source.addModel("only");
        source.currentModel = "only";

        source.removeModel("only");

        assertEquals("", source.currentModel);
        assertEquals(0, source.models().size());
    }

    // ---- migration from a pre-list file -----------------------------------

    @Test
    void anOlderFileBecomesAListWithItsSelectedModel() {
        // A sources.json written before the list existed has only a selection and a history. Without
        // the migration the management page would open on an empty list for a source that plainly has
        // a model, and the agent would be left without one.
        JsonObject saved = new JsonObject();
        saved.addProperty("id", "s1");
        saved.addProperty("name", "DeepSeek");
        saved.addProperty("preset", "deepseek");
        saved.addProperty("baseUrl", "https://api.deepseek.com");
        saved.addProperty("currentModel", "deepseek-chat");
        var history = new com.google.gson.JsonArray();
        history.add("deepseek-reasoner");
        saved.add("savedModels", history);
        var cached = new com.google.gson.JsonArray();
        var entry = new JsonObject();
        entry.addProperty("id", "deepseek-chat");
        entry.addProperty("contextLength", 65536);
        cached.add(entry);
        saved.add("cachedModels", cached);

        LlmSource loaded = LlmSource.fromJson(saved);

        // Everything the player could reach before the list existed: the selection, then the history,
        // then the rest of the last fetched catalog. Dropping any of it would read as models going
        // missing on upgrade, and the player can delete what they do not want afterwards.
        assertEquals(List.of("deepseek-chat", "deepseek-reasoner"), idsOf(loaded),
                "selection first, then history");
        // The metadata that was fetched before is reused, so an upgraded install keeps its numbers.
        assertEquals(65536, loaded.findModel("deepseek-chat").contextLength);
        // And the selection is untouched.
        assertEquals("deepseek-chat", loaded.currentModel);
        assertEquals(0, loaded.dismissedModels().size(), "a migration removes nothing");
    }

    @Test
    void aFetchedCatalogTheHistoryDoesNotMentionIsAlsoCarriedOver() {
        // The real case: a source whose history holds two picks while the last fetch returned six.
        // Migrating only the history would show two models where the player had six.
        JsonObject saved = new JsonObject();
        saved.addProperty("id", "s5");
        saved.addProperty("name", "中转");
        saved.addProperty("currentModel", "deepseek-v4-flash");
        var history = new com.google.gson.JsonArray();
        history.add("deepseek-v4-flash");
        history.add("gemini-3.8-flash-high");
        saved.add("savedModels", history);
        var cached = new com.google.gson.JsonArray();
        for (String id : List.of("deepseek-v4-flash", "gemini-3.8-flash-high",
                "deepseek-v4.1-flash", "gpt-5", "claude-sonnet", "qwen3")) {
            var entry = new JsonObject();
            entry.addProperty("id", id);
            cached.add(entry);
        }
        saved.add("cachedModels", cached);

        LlmSource loaded = LlmSource.fromJson(saved);

        assertEquals(6, loaded.models().size(), "the whole fetched catalog is kept");
        // Selection first, then the rest of the history, then the catalog's remainder.
        assertEquals("deepseek-v4-flash", loaded.models().get(0).id);
        assertEquals("gemini-3.8-flash-high", loaded.models().get(1).id);
        // No duplicates, even though an id appears in both the history and the catalog.
        assertEquals(6, idsOf(loaded).stream().distinct().count());
    }

    /** The kept model ids, in order. */
    private static List<String> idsOf(LlmSource source) {
        List<String> ids = new java.util.ArrayList<>();
        for (ModelInfo model : source.models()) ids.add(model.id);
        return ids;
    }

    @Test
    void aFileWithNoModelAtAllMigratesToAnEmptyList() {
        // A source that was never configured - one of the seeded templates - must not gain a phantom
        // entry from the migration.
        JsonObject saved = new JsonObject();
        saved.addProperty("id", "s1");
        saved.addProperty("name", "OpenAI");
        saved.addProperty("preset", "openai");

        LlmSource loaded = LlmSource.fromJson(saved);

        assertEquals(0, loaded.models().size());
        assertEquals("", loaded.currentModel);
    }

    @Test
    void aFileSavedBeforeEnableExistedStaysEnabled() {
        // The field is new, and a source that existed before it was usable. Defaulting to disabled
        // would silently turn off the player's working setup on upgrade.
        JsonObject saved = new JsonObject();
        saved.addProperty("id", "s1");
        saved.addProperty("name", "DeepSeek");

        assertTrue(LlmSource.fromJson(saved).enabled);
    }

    @Test
    void disabledSurvivesARoundTrip() {
        LlmSource source = new LlmSource("s1", "备用", "custom", ChatProtocol.OPENAI_CHAT, "http://x/v1");
        source.enabled = false;
        source.addModel("m1");
        // Added then removed, which is the only way a removal happens in the UI - the delete control
        // exists on rows that are in the list. Removing an absent id is a no-op by design.
        source.addModel("gone");
        source.removeModel("gone");

        LlmSource loaded = LlmSource.fromJson(source.toJson());

        assertFalse(loaded.enabled);
        assertEquals(1, loaded.models().size());
        assertEquals("m1", loaded.models().get(0).id);
        // The removal record has to persist too, or a restart would restore what was deleted - and on
        // the next fetch it would come straight back.
        assertEquals(List.of("gone"), loaded.dismissedModels());
    }

    // ---- the window is a property of the model ---------------------------

    @Test
    void eachModelCarriesItsOwnWindow() {
        // The reason the window moved per model: one endpoint serves models whose windows differ by an
        // order of magnitude, so a single per-source number described none of them. These are the
        // reported source's own figures.
        LlmSource source = new LlmSource("s1", "中转", "custom", ChatProtocol.OPENAI_CHAT, "http://x/v1");
        source.mergeFetched(List.of(
                model("deepseek-v4.1-flash", 1000000),
                model("gemini-3.8-flash-high", 262144),
                model("deepseek-v4-flash", 128000)));

        assertEquals(1000000, source.findModel("deepseek-v4.1-flash").contextLength);
        assertEquals(262144, source.findModel("gemini-3.8-flash-high").contextLength);
        assertEquals(128000, source.findModel("deepseek-v4-flash").contextLength);

        // And the figure used follows the selection.
        source.currentModel = "gemini-3.8-flash-high";
        assertEquals(262144, source.effectiveContextLength());
        source.currentModel = "deepseek-v4-flash";
        assertEquals(128000, source.effectiveContextLength());
    }

    @Test
    void aHandEnteredWindowSurvivesAFetch() {
        // The endpoint is often wrong or silent, so a correction the next fetch silently reverted
        // would be worse than having no field. This is the same protection the name gets.
        LlmSource source = new LlmSource("s1", "中转", "custom", ChatProtocol.OPENAI_CHAT, "http://x/v1");
        source.mergeFetched(List.of(model("m", 1000)));
        source.setModelContext("m", 200000);
        source.currentModel = "m";

        // The endpoint now claims something else.
        source.mergeFetched(List.of(model("m", 8000)));

        assertEquals(200000, source.effectiveContextLength(), "the correction must stand");
        assertTrue(source.findModel("m").contextManual, "and be recorded as hand-entered");
    }

    @Test
    void aFetchedWindowFillsInOnlyWhenNothingIsKnown() {
        // The ordinary case: no overlap, no argument - the endpoint's number is simply taken.
        LlmSource source = new LlmSource("s1", "中转", "custom", ChatProtocol.OPENAI_CHAT, "http://x/v1");
        source.addModel("mystery");

        source.mergeFetched(List.of(model("mystery", 65536)));

        assertEquals(65536, source.findModel("mystery").contextLength);
        assertFalse(source.findModel("mystery").contextManual, "not a hand-entered value");
    }

    @Test
    void clearingTheOverrideGoesBackToUnknown() {
        // Emptying the field is how a player undoes a correction, and it must not leave a stale number
        // claiming to be theirs.
        LlmSource source = new LlmSource("s1", "中转", "custom", ChatProtocol.OPENAI_CHAT, "http://x/v1");
        source.addModel("m");
        source.setModelContext("m", 4096);
        assertTrue(source.findModel("m").contextManual);

        source.setModelContext("m", 0);

        assertNull(source.findModel("m").contextLength);
        assertFalse(source.findModel("m").contextManual);
        source.currentModel = "m";
        assertEquals(0, source.effectiveContextLength(), "unknown, so compaction is off");
    }

    @Test
    void clearingAHandEnteredWindowFallsBackToTheDetachedFetchedMetadata() {
        LlmSource source = new LlmSource("s1", "中转", "custom", ChatProtocol.OPENAI_CHAT, "http://x/v1");
        ModelInfo fetched = model("m", 8192);
        source.cachedModels.add(fetched);
        source.mergeFetched(List.of(fetched));
        source.setModelContext("m", 16384);

        source.setModelContext("m", 0);

        assertEquals(8192, source.findModel("m").contextLength);
        assertFalse(source.findModel("m").contextManual);
        assertEquals(8192, source.cachedModel("m").contextLength,
                "editing the kept entry must not mutate the fetched snapshot");
        assertTrue(source.findModel("m") != source.cachedModel("m"),
                "kept metadata and cached metadata need separate objects");
    }

    @Test
    void anOlderSourceLevelWindowMovesToTheSelectedModel() {
        // Before this the window was one number per source, entered on the form - so it described
        // whichever model was selected. That is the model it belongs to now.
        JsonObject saved = new JsonObject();
        saved.addProperty("id", "s5");
        saved.addProperty("name", "中转");
        saved.addProperty("currentModel", "deepseek-v4-flash");
        saved.addProperty("contextLength", 131072);
        var models = new com.google.gson.JsonArray();
        var a = new JsonObject();
        a.addProperty("id", "deepseek-v4-flash");
        models.add(a);
        saved.add("models", models);

        LlmSource loaded = LlmSource.fromJson(saved);

        assertEquals(131072, loaded.findModel("deepseek-v4-flash").contextLength);
        assertTrue(loaded.findModel("deepseek-v4-flash").contextManual);
        assertEquals(0, loaded.contextLength, "the legacy field is cleared, not counted twice");
    }

    @Test
    void theSpecCarriesTheWindowSoCompactionCanRun() {
        // The bug this pins: toSpec() used the constructor without a window, so it was always 0, so
        // contextBudget() returned 0, which AgentLoop reads as "no limit known" - and history
        // compaction never ran at all. A long conversation grew until the provider refused it.
        LlmSource source = new LlmSource("s1", "中转", "custom", ChatProtocol.OPENAI_CHAT, "http://x/v1");
        source.mergeFetched(List.of(model("m", 100000)));
        source.currentModel = "m";

        ProviderSpec spec = source.toSpec();

        assertEquals(100000, spec.contextLength(), "the window must reach the spec");
        assertTrue(spec.contextBudget() > 0,
                "and produce a budget, or compaction is silently disabled: got " + spec.contextBudget());
        // The budget reserves room for the reply rather than being the whole window.
        assertTrue(spec.contextBudget() < 100000,
                "the budget must leave room for the reply: " + spec.contextBudget());
    }

    // ---- the reply limit is per model too ---------------------------------

    @Test
    void theReplyLimitFallsBackThroughModelThenSourceThenDefault() {
        // Unlike the window, this number is never "unknown": a request has to state one. So blank at the
        // model level means the source's default, and a source with none means the built-in default.
        LlmSource source = new LlmSource("s1", "中转", "custom", ChatProtocol.OPENAI_CHAT, "http://x/v1");
        source.addModel("m");
        source.currentModel = "m";

        assertEquals(LlmSource.DEFAULT_MAX_TOKENS, source.effectiveMaxTokens(),
                "nothing stated anywhere");

        source.maxTokens = 8192;
        assertEquals(8192, source.effectiveMaxTokens(), "the source's value is the default for its models");

        source.setModelMaxTokens("m", 2048);
        assertEquals(2048, source.effectiveMaxTokens(), "and the model's own wins");
    }

    @Test
    void aHandEnteredReplyLimitSurvivesAFetch() {
        LlmSource source = new LlmSource("s1", "中转", "custom", ChatProtocol.OPENAI_CHAT, "http://x/v1");
        source.mergeFetched(List.of(model("m", 128000)));
        source.setModelMaxTokens("m", 2048);
        source.currentModel = "m";

        source.mergeFetched(List.of(model("m", 128000)));

        assertEquals(2048, source.effectiveMaxTokens());
        assertTrue(source.findModel("m").maxTokensManual);
    }

    @Test
    void theSpecCarriesTheReplyLimit() {
        // The field had no UI at all before this, so the value the agent asked for came from the source
        // row alone; a per-model override has to reach the request or the field is decorative.
        LlmSource source = new LlmSource("s1", "中转", "custom", ChatProtocol.OPENAI_CHAT, "http://x/v1");
        source.addModel("m");
        source.currentModel = "m";
        source.setModelMaxTokens("m", 3000);

        assertEquals(3000, source.toSpec().maxTokens());
    }

    @Test
    void anUnknownWindowMeansNoBudgetRatherThanAStaleOne() {
        // 0 is the documented "unknown" value, and the caller turns it into "no limit". Asserted so the
        // meaning of 0 is not quietly changed into something else.
        LlmSource source = new LlmSource("s1", "中转", "custom", ChatProtocol.OPENAI_CHAT, "http://x/v1");
        source.addModel("mystery");
        source.currentModel = "mystery";

        assertEquals(0, source.toSpec().contextBudget());
    }
}