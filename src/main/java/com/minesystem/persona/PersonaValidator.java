package com.minesystem.persona;

import com.minesystem.affinity.Affinity;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Validates authored persona documents without changing their runtime meaning.
 *
 * <p>Validation is deliberately separate from Gson deserialisation. Gson applies field
 * defaults and therefore cannot tell a legacy omission from an authored value; the raw
 * object is kept here so diagnostics can distinguish those cases. A document without a
 * schema version is still loadable, but is reported as a legacy warning.
 */
public final class PersonaValidator {

    public static final int CURRENT_SCHEMA_VERSION = 1;

    private static final Set<String> DIMENSIONS = Set.of(Affinity.DIMENSIONS);
    private static final Set<String> TIERS = Set.of(
            Affinity.VERY_LOW, Affinity.LOW, Affinity.NEUTRAL,
            Affinity.HIGH, Affinity.VERY_HIGH);
    private static final Pattern EXPRESSION_TAG = Pattern.compile("\\[e:([^]]+)]");

    private PersonaValidator() {
    }

    public enum Severity {
        INFO,
        WARNING,
        ERROR
    }

    /** One stable, testable validation finding. */
    public record Diagnostic(Severity severity, String source, String message) {
    }

    /** All findings for one document. Errors make the document unloadable. */
    public static final class Result {
        private final List<Diagnostic> diagnostics;

        private Result(List<Diagnostic> diagnostics) {
            this.diagnostics = Collections.unmodifiableList(new ArrayList<>(diagnostics));
        }

        public List<Diagnostic> diagnostics() {
            return diagnostics;
        }

        public boolean hasErrors() {
            return diagnostics.stream().anyMatch(diagnostic -> diagnostic.severity() == Severity.ERROR);
        }

        public boolean hasWarnings() {
            return diagnostics.stream().anyMatch(diagnostic -> diagnostic.severity() == Severity.WARNING);
        }

        public boolean isValid() {
            return !hasErrors();
        }

        /** Alias useful at call sites that decide whether to skip a persona. */
        public boolean loadable() {
            return isValid();
        }
    }

    /** Validates a raw document whose id must be present in the document. */
    public static Result validate(Persona persona, String source) {
        if (persona == null) return validate((JsonObject) null, source);
        return validate(persona, persona.toJsonObject(), source, null, null);
    }

    public static Result validate(JsonObject raw, String source) {
        return validate(null, raw, source, null, null);
    }

    /** Validates a raw document, using {@code fallbackId} for a known folder/file stem. */
    public static Result validate(JsonObject raw, String source, String fallbackId) {
        return validate(null, raw, source, null, fallbackId);
    }

    /** Validates a parsed persona and its source object. */
    public static Result validate(Persona persona, JsonObject raw, String source, Path home) {
        return validate(persona, raw, source, home, null);
    }

    /**
     * Validates a parsed persona. The fallback id is used only when the raw document omits
     * or nulls id, as is allowed for a folder name or a flat filename stem.
     */
    public static Result validate(Persona persona, JsonObject raw, String source, Path home,
                                  String fallbackId) {
        Collector findings = new Collector(source);
        if (raw == null) {
            findings.error("document is not a JSON object");
            return findings.result();
        }

        validateSchema(raw, findings);
        validateId(persona, raw, fallbackId, findings);
        validateAffinityLines(raw, findings);
        validateReveals(raw, findings);
        validateExpressions(raw, findings);
        validateActorNotes(raw, findings);
        validateToolLabels(raw, findings);
        validateProactive(raw, findings);
        validatePaths(persona, raw, findings);
        validateRealNameBinding(persona, raw, findings);
        return findings.result();
    }

    /**
     * Applies only defensive defaults after Gson parsing. It does not invent authored
     * content, alter ordering, or repair validation errors.
     */
    public static Persona normalize(Persona persona) {
        if (persona == null) return null;

        if (persona.name == null) persona.name = "";
        if (persona.codename == null) persona.codename = "";
        if (persona.realName == null) persona.realName = "";
        if (persona.realNameKana == null) persona.realNameKana = "";
        if (persona.realNameFacet == null) persona.realNameFacet = "";
        if (persona.identity == null) persona.identity = "";
        if (persona.coreTension == null) persona.coreTension = "";
        if (persona.relationship == null) persona.relationship = "";
        if (persona.speechStyle == null) persona.speechStyle = "";
        if (persona.referenceText == null) persona.referenceText = "";
        if (persona.animationDir == null) persona.animationDir = "animations";
        if (persona.portraitDir == null) persona.portraitDir = "portraits";
        if (persona.portraitFile == null) persona.portraitFile = "avatar.png";
        if (persona.stillFile == null) persona.stillFile = "still.png";
        if (persona.referenceFile == null) persona.referenceFile = "";

        if (persona.aliases == null) persona.aliases = new String[0];
        if (persona.values == null) persona.values = new String[0];
        if (persona.speechExamples == null) persona.speechExamples = new String[0];
        if (persona.speechScenes == null) persona.speechScenes = new ArrayList<>();
        if (persona.habits == null) persona.habits = new String[0];
        if (persona.bottomLine == null) persona.bottomLine = new String[0];
        if (persona.requiresMod == null) persona.requiresMod = new String[0];
        if (persona.affinityLines == null) persona.affinityLines = new java.util.LinkedHashMap<>();
        if (persona.facets == null) persona.facets = new ArrayList<>();
        if (persona.expressions == null) persona.expressions = new java.util.LinkedHashMap<>();
        if (persona.loopingExpressions == null) persona.loopingExpressions = new ArrayList<>();
        if (persona.expressionHints == null) persona.expressionHints = new java.util.LinkedHashMap<>();
        if (persona.toolLabels == null) persona.toolLabels = new java.util.LinkedHashMap<>();
        if (persona.backstory == null) persona.backstory = new Persona.Backstory();
        if (persona.backstory.summary == null) persona.backstory.summary = "";
        if (persona.backstory.guard == null) persona.backstory.guard = "";
        if (persona.backstory.intro == null) persona.backstory.intro = "";
        if (persona.backstory.chapters == null) persona.backstory.chapters = new ArrayList<>();
        if (persona.proactive == null) persona.proactive = new Persona.Proactive();
        if (persona.proactive.affinityGates == null) persona.proactive.affinityGates = new ArrayList<>();
        if (persona.proactive.prompt == null) persona.proactive.prompt = "";

        for (Persona.Chapter chapter : persona.backstory.chapters) {
            if (chapter == null) continue;
            if (chapter.id == null) chapter.id = "";
            if (chapter.title == null) chapter.title = "";
            if (chapter.text == null) chapter.text = "";
            if (chapter.recollection == null) chapter.recollection = "";
            if (chapter.requires == null) chapter.requires = new java.util.LinkedHashMap<>();
        }
        for (Persona.Facet facet : persona.facets) {
            if (facet == null) continue;
            if (facet.title == null) facet.title = "";
            if (facet.line == null) facet.line = "";
            if (facet.requires == null) facet.requires = new java.util.LinkedHashMap<>();
        }
        for (Persona.Proactive.Gate gate : persona.proactive.affinityGates) {
            if (gate == null) continue;
            if (gate.dimension == null) gate.dimension = "";
            if (gate.minTier == null) gate.minTier = "";
        }
        for (Persona.SpeechScene scene : persona.speechScenes) {
            if (scene == null) continue;
            if (scene.context == null) scene.context = "";
            if (scene.line == null) scene.line = "";
        }
        return persona;
    }

    private static void validateSchema(JsonObject raw, Collector findings) {
        if (!raw.has("schemaVersion") || raw.get("schemaVersion").isJsonNull()) {
            findings.warning("legacy persona has no schemaVersion; loading with compatibility defaults");
            return;
        }
        JsonElement value = raw.get("schemaVersion");
        if (!integer(value)) {
            findings.error("schemaVersion must be an integer");
            return;
        }
        int version = value.getAsInt();
        if (version < 1) findings.error("schemaVersion must be positive");
        else if (version > CURRENT_SCHEMA_VERSION) {
            findings.warning("schemaVersion " + version + " is newer than supported version "
                    + CURRENT_SCHEMA_VERSION);
        }
    }

    private static void validateId(Persona persona, JsonObject raw, String fallbackId,
                                    Collector findings) {
        JsonElement rawId = raw.get("id");
        String id = string(rawId);
        boolean missing = rawId == null || rawId.isJsonNull()
                || (id != null && id.isBlank());
        if (id == null && !missing) {
            findings.error("id must be a non-blank string");
            return;
        }
        if (missing && fallbackId != null && !fallbackId.isBlank()) id = fallbackId;
        if (id == null || id.isBlank()) {
            findings.error("id is required (a flat file may use its filename stem)");
            return;
        }
        if (id.contains("/") || id.contains("\\") || id.contains("..")) {
            findings.error("id must be a simple identifier, not a path: " + id);
        }
        if (persona != null && (persona.id == null || persona.id.isBlank())) {
            findings.error("parsed persona id is blank");
        }
    }

    private static void validateAffinityLines(JsonObject raw, Collector findings) {
        JsonElement element = raw.get("affinityLines");
        if (element == null || element.isJsonNull()) return;
        if (!element.isJsonObject()) {
            findings.error("affinityLines must be an object");
            return;
        }
        for (Map.Entry<String, JsonElement> dimension : element.getAsJsonObject().entrySet()) {
            if (!DIMENSIONS.contains(dimension.getKey())) {
                findings.error("affinityLines uses unknown dimension '" + dimension.getKey() + "'");
                continue;
            }
            if (!dimension.getValue().isJsonObject()) {
                findings.error("affinityLines." + dimension.getKey() + " must be an object");
                continue;
            }
            for (Map.Entry<String, JsonElement> tier : dimension.getValue().getAsJsonObject().entrySet()) {
                if (!TIERS.contains(tier.getKey())) {
                    findings.error("affinityLines." + dimension.getKey()
                            + " uses unknown tier '" + tier.getKey() + "'");
                    continue;
                }
                String line = string(tier.getValue());
                if (line == null || line.isBlank()) {
                    findings.error("affinityLines." + dimension.getKey() + "."
                            + tier.getKey() + " must be a non-blank string");
                }
            }
        }
    }

    private static void validateReveals(JsonObject raw, Collector findings) {
        JsonElement backstory = raw.get("backstory");
        if (backstory != null && !backstory.isJsonNull()) {
            if (!backstory.isJsonObject()) {
                findings.error("backstory must be an object");
            } else {
                JsonElement intro = backstory.getAsJsonObject().get("intro");
                if (intro != null && !intro.isJsonNull() && string(intro) == null) {
                    findings.error("backstory.intro must be a string");
                }
                validateChapters(backstory.getAsJsonObject().get("chapters"), findings);
            }
        }

        JsonElement facets = raw.get("facets");
        Set<String> titles = new HashSet<>();
        if (facets == null || facets.isJsonNull()) return;
        if (!facets.isJsonArray()) {
            findings.error("facets must be an array");
            return;
        }
        int index = 0;
        for (JsonElement element : facets.getAsJsonArray()) {
            String path = "facets[" + index++ + "]";
            if (!element.isJsonObject()) {
                findings.error(path + " must be an object");
                continue;
            }
            JsonObject facet = element.getAsJsonObject();
            String title = string(facet.get("title"));
            if (title == null || title.isBlank()) findings.error(path + ".title is required");
            else if (!titles.add(title)) findings.error("duplicate facet title '" + title + "'");
            validateRequires(facet.get("requires"), path + ".requires", findings);
        }
    }

    private static void validateChapters(JsonElement element, Collector findings) {
        if (element == null || element.isJsonNull()) return;
        if (!element.isJsonArray()) {
            findings.error("backstory.chapters must be an array");
            return;
        }
        Set<String> ids = new HashSet<>();
        int index = 0;
        for (JsonElement chapterElement : element.getAsJsonArray()) {
            String path = "backstory.chapters[" + index++ + "]";
            if (!chapterElement.isJsonObject()) {
                findings.error(path + " must be an object");
                continue;
            }
            JsonObject chapter = chapterElement.getAsJsonObject();
            String id = string(chapter.get("id"));
            if (id == null || id.isBlank()) findings.error(path + ".id is required");
            else if (!ids.add(id)) findings.error("duplicate chapter id '" + id + "'");
            JsonElement recollection = chapter.get("recollection");
            if (recollection != null && !recollection.isJsonNull() && string(recollection) == null) {
                findings.error(path + ".recollection must be a string");
            }
            validateRequires(chapter.get("requires"), path + ".requires", findings);
        }
    }

    private static void validateRequires(JsonElement element, String path, Collector findings) {
        if (element == null || element.isJsonNull()) return;
        if (!element.isJsonObject()) {
            findings.error(path + " must be an object");
            return;
        }
        for (Map.Entry<String, JsonElement> entry : element.getAsJsonObject().entrySet()) {
            if (!DIMENSIONS.contains(entry.getKey())) {
                findings.error(path + " uses unknown dimension '" + entry.getKey() + "'");
                continue;
            }
            if (!integer(entry.getValue())) {
                findings.error(path + "." + entry.getKey() + " must be an integer");
                continue;
            }
            int value = entry.getValue().getAsInt();
            if (value < Affinity.MIN || value > Affinity.MAX) {
                findings.error(path + "." + entry.getKey() + " is outside affinity range [0, 100]");
            }
        }
    }

    private static void validateExpressions(JsonObject raw, Collector findings) {
        Set<String> expressions = new HashSet<>();
        JsonElement declared = raw.get("expressions");
        if (declared != null && !declared.isJsonNull()) {
            if (!declared.isJsonObject()) {
                findings.error("expressions must be an object");
            } else {
                for (Map.Entry<String, JsonElement> entry : declared.getAsJsonObject().entrySet()) {
                    if (entry.getKey().isBlank()) findings.error("expressions contains a blank name");
                    String clip = string(entry.getValue());
                    if (clip == null || clip.isBlank()) {
                        findings.error("expressions." + entry.getKey() + " must name a clip");
                    } else {
                        expressions.add(entry.getKey());
                        validateRelativePath(clip, "expressions." + entry.getKey(), findings, false);
                    }
                }
            }
        }

        JsonElement hints = raw.get("expressionHints");
        if (hints != null && !hints.isJsonNull()) {
            if (!hints.isJsonObject()) {
                findings.error("expressionHints must be an object");
            } else {
                for (Map.Entry<String, JsonElement> entry : hints.getAsJsonObject().entrySet()) {
                    if (!expressions.contains(entry.getKey())) {
                        findings.error("expressionHints references unknown expression '" + entry.getKey() + "'");
                    }
                    if (string(entry.getValue()) == null) {
                        findings.error("expressionHints." + entry.getKey() + " must be a string");
                    }
                }
            }
        }

        JsonElement looping = raw.get("loopingExpressions");
        if (looping != null && !looping.isJsonNull()) {
            if (!looping.isJsonArray()) {
                findings.error("loopingExpressions must be an array");
            } else {
                Set<String> seen = new HashSet<>();
                int index = 0;
                for (JsonElement entry : looping.getAsJsonArray()) {
                    String expression = string(entry);
                    if (expression == null || expression.isBlank()) {
                        findings.error("loopingExpressions[" + index + "] must be a string");
                    } else if (!expressions.contains(expression)) {
                        findings.error("loopingExpressions references unknown expression '" + expression + "'");
                    } else if (!seen.add(expression)) {
                        findings.error("loopingExpressions repeats '" + expression + "'");
                    }
                    index++;
                }
            }
        }

        JsonElement examples = raw.get("speechExamples");
        if (examples != null && !examples.isJsonNull() && examples.isJsonArray()) {
            int index = 0;
            for (JsonElement example : examples.getAsJsonArray()) {
                checkExpressionTags(string(example), "speechExamples[" + index + "]", expressions, findings);
                index++;
            }
        }

        JsonElement scenes = raw.get("speechScenes");
        if (scenes != null && !scenes.isJsonNull()) {
            if (!scenes.isJsonArray()) {
                findings.error("speechScenes must be an array");
            } else {
                int index = 0;
                for (JsonElement element : scenes.getAsJsonArray()) {
                    String path = "speechScenes[" + index++ + "]";
                    if (!element.isJsonObject()) {
                        findings.error(path + " must be an object");
                        continue;
                    }
                    JsonObject scene = element.getAsJsonObject();
                    JsonElement context = scene.get("context");
                    if (context != null && !context.isJsonNull() && string(context) == null) {
                        findings.error(path + ".context must be a string");
                    }
                    String line = string(scene.get("line"));
                    if (line == null || line.isBlank()) {
                        findings.error(path + ".line must be a non-blank string");
                        continue;
                    }
                    checkExpressionTags(line, path + ".line", expressions, findings);
                }
            }
        }
    }

    private static void checkExpressionTags(String text, String path, Set<String> expressions,
                                            Collector findings) {
        if (text == null) return;
        // Check every tag: a declared first tag must not hide an invalid later one.
        Matcher matcher = EXPRESSION_TAG.matcher(text);
        while (matcher.find()) {
            if (expressions.contains(matcher.group(1))) continue;
            findings.error(path + " references unknown expression '" + matcher.group(1) + "'");
            break;
        }
    }

    private static void validateActorNotes(JsonObject raw, Collector findings) {
        JsonElement flag = raw.get("actorKnowsBackstory");
        if (flag != null && !flag.isJsonNull()
                && (!flag.isJsonPrimitive() || !flag.getAsJsonPrimitive().isBoolean())) {
            findings.error("actorKnowsBackstory must be boolean");
        }
        JsonElement habits = raw.get("habits");
        if (habits != null && !habits.isJsonNull()) {
            if (!habits.isJsonArray()) {
                findings.error("habits must be an array of strings");
            } else {
                int index = 0;
                for (JsonElement habit : habits.getAsJsonArray()) {
                    String text = string(habit);
                    if (text == null || text.isBlank()) {
                        findings.error("habits[" + index + "] must be a non-blank string");
                    }
                    index++;
                }
            }
        }
        if (!booleanValue(flag)) return;
        JsonElement backstory = raw.get("backstory");
        JsonElement chapters = backstory != null && backstory.isJsonObject()
                ? backstory.getAsJsonObject().get("chapters") : null;
        if (chapters == null || !chapters.isJsonArray() || chapters.getAsJsonArray().isEmpty()) {
            findings.warning("actorKnowsBackstory is set but there are no chapters to know");
        }
    }

    private static void validateToolLabels(JsonObject raw, Collector findings) {
        JsonElement labels = raw.get("toolLabels");
        if (labels == null || labels.isJsonNull()) return;
        if (!labels.isJsonObject()) {
            findings.error("toolLabels must be an object mapping tool names to display labels");
            return;
        }
        for (Map.Entry<String, JsonElement> entry : labels.getAsJsonObject().entrySet()) {
            String key = entry.getKey();
            if (key == null || key.isBlank()) {
                findings.error("toolLabels contains a blank tool key");
                continue;
            }
            String value = string(entry.getValue());
            if (value == null || value.isBlank()) {
                findings.error("toolLabels." + key + " must be a non-blank string");
            }
        }
    }

    private static void validateProactive(JsonObject raw, Collector findings) {
        JsonElement element = raw.get("proactive");
        if (element == null || element.isJsonNull()) return;
        if (!element.isJsonObject()) {
            findings.error("proactive must be an object");
            return;
        }
        JsonObject proactive = element.getAsJsonObject();
        JsonElement enabled = proactive.get("enabled");
        if (enabled != null && !enabled.isJsonNull()
                && (!enabled.isJsonPrimitive() || !enabled.getAsJsonPrimitive().isBoolean())) {
            findings.error("proactive.enabled must be boolean");
        }
        String prompt = string(proactive.get("prompt"));
        if (booleanValue(enabled) && (prompt == null || prompt.isBlank())) {
            findings.error("enabled proactive persona must declare a non-blank proactive.prompt");
        }

        JsonElement gates = proactive.get("affinityGates");
        if (gates == null || gates.isJsonNull()) return;
        if (!gates.isJsonArray()) {
            findings.error("proactive.affinityGates must be an array");
            return;
        }
        int index = 0;
        for (JsonElement gateElement : gates.getAsJsonArray()) {
            String path = "proactive.affinityGates[" + index++ + "]";
            if (!gateElement.isJsonObject()) {
                findings.error(path + " must be an object");
                continue;
            }
            JsonObject gate = gateElement.getAsJsonObject();
            String dimension = string(gate.get("dimension"));
            String tier = string(gate.get("minTier"));
            if (dimension == null || !DIMENSIONS.contains(dimension)) {
                findings.error(path + ".dimension is not a known affinity dimension");
            }
            if (gate.has("minValue")) {
                JsonElement minValue = gate.get("minValue");
                if (!integerInRange(minValue, Affinity.MIN, Affinity.MAX)) {
                    findings.error(path + ".minValue must be an integer in affinity range [0, 100]");
                }
            } else if (tier == null || !TIERS.contains(tier)) {
                findings.error(path + ".minTier is not a known affinity tier");
            }
        }
    }

    private static void validatePaths(Persona persona, JsonObject raw, Collector findings) {
        validatePathField(raw, "animationDir", findings, false);
        validatePathField(raw, "portraitDir", findings, false);
        validatePathField(raw, "portraitFile", findings, false);
        validatePathField(raw, "stillFile", findings, false);
        validatePathField(raw, "referenceFile", findings, true);

        // A caller can validate a constructed Persona too; raw values remain authoritative
        // when a JSON document exists, while these fields cover direct API use.
        if (raw.get("expressions") == null && persona != null && persona.expressions != null) {
            for (Map.Entry<String, String> entry : persona.expressions.entrySet()) {
                validateRelativePath(entry.getValue(), "expressions." + entry.getKey(), findings, false);
            }
        }
    }

    private static void validatePathField(JsonObject raw, String field, Collector findings,
                                          boolean allowBlank) {
        JsonElement element = raw.get(field);
        if (element == null || element.isJsonNull()) return;
        String value = string(element);
        if (value == null) {
            findings.error(field + " must be a relative string path");
            return;
        }
        validateRelativePath(value, field, findings, allowBlank);
    }

    private static void validateRelativePath(String value, String field, Collector findings,
                                             boolean allowBlank) {
        if (value == null || value.isBlank()) {
            if (!allowBlank) findings.error(field + " must not be blank");
            return;
        }
        String normalized = value.replace('\\', '/');
        if (normalized.startsWith("/") || normalized.matches("^[A-Za-z]:($|/).*")) {
            findings.error(field + " must be relative: " + value);
            return;
        }
        for (String segment : normalized.split("/", -1)) {
            if ("..".equals(segment)) {
                findings.error(field + " must not contain '..' traversal: " + value);
                return;
            }
        }
    }

    private static void validateRealNameBinding(Persona persona, JsonObject raw, Collector findings) {
        String realName = string(raw.get("realName"));
        if (realName == null && persona != null) realName = persona.realName;
        if (realName == null || realName.isBlank()) return;

        String binding = string(raw.get("realNameFacet"));
        if (binding == null && persona != null) binding = persona.realNameFacet;
        if (binding == null || binding.isBlank()) {
            findings.error("realNameFacet is required when realName is declared");
            return;
        }

        Set<String> titles = new HashSet<>();
        JsonElement facets = raw.get("facets");
        if (facets != null && facets.isJsonArray()) {
            for (JsonElement element : facets.getAsJsonArray()) {
                if (!element.isJsonObject()) continue;
                String title = string(element.getAsJsonObject().get("title"));
                if (title != null && !title.isBlank()) titles.add(title);
            }
        }
        if (!titles.contains(binding)) {
            // Minimal legacy descriptors historically relied on the Java default and may
            // reveal no name at all. Keep those loadable while making the broken binding
            // visible; schema-versioned documents must be explicit and correct.
            if (!raw.has("schemaVersion") || raw.get("schemaVersion").isJsonNull()) {
                findings.warning("realNameFacet '" + binding + "' does not match a facet title");
            } else {
                findings.error("realNameFacet '" + binding + "' does not match any facet title");
            }
        }
    }

    private static boolean integer(JsonElement element) {
        if (element == null || !element.isJsonPrimitive()
                || !element.getAsJsonPrimitive().isNumber()) return false;
        try {
            double value = element.getAsDouble();
            return Double.isFinite(value) && value == Math.rint(value);
        } catch (Exception ignored) {
            return false;
        }
    }

    private static boolean integerInRange(JsonElement element, int minimum, int maximum) {
        if (element == null || !element.isJsonPrimitive()
                || !element.getAsJsonPrimitive().isNumber()) return false;
        try {
            java.math.BigDecimal value = new java.math.BigDecimal(element.getAsString());
            return value.stripTrailingZeros().scale() <= 0
                    && value.compareTo(java.math.BigDecimal.valueOf(minimum)) >= 0
                    && value.compareTo(java.math.BigDecimal.valueOf(maximum)) <= 0;
        } catch (Exception ignored) {
            return false;
        }
    }

    private static boolean booleanValue(JsonElement element) {
        return element != null && element.isJsonPrimitive()
                && element.getAsJsonPrimitive().isBoolean() && element.getAsBoolean();
    }

    private static String string(JsonElement element) {
        if (element == null || element.isJsonNull() || !element.isJsonPrimitive()
                || !element.getAsJsonPrimitive().isString()) return null;
        return element.getAsString();
    }

    private static final class Collector {
        private final String source;
        private final List<Diagnostic> diagnostics = new ArrayList<>();

        private Collector(String source) {
            this.source = source == null || source.isBlank() ? "<unknown>" : source;
        }

        private void warning(String message) {
            diagnostics.add(new Diagnostic(Severity.WARNING, source, message));
        }

        private void error(String message) {
            diagnostics.add(new Diagnostic(Severity.ERROR, source, message));
        }

        private Result result() {
            return new Result(diagnostics);
        }
    }
}
