package com.minesystem.agent;

import com.minesystem.affinity.Affinity;
import com.minesystem.affinity.AffinityLog;
import com.minesystem.config.PromptSettings;
import com.minesystem.goals.BaseGoal;
import com.minesystem.goals.GoalProgress;
import com.minesystem.goals.GoalSet;
import com.minesystem.journal.JournalEntry;
import com.minesystem.persona.Persona;
import com.minesystem.persona.StoryProgress;
import com.minesystem.world.WorldSnapshot;

import java.util.ArrayList;
import java.util.Map;
import java.util.List;

/**
 * Assembles the two halves of what a request contains: the system prompt, which is the same
 * bytes for every request in a conversation, and the situation, which is written once per turn
 * and travels inside the conversation itself.
 *
 * <p>The split exists for the provider's prompt cache, and the rule behind it is worth stating
 * because it is not the order the prose wants: <b>anything that changes has to come after
 * everything it would otherwise invalidate</b>. A cache matches a prefix of the request, so one
 * changed byte near the top throws away every token after it - and the world snapshot used to sit
 * inside the system prompt, which meant a player who walked two blocks re-charged their whole
 * conversation. What stays here is what does not move: who she is, how she speaks, the standing
 * she judges the player by, the rules, and which goal line is active. What moves - where the
 * player is, what they hold, how far the plan has come, the journal, the events behind the
 * standing - is built by {@link #situation} and stored as a message of the turn it describes, so
 * the next request extends the last one instead of rewriting it.
 *
 * <p>Composition order inside the stable half: who she is, the life behind it (as the actor's
 * notes, when the persona opts in) and what it left, what she can say, then the relationship
 * standing - which selects rows from the persona's own table rather than injecting generic
 * instructions, so the same relationship reads differently for each persona - then the rules,
 * and last how she speaks, because what sits nearest the reply weighs most.
 */
public final class PromptBuilder {

    /** Journal entries offered as quotable history. */
    private static final int JOURNAL_LINES = 8;
    private static final int GOAL_PREVIEW_LIMIT = 8;
    private static final int BRANCH_PREVIEW_LIMIT = 3;
    private static final int BRANCH_OPTION_LIMIT = 4;

    private PromptBuilder() {
    }

    /**
     * Persona-authored text enters the prompt flattened: the model mirrors the
     * formatting it is shown, and a prompt full of hard breaks teaches it to
     * break its own replies into paragraphs the voice then reads as gaps.
     */
    private static String flat(String text) {
        return text == null ? "" : text.replace("\n", "");
    }

    /**
     * The prompt that does not change while a conversation lasts.
     *
     * <p>Deliberately free of anything a tick can alter: the same persona, standing and goal line
     * have to produce the same bytes, or a cache saves nothing. The one thing here that can move
     * is the standing itself - a dimension crossing a tier, a facet unlocking, a chapter opening -
     * and those are events rather than per-turn noise, which is the trade this makes on purpose.
     *
     * @param persona  the companion's fixed character
     * @param affinity current standing, drives the expression table
     * @param goalSet  active roadmap, may be null
     */
    public static String build(Persona persona, Affinity affinity, GoalSet goalSet) {
        StringBuilder sb = new StringBuilder();

        PromptSettings prompts = PromptSettings.current();
        if (prompts.systemRole != null && !prompts.systemRole.isBlank()) {
            sb.append("# 角色契约\n").append(flat(prompts.systemRole)).append("\n");
            sb.append("提示中「你」指本人格、「用户」指玩家；实际对白用「你」称呼用户。\n");
        }
        // Shared lore must also apply to external personas without a backstory.
        if (prompts.systemOrigin != null && !prompts.systemOrigin.isBlank()) {
            sb.append("\n# 系统共用来历（内部世界观）\n").append(flat(prompts.systemOrigin)).append("\n");
        }
        // --- stable character ---
        sb.append("# 你是谁\n");
        sb.append(flat(persona.identity.isBlank() ? persona.name : persona.identity)).append("\n");
        if (!persona.coreTension.isBlank()) {
            sb.append("\n# 你的内核\n").append(flat(persona.coreTension)).append("\n");
        }
        if (persona.values.length > 0) {
            sb.append("\n# 你的价值排序（冲突时按此顺序）\n");
            for (int i = 0; i < persona.values.length; i++) {
                sb.append(i + 1).append(". ").append(flat(persona.values[i])).append("\n");
            }
        }
        // --- where she comes from: the life (actor's notes), what it left, what she can say ---
        boolean hasActorNotes = appendActorNotes(sb, persona, prompts);
        appendHabits(sb, persona);
        appendBackstory(sb, persona);
        boolean hasCustomGuard = persona.backstory != null
                && persona.backstory.guard != null && !persona.backstory.guard.isBlank();
        if (!hasActorNotes && !hasCustomGuard
                && prompts.memoryBoundary != null && !prompts.memoryBoundary.isBlank()) {
            sb.append("\n# 生前经历与记忆边界\n")
                    .append(flat(prompts.memoryBoundary)).append("\n");
        }

        if (!persona.relationship.isBlank()) {
            sb.append("\n# 你与用户的关系\n").append(flat(persona.relationship)).append("\n");
        }

        // --- relationship standing (the only persona section that varies) ---
        if (affinity != null) {
            sb.append("\n# 你此刻对用户的判断\n");
            // Not "a long-formed impression": standing starts at zero, and on the first meeting
            // that wording told the model it already knew the player well.
            sb.append("这是你此刻对用户的印象，不要直接报出来，只体现在你的措辞与做法里。\n");
            for (String dimension : Affinity.DIMENSIONS) {
                String tier = affinity.tier(dimension);
                String line = flat(persona.lineFor(dimension, tier));
                if (line.isBlank()) continue;
                sb.append("- ").append(dimensionLabel(dimension))
                        .append("（").append(tierLabel(tier)).append("）：").append(line).append("\n");
            }
        }

        // --- bottom line, always restated ---
        if (persona.bottomLine.length > 0) {
            sb.append("\n# 底线（无论关系如何都不越过）\n");
            for (String line : persona.bottomLine) sb.append("- ").append(line).append("\n");
        }

        // --- facets unlocked by the relationship ---
        List<String> facets = unlockedFacets(persona, affinity);
        if (!facets.isEmpty()) {
            sb.append("\n# 已解锁的表达层\n");
            for (String facet : facets) sb.append("- ").append(flat(facet)).append("\n");
        }

        if (goalSet != null) {
            sb.append("\n# 当前目标线：").append(goalSet.title).append("\n");
            if (!goalSet.desc.isBlank()) sb.append(goalSet.desc).append("\n");
            sb.append("\n规则：").append(flat(PromptSettings.current().goalRules)).append("\n");
            // Progress and unlocked nodes are fetched on demand in ordinary chat so moving numbers
            // neither invalidate the cached prefix nor re-bill a static goal dump every turn.
            sb.append("目标进度与任务详情不每轮推送，需要时调 query_goals / query_quests（看跨章宏观规划可读取整包路线）。\n");
        } else {
            sb.append("\n# 当前目标线\n用户还没有选择目标线。目标线由用户在目标面板选择，你可以提议；选定后系统会自动安排目标和任务。\n");
        }

        // Where the model is told to emit the leading expression tag. Without this the
        // whole expression pipeline is unreachable: the parser and the player are wired
        // and the clips exist, but a model never guesses the "[e:name]" syntax, so nothing
        // ever asked for an expression.
        appendExpressionGuide(sb, persona);

        // --- tool guidance ---
        // Kept short on purpose. Each tool's own description is sent with every request as
        // part of its schema, and it already says how that tool is used — the mod-to-entry
        // route for the encyclopedia, the field list for make_card, and that results are
        // paged. Repeating those here cost about 40% of this prompt for no new information,
        // and the bulk of it sat after the persona, where it crowded out how she talks.
        // What follows is only what a tool description cannot know: when to reach for a card
        // at all, and the honesty rules that outrank looking helpful.
        sb.append("\n# 工具与知识卡\n");
        sb.append(flat(PromptSettings.current().toolGuidance)).append("\n");
        // Only the recipe-authority rule; the route procedure is in pack_route's own description.
        sb.append("\n# 整合包里的配方\n").append(PackAnalysisPolicy.KNOWLEDGE_RULES).append('\n');
        // Fixed in code, not in toolGuidance or the persona: both are player-editable, and a player
        // writing a persona cannot be expected to know cards need this.
        sb.append(ToolReceiptRules.CARD_REPLY).append('\n');
        sb.append('\n').append(TASK_CHANGE_RULES).append('\n');
        sb.append(ON_DEMAND_STATUS_RULES).append('\n');
        String skillCatalog = SkillStore.catalogSection();
        if (!skillCatalog.isBlank()) {
            sb.append(skillCatalog);
        }

        if (prompts.conversationIntent != null && !prompts.conversationIntent.isBlank()) {
            sb.append("\n# 对话意图与回应\n").append(flat(prompts.conversationIntent)).append("\n");
        }

        // --- voice, last ---
        // The voice used to sit a third of the way in, followed by expression syntax, tool rules,
        // the modpack workflow and intent rules, so the last thing read before speaking was
        // procedure. What sits nearest the reply weighs most, so how she talks goes here.
        sb.append(SpeakTool.promptSection(SpeakTool.limit()));
        appendVoice(sb, persona);

        // --- reply length ---
        // The length is an instruction, not a limit: a hard cap would cut sentences
        // in half, which reads as a fault rather than as brevity.
        sb.append("\n# 说话长度\n");
        sb.append(flat(PromptSettings.current().replyLength)).append("\n");

        return sb.toString().trim();
    }

    /**
     * Compact persona-core prompt for private daily affinity reviews: keeps identity, values,
     * relationship standing, bottom lines and unlocked facets, while omitting actorNotes, goal/recipe
     * procedures, expressions, speak mechanics and speech examples.
     */
    public static String buildForAffinityReview(Persona persona, Affinity affinity) {
        if (persona == null) return "";
        StringBuilder sb = new StringBuilder();
        PromptSettings prompts = PromptSettings.current();
        if (prompts.systemRole != null && !prompts.systemRole.isBlank()) {
            sb.append("# 角色契约\n").append(flat(prompts.systemRole)).append("\n");
        }
        sb.append("# 你是谁\n");
        sb.append(flat(persona.identity.isBlank() ? persona.name : persona.identity)).append("\n");
        if (!persona.coreTension.isBlank()) {
            sb.append("\n# 你的内核\n").append(flat(persona.coreTension)).append("\n");
        }
        if (persona.values.length > 0) {
            sb.append("\n# 你的价值排序（冲突时按此顺序）\n");
            for (int i = 0; i < persona.values.length; i++) {
                sb.append(i + 1).append(". ").append(flat(persona.values[i])).append("\n");
            }
        }
        appendHabits(sb, persona);
        if (!persona.relationship.isBlank()) {
            sb.append("\n# 你与用户的关系\n").append(flat(persona.relationship)).append("\n");
        }
        if (affinity != null) {
            sb.append("\n# 你此刻对用户的判断\n");
            for (String dimension : Affinity.DIMENSIONS) {
                String tier = affinity.tier(dimension);
                String line = flat(persona.lineFor(dimension, tier));
                if (line.isBlank()) continue;
                sb.append("- ").append(dimensionLabel(dimension))
                        .append("（").append(tierLabel(tier)).append("）：").append(line).append("\n");
            }
        }
        if (persona.bottomLine.length > 0) {
            sb.append("\n# 底线（无论关系如何都不越过）\n");
            for (String line : persona.bottomLine) sb.append("- ").append(line).append("\n");
        }
        List<String> facets = unlockedFacets(persona, affinity);
        if (!facets.isEmpty()) {
            sb.append("\n# 已解锁的表达层\n");
            for (String facet : facets) sb.append("- ").append(flat(facet)).append("\n");
        }
        return sb.toString().trim();
    }

    /** Fixed (not player-editable): real-time world/vitals/activity/journal are fetched via player_status on demand. */
    static final String ON_DEMAND_STATUS_RULES = "实时状态（位置/血食/天气/手持/活动/事件记录）不每轮推送：看眼下处境调player_status，背包list_inventory，闲聊不调。";

    /** Fixed (not player-editable): what to do when the user wants the tracked task dropped, skipped or replaced. */
    static final String TASK_CHANGE_RULES = "# 用户要换掉或放弃当前任务时\n"
            + "用户明确要放弃、跳过或换掉当前任务时，不要只说“先放下”，本轮办完：query_quests 取 id/task_token → abandon_quest 放弃 → "
            + "query_goals 选非可选已解锁新目标并 goal_guidance save 或 create_quest，再告知结果。仅抱怨未要求改动先询问。";

    /**
     * Adds the character's history, chapter by chapter as the relationship allows.
     *
     * <p>The summary is always sent and only says how to play her; the chapters say
     * why she is like that, and arrive as she opens up. Sending the whole history
     * from the start would let the model reference things the player has not
     * earned, which both spoils the reveal and makes the character feel
     * inappropriately intimate at low affinity.
     *
     * <p>The guard line is what stops the model filling the gaps itself. Without it,
     * an incomplete history reads as an invitation to invent one, and invented
     * history is worse than none: it contradicts the chapters that come later.
     */
    /**
     * Adds only the safe, stable part of the character's history. Full chapter text and
     * the true name are deliberately absent: they belong to a story delivery situation,
     * so the stable prefix does not change merely because a chapter became eligible.
     */
    private static void appendBackstory(StringBuilder sb, Persona persona) {
        Persona.Backstory backstory = persona.backstory;
        if (backstory == null) return;

        if (backstory.summary != null && !backstory.summary.isBlank()) {
            sb.append("\n# 你的来历（安全的已知部分）\n")
                    .append(flat(backstory.summary).strip()).append("\n");
        }
        if (backstory.guard != null && !backstory.guard.isBlank()) {
            sb.append("\n").append(flat(backstory.guard).strip()).append("\n");
        }
        if (persona.realName != null && !persona.realName.isBlank()) {
            sb.append("未正式交付真名前只用公开称呼，不主动透露。\n");
        }
    }

    /**
     * The whole life, as the actor's notes, for a persona that opts in.
     *
     * <p>A person is shaped by what happened to them, and a model playing one is shaped by what
     * it is shown. Gating chapters out of the prompt kept the character from saying them, but it
     * also left the model playing someone without a past until the relationship was deep, which
     * is where the flat, rule-driven early voice came from. Here the model knows the life and is
     * told the character cannot recall it: what is gated is speech, not understanding.
     *
     * <p>The true name is redacted regardless of standing. It is the one secret that is a single
     * token, so it is the easiest to leak, and leaving it out keeps these bytes identical for the
     * whole relationship - the notes never change with affinity, so they never break the cache.
     */
    private static boolean appendActorNotes(StringBuilder sb, Persona persona, PromptSettings prompts) {
        if (!persona.actorKnowsBackstory || persona.backstory == null
                || persona.backstory.chapters == null || persona.backstory.chapters.isEmpty()) {
            return false;
        }
        StringBuilder notes = new StringBuilder();
        for (Persona.Chapter chapter : persona.backstory.chapters) {
            if (chapter == null || chapter.text == null || chapter.text.isBlank()) continue;
            notes.append("- ");
            if (chapter.title != null && !chapter.title.isBlank()) {
                notes.append("【").append(redactName(persona, flat(chapter.title).strip())).append("】");
            }
            notes.append(redactName(persona, flat(chapter.text).strip())).append("\n");
        }
        if (notes.isEmpty()) return false;
        sb.append("\n# 演员笔记：你完整的一生（你此刻想不起来）\n");
        if (prompts.actorFrame != null && !prompts.actorFrame.isBlank()) {
            sb.append(flat(prompts.actorFrame)).append("\n");
        }
        sb.append(notes);
        return true;
    }

    /**
     * Replaces the true name with a placeholder: both written forms whole, then each part of a
     * multi-part name, because a chapter that hands the name over also tends to offer the short
     * form ("埃莉诺" from "埃莉诺·阿什韦尔"). Whole forms go first so a part never leaves the
     * rest of the full name behind. A nickname that is not a part of the name is not something
     * this can know; the author keeps such forms out of chapter text.
     */
    static String redactName(Persona persona, String text) {
        String result = text;
        List<String> parts = new ArrayList<>();
        for (String form : new String[]{persona.realName, persona.realNameKana}) {
            if (form == null || form.isBlank()) continue;
            result = result.replace(form.strip(), "（真名）");
            for (String part : form.strip().split("[·・•\\s]+")) {
                if (!part.isBlank() && !part.equals(form.strip())) parts.add(part);
            }
        }
        parts.sort((left, right) -> Integer.compare(right.length(), left.length()));
        for (String part : parts) result = result.replace(part, "（真名）");
        return result;
    }

    /** What the forgetting left behind: habits she keeps without knowing where they came from. */
    private static void appendHabits(StringBuilder sb, Persona persona) {
        if (persona.habits == null || persona.habits.length == 0) return;
        List<String> lines = new ArrayList<>();
        for (String habit : persona.habits) {
            if (habit != null && !habit.isBlank()) lines.add(flat(habit).strip());
        }
        if (lines.isEmpty()) return;
        sb.append("\n# 留下来的习惯（你不知道它们从哪来）\n");
        for (String line : lines) sb.append("- ").append(line).append("\n");
    }

    /**
     * How she speaks, and examples of it.
     *
     * <p>Examples with an occasion are listed first and under a heading that says what to take
     * from them: a model copies the shape of bare lines (length, opening, a closing question)
     * rather than their words, so "do not copy" never stopped it. A persona with only bare
     * lines keeps the old heading, so its prompt reads as it did.
     */
    private static void appendVoice(StringBuilder sb, Persona persona) {
        if (!persona.speechStyle.isBlank()) {
            sb.append("\n# 你说话的方式\n").append(flat(persona.speechStyle)).append("\n");
        }
        List<String> scenes = new ArrayList<>();
        if (persona.speechScenes != null) {
            for (Persona.SpeechScene scene : persona.speechScenes) {
                if (scene == null || scene.line == null || scene.line.isBlank()) continue;
                String context = scene.context == null ? "" : flat(scene.context).strip();
                String rawLine = flat(scene.line).strip();
                String expr = leadingExpression(rawLine, persona);
                String line = withoutTag(rawLine);
                String meta = formatSceneMeta(context, expr);
                scenes.add(meta.isEmpty() ? line : "（" + meta + "）" + line);
            }
        }
        if (scenes.isEmpty() && persona.speechExamples.length == 0) return;
        if (scenes.isEmpty()) {
            sb.append("\n# 语气示例（以下是你对用户说的话，只模仿语感，不要照抄）\n");
        } else {
            sb.append("\n# 不同场合下的你（学的是你这个人，不是这些句式；括号里是场合与表情参考，不是台词）\n");
        }
        for (String scene : scenes) sb.append("  ").append(scene).append("\n");
        for (String example : persona.speechExamples) sb.append("  ").append(withoutTag(example)).append("\n");
    }

    private static final java.util.regex.Pattern LEADING_EXPR_TAG =
            java.util.regex.Pattern.compile("^\\s*\\[e:([^]]*)]\\s*");

    /** Extracts a declared leading expression name from a scene line without emitting raw tag syntax. */
    private static String leadingExpression(String line, Persona persona) {
        if (line == null || line.isBlank()) return "";
        java.util.regex.Matcher matcher = LEADING_EXPR_TAG.matcher(line);
        if (!matcher.find()) return "";
        String expr = matcher.group(1).strip();
        if (expr.isEmpty()) return "";
        if (persona != null && persona.expressions != null && !persona.expressions.isEmpty()
                && !persona.expressions.containsKey(expr)) {
            return "";
        }
        return expr;
    }

    private static String formatSceneMeta(String context, String expr) {
        boolean hasContext = context != null && !context.isEmpty();
        boolean hasExpr = expr != null && !expr.isEmpty();
        if (hasContext && hasExpr) return context + "｜表情：" + expr;
        if (hasContext) return context;
        if (hasExpr) return "表情：" + expr;
        return "";
    }

    /**
     * An example line without a leading expression tag. Expressions are chosen in speak's own
     * field now, and a sample opening with "[e:...]" would teach the model to write the tag into
     * what it says.
     */
    static String withoutTag(String line) {
        return line == null ? "" : line.replaceFirst("^\\s*\\[e:[^]]*]\\s*", "");
    }

    /**
     * Tells the model which expressions exist and how to name one.
     *
     * <p>The list is built from the persona's own declarations, never hardcoded, so a
     * persona that adds an expression makes it available without a code change. The
     * rule that matters is placement: the tag goes at the very start and there is at
     * most one, which is what lets the client resolve it from the first few
     * characters instead of scanning the whole reply.
     */
    private static void appendExpressionGuide(StringBuilder sb, Persona persona) {
        Map<String, String> expressions = persona.expressions;
        if (expressions == null || expressions.isEmpty()) return;

        sb.append("\n# 表情（在 speak 的 expression 里选，勿写标签）\n");
        boolean first = true;
        for (Map.Entry<String, String> entry : expressions.entrySet()) {
            if (!first) sb.append("、");
            first = false;
            sb.append(entry.getKey());
            String hint = persona.expressionHints == null ? null : persona.expressionHints.get(entry.getKey());
            if (hint != null && !hint.isBlank()) sb.append("（").append(hint.strip()).append("）");
        }
        sb.append("\n");
        if (persona.expressionHints == null || persona.expressionHints.isEmpty()) {
            sb.append("不确定时选平时的表情。\n");
        }
    }

    private static void appendGoalState(StringBuilder sb, GoalSet set, GoalProgress progress) {
        if (progress == null) return;

        List<BaseGoal> available = progress.available(set);
        sb.append("进度：").append(progress.completionPercent(set))
                .append("%；当前已解锁、可据以发布任务的节点：")
                .append(available.size()).append(" 个。\n");
        if (available.isEmpty()) return;

        sb.append("目标预览（仅 id 和名称，不是完整目录）：\n");
        for (int i = 0; i < Math.min(GOAL_PREVIEW_LIMIT, available.size()); i++) {
            BaseGoal goal = available.get(i);
            String title = flat(goal.title);
            if (title.length() > 72) title = title.substring(0, 72) + "…";
            sb.append("  - ").append(goal.id).append("：").append(title).append('\n');
        }
        if (available.size() > GOAL_PREVIEW_LIMIT) {
            sb.append("其余 ").append(available.size() - GOAL_PREVIEW_LIMIT).append(" 个未列出。\n");
        }
        sb.append("查找目标请用 query_goals(search/offset)；发布任务或说明达成条件前，先用 query_goals(goal_id) 核对详情。\n");

        int openBranches = 0;
        for (var entry : set.branchGroups().entrySet()) {
            if (!progress.isOpenChoice(set, entry.getKey())) continue;
            openBranches++;
            if (openBranches > BRANCH_PREVIEW_LIMIT) continue;
            List<BaseGoal> options = progress.branchOptions(set, entry.getKey());
            sb.append("分歧点「").append(entry.getKey()).append("」可选方向：");
            for (int i = 0; i < Math.min(BRANCH_OPTION_LIMIT, options.size()); i++) {
                if (i > 0) sb.append(" / ");
                sb.append(options.get(i).id);
            }
            if (options.size() > BRANCH_OPTION_LIMIT) sb.append(" / …");
            sb.append("。由用户选择，你可以说明取舍。\n");
        }
        if (openBranches > BRANCH_PREVIEW_LIMIT) {
            sb.append("另有 ").append(openBranches - BRANCH_PREVIEW_LIMIT)
                    .append(" 个分歧点未列出，可按需查询。\n");
        }
    }

    private static List<String> recentReasons(AffinityLog log) {
        List<String> reasons = new ArrayList<>();
        if (log == null) return reasons;
        for (AffinityLog.Entry entry : log.recent(4)) {
            if ("legacy-affinity-floor-0-100".equals(entry.eventId)) continue;
            if (entry.reason == null || entry.reason.isBlank()) continue;
            String reason = AffinityLog.displayReason(entry);
            if (reason.isBlank()) continue;
            // The model gets qualitative standing from the stable prompt. Recent evidence is
            // intentionally prose-only so audit numbers never become instructions or leaked state.
            reasons.add(dimensionLabel(entry.dimension) + "：" + reason);
        }
        return reasons;
    }

    /**
     * Facets are gated by affinity, so a cold character can gradually show more
     * without the persona itself changing.
     */
    public static List<String> unlockedFacets(Persona persona, Affinity affinity) {
        List<String> unlocked = new ArrayList<>();
        if (persona == null || persona.facets == null || persona.facets.isEmpty() || affinity == null) {
            return unlocked;
        }
        Map<String, Integer> current = affinity.snapshot();
        for (Persona.Facet facet : persona.facets) {
            if (facet == null || facet.line == null || facet.line.isBlank()) continue;
            if (!facet.unlockedBy(current)) continue;
            unlocked.add(facet.title == null || facet.title.isBlank()
                    ? facet.line : facet.title + "：" + facet.line);
        }
        return unlocked;
    }

    /** Chinese labels for the dimensions, for the prompt only. */
    private static String dimensionLabel(String dimension) {
        return Affinity.dimensionLabel(dimension);
    }

    private static String tierLabel(String tier) {
        return Affinity.tierLabel(tier);
    }

    /**
     * What is true right now, written once per turn and sent as a message of that turn.
     *
     * <p>This is the half that changes, and it is a message rather than a section of the system
     * prompt for one reason: it is stored with the conversation it belongs to, so the next request
     * repeats these bytes instead of replacing them. That is the whole cache argument. The reading
     * order is better too - the situation of a turn stays attached to that turn, instead of being
     * overwritten by the next one, so the model can see where the player was standing when they
     * said what they said.
     *
     * <p>Section order inside matters less than it looks, because the whole block is new this turn
     * and cached from the next one on. It follows reading order: where we are, what has been
     * recorded, how far the plan has come, and what has recently moved her judgement.
     *
     * @param goalSet  active roadmap, may be null
     * @param progress progress through that roadmap, may be null
     * @param journal  recent recorded events as rendered lines, may be empty
     * @param log      recent relationship events, may be null
     * @return the situation text, or an empty string when there is nothing to report
     */
    public static String situation(GoalSet goalSet, GoalProgress progress,
                                   List<String> journal, AffinityLog log) {
        return situation(null, null, null, goalSet, progress, journal, log);
    }

    /**
     * Builds the moving part of a turn, including at most one personal story delivery.
     * Full chapter text is kept here because this block is stored in the conversation
     * history; it never enters the stable system prefix.
     */
    public static String situation(Persona persona, Affinity affinity, StoryProgress storyProgress,
                                   GoalSet goalSet, GoalProgress progress, List<String> journal,
                                   AffinityLog log) {
        return situation(persona, affinity, storyProgress, goalSet, progress, journal, log, "");
    }

    /** Opens the "right now" section; the turn context puts the activity timeline right after it. */
    public static final String NOW_HEADER = "## 现在";

    /**
     * The moving part of a turn in fixed sections: right now, what she recorded, goals and quests
     * (with server-confirmed pending rewards), and between the two of them (what recently moved her
     * judgement, a story to tell, stories already told). Facts only; reading them is the model's job.
     * Empty sections are left out.
     */
    public static String situation(Persona persona, Affinity affinity, StoryProgress storyProgress,
                                   GoalSet goalSet, GoalProgress progress, List<String> journal,
                                   AffinityLog log, String pendingRewards) {
        StringBuilder sb = new StringBuilder();

        String world = WorldSnapshot.describe();
        if (!world.isBlank()) {
            sb.append(NOW_HEADER).append("\n").append(world.strip()).append("\n");
        }

        if (journal != null && !journal.isEmpty()) {
            sb.append("\n## 你记下的事\n");
            for (String line : journal) sb.append("- ").append(line).append("\n");
        }

        StringBuilder goals = new StringBuilder();
        if (goalSet != null && progress != null) appendGoalState(goals, goalSet, progress);
        if (pendingRewards != null && !pendingRewards.isBlank()) goals.append(pendingRewards.strip()).append("\n");
        if (!goals.isEmpty()) sb.append("\n## 目标与任务\n").append(goals);

        StringBuilder between = new StringBuilder();
        List<String> reasons = recentReasons(log);
        if (!reasons.isEmpty()) {
            between.append("最近影响你判断的事：\n");
            for (String reason : reasons) between.append("  - ").append(reason).append("\n");
        }
        appendStoryState(between, persona, storyProgress);
        if (!between.isEmpty()) sb.append("\n## 你们之间\n").append(between);
        return sb.toString().trim();
    }

    /**
     * Lean turn cues for ordinary user-initiated chat turns: omits real-time world snapshot,
     * journal history, and unlocked-goal previews (all fetched on demand via tools), keeping
     * only actionable pending rewards/shop balance and interpersonal/story-delivery state.
     */
    public static String chatSituation(Persona persona, Affinity affinity, StoryProgress storyProgress,
                                       GoalProgress progress, AffinityLog log, String pendingRewards) {
        StringBuilder sb = new StringBuilder();

        if (pendingRewards != null && !pendingRewards.isBlank()) {
            sb.append("## 待办与奖励\n").append(pendingRewards.strip()).append("\n");
        }

        StringBuilder between = new StringBuilder();
        List<String> reasons = recentReasons(log);
        if (!reasons.isEmpty()) {
            between.append("最近影响你判断的事：\n");
            for (String reason : reasons) between.append("  - ").append(reason).append("\n");
        }
        appendStoryState(between, persona, storyProgress);
        if (!between.isEmpty()) {
            if (!sb.isEmpty()) sb.append("\n");
            sb.append("## 你们之间\n").append(between);
        }
        return sb.toString().trim();
    }

    /** Adds one pending delivery and compact memories of stories already told. */
    private static void appendStoryState(StringBuilder sb, Persona persona, StoryProgress progress) {
        if (persona == null || progress == null || persona.backstory == null) return;

        Persona.Chapter pending = progress.firstPending(persona);
        if (pending != null) {
            sb.append(flat(PromptSettings.current().storyDelivery)).append("\n");
            if (pending.title != null && !pending.title.isBlank()) {
                sb.append("记忆的线索：").append(flat(pending.title)).append("\n");
            }
            if (pending.text != null && !pending.text.isBlank()) {
                sb.append("可以依据的内容：").append(flat(pending.text).strip()).append("\n");
            }
        }

        List<String> memories = new ArrayList<>();
        for (String id : progress.presentedIds(persona.id)) {
            Persona.Chapter chapter = chapterById(persona, id);
            if (chapter == null) continue;
            String memory = chapter.title == null || chapter.title.isBlank()
                    ? shortMemory(chapter.text) : chapter.title + "：" + shortMemory(chapter.text);
            if (!memory.isBlank()) memories.add(memory);
        }
        if (!memories.isEmpty()) {
            sb.append("已经谈过的往事（只作短记忆，按当前关系决定亲疏）：\n");
            for (String memory : memories) sb.append("- ").append(memory).append("\n");
        }
    }

    private static Persona.Chapter chapterById(Persona persona, String id) {
        if (id == null || persona.backstory.chapters == null) return null;
        for (Persona.Chapter chapter : persona.backstory.chapters) {
            if (chapter != null && id.equals(chapter.id)) return chapter;
        }
        return null;
    }

    private static String shortMemory(String text) {
        String value = flat(text).replace("\r", "").strip();
        if (value.length() <= 120) return value;
        return value.substring(0, 120) + "……";
    }

    /** Convenience for callers that have a journal but only want the lines. */
    public static List<String> journalLines(List<JournalEntry> entries) {
        long now = System.currentTimeMillis();
        List<String> lines = new ArrayList<>();
        if (entries == null) return lines;
        int start = Math.max(0, entries.size() - JOURNAL_LINES);
        for (int i = start; i < entries.size(); i++) lines.add(entries.get(i).describe(now));
        return lines;
    }
}
