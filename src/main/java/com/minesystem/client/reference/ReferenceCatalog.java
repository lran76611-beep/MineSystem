package com.minesystem.client.reference;

import com.minesystem.AisysMod;
import com.minesystem.chat.reference.ChatReference;
import com.minesystem.chat.reference.ChatReferences;
import com.minesystem.goals.BaseGoal;
import com.minesystem.goals.GoalProgress;
import com.minesystem.goals.GoalRegistry;
import com.minesystem.goals.GoalSet;
import com.minesystem.knowledge.CardStore;
import com.minesystem.knowledge.KnowledgeCard;
import com.minesystem.state.CompanionContext;
import com.minesystem.state.CompanionState;
import com.minesystem.tasks.Quest;
import com.minesystem.tasks.QuestStore;
import com.minesystem.tasks.Step;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Read-only search and exact re-resolution for references in the current client session. */
@OnlyIn(Dist.CLIENT)
public final class ReferenceCatalog {
    public static final int PAGE_SIZE = 12;
    private static final int MAX_PAGE_LIMIT = 100;
    private static final int MAX_QUERY_CODE_POINTS = 128;
    private static final String STALE_REFERENCE = "参考已失效或不再可用，请重新选择。";

    public record Page(List<ChatReference> items, int total, int offset, int limit,
                       String engine, String notice) {
        public Page {
            items = immutableUnique(items);
            total = Math.max(0, total);
            limit = Math.max(1, Math.min(MAX_PAGE_LIMIT, limit));
            offset = Math.max(0, Math.min(total, offset));
            engine = engine == null ? "" : engine;
            notice = notice == null ? "" : notice;
            if (items.size() > limit || (long) offset + items.size() > total) {
                throw new IllegalArgumentException("Page range is inconsistent");
            }
        }
    }

    private ReferenceCatalog() { }

    /** Searches current read-only catalogues. Ingredient kinds are owned by the JEI adapter. */
    public static Page search(ChatReference.Kind kind, String query, int offset) {
        if (kind == null) throw new IllegalArgumentException("Reference kind is required");
        if (isIngredient(kind)) return JeiReferenceSearch.search(kind, boundedQuery(query), offset, PAGE_SIZE);
        return switch (kind) {
            case CARD -> searchCards(query, offset);
            case QUEST -> searchQuests(query, offset);
            case GOAL -> searchGoals(query, offset);
            default -> throw new IllegalArgumentException("Unsupported reference kind");
        };
    }

    /** Re-resolves every selected identity against current data; labels never retarget a stale id. */
    public static List<ChatReference> resolveAll(List<ChatReference> references) {
        List<ChatReference> requested = ChatReferences.normalize(references);
        List<ChatReference> resolved = new ArrayList<>(requested.size());
        for (ChatReference reference : requested) {
            ChatReference current;
            if (isIngredient(reference.kind())) {
                current = JeiReferenceSearch.resolve(reference);
            } else {
                current = switch (reference.kind()) {
                    case CARD -> resolveCard(reference);
                    case QUEST -> resolveQuest(reference);
                    case GOAL -> resolveGoal(reference);
                    default -> null;
                };
            }
            if (current == null || !reference.identity().equals(current.identity())) {
                throw new IllegalArgumentException(STALE_REFERENCE);
            }
            resolved.add(current);
        }
        return List.copyOf(resolved);
    }

    /** Pure filter-and-page helper, deliberately independent of Minecraft/client state. */
    public static Page page(List<ChatReference> items, String query, int offset, int limit,
                             String engine, String notice) {
        String needle = normalizedQuery(query);
        List<ChatReference> unique = immutableUnique(items);
        List<ChatReference> matches = new ArrayList<>();
        for (ChatReference item : unique) {
            if (needle.isEmpty() || haystack(item).contains(needle)) matches.add(item);
        }
        int boundedLimit = Math.max(1, Math.min(MAX_PAGE_LIMIT, limit));
        int start = Math.max(0, Math.min(matches.size(), offset));
        int end = start + Math.min(boundedLimit, matches.size() - start);
        String resultNotice = notice == null || notice.isBlank()
                ? (matches.isEmpty() ? "没有匹配的参考。" : "") : notice;
        return new Page(matches.subList(start, end), matches.size(), start, boundedLimit,
                engine, resultNotice);
    }

    private static Page searchCards(String query, int offset) {
        List<ChatReference> references = new ArrayList<>();
        try {
            for (KnowledgeCard card : CardStore.referenceSnapshot()) {
                if (card == null || card.id == null || card.id.isBlank()) continue;
                references.add(cardReference(card));
            }
        } catch (RuntimeException unavailable) {
            return unavailable("cards", "知识卡目录暂不可用。", offset);
        }
        return page(references, query, offset, PAGE_SIZE, "cards", "");
    }


    private static Page searchQuests(String query, int offset) {
        List<ChatReference> references = new ArrayList<>();
        try {
            List<Quest> quests = currentQuests();
            if (quests == null) return unavailable("quests", "当前存档或槽位未绑定，任务目录暂不可用。", offset);
            for (Quest quest : quests) {
                if (quest == null || quest.id == null || quest.id.isBlank()) continue;
                references.add(questReference(quest));
            }
        } catch (RuntimeException unavailable) {
            return unavailable("quests", "当前存档的任务目录暂不可用。", offset);
        }
        return page(references, query, offset, PAGE_SIZE, "quests", "");
    }

    private static Page searchGoals(String query, int offset) {
        CurrentGoals current = currentGoals();
        if (current == null) return unavailable("goals", "当前目标线暂不可用。", offset);
        List<ChatReference> references = new ArrayList<>();
        if (current.set().nodes != null) {
            for (BaseGoal goal : current.set().nodes) {
                if (goal == null || goal.id == null || goal.id.isBlank()) continue;
                references.add(goalReference(current.set(), current.progress(), goal));
            }
        }
        String notice = references.isEmpty() ? "当前目标线没有可引用目标。" : "";
        return page(references, query, offset, PAGE_SIZE, "goals", notice);
    }

    private static ChatReference resolveCard(ChatReference reference) {
        if (!"library".equals(reference.scope())) return null;
        KnowledgeCard card = CardStore.referenceSnapshot().stream()
                .filter(c -> reference.id().equals(c.id)).findFirst().orElse(null);
        return card == null || card.id == null || !reference.id().equals(card.id)
                ? null : cardReference(card);
    }

    private static ChatReference resolveQuest(ChatReference reference) {
        List<Quest> quests = currentQuests();
        if (quests == null) return null;
        Quest quest = quests.stream().filter(q -> reference.id().equals(q.id)).findFirst().orElse(null);
        if (quest == null || !questScope(quest).equals(reference.scope())) return null;
        return questReference(quest);
    }

    private static ChatReference resolveGoal(ChatReference reference) {
        CurrentGoals current = currentGoals();
        if (current == null || !reference.scope().equals(current.progress().goalSetId)) return null;
        GoalSet exact = GoalRegistry.find(reference.scope());
        BaseGoal goal = exact == null ? null : exact.node(reference.id());
        if (goal == null) return null;
        return goalReference(exact, current.progress(), goal);
    }

    private static ChatReference cardReference(KnowledgeCard card) {
        StringBuilder detail = new StringBuilder();
        appendLine(detail, card.summary);
        if (card.sections != null) {
            for (KnowledgeCard.Section section : card.sections) {
                if (section == null) continue;
                appendLine(detail, section.heading);
                appendLine(detail, section.text);
                if (section.items != null) for (String item : section.items) appendLine(detail, item);
            }
        }
        return ChatReference.of(ChatReference.Kind.CARD, card.id, "library",
                text(card.title, card.id), detail.toString(), ChatReference.safeIconId(card.icon));
    }

    private static ChatReference questReference(Quest quest) {
        StringBuilder detail = new StringBuilder();
        appendLine(detail, quest.desc);
        appendLine(detail, "状态：" + safeStatus(quest));
        if (quest.steps != null) {
            for (Step step : quest.steps) {
                if (step == null) continue;
                String description = step.label();
                appendLine(detail, "- [" + text(step.status, "未知") + "] " + description);
            }
        }
        return ChatReference.of(ChatReference.Kind.QUEST, quest.id, questScope(quest),
                text(quest.title, quest.id), detail.toString());
    }

    private static ChatReference goalReference(GoalSet set, GoalProgress progress, BaseGoal goal) {
        StringBuilder detail = new StringBuilder();
        appendLine(detail, goal.desc);
        appendLine(detail, "状态：" + (progress.isCompleted(goal.id) ? "已完成" : "未完成"));
        if (goal.requires != null && !goal.requires.isEmpty()) {
            appendLine(detail, "前置目标：" + String.join("、", goal.requires));
        }
        List<BaseGoal.Completion> conditions = goal.completions;
        if (conditions != null && !conditions.isEmpty()) {
            for (BaseGoal.Completion condition : conditions) {
                if (condition != null) appendLine(detail, "要求：" + condition.describe());
            }
        } else if (goal.completion != null) {
            appendLine(detail, "要求：" + goal.completion.describe());
        }
        return ChatReference.of(ChatReference.Kind.GOAL, goal.id, set.id,
                text(goal.title, goal.id), detail.toString());
    }

    private static List<Quest> currentQuests() {
        CompanionContext context = AisysMod.companion();
        if (context == null || context.slotDir() == null) return null;
        return QuestStore.referenceSnapshot(context.slotDir());
    }

    private static CurrentGoals currentGoals() {
        CompanionContext context = AisysMod.companion();
        if (context == null || context.slotDir() == null) return null;
        CompanionState state = context.state();
        GoalProgress progress = state == null ? null : state.goals();
        if (progress == null || progress.goalSetId == null || progress.goalSetId.isBlank()
                || isAbsolutePath(progress.goalSetId)) return null;
        GoalSet set = GoalRegistry.find(progress.goalSetId);
        return set == null ? null : new CurrentGoals(set, progress);
    }

    private static String questScope(Quest quest) {
        String goalSetId = quest.goalSetId;
        return goalSetId == null || goalSetId.isBlank() || isAbsolutePath(goalSetId) ? "current" : goalSetId;
    }

    private static boolean isAbsolutePath(String value) {
        return value.startsWith("/") || value.startsWith("\\")
                || value.matches("^[A-Za-z]:[\\\\/].*");
    }

    private static String safeStatus(Quest quest) {
        try { return text(quest.status(), "未知"); }
        catch (RuntimeException malformed) { return "未知"; }
    }

    private static String text(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value;
    }

    private static void appendLine(StringBuilder builder, String line) {
        if (line == null || line.isBlank()) return;
        if (!builder.isEmpty()) builder.append('\n');
        builder.append(line);
    }

    private static boolean isIngredient(ChatReference.Kind kind) {
        return kind == ChatReference.Kind.ITEM || kind == ChatReference.Kind.BLOCK
                || kind == ChatReference.Kind.FLUID;
    }

    private static Page unavailable(String engine, String notice, int requestedOffset) {
        return new Page(List.of(), 0, 0, PAGE_SIZE, engine, notice);
    }

    private static List<ChatReference> immutableUnique(List<ChatReference> items) {
        if (items == null || items.isEmpty()) return List.of();
        List<ChatReference> result = new ArrayList<>();
        Set<String> identities = new HashSet<>();
        for (ChatReference item : items) {
            if (item == null) continue;
            if (identities.add(item.identity())) result.add(item);
        }
        return List.copyOf(result);
    }

    private static String haystack(ChatReference reference) {
        return (reference.id() + "\n" + reference.scope() + "\n" + reference.label() + "\n" + reference.detail())
                .toLowerCase(Locale.ROOT);
    }

    private static String normalizedQuery(String query) {
        String value = boundedQuery(query).strip();
        return value.toLowerCase(Locale.ROOT);
    }

    private static String boundedQuery(String query) {
        if (query == null || query.isEmpty()) return "";
        int count = query.codePointCount(0, query.length());
        return count <= MAX_QUERY_CODE_POINTS ? query : query.substring(0,
                query.offsetByCodePoints(0, MAX_QUERY_CODE_POINTS));
    }

    private record CurrentGoals(GoalSet set, GoalProgress progress) { }
}
