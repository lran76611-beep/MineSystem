package com.minesystem.knowledge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The model authoring a card, against a fixed field template.
 *
 * <p>Free-form sections were tried first and lost information: the model omitted whatever it
 * had not found, which is exactly the field the player wanted. Now the kind decides the
 * fields, and the tool guarantees all of them exist — with an explicit "暂无信息" standing
 * in for a gap, so a card never reads as a definite absence when the truth is that nobody
 * found out.
 */
class MakeCardToolTest {

    private static JsonObject args(String json) {
        return JsonParser.parseString(json).getAsJsonObject();
    }

    private static String run(Path dir, JsonObject args) {
        CardStore.init(dir.toFile());
        if (!args.has("mods")) {
            JsonArray mods = new JsonArray();
            mods.add("Minecraft");
            args.add("mods", mods);
        }
        return new Cards.Make().execute(args);
    }

    private static String run(Path dir, String json) {
        return run(dir, args(json));
    }

    private static List<String> headings(KnowledgeCard card) {
        List<String> out = new ArrayList<>();
        for (KnowledgeCard.Section section : card.sections) out.add(section.heading);
        return out;
    }

    private static String valueOf(KnowledgeCard card, String heading) {
        for (KnowledgeCard.Section section : card.sections) {
            if (heading.equals(section.heading)) return section.text;
        }
        return null;
    }

    @Test
    void aMobCardHasEveryMobFieldInOrder(@TempDir Path dir) {
        String result = run(dir, """
                {"kind":"mob","title":"焰魔",
                 "summary":"靠规避与抓后摇",
                 "icon":"minecraft:blaze_powder",
                 "fields":[
                   {"key":"spawn","value":"下界锻造厂"},
                   {"key":"combat","value":"避开正面，抓攻击后的硬直"}
                 ]}""");

        assertTrue(result.contains("Card created"), result);
        KnowledgeCard card = CardStore.search("焰魔").get(0);
        assertEquals("mob", card.kind);
        assertEquals("靠规避与抓后摇", card.summary);

        // All five fields, in the template's order — not just the two supplied.
        assertEquals(List.of("出现地点", "生命与伤害", "掉落物", "打法", "注意事项"), headings(card));
        assertEquals("下界锻造厂", valueOf(card, "出现地点"));
        assertEquals("避开正面，抓攻击后的硬直", valueOf(card, "打法"));
        assertEquals(Cards.UNKNOWN, valueOf(card, "掉落物"), "a gap must be stated, not hidden");
    }

    @Test
    void everyKindProducesItsCompleteFieldSet(@TempDir Path dir) {
        // The invariant that free-form sections lacked: however little the model supplies,
        // the card's shape is the kind's shape.
        for (String kind : List.of("item", "mob", "structure", "event",
                "enchantment", "potion", "mechanic")) {
            JsonObject args = new JsonObject();
            args.addProperty("kind", kind);
            args.addProperty("title", "测试-" + kind);
            args.add("fields", new JsonArray());
            assertTrue(run(dir, args).contains("Card created"), kind);

            KnowledgeCard card = CardStore.search("测试-" + kind).get(0);
            assertFalse(card.sections.isEmpty(), kind + " produced no fields");
            for (KnowledgeCard.Section section : card.sections) {
                assertFalse(section.text.isBlank(),
                        kind + " / " + section.heading + " is blank; it must say " + Cards.UNKNOWN);
            }
        }
    }

    @Test
    void aLabelMayBeUsedInsteadOfTheKey(@TempDir Path dir) {
        // The description names both, so a model may answer with the Chinese heading.
        run(dir, """
                {"kind":"item","title":"钻石镐",
                 "fields":[{"key":"获取方式","value":"3 钻石 + 2 木棍"}]}""");
        KnowledgeCard card = CardStore.search("钻石镐").get(0);
        assertEquals("3 钻石 + 2 木棍", valueOf(card, "获取方式"));
    }

    @Test
    void anExtraFieldIsKeptRatherThanDropped(@TempDir Path dir) {
        // A useful fact the template did not anticipate is better kept than silently lost.
        run(dir, """
                {"kind":"mechanic","title":"红石中继器",
                 "fields":[{"key":"what","value":"放大信号"},{"key":"延迟档位","value":"1-4 档"}]}""");
        KnowledgeCard card = CardStore.search("红石中继器").get(0);
        assertEquals("1-4 档", valueOf(card, "延迟档位"));
        assertTrue(headings(card).containsAll(List.of("是什么", "怎么用", "规则与限制")));
    }

    @Test
    void refusesAMissingOrUnknownKind(@TempDir Path dir) {
        assertTrue(run(dir, "{\"title\":\"x\",\"fields\":[]}").startsWith("Error"));
        String bad = run(dir, "{\"kind\":\"burger\",\"title\":\"x\",\"fields\":[]}");
        assertTrue(bad.startsWith("Error"), bad);
        // The error must name what is allowed, or the model cannot correct itself.
        for (String kind : List.of("item", "mob", "structure", "event",
                "enchantment", "potion", "mechanic")) {
            assertTrue(bad.contains(kind), "error should list '" + kind + "': " + bad);
        }
    }

    @Test
    void refusesACardWithNoTitle(@TempDir Path dir) {
        assertTrue(run(dir, "{\"kind\":\"item\",\"fields\":[]}").startsWith("Error"));
    }

    @Test
    void aRecipeIsStoredAsAMechanicCard(@TempDir Path dir) {
        // Verbatim from a real call that was refused: asked how to craft a ritual hammer's
        // scroll, the model named the kind 'recipe'. The fact is a mechanic and the model's own
        // title said so ("撰写机制"), so the alias is accepted instead of spending another round.
        String result = run(dir, """
                {"kind":"recipe","title":"幽冥锤卷轴撰写机制",
                 "icon":"irons_spellbooks:scroll",
                 "fields":[{"key":"how","value":"在卷轴撰写台里放纸、绿宝石和对应等级墨水"}]}""");

        assertTrue(result.contains("Card created"), result);
        KnowledgeCard card = CardStore.search("幽冥锤卷轴").get(0);
        assertEquals("mechanic", card.kind);
        // The supplied value still lands, on the aliased kind's own field.
        assertEquals("在卷轴撰写台里放纸、绿宝石和对应等级墨水", valueOf(card, "怎么用"));
    }

    @Test
    void absurdSizesAreClippedRatherThanStored(@TempDir Path dir) {
        JsonArray fields = new JsonArray();
        for (int i = 0; i < 40; i++) {
            JsonObject f = new JsonObject();
            f.addProperty("key", "extra" + i);
            f.addProperty("value", "内容".repeat(800));
            fields.add(f);
        }
        JsonObject args = new JsonObject();
        args.addProperty("kind", "mechanic");
        args.addProperty("title", "超长".repeat(100));
        args.add("fields", fields);

        assertTrue(run(dir, args).contains("Card created"));
        KnowledgeCard card = CardStore.search("超长").get(0);
        assertTrue(card.title.length() <= 61, "title was " + card.title.length());
        assertTrue(card.sections.size() <= 12, "fields were " + card.sections.size());
        for (KnowledgeCard.Section section : card.sections) {
            assertTrue(section.text.length() <= 1201, "value was " + section.text.length());
        }
    }

    @Test
    void theCurateNoteForbidsUnsupportedContentButRequiresTheField() {
        String note = Cards.curateNote(30);
        assertTrue(note.contains("make_card"), note);
        assertTrue(note.contains("support"), "sourcing must be stated: " + note);
        assertTrue(note.contains("candidates"), "it must say a result list is candidates: " + note);
        assertTrue(note.contains(Cards.UNKNOWN),
                "it must say a gap is filled with " + Cards.UNKNOWN + " rather than invented: " + note);
        assertTrue(note.contains("30"), "it should name how much material there is: " + note);
    }
}
