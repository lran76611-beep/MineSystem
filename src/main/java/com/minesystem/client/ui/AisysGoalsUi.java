package com.minesystem.client.ui;

import com.minesystem.goals.BaseGoal;
import com.minesystem.goals.GoalProgress;
import com.minesystem.goals.GoalGraphLayout;
import com.minesystem.goals.GoalRegistry;
import com.minesystem.goals.GoalSet;
import com.minesystem.goals.GoalPresentation;
import com.minesystem.state.CompanionState;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import net.minecraft.network.chat.Component;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;

import com.minesystem.goals.GoalTracker;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Renders the roadmap: the list of goal lines on the left, the selected line's
 * nodes on the right, with branch choices offered as explicit buttons.
 *
 * <p>Node state is shown honestly - locked nodes stay visible but dimmed, so the
 * player can see where the line is going rather than only what is next.
 */
@OnlyIn(Dist.CLIENT)
public final class AisysGoalsUi {

    public static final String SETS_ID = "sets";
    public static final String TABS_ID = "tabs";
    public static final String EMPTY_ID = "empty";
    public static final String TAB_UNCLAIMED_ID = "tabUnclaimed";
    public static final String TAB_INCOMPLETE_ID = "tabIncomplete";
    public static final String TAB_COMPLETED_ID = "tabCompleted";
    public static final String JUMP_RECENT_ID = "jumpRecentCompleted";

    /** Goal pages open on incomplete work; viewing a set never changes active progression. */
    private static GoalPresentation.Tab selectedTab = GoalPresentation.Tab.INCOMPLETE;
    private static boolean tabExplicit;
    public static void resetDefaultTab() {
        selectedTab = GoalPresentation.Tab.INCOMPLETE;
        tabExplicit = false;
    }

    private static String selectedSetId = "";
    public static String selectedSetId() { return selectedSetId; }
    public static void selectSet(GoalSet set) {
        if (set == null) return;
        selectedSetId = set.id;
        List<GoalSet.Chapter> chapters = set.chaptersInOrder();
        selectedChapter = chapters.isEmpty() ? null : chapters.get(0).id;
        focusNode(null);
        resetDefaultTab();
    }

    /**
     * Which chapter of the active set is being shown, or null for all of them.
     *
     * <p>Held here rather than in the screen because the list and the detail must agree: the row
     * that is marked as picked and the nodes that are listed come from this one value.
     */
    private static String selectedChapter;

    /** Focuses one chapter, or clears the focus with null. */
    public static void selectChapter(String chapterId) {
        selectedChapter = chapterId == null || chapterId.isBlank() ? null : chapterId;
    }

    public static String selectedChapter() {
        return selectedChapter;
    }


    public static void selectTab(GoalPresentation.Tab tab) {
        if (tab != null) { selectedTab = tab; tabExplicit = true; }
    }

    public static GoalPresentation.Tab selectedTab() {
        return selectedTab;
    }

    public static String pickedTab(Element element) {
        return attributeFrom(element, "data-tab");
    }

    public static String tabButtonId(GoalPresentation.Tab tab) {
        if (tab == null) return "";
        return switch (tab) {
            case UNCLAIMED -> TAB_UNCLAIMED_ID;
            case INCOMPLETE -> TAB_INCOMPLETE_ID;
            case COMPLETED -> TAB_COMPLETED_ID;
        };
    }

    private static boolean isUnclaimed(GoalSet set, BaseGoal goal, GoalProgress progress) {
        return set != null && com.minesystem.client.ClientGoalMirror.hasUnclaimedRewards(set.id, goal, progress);
    }

    private static GoalPresentation.Tab tabOf(GoalSet set, BaseGoal goal, GoalProgress progress) {
        if (set == null || goal == null || progress == null) return GoalPresentation.Tab.INCOMPLETE;
        return GoalPresentation.tabFor(goal, progress,
                reward -> com.minesystem.client.ClientGoalMirror.status(set.id, goal, reward),
                com.minesystem.client.ClientGoalMirror.ftbUnclaimed(set.id, goal.id));
    }

    /** True when any completed imported goal still awaits an authoritative FTB reward snapshot. */
    public static boolean hasSyncingCompletedGoals(GoalSet set, GoalProgress progress) {
        if (set == null || progress == null) return false;
        List<String> snapshot;
        synchronized (progress) {
            snapshot = new ArrayList<>(progress.completed);
        }
        for (String id : snapshot) {
            BaseGoal goal = set.node(id);
            if (goal == null || !com.minesystem.client.ClientGoalMirror.externalRewards(goal)) continue;
            if (com.minesystem.client.ClientGoalMirror.ftbUnclaimed(set.id, goal.id) != null) continue;
            if (GoalPresentation.syncing(goal, progress,
                    reward -> com.minesystem.client.ClientGoalMirror.status(set.id, goal, reward))) {
                return true;
            }
        }
        return false;
    }

    public static boolean hasGoalsInTab(GoalSet set, GoalProgress progress,
                                        GoalPresentation.Tab tab) {
        if (set == null || progress == null || tab == null) return false;
        for (BaseGoal goal : visibleGroups(set, progress).stream()
                .flatMap(group -> group.nodes().stream()).toList()) {
            if (tabOf(set, goal, progress) == tab) return true;
        }
        return false;
    }

    /** The node a notice sent the player to, revealed on the next frame. */
    private static String focusedNode;

    /** The node box to mark and scroll to, cleared as it is used. */
    private static Element focusedNodeElement;

    /** Focuses one goal node, or clears the focus with null. */
    public static void focusNode(String nodeId) {
        focusedNode = nodeId == null || nodeId.isBlank() ? null : nodeId;
    }

    /** The node currently focused, for a test to pin. */
    public static String focusedNodeId() {
        return focusedNode;
    }

    /**
     * Resolves the highest-priority completed goal to jump to in {@code set}:
     * <ol>
     *   <li>the latest live completion in this session, if it still has unclaimed rewards;</li>
     *   <li>otherwise the latest completed goal in {@link GoalProgress#completed} that still has unclaimed rewards;</li>
     *   <li>otherwise the latest live completion in this session (when every completed goal is claimed);</li>
     *   <li>otherwise the last completed goal in {@link GoalProgress#completed}.</li>
     * </ol>
     */
    public static BaseGoal latestCompletedGoal(GoalSet set, GoalProgress progress) {
        if (set == null || progress == null) return null;
        String liveRecent = com.minesystem.client.ClientGoalMirror.latestCompletedGoalId(set.id);
        BaseGoal live = null;
        if (liveRecent != null && !liveRecent.isBlank() && progress.isCompleted(liveRecent)) {
            live = set.node(liveRecent);
            if (live != null && isUnclaimed(set, live, progress)) return live;
        }
        List<String> snapshot;
        synchronized (progress) {
            snapshot = new ArrayList<>(progress.completed);
        }
        BaseGoal lastAny = null;
        BaseGoal lastUnclaimed = null;
        for (String id : snapshot) {
            BaseGoal goal = set.node(id);
            if (goal == null) continue;
            lastAny = goal;
            if (isUnclaimed(set, goal, progress)) {
                lastUnclaimed = goal;
            }
        }
        if (lastUnclaimed != null) return lastUnclaimed;
        return live != null ? live : lastAny;
    }

    /** Jumps selection (chapter, tab, and focused node) to the highest-priority unclaimed or recent completed goal. */
    public static boolean jumpToLatestCompleted(GoalSet set, GoalProgress progress) {
        BaseGoal target = latestCompletedGoal(set, progress);
        if (target == null) return false;
        selectChapter(target.chapter);
        selectTab(tabOf(set, target, progress));
        focusNode(target.id);
        return true;
    }

    /** Shows or hides the quick-jump button, prioritizing unclaimed rewards when any exist. */
    public static void renderJumpRecentButton(Document document, GoalSet set, GoalProgress progress) {
        Element button = byId(document, JUMP_RECENT_ID);
        if (button == null) return;
        BaseGoal latest = latestCompletedGoal(set, progress);
        if (latest == null) {
            button.setInlineStyleProperty("display", "none");
            com.minesystem.client.ui.AuiDom.recomputeStyleSelf(button);
            return;
        }
        boolean targetUnclaimed = isUnclaimed(set, latest, progress);
        button.setInlineStyleProperty("display", "flex");
        button.setAttribute("data-latest-goal", latest.id);
        setClassPresent(button, "jump-unclaimed", targetUnclaimed);
        String goalTitle = latest.title == null || latest.title.isBlank() ? latest.id : latest.title;
        GoalSet.Chapter ch = latest.chapter == null || latest.chapter.isBlank() ? null : set.chapter(latest.chapter);
        String tip = ch != null && ch.title != null && !ch.title.isBlank()
                ? t(targetUnclaimed ? "minesystem.goals.jumpUnclaimed.tipChapter"
                        : "minesystem.goals.jumpRecent.tipChapter", ch.title, goalTitle)
                : t(targetUnclaimed ? "minesystem.goals.jumpUnclaimed.tip"
                        : "minesystem.goals.jumpRecent.tip", goalTitle);
        button.setAttribute("title", tip);
        AuiDom.setText(button, t(targetUnclaimed ? "minesystem.goals.jumpUnclaimed"
                : "minesystem.goals.jumpRecent"));
        com.minesystem.client.ui.AuiDom.recomputeStyleSelf(button);
    }

    /**
     * Marks and scrolls to the focused node, once the layout has committed.
     *
     * <p>Called from the screen's render pass rather than during {@code init}: AUI resolves layout
     * from the dirty queue, so a node created during init measures zero. Cleared on success, so the
     * page is not scrolled to that node again the next time it is opened.
     */
    public static void revealFocused(Document document) {
        Element target = focusedNodeElement;
        if (target == null || document == null || document.isDisposed()) return;
        target.getClassList().add("focused");
        if (!AuiDom.reveal(byId(document, DETAIL_ID), target)) return;
        focusedNodeElement = null;
        focusedNode = null;
    }

    /** Reads a chapter id off a clicked row, or null when the click was not on one. */
    public static String pickedChapter(Element element) {
        return attributeFrom(element, "data-chapter");
    }
    public static final String DETAIL_ID = "detail";
    public static final String STATUS_ID = "status";
    public static final String CLOSE_ID = "close";
    public static final String TITLE_ID = "pageTitle";
    public static final String SIDE_HEAD_ID = "sideHead";
    public static final String HINT_ID = "hint";
    public static final String PACK_ROUTE_ID = "packRouteResult";
    public static final String AUTO_PLAN_TOGGLE_ID = "autoPlanToggle";

    static final int ROUTE_CHUNK_MAX_CHARS = 120;

    /** Logical route piece rendered as its own child so ApricityUI culls off-screen lines before font rasterization. */
    record RouteBlock(String text, boolean heading, boolean continuation, boolean gap) { }

    /** Holds no elements: weakly keyed by document so unchanged 1 Hz ticks never clear text caches or relayout. */
    private record RenderedRoute(String status, String summary) { }
    private static final Map<Document, RenderedRoute> RENDERED_ROUTES = new java.util.WeakHashMap<>();

    static List<RouteBlock> splitRouteBlocks(String summary) {
        if (summary == null || summary.isEmpty()) return List.of();
        String normalized = normalizeRouteText(summary);
        String[] lines = normalized.split("\n", -1);
        List<RouteBlock> blocks = new ArrayList<>(lines.length);
        for (String line : lines) {
            if (line.isEmpty()) {
                blocks.add(new RouteBlock("", false, false, true));
                continue;
            }
            boolean heading = line.trim().startsWith("【");
            if (line.length() <= ROUTE_CHUNK_MAX_CHARS) {
                blocks.add(new RouteBlock(line, heading, false, false));
                continue;
            }
            int start = 0;
            boolean first = true;
            while (start < line.length()) {
                int remaining = line.length() - start;
                int cut = remaining <= ROUTE_CHUNK_MAX_CHARS
                        ? line.length()
                        : findRouteSplitPoint(line, start, start + ROUTE_CHUNK_MAX_CHARS);
                blocks.add(new RouteBlock(line.substring(start, cut), first && heading, !first, false));
                start = cut;
                first = false;
            }
        }
        return blocks;
    }

    private static String normalizeRouteText(String text) {
        if (text == null || text.isEmpty()) return "";
        return text.replace("\r\n", "\n").replace('\r', '\n');
    }

    private static int findRouteSplitPoint(String line, int start, int maxEnd) {
        int minCut = start + Math.max(1, (maxEnd - start) / 2);
        for (int i = maxEnd; i > minCut; i--) {
            char ch = line.charAt(i - 1);
            if (ch == '。' || ch == '；' || ch == '！' || ch == '？' || ch == '→') {
                return i;
            }
        }
        for (int i = maxEnd; i > minCut; i--) {
            char ch = line.charAt(i - 1);
            if (ch == '、' || ch == '，' || ch == ',' || ch == '）' || ch == ')'
                    || ch == '】' || ch == ']' || ch == ' ' || ch == '\t') {
                return i;
            }
        }
        int cut = maxEnd;
        if (cut > start + 1 && Character.isHighSurrogate(line.charAt(cut - 1))) cut--;
        return cut;
    }

    /** Reconstructs the exact logical route text from chunked DOM children. */
    static String readPackRouteText(Element body) {
        if (body == null) return "";
        List<Element> children = body.getChildren();
        if (children.isEmpty()) return body.getTextContent();
        StringBuilder sb = new StringBuilder();
        boolean firstLogical = true;
        for (Element child : children) {
            String cls = child.getAttribute("class");
            boolean cont = cls != null && cls.contains("route-cont");
            boolean gap = cls != null && cls.contains("route-gap");
            if (!cont) {
                if (!firstLogical) sb.append('\n');
                firstLogical = false;
            }
            if (!gap) {
                String text = child.getTextContent();
                if (text != null) sb.append(text);
            }
        }
        return sb.toString();
    }

    /** Viewing the final result never invokes a model, activates a graph, or repairs a store. */
    public static void renderPackRoute(Document document, CompanionState state, GoalSet currentSet) {
        String status = t("minesystem.goals.route.noSave");
        String summary = "";
        if (state != null) {
            try {
                var saved = com.minesystem.goals.PackRouteTool.store(state).snapshot();
                summary = saved.summary();
                boolean current = currentSet != null && state.goals() != null
                        && currentSet.id.equals(state.goals().goalSetId)
                        && com.minesystem.goals.PackRouteTool.matchesSaved(currentSet, saved.fingerprint());
                status = summary.isBlank() ? t("minesystem.goals.route.none")
                        : current ? t("minesystem.goals.route.current") : t("minesystem.goals.route.stale");
                if (saved.paused()) status += "\n" + t("minesystem.goals.route.paused");
                status += "\n" + t("minesystem.goals.route.note");
            } catch (java.io.IOException | RuntimeException unavailable) {
                status = t("minesystem.goals.route.unreadable");
                summary = "";
            }
            // The analysis as it runs, or why the last run stopped (docs/HANDOFF_ROUTE_THREE_STEPS.md).
            String live = com.minesystem.goals.PackRouteAnalyzer.describe(
                    com.minesystem.goals.PackRouteAnalyzer.progress(state), System.currentTimeMillis());
            if (!live.isBlank()) status = live + "\n" + status;
        }
        String normalizedSummary = normalizeRouteText(summary);
        RenderedRoute previous = document == null ? null : RENDERED_ROUTES.get(document);
        Element label = byId(document, "packRouteStatus"), body = byId(document, "packRouteText");
        if (label != null && (previous == null || !status.equals(previous.status())
                || !status.equals(label.getTextContent()))) {
            AuiDom.setText(label, status);
        }
        if (body != null) {
            boolean bodyNeedsRebuild = previous == null
                    || !normalizedSummary.equals(previous.summary())
                    || (!normalizedSummary.isEmpty() && body.getChildren().isEmpty());
            if (bodyNeedsRebuild) {
                Document.runWithContext(document, () -> {
                    body.setTextContent("");
                    for (RouteBlock block : splitRouteBlocks(normalizedSummary)) {
                        String cls = block.gap()
                                ? "route-gap"
                                : "route-line"
                                        + (block.heading() ? " route-heading" : "")
                                        + (block.continuation() ? " route-cont" : "");
                        Element line = AuiDom.create(document, "div", cls);
                        if (!block.gap()) line.setTextContent(block.text());
                        body.appendChild(line);
                    }
                    AuiDom.childrenChanged(body);
                });
            }
        }
        if (document != null) {
            RENDERED_ROUTES.put(document, new RenderedRoute(status, normalizedSummary));
        }
    }

    public static void showPackRoute(Document document, boolean visible) {
        Element browser = byId(document, "goalBrowser"), panel = byId(document, "packRoutePanel");
        Element button = byId(document, PACK_ROUTE_ID);
        Element activate = byId(document, ACTIVATE_ID);
        if (activate != null) {
            activate.setInlineStyleProperty("display", visible ? "none" : "inline-block");
            com.minesystem.client.ui.AuiDom.recomputeStyleSelf(activate);
        }
        Element autoPlan = byId(document, AUTO_PLAN_TOGGLE_ID);
        if (autoPlan != null) {
            autoPlan.setInlineStyleProperty("display", visible ? "none" : "inline-block");
            com.minesystem.client.ui.AuiDom.recomputeStyleSelf(autoPlan);
        }
        if (browser != null) {
            browser.setInlineStyleProperty("display", visible ? "none" : "flex");
            com.minesystem.client.ui.AuiDom.recomputeStyleSelf(browser);
        }
        if (panel != null) {
            if (visible) {
                panel.setInlineStyleProperty("display", "flex");
                setClassPresent(panel, "is-closing", false);
                setClassPresent(panel, "open", true);
            } else {
                setClassPresent(panel, "open", false);
                panel.setInlineStyleProperty("display", "none");
            }
            com.minesystem.client.ui.AuiDom.recomputeStyleSelf(panel);
        }
        if (button != null) {
            button.setAttribute("aria-expanded", String.valueOf(visible));
            AuiDom.setText(button, t(visible ? "minesystem.goals.route.back" : "minesystem.goals.route.show"));
        }
    }

    private AisysGoalsUi() {
    }

    public static String attribute(Element target, String name) { return attributeFrom(target, name); }
    public static void setStatus(Document document, String message) {
        Element status = byId(document, STATUS_ID);
        if (status != null) AuiDom.setText(status, message);
    }
    public static Element byId(Document document, String id) {
        return AuiDom.byId(document, id);
    }

    public static void localize(Document document) {
        setText(document, TITLE_ID, "minesystem.goals.title");
        setText(document, SIDE_HEAD_ID, "minesystem.goals.lines");
        // A round "×" at the far right of the bar, like every other page; the word stays as its label.
        setText(document, CLOSE_ID, "minesystem.settings.close");
        Element close = byId(document, CLOSE_ID);
        if (close != null) close.setAttribute("aria-label", Component.translatable("minesystem.sources.close").getString());
        setText(document, HINT_ID, "minesystem.goals.hint");
        setText(document, TAB_UNCLAIMED_ID, "minesystem.goals.tab.unclaimed");
        setText(document, TAB_INCOMPLETE_ID, "minesystem.goals.tab.incomplete");
        setText(document, TAB_COMPLETED_ID, "minesystem.goals.tab.completed");
        setText(document, JUMP_RECENT_ID, "minesystem.goals.jumpRecent");
        AutoPlanningUi.paintButton(byId(document, AUTO_PLAN_TOGGLE_ID), AutoPlanningUi.Status.ENABLED);
        renderLegend(document);
    }

    public static final String LEGEND_ID = "legend";
    private static final List<String> LEGEND_STATES = List.of("done", "available", "locked");

    /** Star key beside the tabs: the same painted stars and colours as the map. */
    private static void renderLegend(Document document) {
        Element legend = byId(document, LEGEND_ID);
        if (legend == null) return;
        boolean night = AisysPageTheme.isNight(document);
        Document.runWithContext(document, () -> {
            legend.setTextContent("");
            for (String state : LEGEND_STATES) {
                Element item = AuiDom.create(document, "span", "legend-item");
                Element star = RelationshipPaint.star(document, "legend-star " + state, graphStarColor(state, night));
                star.setAttribute("data-state", state);
                item.appendChild(star);
                Element label = AuiDom.create(document, "span", "legend-label");
                label.setTextContent(Component.translatable("minesystem.goals.legend." + state).getString());
                item.appendChild(label);
                legend.appendChild(item);
            }
            legend.setAttribute("data-theme", night ? "night" : "day");
            AuiDom.childrenChanged(legend);
        });
    }

    /** Repaints the legend stars after a theme change; a no-op otherwise. */
    private static void paintLegend(Document document) {
        Element legend = byId(document, LEGEND_ID);
        if (legend == null) return;
        boolean night = AisysPageTheme.isNight(document);
        String theme = night ? "night" : "day";
        if (theme.equals(legend.getAttribute("data-theme"))) return;
        legend.setAttribute("data-theme", theme);
        for (Element item : legend.getChildren()) {
            for (Element star : item.getChildren()) {
                String state = star.getAttribute("data-state");
                if (state == null) continue;
                RelationshipPaint.paintStar(star, graphStarColor(state, night));
                AuiDom.touch(star);
            }
        }
    }

    static String graphStarColor(String state, boolean night) {
        return switch (state) {
            case "done", "unclaimed" -> "#d9a441";
            case "available" -> night ? "#9db8e6" : "#6f8fbf";
            default -> night ? "#a3aac2" : "#76748a";
        };
    }
    private static void setText(Document document, String id, String key) {
        Element element = byId(document, id);
        if (element != null) element.setTextContent(Component.translatable(key).getString());
    }

    /** Left column: selectable read-only set views and the selected set's chapters. */
    public static void renderSetList(Document document, CompanionState state,
                                     GoalSet selectedSet, GoalProgress progress) {
        Element sets = byId(document, SETS_ID);
        if (sets == null) return;
        String activeId = state == null || state.goals() == null ? "" : state.goals().goalSetId;
        Document.runWithContext(document, () -> {
            if (!updateSetListInPlace(sets, activeId, progress)) {
                sets.setTextContent("");
                for (GoalSet set : GoalRegistry.available().values()) {
                    boolean selected = set.id.equals(selectedSetId);
                    Element row = AuiDom.create(document, "div", selected ? "goal-set selected" : "goal-set");
                    row.setAttribute("data-set", set.id);
                    Element name = AuiDom.create(document, "div", "n");
                    name.setTextContent(set.id.equals(activeId) ? t("minesystem.goals.line.current", set.title) : set.title);
                    row.appendChild(name);
                    sets.appendChild(row);
                    if (!selected) continue;
                    for (GoalSet.Chapter chapter : set.chaptersInOrder()) {
                        List<BaseGoal> nodes = set.nodesIn(chapter.id);
                        if (nodes.isEmpty()) continue;
                        int done = 0;
                        int unclaimed = 0;
                        for (BaseGoal goal : nodes) {
                            if (progress != null && progress.isCompleted(goal.id)) {
                                done++;
                                if (isUnclaimed(set, goal, progress)) unclaimed++;
                            }
                        }
                        Element chapterRow = AuiDom.create(document, "div",
                                chapter.id.equals(selectedChapter) ? "goal-chapter picked" : "goal-chapter");
                        chapterRow.setAttribute("data-chapter", chapter.id);
                        Element label = AuiDom.create(document, "span", "n");
                        label.setTextContent(chapter.title);
                        chapterRow.appendChild(label);
                        Element count = AuiDom.create(document, "span", "d");
                        count.setTextContent(chapterCountText(done, nodes.size(), unclaimed));
                        chapterRow.appendChild(count);
                        sets.appendChild(chapterRow);
                    }
                }
                AuiDom.childrenChanged(sets);
            }
        });
        Element status = byId(document, STATUS_ID);
        if (status == null) return;
        if (selectedSet == null || progress == null) {
            AuiDom.setText(status, t("minesystem.goals.loading"));
        } else {
            AuiDom.setText(status, Component.translatable("minesystem.goals.progress",
                    selectedSet.title, progress.completionPercent(selectedSet)).getString());
        }
    }

    private static boolean updateSetListInPlace(Element sets, String activeId, GoalProgress progress) {
        var available = GoalRegistry.available().values();
        List<Element> existingRows = sets.getChildren();
        int idx = 0;
        for (GoalSet set : available) {
            if (idx >= existingRows.size()) return false;
            Element row = existingRows.get(idx++);
            if (!set.id.equals(row.getAttribute("data-set"))) return false;
            boolean selected = set.id.equals(selectedSetId);
            row.setAttribute("class", selected ? "goal-set selected" : "goal-set");
            Element name = row.querySelector(".n");
            if (name != null) {
                AuiDom.setText(name, set.id.equals(activeId) ? t("minesystem.goals.line.current", set.title) : set.title);
            }
            if (!selected) continue;
            for (GoalSet.Chapter chapter : set.chaptersInOrder()) {
                List<BaseGoal> nodes = set.nodesIn(chapter.id);
                if (nodes.isEmpty()) continue;
                if (idx >= existingRows.size()) return false;
                Element chapterRow = existingRows.get(idx++);
                if (!chapter.id.equals(chapterRow.getAttribute("data-chapter"))) return false;
                chapterRow.setAttribute("class", chapter.id.equals(selectedChapter) ? "goal-chapter picked" : "goal-chapter");
                int done = 0;
                int unclaimed = 0;
                for (BaseGoal goal : nodes) {
                    if (progress != null && progress.isCompleted(goal.id)) {
                        done++;
                        if (isUnclaimed(set, goal, progress)) unclaimed++;
                    }
                }
                Element count = chapterRow.querySelector(".d");
                if (count != null) AuiDom.setText(count, chapterCountText(done, nodes.size(), unclaimed));
            }
        }
        return idx == existingRows.size();
    }

    static String chapterCountText(int done, int total, int unclaimed) {
        return unclaimed > 0
                ? t("minesystem.goals.chapterUnclaimed", done, total, unclaimed)
                : done + "/" + total;
    }

    public static final String ACTIVATE_ID = "activate";
    public static final String GRAPH_ID = "graph";
    /** Rebuilds tab state and returns the tab that can actually show content. */
    private static GoalPresentation.Tab effectiveTab(GoalSet set, GoalProgress progress) {
        return selectedTab == null ? GoalPresentation.Tab.INCOMPLETE : selectedTab;
    }

    private static void renderTabs(Document document, GoalSet set, GoalProgress progress) {
        GoalPresentation.Tab tab = effectiveTab(set, progress);
        for (GoalPresentation.Tab candidate : GoalPresentation.Tab.values()) {
            Element button = byId(document, tabButtonId(candidate));
            if (button == null) continue;
            boolean active = candidate == tab;
            setClassPresent(button, "active", active);
            button.setAttribute("aria-selected", String.valueOf(active));
        }
    }

    private static void setClassPresent(Element element, String token, boolean present) {
        if (element == null) return;
        String cls = element.getAttribute("class");
        List<String> parts = new ArrayList<>();
        if (cls != null && !cls.isBlank()) {
            for (String part : cls.trim().split("\\s+")) {
                if (!part.isEmpty() && !token.equals(part)) parts.add(part);
            }
        }
        if (present) parts.add(token);
        element.setAttribute("class", String.join(" ", parts));
    }

    /** Right column: the active line's nodes plus any open branch choice. */
    /** Renders the selected set projection; it may be inactive and is never activated by viewing. */
    public static void renderDetail(Document document, GoalSet set, GoalProgress progress) {
        Element detail = byId(document, DETAIL_ID);
        if (detail == null) return;
        if (set == null || progress == null) {
            detail.getClassList().remove("aisys-stagger");
            AuiDom.setText(detail, set == null ? Component.translatable("minesystem.goals.none").getString()
                    : t("minesystem.goals.loading"));
            Element graph = byId(document, GRAPH_ID);
            if (graph != null) graph.setTextContent("");
            return;
        }
        List<BaseGoal> available = progress.available(set);
        Document.runWithContext(document, () -> {
            focusedNodeElement = null;
            if (focusedNode != null) {
                BaseGoal pointed = set.node(focusedNode);
                if (pointed != null) {
                    selectChapter(pointed.chapter);
                    selectedTab = tabOf(set, pointed, progress);
                }
            }
            renderGraph(document, set, progress, available);
            GoalPresentation.Tab tab = effectiveTab(set, progress);
            renderTabs(document, set, progress);

            List<Map.Entry<String, List<BaseGoal>>> openChoices = new ArrayList<>();
            for (Map.Entry<String, List<BaseGoal>> group : set.branchGroups().entrySet()) {
                if (tab == GoalPresentation.Tab.INCOMPLETE && progress.isOpenChoice(set, group.getKey())) {
                    openChoices.add(group);
                }
            }
            List<ChapterGroup> groupsToRender = new ArrayList<>();
            List<List<BaseGoal>> visiblePerGroup = new ArrayList<>();
            List<BaseGoal> flatGoals = new ArrayList<>();
            for (ChapterGroup group : visibleGroups(set, progress)) {
                List<BaseGoal> visible = group.nodes().stream().filter(goal ->
                        tabOf(set, goal, progress) == tab)
                        .toList();
                if (visible.isEmpty()) continue;
                groupsToRender.add(group);
                visiblePerGroup.add(visible);
                flatGoals.addAll(visible);
            }

            if (openChoices.isEmpty() && !flatGoals.isEmpty() && updateDetailNodesInPlace(detail, set, progress, available, groupsToRender, flatGoals)) {
                setClassPresent(detail, "aisys-stagger", false);
                return;
            }

            boolean hadNodes = !detail.querySelectorAll(".node").isEmpty();
            detail.setTextContent("");
            for (Map.Entry<String, List<BaseGoal>> group : openChoices) {
                detail.appendChild(choiceBox(document, group.getKey(), group.getValue()));
            }
            int nodeIndex = 0;
            for (int g = 0; g < groupsToRender.size(); g++) {
                ChapterGroup group = groupsToRender.get(g);
                Element head = AuiDom.create(document, "div", "chapter");
                head.setTextContent(chapterLabel(group, progress));
                detail.appendChild(head);
                for (BaseGoal goal : visiblePerGroup.get(g)) {
                    Element node = nodeBox(document, set, progress, available, goal);
                    if (hadNodes) {
                        node.setInlineStyleProperty("animation-delay", (Math.min(nodeIndex++, 7) * 35) + "ms");
                    }
                    detail.appendChild(node);
                }
            }
            setClassPresent(detail, "aisys-stagger", hadNodes && !flatGoals.isEmpty());
            if (detail.getFirstChild() == null) {
                Element empty = AuiDom.create(document, "div", "m");
                empty.setTextContent(t("minesystem.goals.emptyTab", GoalPresentation.tabLabel(tab)));
                detail.appendChild(empty);
            }
            AuiDom.childrenChanged(detail);
        });
    }

    private static boolean updateDetailNodesInPlace(Element detail, GoalSet set, GoalProgress progress,
                                                    List<BaseGoal> available, List<ChapterGroup> groupsToRender,
                                                    List<BaseGoal> flatGoals) {
        if (detail.querySelector(".choice") != null) return false;
        List<Element> existingNodes = detail.querySelectorAll(".node");
        if (existingNodes.size() != flatGoals.size()) return false;
        for (int i = 0; i < flatGoals.size(); i++) {
            String expectedId = flatGoals.get(i).id;
            if (expectedId == null || !expectedId.equals(existingNodes.get(i).getAttribute("data-node-id"))) {
                return false;
            }
        }
        List<Element> heads = detail.querySelectorAll(".chapter");
        if (heads.size() != groupsToRender.size()) return false;
        for (int i = 0; i < groupsToRender.size(); i++) {
            AuiDom.setText(heads.get(i), chapterLabel(groupsToRender.get(i), progress));
        }
        for (int i = 0; i < flatGoals.size(); i++) {
            BaseGoal goal = flatGoals.get(i);
            Element node = existingNodes.get(i);
            boolean done = progress.isCompleted(goal.id);
            boolean open = available.contains(goal);
            boolean unclaimed = isUnclaimed(set, goal, progress);
            String cls = GoalPresentation.nodeClass(done, unclaimed, open);
            if (goal.id.equals(focusedNode)) {
                focusedNodeElement = node;
                cls += " focused";
            }
            node.setAttribute("class", cls);
        }
        return true;
    }

    /**
     * Dependency graph from requires and optional source coordinates.
     *
     * <p>Links and stars are painted on one canvas in the graph's own pixel space. They used to be DOM
     * strips rotated by CSS, with lengths and angles taken from percentages of two different axes on a
     * wide, short box, and stars centred by a translate(-50%) that AUI resolves only once - so lines
     * missed their stars. Each star keeps an invisible button over it for clicks and focus; the button
     * is centred with fixed negative margins, not a translate.
     */
    private static void renderGraph(Document document, GoalSet set, GoalProgress progress,
                                   List<BaseGoal> available) {
        Element graph = byId(document, GRAPH_ID);
        if (graph == null) return;
        List<BaseGoal> nodes = selectedChapter == null ? set.nodes : set.nodesIn(selectedChapter);
        Map<String, GoalGraphLayout.Point> all = GoalGraphLayout.layout(set);
        List<BaseGoal> valid = nodes.stream().filter(goal -> all.containsKey(goal.id)).toList();
        if (valid.isEmpty()) { graph.setTextContent(""); GRAPH_SCENES.remove(document); return; }
        double minX = valid.stream().mapToDouble(goal -> all.get(goal.id).x()).min().orElse(0);
        double maxX = valid.stream().mapToDouble(goal -> all.get(goal.id).x()).max().orElse(0);
        double minY = valid.stream().mapToDouble(goal -> all.get(goal.id).y()).min().orElse(0);
        double maxY = valid.stream().mapToDouble(goal -> all.get(goal.id).y()).max().orElse(0);
        // Layout units, origin at the chapter's top-left. Both axes share one scale when painted, so
        // the chapter keeps the proportions it has in the FTB quest book instead of being stretched to
        // whatever box it lands in.
        Map<String, double[]> normalized = new java.util.LinkedHashMap<>();
        for (BaseGoal goal : valid) {
            GoalGraphLayout.Point point = all.get(goal.id);
            normalized.put(goal.id, new double[]{point.x() - minX, point.y() - minY});
        }
        double spanX = maxX - minX, spanY = maxY - minY;
        List<GraphLink> links = new java.util.ArrayList<>();
        for (BaseGoal goal : valid) {
            if (goal.requires == null) continue;
            boolean goalDone = progress.isCompleted(goal.id);
            boolean goalOpen = available.contains(goal);
            boolean goalUnclaimed = isUnclaimed(set, goal, progress);
            boolean goalFocused = goal.id.equals(focusedNode);
            for (String dep : goal.requires) {
                double[] a = normalized.get(dep), b = normalized.get(goal.id);
                if (a == null || b == null) continue;
                boolean linkDone = progress.isCompleted(dep) && goalDone;
                String linkState = linkDone ? "done"
                        : (goalOpen || goalUnclaimed || goalFocused ? "avail" : "locked");
                links.add(new GraphLink(a[0], a[1], b[0], b[1], linkDone, linkState));
            }
        }
        List<GraphStar> stars = new java.util.ArrayList<>();
        Document.runWithContext(document, () -> {
            graph.setTextContent("");
            Element canvas = AuiDom.create(document, "canvas", "graph-canvas");
            canvas.setAttribute("id", GRAPH_CANVAS_ID);
            canvas.setAttribute("aria-hidden", "true");
            int[] bitmap = graphBitmap(null, graph);
            canvas.setAttribute("width", String.valueOf(bitmap[0]));
            canvas.setAttribute("height", String.valueOf(bitmap[1]));
            graph.appendChild(canvas);
            for (BaseGoal goal : valid) {
                double[] point = normalized.get(goal.id);
                boolean done = progress.isCompleted(goal.id);
                boolean open = available.contains(goal);
                boolean unclaimed = isUnclaimed(set, goal, progress);
                String state = done ? (unclaimed ? "unclaimed" : "done") : open ? "available" : "locked";
                boolean focused = goal.id.equals(focusedNode);
                stars.add(new GraphStar(point[0], point[1], state, focused));
                Element star = AuiDom.create(document, "button", "graph-node " + state + (focused ? " focused" : ""));
                star.setAttribute("type", "button");
                star.setAttribute("data-node", goal.id);
                String title = goal.title == null ? goal.id : goal.title;
                star.setAttribute("title", title);
                star.setAttribute("aria-label", title);
                graph.appendChild(star);
            }
            AuiDom.childrenChanged(graph);
        });
        String chapterKey = selectedChapter != null ? selectedChapter : (set.id != null ? set.id : "all");
        GRAPH_SCENES.put(document, new GraphScene(chapterKey, List.copyOf(links), List.copyOf(stars), spanX, spanY));
        paintGraph(document);
    }

    public static final String GRAPH_CANVAS_ID = "graphCanvas";
    /**
     * Logical canvas pixels per CSS pixel. ApricityUI 1.3.x natively scales every {@code <canvas>}
     * backing bitmap by {@code Canvas.getDeviceScale()} and synchronizes its logical surface to
     * {@code Box.of(canvas).innerSize()} on every draw pass, so oversampling here would fight
     * {@code syncSurfaceToLayout()} and force a full reallocation + CPU redraw + GPU upload every frame.
     */
    static final int GRAPH_OVERSAMPLE = 1;
    static final int GRAPH_BITMAP_SIDE_MAX = 4096;
    static final int GRAPH_BITMAP_PIXELS_MAX = 4_194_304;
    /** Link and star coordinates are layout units from the chapter's top-left corner. */
    record GraphLink(double x1, double y1, double x2, double y2, boolean done, String state) { }
    record GraphStar(double x, double y, String state, boolean focused) { }
    /** Holds no elements: scenes are weakly keyed by document, and an element would pin its document. */
    record GraphScene(String chapterId, List<GraphLink> links, List<GraphStar> stars, double spanX, double spanY) { }

    /** Clear space between the outermost stars (and the focus ring) and the panel edge, in CSS px. */
    static final double GRAPH_PAD_X = 24;
    static final double GRAPH_PAD_Y = 20;
    /** Largest distance one layout unit may take, so a three-star chapter is not blown up to fill the panel. */
    static final double GRAPH_UNIT_MAX = 56;
    static final double GRAPH_HEIGHT_MIN = 120;
    /** Share of the content column the graph may take before tall chapters shrink to fit instead. */
    static final double GRAPH_HEIGHT_SHARE = 0.55;

    /**
     * One uniform scale for both axes, centred in the box: {scale, offsetX, offsetY}. Using the same
     * scale for x and y is what keeps the star map in its real proportions.
     */
    static double[] graphTransform(double width, double height, double spanX, double spanY) {
        double fitX = spanX > 0 ? Math.max(0, width - 2 * GRAPH_PAD_X) / spanX : Double.POSITIVE_INFINITY;
        double fitY = spanY > 0 ? Math.max(0, height - 2 * GRAPH_PAD_Y) / spanY : Double.POSITIVE_INFINITY;
        double scale = Math.min(GRAPH_UNIT_MAX, Math.min(fitX, fitY));
        return new double[]{scale, (width - spanX * scale) / 2, (height - spanY * scale) / 2};
    }

    /**
     * The graph panel height that shows the chapter at its own proportions across the given width:
     * wide chapters get a low strip, tall ones grow up to a share of the column and then shrink to fit.
     */
    static double graphHeightFor(double width, double columnHeight, double spanX, double spanY) {
        double scale = spanX > 0 ? Math.min(GRAPH_UNIT_MAX, Math.max(0, width - 2 * GRAPH_PAD_X) / spanX) : GRAPH_UNIT_MAX;
        double wanted = spanY * scale + 2 * GRAPH_PAD_Y;
        double cap = Math.max(GRAPH_HEIGHT_MIN, columnHeight * GRAPH_HEIGHT_SHARE);
        return Math.round(Math.max(GRAPH_HEIGHT_MIN, Math.min(cap, wanted)));
    }

    /**
     * Sizes the graph panel to the selected chapter's proportions. Called by the goals screen before
     * {@link #fitGraph}; reads committed geometry without forcing a synchronous hit-test flush and
     * writes only when the height moves by more than a pixel.
     */
    public static void fitGraphHeight(Document document) {
        GraphScene scene = GRAPH_SCENES.get(document);
        Element graph = byId(document, GRAPH_ID);
        if (scene == null || graph == null) return;
        double[] rect = committedElementSize(graph);
        Element column = graph.parentElement;
        double[] columnRect = column == null ? null : committedElementSize(column);
        if (rect == null || columnRect == null || !(rect[0] > 0) || !(columnRect[1] > 0)) return;
        double wanted = graphHeightFor(rect[0], columnRect[1], scene.spanX(), scene.spanY());
        if (Math.abs(wanted - rect[1]) <= 1.0) return;
        String value = ((long) wanted) + "px";
        if (value.equals(graph.getInlineStylePropertyValue("height"))) return;
        graph.setInlineStyleProperty("height", value);
        graph.setInlineStyleProperty("flex", "0 0 " + value);
        AuiDom.touch(graph);
    }
    private static final Map<Document, GraphScene> GRAPH_SCENES = new java.util.WeakHashMap<>();

    /** Reads an element's committed border-box without triggering {@code Document.ensureGeometryForInput()}. */
    private static double[] committedElementSize(Element element) {
        if (element == null) return null;
        var committed = element.getLayout().getCommittedRect();
        if (committed != null) {
            if (!committed.isDisplayed()) return null;
            var size = committed.getElementSize();
            if (size != null && Double.isFinite(size.width()) && Double.isFinite(size.height())
                    && size.width() > 0 && size.height() > 0) {
                return new double[]{size.width(), size.height()};
            }
            return null;
        }
        var rect = element.getBoundingClientRect();
        if (rect == null || !Double.isFinite(rect.width) || !Double.isFinite(rect.height)
                || !(rect.width > 0) || !(rect.height > 0)) {
            return null;
        }
        return new double[]{rect.width, rect.height};
    }

    /**
     * Reads the CSS inner size that ApricityUI's {@code Canvas.syncSurfaceToLayout()} uses, keeping
     * canvas storage and hit targets aligned with {@code #graph}'s padding box (inside its 1px border).
     */
    private static double[] graphCanvasSize(Element canvas, Element graph) {
        if (graph != null) {
            var graphCommitted = graph.getLayout().getCommittedRect();
            if (graphCommitted != null && !graphCommitted.isDisplayed()) return null;
        }
        if (canvas != null) {
            var canvasCommitted = canvas.getLayout().getCommittedRect();
            if (canvasCommitted != null) {
                if (!canvasCommitted.isDisplayed()) return null;
                var inner = com.sighs.apricityui.layout.Box.of(canvas).innerSize();
                if (inner != null && Double.isFinite(inner.width()) && Double.isFinite(inner.height())
                        && inner.width() > 0 && inner.height() > 0) {
                    return new double[]{inner.width(), inner.height()};
                }
                var sz = canvasCommitted.getElementSize();
                if (sz != null && Double.isFinite(sz.width()) && Double.isFinite(sz.height())
                        && sz.width() > 0 && sz.height() > 0) {
                    return new double[]{sz.width(), sz.height()};
                }
            }
        }
        if (graph != null) {
            var graphCommitted = graph.getLayout().getCommittedRect();
            if (graphCommitted != null && graphCommitted.isDisplayed()) {
                var inner = com.sighs.apricityui.layout.Box.of(graph).innerSize();
                if (inner != null && Double.isFinite(inner.width()) && Double.isFinite(inner.height())
                        && inner.width() > 0 && inner.height() > 0) {
                    return new double[]{inner.width(), inner.height()};
                }
                var sz = graphCommitted.getElementSize();
                if (sz != null && Double.isFinite(sz.width()) && Double.isFinite(sz.height())
                        && sz.width() > 0 && sz.height() > 0) {
                    return new double[]{sz.width(), sz.height()};
                }
            }
        }
        return null;
    }

    /** The logical canvas dimensions for the graph's current box, or a safe default while layout is pending. */
    private static int[] graphBitmap(Element canvas, Element graph) {
        double[] box = graphCanvasSize(canvas, graph);
        return box == null ? graphBitmapSize(0, 0) : graphBitmapSize(box[0], box[1]);
    }

    /** Bounds pending, narrow, resized and pathological graph allocations while preserving aspect ratio. */
    static int[] graphBitmapSize(double width, double height) {
        width = Double.isFinite(width) && width > 0 ? Math.min(width, 1_000_000) : 600;
        height = Double.isFinite(height) && height > 0 ? Math.min(height, 1_000_000) : 150;
        double pixelsWide = width * GRAPH_OVERSAMPLE;
        double pixelsHigh = height * GRAPH_OVERSAMPLE;
        double scale = Math.min(1.0, Math.min(GRAPH_BITMAP_SIDE_MAX / pixelsWide,
                GRAPH_BITMAP_SIDE_MAX / pixelsHigh));
        scale = Math.min(scale, Math.sqrt(GRAPH_BITMAP_PIXELS_MAX / (pixelsWide * pixelsHigh)));
        return new int[]{(int) Math.max(1, Math.round(pixelsWide * scale)),
                (int) Math.max(1, Math.round(pixelsHigh * scale))};
    }

    /**
     * Matches canvas storage to the graph box and repaints for either geometry or theme changes.
     * Called before the native screen render; it is a strict no-op once layout, backing bitmap,
     * and theme match so steady frames incur zero surface reallocation, CPU rasterization, or
     * GPU texture uploads.
     */
    public static void fitGraph(Document document) {
        paintLegend(document);
        Element graph = byId(document, GRAPH_ID);
        Element element = byId(document, GRAPH_CANVAS_ID);
        if (graph == null || !(element instanceof com.sighs.apricityui.element.Canvas canvas)) return;
        double[] box = graphCanvasSize(canvas, graph);
        if (box == null) return;
        int[] bitmap = graphBitmapSize(box[0], box[1]);
        double deviceScale = canvas.getDeviceScale();
        int expectedBitmapW = Math.max(1, (int) Math.round(Math.max(1.0, box[0]) * deviceScale));
        int expectedBitmapH = Math.max(1, (int) Math.round(Math.max(1.0, box[1]) * deviceScale));
        // Only write integer width/height attributes when the canvas diverges materially from its CSS
        // layout box (e.g., before the first drawCanvas() or in headless tests). Once AUI 1.3.2's
        // syncSurfaceToLayout() has sized the surface to exact fractional Box.innerSize(), leave its
        // backing store intact so integer attributes never fight fractional layout pixels.
        int scaleSlop = Math.max(1, (int) Math.ceil(deviceScale));
        boolean resized = Math.abs(canvas.getWidth() - bitmap[0]) > 1
                || Math.abs(canvas.getHeight() - bitmap[1]) > 1
                || Math.abs(canvas.getBitmapWidth() - expectedBitmapW) > scaleSlop
                || Math.abs(canvas.getBitmapHeight() - expectedBitmapH) > scaleSlop;
        String theme = graphTheme(document);
        if (resized) {
            canvas.setWidth(bitmap[0]);
            canvas.setHeight(bitmap[1]);
        }
        // Star positions and raster sharpness depend on both the CSS box and the actual backing bitmap.
        boolean moved = !graphBoxKey(box, canvas).equals(canvas.getAttribute("data-box"));
        if (!resized && !moved && theme.equals(canvas.getAttribute("data-theme"))) return;
        paintGraph(document);
    }

    private static String graphBoxKey(double[] box, com.sighs.apricityui.element.Canvas canvas) {
        if (box == null || !(box[0] > 0) || !(box[1] > 0)) return "pending";
        return Math.round(box[0]) + "x" + Math.round(box[1])
                + "@" + canvas.getBitmapWidth() + "x" + canvas.getBitmapHeight();
    }

    private static String graphTheme(Document document) {
        return AisysPageTheme.isNight(document) ? "night" : "day";
    }

    /**
     * Paints links under stars with one uniform scale ({@link #graphTransform}), centred in the box,
     * and moves each click target onto its star.
     */
    static void paintGraph(Document document) {
        GraphScene scene = GRAPH_SCENES.get(document);
        Element element = byId(document, GRAPH_CANVAS_ID);
        if (scene == null || !(element instanceof com.sighs.apricityui.element.Canvas canvas)) return;
        var ctx = canvas.getContext("2d");
        if (ctx == null) return;
        boolean night = "night".equals(graphTheme(document));
        Element graph = byId(document, GRAPH_ID);
        double[] box = graphCanvasSize(canvas, graph);
        double deviceScale = Math.max(0.1, canvas.getDeviceScale());
        double logicalW = Math.max(1.0, canvas.getBitmapWidth() / deviceScale);
        double logicalH = Math.max(1.0, canvas.getBitmapHeight() / deviceScale);
        double width = box != null ? box[0] : logicalW;
        double height = box != null ? box[1] : logicalH;
        double[] t = graphTransform(width, height, scene.spanX(), scene.spanY());
        double scale = t[0], offsetX = t[1], offsetY = t[2];
        // Click targets (appended in star order) follow the same transform, as percentages of their box.
        List<Element> targets = graph == null ? List.of() : graph.getChildren().stream()
                .filter(child -> child.getAttribute("data-node") != null).toList();
        for (int i = 0; i < targets.size() && i < scene.stars().size(); i++) {
            GraphStar star = scene.stars().get(i);
            Element target = targets.get(i);
            String left = String.format(java.util.Locale.ROOT, "%.3f%%", (offsetX + star.x() * scale) / width * 100);
            String top = String.format(java.util.Locale.ROOT, "%.3f%%", (offsetY + star.y() * scale) / height * 100);
            if (!left.equals(target.getInlineStylePropertyValue("left"))) target.setInlineStyleProperty("left", left);
            if (!top.equals(target.getInlineStylePropertyValue("top"))) target.setInlineStyleProperty("top", top);
        }
        ctx.clearRect(0, 0, Math.max(logicalW, width) + 2.0, Math.max(logicalH, height) + 2.0);
        ctx.save();
        ctx.scale(logicalW / width, logicalH / height);
        StarMapPainter.render(ctx, width, height, scale, offsetX, offsetY, scene, night);
        ctx.restore();
        canvas.setAttribute("data-theme", night ? "night" : "day");
        canvas.setAttribute("data-box", graphBoxKey(box, canvas));
        AuiDom.touch(element);
    }

    /**
     * Opus Celestial Astrolabe & Constellation Chart renderer (OPUS_STARMAP_SPEC_189).
     * Pure deterministic 2D canvas software primitives, pre-rendered once per scene/resize/theme.
     */
    private static final class StarMapPainter {
        private static final double TAU = Math.PI * 2.0;

        private record Palette(
                int[] bgTop, int[] bgBottom,
                int[] bgCornerWarm, double bgCornerWarmA,
                int[] vignette, double vignetteA,
                int[] nebulaDone, double nebulaDoneA,
                int[] nebulaActive, double nebulaActiveA,
                String gridArc, String gridAxis, String gridTick,
                String compassPip, String compassLetter, String bracket,
                int[] dustCool, double dustCoolLo, double dustCoolHi,
                int[] dustWarm, double dustWarmLo, double dustWarmHi,
                double star4Alpha,
                String edgeDoneGlow, String edgeDoneCore, int[] edgeDoneChevronRgb, String edgeDoneChevron,
                String edgeAvailGlow, String edgeAvailCore,
                String edgeLockedLine, String edgeLockedPip,
                int[] doneHalo, double doneHaloA, String doneRim, String doneFill, String doneCore,
                int[] unclHalo, double unclHaloA, String unclRingA, String unclRingB, String unclFill, String unclSparkle,
                int[] availHalo, double availHaloA, String availRim, String availFill, String availCore,
                String lockOutline, String lockCore,
                String focusRing, String focusTick, int[] focusHalo, double focusHaloA
        ) { }

        private static final Palette NIGHT = new Palette(
                new int[]{27, 33, 54}, new int[]{36, 42, 60},
                new int[]{217, 164, 65}, 0.045,
                new int[]{10, 12, 22}, 0.34,
                new int[]{217, 164, 65}, 0.10,
                new int[]{157, 184, 230}, 0.08,
                "rgba(200,216,245,0.07)", "rgba(200,216,245,0.10)", "rgba(200,216,245,0.12)",
                "rgba(242,209,107,0.32)", "rgba(200,216,245,0.22)", "rgba(217,164,65,0.30)",
                new int[]{163, 170, 194}, 0.15, 0.40,
                new int[]{242, 209, 107}, 0.18, 0.45,
                0.30,
                "rgba(154,202,159,0.16)", "rgba(196,206,140,0.92)", new int[]{242, 209, 107}, "rgba(242,209,107,0.95)",
                "rgba(157,184,230,0.14)", "rgba(157,184,230,0.85)",
                "rgba(83,97,126,0.55)", "rgba(163,170,194,0.50)",
                new int[]{217, 164, 65}, 0.30, "rgba(217,164,65,1)", "rgba(217,164,65,0.92)", "rgba(255,244,214,1)",
                new int[]{242, 209, 107}, 0.34, "rgba(242,209,107,0.95)", "rgba(217,164,65,0.55)", "rgba(242,209,107,1)", "rgba(255,250,230,0.95)",
                new int[]{157, 184, 230}, 0.24, "rgba(157,184,230,1)", "rgba(157,184,230,0.88)", "rgba(240,246,255,1)",
                "rgba(163,170,194,0.45)", "rgba(163,170,194,0.80)",
                "rgba(217,164,65,0.95)", "rgba(242,209,107,0.95)", new int[]{217, 164, 65}, 0.18
        );

        private static final Palette DAY = new Palette(
                new int[]{252, 251, 250}, new int[]{243, 239, 228},
                new int[]{180, 123, 32}, 0.05,
                new int[]{140, 110, 65}, 0.13,
                new int[]{217, 164, 65}, 0.12,
                new int[]{111, 143, 191}, 0.07,
                "rgba(140,110,65,0.10)", "rgba(140,110,65,0.13)", "rgba(140,110,65,0.16)",
                "rgba(180,123,32,0.40)", "rgba(140,110,65,0.30)", "rgba(180,123,32,0.38)",
                new int[]{118, 116, 138}, 0.12, 0.24,
                new int[]{180, 123, 32}, 0.14, 0.28,
                0.22,
                "rgba(86,132,106,0.16)", "rgba(86,132,106,0.95)", new int[]{180, 123, 32}, "rgba(180,123,32,0.95)",
                "rgba(191,205,227,0.45)", "rgba(111,143,191,0.90)",
                "rgba(118,116,138,0.38)", "rgba(118,116,138,0.45)",
                new int[]{217, 164, 65}, 0.26, "rgba(180,123,32,1)", "rgba(217,164,65,0.95)", "rgba(255,248,226,1)",
                new int[]{217, 164, 65}, 0.28, "rgba(180,123,32,0.95)", "rgba(217,164,65,0.60)", "rgba(217,164,65,1)", "rgba(180,123,32,1)",
                new int[]{111, 143, 191}, 0.18, "rgba(84,112,160,1)", "rgba(111,143,191,0.92)", "rgba(246,249,255,1)",
                "rgba(118,116,138,0.45)", "rgba(118,116,138,0.80)",
                "rgba(180,123,32,0.95)", "rgba(180,123,32,0.95)", new int[]{217, 164, 65}, 0.16
        );

        private record ProjectedStar(double nx, double ny, String state, boolean focused) { }
        private record ProjectedLink(double ax, double ay, double bx, double by, double len, String state) { }
        private static final class Cluster {
            double sumX, sumY;
            int count;
            Cluster(double x, double y) { this.sumX = x; this.sumY = y; this.count = 1; }
            double cx() { return sumX / count; }
            double cy() { return sumY / count; }
        }

        static void render(com.sighs.apricityui.canvas.CanvasRenderingContext2D ctx,
                           double w, double h, double scale, double offsetX, double offsetY,
                           GraphScene scene, boolean night) {
            Palette p = night ? NIGHT : DAY;
            ctx.setLineCap("round");
            ctx.setLineJoin("round");

            double gs = clamp(scale / 36.0, 0.58, 1.15);
            double rBase = Math.min(6.2 * gs, 0.30 * scale);
            double rHalo = Math.min(rBase * 2.1, 0.48 * scale);
            String detail = scale >= 22.0 ? "full" : (scale >= 13.0 ? "reduced" : "minimal");
            if ("minimal".equals(detail)) rHalo = rBase * 1.6;

            List<ProjectedStar> stars = new ArrayList<>(scene.stars().size());
            for (GraphStar s : scene.stars()) {
                stars.add(new ProjectedStar(offsetX + s.x() * scale, offsetY + s.y() * scale, s.state(), s.focused()));
            }
            List<ProjectedLink> links = new ArrayList<>(scene.links().size());
            for (GraphLink l : scene.links()) {
                double ax = offsetX + l.x1() * scale, ay = offsetY + l.y1() * scale;
                double bx = offsetX + l.x2() * scale, by = offsetY + l.y2() * scale;
                links.add(new ProjectedLink(ax, ay, bx, by, Math.hypot(bx - ax, by - ay), l.state()));
            }

            drawBackdrop(ctx, p, w, h, scale, stars, detail);
            drawAstrolabe(ctx, p, w, h, scale, gs, stars, detail);
            drawDust(ctx, p, w, h, rBase, stars, links, scene.chapterId(), night);
            drawEdges(ctx, p, links, gs, rBase, detail);
            drawFocusUnderlays(ctx, p, w, h, stars, rBase);
            drawNodes(ctx, p, w, h, stars, rBase, rHalo, gs, detail);
            drawReticles(ctx, p, w, h, stars, rBase, gs, detail);
            coreGuaranteePass(ctx, p, stars);
            midpointGuaranteePass(ctx, p, links, stars);
        }

        private static void drawBackdrop(com.sighs.apricityui.canvas.CanvasRenderingContext2D ctx, Palette p,
                                         double w, double h, double scale, List<ProjectedStar> stars, String detail) {
            // 1a opaque stepped vertical gradient
            for (int i = 0; i < 16; i++) {
                double t = (i + 0.5) / 16.0;
                ctx.setFillStyle(lerpRgb(p.bgTop, p.bgBottom, t));
                ctx.fillRect(0, i * h / 16.0, w, Math.ceil(h / 16.0) + 1.0);
            }
            // 1b warm corner wash
            softDisc(ctx, 0, 0, 0.45 * Math.max(w, h), p.bgCornerWarm, p.bgCornerWarmA);
            // 1c edge vignette
            double band = Math.min(28.0, 0.22 * h);
            double step = band / 8.0;
            for (int k = 0; k < 8; k++) {
                double alpha = p.vignetteA * Math.pow(1.0 - k / 8.0, 2.0) / 2.2;
                ctx.setFillStyle(rgba(p.vignette, alpha));
                ctx.fillRect(0, k * step, w, step + 0.5);
                ctx.fillRect(0, h - (k + 1) * step, w, step + 0.5);
                ctx.fillRect(k * step, 0, step + 0.5, h);
                ctx.fillRect(w - (k + 1) * step, 0, step + 0.5, h);
            }
            // 1d nebula / amber-aura blooms behind clusters
            boolean minimal = "minimal".equals(detail);
            double mergeR = Math.max(12.0, 2.2 * scale);
            List<Cluster> clusters = new ArrayList<>();
            for (ProjectedStar s : stars) {
                if (!"done".equals(s.state) && !"unclaimed".equals(s.state) && !s.focused) continue;
                Cluster best = null;
                double bestD = mergeR;
                for (Cluster c : clusters) {
                    double d = Math.hypot(s.nx - c.cx(), s.ny - c.cy());
                    if (d <= bestD) { bestD = d; best = c; }
                }
                if (best != null) {
                    best.sumX += s.nx;
                    best.sumY += s.ny;
                    best.count++;
                } else {
                    clusters.add(new Cluster(s.nx, s.ny));
                }
            }
            clusters.sort((a, b) -> Integer.compare(b.count, a.count));
            for (int i = 0; i < Math.min(6, clusters.size()); i++) {
                Cluster c = clusters.get(i);
                double rB = clamp(1.4 * scale + 6.0 * Math.sqrt(c.count), 18.0, 0.45 * h);
                double aB = p.nebulaDoneA * Math.min(1.0, 0.5 + 0.1 * c.count) * (minimal ? 0.7 : 1.0);
                softDisc(ctx, c.cx(), c.cy(), rB, p.nebulaDone, aB);
                if (!minimal) {
                    softDisc(ctx, c.cx() + 0.3 * rB, c.cy() - 0.2 * rB, 0.6 * rB, p.nebulaDone, aB * 0.6);
                }
            }
            int availCount = 0;
            for (ProjectedStar s : stars) {
                if (!"available".equals(s.state)) continue;
                if (availCount++ >= 8) break;
                softDisc(ctx, s.nx, s.ny, Math.min(1.2 * scale, 26.0), p.nebulaActive,
                        p.nebulaActiveA * (minimal ? 0.7 : 1.0));
            }
        }

        private static void drawAstrolabe(com.sighs.apricityui.canvas.CanvasRenderingContext2D ctx, Palette p,
                                          double w, double h, double scale, double gs,
                                          List<ProjectedStar> stars, String detail) {
            double cx = w / 2.0, cy = h / 2.0;
            if (!stars.isEmpty()) {
                double sx = 0, sy = 0;
                for (ProjectedStar s : stars) { sx += s.nx; sy += s.ny; }
                cx = sx / stars.size();
                cy = sy / stars.size();
            }
            double rMax = Math.hypot(Math.max(cx, w - cx), Math.max(cy, h - cy));
            double ringStep = clamp(0.9 * scale, 18.0, 46.0);
            ctx.setStrokeStyle(p.gridArc);
            ctx.setLineWidth(0.7);
            for (double r = ringStep; r < rMax; r += ringStep) {
                ctx.beginPath();
                ctx.arc(cx, cy, r, 0, TAU);
                ctx.stroke();
            }
            if ("full".equals(detail)) {
                ctx.setLineWidth(0.6);
                for (double mult : new double[]{1.5, 3.0}) {
                    double r = mult * ringStep;
                    ctx.save();
                    ctx.translate(cx, cy);
                    ctx.scale(1.0, 0.38);
                    ctx.beginPath();
                    ctx.arc(0, 0, r, 0, TAU);
                    ctx.stroke();
                    ctx.restore();
                }
            }
            // Equatorial axis + meridian
            ctx.setStrokeStyle(p.gridAxis);
            ctx.setLineWidth(0.6);
            ctx.beginPath();
            ctx.moveTo(6, cy);
            ctx.lineTo(w - 6, cy);
            ctx.moveTo(cx, 6);
            ctx.lineTo(cx, h - 6);
            ctx.stroke();

            // Broken / ticked outer degree ring
            double rDeg = Math.max(24.0, Math.min(Math.min(cx - 10, w - 10 - cx),
                    Math.min(Math.min(cy - 6, h - 6 - cy), 0.46 * h)));
            if (rDeg <= cx - 2 && rDeg <= w - 2 - cx && rDeg <= cy - 2 && rDeg <= h - 2 - cy) {
                ctx.setStrokeStyle(p.gridTick);
                ctx.setLineWidth(0.8);
                for (int k = 0; k < 12; k++) {
                    double a0 = Math.toRadians(k * 30.0 + 3.0);
                    ctx.beginPath();
                    ctx.arc(cx, cy, rDeg, a0, a0 + Math.toRadians(24.0));
                    ctx.stroke();
                }
                int stepDeg = "minimal".equals(detail) ? 15 : 5;
                for (int d = 0; d < 360; d += stepDeg) {
                    boolean major = d % 30 == 0;
                    double len = major ? 5.0 : 2.5;
                    double rad = Math.toRadians(d);
                    double cos = Math.cos(rad), sin = Math.sin(rad);
                    ctx.setLineWidth(major ? 1.0 : 0.7);
                    ctx.beginPath();
                    ctx.moveTo(cx + cos * rDeg, cy + sin * rDeg);
                    ctx.lineTo(cx + cos * (rDeg - len), cy + sin * (rDeg - len));
                    ctx.stroke();
                }
                // Compass pips N/E/S/W
                double[] cardAngles = {-90, 0, 90, 180};
                String[] cardLabels = {"N", "E", "S", "W"};
                double pipD = 2.6 * gs;
                for (int i = 0; i < 4; i++) {
                    double rad = Math.toRadians(cardAngles[i]);
                    double cos = Math.cos(rad), sin = Math.sin(rad);
                    double px = cx + cos * rDeg, py = cy + sin * rDeg;
                    if (px - pipD >= 2 && px + pipD <= w - 2 && py - pipD >= 2 && py + pipD <= h - 2) {
                        ctx.setFillStyle(p.compassPip);
                        ctx.beginPath();
                        ctx.moveTo(px, py - pipD);
                        ctx.lineTo(px + pipD, py);
                        ctx.lineTo(px, py + pipD);
                        ctx.lineTo(px - pipD, py);
                        ctx.closePath();
                        ctx.fill();
                    }
                    if ("full".equals(detail) && h >= 140) {
                        double lx = cx + cos * (rDeg - 11.0), ly = cy + sin * (rDeg - 11.0);
                        if (lx >= 8 && lx <= w - 8 && ly >= 8 && ly <= h - 8) {
                            ctx.setFillStyle(p.compassLetter);
                            ctx.setFont("9px serif");
                            ctx.setTextAlign("center");
                            ctx.setTextBaseline("middle");
                            ctx.fillText(cardLabels[i], lx, ly);
                        }
                    }
                }
            }

            // Corner observatory quadrant brackets
            double inset = clamp(Math.round(0.06 * h), 8.0, 12.0);
            double arm = clamp(0.12 * h, 12.0, 22.0);
            double qRad = arm * 0.62;
            double[][] corners = {
                    {inset, inset, 1, 1, 0},
                    {w - inset, inset, -1, 1, Math.PI / 2.0},
                    {w - inset, h - inset, -1, -1, Math.PI},
                    {inset, h - inset, 1, -1, 3.0 * Math.PI / 2.0}
            };
            for (double[] c : corners) {
                double vx = c[0], vy = c[1], sx = c[2], sy = c[3], aStart = c[4];
                ctx.setStrokeStyle(p.bracket);
                ctx.setLineWidth(1.0);
                ctx.beginPath();
                ctx.moveTo(vx, vy + sy * arm);
                ctx.lineTo(vx, vy);
                ctx.lineTo(vx + sx * arm, vy);
                ctx.stroke();

                ctx.save();
                ctx.setGlobalAlpha(0.7);
                ctx.setLineWidth(0.6);
                ctx.beginPath();
                ctx.arc(vx, vy, qRad, aStart, aStart + Math.PI / 2.0);
                ctx.stroke();
                for (int deg : new int[]{30, 45, 60}) {
                    double a = aStart + Math.toRadians(deg);
                    double ca = Math.cos(a), sa = Math.sin(a);
                    ctx.beginPath();
                    ctx.moveTo(vx + ca * qRad, vy + sa * qRad);
                    ctx.lineTo(vx + ca * (qRad - 2.0), vy + sa * (qRad - 2.0));
                    ctx.stroke();
                }
                ctx.restore();
            }
        }

        private static void drawDust(com.sighs.apricityui.canvas.CanvasRenderingContext2D ctx, Palette p,
                                     double w, double h, double rBase, List<ProjectedStar> stars,
                                     List<ProjectedLink> links, String chapterId, boolean night) {
            if (w <= 10 || h <= 10) return;
            long seed = fnv1a32((chapterId == null ? "all" : chapterId) + ":" + (night ? "night" : "day"));
            Mulberry32 rng = new Mulberry32(seed);
            int nDust = (int) clamp(Math.round(w * h / 2600.0), 30, 70);
            int nStars4 = (int) clamp(Math.round(w / 120.0), 6, 12);
            double excl = 16.0;

            int placed = 0, tries = 0;
            while (placed < nDust && tries < nDust * 12) {
                double px = 4.0 + rng.next() * (w - 8.0);
                double py = 4.0 + rng.next() * (h - 8.0);
                tries++;
                if (nearNodeOrMidpoint(px, py, stars, links, excl)) continue;
                double r = 0.45 + rng.next() * 0.7;
                boolean warm = rng.next() < 0.22;
                int[] rgb = warm ? p.dustWarm : p.dustCool;
                double lo = warm ? p.dustWarmLo : p.dustCoolLo;
                double hi = warm ? p.dustWarmHi : p.dustCoolHi;
                double alpha = lo + rng.next() * (hi - lo);
                ctx.setFillStyle(rgba(rgb, alpha));
                ctx.beginPath();
                ctx.arc(px, py, r, 0, TAU);
                ctx.fill();
                placed++;
            }

            placed = 0;
            tries = 0;
            while (placed < nStars4 && tries < nStars4 * 12) {
                double px = 4.0 + rng.next() * (w - 8.0);
                double py = 4.0 + rng.next() * (h - 8.0);
                tries++;
                if (nearNodeOrMidpoint(px, py, stars, links, excl)) continue;
                double arm = Math.min(1.8 + rng.next() * 1.4, 0.55 * rBase);
                ctx.setStrokeStyle(rgba(p.dustCool, p.star4Alpha));
                ctx.setLineWidth(0.6);
                ctx.beginPath();
                ctx.moveTo(px - arm, py);
                ctx.lineTo(px + arm, py);
                ctx.moveTo(px, py - arm);
                ctx.lineTo(px, py + arm);
                ctx.stroke();
                ctx.setFillStyle(rgba(p.dustWarm, p.star4Alpha));
                ctx.beginPath();
                ctx.arc(px, py, 0.5, 0, TAU);
                ctx.fill();
                placed++;
            }
        }

        private static boolean nearNodeOrMidpoint(double px, double py, List<ProjectedStar> stars,
                                                    List<ProjectedLink> links, double excl) {
            for (ProjectedStar s : stars) {
                if (Math.hypot(px - s.nx, py - s.ny) < excl) return true;
            }
            for (ProjectedLink l : links) {
                if (l.len < 0.5) continue;
                double mx = (l.ax + l.bx) * 0.5, my = (l.ay + l.by) * 0.5;
                if (Math.hypot(px - mx, py - my) < 5.0) return true;
            }
            return false;
        }

        private static void drawEdges(com.sighs.apricityui.canvas.CanvasRenderingContext2D ctx, Palette p,
                                      List<ProjectedLink> links, double gs, double rBase, String detail) {
            double gsEdge = Math.max(gs, 0.8);
            boolean minimal = "minimal".equals(detail);
            for (String passState : new String[]{"locked", "avail", "done"}) {
                for (ProjectedLink l : links) {
                    if (!passState.equals(l.state) || l.len < 0.5) continue;
                    double ux = (l.bx - l.ax) / l.len, uy = (l.by - l.ay) / l.len;
                    double nx = -uy, ny = ux;
                    double mx = (l.ax + l.bx) * 0.5, my = (l.ay + l.by) * 0.5;
                    switch (passState) {
                        case "done" -> {
                            ctx.setStrokeStyle(p.edgeDoneGlow);
                            ctx.setLineWidth(3.6 * gsEdge);
                            ctx.beginPath();
                            ctx.moveTo(l.ax, l.ay);
                            ctx.lineTo(l.bx, l.by);
                            ctx.stroke();

                            ctx.setStrokeStyle(p.edgeDoneCore);
                            ctx.setLineWidth(1.3 * gsEdge);
                            ctx.beginPath();
                            ctx.moveTo(l.ax, l.ay);
                            ctx.lineTo(l.bx, l.by);
                            ctx.stroke();

                            if (l.len >= 26.0 && !minimal) {
                                drawChevron(ctx, p, l, ux, uy, nx, ny, gs, rBase, true);
                            }
                        }
                        case "avail" -> {
                            ctx.setStrokeStyle(p.edgeAvailGlow);
                            ctx.setLineWidth(3.0 * gsEdge);
                            ctx.beginPath();
                            ctx.moveTo(l.ax, l.ay);
                            ctx.lineTo(l.bx, l.by);
                            ctx.stroke();

                            ctx.setStrokeStyle(p.edgeAvailCore);
                            ctx.setLineWidth(1.1 * gsEdge);
                            ctx.beginPath();
                            ctx.moveTo(l.ax, l.ay);
                            ctx.lineTo(l.bx, l.by);
                            ctx.stroke();

                            if (l.len >= 26.0 && !minimal) {
                                drawChevron(ctx, p, l, ux, uy, nx, ny, gs, rBase, false);
                            }
                        }
                        default -> {
                            ctx.setStrokeStyle(p.edgeLockedLine);
                            ctx.setLineWidth(0.9);
                            ctx.beginPath();
                            ctx.moveTo(l.ax, l.ay);
                            ctx.lineTo(l.bx, l.by);
                            ctx.stroke();

                            if (!minimal && l.len >= 20.0) {
                                ctx.save();
                                ctx.setGlobalAlpha(0.6);
                                ctx.setFillStyle(p.edgeLockedPip);
                                for (double d = 5.0; d < l.len - 2.0; d += 5.0) {
                                    ctx.beginPath();
                                    ctx.arc(l.ax + ux * d, l.ay + uy * d, 0.55, 0, TAU);
                                    ctx.fill();
                                }
                                ctx.restore();
                            }
                            ctx.setFillStyle(p.edgeLockedPip);
                            ctx.beginPath();
                            ctx.arc(mx, my, 1.1 * gsEdge, 0, TAU);
                            ctx.fill();
                        }
                    }
                }
            }
        }

        private static void drawChevron(com.sighs.apricityui.canvas.CanvasRenderingContext2D ctx, Palette p,
                                        ProjectedLink l, double ux, double uy, double nx, double ny,
                                        double gs, double rBase, boolean done) {
            double px = l.ax + 0.68 * (l.bx - l.ax);
            double py = l.ay + 0.68 * (l.by - l.ay);
            if (Math.hypot(px - l.bx, py - l.by) < rBase * 1.3) return;
            double s = clamp(2.4 * gs, 1.6, 3.0);
            if (done) {
                softDisc(ctx, px, py, s * 2.2, p.edgeDoneChevronRgb, 0.18);
                ctx.setFillStyle(p.edgeDoneChevron);
                ctx.beginPath();
                ctx.moveTo(px + ux * s * 1.4, py + uy * s * 1.4);
                ctx.lineTo(px + nx * s * 0.7, py + ny * s * 0.7);
                ctx.lineTo(px - ux * s * 0.9, py - uy * s * 0.9);
                ctx.lineTo(px - nx * s * 0.7, py - ny * s * 0.7);
                ctx.closePath();
                ctx.fill();
            } else {
                ctx.setStrokeStyle(p.edgeAvailCore);
                ctx.setLineWidth(1.0);
                ctx.beginPath();
                ctx.moveTo(px - ux * s + nx * s * 0.85, py - uy * s + ny * s * 0.85);
                ctx.lineTo(px + ux * s * 0.6, py + uy * s * 0.6);
                ctx.lineTo(px - ux * s - nx * s * 0.85, py - uy * s - ny * s * 0.85);
                ctx.stroke();
            }
        }

        private static void drawFocusUnderlays(com.sighs.apricityui.canvas.CanvasRenderingContext2D ctx, Palette p,
                                               double w, double h, List<ProjectedStar> stars, double rBase) {
            for (ProjectedStar s : stars) {
                if (!s.focused) continue;
                double outer = "unclaimed".equals(s.state) ? rBase * 1.18 * 2.15 : rBase * 1.55;
                double rf = fitR(Math.max(rBase * 2.35, outer + 2.0), s.nx, s.ny, w, h);
                softDisc(ctx, s.nx, s.ny, fitR(rf * 1.15, s.nx, s.ny, w, h), p.focusHalo, p.focusHaloA);
            }
        }

        private static void drawNodes(com.sighs.apricityui.canvas.CanvasRenderingContext2D ctx, Palette p,
                                      double w, double h, List<ProjectedStar> stars,
                                      double rBase, double rHalo, double gs, String detail) {
            for (String stateOrder : new String[]{"locked", "available", "done", "unclaimed"}) {
                for (ProjectedStar s : stars) {
                    if (s.focused || !stateOrder.equals(s.state)) continue;
                    drawNodeGlyph(ctx, p, w, h, s, rBase, rHalo, gs, detail);
                }
            }
            for (ProjectedStar s : stars) {
                if (s.focused) drawNodeGlyph(ctx, p, w, h, s, rBase, rHalo, gs, detail);
            }
        }

        private static void drawNodeGlyph(com.sighs.apricityui.canvas.CanvasRenderingContext2D ctx, Palette p,
                                          double w, double h, ProjectedStar s,
                                          double rBase, double rHalo, double gs, String detail) {
            boolean full = "full".equals(detail);
            boolean minimal = "minimal".equals(detail);
            switch (s.state) {
                case "done" -> {
                    softDisc(ctx, s.nx, s.ny, fitR(rHalo, s.nx, s.ny, w, h), p.doneHalo, p.doneHaloA);
                    if (full) {
                        ctx.setFillStyle(p.doneFill);
                        traceStarPath(ctx, s.nx, s.ny, rBase * 1.15, rBase * 0.42, 4, -Math.PI / 2.0);
                        ctx.fill();
                        ctx.save();
                        ctx.setGlobalAlpha(0.7);
                        traceStarPath(ctx, s.nx, s.ny, rBase * 0.72, rBase * 0.30, 4, -Math.PI / 4.0);
                        ctx.fill();
                        ctx.restore();
                    } else if (!minimal) {
                        ctx.setFillStyle(p.doneFill);
                        traceStarPath(ctx, s.nx, s.ny, rBase * 1.05, rBase * 0.38, 4, -Math.PI / 2.0);
                        ctx.fill();
                    } else {
                        ctx.setFillStyle(p.doneFill);
                        ctx.beginPath();
                        ctx.arc(s.nx, s.ny, rBase * 0.85, 0, TAU);
                        ctx.fill();
                    }
                    ctx.setStrokeStyle(p.doneRim);
                    ctx.setLineWidth(0.9);
                    ctx.beginPath();
                    ctx.arc(s.nx, s.ny, rBase * 0.55, 0, TAU);
                    ctx.stroke();

                    ctx.setFillStyle(p.doneCore);
                    ctx.beginPath();
                    ctx.arc(s.nx, s.ny, Math.max(0.9, rBase * 0.28), 0, TAU);
                    ctx.fill();
                }
                case "unclaimed" -> {
                    double ru = rBase * 1.18;
                    softDisc(ctx, s.nx, s.ny, fitR(rHalo * 1.15, s.nx, s.ny, w, h), p.unclHalo, p.unclHaloA);
                    double rA = fitR(ru * 1.75, s.nx, s.ny, w, h);
                    ctx.setStrokeStyle(p.unclRingA);
                    ctx.setLineWidth(1.0);
                    ctx.beginPath();
                    ctx.arc(s.nx, s.ny, rA, 0, TAU);
                    ctx.stroke();
                    if (full) {
                        double rB = fitR(ru * 2.15, s.nx, s.ny, w, h);
                        ctx.setStrokeStyle(p.unclRingB);
                        ctx.setLineWidth(0.7);
                        for (int k = 0; k < 4; k++) {
                            double a0 = Math.toRadians(k * 90.0 - 35.0);
                            ctx.beginPath();
                            ctx.arc(s.nx, s.ny, rB, a0, a0 + Math.toRadians(70.0));
                            ctx.stroke();
                        }
                    }
                    if (!minimal) {
                        double sp = 1.1 * gs;
                        ctx.setFillStyle(p.unclSparkle);
                        for (int k = 0; k < 4; k++) {
                            double a = Math.toRadians(45.0 + k * 90.0);
                            double sx = s.nx + Math.cos(a) * rA;
                            double sy = s.ny + Math.sin(a) * rA;
                            ctx.beginPath();
                            ctx.moveTo(sx, sy - sp);
                            ctx.lineTo(sx + sp, sy);
                            ctx.lineTo(sx, sy + sp);
                            ctx.lineTo(sx - sp, sy);
                            ctx.closePath();
                            ctx.fill();
                        }
                    }
                    ctx.setFillStyle(p.unclFill);
                    if (full) {
                        traceStarPath(ctx, s.nx, s.ny, ru * 1.1, ru * 0.40, 4, -Math.PI / 2.0);
                        ctx.fill();
                        traceStarPath(ctx, s.nx, s.ny, ru * 0.72, ru * 0.28, 4, -Math.PI / 4.0);
                        ctx.fill();
                    } else {
                        traceStarPath(ctx, s.nx, s.ny, ru * 1.1, ru * 0.40, 4, -Math.PI / 2.0);
                        ctx.fill();
                    }
                    ctx.setStrokeStyle(p.unclRingA);
                    ctx.setLineWidth(0.9);
                    ctx.beginPath();
                    ctx.arc(s.nx, s.ny, ru * 0.5, 0, TAU);
                    ctx.stroke();

                    ctx.setFillStyle(p.doneCore);
                    ctx.beginPath();
                    ctx.arc(s.nx, s.ny, Math.max(1.0, ru * 0.30), 0, TAU);
                    ctx.fill();
                }
                case "available" -> {
                    softDisc(ctx, s.nx, s.ny, fitR(rHalo * 0.9, s.nx, s.ny, w, h), p.availHalo, p.availHaloA);
                    if (!minimal) {
                        ctx.save();
                        ctx.setGlobalAlpha(0.55);
                        ctx.setStrokeStyle(p.availRim);
                        ctx.setLineWidth(0.7);
                        ctx.beginPath();
                        ctx.arc(s.nx, s.ny, fitR(rBase * 1.55, s.nx, s.ny, w, h), 0, TAU);
                        ctx.stroke();
                        ctx.restore();
                    }
                    ctx.setFillStyle(p.availFill);
                    traceStarPath(ctx, s.nx, s.ny, rBase * 1.05, rBase * 0.38, 4, -Math.PI / 2.0);
                    ctx.fill();
                    ctx.setStrokeStyle(p.availRim);
                    ctx.setLineWidth(0.8);
                    ctx.stroke();

                    ctx.setFillStyle(p.availCore);
                    ctx.beginPath();
                    ctx.arc(s.nx, s.ny, Math.max(0.9, rBase * 0.26), 0, TAU);
                    ctx.fill();
                }
                default -> {
                    ctx.setStrokeStyle(p.lockOutline);
                    ctx.setLineWidth(0.8);
                    if (minimal) {
                        ctx.beginPath();
                        ctx.arc(s.nx, s.ny, rBase * 0.6, 0, TAU);
                        ctx.stroke();
                    } else {
                        traceStarPath(ctx, s.nx, s.ny, rBase * 0.95, rBase * 0.36, 4, -Math.PI / 2.0);
                        ctx.stroke();
                    }
                    ctx.setFillStyle(p.lockCore);
                    ctx.beginPath();
                    ctx.arc(s.nx, s.ny, Math.max(1.0, rBase * 0.30), 0, TAU);
                    ctx.fill();
                }
            }
        }

        private static void drawReticles(com.sighs.apricityui.canvas.CanvasRenderingContext2D ctx, Palette p,
                                         double w, double h, List<ProjectedStar> stars,
                                         double rBase, double gs, String detail) {
            boolean full = "full".equals(detail);
            for (ProjectedStar s : stars) {
                if (!s.focused) continue;
                double outer = "unclaimed".equals(s.state) ? rBase * 1.18 * 2.15 : rBase * 1.55;
                double rf = fitR(Math.max(rBase * 2.35, outer + 2.0), s.nx, s.ny, w, h);
                ctx.setStrokeStyle(p.focusRing);
                ctx.setLineWidth(1.2);
                ctx.beginPath();
                ctx.arc(s.nx, s.ny, rf, 0, TAU);
                ctx.stroke();

                double tickLen = 3.2 * gs;
                ctx.setStrokeStyle(p.focusTick);
                ctx.setLineWidth(1.2);
                for (double deg : new double[]{-90, 0, 90, 180}) {
                    double rad = Math.toRadians(deg);
                    double cos = Math.cos(rad), sin = Math.sin(rad);
                    double r0 = rf + 1.0, r1 = rf + 1.0 + tickLen;
                    double x0 = s.nx + cos * r0, y0 = s.ny + sin * r0;
                    double x1 = clamp(s.nx + cos * r1, 1.0, w - 1.0);
                    double y1 = clamp(s.ny + sin * r1, 1.0, h - 1.0);
                    ctx.beginPath();
                    ctx.moveTo(x0, y0);
                    ctx.lineTo(x1, y1);
                    ctx.stroke();
                }

                if (full && rf > 3.5) {
                    ctx.save();
                    ctx.setGlobalAlpha(0.35);
                    ctx.setStrokeStyle(p.focusRing);
                    ctx.setLineWidth(0.6);
                    ctx.beginPath();
                    ctx.arc(s.nx, s.ny, rf - 2.4, 0, TAU);
                    ctx.stroke();
                    ctx.restore();
                }
            }
        }

        private static void coreGuaranteePass(com.sighs.apricityui.canvas.CanvasRenderingContext2D ctx, Palette p,
                                              List<ProjectedStar> stars) {
            for (ProjectedStar s : stars) {
                String col = switch (s.state) {
                    case "done", "unclaimed" -> p.doneCore;
                    case "available" -> p.availCore;
                    default -> p.lockCore;
                };
                ctx.setFillStyle(col);
                ctx.beginPath();
                ctx.arc(s.nx, s.ny, 0.9, 0, TAU);
                ctx.fill();
            }
        }

        private static void midpointGuaranteePass(com.sighs.apricityui.canvas.CanvasRenderingContext2D ctx, Palette p,
                                                  List<ProjectedLink> links, List<ProjectedStar> stars) {
            for (ProjectedLink l : links) {
                if (l.len < 0.5) continue;
                double mx = (l.ax + l.bx) * 0.5, my = (l.ay + l.by) * 0.5;
                boolean insideCore = false;
                for (ProjectedStar s : stars) {
                    if (Math.hypot(mx - s.nx, my - s.ny) <= 1.2) { insideCore = true; break; }
                }
                if (insideCore) continue;
                String col = switch (l.state) {
                    case "done" -> p.edgeDoneCore;
                    case "avail" -> p.edgeAvailCore;
                    default -> p.edgeLockedPip;
                };
                ctx.setFillStyle(col);
                ctx.beginPath();
                ctx.arc(mx, my, 0.6, 0, TAU);
                ctx.fill();
            }
        }

        private static void softDisc(com.sighs.apricityui.canvas.CanvasRenderingContext2D ctx,
                                     double cx, double cy, double r, int[] rgb, double aPeak) {
            if (r <= 0.1 || aPeak <= 0.001) return;
            final int n = 6;
            double aStep = aPeak / n;
            ctx.setFillStyle(rgba(rgb, aStep));
            for (int i = 0; i < n; i++) {
                double ri = r * (n - i) / (double) n;
                ctx.beginPath();
                ctx.arc(cx, cy, ri, 0, TAU);
                ctx.fill();
            }
        }

        private static void traceStarPath(com.sighs.apricityui.canvas.CanvasRenderingContext2D ctx,
                                          double cx, double cy, double rOuter, double rInner, int points, double rot) {
            ctx.beginPath();
            for (int k = 0; k < 2 * points; k++) {
                double a = rot + k * Math.PI / points;
                double r = (k % 2 == 0) ? rOuter : rInner;
                double x = cx + Math.cos(a) * r;
                double y = cy + Math.sin(a) * r;
                if (k == 0) ctx.moveTo(x, y);
                else ctx.lineTo(x, y);
            }
            ctx.closePath();
        }

        private static double fitR(double r, double nx, double ny, double w, double h) {
            return Math.max(0.0, Math.min(r, Math.min(Math.min(nx - 1.0, ny - 1.0), Math.min(w - 1.0 - nx, h - 1.0 - ny))));
        }

        private static double clamp(double v, double lo, double hi) {
            return Math.max(lo, Math.min(hi, v));
        }

        private static String lerpRgb(int[] a, int[] b, double t) {
            int r = (int) Math.round(a[0] + (b[0] - a[0]) * t);
            int g = (int) Math.round(a[1] + (b[1] - a[1]) * t);
            int bl = (int) Math.round(a[2] + (b[2] - a[2]) * t);
            return "rgba(" + r + "," + g + "," + bl + ",1)";
        }

        private static String rgba(int[] rgb, double a) {
            return String.format(java.util.Locale.ROOT, "rgba(%d,%d,%d,%.4f)", rgb[0], rgb[1], rgb[2], clamp(a, 0.0, 1.0));
        }

        private static long fnv1a32(String s) {
            long h = 0x811c9dc5L;
            for (int i = 0; i < s.length(); i++) {
                h ^= s.charAt(i);
                h = (h * 0x01000193L) & 0xFFFFFFFFL;
            }
            return h;
        }

        private static final class Mulberry32 {
            private int state;
            Mulberry32(long seed) { this.state = (int) seed; }
            double next() {
                int t = (state += 0x6D2B79F5);
                t = (t ^ (t >>> 15)) * (t | 1);
                t ^= t + (t ^ (t >>> 7)) * (t | 61);
                return ((t ^ (t >>> 14)) & 0xFFFFFFFFL) / 4294967296.0;
            }
        }
    }


    /**
     * One node, with its state, its conditions, what it depends on, and what it pays.
     *
     * <p>The dependency line is the part that was missing. A node that is locked because a
     * prerequisite is unfinished looked exactly like one that is locked for no reason, and in an
     * imported pack most nodes are locked at any given time - so "what do I do next" had no answer
     * on this page.
     */
    private static Element nodeBox(Document document, GoalSet set, GoalProgress progress,
                                   List<BaseGoal> available, BaseGoal goal) {
        boolean done = progress.isCompleted(goal.id);
        boolean open = available.contains(goal);
        boolean imported = com.minesystem.client.ClientGoalMirror.externalRewards(goal);
        java.util.function.Function<com.minesystem.tasks.Reward, com.minesystem.compat.ftb.FtbRewardAccess.Status> external =
                reward -> com.minesystem.client.ClientGoalMirror.status(set.id, goal, reward);
        boolean unclaimed = isUnclaimed(set, goal, progress);
        boolean syncing = com.minesystem.client.ClientGoalMirror.ftbUnclaimed(set.id, goal.id) == null
                && GoalPresentation.syncing(goal, progress, external::apply);
        Element node = AuiDom.create(document, "div", GoalPresentation.nodeClass(done, unclaimed, open));
        if (goal.id != null) node.setAttribute("data-node-id", goal.id);
        if (goal.id != null && goal.id.equals(focusedNode)) focusedNodeElement = node;
        Element title = AuiDom.create(document, "div", "t");
        title.setTextContent((done ? "✔ " : (open ? "▸ " : "· ")) + goal.title);
        node.appendChild(title);
        Element status = AuiDom.create(document, "div", "m goal-state");
        GoalSet.Chapter nodeChapter = goal.chapter == null || goal.chapter.isBlank() ? null : set.chapter(goal.chapter);
        String statusText = done && unclaimed && nodeChapter != null
                && nodeChapter.title != null && !nodeChapter.title.isBlank()
                ? t("minesystem.goals.state.unclaimedChapter", nodeChapter.title)
                : GoalPresentation.label(done, unclaimed, syncing);
        status.setTextContent(statusText);
        node.appendChild(status);
        for (BaseGoal.Completion condition : goal.conditions()) {
            Element meta = AuiDom.create(document, "div", "m");
            // The player's wording (display names, localized action); condition.describe() is the model's form.
            String text = t("minesystem.goals.condition", condition.isManual()
                    ? t("minesystem.goals.condition.manual")
                    : com.minesystem.tasks.StepText.line(condition.type, condition.target, condition.amount, ""));
            if (condition.isObjective() && !done)
                text += "  " + Math.min(progress.progressOf(goal.id, condition), condition.conditionAmount())
                        + "/" + condition.conditionAmount();
            meta.setTextContent(text);
            node.appendChild(meta);
        }
        if (goal.requires != null && !goal.requires.isEmpty()) {
            Element deps = AuiDom.create(document, "div", "m");
            int needed = goal.requiredCount();
            deps.setTextContent(needed < goal.requires.size()
                    ? t("minesystem.goals.requiresAny", needed, goal.requires.size()) + " "
                    : t("minesystem.goals.requires"));
            node.appendChild(deps);
            for (int i = 0; i < goal.requires.size(); i++) {
                String id = goal.requires.get(i);
                Element dependency = AuiDom.create(document, "button", "dependency-link");
                dependency.setAttribute("type", "button");
                dependency.setAttribute("data-node", id);
                dependency.setTextContent(nameOf(set, id) + (progress.isCompleted(id) ? " ✓" : ""));
                deps.appendChild(dependency);
                if (i + 1 < goal.requires.size()) {
                    Element separator = AuiDom.create(document, "span", "m");
                    separator.setTextContent(t("minesystem.goals.listSeparator"));
                    deps.appendChild(separator);
                }
            }
        }
        if (goal.rewards != null) for (com.minesystem.tasks.Reward reward : goal.rewards) {
            Element rewardLine = AuiDom.create(document, "div", "m");
            boolean claimed = progress.isRewardClaimed(goal.id, reward.id);
            String claimState = com.minesystem.client.ClientGoalMirror.claimState(set.id, goal.id, reward.id);
            String stateText = com.minesystem.client.ClientGoalMirror.rewardLabel(set.id, goal, reward, done, claimed);
            if (claimState.startsWith("error:")) stateText = t("minesystem.goals.claimFailed", claimState.substring(6));
            else if ("pending".equals(claimState)) stateText = t("minesystem.goals.claimPending");
            rewardLine.setTextContent("✦ " + reward.describe() + "  " + stateText);
            node.appendChild(rewardLine);
            if (done && !imported && !reward.isText() && !claimed && !"pending".equals(claimState)) {
                Element claim = actionButton(document, t("minesystem.goals.claim"));
                claim.setAttribute("data-claim-node", goal.id);
                claim.setAttribute("data-reward", reward.id);
                node.appendChild(claim);
            }
        }
        if (imported) {
            if (com.minesystem.compat.ftb.FtbNavigation.canOpen(goal.ftbQuestId)) {
                Element externalButton = actionButton(document, t("minesystem.goals.openFtb"));
                externalButton.setAttribute("data-ftb", goal.ftbQuestId);
                node.appendChild(externalButton);
            } else {
                Element unavailable = AuiDom.create(document, "div", "m");
                unavailable.setTextContent(done
                        ? t("minesystem.goals.ftbUnavailableReward")
                        : t("minesystem.goals.ftbUnavailableGoal"));
                node.appendChild(unavailable);
            }
        }
        if (open) {
            String hints = GoalPresentation.playerHint(goal.taskHints);
            if (!hints.isBlank()) {
                Element hint = AuiDom.create(document, "div", "h");
                hint.setTextContent(com.minesystem.tasks.StepText.names(hints));
                node.appendChild(hint);
            }
            Element assign = actionButton(document, t("minesystem.goals.assign"));
            assign.setAttribute("data-assign", goal.id);
            node.appendChild(assign);
        }
        return node;
    }

    /** Goal-page wording in the game's language, bundled English as the fallback (see ReceiptText). */
    public static String t(String key, Object... args) {
        return com.minesystem.knowledge.ReceiptText.t(key, args);
    }

    private static Element actionButton(Document document, String label) {
        Element button = AuiDom.create(document, "button", "goal-action");
        button.setAttribute("type", "button");
        button.setTextContent(label);
        return button;
    }

    /** One chapter and the nodes to show under it. */
    record ChapterGroup(GoalSet.Chapter chapter, List<BaseGoal> nodes) {
    }

    /**
     * The nodes of a set, grouped into the chapters they belong to, in display order.
     *
     * <p>A pure function so it can be run over a real imported set - 403 nodes across 15 chapters -
     * without rendering a page. Splitting it out is also what makes the grouping itself testable,
     * which matters because the grouping is what tells a player where they are in a pack.
     *
     * <p>Nodes of an abandoned branch are left out, and a chapter with nothing to show is left out
     * too rather than drawn as an empty heading.
     */
    static List<ChapterGroup> groupedByChapter(GoalSet set, GoalProgress progress) {
        return groupedByChapter(set, progress, null);
    }

    /** The groups to show, narrowed to one chapter when one is picked. */
    static List<ChapterGroup> visibleGroups(GoalSet set, GoalProgress progress) {
        return groupedByChapter(set, progress, selectedChapter);
    }

    private static List<ChapterGroup> groupedByChapter(GoalSet set, GoalProgress progress,
                                                       String onlyChapter) {
        List<ChapterGroup> groups = new ArrayList<>();
        if (set == null || progress == null) return groups;

        // Worked out once for the whole set rather than per node: asking for each one would walk
        // every prerequisite of every node for every node.
        List<BaseGoal> available = progress.available(set);

        for (GoalSet.Chapter chapter : set.chaptersInOrder()) {
            List<BaseGoal> inChapter = new ArrayList<>();
            for (BaseGoal goal : set.nodesIn(chapter.id)) {
                boolean abandoned = goal.branch != null && !goal.branch.isBlank()
                        && progress.chosen(goal.branch) != null
                        && !progress.chosen(goal.branch).equals(goal.id);
                if (!abandoned) inChapter.add(goal);
            }
            if (inChapter.isEmpty()) continue;
            // The filter lives here rather than in the caller, so that what is shown is decided in
            // one place - and can be asserted: a test of the caller's filtering would have to build
            // a document, while this is the same decision the page makes.
            if (onlyChapter != null && !onlyChapter.equals(chapter.id)) continue;
            groups.add(new ChapterGroup(chapter, orderedForDisplay(inChapter, available, progress)));
        }
        return groups;
    }

    /**
     * Orders a chapter's nodes so what the player can act on comes first.
     *
     * <p>Unlocked, then locked, then finished. A chapter of a real pack is mostly locked at any given
     * moment - one measured chapter had 51 nodes and a handful of them reachable - so in declaration
     * order the few things the player could actually do were scattered through a wall of ones they
     * could not.
     *
     * <p>Finished nodes go last rather than first: the node already done is the one the player has
     * least reason to look at twice, and it is also the most numerous by the end of a pack.
     *
     * <p>Stable within each group, so the pack's own ordering still decides the order of things in
     * the same state - which is a designed progression and worth keeping.
     */
    static List<BaseGoal> orderedForDisplay(List<BaseGoal> nodes, List<BaseGoal> available,
                                            GoalProgress progress) {
        if (nodes == null || nodes.isEmpty()) return List.of();
        java.util.Set<String> open = new java.util.HashSet<>();
        if (available != null) {
            for (BaseGoal goal : available) open.add(goal.id);
        }
        List<BaseGoal> ordered = new ArrayList<>(nodes);
        // List.sort is stable, which is what keeps the pack's order inside each group.
        ordered.sort(java.util.Comparator.comparingInt(goal -> displayRank(goal, open, progress)));
        return ordered;
    }

    /**
     * Where a node sits in the display order: 0 can be done now, 1 cannot yet, 2 finished.
     *
     * <p>A rank rather than a move-to-front, so the three groups stay in that order however the
     * states move around as the player progresses.
     */
    static int displayRank(BaseGoal goal, java.util.Set<String> open, GoalProgress progress) {
        if (progress != null && progress.isCompleted(goal.id)) return 2;
        return open != null && open.contains(goal.id) ? 0 : 1;
    }

    /** A chapter's heading: its title and how much of it is done. */
    static String chapterLabel(ChapterGroup group, GoalProgress progress) {
        if (group == null || group.chapter() == null) return "";
        int done = 0;
        for (BaseGoal goal : group.nodes()) {
            if (progress != null && progress.isCompleted(goal.id)) done++;
        }
        return group.chapter().title + "  " + done + "/" + group.nodes().size();
    }

    /**
     * What a node is waiting for: whether its prerequisites are satisfied, and which are not.
     *
     * <p>Returned as data rather than as a sentence, so the decision can be checked without a
     * language file - which matters because a translation key in a unit test comes back as the bare
     * key with its arguments dropped, so an assertion on the rendered text would silently be
     * asserting nothing.
     *
     * <p>The rule itself is the interesting part, and it is named rather than counted: "3 more
     * needed" does not say which three, and in an imported pack most nodes are locked at any given
     * time, so the player's next move depends on knowing which prerequisite to go and finish.
     */
    record DependencyStatus(boolean satisfied, List<String> missing, int needed, int total) {
        /** Whether there is anything to say at all. */
        boolean worthShowing() {
            return total > 0;
        }
    }

    /** Works out what a node is waiting for. */
    static DependencyStatus dependencyStatus(GoalSet set, GoalProgress progress, BaseGoal goal) {
        if (goal == null || goal.requires == null || goal.requires.isEmpty()) {
            return new DependencyStatus(true, List.of(), 0, 0);
        }
        List<String> missing = new ArrayList<>();
        int done = 0;
        for (String required : goal.requires) {
            if (progress.isCompleted(required)) {
                done++;
            } else {
                missing.add(nameOf(set, required));
            }
        }
        int needed = goal.requiredCount();
        // Satisfied when enough are done, which is not always all of them: a pack may ask for any
        // one of several routes, or N of them.
        return new DependencyStatus(done >= needed, missing, needed, goal.requires.size());
    }

    /** The line to show for a node's prerequisites, or empty when it has none. */
    static String dependencyText(GoalSet set, GoalProgress progress, BaseGoal goal) {
        DependencyStatus status = dependencyStatus(set, progress, goal);
        if (!status.worthShowing()) return "";
        if (status.satisfied()) {
            return Component.translatable("minesystem.goals.depsMet",
                    status.needed(), status.total()).getString();
        }
        return Component.translatable("minesystem.goals.depsPending",
                String.join(t("minesystem.goals.listSeparator"), status.missing()), status.needed(), status.total()).getString();
    }

    /** A node's title, for naming a prerequisite - falling back to the id when it is unknown. */
    static String nameOf(GoalSet set, String nodeId) {
        BaseGoal goal = set == null ? null : set.node(nodeId);
        String title = goal == null ? null : goal.title;
        return title == null || title.isBlank() ? nodeId : title;
    }

    /** Branch options presented as buttons, since this is a real decision. */
    private static Element choiceBox(Document document, String group, List<BaseGoal> options) {
        Element box = AuiDom.create(document, "div", "choice");
        Element label = AuiDom.create(document, "div", "t");
        label.setTextContent(Component.translatable("minesystem.goals.choice").getString());
        box.appendChild(label);

        for (BaseGoal option : options) {
            Element button = AuiDom.create(document, "button", "branch-btn");
            button.setAttribute("type", "button");
            button.setAttribute("data-branch", group);
            button.setAttribute("data-node", option.id);
            button.setTextContent(option.title);
            box.appendChild(button);
        }
        return box;
    }

    /** Reads the set id from a clicked element's ancestors. */
    public static String pickedSet(Element target) {
        return attributeFrom(target, "data-set");
    }

    /** Reads the chosen node id from a clicked element. */
    public static String pickedNode(Element target) {
        return attributeFrom(target, "data-node");
    }

    public static String pickedBranch(Element target) {
        return attributeFrom(target, "data-branch");
    }

    private static String attributeFrom(Element element, String attribute) {
        Element current = element;
        for (int depth = 0; depth < 4 && current != null; depth++) {
            if (current.hasAttribute(attribute)) {
                String value = current.getAttribute(attribute);
                return value == null || value.isBlank() ? null : value;
            }
            current = current.parentElement;
        }
        return null;
    }
}
