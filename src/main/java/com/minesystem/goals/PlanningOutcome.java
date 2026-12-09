package com.minesystem.goals;

import com.minesystem.knowledge.ReceiptText;
import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * What a planning request actually did, read from its tool results rather than from what the model says
 * it did (docs/DESIGN_PLANNING_BRIEF.md, section D). It becomes her observation for the announcement
 * turn and the template line if that turn fails.
 */
public final class PlanningOutcome {

    /** One tool call the planner made and what it returned. */
    public record Call(String name, JsonObject args, String output) { }

    /** How a knowledge card was delivered during a planning run or queued-stage promotion. */
    public enum CardActionKind { CREATED, UPDATED, SHOWN }

    /** One knowledge card created, updated, or resurfaced during planning. */
    public record CardAction(String id, String title, CardActionKind kind) { }

    private static final Pattern SELECTION_RECEIPT = Pattern.compile(
            "(?m)^planning_selection=(selected|preserved); goal_id=([^\\r\\n]+)$");

    private static final Pattern CREATED_ID = Pattern.compile("\\(id=([^)\\s]+)\\)");
    private static final Pattern TRACKED_CREATED = Pattern.compile("(?m)^tracked_created=([^\\r\\n]+)$");
    private static final Pattern QUEUED_GOALS = Pattern.compile("(?m)^queued_goals=([^\\r\\n]+)$");
    private static final Pattern CARD_ID = Pattern.compile("\\b(card-[a-z0-9]{4,24}-[a-f0-9]{1,8})\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern CARD_TITLE_QUOTED = Pattern.compile("(?:「([^」\\r\\n]+)」|\"([^\"\\r\\n]+)\")");

    private String selectedGoal = "";
    private String selectedGoalId = "";
    /** The goal the saved plan or the created task names, for a run that kept its goal and never called select. */
    private String workedGoalId = "";
    private String workedGoal = "";
    private String createdQuestId = "";
    private String trackedQuestId = "";
    private final List<String> questSteps = new ArrayList<>();
    private final List<String> questTargetItems = new ArrayList<>();
    private final List<String> queuedGoalTitles = new ArrayList<>();
    private boolean selectedGoalPreserved;
    private boolean planSaved;
    private String questTitle = "";
    private boolean tracked;
    private final List<CardAction> cards = new ArrayList<>();
    private String quickClaimNote = "";
    private String verifiedRecipes = "";

    private PlanningOutcome() { }

    /** @param goalTitle a goal id to its title, or null when unknown */
    public static PlanningOutcome from(List<Call> calls, Function<String, String> goalTitle) {
        PlanningOutcome outcome = new PlanningOutcome();
        if (calls == null) return outcome;
        for (Call call : calls) {
            if (call == null || call.name() == null || failed(call.output())) continue;
            switch (call.name()) {
                case "pack_route" -> {
                    if ("select".equals(text(call.args(), "action"))) {
                        SelectionReceipt receipt = selectionReceipt(call.output());
                        if (receipt != null) {
                            String title = goalTitle == null ? null : goalTitle.apply(receipt.goalId());
                            outcome.selectedGoal = title == null || title.isBlank() ? receipt.goalId() : title;
                            outcome.selectedGoalId = receipt.goalId();
                            outcome.selectedGoalPreserved = receipt.preserved();
                        }
                    }
                }
                case "goal_guidance" -> {
                    // GoalGuidanceSkill.save uses this fixed positive receipt; rejection prose is not a save.
                    if ("save".equals(text(call.args(), "action"))
                            && call.output().startsWith("路线摘要已保存。")) {
                        outcome.planSaved = true;
                        outcome.workedOn(text(call.args(), "goal_id"), goalTitle);
                        String note = text(call.args(), "quick_claim_note");
                        if (!note.isBlank()) outcome.quickClaimNote = note;
                        Matcher queued = QUEUED_GOALS.matcher(call.output());
                        if (queued.find()) {
                            outcome.queuedGoalTitles.clear();
                            for (String part : queued.group(1).split(",")) {
                                String gid = part.strip();
                                if (gid.isEmpty()) continue;
                                String title = goalTitle == null ? null : goalTitle.apply(gid);
                                outcome.queuedGoalTitles.add(title == null || title.isBlank() ? gid : title);
                            }
                        }
                    }
                }
                case "create_quest" -> {
                    if (ReceiptText.startsWithPhrase(call.output(), "minesystem.receipt.quest.created")) {
                        outcome.questTitle = text(call.args(), "title");
                        Matcher created = CREATED_ID.matcher(call.output());
                        outcome.createdQuestId = created.find() ? created.group(1) : "";
                        outcome.workedOn(text(call.args(), "goal_id"), goalTitle);
                        outcome.questSteps.clear();
                        outcome.questSteps.addAll(steps(call.args()));
                        outcome.questTargetItems.clear();
                        outcome.questTargetItems.addAll(PlanningRecipeNotes.extractConcreteTargets(call.args()));
                        Matcher trackedCreated = TRACKED_CREATED.matcher(call.output());
                        if (trackedCreated.find()) {
                            String id = trackedCreated.group(1).strip();
                            outcome.tracked = true;
                            outcome.trackedQuestId = id.isEmpty() ? outcome.createdQuestId : id;
                        }
                    }
                }
                case "track_quest" -> {
                    if (ReceiptText.startsWithPhrase(call.output(), "minesystem.receipt.quest.tracked")) {
                        outcome.tracked = true;
                        outcome.trackedQuestId = text(call.args(), "id");
                    }
                }
                case "make_card" -> {
                    boolean created = ReceiptText.startsWithPhrase(call.output(), "minesystem.receipt.card.created");
                    boolean updated = !created && ReceiptText.startsWithPhrase(call.output(), "minesystem.receipt.card.updated");
                    if (created || updated) {
                        String id = extractCardId(call.output(), text(call.args(), "id"));
                        String title = text(call.args(), "title");
                        if (title.isBlank()) title = extractCardTitle(call.output());
                        if (!title.isBlank() || !id.isBlank()) {
                            outcome.addCard(new CardAction(id, title.isBlank() ? id : title,
                                    updated ? CardActionKind.UPDATED : CardActionKind.CREATED));
                        }
                    }
                }
                case "show_card" -> {
                    if (ReceiptText.startsWithPhrase(call.output(), "minesystem.receipt.card.shown")) {
                        String id = extractCardId(call.output(), text(call.args(), "id"));
                        String title = extractCardTitle(call.output());
                        if (!title.isBlank() || !id.isBlank()) {
                            outcome.addCard(new CardAction(id, title.isBlank() ? id : title, CardActionKind.SHOWN));
                        }
                    }
                }
                default -> { }
            }
        }
        outcome.verifiedRecipes = PlanningRecipeNotes.collect(calls, outcome.questTargetItems, null);
        return outcome;
    }

    public static PlanningOutcome fromQueuedPromotion(String goalId, String goalTitle, String questId,
                                                      String questTitle, List<String> stepLines,
                                                      boolean tracked, List<String> remainingTitles) {
        return fromQueuedPromotion(goalId, goalTitle, questId, questTitle, stepLines, List.of(), tracked, remainingTitles);
    }

    public static PlanningOutcome fromQueuedPromotion(String goalId, String goalTitle, String questId,
                                                      String questTitle, List<String> stepLines,
                                                      List<String> targetItems,
                                                      boolean tracked, List<String> remainingTitles) {
        return fromQueuedPromotion(goalId, goalTitle, questId, questTitle, stepLines, targetItems,
                tracked, remainingTitles, List.of());
    }

    public static PlanningOutcome fromQueuedPromotion(String goalId, String goalTitle, String questId,
                                                      String questTitle, List<String> stepLines,
                                                      List<String> targetItems,
                                                      boolean tracked, List<String> remainingTitles,
                                                      List<CardAction> resurfacedCards) {
        PlanningOutcome outcome = new PlanningOutcome();
        outcome.selectedGoalId = goalId == null ? "" : goalId.strip();
        outcome.selectedGoal = goalTitle == null || goalTitle.isBlank() ? outcome.selectedGoalId : goalTitle.strip();
        outcome.workedGoalId = outcome.selectedGoalId;
        outcome.workedGoal = outcome.selectedGoal;
        outcome.planSaved = true;
        outcome.createdQuestId = questId == null ? "" : questId.strip();
        outcome.questTitle = questTitle == null ? "" : questTitle.strip();
        if (stepLines != null) outcome.questSteps.addAll(stepLines);
        if (targetItems != null) outcome.questTargetItems.addAll(targetItems);
        outcome.tracked = tracked;
        outcome.trackedQuestId = tracked ? outcome.createdQuestId : "";
        if (remainingTitles != null) outcome.queuedGoalTitles.addAll(remainingTitles);
        if (resurfacedCards != null) {
            for (CardAction card : resurfacedCards) outcome.addCard(card);
        }
        return outcome;
    }

    private void addCard(CardAction action) {
        if (action == null) return;
        if (!action.id().isBlank()) {
            for (CardAction existing : cards) {
                if (action.id().equals(existing.id())) return;
            }
        }
        cards.add(action);
    }

    private static String extractCardId(String output, String fallback) {
        if (output != null) {
            String firstLine = output.split("\\R", 2)[0];
            Matcher m = CARD_ID.matcher(firstLine);
            if (m.find()) return m.group(1);
        }
        return fallback == null ? "" : fallback.strip();
    }

    private static String extractCardTitle(String output) {
        if (output == null || output.isBlank()) return "";
        String firstLine = output.split("\\R", 2)[0];
        Matcher m = CARD_TITLE_QUOTED.matcher(firstLine);
        if (m.find()) {
            String zh = m.group(1);
            if (zh != null && !zh.isBlank()) return zh.strip();
            String en = m.group(2);
            if (en != null && !en.isBlank()) return en.strip();
        }
        return "";
    }

    /** Created quest id, or empty when no quest was created. */
    public String createdQuestId() {
        return createdQuestId;
    }

    /** Knowledge cards created, updated, or resurfaced in this run. */
    public List<CardAction> cardActions() {
        return List.copyOf(cards);
    }

    /** Distinct non-blank card ids created, updated, or resurfaced in this run. */
    public List<String> cardIds() {
        List<String> out = new ArrayList<>();
        for (CardAction action : cards) {
            if (action.id() != null && !action.id().isBlank() && !out.contains(action.id())) {
                out.add(action.id());
            }
        }
        return out;
    }

    /** Concrete item IDs from the created or promoted quest's item steps. */
    public List<String> questTargetItems() {
        return List.copyOf(questTargetItems);
    }

    /** Optional brief reminder of Tier-2 click-to-claim checkmark rewards (chapter + node) for announcement turn. */
    public String quickClaimNote() {
        return quickClaimNote;
    }

    /** Compact verified modpack recipe notes carried from planning to the main thread. */
    public String verifiedRecipes() {
        return verifiedRecipes;
    }

    /** Attaches verified recipe notes collected after planning or queue promotion. */
    public PlanningOutcome withVerifiedRecipes(String recipes) {
        this.verifiedRecipes = recipes == null ? "" : recipes.strip();
        return this;
    }

    private void workedOn(String goalId, Function<String, String> goalTitle) {
        if (goalId == null || goalId.isBlank() || !workedGoalId.isEmpty()) return;
        workedGoalId = goalId;
        String title = goalTitle == null ? null : goalTitle.apply(goalId);
        workedGoal = title == null || title.isBlank() ? goalId : title;
    }

    /** Tracking was moved to the task this run created; tracking some other task is not that. */
    private boolean trackedTheNewTask() {
        return tracked && !createdQuestId.isEmpty() && createdQuestId.equals(trackedQuestId);
    }

    /** The plan is saved and the task published: what a planning request is for. */
    public boolean workDone() {
        return planSaved && !questTitle.isBlank();
    }

    /** Any confirmed effect matters, including a saved plan or tracking without a new task. */
    public boolean hasAction() {
        return !selectedGoal.isBlank() || planSaved || !questTitle.isBlank() || tracked || !cards.isEmpty();
    }

    /** Only tool receipts are factual; the planner's freeform handoff cannot override their status. */
    public String observation(String handoff) {
        StringBuilder out = new StringBuilder("系统刚替用户安排好了下一步：").append(String.join("；", facts()));
        if (!quickClaimNote.isBlank()) {
            out.append("\n顺手可领的勾选奖励提醒：").append(quickClaimNote);
        }
        if (!verifiedRecipes.isBlank()) {
            out.append("\n本次已核实的本包配方（未列出的物品不要按原版默认猜）：\n").append(verifiedRecipes);
        }
        return out.toString();
    }

    /** The plain line shown when her turn fails. */
    public String template() {
        return "已为你安排下一步：" + String.join("；", facts()) + "。";
    }

    List<String> facts() {
        List<String> facts = new ArrayList<>();
        if (!selectedGoal.isBlank()) facts.add((selectedGoalPreserved ? "保留当前目标「" : "选定目标「") + selectedGoal + "」");
        if (planSaved) facts.add("保存了这个目标的执行计划");
        if (!queuedGoalTitles.isEmpty()) {
            StringBuilder queued = new StringBuilder("并预排了后续目标");
            for (String title : queuedGoalTitles) queued.append("「").append(title).append("」");
            facts.add(queued.toString());
        }
        if (!questTitle.isBlank()) facts.add("本地保存了任务「" + questTitle + "」（服务端尚未确认）"
                + (trackedTheNewTask() ? "，已设为追踪任务" : tracked ? "" : "，没有改动当前追踪的任务"));
        if (tracked && !trackedTheNewTask()) facts.add("调整了追踪的任务");
        for (CardAction card : cards) {
            String verb = switch (card.kind()) {
                case CREATED -> "写了知识卡「";
                case UPDATED -> "更新了知识卡「";
                case SHOWN -> "提及了知识卡「";
            };
            facts.add(verb + card.title() + "」");
        }
        return facts;
    }

    /** The receipt's one-line head in the chat transcript. */
    public String receiptLabel() {
        if (!questTitle.isBlank()) return "自动规划：创建了任务「" + questTitle + "」";
        if (!selectedGoal.isBlank()) return "自动规划：选定目标「" + selectedGoal + "」";
        if (!workedGoal.isBlank()) return "自动规划：目标「" + workedGoal + "」";
        return "自动规划";
    }

    /**
     * What this planning run did, kept in the chat transcript (role "planning", never sent to the chat model)
     * and handed to every later planning run: the goal with its id, the plan, the task with its steps, the cards.
     */
    public String receiptText() {
        List<String> lines = new ArrayList<>();
        if (!selectedGoal.isBlank())
            lines.add((selectedGoalPreserved ? "沿用目标「" : "选定目标「") + selectedGoal + "」" + idTag(selectedGoalId, selectedGoal));
        else if (!workedGoal.isBlank())
            // A run that kept its goal never calls select; the plan and the task still say which goal it was.
            lines.add("沿用目标「" + workedGoal + "」" + idTag(workedGoalId, workedGoal));
        if (planSaved) lines.add("保存了执行计划");
        if (!queuedGoalTitles.isEmpty()) {
            StringBuilder queued = new StringBuilder("预排了后续目标");
            for (String title : queuedGoalTitles) queued.append("「").append(title).append("」");
            lines.add(queued.toString());
        }
        if (!questTitle.isBlank()) {
            lines.add("创建了任务「" + questTitle + "」（本地创建，当时服务端尚未确认）" + (trackedTheNewTask() ? "，已设为追踪" : ""));
            for (int i = 0; i < questSteps.size(); i++) lines.add("  " + (i + 1) + ". " + questSteps.get(i));
        }
        if (tracked && !trackedTheNewTask())
            lines.add("调整了追踪的任务" + (trackedQuestId.isEmpty() ? "" : "（id=" + trackedQuestId + "）"));
        for (CardAction card : cards) {
            String verb = switch (card.kind()) {
                case CREATED -> "写了知识卡「";
                case UPDATED -> "更新了知识卡「";
                case SHOWN -> "提及了知识卡「";
            };
            lines.add(verb + card.title() + "」" + idTag(card.id(), card.title()));
        }
        if (!quickClaimNote.isBlank()) lines.add("顺手领奖提醒：" + quickClaimNote);
        if (!verifiedRecipes.isBlank()) lines.add("已核实配方：\n" + verifiedRecipes);
        return String.join("\n", lines);
    }

    private static String idTag(String id, String title) {
        return id == null || id.isBlank() || id.equals(title) ? "" : "[" + id + "]";
    }

    private static List<String> steps(JsonObject args) {
        List<String> out = new ArrayList<>();
        try {
            if (args == null || !args.has("steps") || !args.get("steps").isJsonArray()) return out;
            for (var element : args.getAsJsonArray("steps")) {
                if (!element.isJsonObject() || out.size() >= 12) continue;
                JsonObject step = element.getAsJsonObject();
                String desc = text(step, "desc"), type = text(step, "type"), target = text(step, "target");
                int amount = 1;
                try { if (step.has("amount")) amount = step.get("amount").getAsInt(); } catch (RuntimeException notNumber) { }
                String concrete = (type + " " + target).strip() + (amount > 1 ? "×" + amount : "");
                out.add(desc.isBlank() ? concrete : desc + "（" + concrete + "）");
            }
        } catch (RuntimeException malformed) {
            // A malformed step list still leaves the task's title in the receipt.
        }
        return out;
    }

    private record SelectionReceipt(String goalId, boolean preserved) { }

    private static SelectionReceipt selectionReceipt(String output) {
        if (output == null) return null;
        Matcher matcher = SELECTION_RECEIPT.matcher(output);
        if (!matcher.find()) return null;
        String id = matcher.group(2).strip();
        return id.isEmpty() ? null : new SelectionReceipt(id, "preserved".equals(matcher.group(1)));
    }

    private static boolean failed(String output) {
        return output == null || output.isBlank() || output.startsWith("Error");
    }

    private static String text(JsonObject args, String key) {
        try {
            return args != null && args.has(key) && args.get(key).isJsonPrimitive() ? args.get(key).getAsString().strip() : "";
        } catch (RuntimeException notText) {
            return "";
        }
    }
}
