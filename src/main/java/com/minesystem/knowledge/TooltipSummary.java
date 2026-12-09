package com.minesystem.knowledge;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Bounded tool-response presentation for one selected tooltip snapshot. */
final class TooltipSummary {
    static final int MAX_LINES = 12;
    static final int MAX_CODE_POINTS_PER_LINE = 240;
    private static final int MAX_CONTENT_LINES = 8;

    private TooltipSummary() { }

    static String render(ItemTooltipSupport.Snapshot snapshot, TooltipKeys.Selection keys, boolean fullDetail) {
        return fullDetail ? full(snapshot, keys) : summary(snapshot, keys);
    }

    /**
     * The tooltip lines as they read, at most {@link #MAX_CONTENT_LINES}, under one "Tooltip:" line.
     * A complete capture says nothing about its status; an incomplete one is a single note.
     */
    private static String summary(ItemTooltipSupport.Snapshot snapshot, TooltipKeys.Selection keys) {
        List<String> outputLines = new ArrayList<>();
        if (snapshot.status() != ItemTooltipSupport.Status.COMPLETE) {
            outputLines.add(incomplete(snapshot, snapshot.detail()));
            return join(outputLines);
        }
        outputLines.add(header(keys));

        List<String> content = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (int i = 0; i < snapshot.lines().size(); i++) {
            String line = snapshot.lines().get(i);
            if (line == null || line.isBlank()) continue;
            String rendered = ItemTooltipSupport.styledLine(snapshot, i);
            if (seen.add(key(line))) content.add("- " + rendered);
        }
        if (content.isEmpty()) {
            outputLines.add(ReceiptText.t("minesystem.receipt.item.tips.empty"));
            return join(outputLines);
        }
        int emitted = 0;
        int clipped = 0;
        for (String line : content) {
            if (emitted >= MAX_CONTENT_LINES) break;
            String bounded = bound(line);
            if (!bounded.equals(line)) clipped++;
            outputLines.add(bounded);
            emitted++;
        }
        int omitted = Math.max(0, content.size() - emitted);
        if (omitted > 0) outputLines.add(ReceiptText.t("minesystem.receipt.item.tips.more", omitted));
        else if (clipped > 0) outputLines.add(ReceiptText.t("minesystem.receipt.item.tips.clipped", clipped));
        return join(outputLines);
    }

    private static String header(TooltipKeys.Selection keys) {
        return "none".equals(keys.displayNames()) ? ReceiptText.t("minesystem.receipt.item.tips")
                : ReceiptText.t("minesystem.receipt.item.tips.keys", keys.displayNames());
    }

    /** One note line for a capture that did not complete: its status and, bounded, why. */
    private static String incomplete(ItemTooltipSupport.Snapshot snapshot, String detail) {
        String why = detail == null ? "" : detail.trim();
        return ReceiptText.t("minesystem.receipt.item.tips.incomplete", snapshot.status(), why).trim();
    }

    private static String join(List<String> lines) {
        StringBuilder out = new StringBuilder();
        for (String line : lines) out.append(bound(line)).append('\n');
        return out.toString().trim();
    }

    private static String key(String line) {
        return line.trim().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
    }

    private static String bound(String text) {
        String singleLine = text.replace('\r', ' ').replace('\n', ' ');
        int points = singleLine.codePointCount(0, singleLine.length());
        if (points <= MAX_CODE_POINTS_PER_LINE) return singleLine;
        return singleLine.substring(0, singleLine.offsetByCodePoints(0, MAX_CODE_POINTS_PER_LINE - 1)) + "…";
    }

    private static String full(ItemTooltipSupport.Snapshot snapshot, TooltipKeys.Selection keys) {
        StringBuilder out = new StringBuilder();
        out.append(ReceiptText.t("minesystem.receipt.item.full", keys.displayNames())).append('\n');
        if (snapshot.status() == ItemTooltipSupport.Status.COMPLETE) {
            for (int i = 0; i < snapshot.lines().size(); i++) {
                out.append("  [").append(i + 1).append("] ")
                        .append(ItemTooltipSupport.styledLine(snapshot, i)).append('\n');
            }
            if (snapshot.lines().isEmpty()) out.append(ReceiptText.t("minesystem.receipt.item.tips.empty")).append('\n');
            if (!snapshot.visualTypes().isEmpty()) {
                out.append(ReceiptText.t("minesystem.receipt.item.full.visual", snapshot.visualTypes().size())).append('\n');
            }
        } else {
            String detail = singleLine(snapshot.detail());
            if (detail.codePointCount(0, detail.length()) > 512) {
                detail = detail.substring(0, detail.offsetByCodePoints(0, 511)) + "…";
            }
            out.append(incomplete(snapshot, detail)).append('\n');
        }
        return out.toString();
    }

    private static String singleLine(String text) {
        return text.replace('\r', ' ').replace('\n', ' ');
    }
}
