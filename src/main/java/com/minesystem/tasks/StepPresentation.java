package com.minesystem.tasks;

import java.util.Locale;

/** Common-safe, bounded wording for a quest step's concrete action and target. */
public final class StepPresentation {
    public static final int TASK_LABEL_CODE_POINT_LIMIT = 160;

    private static final String MISSING_TARGET = "（目标缺失）";

    private StepPresentation() {
    }

    public static String label(Step step, int limit) {
        if (step == null) return label(Step.CUSTOM, "", 1, "", limit);
        return label(step.type, step.target, step.amount, step.desc, limit);
    }

    public static String label(String rawType, String rawTarget, int amount,
                               String rawDescription, int requestedLimit) {
        int limit = Math.max(1, requestedLimit);
        String type = clean(rawType).toLowerCase(Locale.ROOT);
        if (type.isEmpty()) type = Step.CUSTOM;
        String target = clean(rawTarget);
        String description = clean(rawDescription);
        String typeTag = "[" + bounded(type, 16) + "]";
        int prefixLength = codePoints(typeTag) + 1;
        int detailLimit = Math.max(1, limit - prefixLength);
        String action = action(type);
        boolean countable = Step.COLLECT.equals(type) || Step.CRAFT.equals(type)
                || Step.SMELT.equals(type) || Step.KILL.equals(type) || Step.PLACE.equals(type)
                || Step.XP.equals(type);
        String count = countable ? " ×" + Math.max(1, amount) : "";
        String shownTarget = target.isEmpty()
                ? (Step.XP.equals(type) ? "" : MISSING_TARGET)
                : target;
        int targetBudget = detailLimit - codePoints(action) - codePoints(count)
                - (shownTarget.isEmpty() ? 0 : 1);
        if (!shownTarget.isEmpty()) shownTarget = identifier(shownTarget, Math.max(1, targetBudget));
        String detail = action + (shownTarget.isEmpty() ? "" : " " + shownTarget) + count;
        detail = fitDetail(detail, action, count, detailLimit);

        String base = typeTag + " " + detail;
        if (description.isEmpty() || description.equals(target) || description.equals(detail)
                || description.equals(base)) return base;

        String separator = " — ";
        int descriptionBudget = limit - codePoints(typeTag) - 1 - codePoints(separator) - codePoints(detail);
        if (descriptionBudget <= 0) return base;
        String shownDescription = description;
        if (codePoints(shownDescription) > descriptionBudget) {
            if (descriptionBudget == 1) return base;
            shownDescription = prefix(shownDescription, descriptionBudget - 1) + "…";
        }
        return typeTag + " " + shownDescription + separator + detail;
    }

    private static String action(String type) {
        return switch (type) {
            case Step.COLLECT -> "收集";
            case Step.CRAFT -> "合成";
            case Step.SMELT -> "冶炼";
            case Step.VISIT -> "到达";
            case Step.KILL -> "击杀";
            case Step.PLACE -> "放置";
            case Step.ADVANCEMENT -> "完成进度";
            case Step.XP -> "获得经验";
            case Step.CUSTOM, Step.CHAT -> "手动";
            default -> {
                String shownType = bounded(type, 14);
                yield shownType.isEmpty() ? "手动" : "手动（" + shownType + "）";
            }
        };
    }

    private static String fitDetail(String detail, String action, String count, int limit) {
        if (codePoints(detail) <= limit) return detail;
        String minimum = action + count;
        if (codePoints(minimum) >= limit) return prefix(minimum, limit);
        return prefix(detail, limit - 1) + "…";
    }

    /** Keeps a qualified namespace and the target's distinguishing suffix when shortening ids. */
    private static String identifier(String value, int limit) {
        if (codePoints(value) <= limit) return value;
        if (limit <= 1) return "…";
        int colon = value.indexOf(':');
        if (colon > 0) {
            String namespace = value.substring(0, colon + 1);
            int namespacePoints = codePoints(namespace);
            if (namespacePoints + 2 < limit) {
                int suffixPoints = limit - namespacePoints - 1;
                return namespace + "…" + suffix(value.substring(colon + 1), suffixPoints);
            }
        }
        int headPoints = Math.max(1, (limit - 1) / 2);
        return prefix(value, headPoints) + "…" + suffix(value, limit - headPoints - 1);
    }

    private static String clean(String value) {
        if (value == null || value.isBlank()) return "";
        StringBuilder result = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++) {
            char current = value.charAt(i);
            if (Character.isHighSurrogate(current)) {
                if (i + 1 < value.length() && Character.isLowSurrogate(value.charAt(i + 1))) {
                    result.append(current).append(value.charAt(++i));
                } else {
                    result.append('\uFFFD');
                }
            } else if (Character.isLowSurrogate(current)) {
                result.append('\uFFFD');
            } else {
                result.append(current);
            }
        }
        return result.toString().trim();
    }

    private static String bounded(String value, int limit) {
        return codePoints(value) <= limit ? value : prefix(value, limit - 1) + "…";
    }

    private static String prefix(String value, int limit) {
        if (limit <= 0) return "";
        int points = codePoints(value);
        return points <= limit ? value : value.substring(0, value.offsetByCodePoints(0, limit));
    }

    private static String suffix(String value, int limit) {
        if (limit <= 0) return "";
        int points = codePoints(value);
        return points <= limit ? value : value.substring(value.offsetByCodePoints(0, points - limit));
    }

    private static int codePoints(String value) {
        return value.codePointCount(0, value.length());
    }
}
