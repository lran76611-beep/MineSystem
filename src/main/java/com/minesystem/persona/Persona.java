package com.minesystem.persona;

import com.google.gson.Gson;
import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * One companion personality. A persona is a <em>stable constant</em>: it never
 * changes with the relationship. What changes is which row of
 * {@link #affinityLines} applies, which is why that table is kept separate from
 * the rest of the definition.
 *
 * <p>Field names mirror the eight sections of the authored specification, so an
 * external JSON file reads like the document it came from.
 *
 * <p>Two identifiers beyond the display name:
 *
 * <ul>
 *   <li>{@link #codename} is what the companion is called in public — it works from
 *       the start;</li>
 *   <li>{@link #realName} is a secret. It is not merely gated in conversation: it is
 *       withheld from the alias list until the {@code realName} facet unlocks, so a
 *       player cannot use it before the character has given it. See
 *       {@link #knownNames}.</li>
 * </ul>
 */
public class Persona {

    private static final Gson GSON = new Gson();

    /** Version of the authored persona contract; omitted legacy JSON is treated as version 1. */
    public int schemaVersion = 1;
    public String id = "observer";
    public String name = "观测者";
    /** Public designation; always addressable. */
    public String codename = "";
    /** True name. Hidden until the facet that reveals it is unlocked. */
    public String realName = "";
    /** Kana/phonetic form of the true name, for authored display and lookup metadata. */
    public String realNameKana = "";
    /** Facet title that unlocks {@link #realName}; empty means it is never revealed. */
    public String realNameFacet = "真名";
    /** Extra addressable nicknames, always available. */
    public String[] aliases = new String[0];

    /** 1. Who I am and why I exist. */
    public String identity = "";
    /** 2. The tension at the core of this character. */
    public String coreTension = "";
    /** 3. What I value, in the order I honour it when values conflict. */
    public String[] values = new String[0];
    /** 4. How I regard the player: guide, peer, tool, companion. */
    public String relationship = "";
    /** 5. Diction: sentence length, formality, address, forbidden phrasings. */
    public String speechStyle = "";
    /** Example lines, used verbatim in the prompt to anchor the voice. */
    public String[] speechExamples = new String[0];
    /**
     * Example lines tied to the moment they answer. A bare line teaches a model a sentence
     * shape and it reuses that shape everywhere; a line next to its occasion teaches what this
     * person does in that kind of moment, which is the part worth imitating. Optional, and
     * shown alongside {@link #speechExamples} when both are present.
     */
    public List<SpeechScene> speechScenes = new ArrayList<>();
    /**
     * Habits that outlived the forgetting: what the character still does without knowing why.
     * They sit between the life (which the character cannot recall) and the voice (which is all
     * the player hears), so a model can act from a cause instead of from an adjective.
     */
    public String[] habits = new String[0];
    /**
     * Call lines for the system terminal before the link (docs/HANDOFF_FIRST_LINK.md): while a player who
     * has not linked the system carries the terminal, a random loaded persona calls one of these every so
     * often, as a subtitle signed "？？？". Player-facing text, written in the character's voice and short
     * (about 30 characters reads well). Optional: a persona without any never calls.
     */
    public String[] summons = new String[0];
    /**
     * Opt-in: the model is given every chapter as the actor's private notes, while the
     * character still cannot say what has not been recalled. Off by default because it changes
     * what the stable prompt contains, and an author must decide that a persona's chapters are
     * written to be known-but-unspoken. The true name is redacted from the notes either way.
     */
    public boolean actorKnowsBackstory = false;
    /**
     * 6. The only relationship-dependent part. Keyed by affinity dimension, then
     * by tier name, giving what this character does at that tier.
     */
    public Map<String, Map<String, String>> affinityLines = new LinkedHashMap<>();
    /** 7. What I will not do, no matter how low the relationship goes. */
    public String[] bottomLine = new String[0];
    /** 8. Expression unlocked once the relationship is close enough. */
    public List<Facet> facets = new ArrayList<>();

    /**
     * Why the character is the way she is, told in chapters that unlock as the
     * relationship deepens.
     *
     * <p>This is the difference between a list of traits and a person: a persona
     * document that only says "she is distant but attentive" gives the model an
     * instruction, whereas the events that produced that distance let it act
     * consistently in situations the author never anticipated. The chapters are
     * therefore gated the same way {@link #facets} are. The optional {@link Backstory#intro}
     * is for the player's prologue; {@link Backstory#summary} remains the model-facing brief.
     */
    public Backstory backstory = new Backstory();

    /**
     * What the character can be, by name, and what resource each name draws on.
     * Keys are chosen by the author, so adding an expression is adding a key — and
     * the key is the same string the model names in an expression tag.
     */
    public Map<String, String> expressions = new LinkedHashMap<>();
    /**
     * Expressions whose clip cycles until another takes over — an idle breath, say.
     * Everything else plays once and holds its last frame, which is the shape an
     * expression clip has: a transition into the expression, then stillness.
     */
    public List<String> loopingExpressions = new ArrayList<>();
    /** Model-facing note on when to use each expression; keyed the same way. */
    public Map<String, String> expressionHints = new LinkedHashMap<>();
    /**
     * Optional player-facing labels shown while/after this persona runs tools (HUD thinking status,
     * live chat tool row, and transcript foldouts). Keyed by tool name (e.g. {@code "find_recipes"})
     * or {@code "<tool>.<action>"} (e.g. {@code "pack_route.read"}). Never sent to the LLM; supports
     * an optional {@code {subject}} placeholder. Missing entries fall back to built-in labels.
     */
    public Map<String, String> toolLabels = new LinkedHashMap<>();
    /** Subdirectory of the persona folder holding clip directories. */
    public String animationDir = "animations";
    /**
     * Whether this persona may speak up on its own, and how. Absent = it never
     * does, which is what every persona written before this field means: an
     * unprompted companion is a behavioural change an author opts into.
     */
    public Proactive proactive = new Proactive();

    /** Subdirectory of the persona folder holding still art. */
    public String portraitDir = "portraits";
    /** Still art standing for the character, inside {@link #portraitDir}. */
    public String portraitFile = "avatar.png";
    /**
     * The static still, inside {@link #portraitDir}: what stands in for the
     * character when its animation is not running, and the picture the persona
     * chooser shows. The {@link #portraitFile} remains the small
     * head-and-shoulders still the HUD and chat page use.
     */
    public String stillFile = "still.png";
    /**
     * width / height of the static still. Declared because the card frame is sized
     * from it: a frame of exactly this ratio holds the picture with no letterboxing
     * and no distortion, and every card still comes out one size.
     */
    public float stillAspect = 0.75f;
    /**
     * Reference audio for voice cloning, relative to the persona folder. A
     * persona that ships one gets its own voice on every machine without the
     * player pointing at a file; empty means the persona has none.
     */
    public String referenceFile = "reference/prompt.wav";
    /** Transcript of the reference audio - ultimate cloning is only as faithful as it. */
    public String referenceText = "";
    /**
     * Cycles every expression on loop, so an author can watch the clips and the
     * cross-fade without playing them by hand. Off in a shipped persona: it is a
     * preview switch, not behaviour.
     */
    public boolean demoExpressions = false;

    /**
     * Absolute path of the folder this persona was loaded from, when it came from a
     * folder. Not serialised: it is where the art is, not part of the definition.
     * Null for built-in and flat-file personas, which have no art of their own.
     */
    public transient String homeDir;

    /** True when the named expression's clip cycles rather than holding its last frame. */
    public boolean loops(String expression) {
        return expression != null && loopingExpressions != null
                && loopingExpressions.contains(expression);
    }

    /**
     * The pose shown when nothing else is asked for: the first looping expression (a
     * loop is an idle by nature), else the first declared, else null when there are
     * none at all.
     */
    public String restingExpression() {
        if (expressions == null || expressions.isEmpty()) return null;
        for (String name : expressions.keySet()) {
            if (loops(name)) return name;
        }
        return expressions.keySet().iterator().next();
    }

    /** The static still, or null when the persona ships none. */
    @javax.annotation.Nullable
    public java.io.File still() {
        if (homeDir == null || homeDir.isBlank()) return null;
        String dir = portraitDir == null || portraitDir.isBlank() ? "portraits" : portraitDir;
        String name = stillFile == null || stillFile.isBlank() ? "still.png" : stillFile;
        java.io.File file = new java.io.File(homeDir, dir + "/" + name);
        return file.isFile() ? file : null;
    }

    /** The folder this persona's art sits in, or null when it has none of its own. */
    public java.nio.file.Path home() {
        return homeDir == null || homeDir.isBlank() ? null : java.nio.file.Path.of(homeDir);
    }

    /**
     * The reference audio inside this persona's folder, or null when the persona
     * declares none or the file is not there.
     */
    @javax.annotation.Nullable
    public java.io.File referenceAudio() {
        if (referenceFile == null || referenceFile.isBlank() || homeDir == null || homeDir.isBlank()) {
            return null;
        }
        java.io.File file = new java.io.File(homeDir, referenceFile);
        return file.isFile() ? file : null;
    }

    /**
     * The author's terms for speaking first: whether it happens at all, which
     * affinity readings permit it, and the words that instruct it.
     *
     * <p>The prompt carries a {@code {observation}} placeholder that the trigger
     * fills with the fact being reacted to. An author who omits it still gets a
     * usable instruction - the fact is appended on its own line - so a persona can
     * be written without knowing the placeholder exists.
     */
    public static class Proactive {
        /** Opt-in: false (or absent) means this persona never speaks unprompted. */
        public boolean enabled = false;

        /** Every gate must hold before the persona may speak; empty = no affinity gating. */
        public List<Gate> affinityGates = new ArrayList<>();

        /** The instruction handed to the model for an unprompted turn. */
        public String prompt = "";

        /** One affinity requirement, by raw value when declared or legacy tier otherwise. */
        public static class Gate {
            public String dimension = "";
            /** One of Affinity's tiers: very_low, low, neutral, high, very_high. */
            public String minTier = "neutral";
            /** Inclusive numeric threshold; when present, takes precedence over minTier. */
            public Integer minValue;

            public boolean isUsable() {
                return dimension != null && !dimension.isBlank()
                        && (minValue != null || (minTier != null && !minTier.isBlank()));
            }

            /** Evaluates this gate using the same effective affinity snapshot as its callers. */
            public boolean isMet(com.minesystem.affinity.Affinity affinity) {
                if (affinity == null || dimension == null || dimension.isBlank()) return false;
                if (minValue != null) return affinity.get(dimension) >= minValue;
                return tierRank(affinity.tier(dimension)) >= tierRank(minTier);
            }

            private static int tierRank(String tier) {
                if (tier == null) return 0;
                return switch (tier) {
                    case com.minesystem.affinity.Affinity.VERY_LOW -> 0;
                    case com.minesystem.affinity.Affinity.LOW -> 1;
                    case com.minesystem.affinity.Affinity.NEUTRAL -> 2;
                    case com.minesystem.affinity.Affinity.HIGH -> 3;
                    case com.minesystem.affinity.Affinity.VERY_HIGH -> 4;
                    default -> 0;
                };
            }
        }

        /** True when this persona is willing to speak and says how. */
        public boolean usable() {
            return enabled && prompt != null && !prompt.isBlank();
        }
    }

    /** The player's prologue, the model's brief, and chapters gated by relationship. */
    public static class Backstory {
        /** Optional player-facing introduction; never included in model prompts. */
        public String intro = "";
        /** Model-facing brief included in prompts; never used as player prologue text. */
        public String summary = "";
        /** Instructs the model to withhold what is not yet unlocked. */
        public String guard = "";

        public List<Chapter> chapters = new ArrayList<>();
        /** Chapters whose requirements are met, in authored order. */
        public List<Chapter> unlocked(Map<String, Integer> current) {
            List<Chapter> result = new ArrayList<>();
            for (Chapter chapter : chapters) {
                if (chapter != null && chapter.unlockedBy(current)) result.add(chapter);
            }
            return result;
        }

        /** True when any chapter is defined, so callers can skip the section. */
        public boolean isEmpty() {
            return chapters == null || chapters.isEmpty();
        }
    }

    /** One authored example line and the occasion it answers. */
    public static class SpeechScene {
        /** The occasion, for the model only; never part of the line. May be blank. */
        public String context = "";
        /** What the character says, optionally starting with an expression tag. */
        public String line = "";
    }

    /** One piece of history, unlocked once the relationship is close enough. */
    public static class Chapter {
        public String id = "";
        public String title = "";
        /**
         * The actor's version: written to the model, in the second person ("你" is the
         * character), and free to carry the author's instructions. Never shown to the player.
         */
        public String text = "";
        /**
         * The audience's version: the same memory as the character would tell it, first person,
         * no instructions - what the story page shows once the chapter has been told. It is
         * never sent to the model; the model retells {@link #text} in its own words instead.
         * Blank in older personas, which use a neutral fallback after presentation.
         */
        public String recollection = "";
        public Map<String, Integer> requires = new LinkedHashMap<>();

        public boolean unlockedBy(Map<String, Integer> current) {
            if (requires == null || requires.isEmpty()) return true;
            for (Map.Entry<String, Integer> entry : requires.entrySet()) {
                Integer value = current == null ? null : current.get(entry.getKey());
                if (value == null || value < entry.getValue()) return false;
            }
            return true;
        }
    }

    /**
     * An expression layer gated by explicit thresholds, rather than inferred from
     * its own text: a persona written in any language must gate identically.
     */
    public static class Facet {
        public String title = "";
        public String line = "";
        /** Minimum affinity per dimension before this facet unlocks. */
        public Map<String, Integer> requires = new LinkedHashMap<>();

        public boolean unlockedBy(Map<String, Integer> current) {
            if (requires == null || requires.isEmpty()) return true;
            for (Map.Entry<String, Integer> entry : requires.entrySet()) {
                Integer value = current.get(entry.getKey());
                if (value == null || value < entry.getValue()) return false;
            }
            return true;
        }
    }

    /** Sets of {@code requires_mod} this persona needs; empty means always available. */
    public String[] requiresMod = new String[0];

    /** Serializes public persona metadata without exposing private story data. */
    public String toJson() {
        JsonObject object = toJsonObject();
        object.remove("backstory");
        return GSON.toJson(object);
    }

    /** Deep copy, so an override cannot mutate the built-in instance. */
    public Persona copy() {
        return GSON.fromJson(GSON.toJson(this), Persona.class);
    }

    /** Overlays non-blank fields from {@code other} onto this persona. */

    /**
     * Names the player may use to address this companion, given the relationship.
     *
     * <p>The true name is included only once the facet that reveals it has unlocked.
     * That is stricter than gating a response to it, and deliberately so: a name the
     * character has not yet given is not merely unanswered, it does not exist as far
     * as the player is concerned — and a player who read it out of the persona file
     * would otherwise be able to skip the history it stands for.
     */
    public List<String> knownNames(Map<String, Integer> affinity) {
        List<String> names = new ArrayList<>();
        addName(names, codename);
        addName(names, name);
        if (aliases != null) {
            for (String alias : aliases) addName(names, alias);
        }
        if (notBlank(realName) && realNameUnlocked(affinity)) addName(names, realName);
        return names;
    }

    /** True when the facet guarding {@link #realName} is satisfied. */
    public boolean realNameUnlocked(Map<String, Integer> affinity) {
        if (!notBlank(realName)) return false;
        if (realNameFacet == null || realNameFacet.isBlank()) return false;
        for (Facet facet : facets) {
            if (facet != null && realNameFacet.equals(facet.title)) {
                return facet.unlockedBy(affinity);
            }
        }
        // A real name with no facet guarding it is treated as unreachable rather
        // than always-known, so a persona that forgets the facet does not leak it.
        return false;
    }

    /** Native names only; the requested language is not applied here. */
    private static void addName(List<String> names, String value) {
        if (!notBlank(value)) return;
        String trimmed = value.trim();
        if (!names.contains(trimmed)) names.add(trimmed);
    }

    /** The line for a dimension at a tier, or empty when unspecified. */
    public String lineFor(String dimension, String tier) {
        Map<String, String> byTier = affinityLines.get(dimension);
        if (byTier == null) return "";
        String line = byTier.get(tier);
        return line == null ? "" : line;
    }

    /** Custom player-facing tool label template, preferring {@code tool.action} over {@code tool}. */
    public String toolLabelTemplate(String tool, String action) {
        if (toolLabels == null || toolLabels.isEmpty() || tool == null || tool.isBlank()) return "";
        if (action != null && !action.isBlank()) {
            String specific = toolLabels.get(tool + "." + action);
            if (specific != null && !specific.isBlank()) return specific.strip();
        }
        String generic = toolLabels.get(tool);
        return generic == null ? "" : generic.strip();
    }

    public JsonObject toJsonObject() {
        JsonObject object = GSON.toJsonTree(this).getAsJsonObject();
        object.remove("homeDir");   // a location, not part of the persona
        return object;
    }

    private static boolean notBlank(String value) {
        return value != null && !value.isBlank();
    }
}
