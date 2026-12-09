package com.minesystem.affinity;

import com.minesystem.AisysMod;
import com.minesystem.agent.Tool;
import com.minesystem.knowledge.ReceiptText;
import com.minesystem.state.CompanionState;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;

import java.util.List;

/**
 * Tools for reading and adjusting the relationship.
 *
 * <p>{@code adjust_affinity} is deliberately constrained: the companion may nudge
 * its own standing, but only a little, only with a stated reason, and only up to a
 * daily ceiling per dimension. Without those limits a model will happily agree with
 * whatever the player asserts and the relationship becomes meaningless.
 */
@OnlyIn(Dist.CLIENT)
public final class AffinityTools {

    /** Largest single adjustment the companion may make. */
    static final int MAX_STEP = 5;
    /** Total the companion may move one dimension within a day. */
    static final int DAILY_CAP = AffinityPolicy.AI_DAILY_CAP;

    private AffinityTools() {
    }

    private static CompanionState state() {
        return AisysMod.companion() == null ? null : AisysMod.companion().state();
    }

    /** Human label, so tool output is readable without a lookup table. */
    static String label(String dimension) {
        return Affinity.dimensionLabel(dimension);
    }

    // ---- adjust_affinity ---------------------------------------------------

    public static final class Adjust implements Tool {
        @Override public String name() { return "adjust_affinity"; }

        @Override public String description() {
            return "Nudge how you feel about the player only after significant, evidenced exchanges. "
                    + "closeness = emotional warmth; regard = respect for their competence; trust = confidence in their judgment and follow-through; "
                    + "familiarity = how well-known they feel; curiosity = how much you want to learn about the player as a person—their plans, preferences, reasons, and personal side, not world exploration. "
                    + "Concrete cases for trust: when the player follows through on a plan or promise, adopts your advice, communicates honestly, or heeds a real warning you gave, trust may rise by 1 to 2. Do not infer that from exploration alone. "
                    + "dimension is one of those five; delta is -5..5 and requires a short evidence-based reason. Use sparingly; routine talk should not move it. Regard only rises.";
        }

        @Override public JsonObject parametersSchema() {
            JsonObject schema = new JsonObject();
            schema.addProperty("type", "object");
            JsonObject props = new JsonObject();
            props.add("dimension", string(
                    "One of: closeness, regard, trust, familiarity, curiosity."));
            props.add("delta", integer("Change from -5 to 5."));
            props.add("reason", string("Why this changed, in one short sentence."));
            props.add("eventId", string("Optional stable id for retrying the same tool call without double-counting."));
            schema.add("properties", props);
            JsonArray required = new JsonArray();
            required.add("dimension");
            required.add("delta");
            required.add("reason");
            schema.add("required", required);
            return schema;
        }

        @Override public String execute(JsonObject args) {
            return executeForState(state(), args);
        }

        /** Executes the same tool contract against an explicitly captured save state. */
        public String executeForState(CompanionState state, JsonObject args) {
            if (state == null) return ReceiptText.error("minesystem.receipt.affinity.error.state");

            String dimension = str(args, "dimension");
            Integer parsedDelta = parseDelta(args);
            // "OK:", "Rejected:" and "No change" are markers the daily review reads, like "Error:";
            // only the text after them is localized.
            if (parsedDelta == null) return "Rejected: " + ReceiptText.t("minesystem.receipt.affinity.badDelta");
            int delta = parsedDelta;
            String reason = str(args, "reason");

            String problem = validate(state, dimension, delta, reason);
            if (problem != null) return "Rejected: " + problem;

            String eventId = str(args, "eventId");
            if (eventId.isBlank()) eventId = "ai:" + java.util.UUID.randomUUID();
            AffinityPolicy.Result result = AffinityPolicy.apply(state,
                    new AffinityEvent(eventId, AffinityPolicy.SOURCE_AI,
                            dimension, delta, reason));
            if (!result.changed()) {
                if (result.status() == AffinityPolicy.Status.REJECTED) {
                    return "Rejected: " + result.message();
                }
                if (result.status() == AffinityPolicy.Status.UNAVAILABLE) {
                    return ReceiptText.ERROR_PREFIX + result.message();
                }
                if (result.status() == AffinityPolicy.Status.NO_CHANGE) {
                    return "No change: " + ReceiptText.t("minesystem.receipt.affinity.atLimit");
                }
                return "No change: " + result.message();
            }
            int applied = result.applied();

            return "OK: " + ReceiptText.t("minesystem.receipt.affinity.ok", label(dimension), (applied > 0 ? "+" : "") + applied, reason);
        }
    }

    /** Returns a rejection message, or null when the change is allowed. */
    public static String validate(CompanionState state, String dimension, int delta, String reason) {
        if (state == null) return "state unavailable";
        if (!List.of(Affinity.DIMENSIONS).contains(dimension)) {
            return ReceiptText.t("minesystem.receipt.affinity.unknownDimension", dimension, String.join(", ", Affinity.DIMENSIONS));
        }
        if (delta == 0) return ReceiptText.t("minesystem.receipt.affinity.zero");
        if (delta > MAX_STEP || delta < -MAX_STEP) {
            return ReceiptText.t("minesystem.receipt.affinity.tooLarge", MAX_STEP, delta);
        }
        if (reason == null || reason.isBlank()) return ReceiptText.t("minesystem.receipt.affinity.noReason");
        if (Affinity.REGARD.equals(dimension) && delta < 0) {
            return ReceiptText.t("minesystem.receipt.affinity.regardOnlyRises");
        }
        long since = System.currentTimeMillis() - AffinityPolicy.AI_DAY_MILLIS;
        long selfMoved = state.affinityLog().sourceMovementSince(
                AffinityPolicy.SOURCE_AI, dimension, since);
        Affinity preview = new Affinity();
        state.affinity().snapshot().forEach(preview::set);
        int actual = preview.apply(dimension, delta, Affinity.TRUST.equals(dimension), false);
        if (selfMoved + Math.abs((long) actual) > AffinityPolicy.AI_DAILY_CAP) {
            return ReceiptText.t("minesystem.receipt.affinity.dailyLimit", label(dimension), AffinityPolicy.AI_DAILY_CAP);
        }
        return null;
    }

    public static final String AI_MARKER = AffinityPolicy.AI_MARKER;

    // ---- query_affinity ----------------------------------------------------

    public static final class Query implements Tool {
        @Override public String name() { return "query_affinity"; }

        @Override public String description() {
            return "Read your current standing with the player as qualitative tiers, plus the "
                    + "recent reasons things changed. The latest situation message already "
                    + "carries these dynamic facts, so only call the tool if you need to re-check.";
        }

        @Override public JsonObject parametersSchema() {
            JsonObject schema = new JsonObject();
            schema.addProperty("type", "object");
            schema.add("properties", new JsonObject());
            return schema;
        }
        @Override public String execute(JsonObject args) {
            CompanionState state = state();
            if (state == null) return ReceiptText.error("minesystem.receipt.affinity.error.state");
            return render(state);
        }

        static String render(CompanionState state) {
            if (state == null) return ReceiptText.error("minesystem.receipt.affinity.error.state");
            StringBuilder sb = new StringBuilder(ReceiptText.t("minesystem.receipt.affinity.head")).append('\n');
            Affinity effective = state.effectiveAffinity();
            for (String dimension : Affinity.DIMENSIONS) {
                sb.append("- ").append(label(dimension)).append("：")
                        .append(tierLabel(effective.tier(dimension))).append("\n");
            }
            List<AffinityLog.Entry> recent = state.affinityLog().recent(5);
            if (!recent.isEmpty()) {
                sb.append(ReceiptText.t("minesystem.receipt.affinity.recent")).append('\n');
                for (AffinityLog.Entry entry : recent) {
                    if ("legacy-affinity-floor-0-100".equals(entry.eventId)) continue;
                    if (entry.reason == null || entry.reason.isBlank()) continue;
                    String reason = AffinityLog.displayReason(entry);
                    if (reason.isBlank()) continue;
                    sb.append("- ").append(label(entry.dimension)).append("：").append(reason).append("\n");
                }
            }
            return sb.toString().trim();
        }
        }
    private static String tierLabel(String tier) {
        return Affinity.tierLabel(tier);
    }

    private static JsonObject string(String description) {
        JsonObject obj = new JsonObject();
        obj.addProperty("type", "string");
        obj.addProperty("description", description);
        return obj;
    }

    private static JsonObject integer(String description) {
        JsonObject obj = new JsonObject();
        obj.addProperty("type", "integer");
        obj.addProperty("description", description);
        return obj;
    }

    static Integer parseDelta(JsonObject obj) {
        if (obj == null || !obj.has("delta") || obj.get("delta").isJsonNull()) return 0;
        JsonElement element = obj.get("delta");
        if (!element.isJsonPrimitive() || !element.getAsJsonPrimitive().isNumber()) return null;
        try {
            return new java.math.BigDecimal(element.getAsString()).intValueExact();
        } catch (Exception e) {
            return null;
        }
    }
    private static String str(JsonObject obj, String key) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) return "";
        try {
            return obj.get(key).getAsString().trim();
        } catch (Exception e) {
            return "";
        }
    }
}
