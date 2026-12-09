package com.minesystem.llm;

import com.google.gson.Gson;
import com.google.gson.JsonObject;

/**
 * One selectable model. Metadata is best-effort: only aggregator catalogs such
 * as OpenRouter report context length / pricing / capabilities. Native
 * DeepSeek/OpenAI/ARK/Claude model endpoints return ids only, so every
 * metadata field below may be null.
 */
public class ModelInfo {

    private static final Gson GSON = new Gson();

    public String id;
    /** Human-readable label; falls back to {@link #id} when absent. */
    public String name;
    /** Context window in tokens, when the source reports it. */
    public Integer contextLength;
    /**
     * True when the player set {@link #contextLength} by hand, which protects it from a fetch.
     *
     * <p>The window is a property of the model, not of the source: one endpoint serves models with
     * wildly different windows, so a single per-source number cannot describe them. It is kept per
     * model here, and a hand-entered value wins over the endpoint's - the endpoint is often wrong or
     * silent, and a correction that the next fetch silently reverted would be worse than no field.
     */
    public boolean contextManual;
    /**
     * Largest reply this model should be asked for, or null when the default applies.
     *
     * <p>Per model for the same reason the window is: reply limits differ between models on one
     * endpoint, so a single per-source number cannot describe them.
     */
    public Integer maxTokens;
    /** True when the player set {@link #maxTokens} by hand, which protects it from a fetch. */
    public boolean maxTokensManual;
    /** e.g. "text->text", "text+image->text". */
    public String modality;
    /** Price per prompt token, source's own units. */
    public Double promptPrice;
    /** Price per completion token, source's own units. */
    public Double completionPrice;
    /** True/false when the source states it; null when unknown. */
    public Boolean supportsTools;
    /** Unix millis when this entry was fetched. */
    public long fetchedAt;

    public ModelInfo() {
    }

    public ModelInfo(String id) {
        this.id = id;
    }

    /** Returns a detached copy so edits to a kept model never mutate the fetched cache. */
    public ModelInfo copy() {
        ModelInfo copy = new ModelInfo(id);
        copy.name = name;
        copy.contextLength = contextLength;
        copy.contextManual = contextManual;
        copy.maxTokens = maxTokens;
        copy.maxTokensManual = maxTokensManual;
        copy.modality = modality;
        copy.promptPrice = promptPrice;
        copy.completionPrice = completionPrice;
        copy.supportsTools = supportsTools;
        copy.fetchedAt = fetchedAt;
        return copy;
    }

    public String label() {
        String base = name == null || name.isBlank() ? id : name;
        if (base == null) return "";
        return base.equals(id) ? base : base + "  (" + id + ")";
    }

    /** Compact one-line summary of whatever metadata is known; may be empty. */
    public String metadataSummary() {
        StringBuilder sb = new StringBuilder();
        if (contextLength != null && contextLength > 0) {
            sb.append("ctx ").append(contextLength);
        }
        if (promptPrice != null && completionPrice != null) {
            if (sb.length() > 0) sb.append(" · ");
            sb.append("in ").append(trim(promptPrice)).append(" / out ").append(trim(completionPrice));
        }
        if (supportsTools != null) {
            if (sb.length() > 0) sb.append(" · ");
            sb.append(supportsTools ? "tools ✓" : "tools ✗");
        }
        if (modality != null && !modality.isBlank()) {
            if (sb.length() > 0) sb.append(" · ");
            sb.append(modality);
        }
        return sb.toString();
    }

    /** True when the source did not supply any metadata beyond the id. */
    public boolean idOnly() {
        return metadataSummary().isEmpty();
    }

    private static String trim(double value) {
        if (value == 0.0) return "free";
        String text = String.format(java.util.Locale.ROOT, "%.4g", value);
        return text;
    }

    public JsonObject toJson() {
        return GSON.toJsonTree(this).getAsJsonObject();
    }
}
