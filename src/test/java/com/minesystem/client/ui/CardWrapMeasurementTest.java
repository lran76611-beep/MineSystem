package com.minesystem.client.ui;

import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sighs.apricityui.element.Body;
import com.sighs.apricityui.element.Head;
import com.sighs.apricityui.element.Html;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import com.sighs.apricityui.layout.Size;
import com.sighs.apricityui.parser.CSS;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * How AUI sizes a card's text, and what the card rules therefore have to declare.
 *
 * <p>Two behaviours were measured, and both caused a real overflow:
 * <ol>
 *   <li><b>Text wraps only against a definite width anywhere up the chain.</b> With no
 *       width, a card's URL or mod-tag line — no break opportunity — measured 1920px and
 *       painted far outside the card. A replayed card is built during {@code init()},
 *       before the first layout commit, when the message pane still measures zero, so a
 *       width measured in Java is skipped entirely. Hence the card's width is a CSS
 *       percentage, which resolves whenever layout happens.
 *   <li><b>Flex does not shrink a child to its row.</b> The title is in a flex row, but
 *       {@code flex: 1 1 auto} left it measuring 679px inside a 336px card, so it needs an
 *       explicit width.
 * </ol>
 */
class CardWrapMeasurementTest {

    private static final String LONG_RUN =
            "矿物词典: supplementaries:flower_box_plantable, quark:seed_pouch_holdable, "
                    + "create:pulpifiable, aether:treat_as_aether_item, aether:accessory_slots";

    private static Document documentWith(String css) {
        Document document = new Document("test://card-wrap", false);
        document.documentElement = new Html(document);
        document.head = new Head(document);
        document.body = new Body(document);
        document.documentElement.appendChild(document.head);
        document.documentElement.appendChild(document.body);

        Map<String, Map<String, CSS.Declaration>> cache = new LinkedHashMap<>();
        CSS.readCSS(css, cache, "test://card-wrap.css");
        document.CSSCache.putAll(cache);
        document.rebuildSelectorIndex();
        return document;
    }

    private static Element div(Document d, String cls, String text) {
        Element e = new Element(d, "div");
        if (cls != null) e.setAttribute("class", cls);
        if (text != null) e.setTextContent(text);
        return e;
    }

    /** Adds a card whose body holds one unbreakable line, inside a 400px pane. */
    private static Element cardWithLongLine(Document d) {
        Element messages = div(d, "messages", null);
        d.body.appendChild(messages);

        Element card = div(d, "msg card", null);
        Element body = div(d, "card-body", null);
        Element section = div(d, "card-section", null);
        Element ul = new Element(d, "ul");
        Element li = new Element(d, "li");
        li.setTextContent(LONG_RUN);
        ul.appendChild(li);
        section.appendChild(ul);
        body.appendChild(section);
        card.appendChild(body);
        messages.appendChild(card);
        return li;
    }

    @Test
    void withNoDefiniteWidthTheLineMeasuresFarBeyondTheCard() {
        // This is the failure that was visible: nothing in the chain constrained the
        // line, so it laid out at its natural width and drew out of the frame. It is the
        // state a replayed card is built in — the pane has no resolved width yet.
        Document d = documentWith("""
                .messages { }
                .msg.card { padding: 0; }
                .card-body { padding: 0 10px 8px 10px; }
                .card-section li { white-space: normal; word-break: break-all; }
                """);
        Element li = cardWithLongLine(d);

        assertTrue(Size.natural(li).width() > 400,
                "precondition: an unconstrained line must measure wider than the pane "
                        + "(measured " + Size.natural(li).width() + ")");
    }

    @Test
    void everyRowOfALongResultStaysInsideTheCard() {
        // The case the default cap hides: a 30-result search. Rows are the real shape --
        // a title, a URL and a mod-tag list with no break opportunity -- and each must be
        // held inside the card, not just the first few.
        Document d = documentWith(CARD_RULES);
        Element messages = div(d, "messages", null);
        d.body.appendChild(messages);
        Element card = div(d, "msg card", null);
        Element body = div(d, "card-body", null);
        Element section = div(d, "card-section", null);
        Element ul = new Element(d, "ul");
        for (int i = 0; i < 30; i++) {
            Element li = new Element(d, "li");
            li.setTextContent("- 物品 " + i + " (Something Sapling) - [AE] 天境 (The Aether ) "
                    + "https://www.mcmod.cn/item/" + (217900 + i) + ".html 注册名: aether_legacy:"
                    + "some_sapling_" + i + " 矿物词典: minecraft:saplings, create:pulpifiable, "
                    + "alexsmobs:elephant_foodstuffs");
            ul.appendChild(li);
        }
        section.appendChild(ul);
        body.appendChild(section);
        card.appendChild(body);
        messages.appendChild(card);

        double cardWidth = Size.natural(card).width();
        assertTrue(cardWidth > 300 && cardWidth < 360,
                "precondition: the card is the expected width (measured " + cardWidth + ")");

        // No row may be wider than the card's content box. This is the assertion the
        // earlier pixel fix could not make, because the rows were not laid out at all
        // when the width was measured.
        for (Element li : ul.getChildren()) {
            double w = Size.natural(li).width();
            assertTrue(w <= cardWidth,
                    "row overflowed the card: " + w + " > " + cardWidth + " in " + li.getTextContent());
        }

        // All 30 rows contribute height, so the card is tall rather than clipped.
        double cardHeight = Size.natural(card).height();
        assertTrue(cardHeight > 30 * 20,
                "30 wrapped rows must all be laid out, not clipped (card height " + cardHeight + ")");
    }

    private static final String CARD_RULES = """
            .messages { width: 400px; }
            .msg.card { width: 84%; padding: 0; box-sizing: border-box; }
            .card-body { display: block; padding: 0 10px 14px 10px; }
            .card-section { width: 100%; box-sizing: border-box; }
            .card-section ul { width: 100%; box-sizing: border-box; padding-left: 14px; }
            .card-section li { width: 100%; box-sizing: border-box;
                               white-space: normal; word-break: break-all; line-height: 1.45; }
            """;

    @Test
    void theCardBodyKeepsAbottomInsetSoTextDoesNotTouchTheEdge() {
        // The visual complaint: the last wrapped line sat on the card's lower border.
        // A wrapped line's descenders fall below its baseline, so the bottom inset has to
        // exceed the side padding, which is what the side values alone did not do.
        Document d = documentWith("""
                .msg.card { padding: 0; }
                .card-body { display: block; padding: 0 10px 14px 10px; }
                """);
        Element card = div(d, "msg card", null);
        Element body = div(d, "card-body", null);
        card.appendChild(body);
        d.body.appendChild(card);

        com.sighs.apricityui.layout.Box box = com.sighs.apricityui.layout.Box.of(body);
        assertTrue(box.getPaddingBottom() > box.getPaddingLeft(),
                "the bottom inset must exceed the sides (bottom " + box.getPaddingBottom()
                        + " vs left " + box.getPaddingLeft() + ")");
    }

    @Test
    void aPercentageCardWidthConstrainsTheTextAndWrapsIt() {
        // The fix: the width is a percentage so it needs no measurement, and therefore
        // applies even to a card built before the first layout commit.
        Document d = documentWith("""
                .messages { width: 400px; }
                .msg.card { width: 84%; padding: 0; box-sizing: border-box; }
                .card-body { padding: 0 10px 8px 10px; }
                .card-section li { width: 100%; box-sizing: border-box;
                                   white-space: normal; word-break: break-all; }
                """);
        Element li = cardWithLongLine(d);

        double width = Size.natural(li).width();
        assertTrue(width <= 336, "the line must be held to the card's width (was " + width + ")");
        assertTrue(Size.natural(li).height() > 20,
                "and the text must wrap onto several lines rather than be clipped "
                        + "(height " + Size.natural(li).height() + ")");
    }

    @Test
    void aTitleInAFlexRowNeedsItsOwnWidth() {
        // flex: 1 1 auto does not shrink the title to the row in AUI, so without an
        // explicit width a long title overflows the card.
        Document d = documentWith("""
                .messages { width: 400px; }
                .msg.card { width: 84%; padding: 0; box-sizing: border-box; }
                .card-head { display: flex; flex-direction: row; gap: 6px;
                             padding: 6px 10px; width: 100%; box-sizing: border-box; }
                .card-hint { flex: 0 0 auto; }
                .card-title { flex: 1 1 auto; min-width: 0;
                              white-space: normal; word-break: break-all; }
                """);
        Element messages = div(d, "messages", null);
        d.body.appendChild(messages);
        Element card = div(d, "msg card", null);
        Element head = div(d, "card-head", null);
        Element title = div(d, "card-title", "MC百科：Aether sapling 天境树苗一览表与各种变种");
        head.appendChild(title);
        head.appendChild(div(d, "card-hint", "展开"));
        card.appendChild(head);
        messages.appendChild(card);

        double natural = Size.natural(title).width();
        assertTrue(natural > 336,
                "precondition: flex must fail to constrain the title (measured " + natural + ")");

        title.setInlineStyleProperty("width", "260px");
        assertTrue(Size.natural(title).width() <= 260,
                "an explicit width must hold the title in (now " + Size.natural(title).width() + ")");
        assertTrue(Size.natural(title).height() > 20, "and it must wrap, not clip");
    }
}
