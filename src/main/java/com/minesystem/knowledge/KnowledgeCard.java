package com.minesystem.knowledge;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.util.ArrayList;
import java.util.List;

/**
 * One knowledge card: a structured answer too long for a chat reply.
 *
 * <p>Cards exist because a conversation has a length budget. A recipe list or a
 * mechanism explanation does not belong in a spoken line — it belongs somewhere the
 * player can look while still talking, which is what a card is. The reply then says
 * one conclusion and points at the card.
 *
 * <p>Two routes produce a card, and which applies depends on whether a tool's raw output
 * is already the answer.
 *
 * <ul>
 *   <li><b>Structured tools</b> ({@code item_info}, {@code find_recipes}) — the output
 *       <em>is</em> the answer, so the tool lays it out mechanically. Deterministic and
 *       free, and it cannot invent a fact.</li>
 *   <li><b>Search tools</b> ({@code mcmod}, {@code list_items}) — the output is a list of
 *       candidates, and which ones matter depends on what was asked. There the model
 *       writes the card itself with {@code make_card}: laying the search output out
 *       directly is what produced cards whose body was a result page, unrelated hits and
 *       navigation text included.</li>
 * </ul>
 *
 * <p>A model-written card carries the same requirement as any other answer — every line
 * must be supported by what was actually retrieved. The player keeps it and reads it
 * later, so a guess here is more damaging than a guess in a reply.
 */
public class KnowledgeCard {

    private static final Gson GSON = new Gson();

    /** What kind of lookup produced this. Kept coarse; the UI does not branch on it. */
    public static final String KIND_ITEM = "item";
    public static final String KIND_RECIPE = "recipe";
    public static final String KIND_WIKI = "wiki";
    public static final String KIND_MOD = "mod";
    /** Written by the model from retrieved material, rather than laid out from tool fields. */
    public static final String KIND_NOTE = "note";

    public String id = "";
    public String kind = KIND_ITEM;
    /** Card title, usually the subject's display name. */
    public String title = "";
    /** One-line conclusion, shown before expanding. */
    public String summary = "";
    /** Required mod/category facets plus optional topic tags. */
    public List<String> tags = new ArrayList<>();

    /**
     * Item id for the card's icon, e.g. {@code minecraft:stone} or
     * {@code somemod:widget}.
     *
     * <p>An id rather than a texture path on purpose: any item that exists in the
     * running game can be an icon, including items added by other mods, and the game
     * already knows how to draw all of them. A texture path would restrict cards to
     * art this mod happens to know about.
     */
    public String icon = "";

    /** Body sections, in order. */
    public List<Section> sections = new ArrayList<>();
    /** Where the facts came from, shown so the player can judge them. */
    public String source = "";
    public long createdAt;
    /**
     * Private local read metadata. CardShareContent deliberately projects an allow-list and never
     * includes this field; it is not part of a card's public sharing payload.
     */
    public long updatedAt;

    /** One titled block of the card. Either items or text, whichever suits it. */
    public static class Section {
        public String heading = "";
        /** Bullet lines; used when the content is a list. */
        public List<String> items = new ArrayList<>();
        /** Presentation for items: legacy/unknown values use the ordinary list. */
        public String kind = KIND_LIST;
        public static final String KIND_LIST = "list";
        public static final String KIND_STEPS = "steps";
        /** Prose; used when the content is a sentence or two. */
        public String text = "";

        public Section() {
        }

        public static Section of(String heading, List<String> items) {
            Section section = new Section();
            section.heading = heading;
            section.items = items == null ? new ArrayList<>() : new ArrayList<>(items);
            return section;
        }
        public static Section steps(String heading, List<String> items) {
            Section section = of(heading, items);
            section.kind = KIND_STEPS;
            return section;
        }


        public static Section prose(String heading, String text) {
            Section section = new Section();
            section.heading = heading;
            section.text = text == null ? "" : text;
            return section;
        }

        /** True when there is something to draw. */
        public boolean isEmpty() {
            return (text == null || text.isBlank()) && (items == null || items.isEmpty());
        }
    }

    public String toJson() {
        CardTags.normalize(this);
        return GSON.toJson(this);
    }

    public JsonObject toJsonObject() {
        CardTags.normalize(this);
        return GSON.toJsonTree(this).getAsJsonObject();
    }

    /** Parses one card, or null when the object is not usable as a card. */
    public static KnowledgeCard fromJson(JsonObject object) {
        if (object == null) return null;
        try {
            KnowledgeCard card = GSON.fromJson(object, KnowledgeCard.class);
            if (card == null || card.id == null || card.id.isBlank()) return null;
            if (card.sections == null) card.sections = new ArrayList<>();
            for (Section section : card.sections) {
                if (section == null) continue;
                if (!Section.KIND_STEPS.equals(section.kind)) section.kind = Section.KIND_LIST;
                if (section.items == null) section.items = new ArrayList<>();
            }
            CardTags.normalize(card);
            return card;
        } catch (RuntimeException e) {
            return null;
        }
    }

    public static KnowledgeCard fromJson(String json) {
        try {
            JsonElement parsed = JsonParser.parseString(json);
            return parsed.isJsonObject() ? fromJson(parsed.getAsJsonObject()) : null;
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** A section list as a JSON array, for compact storage next to a message. */
    public JsonArray sectionsJson() {
        JsonArray array = new JsonArray();
        for (Section section : sections) {
            if (section == null || section.isEmpty()) continue;
            array.add(GSON.toJsonTree(section));
        }
        return array;
    }
}
