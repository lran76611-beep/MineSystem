package com.minesystem.knowledge;

import com.mojang.datafixers.util.Either;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.FormattedText;
import net.minecraft.network.chat.Style;
import net.minecraft.util.StringDecomposer;
import net.minecraft.world.inventory.tooltip.TooltipComponent;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Shared, current-stack pipeline for text already produced by Minecraft and Forge. */
final class ItemTooltipSupport {
    private ItemTooltipSupport() { }

    enum Status { COMPLETE, CANCELLED, ERROR, UNAVAILABLE }
    enum SlotKind { MAIN_HAND, OFF_HAND, MAIN, ARMOR }
    record Slot(SlotKind kind, int index, String selector) { }

    record Snapshot(Status status, List<String> lines, List<String> visualTypes, String detail,
                    List<String> formatting) {
        Snapshot {
            lines = List.copyOf(lines);
            visualTypes = List.copyOf(visualTypes);
            detail = detail == null ? "" : detail;
            formatting = List.copyOf(formatting);
        }
        Snapshot(Status status, List<String> lines, List<String> visualTypes, String detail) {
            this(status, lines, visualTypes, detail, List.of());
        }
    }

    @FunctionalInterface
    interface TooltipLines { List<Component> get(TooltipFlag flag); }

    @FunctionalInterface
    interface GatherDispatcher {
        /** @return true when the Forge gather event was canceled. */
        boolean dispatch(ItemStack stack, List<Either<FormattedText, TooltipComponent>> elements) throws Exception;
    }

    /** Parses only canonical selectors, rejecting out-of-range digits before integer accumulation. */
    static Slot parseSlot(String selector) {
        if (selector == null) return null;
        if (selector.equals("mainhand")) return new Slot(SlotKind.MAIN_HAND, -1, selector);
        if (selector.equals("offhand")) return new Slot(SlotKind.OFF_HAND, 0, selector);
        if (selector.startsWith("main:")) return indexed(selector, "main:", 35, SlotKind.MAIN);
        if (selector.startsWith("armor:")) return indexed(selector, "armor:", 3, SlotKind.ARMOR);
        return null;
    }

    private static Slot indexed(String selector, String prefix, int max, SlotKind kind) {
        String digits = selector.substring(prefix.length());
        if (digits.isEmpty() || (digits.length() > 1 && digits.charAt(0) == '0')) return null;
        int value = 0;
        for (int i = 0; i < digits.length(); i++) {
            char digit = digits.charAt(i);
            if (digit < '0' || digit > '9') return null;
            int next = digit - '0';
            if (next > max || value > (max - next) / 10) return null;
            value = value * 10 + next;
        }
        return new Slot(kind, value, selector);
    }

    /** Final gathered text is authoritative; do not append the pre-event lines a second time. */
    static Snapshot collectAdvanced(ItemStack stack, TooltipLines source, Supplier<TooltipComponent> imageSource,
                                    GatherDispatcher dispatcher) {
        if (source == null || dispatcher == null) return unavailable("Tooltip source is unavailable.");
        List<String> initialVisuals = List.of();
        try {
            List<Component> base = source.get(TooltipFlag.ADVANCED);
            if (base == null) return error("Advanced tooltip source returned no lines.");
            TooltipComponent image = imageSource == null ? null : imageSource.get();
            List<Either<FormattedText, TooltipComponent>> gathered = new ArrayList<>();
            for (Component line : base) {
                if (line == null) return error("Advanced tooltip source returned an invalid null line.");
                gathered.add(Either.left(line));
            }
            if (image != null) gathered.add(Math.min(1, gathered.size()), Either.right(image));
            initialVisuals = visualTypes(gathered);
            if (dispatcher.dispatch(stack, gathered)) {
                return new Snapshot(Status.CANCELLED, List.of(), initialVisuals,
                        "Forge canceled gathered tooltip content.");
            }
            List<String> lines = new ArrayList<>();
            List<String> formatting = new ArrayList<>();
            for (Either<FormattedText, TooltipComponent> element : gathered) {
                if (element == null) return error("Forge gather event returned an invalid null element.");
                element.ifLeft(text -> {
                    VisibleLine visible = renderVisible(text, lines.size() + 1);
                    lines.add(visible.text());
                    formatting.addAll(visible.formatting());
                });
            }
            return new Snapshot(Status.COMPLETE, lines, visualTypes(gathered), "", formatting);
        } catch (Throwable error) {
            String message = error.getMessage();
            return new Snapshot(Status.ERROR, List.of(), initialVisuals,
                    "Tooltip collection hook failed" + (message == null || message.isBlank()
                            ? "." : ": " + message));
        }
    }

    /** One selected key-state scope encloses source lines, image capture, and the mutable Forge gather event. */
    static Snapshot collectSnapshot(long window, TooltipKeys.Selection keys, Supplier<Snapshot> collector) {
        Supplier<Snapshot> pass = collector == null
                ? () -> unavailable("Tooltip source is unavailable.") : collector;
        try {
            Snapshot snapshot = TooltipQueryContext.withKeys(window, keys, pass);
            return snapshot == null ? error("Tooltip collector returned no snapshot.") : snapshot;
        } catch (Throwable failure) {
            String message = failure.getMessage();
            return error("Tooltip collection hook failed" + (message == null || message.isBlank()
                    ? "." : ": " + message));
        }
    }

    private record VisibleLine(String text, List<String> formatting) { }

    /** Never serialize component JSON: hover/click payloads are not inventory tooltip text. */
    static String visibleText(FormattedText text) {
        return renderVisible(text, 1).text();
    }

    private static VisibleLine renderVisible(FormattedText text, int line) {
        class Runs {
            final StringBuilder output = new StringBuilder();
            final List<String> notes = new ArrayList<>();
            String attributes;
            int start;
            void flush() {
                if (attributes != null && !attributes.isEmpty() && output.length() > start) {
                    notes.add("line " + line + " UTF-16[" + start + "," + output.length() + "): " + attributes);
                }
            }
            boolean accept(int index, Style style, int point) {
                String next = visibleAttributes(style);
                if (!next.equals(attributes)) {
                    flush();
                    attributes = next;
                    start = output.length();
                }
                // The source characters of an obfuscated run are not legible to the player.
                if (style.isObfuscated()) {
                    if (output.length() == start) output.append("[混淆文字]");
                } else output.appendCodePoint(point);
                return true;
            }
        }
        Runs runs = new Runs();
        text.visit((style, fragment) -> {
            // Use the same legacy-format decoder so literal section-sign codes cannot bypass masking.
            StringDecomposer.iterateFormatted(fragment, style, runs::accept);
            return Optional.empty();
        }, Style.EMPTY);
        runs.flush();
        return new VisibleLine(runs.output.toString(), List.copyOf(runs.notes));
    }

    private static String visibleAttributes(Style style) {
        List<String> values = new ArrayList<>();
        if (style.getColor() != null) values.add("color=" + style.getColor().serialize());
        if (style.isBold()) values.add("bold");
        if (style.isItalic()) values.add("italic");
        if (style.isUnderlined()) values.add("underlined");
        if (style.isStrikethrough()) values.add("strikethrough");
        if (style.isObfuscated()) values.add("obfuscated (source masked)");
        if (!style.getFont().toString().equals("minecraft:default")) values.add("font=" + style.getFont());
        return String.join(", ", values);
    }

    static Snapshot unavailable(String reason) {
        return new Snapshot(Status.UNAVAILABLE, List.of(), List.of(), reason);
    }
    static Snapshot error(String reason) {
        return new Snapshot(Status.ERROR, List.of(), List.of(), reason);
    }
    private static List<String> visualTypes(List<Either<FormattedText, TooltipComponent>> elements) {
        List<String> types = new ArrayList<>();
        for (Either<FormattedText, TooltipComponent> element : elements) {
            if (element != null) element.ifRight(visual -> types.add(visual.getClass().getName()));
        }
        return types;
    }

    /** Only persisted card excerpts are bounded; the collected tooltip remains untouched. */
    static String cardExcerptLine(String line) {
        int points = line.codePointCount(0, line.length());
        return points <= 400 ? line : line.substring(0, line.offsetByCodePoints(0, 400)) + "…";
    }

    /** A card-only summary of the selected snapshot: up to three lines, each capped at 400 code points. */
    static List<String> cardSummary(Snapshot snapshot) {
        List<String> summary = new ArrayList<>();
        if (snapshot.status() != Status.COMPLETE) {
            summary.add("状态：" + snapshot.status() + "；结果不完整。");
            if (!snapshot.detail().isBlank()) {
                String detail = boundedCardLine(snapshot.detail());
                summary.add(detail);
                if (!detail.equals(snapshot.detail())) summary.add("错误详情已截短。");
            }
            return List.copyOf(summary);
        }
        int total = snapshot.lines().size();
        int count = Math.min(3, total);
        summary.add("采集完成；共" + total + "行。");
        boolean clipped = false;
        for (int i = 0; i < count; i++) {
            String line = styledLine(snapshot, i);
            String excerpt = boundedCardLine(line);
            clipped |= !line.equals(excerpt);
            summary.add(excerpt);
        }
        if (total > count) summary.add("另有" + (total - count) + "行未列入卡片。");
        if (clipped) summary.add("卡片中的长行已截短。");
        if (!snapshot.visualTypes().isEmpty()) summary.add("另有" + snapshot.visualTypes().size() + "个纯视觉提示组件未表示。");
        return List.copyOf(summary);
    }

    private static String boundedCardLine(String line) {
        int points = line.codePointCount(0, line.length());
        return points <= 400 ? line : line.substring(0, line.offsetByCodePoints(0, 399)) + "…";
    }

    /** Adds only safe, inline style data for the corresponding visible text line. */
    static String styledLine(Snapshot snapshot, int lineIndex) {
        String text = snapshot.lines().get(lineIndex);
        int lineNumber = lineIndex + 1;
        Pattern pattern = Pattern.compile("^line " + lineNumber + " UTF-16\\[(\\d+),(\\d+)\\): (.+)$");
        List<String> ranges = new ArrayList<>();
        List<String> singleStyles = new ArrayList<>();
        int totalRuns = 0;
        for (String annotation : snapshot.formatting()) {
            Matcher match = pattern.matcher(annotation);
            if (!match.matches()) continue;
            totalRuns++;
            int start = Integer.parseInt(match.group(1));
            int end = Integer.parseInt(match.group(2));
            String attributes = match.group(3);
            singleStyles.add(attributes);
            ranges.add(start + ".." + end + ": " + attributes);
        }
        if (totalRuns == 0) return text;
        if (totalRuns == 1 && ranges.get(0).startsWith("0.." + text.length() + ": ")) {
            return text + " [" + singleStyles.get(0) + "]";
        }
        return text + " [UTF-16 " + String.join("; ", ranges) + "]";
    }

    /** Retained as a compatibility helper for existing callers; tool output uses inline annotation instead. */
    static void appendNumberedLines(StringBuilder target, List<String> lines) {
        for (int i = 0; i < lines.size(); i++) {
            target.append("  [").append(i + 1).append("] ").append(lines.get(i)).append('\n');
        }
    }
}
