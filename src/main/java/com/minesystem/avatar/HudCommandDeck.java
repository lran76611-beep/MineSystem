package com.minesystem.avatar;

import com.minesystem.AisysMod;
import com.minesystem.client.ClientGoalMirror;
import com.minesystem.client.ui.AuiDom;
import com.minesystem.goals.BaseGoal;
import com.minesystem.goals.GoalProgress;
import com.minesystem.goals.GoalRegistry;
import com.minesystem.goals.GoalSet;
import com.minesystem.state.CompanionState;
import com.minesystem.tasks.Reward;
import com.minesystem.tasks.StepText;
import com.minesystem.tasks.TaskHudProjection;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Pure layout, goal-roadmap snapshot, and DOM rendering for the 3-column Command Deck (Opus spec).
 *
 * <p>All dynamic visual states are written via inline styles ({@link AuiDom}) because AUI 1.2.7
 * evaluates CSS selectors once at document load and does not support runtime class/attr styling.
 */
final class HudCommandDeck {

    static final int RIGHT_TASK_STEP_SLOTS = 7;
    static final int RIGHT_GOAL_NODE_SLOTS = 4;
    static final int RIGHT_REWARD_SLOTS = 3;

    private static final String GOLD_HEX = "#f2d16b";
    private static final String AMBER_HEX = "#e8b65a";
    private static final String SKY_HEX = "#9db8e6";
    private static final String DARK_INK = "#2f2b33";

    private HudCommandDeck() {
    }

    /** Responsive State A & State B geometry (Opus §1 & §3.1). */
    record DeckMetrics(
            double vw,
            double vh,
            double rem,
            double kB,
            int inset,
            boolean compactVh,
            int wA,
            int hAMax,
            int wD,
            int hD,
            int gap,
            int x0,
            int y0,
            int leftW,
            int centerW,
            int rightW,
            int xL,
            int xC,
            int xR
    ) {
        static DeckMetrics compute(double vw, double vh) {
            double safeVw = vw > 0 ? vw : 1280.0;
            double safeVh = vh > 0 ? vh : 720.0;
            double rem = clamp(8.0, roundHalf(9.0 * safeVh / 720.0), 12.0);
            double kB = clamp(0.85, Math.min(safeVw / 1280.0, safeVh / 720.0), 1.25);
            int inset = (int) clamp(8.0, Math.round(safeVh / 60.0), 18.0);
            boolean compactVh = safeVh < 600.0;
            int wA = (int) clamp(180.0, Math.round(0.165 * safeVw), 240.0);
            int hAMax = (int) Math.round(0.66 * safeVh);
            int wD = safeVw > 0 && safeVw < 854.0
                    ? (int) Math.max(100.0, safeVw - 16.0)
                    : (int) clamp(760.0, Math.round(0.89 * safeVw), 1720.0);
            int hD = safeVh > 0 && safeVh < 475.0
                    ? (int) Math.max(100.0, safeVh - 16.0)
                    : (int) clamp(380.0, Math.round(0.80 * safeVh), 880.0);
            int gap = (int) clamp(10.0, Math.round(0.0117 * safeVw), 18.0);
            int x0 = (int) Math.round((safeVw - wD) / 2.0);
            int y0 = (int) Math.round((safeVh - hD) / 2.0);
            int u = wD - 2 * gap;
            int leftW = (int) Math.round(0.31 * u);
            int centerW = (int) Math.round(0.36 * u);
            int rightW = u - leftW - centerW;
            int xL = x0;
            int xC = x0 + leftW + gap;
            int xR = xC + centerW + gap;
            return new DeckMetrics(safeVw, safeVh, rem, kB, inset, compactVh,
                    wA, hAMax, wD, hD, gap, x0, y0, leftW, centerW, rightW, xL, xC, xR);
        }

        double fs(double basePx) {
            return roundHalf(basePx * kB);
        }
    }

    enum NodeState { DONE, CURRENT, NEXT }

    record RoadmapNode(String id, String title, NodeState state, boolean unlocked) { }

    record GoalSnapshot(
            boolean active,
            String setId,
            String setTitle,
            String chapterTitle,
            String goalId,
            String goalTitle,
            String goalDesc,
            int doneCount,
            int totalCount,
            List<String> rewards,
            List<RoadmapNode> roadmap,
            boolean hasNextGoal
    ) {
        static final GoalSnapshot EMPTY = new GoalSnapshot(
                false, "", "", "", "", "", "", 0, 0, List.of(), List.of(), false);

        static GoalSnapshot current() {
            try {
                CompanionState state = AisysMod.companion() == null ? null : AisysMod.companion().state();
                GoalProgress raw = state == null ? null : state.goals();
                String setId = raw == null || raw.goalSetId == null ? "" : raw.goalSetId;
                GoalSet set = setId.isBlank() ? null : GoalRegistry.find(setId);
                if (set == null) return EMPTY;
                GoalProgress progress = ClientGoalMirror.viewProgress(setId, state);
                return from(set, progress);
            } catch (Throwable unavailable) {
                return EMPTY;
            }
        }

        static GoalSnapshot from(GoalSet set, GoalProgress progress) {
            if (set == null || set.nodes == null || set.nodes.isEmpty() || progress == null) return EMPTY;
            List<BaseGoal> considered = new ArrayList<>();
            int done = 0;
            for (BaseGoal g : set.nodes) {
                if (g == null) continue;
                if (g.branch != null && !g.branch.isBlank()) {
                    String chosen = progress.chosenBranches.get(g.branch);
                    if (chosen != null && !chosen.equals(g.id)) continue;
                }
                considered.add(g);
                if (progress.isCompleted(g.id)) done++;
            }
            if (considered.isEmpty()) return EMPTY;

            List<BaseGoal> available = progress.available(set);
            Set<String> availableIds = new HashSet<>();
            for (BaseGoal g : available) {
                if (g != null && g.id != null) availableIds.add(g.id);
            }

            BaseGoal activeGoal = null;
            if (progress.routeGoalId != null && !progress.routeGoalId.isBlank()) {
                activeGoal = set.node(progress.routeGoalId);
            }
            if ((activeGoal == null || progress.isCompleted(activeGoal.id)) && !available.isEmpty()) {
                activeGoal = available.get(0);
            }
            if (activeGoal == null) {
                activeGoal = considered.get(considered.size() - 1);
            }

            String chapterTitle = "";
            if (activeGoal.chapter != null && !activeGoal.chapter.isBlank()) {
                GoalSet.Chapter ch = set.chapter(activeGoal.chapter);
                chapterTitle = ch != null && ch.title != null && !ch.title.isBlank()
                        ? ch.title : activeGoal.chapter;
            }

            List<String> rewardTexts = new ArrayList<>();
            if (activeGoal.rewards != null) {
                for (Reward reward : activeGoal.rewards) {
                    if (reward == null) continue;
                    String desc = reward.describe();
                    if (desc != null && !desc.isBlank()) rewardTexts.add(desc);
                    if (rewardTexts.size() >= RIGHT_REWARD_SLOTS) break;
                }
            }

            int activeIdx = 0;
            for (int i = 0; i < considered.size(); i++) {
                if (considered.get(i).id.equals(activeGoal.id)) {
                    activeIdx = i;
                    break;
                }
            }
            int n = considered.size();
            int start = Math.max(0, Math.min(n - RIGHT_GOAL_NODE_SLOTS, activeIdx - 1));
            int end = Math.min(n, start + RIGHT_GOAL_NODE_SLOTS);
            List<RoadmapNode> roadmap = new ArrayList<>(end - start);
            for (int i = start; i < end; i++) {
                BaseGoal node = considered.get(i);
                NodeState state = progress.isCompleted(node.id) ? NodeState.DONE
                        : node.id.equals(activeGoal.id) ? NodeState.CURRENT : NodeState.NEXT;
                boolean unlocked = state != NodeState.NEXT || availableIds.contains(node.id);
                roadmap.add(new RoadmapNode(safe(node.id), safe(node.title), state, unlocked));
            }
            boolean hasNext = activeIdx + 1 < n;
            return new GoalSnapshot(
                    true,
                    safe(set.id),
                    safe(set.title),
                    safe(chapterTitle),
                    safe(activeGoal.id),
                    safe(activeGoal.title),
                    safe(activeGoal.desc),
                    done,
                    considered.size(),
                    List.copyOf(rewardTexts),
                    List.copyOf(roadmap),
                    hasNext
            );
        }
    }

    /**
     * Opus §2.3 CJK/ASCII line-budget text clamping.
     * Counts ASCII codepoints as 0.55 char units and non-ASCII as 1.0 char unit.
     */
    static String clampLines(String text, double widthPx, double fontPx, int maxLines) {
        if (text == null || text.isEmpty()) return "";
        String flat = text.replace('\r', ' ').replace('\n', ' ').strip();
        if (flat.isEmpty()) return "";
        double cpl = Math.max(1.0, Math.floor(Math.max(1.0, widthPx) / Math.max(1.0, fontPx)));
        double budget = cpl * Math.max(1, maxLines);
        double total = 0.0;
        for (int i = 0; i < flat.length(); ) {
            int cp = flat.codePointAt(i);
            i += Character.charCount(cp);
            total += cp < 128 ? 0.55 : 1.0;
        }
        if (total <= budget + 1e-6) return flat;

        double target = Math.max(0.0, budget - 1.0);
        double used = 0.0;
        int cut = 0;
        while (cut < flat.length()) {
            int cp = flat.codePointAt(cut);
            double w = cp < 128 ? 0.55 : 1.0;
            if (used + w > target + 1e-6) break;
            used += w;
            cut += Character.charCount(cp);
        }
        return flat.substring(0, cut).stripTrailing() + "…";
    }

    /** Renders State A corner Goal gauge (#pinGoal). */
    static void renderCornerGoal(Document doc, GoalSnapshot goal, double innerWidth) {
        Element box = AuiDom.byId(doc, "pinGoal");
        if (box == null) return;
        GoalSnapshot g = goal == null ? GoalSnapshot.EMPTY : goal;
        boolean active = g.active();
        HudPalette pal = HudPalette.current();

        inline(box, "background", pal.glass2);
        inline(box, "border", "1px solid " + pal.hairSoft);
        inline(box, "border-left", "2px solid " + (active ? pal.amber : pal.hairSoft));
        inline(box, "border-radius", "10px");
        inline(box, "box-shadow", "none");

        Element head = AuiDom.byId(doc, "pinGoalRow1");
        inline(head, "display", active ? "flex" : "none");
        Element goalIcon = AuiDom.byId(doc, "pinGoalIcon");
        if (goalIcon != null) goalIcon.setAttribute("fill", pal.amber);

        Element line = AuiDom.byId(doc, "pinGoalLine");
        String lineText = active
                ? "当前目标 · " + g.setTitle() + (g.chapterTitle().isEmpty() ? "" : " · " + g.chapterTitle())
                : "";
        text(line, lineText);
        inline(line, "display", active ? "block" : "none");
        inline(line, "color", pal.inkSoft);
        inline(line, "width", px(Math.max(40.0, innerWidth - 15.0 - 8.0 - 36.0)));

        Element ratio = AuiDom.byId(doc, "pinGoalRatio");
        text(ratio, active ? g.doneCount() + " / " + g.totalCount() : "");
        inline(ratio, "display", active ? "block" : "none");
        inline(ratio, "color", pal.amberAccentText);

        Element title = AuiDom.byId(doc, "pinGoalTitle");
        text(title, active ? g.goalTitle() : "");
        inline(title, "display", active ? "block" : "none");
        inline(title, "color", pal.ink);
        inline(title, "width", px(Math.max(40.0, innerWidth - 15.0)));

        Element bar = AuiDom.byId(doc, "pinGoalBar");
        inline(bar, "display", active ? "block" : "none");
        inline(bar, "background", pal.track);
        Element fill = AuiDom.byId(doc, "pinGoalFill");
        inline(fill, "background", pal.amberGrad);
        inline(fill, "width",
                (active ? HudLayout.progressPercent(g.doneCount(), g.totalCount()) : 0) + "%");

        Element empty = AuiDom.byId(doc, "pinGoalEmpty");
        text(empty, active ? "" : "当前目标 · 暂无进行中的目标路线");
        inline(empty, "display", active ? "none" : "block");
        inline(empty, "color", pal.inkFaint);
    }

    /** Renders the State B corner-visibility toggle pills (#pinCornerToggles) inside #hudPin. */
    static void renderCornerToggles(Document doc, boolean showGoal, boolean showTask, boolean showChat, String hoverId) {
        renderCornerToggles(doc, showGoal, showTask, showChat, hoverId, null);
    }

    static void renderCornerToggles(Document doc, boolean showGoal, boolean showTask, boolean showChat,
                                    String hoverId, String pressedId) {
        if (doc == null || doc.isDisposed()) return;
        HudPalette pal = HudPalette.current();
        Element bar = AuiDom.byId(doc, "pinCornerToggles");
        if (bar != null) {
            inline(bar, "background", pal.glass2);
            inline(bar, "border", "1px solid " + pal.hairSoft);
        }
        inline(AuiDom.byId(doc, "pinCornerToggleLabel"), "color", pal.inkSoft);
        styleTogglePill(AuiDom.byId(doc, "btnTogglePinGoal"), "◆ 目标", showGoal, pal,
                "btnTogglePinGoal".equals(hoverId), "btnTogglePinGoal".equals(pressedId));
        styleTogglePill(AuiDom.byId(doc, "btnTogglePinTask"), "✦ 任务", showTask, pal,
                "btnTogglePinTask".equals(hoverId), "btnTogglePinTask".equals(pressedId));
        styleTogglePill(AuiDom.byId(doc, "btnTogglePinChat"), "▸ 对话", showChat, pal,
                "btnTogglePinChat".equals(hoverId), "btnTogglePinChat".equals(pressedId));
    }

    private static void styleTogglePill(Element pill, String label, boolean on, HudPalette pal,
                                        boolean hovered, boolean pressed) {
        if (pill == null) return;
        text(pill, label + (on ? "·开" : "·关"));
        inline(pill, "border-radius", "7px");
        if (hovered) {
            inline(pill, "background", pal.amberWashHot);
            inline(pill, "color", on ? pal.amberAccentText : pal.ink);
            inline(pill, "border", "1px solid " + pal.hairHot);
            inline(pill, "box-shadow", pal.shHover);
            inline(pill, "transform", pressed ? "translateY(-1px) scale(0.975)" : "translateY(-1px)");
        } else if (on) {
            inline(pill, "background", pal.amberWash);
            inline(pill, "color", pal.amberAccentText);
            inline(pill, "border", "1px solid " + pal.hairHot);
            inline(pill, "box-shadow", "none");
            inline(pill, "transform", pressed ? "scale(0.975)" : "none");
        } else {
            inline(pill, "background", "transparent");
            inline(pill, "color", pal.inkSoft);
            inline(pill, "border", "1px solid " + pal.hairSoft);
            inline(pill, "box-shadow", "none");
            inline(pill, "transform", pressed ? "scale(0.975)" : "none");
        }
    }

    /** Renders State B 1-line Goal/Task summary ribbon (#pinDeckRibbon) inside #hudPin. */
    static void renderDeckRibbon(Document doc, GoalSnapshot goal, TaskHudProjection task,
                                 double centerWidth, double kB) {
        Element ribbon = AuiDom.byId(doc, "pinDeckRibbon");
        if (ribbon == null) return;
        HudPalette pal = HudPalette.current();
        inline(ribbon, "background", pal.amberWash);
        inline(ribbon, "border", "1px solid " + pal.hairSoft);
        inline(ribbon, "border-radius", "8px");

        GoalSnapshot g = goal == null ? GoalSnapshot.EMPTY : goal;
        double halfTextW = Math.max(32.0, (centerWidth - 24.0 - 20.0) / 2.0 - 46.0);

        Element ribGoal = AuiDom.byId(doc, "ribGoal");
        text(ribGoal, g.active() ? g.goalTitle() : "无目标");
        inline(ribGoal, "color", g.active() ? pal.ink : pal.inkFaint);
        inline(ribGoal, "width", px(halfTextW));
        inline(ribGoal, "font-size", px(roundHalf(11.0 * kB)));

        Element ribGoalRatio = AuiDom.byId(doc, "ribGoalRatio");
        text(ribGoalRatio, g.active() ? g.doneCount() + "/" + g.totalCount() : "");
        inline(ribGoalRatio, "display", g.active() ? "block" : "none");
        inline(ribGoalRatio, "color", pal.amberAccentText);

        Element ribTask = AuiDom.byId(doc, "ribTask");
        text(ribTask, task != null ? task.title() : "无任务");
        inline(ribTask, "color", task != null ? pal.ink : pal.inkFaint);
        inline(ribTask, "width", px(halfTextW));
        inline(ribTask, "font-size", px(roundHalf(11.0 * kB)));

        Element ribTaskRatio = AuiDom.byId(doc, "ribTaskRatio");
        text(ribTaskRatio, task != null ? task.doneCount() + "/" + task.totalCount() : "");
        inline(ribTaskRatio, "display", task != null ? "block" : "none");
        inline(ribTaskRatio, "color", pal.amberAccentText);
    }

    /** Renders State B Right Wing (#deckRightWing) with Goal Line + 4-node Roadmap and Full Task Blueprint. */
    static void renderRightWing(Document doc, DeckMetrics m, GoalSnapshot goal, TaskHudProjection fullTask,
                                List<String> taskRewards, String hoverId) {
        renderRightWing(doc, m, goal, fullTask, taskRewards, hoverId, null);
    }

    static void renderRightWing(Document doc, DeckMetrics m, GoalSnapshot goal, TaskHudProjection fullTask,
                                List<String> taskRewards, String hoverId, String pressedId) {
        Element wing = AuiDom.byId(doc, "deckRightWing");
        if (wing == null || m == null) return;

        HudPalette pal = HudPalette.current();
        inline(wing, "background", pal.glass);
        inline(wing, "border", pal.hair);
        inline(wing, "box-shadow", pal.shWing);
        inline(wing, "color", pal.ink);
        inline(wing, "border-radius", "14px");
        inline(AuiDom.byId(doc, "rightWingTopEdge"), "background", pal.topEdge);
        inline(AuiDom.byId(doc, "rightWingDivider"), "background", pal.hairSoft);

        inline(wing, "left", px(m.xR()));
        inline(wing, "top", px(m.y0()));
        inline(wing, "width", px(m.rightW()));
        inline(wing, "height", px(m.hD()));
        inline(wing, "padding", m.rightW() < 280 ? "10px" : "12px");

        int ih = Math.max(200, m.hD() - 26);
        int goalH = (int) Math.round(0.42 * (ih - 11));
        Element goalSection = AuiDom.byId(doc, "deckGoalSection");
        inline(goalSection, "height", px(goalH));

        GoalSnapshot g = goal == null ? GoalSnapshot.EMPTY : goal;
        boolean hasGoal = g.active();

        Element deckGoalLabel = AuiDom.byId(doc, "deckGoalLabel");
        text(deckGoalLabel, tr("minesystem.hud.deck.goalLabel", "目标路线"));
        inline(deckGoalLabel, "color", pal.amberAccentText);
        Element deckGoalLine = AuiDom.byId(doc, "deckGoalLine");
        text(deckGoalLine, hasGoal ? g.setTitle() : "");
        inline(deckGoalLine, "color", pal.ink);
        Element deckGoalRatio = AuiDom.byId(doc, "deckGoalRatio");
        text(deckGoalRatio, hasGoal ? g.doneCount() + " / " + g.totalCount() : "");
        inline(deckGoalRatio, "color", pal.amberAccentText);
        Element openGoalsBtn = AuiDom.byId(doc, "btnOpenGoals");
        text(openGoalsBtn, tr("minesystem.hud.deck.openGoals", "查看路线 ›"));
        styleWingButton(openGoalsBtn, pal, "btnOpenGoals".equals(hoverId), "btnOpenGoals".equals(pressedId));

        Element goalBar = AuiDom.byId(doc, "deckGoalBar");
        inline(goalBar, "display", hasGoal ? "block" : "none");
        inline(goalBar, "background", pal.track);
        Element goalFill = AuiDom.byId(doc, "deckGoalFill");
        inline(goalFill, "background", pal.amberGrad);
        inline(goalFill, "width",
                (hasGoal ? HudLayout.progressPercent(g.doneCount(), g.totalCount()) : 0) + "%");

        Element goalCard = AuiDom.byId(doc, "deckGoalCard");
        inline(goalCard, "display", hasGoal ? "flex" : "none");
        if (hasGoal) {
            inline(goalCard, "background", pal.glass2);
            inline(goalCard, "border", "1px solid " + pal.hairSoft);
            inline(goalCard, "border-left", "2px solid " + pal.amber);
            inline(goalCard, "border-radius", "10px");
            Element deckGoalTag = AuiDom.byId(doc, "deckGoalTag");
            text(deckGoalTag, tr("minesystem.hud.deck.currentGoal", "◆ 当前目标"));
            inline(deckGoalTag, "color", pal.amberAccentText);
            Element goalTitle = AuiDom.byId(doc, "deckGoalTitle");
            text(goalTitle, g.goalTitle());
            inline(goalTitle, "color", pal.ink);
            inline(goalTitle, "font-size", px(m.fs(13.0)));

            Element goalDesc = AuiDom.byId(doc, "deckGoalDesc");
            double descW = Math.max(60.0, m.rightW() - 47.0);
            text(goalDesc, clampLines(g.goalDesc(), descW, m.fs(10.5), 2));
            inline(goalDesc, "color", pal.inkSoft);
            inline(goalDesc, "width", px(descW));
            inline(goalDesc, "font-size", px(m.fs(10.5)));

            Element unlockPill = AuiDom.byId(doc, "deckGoalUnlockPill");
            if (unlockPill != null) {
                boolean showUnlock = !g.chapterTitle().isEmpty();
                text(unlockPill, showUnlock ? g.chapterTitle() : "");
                inline(unlockPill, "display", showUnlock ? "flex" : "none");
                inline(unlockPill, "background", pal.amberWash);
                inline(unlockPill, "color", pal.amberAccentText);
                inline(unlockPill, "border", "1px solid " + pal.hairSoft);
            }
            renderPillPool(doc, "deckGoalPills", "deckGoalRw", g.rewards(), false, 3);
        }

        Element roadmapEl = AuiDom.byId(doc, "deckGoalRoadmap");
        List<RoadmapNode> nodes = hasGoal ? g.roadmap() : List.of();
        inline(roadmapEl, "display", hasGoal && !nodes.isEmpty() ? "flex" : "none");
        double nodeW = Math.max(48.0, Math.floor((m.rightW() - 24.0) / 4.0));
        for (int i = 0; i < RIGHT_GOAL_NODE_SLOTS; i++) {
            Element nodeEl = AuiDom.byId(doc, "goalNode" + i);
            if (nodeEl == null) continue;
            if (i >= nodes.size()) {
                inline(nodeEl, "display", "none");
                continue;
            }
            RoadmapNode node = nodes.get(i);
            boolean locked = node.state() == NodeState.NEXT && !node.unlocked();
            boolean hovered = ("goalNode" + i).equals(hoverId);
            boolean pressed = ("goalNode" + i).equals(pressedId);
            inline(nodeEl, "display", "flex");
            inline(nodeEl, "width", px(nodeW));
            inline(nodeEl, "opacity", "1");
            inline(nodeEl, "background", hovered ? pal.amberWash : "transparent");
            inline(nodeEl, "border", hovered ? "1px solid " + pal.hairHot : "1px solid transparent");
            inline(nodeEl, "box-shadow", hovered ? pal.shHover : "none");
            inline(nodeEl, "transform", hovered ? (pressed ? "translateY(-1px) scale(0.975)" : "translateY(-1px)") : "none");

            Element disc = AuiDom.byId(doc, "goalDisc" + i);
            if (disc != null) {
                if (node.state() == NodeState.DONE) {
                    inline(disc, "width", "18px");
                    inline(disc, "height", "18px");
                    inline(disc, "background", pal.sage);
                    inline(disc, "border", "1px solid " + pal.sage);
                    inline(disc, "color", pal.glyphOnAccent);
                    inline(disc, "box-shadow", "none");
                } else if (node.state() == NodeState.CURRENT) {
                    inline(disc, "width", "22px");
                    inline(disc, "height", "22px");
                    inline(disc, "background", pal.amber);
                    inline(disc, "border", "1px solid " + pal.amberDeep);
                    inline(disc, "color", pal.glyphOnAccent);
                    inline(disc, "box-shadow", pal.shHover);
                } else if (node.unlocked()) {
                    inline(disc, "width", "18px");
                    inline(disc, "height", "18px");
                    inline(disc, "background", pal.amberWash);
                    inline(disc, "border", "1px solid " + pal.hairHot);
                    inline(disc, "color", pal.amberAccentText);
                    inline(disc, "box-shadow", "none");
                } else {
                    inline(disc, "width", "18px");
                    inline(disc, "height", "18px");
                    inline(disc, "background", pal.track);
                    inline(disc, "border", "1px solid " + pal.hairSoft);
                    inline(disc, "color", pal.inkFaint);
                    inline(disc, "box-shadow", "none");
                }
                inline(AuiDom.byId(doc, "goalSvgDone" + i), "display", node.state() == NodeState.DONE ? "block" : "none");
                inline(AuiDom.byId(doc, "goalSvgCurrent" + i), "display", node.state() == NodeState.CURRENT ? "block" : "none");
                inline(AuiDom.byId(doc, "goalSvgNext" + i), "display", node.state() == NodeState.NEXT && node.unlocked() ? "block" : "none");
                inline(AuiDom.byId(doc, "goalSvgLock" + i), "display", locked ? "block" : "none");
            }
            Element label = AuiDom.byId(doc, "goalNodeTitle" + i);
            if (label != null) {
                text(label, clampLines(node.title(), Math.max(36.0, nodeW - 4.0), m.fs(10.0), 2));
                inline(label, "width", px(Math.max(36.0, nodeW - 4.0)));
                inline(label, "color", node.state() == NodeState.CURRENT ? pal.amberAccentText
                        : node.state() == NodeState.DONE ? pal.inkSoft
                        : locked ? pal.inkFaint : pal.inkSoft);
                inline(label, "font-weight", node.state() == NodeState.CURRENT ? "700" : "400");
            }
            Element sub = AuiDom.byId(doc, "goalNodeSub" + i);
            if (sub != null) {
                text(sub, node.state() == NodeState.DONE ? "已达成"
                        : node.state() == NodeState.CURRENT ? "当前目标"
                        : node.unlocked() ? "下一阶段" : "未解锁");
                inline(sub, "color", node.state() == NodeState.CURRENT ? pal.amberAccentText
                        : locked ? pal.inkFaint : pal.inkSoft);
            }
        }
        for (int i = 0; i < RIGHT_GOAL_NODE_SLOTS - 1; i++) {
            Element link = AuiDom.byId(doc, "goalLink" + i);
            if (link == null) continue;
            boolean showLink = i + 1 < nodes.size();
            inline(link, "display", showLink ? "block" : "none");
            if (showLink) {
                boolean doneLink = nodes.get(i).state() == NodeState.DONE;
                inline(link, "background", doneLink ? pal.sage : pal.hairSoft);
            }
        }
        Element goalEmptyTitle = AuiDom.byId(doc, "deckGoalEmptyTitle");
        text(goalEmptyTitle, tr("minesystem.hud.deck.goalEmptyTitle", "暂无激活的目标路线"));
        inline(goalEmptyTitle, "color", pal.inkSoft);
        Element goalEmptySub = AuiDom.byId(doc, "deckGoalEmptySub");
        text(goalEmptySub, tr("minesystem.hud.deck.goalEmptySub", "点击前往目标面板选择"));
        inline(goalEmptySub, "color", pal.inkFaint);
        Element goalEmpty = AuiDom.byId(doc, "deckGoalEmpty");
        inline(goalEmpty, "display", hasGoal ? "none" : "flex");
        inline(goalEmpty, "border", "1px dashed " + pal.hairSoft);

        // Task section
        boolean hasTask = fullTask != null;
        Element deckTaskLabel = AuiDom.byId(doc, "deckTaskLabel");
        text(deckTaskLabel, tr("minesystem.hud.deck.taskLabel", "当前任务全览"));
        inline(deckTaskLabel, "color", pal.amberAccentText);
        Element deckTaskCount = AuiDom.byId(doc, "deckTaskCount");
        text(deckTaskCount, hasTask ? fullTask.doneCount() + " / " + fullTask.totalCount() : "");
        inline(deckTaskCount, "color", pal.amberAccentText);
        Element settle = AuiDom.byId(doc, "deckTaskSettle");
        String settleText = !hasTask ? "" : fullTask.settled() ? "已结算"
                : fullTask.progressComplete() ? "待结算" : "";
        text(settle, settleText);
        inline(settle, "display", settleText.isEmpty() ? "none" : "flex");
        if (settle != null) {
            inline(settle, "background", pal.sageWash);
            inline(settle, "border", pal.settledBorder);
            inline(settle, "color", pal.sage);
        }
        Element openTasksBtn = AuiDom.byId(doc, "btnOpenTasks");
        text(openTasksBtn, tr("minesystem.hud.deck.openTasks", "任务详情 ›"));
        styleWingButton(openTasksBtn, pal, "btnOpenTasks".equals(hoverId), "btnOpenTasks".equals(pressedId));

        Element taskTitle = AuiDom.byId(doc, "deckTaskTitle");
        text(taskTitle, hasTask ? fullTask.title() : "");
        inline(taskTitle, "display", hasTask ? "block" : "none");
        inline(taskTitle, "color", pal.ink);
        inline(taskTitle, "font-size", px(m.fs(13.0)));

        Element taskBar = AuiDom.byId(doc, "deckTaskBar");
        inline(taskBar, "display", hasTask ? "block" : "none");
        inline(taskBar, "background", pal.track);
        Element taskFill = AuiDom.byId(doc, "deckTaskFill");
        inline(taskFill, "background", pal.amberGrad);
        inline(taskFill, "width",
                (hasTask ? HudLayout.progressPercent(fullTask.doneCount(), fullTask.totalCount()) : 0) + "%");

        List<TaskHudProjection.StepView> steps = hasTask ? fullTask.steps() : List.of();
        int taskH = Math.max(120, ih - goalH - 11);
        List<String> safeRewards = taskRewards == null ? List.of() : taskRewards;
        double stepAvailH = Math.max(56.0, taskH - 72.0 - (safeRewards.isEmpty() ? 0.0 : 26.0));
        double stepTextW = Math.max(60.0, m.rightW() - 24.0 - 14.0 - 11.0 - 7.0 - 34.0 - 7.0 - 44.0);
        int visibleSteps = computeVisibleStepCount(steps, stepAvailH, stepTextW, m.fs(10.5));

        for (int i = 0; i < RIGHT_TASK_STEP_SLOTS; i++) {
            Element row = AuiDom.byId(doc, "deckTaskStep" + i);
            if (row == null) continue;
            if (!hasTask || i >= visibleSteps) {
                inline(row, "display", "none");
                continue;
            }
            TaskHudProjection.StepView step = steps.get(i);
            boolean current = step.index() == fullTask.currentIndex();
            boolean done = step.done();
            boolean hovered = ("deckTaskStep" + i).equals(hoverId);

            inline(row, "display", "flex");
            if (hovered) {
                inline(row, "background", pal.amberWashHot);
                inline(row, "border", "1px solid " + pal.hairHot);
                inline(row, "border-left", "2px solid " + pal.amber);
            } else if (current) {
                inline(row, "background", pal.amberWash);
                inline(row, "border", "1px solid " + pal.hairSoft);
                inline(row, "border-left", "2px solid " + pal.amber);
            } else {
                inline(row, "background", "transparent");
                inline(row, "border", "1px solid transparent");
            }

            Element starDone = AuiDom.byId(doc, "deckStepStarDone" + i);
            if (starDone != null) {
                inline(starDone, "display", done ? "block" : "none");
                starDone.setAttribute("fill", pal.amberDeep);
            }
            Element starNow = AuiDom.byId(doc, "deckStepStarNow" + i);
            if (starNow != null) {
                inline(starNow, "display", !done && current ? "block" : "none");
                starNow.setAttribute("fill", pal.sky);
            }
            Element starLater = AuiDom.byId(doc, "deckStepStarLater" + i);
            if (starLater != null) {
                inline(starLater, "display", !done && !current ? "block" : "none");
                starLater.setAttribute("fill", pal.inkFaint);
            }

            String[] split = HudAvatar.splitStepVerb(step.type(), step.description());
            Element verb = AuiDom.byId(doc, "deckStepVerb" + i);
            if (verb != null) {
                text(verb, split[0]);
                inline(verb, "display", split[0].isEmpty() ? "none" : "flex");
                inline(verb, "background", done ? pal.sageWash
                        : current ? pal.amberWash : pal.track);
                inline(verb, "color", done ? pal.sage : current ? pal.amberAccentText : pal.inkFaint);
            }

            Element label = AuiDom.byId(doc, "deckStepText" + i);
            text(label, clampLines(split[1], stepTextW, m.fs(10.5), 2));
            inline(label, "width", px(stepTextW));
            inline(label, "font-size", px(m.fs(10.5)));
            inline(label, "color", done ? pal.inkSoft : current ? pal.ink : pal.inkFaint);
            inline(label, "font-weight", current ? "600" : "400");

            Element field = AuiDom.byId(doc, "deckStepField" + i);
            if (field != null) {
                boolean confirmStep = step.requiresConfirm();
                String fieldText = "";
                boolean amberField = false;
                if (confirmStep && !done) {
                    if (!step.ftbLocation().isEmpty()) {
                        fieldText = step.ftbLocation();
                        amberField = true;
                        if (current && !step.need().isEmpty()) fieldText = fieldText + " · " + step.need();
                    } else if (current && !step.need().isEmpty()) {
                        fieldText = step.need();
                    }
                } else if (current && !step.need().isEmpty()) {
                    fieldText = step.need();
                }
                text(field, fieldText.isEmpty() ? "" : clampLines(fieldText, Math.max(48.0, stepTextW - 10.0), m.fs(9.5), 2));
                inline(field, "display", fieldText.isEmpty() ? "none" : "block");
                if (!fieldText.isEmpty()) {
                    inline(field, "width", px(stepTextW));
                    inline(field, "font-size", px(m.fs(9.5)));
                    inline(field, "color", amberField ? pal.amberAccentText : pal.sky);
                    inline(field, "background", amberField ? pal.amberWashHot : pal.skyWash);
                    inline(field, "border", amberField ? "1px solid " + pal.hairHot : pal.workingBorder);
                }
            }

            boolean confirmStep = step.requiresConfirm();
            String counted = confirmStep
                    ? com.minesystem.tasks.StepText.confirmBadge(done)
                    : (step.hasProgress() && step.count() > 1 ? step.progress() + "/" + step.count() : "");
            Element cnt = AuiDom.byId(doc, "deckStepCnt" + i);
            if (cnt != null) {
                text(cnt, counted);
                inline(cnt, "display", counted.isEmpty() ? "none" : "block");
                if (done) {
                    inline(cnt, "color", pal.sage);
                    inline(cnt, "background", pal.sageWash);
                    inline(cnt, "border", pal.settledBorder);
                } else if (confirmStep) {
                    inline(cnt, "color", pal.amberAccentText);
                    inline(cnt, "background", pal.amberWashHot);
                    inline(cnt, "border", "1px solid " + pal.hairHot);
                } else {
                    inline(cnt, "color", pal.sky);
                    inline(cnt, "background", pal.skyWash);
                    inline(cnt, "border", pal.workingBorder);
                }
                inline(cnt, "font-weight", "700");
                inline(cnt, "opacity", "1");
            }

            boolean showMini = current && step.hasProgress() && step.count() > 1;
            Element mini = AuiDom.byId(doc, "deckStepMini" + i);
            inline(mini, "display", showMini ? "block" : "none");
            inline(mini, "background", pal.track);
            Element miniFill = AuiDom.byId(doc, "deckStepMiniFill" + i);
            inline(miniFill, "background", pal.amberGrad);
            inline(miniFill, "width",
                    (showMini ? HudLayout.progressPercent((int) Math.min(Integer.MAX_VALUE, step.progress()), step.count()) : 0) + "%");
        }

        int hiddenSteps = hasTask ? Math.max(0, fullTask.remainingAfterWindow() + Math.max(0, steps.size() - visibleSteps)) : 0;
        Element more = AuiDom.byId(doc, "deckTaskMore");
        text(more, hiddenSteps > 0 ? "+" + hiddenSteps + " 步" : "");
        inline(more, "display", hiddenSteps > 0 ? "block" : "none");
        inline(more, "color", pal.inkSoft);

        Element rwLabel = AuiDom.byId(doc, "deckTaskRwLabel");
        text(rwLabel, tr("minesystem.hud.deck.rewards", "奖励"));
        inline(rwLabel, "color", pal.amberAccentText);
        renderPillPool(doc, "deckTaskRewards", "deckTaskRw", hasTask ? safeRewards : List.of(), true, 4);
        Element taskEmptyTitle = AuiDom.byId(doc, "deckTaskEmptyTitle");
        text(taskEmptyTitle, tr("minesystem.hud.deck.taskEmptyTitle", "当前没有追踪中的任务"));
        inline(taskEmptyTitle, "color", pal.inkSoft);
        Element taskEmptySub = AuiDom.byId(doc, "deckTaskEmptySub");
        text(taskEmptySub, tr("minesystem.hud.deck.taskEmptySub", "可随时让系统为你规划下一步"));
        inline(taskEmptySub, "color", pal.inkFaint);
        Element taskEmpty = AuiDom.byId(doc, "deckTaskEmpty");
        inline(taskEmpty, "display", hasTask ? "none" : "flex");
        inline(taskEmpty, "border", "1px dashed " + pal.hairSoft);
    }

    /** Animates #deckRightWing in Beat 1 (Right -> Left on open, Left -> Right on retract). */
    static void applyRightWingPickup(Document doc, DeckMetrics m, double p, boolean goingDown) {
        applyRightWingPickupWave(doc, m, HudAvatar.waveProgress(p, goingDown), goingDown);
    }

    static void applyRightWingPickupWave(Document doc, DeckMetrics m, double u, boolean goingDown) {
        Element wing = AuiDom.byId(doc, "deckRightWing");
        if (wing == null) return;
        double wR = clamp01(u / 0.50);
        double eR = HudAvatar.easeWave(wR, goingDown);
        inline(wing, "display", wR > 0.0 ? "flex" : "none");
        inline(wing, "opacity", "1");
        if (wR > 0.0) {
            inline(wing, "transform", wR >= 1.0 ? "none" : String.format(Locale.ROOT,
                    "translateX(%.1fpx) scale(%.3f)", 110.0 * (1.0 - eR), 0.96 + 0.04 * eR));
        }
        if (m != null && wR > 0.0) {
            inline(wing, "left", px(m.xR()));
            inline(wing, "top", px(m.y0()));
            inline(wing, "width", px(m.rightW()));
            inline(wing, "height", px(m.hD()));
        }
    }

    static int computeVisibleStepCount(List<TaskHudProjection.StepView> steps, double availH,
                                       double stepTextW, double fontPx) {
        if (steps == null || steps.isEmpty()) return 0;
        int limit = Math.min(RIGHT_TASK_STEP_SLOTS, steps.size());
        double used = 0.0;
        int count = 0;
        for (int i = 0; i < limit; i++) {
            TaskHudProjection.StepView s = steps.get(i);
            int lines = Math.min(2, Math.max(1, HudAvatar.wrappedLines(s.description(), stepTextW, fontPx)));
            boolean hasField = (!s.done() && s.requiresConfirm() && !s.ftbLocation().isEmpty()) || !s.need().isEmpty();
            double rowH = (lines > 1 ? 36.0 : 26.0) + (hasField ? 18.0 : 0.0);
            double next = used + (count > 0 ? 3.0 : 0.0) + rowH;
            if (count > 0 && next > availH) break;
            used = next;
            count++;
        }
        return count;
    }

    private static void renderPillPool(Document doc, String containerId, String itemPrefix,
                                       List<String> items, boolean hideContainerWhenEmpty, int maxSlots) {
        Element container = AuiDom.byId(doc, containerId);
        if (container == null) return;
        HudPalette pal = HudPalette.current();
        boolean empty = items == null || items.isEmpty();
        if (hideContainerWhenEmpty) inline(container, "display", empty ? "none" : "flex");
        else inline(container, "display", "flex");
        for (int i = 0; i < maxSlots; i++) {
            Element pill = AuiDom.byId(doc, itemPrefix + i);
            if (pill == null) continue;
            if (!empty && i < items.size()) {
                text(pill, items.get(i));
                inline(pill, "display", "flex");
                inline(pill, "color", pal.rwText);
                inline(pill, "background", pal.rwBg);
                inline(pill, "border", pal.rwBorder);
            } else {
                inline(pill, "display", "none");
            }
        }
    }

    private static void styleWingButton(Element btn, HudPalette pal, boolean hovered, boolean pressed) {
        if (btn == null) return;
        inline(btn, "border-radius", "7px");
        if (hovered) {
            inline(btn, "background", pal.amberWashHot);
            inline(btn, "color", pal.amberAccentText);
            inline(btn, "border", "1px solid " + pal.hairHot);
            inline(btn, "box-shadow", pal.shHover);
            inline(btn, "transform", pressed ? "translateY(-1px) scale(0.975)" : "translateY(-1px)");
        } else {
            inline(btn, "background", "transparent");
            inline(btn, "color", pal.amberAccentText);
            inline(btn, "border", "1px solid " + pal.hairSoft);
            inline(btn, "box-shadow", "none");
            inline(btn, "transform", pressed ? "scale(0.975)" : "none");
        }
    }

    private static void inline(Element el, String prop, String val) {
        if (el == null) return;
        String safe = val == null ? "" : val;
        if (safe.equals(el.getInlineStylePropertyValue(prop))) return;
        el.setInlineStyleProperty(prop, safe);
        AuiDom.touch(el);
    }

    private static void text(Element el, String val) {
        if (el == null) return;
        String safe = val == null ? "" : val;
        if (safe.equals(el.getTextContent())) return;
        el.setTextContent(safe);
        AuiDom.touch(el);
    }

    private static String px(double v) {
        return Math.round(v) + "px";
    }

    private static String tr(String key, String fallback) {
        try {
            String resolved = Component.translatable(key).getString();
            return resolved == null || resolved.isBlank() || key.equals(resolved) ? fallback : resolved;
        } catch (Throwable unavailable) {
            return fallback;
        }
    }

    private static String safe(String s) {
        return s == null ? "" : s;
    }

    private static double roundHalf(double v) {
        return Math.round(v * 2.0) / 2.0;
    }

    private static double clamp(double min, double v, double max) {
        return Math.max(min, Math.min(max, v));
    }

    private static double clamp01(double v) {
        return clamp(0.0, v, 1.0);
    }
}
