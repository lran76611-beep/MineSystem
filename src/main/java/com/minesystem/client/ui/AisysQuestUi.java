package com.minesystem.client.ui;

import com.minesystem.client.ClientQuestMirror;
import com.minesystem.tasks.Quest;
import com.minesystem.tasks.QuestStore;
import com.minesystem.tasks.Reward;
import com.minesystem.tasks.Step;
import com.minesystem.tasks.StepText;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/** Renders server-synchronized task cards using the supported native AUI DOM. */
@OnlyIn(Dist.CLIENT)
public final class AisysQuestUi {
    public static final String QUESTS_ID = "quests";
    public static final String STATUS_ID = "status";
    public static final String REFRESH_ID = "refresh";
    public static final String AUTO_PLAN_TOGGLE_ID = "autoPlanToggle";
    public static final String CLOSE_ID = "close";
    public static final String TITLE_ID = "pageTitle";
    private static final int STAGGER_STEP_MS = 35;
    private static final int STAGGER_MAX_ITEMS = 8;
    private static String focusedId;
    private static Element focusedElement;
    private static boolean completedOpen;

    private AisysQuestUi() {}

    public static void focus(String questId) { focusedId = questId == null || questId.isBlank() ? null : questId; }
    public static String focusedId() { return focusedId; }
    public static Element byId(Document document, String id) { return AuiDom.byId(document, id); }
    public static String attribute(Element target, String name) { return attributeFrom(target, name); }

    public static void render(Document document, QuestStore store) {
        render(document, store, com.minesystem.goals.GoalRegistry::find);
    }

    /** Uses an explicit catalogue so the rendered task and its link share one projection. */
    public static void render(Document document, QuestStore store,
                              java.util.function.Function<String, com.minesystem.goals.GoalSet> goalSets) {
        Element list = byId(document, QUESTS_ID);
        if (list == null || store == null) return;
        List<Quest> all = store.list();
        List<Quest> active = new ArrayList<>(), completed = new ArrayList<>();
        String trackedTaskId = store.trackedTaskId();
        for (Quest quest : all) {
            if (quest == null || quest.isAbandoned()) continue;
            if (serverDone(quest)) completed.add(quest); else active.add(quest);
        }
        Document.runWithContext(document, () -> {
            focusedElement = null;
            List<Element> existingCards = childCards(list);
            java.util.Map<String, Element> existingById = new java.util.LinkedHashMap<>();
            for (Element card : existingCards) {
                String id = card.getAttribute("data-task-id");
                if (id != null) existingById.put(id, card);
            }
            if (!active.isEmpty() && sameQuestIdSet(existingById, active)) {
                setClassPresent(list, "aisys-stagger", false);
                for (Quest quest : active) {
                    updateTaskCard(document, existingById.get(quest.id), quest, false, goalSets, store, trackedTaskId);
                }
                syncCompletedArchive(document, list, completed, store, trackedTaskId);
            } else {
                list.setTextContent("");
                if (active.isEmpty() && completed.isEmpty()) {
                    setClassPresent(list, "aisys-stagger", false);
                    list.appendChild(emptyState(document));
                } else {
                    setClassPresent(list, "aisys-stagger", !active.isEmpty());
                    for (int i = 0; i < active.size(); i++) {
                        Element card = taskCard(document, active.get(i), false, goalSets, store, trackedTaskId);
                        card.setInlineStyleProperty("animation-delay", staggerDelay(i));
                        list.appendChild(card);
                    }
                    if (!completed.isEmpty()) {
                        list.appendChild(completedArchive(document, completed, store, trackedTaskId));
                    }
                }
            }
        });
        AuiDom.childrenChanged(list);
        Element status = byId(document, STATUS_ID);
        if (status != null) AuiDom.setText(status,
                t("minesystem.task.page.summary", active.size(), completed.size()));
    }

    private static String staggerDelay(int index) {
        return (Math.min(index, STAGGER_MAX_ITEMS - 1) * STAGGER_STEP_MS) + "ms";
    }

    private static List<Element> childCards(Element list) {
        List<Element> cards = new ArrayList<>();
        for (Element child : list.getChildren()) {
            if (child.hasAttribute("data-task-id") && hasClass(child, "task-card")) {
                cards.add(child);
            }
        }
        return cards;
    }

    private static boolean sameQuestIdSet(java.util.Map<String, Element> existingById, List<Quest> quests) {
        if (existingById.size() != quests.size()) return false;
        for (Quest quest : quests) {
            if (quest.id == null || !existingById.containsKey(quest.id)) return false;
        }
        return true;
    }

    private static boolean hasClass(Element element, String token) {
        String cls = element == null ? null : element.getAttribute("class");
        if (cls == null) return false;
        for (String part : cls.split("\\s+")) if (token.equals(part)) return true;
        return false;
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

    private static Element emptyState(Document document) {
        Element empty = AuiDom.create(document, "div", "empty-state");
        Element title = AuiDom.create(document, "div", "empty-title");
        title.setTextContent(t("minesystem.task.page.empty"));
        empty.appendChild(title);
        return empty;
    }

    private static void syncCompletedArchive(Document document, Element list, List<Quest> completed,
                                             QuestStore store, String trackedTaskId) {
        Element existingWrap = null;
        for (Element child : list.getChildren()) {
            if (hasClass(child, "done-wrap")) {
                existingWrap = child;
                break;
            }
        }
        if (completed.isEmpty()) {
            if (existingWrap != null) list.removeChild(existingWrap);
            return;
        }
        Element replacement = completedArchive(document, completed, store, trackedTaskId);
        if (existingWrap != null) list.replaceChild(replacement, existingWrap);
        else list.appendChild(replacement);
    }

    private static Element completedArchive(Document document, List<Quest> completed,
                                            QuestStore store, String trackedTaskId) {
        Element wrap = AuiDom.create(document, "div", "done-wrap" + (completedOpen ? " open" : ""));
        Element toggle = AuiDom.create(document, "button", "done-toggle");
        toggle.setAttribute("type", "button");
        toggle.setAttribute("data-done-toggle", "true");
        toggle.setTextContent((completedOpen ? "▾ " : "▸ ") + t("minesystem.task.page.completedToggle", completed.size()));
        wrap.appendChild(toggle);
        Element items = AuiDom.create(document, "div", "done-list");
        for (Quest quest : completed) {
            Element card = AuiDom.create(document, "article", "done-item");
            card.setAttribute("data-task-id", quest.id);
            card.setAttribute("data-task-token", Long.toString(store.taskToken(quest)));
            Element title = AuiDom.create(document, "span", "done-title");
            title.setTextContent(quest.title == null ? quest.id : quest.title);
            card.appendChild(title);
            Element date = AuiDom.create(document, "small", "done-date");
            date.setTextContent(quest.doneAt > 0 ? Instant.ofEpochMilli(quest.doneAt).toString() : "");
            card.appendChild(date);
            if (quest.id.equals(trackedTaskId))
                card.appendChild(trackingAction(document, quest, store, true));
            items.appendChild(card);
        }
        wrap.appendChild(items);
        return wrap;
    }

    private static void syncCardLinks(Document document, Element card, Quest quest, QuestStore store) {
        Element links = card.querySelector(".task-links");
        if (links == null) return;
        for (Element child : new ArrayList<>(links.getChildren())) {
            if (hasClass(child, "card-link")) links.removeChild(child);
        }
        List<com.minesystem.knowledge.KnowledgeCard> cards = resolveQuestCards(quest);
        for (com.minesystem.knowledge.KnowledgeCard kc : cards) {
            Element chip = AuiDom.create(document, "button", "card-link");
            chip.setAttribute("type", "button");
            chip.setAttribute("data-card-id", kc.id);
            setTaskIdentity(chip, quest, store);
            String title = kc.title == null || kc.title.isBlank() ? kc.id : kc.title;
            chip.setTextContent("◆ " + t("minesystem.task.page.linkedCard", title) + " ›");
            links.appendChild(chip);
        }
        boolean hasAny = !links.getChildren().isEmpty();
        links.setInlineStyleProperty("display", hasAny ? "flex" : "none");
        AuiDom.childrenChanged(links);
    }

    /** Resolves linked knowledge cards from explicit quest cardIds, active goal routeCardIds, and quest desc. */
    public static List<com.minesystem.knowledge.KnowledgeCard> resolveQuestCards(Quest quest) {
        if (quest == null) return List.of();
        List<String> ids = new ArrayList<>();
        if (quest.cardIds != null) ids.addAll(quest.cardIds);
        String routeSummary = "";
        try {
            var companion = com.minesystem.AisysMod.companion();
            var state = companion == null ? null : companion.state();
            var progress = state == null ? null : state.goals();
            if (progress != null && quest.goalId != null && !quest.goalId.isBlank()
                    && quest.goalId.equals(progress.routeGoalId)) {
                ids.addAll(progress.routeCardIdsSnapshot());
                routeSummary = progress.routeSummary == null ? "" : progress.routeSummary;
            }
        } catch (Throwable unavailable) {
            // Headless tests may not initialize AisysMod or Minecraft client state.
        }
        try {
            return com.minesystem.knowledge.Cards.resolveLinkedCards(ids, quest.desc, routeSummary);
        } catch (Throwable unavailable) {
            return List.of();
        }
    }

    private static boolean serverDone(Quest quest) {
        // doneAt is assigned only by the authoritative snapshot after settlement; empty local steps
        // are not completion evidence, but a server timestamp remains valid evidence if present.
        return quest.doneAt > 0L;
    }

    private static Element taskCard(Document document, Quest quest, boolean done,
                                    java.util.function.Function<String, com.minesystem.goals.GoalSet> goalSets,
                                    QuestStore store, String trackedTaskId) {
        Element card = AuiDom.create(document, "article", "task-card");
        card.setAttribute("data-task-id", quest.id);

        Element head = AuiDom.create(document, "div", "task-head");
        Element title = AuiDom.create(document, "span", "task-title");
        head.appendChild(title);
        Element pill = AuiDom.create(document, "span", "task-pill");
        head.appendChild(pill);
        card.appendChild(head);

        Element track = AuiDom.create(document, "div", "task-progress-track");
        Element fill = AuiDom.create(document, "div", "task-progress-fill");
        track.appendChild(fill);
        card.appendChild(track);

        // Resolved once: the goal chip and every step's requirement line read the same node.
        com.minesystem.goals.GoalSet goalSet = quest.goalSetId == null || quest.goalSetId.isBlank()
                ? null : goalSets.apply(quest.goalSetId);
        com.minesystem.goals.BaseGoal goal = goalSet == null || quest.goalId == null || quest.goalId.isBlank()
                ? null : goalSet.node(quest.goalId);
        Element links = AuiDom.create(document, "div", "task-links");
        if (quest.goalId != null && !quest.goalId.isBlank()) {
            Element link = AuiDom.create(document, "button", "goal-link");
            link.setAttribute("type", "button");
            link.setAttribute("data-goal-set", quest.goalSetId == null ? "" : quest.goalSetId);
            link.setAttribute("data-goal", quest.goalId);
            String goalName = quest.goalId;
            if (goal != null && goal.title != null && !goal.title.isBlank()) goalName = goal.title;
            link.setTextContent(t("minesystem.task.page.forGoal", goalName));
            links.appendChild(link);
        }
        card.appendChild(links);
        if (quest.desc != null && !quest.desc.isBlank()) {
            Element desc = AuiDom.create(document, "div", "q-desc");
            desc.setTextContent(quest.desc);
            card.appendChild(desc);
        }
        Element steps = AuiDom.create(document, "ul", "steps");
        card.appendChild(steps);

        if (quest.reward != null && !quest.reward.isBlank()) {
            Element reward = AuiDom.create(document, "div", "q-reward");
            reward.setTextContent(t("minesystem.task.page.afterwards", StepText.names(quest.reward)));
            card.appendChild(reward);
        }
        for (Reward reward : quest.rewards) {
            Element item = AuiDom.create(document, "div", "q-prize" + (reward.isClaimed() ? " claimed" : ""));
            String line = t(reward.isText() ? "minesystem.task.page.afterwards" : "minesystem.task.page.reward",
                    reward.describe());
            item.setTextContent(reward.isClaimed() ? t("minesystem.task.page.claimed", line) : line);
            card.appendChild(item);
        }

        Element actions = AuiDom.create(document, "div", "task-actions");
        actions.appendChild(trackingAction(document, quest, store, quest.id.equals(trackedTaskId)));
        Element ask = action(document, t("minesystem.task.page.ask"), "task-action");
        ask.setAttribute("data-ask", quest.id);
        actions.appendChild(ask);
        Element abandon = action(document, t("minesystem.task.page.abandon"), "task-action");
        abandon.setAttribute("data-abandon", quest.id);
        actions.appendChild(abandon);
        card.appendChild(actions);

        updateTaskCard(document, card, quest, done, goalSets, store, trackedTaskId);
        return card;
    }

    private static void updateTaskCard(Document document, Element card, Quest quest, boolean done,
                                       java.util.function.Function<String, com.minesystem.goals.GoalSet> goalSets,
                                       QuestStore store, String trackedTaskId) {
        boolean tracked = quest.id != null && quest.id.equals(trackedTaskId);
        boolean wasFocused = hasClass(card, "focused");
        if (quest.id != null && quest.id.equals(focusedId)) focusedElement = card;

        card.setAttribute("class", "task-card"
                + (tracked ? " tracked" : "")
                + (done ? " finished" : "")
                + (wasFocused ? " focused" : ""));
        card.setAttribute("data-state", done ? "finished" : (tracked ? "available" : "active"));
        card.setAttribute("data-task-token", Long.toString(store.taskToken(quest)));

        Element title = card.querySelector(".task-title");
        if (title != null) AuiDom.setText(title, quest.title == null || quest.title.isBlank() ? quest.id : quest.title);
        Element pill = card.querySelector(".task-pill");
        if (pill != null) AuiDom.setText(pill, done ? t("minesystem.quests.done") : quest.doneCount() + " / " + quest.steps.size());

        Element fill = card.querySelector(".task-progress-fill");
        if (fill != null) {
            double ratio = quest.steps.isEmpty()
                    ? (done ? 1.0 : 0.0)
                    : Math.min(1.0, Math.max(0.0, (double) quest.doneCount() / quest.steps.size()));
            fill.setInlineStyleProperty("transform", String.format(Locale.ROOT, "scaleX(%.4f)", ratio));
            com.minesystem.client.ui.AuiDom.recomputeStyleSelf(fill);
        }

        Element goalLink = card.querySelector(".goal-link");
        if (goalLink != null) setTaskIdentity(goalLink, quest, store);
        syncCardLinks(document, card, quest, store);

        com.minesystem.goals.GoalSet goalSet = quest.goalSetId == null || quest.goalSetId.isBlank()
                ? null : goalSets.apply(quest.goalSetId);
        com.minesystem.goals.BaseGoal goal = goalSet == null || quest.goalId == null || quest.goalId.isBlank()
                ? null : goalSet.node(quest.goalId);
        Element steps = card.querySelector(".steps");
        if (steps != null) {
            populateSteps(document, steps, quest, goalSet, goal);
        }

        Element trackBtn = card.querySelector("[data-track]");
        if (trackBtn != null) {
            setTaskIdentity(trackBtn, quest, store);
            String key = tracked ? "minesystem.quests.untrack" : "minesystem.quests.track";
            AuiDom.setText(trackBtn, t(key));
        }
        Element askBtn = card.querySelector("[data-ask]");
        if (askBtn != null) setTaskIdentity(askBtn, quest, store);

        Element abandonBtn = card.querySelector("[data-abandon]");
        if (abandonBtn != null) {
            String state = ClientQuestMirror.abandonState(quest);
            setTaskIdentity(abandonBtn, quest, store);
            abandonBtn.setAttribute("class", "task-action" + ("confirm".equals(state) ? " confirm" : ""));
            if ("pending".equals(state)) {
                AuiDom.setText(abandonBtn, t("minesystem.task.page.abandonPending"));
                abandonBtn.setAttribute("disabled", "disabled");
            } else if ("success".equals(state)) {
                AuiDom.setText(abandonBtn, t("minesystem.task.page.abandonSnapshot"));
                abandonBtn.setAttribute("disabled", "disabled");
            } else {
                abandonBtn.removeAttribute("disabled");
                if (state != null && state.startsWith("error:")) {
                    AuiDom.setText(abandonBtn, t("minesystem.task.page.abandonFailed", state.substring(6)));
                } else {
                    AuiDom.setText(abandonBtn, t("minesystem.task.page.abandon"));
                }
            }
        }
    }

    private static void populateSteps(Document document, Element steps, Quest quest,
                                      com.minesystem.goals.GoalSet goalSet,
                                      com.minesystem.goals.BaseGoal goal) {
        steps.setTextContent("");
        int current = -1;
        for (int i = 0; i < quest.steps.size(); i++) {
            if (!quest.steps.get(i).isDone()) {
                current = i;
                break;
            }
        }
        for (int i = 0; i < quest.steps.size(); i++) {
            Step step = quest.steps.get(i);
            String cls = step.isDone() ? "step done" : i == current ? "step current" : "step later";
            Element row = AuiDom.create(document, "li", cls);
            Element main = AuiDom.create(document, "div", "step-main");
            if (i == current && !step.isDone()) {
                main.appendChild(AuiDom.create(document, "span", "step-dot"));
            }
            Element label = AuiDom.create(document, "span", "step-text");
            // Keep the step's prose description separate from its structured concrete field below.
            String prose = StepText.prose(step);
            String line = prose.isEmpty() ? StepText.line(step) : prose;
            label.setTextContent((step.isDone() ? "✓ " : i == current ? "◆ " : "· ") + line);
            main.appendChild(label);
            boolean confirmStep = StepText.requiresConfirm(step);
            if (confirmStep) {
                Element progress = AuiDom.create(document, "span",
                        step.isDone() ? "step-progress done" : "step-progress confirm");
                progress.setTextContent(StepText.confirmBadge(step.isDone()));
                main.appendChild(progress);
            } else if (!step.isDone() && step.isTracked()) {
                Element progress = AuiDom.create(document, "span", "step-progress");
                progress.setTextContent(Math.min(step.progress, step.amount) + "/" + step.amount);
                main.appendChild(progress);
            }
            row.appendChild(main);
            com.minesystem.goals.BaseGoal stepGoal = confirmStep && goalSet != null
                    ? com.minesystem.compat.ftb.FtbStepBinding.resolveGoalForStep(quest, step, goalSet)
                    : goal;
            if (confirmStep) {
                String ftbLoc = StepText.ftbLocation(step, goalSet, stepGoal);
                if (!ftbLoc.isEmpty()) {
                    Element loc = AuiDom.create(document, "div", "step-ftb-loc");
                    loc.setTextContent(ftbLoc);
                    row.appendChild(loc);
                }
            }
            // What the step concretely needs, separated cleanly from the description as a colored field.
            String need = StepText.requirement(step, stepGoal);
            if (!need.isEmpty() && !line.equals(need) && !line.contains(need)) {
                Element required = AuiDom.create(document, "div", "step-need");
                required.setTextContent(t(StepText.isFtb(step.type)
                        ? "minesystem.task.step.needFtb" : "minesystem.task.step.need", need));
                row.appendChild(required);
            }
            steps.appendChild(row);
        }
        AuiDom.childrenChanged(steps);
    }

    private static Element trackingAction(Document document, Quest quest, QuestStore store, boolean selected) {
        String key = selected ? "minesystem.quests.untrack" : "minesystem.quests.track";
        Element button = action(document, t(key), "task-action");
        setTaskIdentity(button, quest, store);
        button.setAttribute("data-track", quest.id);
        return button;
    }

    private static void setTaskIdentity(Element element, Quest quest, QuestStore store) {
        element.setAttribute("data-task-id", quest.id);
        element.setAttribute("data-task-token", Long.toString(store.taskToken(quest)));
    }

    private static Element action(Document document, String label, String classes) {
        Element button = AuiDom.create(document, "button", classes);
        button.setAttribute("type", "button");
        button.setTextContent(label);
        return button;
    }

    public static void revealFocused(Document document) {
        Element target = focusedElement;
        if (target == null || document == null || document.isDisposed()) return;
        target.getClassList().add("focused");
        if (!AuiDom.reveal(byId(document, QUESTS_ID), target)) return;
        focusedElement = null;
        focusedId = null;
    }

    public static void toggleCompleted() { completedOpen = !completedOpen; }

    /** Page wording in the game's language, with the bundled English as the fallback (and in tests). */
    public static String t(String key, Object... args) {
        return com.minesystem.knowledge.ReceiptText.t(key, args);
    }

    private static String attributeFrom(Element element, String attribute) {
        Element current = element;
        for (int depth = 0; depth < 5 && current != null; depth++) {
            if (current.hasAttribute(attribute)) {
                String value = current.getAttribute(attribute);
                return value == null || value.isBlank() ? null : value;
            }
            current = current.parentElement;
        }
        return null;
    }
}
