package com.minesystem.persona;

import com.minesystem.affinity.Affinity;
import com.minesystem.agent.PromptBuilder;
import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * A chapter has two readers: the model, who gets {@code text} (second person, with the author's
 * instructions), and the player, who gets {@code recollection} on the story page (first person,
 * as she would tell it). These tests keep the player's version out of every model request.
 */
class ChapterRecollectionTest {

    private static final String RECOLLECTION = "我想起来了，我以前在一座很旧的图书馆工作。";

    private static Persona persona(boolean actor) {
        Persona p = new Persona();
        p.id = "rec";
        p.actorKnowsBackstory = actor;
        Persona.Chapter chapter = new Persona.Chapter();
        chapter.id = "paper";
        chapter.title = "书页之间";
        chapter.text = "你生前在图书馆做馆员。不要另造学院名称。";
        chapter.recollection = RECOLLECTION;
        chapter.requires = new LinkedHashMap<>(Map.of("familiarity", 10));
        p.backstory.chapters = List.of(chapter);
        return p;
    }

    private static Affinity warm() {
        Affinity a = new Affinity();
        for (String d : Affinity.DIMENSIONS) a.set(d, 100);
        return a;
    }

    @Test void theAudiencesVersionNeverReachesTheModel() {
        for (boolean actor : new boolean[]{false, true}) {
            Persona p = persona(actor);
            assertFalse(PromptBuilder.build(p, warm(), null).contains(RECOLLECTION), "stable prompt, actor=" + actor);
            StoryProgress progress = new StoryProgress();
            progress.refresh(p, warm());
            assertNotNull(progress.firstPending(p), "the chapter must be waiting to be told");
            String delivery = PromptBuilder.situation(p, warm(), progress, null, null, List.of(), null);
            assertTrue(delivery.contains("你生前在图书馆做馆员"), "the model retells the actor's version");
            assertFalse(delivery.contains(RECOLLECTION), "and never the audience's: " + delivery);
            progress.markPresented(p.id, "paper");
            String later = PromptBuilder.situation(p, warm(), progress, null, null, List.of(), null);
            assertFalse(later.contains(RECOLLECTION), "nor as a told memory: " + later);
        }
    }

    @Test void recollectionIsOptionalAndNormalizedToBlank() {
        Persona legacy = new Gson().fromJson(
                "{\"id\":\"old\",\"backstory\":{\"chapters\":[{\"id\":\"a\",\"text\":\"你……\",\"recollection\":null}]}}",
                Persona.class);
        PersonaValidator.normalize(legacy);
        assertEquals("", legacy.backstory.chapters.get(0).recollection);
        JsonObject raw = JsonParser.parseString(
                "{\"schemaVersion\":1,\"id\":\"old\",\"backstory\":{\"chapters\":[{\"id\":\"a\",\"text\":\"你……\"}]}}")
                .getAsJsonObject();
        assertTrue(PersonaValidator.validate(raw, "test").isValid());
    }

    @Test void aRecollectionMustBeText() {
        JsonObject raw = JsonParser.parseString(
                "{\"schemaVersion\":1,\"id\":\"x\",\"backstory\":{\"chapters\":[{\"id\":\"a\",\"recollection\":[\"我\"]}]}}")
                .getAsJsonObject();
        var result = PersonaValidator.validate(raw, "test");
        assertFalse(result.isValid());
        assertTrue(result.diagnostics().toString().contains("backstory.chapters[0].recollection must be a string"),
                result.diagnostics().toString());
    }
}
