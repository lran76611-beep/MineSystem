package com.minesystem.chat;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import net.minecraft.network.chat.TextColor;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The channel's line-building rules, and the language entries they are rendered against.
 *
 * <p>Almost everything here is invisible in play. A notice whose name is not clickable looks like
 * every other chat line, a sentence with one more {@code %s} than it is given shows a literal
 * {@code %s}, and a name pointing at the wrong panel opens an empty page. None of those are loud
 * enough to be noticed before a player complains, which is why they are pinned here rather than
 * left to a playtest.
 */
class NoticesTest {

    private static final Path LANG = Path.of(
            "src/main/resources/assets/minesystem/lang");

    /** Every line the channel can raise, so a new one cannot be added without being checked. */
    private static List<Notices.Line> everyLine() {
        return List.of(
                Notices.questCreated("q_1", "挖矿"),
                Notices.questCompleted("q_1", "挖矿"),
                Notices.goalUnlocked("n_1", "石头时代"),
                Notices.goalUnlockedSummary(4),
                Notices.goalCompleted("n_1", "石头时代"),
                Notices.rewardGranted("铁锭 x16", Notices.Board.QUESTS, "q_1", "挖矿"),
                Notices.rewardGranted("30 经验", Notices.Board.GOALS, "n_1", "石头时代"),
                Notices.rewardRefused("铁锭 x16", "需要管理员权限", Notices.Board.QUESTS, "q_1", "挖矿"),
                Notices.cardCreated("c_1", "铁傀儡的生成条件"),
                Notices.cardUpdated("c_1", "铁傀儡的生成条件"),
                Notices.cardShown("c_1", "铁傀儡的生成条件"));
    }

    @Test
    void aNamedNoticeIsClickableAndPointsAtItsOwnPanel() {
        assertEquals("minesystempanel quests q_1", Notices.questCreated("q_1", "挖矿").command());
        assertEquals("minesystempanel quests q_1", Notices.questCompleted("q_1", "挖矿").command());
        assertEquals("minesystempanel goals n_1", Notices.goalUnlocked("n_1", "石头时代").command());
        assertEquals("minesystempanel goals n_1", Notices.goalCompleted("n_1", "石头时代").command());
        assertEquals("minesystempanel cards c_1", Notices.cardCreated("c_1", "卡").command());

        // A reward is owed by whatever paid it, so its name belongs to that thing's panel and not to
        // a fixed one: a goal's reward must not walk the player into the quest board.
        assertEquals("minesystempanel quests q_1",
                Notices.rewardGranted("x", Notices.Board.QUESTS, "q_1", "挖矿").command());
        assertEquals("minesystempanel goals n_1",
                Notices.rewardGranted("x", Notices.Board.GOALS, "n_1", "石头时代").command());

        for (Notices.Line line : everyLine()) {
            if (line.name() == null) continue;
            assertTrue(line.clickable(), "a named notice must be clickable: " + line);
        }
    }

    @Test
    void aSummaryLineNamesNothingSoItIsNotClickable() {
        // The fan of nodes is described by its count and the panel is one click away in no
        // particular direction; there is no single id to open, and a link that opened the board at
        // its default view would be pretending otherwise.
        Notices.Line summary = Notices.goalUnlockedSummary(4);
        assertFalse(summary.clickable());
        assertEquals("minesystem.notice.goalUnlockedSummary", summary.key());
        assertEquals("4", summary.detail());
    }

    @Test
    void theReasonIsPartOfTheRefusalItself() {
        // The reason is part of the sentence rather than appended somewhere else: a reward that
        // neither arrived nor explained itself is the one state the player cannot act on.
        assertEquals("铁锭 x16，需要管理员权限",
                Notices.rewardRefused("铁锭 x16", "需要管理员权限", Notices.Board.QUESTS, "q_1", "挖矿")
                        .detail());
        // No reason to give is not a dangling comma.
        assertEquals("铁锭 x16",
                Notices.rewardRefused("铁锭 x16", "", Notices.Board.QUESTS, "q_1", "挖矿").detail());
        assertEquals("铁锭 x16",
                Notices.rewardRefused("铁锭 x16", null, Notices.Board.QUESTS, "q_1", "挖矿").detail());
    }

    @Test
    void theClickActionFollowsWhetherTheServerHalfCanRelayIt() {
        // SUGGEST_COMMAND where RUN_COMMAND belongs still looks like a link and only fails on the
        // click; the wrong way round, a player without the server half gets "unknown command".
        assertEquals(ClickEvent.Action.RUN_COMMAND, Notices.actionFor(PanelLink.click(true)));
        assertEquals(ClickEvent.Action.SUGGEST_COMMAND, Notices.actionFor(PanelLink.click(false)));
    }

    @Test
    void everyLineHasAnEntryInBothLanguagesTakingTheArgumentsItIsGiven() throws IOException {
        // Checks both directions at once: a key with no entry renders as the raw key in chat, and an
        // entry with the wrong number of %s shows a literal %s or drops a value.
        for (String language : new String[]{"zh_cn.json", "en_us.json"}) {
            JsonObject entries = JsonParser.parseString(
                    Files.readString(LANG.resolve(language), StandardCharsets.UTF_8)).getAsJsonObject();
            for (Notices.Line line : everyLine()) {
                assertTrue(entries.has(line.key()),
                        language + " is missing " + line.key());
                int placeholders = occurrences(entries.get(line.key()).getAsString());
                assertEquals(Notices.argsOf(line).length, placeholders,
                        language + " takes " + placeholders + " arguments, the line gives "
                                + Notices.argsOf(line).length + ": " + line.key());
            }
        }
    }

    @Test
    void noNoticeEntryIsLeftOverFromARemovedLine() throws IOException {
        // The other half of the same check: an entry nothing raises is a line that was deleted and
        // whose wording stayed behind, and it is the kind of thing that only grows.
        Set<String> used = new LinkedHashSet<>();
        for (Notices.Line line : everyLine()) used.add(line.key());
        // Used by the rendering rather than by a line, so they are named here instead.
        used.add("minesystem.notice.clickOpen");
        used.add("minesystem.notice.clickFill");
        used.add("minesystem.notice.untitled");

        List<String> orphans = new ArrayList<>();
        for (String language : new String[]{"zh_cn.json", "en_us.json"}) {
            JsonObject entries = JsonParser.parseString(
                    Files.readString(LANG.resolve(language), StandardCharsets.UTF_8)).getAsJsonObject();
            for (String key : entries.keySet()) {
                if (key.startsWith("minesystem.notice.") && !used.contains(key)) {
                    orphans.add(language + ": " + key);
                }
            }
        }
        assertTrue(orphans.isEmpty(), "notice entries nothing raises: " + orphans);
    }

    @Test
    void aClickableNameIsDrawnAsALink() {
        // Colour, underline and a click handler are the three things that say "you can press me".
        // The line renders whether or not any of them is set, which is why each is asserted: a
        // name in the same colour as the sentence around it is a link the player has to guess at.
        Component name = Notices.nameOf(Notices.questCreated("q_1", "挖矿"));
        Style style = name.getStyle();
        assertEquals(TextColor.fromLegacyFormat(ChatFormatting.GREEN), style.getColor());
        assertTrue(style.isUnderlined(), "a link is underlined");
        assertFalse(style.isBold(),
                "and not bold: at this size, inside a chat, a bold word reads as shouting: " + style);
        assertNotNull(style.getClickEvent(), "a clickable name carries a click");
        assertEquals("挖矿", name.getString(), "the colour must not replace the name");
    }

    @Test
    void aNameWithNowhereToGoIsDrawnPlain() {
        // A blank title is the one case with nothing to point at. Painting it green would promise
        // a page that the click cannot open.
        Component name = Notices.nameOf(Notices.cardCreated("c_1", "   "));
        assertNull(name.getStyle().getColor());
        assertFalse(name.getStyle().isUnderlined());
        assertNull(name.getStyle().getClickEvent());
    }

    @Test
    void qualifiedGoalNoticesKeepTheExactLineAndQuotedNode() {
        String set = "Imported route";
        String node = "node \"one\"";
        String command = PanelLink.command(PanelLink.GOALS, node, set);
        assertEquals(command, Notices.goalUnlocked(set, node, "Unlocked").command());
        assertEquals(command, Notices.goalCompleted(set, node, "Completed").command());
        assertEquals(command, Notices.rewardRefused("XP", "refused", Notices.Board.GOALS,
                node, "Goal", set).command());
        assertEquals(command, Notices.rewardGranted("XP", Notices.Board.GOALS,
                node, "Goal", set).command());
    }

    @Test
    void backgroundNoticesStayOutOfVanillaChatByDefault() throws IOException {
        assertFalse(com.minesystem.config.AisysConfig.NOTIFY_CHAT.getDefault());
        assertFalse(com.minesystem.config.AisysConfig.NOTICE_ALSO_CHAT.getDefault());
        String noticesSrc = Files.readString(Path.of("src/main/java/com/minesystem/chat/Notices.java"), StandardCharsets.UTF_8);
        assertTrue(noticesSrc.contains("if (!AisysConfig.NOTICE_ALSO_CHAT.get()) return;"));
        String planningSrc = Files.readString(Path.of("src/main/java/com/minesystem/goals/PackPlanningController.java"), StandardCharsets.UTF_8);
        assertFalse(planningSrc.contains("mc.player.sendSystemMessage("));
        String loopSrc = Files.readString(Path.of("src/main/java/com/minesystem/agent/AgentLoop.java"), StandardCharsets.UTF_8);
        assertFalse(loopSrc.contains("mc.player.sendSystemMessage("));
        String mirrorSrc = Files.readString(Path.of("src/main/java/com/minesystem/client/ClientQuestMirror.java"), StandardCharsets.UTF_8);
        assertFalse(mirrorSrc.contains("tell(CompanionTag.prefix()"));
        String batchSrc = Files.readString(Path.of("src/main/java/com/minesystem/client/CompletionBatch.java"), StandardCharsets.UTF_8);
        assertTrue(batchSrc.contains("if (!NoticeFeed.alsoChat()) return;"));
    }

    @Test
    void chatTitleUsesCodenameUntilRealNameUnlocks() throws IOException {
        com.minesystem.persona.Persona persona = new com.minesystem.persona.Persona();
        persona.codename = "观测者";
        persona.name = "系统观测者";
        persona.realName = "林见月";
        persona.realNameFacet = "真名揭晓";
        com.minesystem.persona.Persona.Facet facet = new com.minesystem.persona.Persona.Facet();
        facet.title = "真名揭晓";
        facet.requires = java.util.Map.of("trust", 60);
        persona.facets = java.util.List.of(facet);

        assertEquals("观测者", com.minesystem.client.ui.AisysChatUi.personaTitle(persona, java.util.Map.of("trust", 20)));
        assertEquals("林见月", com.minesystem.client.ui.AisysChatUi.personaTitle(persona, java.util.Map.of("trust", 80)));
        assertEquals("AI 系统", com.minesystem.client.ui.AisysChatUi.personaTitle(null, java.util.Map.of()));

        String chatHtml = Files.readString(Path.of("src/main/resources/assets/apricityui/apricity/screens/chat.html"), StandardCharsets.UTF_8);
        assertTrue(chatHtml.contains("id=\"chatTitle\""));
    }

    /** How many {@code %s} a translated sentence expects. */
    private static int occurrences(String sentence) {
        int found = 0;
        for (int at = sentence.indexOf("%s"); at >= 0; at = sentence.indexOf("%s", at + 2)) {
            found++;
        }
        return found;
    }
}
