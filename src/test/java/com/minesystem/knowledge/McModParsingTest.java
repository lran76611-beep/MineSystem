package com.minesystem.knowledge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Method;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * The shapes MC百科 actually serves, pinned from real pages.
 *
 * <p>The tool reads HTML, so a site change breaks it silently — the failure mode is not an
 * exception but a card built from nothing. These fixtures are trimmed copies of the real
 * markup, and they exist because the previous code never opened a page at all: it
 * searched, returned links, and the model answered from the snippet.
 *
 * <p>The fixtures are the only thing duplicated here. The patterns and the parsing come from
 * {@link McModTool} itself, because this file used to carry its own copies of the regular
 * expressions and read the groups it expected rather than the ones the tool declared. Both
 * agreed on the fixture and disagreed with each other: {@code TYPE_LINK} was matched here with
 * {@code group(1)}/{@code group(2)} while the tool read {@code group(3)} and threw
 * {@code IndexOutOfBoundsException} on every call, so the whole {@code mod=} route was dead
 * while these tests stayed green.
 */
class McModParsingTest {

    /** A mod page's type navigation, abbreviated from /class/5214.html. */
    private static final String CLASS_PAGE = """
            <div class="common-item-mold-list">
            <a href="/item/list/5214-1.html" ><span>物品/方块</span>新加入或进行了重写的物品(Item)与方块(Block)。(311条)</a>
            <a href="/item/list/5214-4.html" ><span>生物/实体</span>新加入或进行了重写的实体(Entity)。(47条)</a>
            <a href="/item/list/5214-6.html" ><span>BUFF/DEBUFF</span>新加入或进行了重写的状态效果(Effect)。(12条)</a>
            <a href="/item/list/5214-8.html" ><span>自然生成</span>新加入或进行了重写的结构(Structure)、地物(Feature)、拼图(Jigsaw)。(15条)</a>
            </div>
            """;

    /** A content list, abbreviated from /item/list/5214-4.html. */
    private static final String LIST_PAGE = """
            <tbody ><tr><th class="item-list-type-left">生物</th><td class="item-list-type-right"><ul>
            <li><span><a href="/item/537515.html" data-edit="4" data-en="Endermaptera" target="_blank">末影甲虫</a></span></li>
            <li><span><a href="/item/709047.html" data-edit="6" data-en="Deepling" target="_blank">渊灵</a></span></li>
            <li><span><a href="/item/709047.html" data-edit="6" data-en="Deepling" target="_blank">渊灵</a></span></li>
            </ul></td></tr></tbody>
            """;

    /** A search response's result head, abbreviated from search.mcmod.cn. */
    private static final String SEARCH_HEAD = """
            <div class="head">
              <a class="category" href="https://www.mcmod.cn/class/category/3-1.html"></a>
              <a href="https://www.mcmod.cn/item/537516.html">焰魔 (Ignis) - 灾变 (L_Ender 's Cataclysm)</a>
            </div><div class="body">BOSS，烈焰之主宰</div>
            """;

    @Test
    void aModPageYieldsItsContentTypesWithCounts() {
        // Read from the page rather than hardcoded, so a type the site adds still appears
        // and one it renumbers does not break the tool.
        List<McModTool.ContentType> types = McModTool.contentTypes(CLASS_PAGE);

        assertEquals(4, types.size());
        // The number comes from the href and is what the next call passes back as 'type'.
        assertEquals(1, types.get(0).type());
        assertEquals(4, types.get(1).type());
        // The label carries the count, which is what the model uses to choose a type.
        assertTrue(types.get(1).label().contains("生物/实体"), types.get(1).label());
        assertTrue(types.get(1).label().contains("47"), types.get(1).label());
    }

    @Test
    void aContentListYieldsEntryIdsAndNames() {
        List<McModTool.Entry> entries = McModTool.contentEntries(LIST_PAGE);

        // The duplicate row in the fixture is collapsed: the same page twice would read as
        // two different entries.
        assertEquals(2, entries.size());
        assertEquals(537515, entries.get(0).pageId());
        assertEquals("末影甲虫", entries.get(0).name());
        // The id is what makes the page readable next, so it must survive.
        assertEquals(709047, entries.get(1).pageId());
        assertEquals("渊灵", entries.get(1).name());
    }

    @Test
    void aSearchHitYieldsItsItemPageId() {
        // The id out of the hit link is what the tool opens automatically.
        assertEquals(537516, McModTool.pageIdIn("https://www.mcmod.cn/item/537516.html"));
        // A link to anything else has no page to open, and must not be read as id 0.
        assertEquals(0, McModTool.pageIdIn("https://www.mcmod.cn/class/5214.html"));
    }

    @Test
    void aSearchHitIsNamedByItsLastLabelledLink() {
        // The first anchor is the category badge with empty text; taking it would name
        // every hit "(  )".
        String[] labelled = McModTool.labelledLink(SEARCH_HEAD);

        assertTrue(labelled[0].startsWith("焰魔"), labelled[0]);
        assertTrue(labelled[1].contains("/item/537516.html"), labelled[1]);
    }

    @Test
    void theBestMatchPrefersTheHitCoveringMoreQueryWords() throws Exception {
        // Opening the first hit blindly picks the wrong candidate on a two-word query,
        // which is what produced cards full of spawn eggs and addons.
        List<String> titles = List.of(
                "Cataclysm: Ignis Soulfires",              // an addon, first in the loose result
                "焰魔 刷怪蛋 (Ignis Spawn Egg)",             // related but not it
                "焰魔 (Ignis) - 灾变 (L_Ender 's Cataclysm)");
        List<Integer> ids = List.of(23486, 650703, 537516);

        Method bestMatch = McModTool.class.getDeclaredMethod(
                "bestMatch", String.class, List.class, List.class);
        bestMatch.setAccessible(true);

        assertEquals(2, (int) (Integer) bestMatch.invoke(null, "灾变 焰魔", titles, ids),
                "the hit matching both words must win");
        assertEquals(1, (int) (Integer) bestMatch.invoke(null, "焰魔", titles, ids),
                "on a single word, the first hit containing it wins");
    }

    @Test
    void anUnreadableHitIsSkippedRatherThanChosen() throws Exception {
        // A hit with no page id cannot be opened, so the caller is told instead of being
        // handed a selection that then fails.
        List<String> titles = List.of("有页面", "没页面");
        List<Integer> ids = List.of(0, 0);
        Method bestMatch = McModTool.class.getDeclaredMethod(
                "bestMatch", String.class, List.class, List.class);
        bestMatch.setAccessible(true);
        assertEquals(-1, (int) (Integer) bestMatch.invoke(null, "有页面", titles, ids));
    }
}
