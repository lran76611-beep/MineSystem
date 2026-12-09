package com.minesystem.persona;

import com.minesystem.affinity.Affinity;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Bounded release regressions for the latest observer and demon companionship edits. */
class LatestCompanionshipPersonaTest {
    private static final String RESOURCE_ROOT = "/assets/minesystem/personas/";
    private static final List<String> PERSONAS = List.of("observer", "demon");
    private static final List<String> TIERS = List.of(
            Affinity.VERY_LOW, Affinity.LOW, Affinity.NEUTRAL, Affinity.HIGH, Affinity.VERY_HIGH);

    @Test
    void bundledAndAuthoredDescriptorsValidateAndMatch() throws Exception {
        for (String id : PERSONAS) {
            JsonObject bundled = bundled(id);
            PersonaValidator.Result bundledResult = PersonaValidator.validate(bundled, id + " bundle");
            assertTrue(bundledResult.diagnostics().isEmpty(),
                    id + " bundled diagnostics: " + bundledResult.diagnostics());
        }
    }

    @Test
    void stableIdentityStoryMediaAndFacetUnlockContractsRemainIntact() throws Exception {
        for (String id : PERSONAS) {
            JsonObject persona = bundled(id);
            assertStableIdentity(persona, id);
            assertEquals(chapterIds(id), chapterIds(persona), id + " story chapter IDs are save-facing");
            assertEquals(chapterDigest(id), storyDigest(persona),
                    id + " authored chapter contents and unlock requirements remain unchanged");
            assertEquals(facetRequirements(id), facetRequirements(persona),
                    id + " facet names and unlock conditions remain intentional");
            assertMediaContract(persona, id);
        }
    }

    @Test
    void bothPersonasProvideFiveCompleteAffinityDimensionsAndStages() throws Exception {
        Set<String> dimensions = Set.copyOf(Arrays.asList(Affinity.DIMENSIONS));
        Set<String> tiers = Set.copyOf(TIERS);
        for (String id : PERSONAS) {
            JsonObject affinity = bundled(id).getAsJsonObject("affinityLines");
            assertEquals(dimensions, affinity.keySet(), id + " affinity dimensions");
            for (String dimension : Affinity.DIMENSIONS) {
                JsonObject lines = affinity.getAsJsonObject(dimension);
                assertEquals(tiers, lines.keySet(), id + " " + dimension + " tiers");
                for (String tier : TIERS) {
                    assertFalse(lines.get(tier).getAsString().isBlank(),
                            id + " " + dimension + "." + tier + " must have authored text");
                }
            }
        }
    }

    @Test
    void rewrittenVoicesKeepTheirIntendedPersonalityAndSituatedCompanionship() throws Exception {
        JsonObject observer = bundled("observer");
        String observerIdentity = observer.get("identity").getAsString();
        String observerTension = observer.get("coreTension").getAsString();
        String observerStyle = observer.get("speechStyle").getAsString();
        assertTrue(observerIdentity.contains("喜欢观察人") && observerIdentity.contains("话少")
                        && observerIdentity.contains("钝"),
                "observer remains observant, terse and emotionally literal");
        assertTrue(observerTension.contains("看不出") && observerTension.contains("直接问"));
        assertTrue(observerStyle.contains("照字面") && observerStyle.contains("看不出用户的情绪"));
        assertFalse(observer.toString().contains("玩家"), "observer prompt language uses 用户, not 玩家");
        assertEquals(List.of("观察", "准确", "选择", "实在的关心"), valueLabels(observer),
                "observer's intended priority order");
        assertHasSituatedScene(observer, "用户问她喜欢什么", "没去过的地方");
        assertTrue(observer.get("relationship").getAsString().contains("值得观察的人")
                        && observer.get("relationship").getAsString().contains("不只是帮忙的依据"));
        JsonArray observerHabits = observer.getAsJsonArray("habits");
        assertArrayContains(observerHabits, "在心里记着");
        assertArrayContains(observerHabits, "照字面理解");
        assertArrayContains(observerHabits, "看不出别人的心情");
        assertArrayContains(observerHabits, "小动物");
        assertArrayContains(observer.getAsJsonArray("bottomLine"), "冷淡是你的说话方式");
        assertTrue(observer.getAsJsonObject("expressionHints").get("smile").getAsString().contains("很少出现"));
        assertTrue(observer.getAsJsonArray("speechExamples").isEmpty(),
                "observer's examples are situated in speechScenes instead");
        JsonObject proactive = observer.getAsJsonObject("proactive");
        assertTrue(proactive.get("enabled").getAsBoolean());
        assertEquals(JsonParser.parseString("""
                [{"dimension":"closeness","minValue":0},{"dimension":"curiosity","minValue":0}]
                """), proactive.getAsJsonArray("affinityGates"));
        assertTrue(proactive.get("prompt").getAsString().contains("{observation}"));

        JsonObject demon = bundled("demon");
        String relationship = demon.get("relationship").getAsString();
        assertTrue(relationship.contains("一起闲逛、斗嘴、打赌")
                        && relationship.contains("本身就是你乐意待在这儿的理由"),
                "demon treats ordinary time together as worthwhile, not only assistance");
        JsonArray habits = demon.getAsJsonArray("habits");
        assertArrayContains(habits, "闲不住");
        assertArrayContains(habits, "比起被谢");
        assertArrayContains(habits, "游戏外的事");
        assertHasSituatedScene(demon, "用户说今天上班好累", "随便逛两圈", "我又不会跑");
    }

    @Test
    void demonAtVeryLowClosenessSoundsNewlyMetRatherThanColdOrRejecting() throws Exception {
        String firstMeeting = bundled("demon").getAsJsonObject("affinityLines")
                .getAsJsonObject(Affinity.CLOSENESS).get(Affinity.VERY_LOW).getAsString();
        assertTrue(firstMeeting.contains("刚认识") && firstMeeting.contains("客人")
                        && firstMeeting.contains("挑衅点到为止"), firstMeeting);
        assertFalse(firstMeeting.contains("很冷"), firstMeeting);
        assertFalse(firstMeeting.contains("挑衅几乎消失"), firstMeeting);
        assertFalse(firstMeeting.contains("不主动搭话"), firstMeeting);
    }

    @Test
    void permanentPersonaTextDoesNotLeakLockedLoreOrTrueNames() throws Exception {
        for (String id : PERSONAS) {
            String permanent = permanentText(bundled(id));
            List<String> forbidden = id.equals("observer")
                    ? List.of("图书馆", "馆员", "书库", "学院", "埃莉诺", "Elinor", "采药人", "学徒", "符文")
                    : List.of("薇丝佩菈", "Vespera", "托宾", "矿镇", "剥名", "联系", "契约庭", "审判", "商人", "收账", "许愿");
            for (String secret : forbidden) {
                assertFalse(permanent.contains(secret), id + " permanent persona text leaks " + secret);
            }
        }
    }

    private static JsonObject bundled(String id) throws Exception {
        try (InputStream input = LatestCompanionshipPersonaTest.class.getResourceAsStream(
                RESOURCE_ROOT + id + "/persona.json")) {
            assertNotNull(input, "missing bundled " + id + " descriptor");
            return JsonParser.parseString(new String(input.readAllBytes(), StandardCharsets.UTF_8))
                    .getAsJsonObject();
        }
    }

    private static void assertStableIdentity(JsonObject persona, String id) {
        assertEquals(1, persona.get("schemaVersion").getAsInt());
        assertEquals(id, persona.get("id").getAsString());
        assertEquals("observer".equals(id) ? "观测者" : "恶魔", persona.get("name").getAsString());
        assertEquals("observer".equals(id) ? "观测者" : "恶魔", persona.get("codename").getAsString());
        assertEquals("observer".equals(id) ? "埃莉诺·阿什韦尔" : "薇丝佩菈",
                persona.get("realName").getAsString());
        assertEquals("observer".equals(id) ? "Elinor Ashwell" : "Vespera",
                persona.get("realNameKana").getAsString());
        assertEquals("真名", persona.get("realNameFacet").getAsString());
        assertTrue(persona.has("actorKnowsBackstory")
                && persona.get("actorKnowsBackstory").getAsBoolean(), id + " enables actorKnowsBackstory");
        assertTrue(persona.getAsJsonArray("requiresMod").isEmpty());
    }

    private static List<String> chapterIds(JsonObject persona) {
        List<String> ids = new ArrayList<>();
        for (JsonElement chapter : persona.getAsJsonObject("backstory").getAsJsonArray("chapters")) {
            ids.add(chapter.getAsJsonObject().get("id").getAsString());
        }
        return ids;
    }

    private static List<String> chapterIds(String id) {
        return id.equals("observer")
                ? List.of("paper", "unnamed", "notajudge", "fire", "designation")
                : List.of("trade", "collect", "extra", "default", "trial", "free");
    }

    /** Hashes only stable authored story data; no baseline file is needed at test runtime. */
    private static String storyDigest(JsonObject persona) throws Exception {
        List<String> fields = new ArrayList<>();
        for (JsonElement element : persona.getAsJsonObject("backstory").getAsJsonArray("chapters")) {
            JsonObject chapter = element.getAsJsonObject();
            fields.add(chapter.get("id").getAsString());
            fields.add(chapter.get("title").getAsString());
            fields.add(chapter.get("text").getAsString());
            fields.add(chapter.get("recollection").getAsString());
            fields.add(chapter.get("requires").toString());
        }
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(
                String.join("\n", fields).getBytes(StandardCharsets.UTF_8));
        return HexFormat.of().formatHex(digest);
    }

    private static String chapterDigest(String id) {
        return id.equals("observer")
                ? "8bfc25fba6c0bc35dca29e6c10c3dd881c7860b66d8c80db878f69b7b37daa3a"
                : "12927c7588053b2f4dbfe1a3af4c427747b3afb184208e02f092e61a068fa63b";
    }

    private static JsonObject facetRequirements(JsonObject persona) {
        JsonObject requirements = new JsonObject();
        for (JsonElement element : persona.getAsJsonArray("facets")) {
            JsonObject facet = element.getAsJsonObject();
            requirements.add(facet.get("title").getAsString(),
                    facet.getAsJsonObject("requires").deepCopy());
        }
        return requirements;
    }

    private static JsonObject facetRequirements(String id) {
        String expected = id.equals("observer") ? """
                {
                  "记住用户的叫法": {"familiarity": 20},
                  "你的记录": {"familiarity": 35},
                  "问路": {"closeness": 30, "curiosity": 40},
                  "看出来了": {"closeness": 50, "trust": 45},
                  "不只是观察": {"closeness": 60, "trust": 55},
                  "一起去": {"closeness": 60, "curiosity": 60},
                  "真名": {"closeness": 80, "trust": 80, "familiarity": 80}
                }
                """ : """
                {
                  "熟客": {"familiarity": 25, "closeness": 20},
                  "挑刺": {"regard": 35},
                  "赌约": {"closeness": 40, "curiosity": 35},
                  "欠条": {"trust": 45},
                  "不加价的真话": {"closeness": 50, "trust": 40},
                  "看穿": {"trust": 55, "familiarity": 50},
                  "直接的谢谢": {"closeness": 65, "trust": 60},
                  "真名": {"closeness": 80, "trust": 80, "familiarity": 75}
                }
                """;
        return JsonParser.parseString(expected).getAsJsonObject();
    }

    private static void assertMediaContract(JsonObject persona, String id) {
        String expressions = id.equals("observer")
                ? "{\"idle\":\"idle\",\"smile\":\"smile\",\"downcast\":\"downcast\",\"dejected\":\"dejected\"}"
                : "{\"idle\":\"idle\",\"flustered\":\"flustered\",\"serious\":\"serious\",\"excited\":\"excited\",\"wistful\":\"wistful\"}";
        JsonObject expected = new JsonObject();
        expected.add("expressions", JsonParser.parseString(expressions));
        expected.add("loopingExpressions", JsonParser.parseString("[\"idle\"]"));
        expected.addProperty("animationDir", "animations");
        expected.addProperty("portraitDir", "portraits");
        expected.addProperty("referenceFile", "reference/prompt.wav");
        expected.addProperty("referenceText", "observer".equals(id)
                ? "你好，大概从今天起，我会陪着你完成任务，离开这里。"
                : "哟？新来的宿主？放心，我这儿的买卖从来不收钱~");
        expected.addProperty("portraitFile", "avatar.png");
        expected.addProperty("stillFile", "still.png");
        JsonObject actual = new JsonObject();
        for (String field : List.of("expressions", "loopingExpressions", "animationDir", "portraitDir",
                "referenceFile", "referenceText", "portraitFile", "stillFile")) {
            actual.add(field, persona.get(field).deepCopy());
        }
        assertEquals(expected, actual, id + " media declarations");
        assertEquals(0.63, persona.get("stillAspect").getAsDouble(), 0.0001, id + " still aspect");
    }

    private static List<String> valueLabels(JsonObject persona) {
        List<String> labels = new ArrayList<>();
        for (JsonElement value : persona.getAsJsonArray("values")) {
            String text = value.getAsString();
            labels.add(text.substring(0, text.indexOf('：')));
        }
        return labels;
    }

    private static void assertHasSituatedScene(JsonObject persona, String contextPart, String... lineParts) {
        for (JsonElement element : persona.getAsJsonArray("speechScenes")) {
            JsonObject scene = element.getAsJsonObject();
            String context = scene.get("context").getAsString();
            String line = scene.get("line").getAsString();
            assertFalse(context.isBlank(), persona.get("id").getAsString() + " scene needs a situation");
            assertFalse(line.isBlank(), persona.get("id").getAsString() + " scene needs a line");
            if (!context.contains(contextPart)) continue;
            boolean matches = true;
            for (String part : lineParts) matches &= line.contains(part);
            if (matches) return;
        }
        assertTrue(false, persona.get("id").getAsString() + " lacks a situated companion scene for " + contextPart);
    }

    private static void assertArrayContains(JsonArray values, String fragment) {
        for (JsonElement value : values) {
            if (value.getAsString().contains(fragment)) return;
        }
        assertTrue(false, "missing authored habit: " + fragment);
    }

    private static String permanentText(JsonObject source) {
        JsonObject permanent = source.deepCopy();
        permanent.remove("realName");
        permanent.remove("realNameKana");
        permanent.remove("realNameFacet");
        permanent.getAsJsonObject("backstory").remove("chapters");

        JsonArray permanentFacets = new JsonArray();
        String trueNameFacet = source.get("realNameFacet").getAsString();
        for (JsonElement element : source.getAsJsonArray("facets")) {
            JsonObject facet = element.getAsJsonObject();
            if (!trueNameFacet.equals(facet.get("title").getAsString())) permanentFacets.add(element.deepCopy());
        }
        permanent.add("facets", permanentFacets);
        return permanent.toString();
    }
}
