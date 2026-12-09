package com.minesystem.llm;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.List;

/** A saved API source: endpoint + credentials + the models kept for it. */
public class LlmSource {

    private static final Gson GSON = new Gson();

    public String id;
    public String name;
    /**
     * The template this source was created from, shown as a badge and otherwise informational.
     *
     * <p>A <em>type</em>, not an identity. It was the identity for a while, because a source created
     * from the DeepSeek template took the template's name and the type selector sat permanently in
     * the source column - so the list read as a list of vendors rather than a list of the player's
     * endpoints, and two sources of one type were indistinguishable.
     */
    public String preset = "custom";
    /** One of {@link ChatProtocol} ids. */
    public String protocol = ChatProtocol.OPENAI_CHAT;
    public String baseUrl = "";
    public String apiKey = "";
    /** The model the agent uses: an id present in {@link #models}. */
    public String currentModel = "";
    /**
     * Whether this source may be used. A disabled source is skipped when the agent picks one, and
     * marked in the list; it is kept rather than deleted because a key or a URL is worth keeping
     * while an endpoint is temporarily down.
     */
    public boolean enabled = true;

    /**
     * The models the player keeps for this source - the list the management page shows and the
     * pickers offer.
     *
     * <p>Separate from {@link #cachedModels} on purpose, and the distinction is the point: the cache
     * is a snapshot of whatever the endpoint last returned, which can be hundreds of ids and is
     * replaced wholesale on every fetch, whereas this is a curated list that survives fetches and may
     * hold models the endpoint does not advertise at all (an alias, a model behind a different path).
     * Fetching therefore merges into it and never removes from it.
     */
    public List<ModelInfo> models = new ArrayList<>();
    /**
     * Ids the player removed, so a fetch does not put them back.
     *
     * <p>Without this the delete button would be a lie: fetching merges the endpoint's catalog into
     * {@link #models}, so anything removed would return on the next fetch. Adding an id by hand, or
     * fetching an endpoint that no longer lists it, clears the record - the player asked for it again.
     */
    public List<String> dismissedModels = new ArrayList<>();
    /** Models the user has explicitly selected before, kept for quick re-pick. */
    public List<String> savedModels = new ArrayList<>();
    /** Last successful catalog, so the picker works offline and a re-add stays cheap. */
    public List<ModelInfo> cachedModels = new ArrayList<>();
    public long cacheTime;

    public double temperature = 0.7;
    public int maxTokens = 4096;
    public String extraJson = "";
    /** One of {@link ProviderSpec} REASONING_* levels. */
    public String reasoningEffort = ProviderSpec.REASONING_DEFAULT;
    /** Manual context-window fallback; 0 means "unknown" (use model metadata). */
    public int contextLength;

    public LlmSource() {
    }

    public LlmSource(String id, String name, String preset, String protocol, String baseUrl) {
        this.id = id;
        this.name = name;
        this.preset = preset;
        this.protocol = protocol == null || protocol.isBlank() ? ChatProtocol.OPENAI_CHAT : protocol;
        this.baseUrl = baseUrl == null ? "" : baseUrl;
    }

    // ---- the kept model list ----------------------------------------------

    /** The kept models, never null. */
    public List<ModelInfo> models() {
        if (models == null) models = new ArrayList<>();
        return models;
    }

    /** The kept entry for an id, or null. */
    public ModelInfo findModel(String modelId) {
        if (modelId == null || modelId.isBlank()) return null;
        for (ModelInfo model : models()) {
            if (modelId.equals(model.id)) return model;
        }
        return null;
    }

    /**
     * Adds a model to the kept list, or returns the existing entry.
     *
     * <p>Metadata already fetched for the id is carried over, so adding a model the endpoint has
     * already reported does not lose its context window or capabilities.
     */
    public ModelInfo addModel(String modelId) {
        if (modelId == null || modelId.isBlank()) return null;
        ModelInfo existing = findModel(modelId);
        if (existing != null) return existing;
        // Asking for it by hand overrides an earlier removal, so a model can be brought back without
        // editing the file.
        dismissedModels().remove(modelId);
        ModelInfo known = cachedModel(modelId);
        ModelInfo added = known == null ? new ModelInfo(modelId) : known.copy();
        models().add(added);
        return added;
    }

    public boolean removeModel(String modelId) {
        boolean removed = models().removeIf(model -> modelId != null && modelId.equals(model.id));
        // Remembered so the next fetch does not restore it - a deletion that a refresh undoes is not
        // a deletion.
        if (removed && modelId != null && !dismissedModels().contains(modelId)) {
            dismissedModels().add(modelId);
        }
        // The selection cannot outlive the entry it names, or the agent would keep asking for a model
        // the player has just deleted - and the list would show nothing selected.
        if (removed && modelId != null && modelId.equals(currentModel)) {
            currentModel = models().isEmpty() ? "" : models().get(0).id;
        }
        return removed;
    }

    /** Ids the player removed, never null. */
    public List<String> dismissedModels() {
        if (dismissedModels == null) dismissedModels = new ArrayList<>();
        return dismissedModels;
    }

    /** The fetched entry for an id, or null when the cache has none. */
    public ModelInfo cachedModel(String modelId) {
        if (modelId == null || cachedModels == null) return null;
        for (ModelInfo model : cachedModels) {
            if (modelId.equals(model.id)) return model;
        }
        return null;
    }

    /**
     * Fills the kept list from what the endpoint returned, without discarding the player's own
     * entries.
     *
     * <p>Merges rather than replaces: an id already kept keeps its edited name and its position, a
     * new one is appended, and anything the player added by hand stays even though the endpoint did
     * not list it. Replacing was the alternative and it is the wrong one - a fetch is a refresh, not
     * a reset, and a player who curated a list would lose it every time they pressed the button.
     *
     * @return how many entries were added
     */
    public int mergeFetched(List<ModelInfo> fetched) {
        if (fetched == null || fetched.isEmpty()) return 0;
        int added = 0;
        for (ModelInfo model : fetched) {
            if (model == null || model.id == null || model.id.isBlank()) continue;
            ModelInfo kept = findModel(model.id);
            if (kept == null) {
                if (dismissedModels().contains(model.id)) continue;
                models().add(model.copy());
                added++;
                continue;
            }
            refreshMetadata(kept, model);
        }
        return added;
    }

    /** Replaces fetched facts while preserving explicit user overrides and labels. */
    private static void refreshMetadata(ModelInfo kept, ModelInfo fetched) {
        if (kept.name == null || kept.name.isBlank() || kept.name.equals(kept.id)) kept.name = fetched.name;
        if (!kept.contextManual) kept.contextLength = fetched.contextLength;
        if (!kept.maxTokensManual) kept.maxTokens = fetched.maxTokens;
        kept.modality = fetched.modality;
        kept.promptPrice = fetched.promptPrice;
        kept.completionPrice = fetched.completionPrice;
        kept.supportsTools = fetched.supportsTools;
        kept.fetchedAt = fetched.fetchedAt;
    }

    /**
     * Records a hand-entered context window for one model.
     *
     * @param value tokens, or 0 to clear the override and fall back to whatever is known
     */
    public void setModelContext(String modelId, int value) {
        ModelInfo model = findModel(modelId);
        if (model == null) return;
        if (value <= 0) {
            ModelInfo fetched = cachedModel(modelId);
            model.contextLength = fetched == null ? null : fetched.contextLength;
            model.contextManual = false;
            return;
        }
        model.contextLength = value;
        model.contextManual = true;
    }

    /** Records a hand-entered reply limit for one model; 0 clears the override. */
    public void setModelMaxTokens(String modelId, int value) {
        ModelInfo model = findModel(modelId);
        if (model == null) return;
        if (value <= 0) {
            ModelInfo fetched = cachedModel(modelId);
            model.maxTokens = fetched == null ? null : fetched.maxTokens;
            model.maxTokensManual = false;
            return;
        }
        model.maxTokens = value;
        model.maxTokensManual = true;
    }

    /**
     * The reply limit to request for the model in use.
     *
     * <p>Falls back to the source-level value, which is the default for every model on it, and then to
     * {@link DEFAULT_MAX_TOKENS}. Never 0: unlike the context window, "unknown" is not a usable answer
     * here - the request has to state a number.
     */
    public int effectiveMaxTokens() {
        ModelInfo model = findModel(currentModel);
        if (model != null && model.maxTokens != null && model.maxTokens > 0) return model.maxTokens;
        return maxTokens > 0 ? maxTokens : DEFAULT_MAX_TOKENS;
    }

    /** The reply limit used when neither the model nor the source states one. */
    public static final int DEFAULT_MAX_TOKENS = 4096;

    /**
     * Seeds the kept list for a source saved before it existed.
     *
     * <p>An older {@code sources.json} has a single selected model, a history of previously picked
     * ids, and the catalog from the last fetch. The selected one first, then the history, then
     * whatever the fetch had returned: that is everything the player could have used before the list
     * existed, and a migration that dropped any of it would look like models going missing on upgrade.
     * The fetched entries are reused rather than copied so their metadata (context window,
     * capabilities) comes with them.
     *
     * <p>Anything the player does not want can be removed afterwards; losing a model they were using
     * cannot be undone by them.
     */
    void migrateKeptModels() {
        if (!models().isEmpty()) return;
        java.util.LinkedHashSet<String> ids = new java.util.LinkedHashSet<>();
        if (currentModel != null && !currentModel.isBlank()) ids.add(currentModel);
        if (savedModels != null) {
            for (String id : savedModels) {
                if (id != null && !id.isBlank()) ids.add(id);
            }
        }
        if (cachedModels != null) {
            for (ModelInfo model : cachedModels) {
                if (model != null && model.id != null && !model.id.isBlank()) ids.add(model.id);
            }
        }
        for (String id : ids) {
            ModelInfo known = cachedModel(id);
            models().add(known == null ? new ModelInfo(id) : known);
        }
    }

    /** Masks the key for display; the raw value must never be logged or shown. */
    public String maskedKey() {
        if (apiKey == null || apiKey.isBlank()) return "";
        String trimmed = apiKey.trim();
        if (trimmed.length() <= 10) return "****";
        return trimmed.substring(0, 4) + "…" + trimmed.substring(trimmed.length() - 4);
    }

    public boolean hasKey() {
        return apiKey != null && !apiKey.isBlank();
    }

    /**
     * The spec the agent runs with.
     *
     * <p>The context window is passed explicitly. It was omitted - the ten-argument constructor
     * defaults it to 0 - which made {@link ProviderSpec#contextBudget()} return 0, and a budget of 0
     * means "no limit known" to {@code AgentLoop}, so **history compaction never ran at all**. A long
     * conversation simply grew until the provider refused it, which is the failure that reads as the
     * model breaking rather than the window being unset.
     */
    public ProviderSpec toSpec() {
        ProviderSpec spec = new ProviderSpec(presetOrDefault(), apiKey, baseUrl, currentModel,
                temperature, effectiveMaxTokens(), extraJson, protocol,
                reasoningEffort == null ? ProviderSpec.REASONING_DEFAULT : reasoningEffort,
                effectiveContextLength());
        return com.minesystem.dsh.DshBridgeDiscovery.applyLiveBridge(spec);
    }

    private String presetOrDefault() {
        return preset == null || preset.isBlank() ? "custom" : preset;
    }

    /**
     * The context window of the model in use, or 0 when nothing declares one.
     *
     * <p>Read per model, because that is what it is a property of: one endpoint serves models whose
     * windows differ by an order of magnitude. The source-level value this used to read still exists
     * as a legacy field and is folded into the selected model by {@link #adoptLegacyContext()}, so an
     * older file keeps whatever the player had entered.
     */
    public int effectiveContextLength() {
        ModelInfo kept = findModel(currentModel);
        if (kept != null && kept.contextLength != null && kept.contextLength > 0) {
            return kept.contextLength;
        }
        // Nothing kept for the selection: the fetched cache may still know it, which happens when a
        // selection was set without going through the list.
        if (currentModel != null && cachedModels != null) {
            for (ModelInfo model : cachedModels) {
                if (currentModel.equals(model.id) && model.contextLength != null && model.contextLength > 0) {
                    return model.contextLength;
                }
            }
        }
        return Math.max(0, contextLength);
    }

    /**
     * Moves the legacy source-level window onto the model it was describing.
     *
     * <p>Before the window was per model it was per source, and only one value could be entered - so
     * it described whichever model was selected. That is the model it is handed to here. Idempotent,
     * and it clears the legacy field so the value is not counted twice.
     */
    void adoptLegacyContext() {
        if (currentModel == null || currentModel.isBlank()) return;
        ModelInfo model = findModel(currentModel);
        if (model == null) return;
        if (contextLength > 0 && !model.contextManual
                && (model.contextLength == null || model.contextLength <= 0)) {
            model.contextLength = contextLength;
            model.contextManual = true;
        }
        contextLength = 0;
        // The reply limit predates having a field at all, so a source-level value is the one the player
        // was effectively using for the selected model.
        if (maxTokens > 0 && maxTokens != DEFAULT_MAX_TOKENS
                && !model.maxTokensManual
                && (model.maxTokens == null || model.maxTokens <= 0)) {
            model.maxTokens = maxTokens;
            model.maxTokensManual = true;
        }
    }

    public void addSavedModel(String modelId) {
        if (modelId == null || modelId.isBlank()) return;
        if (savedModels == null) savedModels = new ArrayList<>();
        savedModels.remove(modelId);
        savedModels.add(0, modelId);
        while (savedModels.size() > 20) savedModels.remove(savedModels.size() - 1);
    }

    public JsonObject toJson() {
        JsonObject obj = new JsonObject();
        obj.addProperty("id", id);
        obj.addProperty("name", name);
        obj.addProperty("preset", preset);
        obj.addProperty("protocol", protocol);
        obj.addProperty("baseUrl", baseUrl);
        obj.addProperty("apiKey", apiKey);
        obj.addProperty("currentModel", currentModel);
        obj.addProperty("enabled", enabled);
        obj.add("models", GSON.toJsonTree(models() == null ? List.of() : models()));
        JsonArray dismissed = new JsonArray();
        if (dismissedModels != null) for (String id : dismissedModels) dismissed.add(id);
        obj.add("dismissedModels", dismissed);
        JsonArray saved = new JsonArray();
        if (savedModels != null) for (String model : savedModels) saved.add(model);
        obj.add("savedModels", saved);
        obj.add("cachedModels", GSON.toJsonTree(cachedModels == null ? List.of() : cachedModels));
        obj.addProperty("cacheTime", cacheTime);
        obj.addProperty("temperature", temperature);
        obj.addProperty("maxTokens", maxTokens);
        obj.addProperty("extraJson", extraJson);
        obj.addProperty("reasoningEffort", reasoningEffort);
        obj.addProperty("contextLength", contextLength);
        return obj;
    }

    public static LlmSource fromJson(JsonObject obj) {
        LlmSource source = new LlmSource();
        source.id = str(obj, "id");
        source.name = str(obj, "name");
        source.preset = str(obj, "preset");
        source.protocol = str(obj, "protocol");
        source.baseUrl = str(obj, "baseUrl");
        source.apiKey = str(obj, "apiKey");
        source.currentModel = str(obj, "currentModel");
        // Absent means an older file, which is why the field defaults to enabled rather than false:
        // a source saved before this existed was usable, so it must stay usable.
        source.enabled = !obj.has("enabled") || obj.get("enabled").isJsonNull()
                || obj.get("enabled").getAsBoolean();
        if (source.protocol.isBlank()) source.protocol = ChatProtocol.OPENAI_CHAT;
        if (source.preset.isBlank()) source.preset = "custom";

        source.models = new ArrayList<>();
        if (obj.has("models") && obj.get("models").isJsonArray()) {
            for (var element : obj.getAsJsonArray("models")) {
                ModelInfo info = modelFrom(element);
                if (info != null) source.models.add(info);
            }
        }
        source.dismissedModels = new ArrayList<>();
        if (obj.has("dismissedModels") && obj.get("dismissedModels").isJsonArray()) {
            for (var element : obj.getAsJsonArray("dismissedModels")) {
                if (element.isJsonPrimitive()) source.dismissedModels.add(element.getAsString());
            }
        }
        source.savedModels = new ArrayList<>();
        if (obj.has("savedModels") && obj.get("savedModels").isJsonArray()) {
            for (var element : obj.getAsJsonArray("savedModels")) {
                if (element.isJsonPrimitive()) source.savedModels.add(element.getAsString());
            }
        }
        source.cachedModels = new ArrayList<>();
        if (obj.has("cachedModels") && obj.get("cachedModels").isJsonArray()) {
            for (var element : obj.getAsJsonArray("cachedModels")) {
                ModelInfo info = modelFrom(element);
                if (info != null) source.cachedModels.add(info);
            }
        }
        source.cacheTime = obj.has("cacheTime") && obj.get("cacheTime").isJsonPrimitive()
                ? obj.get("cacheTime").getAsLong() : 0L;
        source.temperature = dbl(obj, "temperature", 0.7);
        source.maxTokens = integer(obj, "maxTokens", 4096);
        source.extraJson = str(obj, "extraJson");
        source.reasoningEffort = str(obj, "reasoningEffort");
        if (source.reasoningEffort.isBlank()) source.reasoningEffort = ProviderSpec.REASONING_DEFAULT;
        source.contextLength = integer(obj, "contextLength", 0);
        // After the lists are populated: it reads both the kept entry and the fetched cache.
        source.migrateKeptModels();
        source.adoptLegacyContext();
        return source;
    }

    /** One entry of a model array, or null when the element is not a usable entry. */
    private static ModelInfo modelFrom(com.google.gson.JsonElement element) {
        if (element == null || !element.isJsonObject()) return null;
        try {
            ModelInfo info = GSON.fromJson(element, ModelInfo.class);
            return info == null || info.id == null || info.id.isBlank() ? null : info;
        } catch (Exception ignored) {
            // Skip a malformed entry rather than losing the whole source.
            return null;
        }
    }

    private static String str(JsonObject obj, String key) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) return "";
        try {
            return obj.get(key).getAsString();
        } catch (Exception e) {
            return "";
        }
    }

    private static double dbl(JsonObject obj, String key, double fallback) {
        try {
            return obj.has(key) ? obj.get(key).getAsDouble() : fallback;
        } catch (Exception e) {
            return fallback;
        }
    }

    private static int integer(JsonObject obj, String key, int fallback) {
        try {
            return obj.has(key) ? obj.get(key).getAsInt() : fallback;
        } catch (Exception e) {
            return fallback;
        }
    }
}
