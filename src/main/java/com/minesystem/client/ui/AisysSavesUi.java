package com.minesystem.client.ui;

import com.minesystem.affinity.Affinity;
import com.minesystem.affinity.AffinityLog;
import com.minesystem.avatar.AisysPortrait;
import com.minesystem.persona.Persona;
import com.minesystem.state.CompanionSlot;
import com.minesystem.state.CompanionState;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import net.minecraft.network.chat.Component;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;

import java.io.File;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.FormatStyle;
import java.util.List;
import java.util.Locale;

/** Read-only DOM projection for persona-owned slots; all state changes stay in the screen. */
@OnlyIn(Dist.CLIENT)
public final class AisysSavesUi {
    public static final String SLOTS_ID = "slots";
    public static final String NAME_ID = "slotName";
    public static final String PERSONA_NOTE_ID = "personaNote";
    public static final String NEW_NAME_ID = "newSlotName";
    public static final String ERROR_ID = "error";
    public static final String STATUS_ID = "status";
    public static final String COUNT_ID = "slotCount";
    public static final String PATH_ID = "dataPath";
    public static final String MINI_FIVE_ID = "miniFive";
    public static final String SUMMARY_ID = "impressionSummary";

    private AisysSavesUi() { }

    public static Element byId(Document document, String id) {
        if (document == null || document.isDisposed()) return null;
        return document.getElementById(id);
    }

    public static void localize(Document document) {
        AisysPersonaUi.installKeyboardNavigation(document);
        ariaTranslated(document, "close", "minesystem.saves.close");
        ariaTranslated(document, "stepper", "minesystem.personas.stepper.label");
        translated(document, "pageTitle", "minesystem.saves.title");
        translated(document, "stepOneText", "minesystem.personas.step.choose");
        translated(document, "stepTwoText", "minesystem.personas.step.slots");
        translated(document, "listHead", "minesystem.saves.list");
        translated(document, "changePersona", "minesystem.saves.changePersona");
        translated(document, "create", "minesystem.saves.create");
        translated(document, "labelImpression", "minesystem.saves.stat.impression");
        // The compact impression card is itself the action target. Keep its
        // children (canvas plus highest-dimension copy) intact and expose the
        // action through the button's accessible name instead of replacing its DOM.
        ariaTranslated(document, "impressionMini", "minesystem.saves.impression");
        translated(document, "labelOngoing", "minesystem.saves.stat.ongoing");
        translated(document, "labelGoals", "minesystem.saves.stat.goals");
        translated(document, "labelMessages", "minesystem.saves.stat.messages");
        translated(document, "summaryTitle", "minesystem.saves.summary.title.default");
        translated(document, "impression", "minesystem.saves.summary.viewAll");
        translated(document, "dataTitle", "minesystem.saves.data.title");
        translated(document, "deleteTitle", "minesystem.saves.delete.title");
        translated(document, "deleteHelp", "minesystem.saves.delete.help");
        translated(document, "remove", "minesystem.saves.remove");
        translated(document, "activate", "minesystem.saves.activate");
        Element input = byId(document, NEW_NAME_ID);
        if (input != null) input.setPlaceholder(Component.translatable("minesystem.saves.newNamePlaceholder").getString());
        Element slotName = byId(document, NAME_ID);
        if (slotName != null) slotName.setAttribute("aria-label",
                Component.translatable("minesystem.saves.field.name").getString());
    }

    /**
     * Fills a "current" badge as the reference draws it: a small amber four-point mark, then the word. The
     * mark is a rotated square, which this engine draws crisply (the reference's clip-path star is not
     * supported, and a glyph would fall back to the coarse bitmap face).
     */
    public static void currentBadge(Document document, Element badge, String text) {
        if (document == null || badge == null) return;
        badge.setTextContent("");
        Element mark = AuiDom.create(document, "span", "badge-mark");
        Element label = AuiDom.create(document, "span", "badge-text");
        label.setTextContent(text == null ? "" : text);
        badge.appendChild(mark);
        badge.appendChild(label);
        AuiDom.touch(badge);
    }

    private static void translated(Document document, String id, String key, Object... args) {
        Element element = byId(document, id);
        if (element != null) AuiDom.setText(element, Component.translatable(key, args).getString());
    }
    private static void ariaTranslated(Document document, String id, String key) {
        Element element = byId(document, id);
        if (element != null) element.setAttribute("aria-label", Component.translatable(key).getString());
    }

    private static void literal(Document document, String id, String value) {
        Element element = byId(document, id);
        if (element != null) AuiDom.setText(element, value);
    }

    public static void setPersona(Document document, Persona persona) {
        if (persona == null) return;
        literal(document, "personaName", PublicPersonaText.name(persona));
        translated(document, "personaRole", AisysPersonaUi.personaKey(persona, "role",
                "minesystem.personas.role.unavailable"));
        // The identity well shows the persona's chibi avatar, not a crop of the full-height still.
        String source = AisysPortrait.avatarSrcFor(persona);
        setPersonaAvatar(document, source, source == null ? 0 : AisysPortrait.avatarAspect(persona));
    }

    static void setPersonaAvatar(Document document, String source, double aspect) {
        Element avatar = byId(document, "personaAvatar");
        if (avatar != null) {
            Document.runWithContext(document, () -> {
                avatar.setTextContent("");
                if (source != null && Double.isFinite(aspect) && aspect > 0) {
                    Element texture = AuiDom.create(document, "texture", null);
                    texture.setAttribute("src", source);
                    // Reuse the persona portrait and crop it into the small
                    // circular identity well. A slight upward bias keeps a
                    // face near the center when the source is a full-height
                    // portrait; the source ratio itself remains untouched.
                    double imageWidth = 36 * Math.max(1, aspect);
                    double imageHeight = 36 * Math.max(1, 1 / aspect);
                    texture.setInlineStyleProperty("width", imageWidth + "px");
                    texture.setInlineStyleProperty("height", imageHeight + "px");
                    texture.setInlineStyleProperty("margin-left", ((36 - imageWidth) / 2) + "px");
                    texture.setInlineStyleProperty("margin-top", ((36 - imageHeight) * .35) + "px");
                    avatar.appendChild(texture);
                }
                AuiDom.childrenChanged(avatar);
            });
        }
    }

    public static void setPersonaNote(Document document, String publicName) {
        translated(document, PERSONA_NOTE_ID, "minesystem.saves.personaNote", publicName);
    }

    public static void renderList(Document document, List<CompanionSlot> slots,
                                  String selectedId, String activeId) {
        Element list = byId(document, SLOTS_ID);
        if (list == null) return;
        List<CompanionSlot> safe = slots == null ? List.of() : slots;
        translated(document, COUNT_ID, "minesystem.saves.slotCount", safe.size());
        Document.runWithContext(document, () -> {
            if (!safe.isEmpty() && sameSlotRows(list, safe, activeId)) {
                for (int i = 0; i < safe.size(); i++) {
                    CompanionSlot slot = safe.get(i);
                    Element row = list.getChildren().get(i);
                    boolean selected = slot.id().equals(selectedId);
                    String baseClass = row.getAttribute("class") != null && row.getAttribute("class").contains("aisys-row-in")
                            ? "slot-row aisys-row-in" : "slot-row";
                    row.setAttribute("class", baseClass + (selected ? " selected" : ""));
                    row.setAttribute("aria-pressed", Boolean.toString(selected));
                    paintSlotSelection(row, selected);
                    AuiDom.touch(row);
                }
                return;
            }
            list.setTextContent("");
            for (int i = 0; i < safe.size(); i++) {
                CompanionSlot slot = safe.get(i);
                boolean current = slot.id().equals(activeId);
                boolean selected = slot.id().equals(selectedId);
                Element row = AuiDom.create(document, "button", "slot-row aisys-row-in" + (selected ? " selected" : ""));
                row.setAttribute("type", "button");
                row.setAttribute("tabindex", "0");
                row.setAttribute("data-id", slot.id());
                row.setAttribute("data-row-sig", slotRowSig(slot, current));
                row.setAttribute("role", "button");
                row.setAttribute("aria-pressed", Boolean.toString(selected));
                row.setInlineStyleProperty("animation-delay", (40 + 30 * Math.min(i, 8)) + "ms");
                paintSlotSelection(row, selected);
                Element head = AuiDom.create(document, "div", "slot-row-head");
                Element name = AuiDom.create(document, "span", "slot-row-name");
                name.setTextContent(slot.name());
                head.appendChild(name);
                if (current) {
                    Element badge = AuiDom.create(document, "span", "badge current");
                    currentBadge(document, badge, Component.translatable("minesystem.saves.current").getString());
                    head.appendChild(badge);
                }
                Element last = AuiDom.create(document, "span", "slot-date");
                String date = slot.lastPlayedAt() <= 0 ? Component.translatable("minesystem.saves.neverEntered").getString()
                        : formatDate(slot.lastPlayedAt());
                last.setTextContent(Component.translatable("minesystem.saves.lastEntered", date).getString());
                row.appendChild(head);
                row.appendChild(last);
                list.appendChild(row);
            }
            if (safe.isEmpty()) {
                Element empty = AuiDom.create(document, "div", "empty-slots");
                empty.setTextContent(Component.translatable("minesystem.saves.status.noSlots").getString());
                list.appendChild(empty);
            }
            AuiDom.childrenChanged(list);
        });
    }

    private static boolean sameSlotRows(Element list, List<CompanionSlot> slots, String activeId) {
        List<Element> children = list.getChildren();
        if (children.size() != slots.size()) return false;
        for (int i = 0; i < slots.size(); i++) {
            CompanionSlot slot = slots.get(i);
            Element row = children.get(i);
            String sig = slotRowSig(slot, slot.id().equals(activeId));
            if (!sig.equals(row.getAttribute("data-row-sig"))) return false;
        }
        return true;
    }

    private static String slotRowSig(CompanionSlot slot, boolean current) {
        return slot.id() + "|" + current + "|" + slot.name() + "|" + slot.lastPlayedAt();
    }

    private static void paintSlotSelection(Element row, boolean selected) {
        if (selected) {
            row.setInlineStyleProperty("border-width", "1px");
            row.setInlineStyleProperty("border-color", "var(--aisys-edge)");
            row.setInlineStyleProperty("border-left-width", "2px");
            row.setInlineStyleProperty("border-left-color", "var(--amber)");
            row.setInlineStyleProperty("background", "var(--aisys-panel)");
        } else {
            row.removeInlineStyleProperty("border-width");
            row.removeInlineStyleProperty("border-color");
            row.removeInlineStyleProperty("border-left-width");
            row.removeInlineStyleProperty("border-left-color");
            row.removeInlineStyleProperty("background");
        }
    }

    public static void showEmpty(Document document, boolean empty, String message) {
        Element blank = byId(document, "emptyDetail");
        Element content = byId(document, "detailContent");
        if (blank == null || content == null) return;
        blank.setTextContent(empty ? message : "");
        blank.setInlineStyleProperty("display", empty ? "flex" : "none");
        content.setInlineStyleProperty("display", empty ? "none" : "flex");
        AuiDom.touch(blank);
        AuiDom.touch(content);
    }

    public static void showSlot(Document document, CompanionSlot slot, Persona persona,
                                CompanionState state, CompanionState.InspectionStats stats,
                                Integer ongoingTasks, boolean current, boolean protectedSlot) {
        if (slot == null) {
            showEmpty(document, true, Component.translatable("minesystem.saves.status.noSlots").getString());
            setDeleteEnabled(document, false);
            setEnterEnabled(document, false);
            return;
        }
        showEmpty(document, false, "");
        setValue(document, NAME_ID, slot.name());
        literal(document, "slotId", slot.id());
        Element badge = byId(document, "currentBadge");
        if (badge != null) Document.runWithContext(document, () ->
                currentBadge(document, badge, Component.translatable("minesystem.saves.current").getString()));
        if (badge != null) badge.setInlineStyleProperty("display", current ? "inline-flex" : "none");
        literal(document, "ongoingTasks", unknownOr(ongoingTasks));
        literal(document, "completedGoals", unknownOr(stats == null ? null : stats.completedGoals()));
        literal(document, "messages", unknownOr(stats == null ? null : stats.messageCount()));
        renderFive(document, state);
        renderSummary(document, state, persona);
        String fullPath = slot.dir().getAbsolutePath();
        translated(document, PATH_ID, "minesystem.saves.data.path", compactPath(slot.dir()));
        Element path = byId(document, PATH_ID);
        if (path != null) {
            // Keep the complete real location available to assistive technology
            // and inspection without letting a long absolute path drive layout.
            path.setAttribute("title", fullPath);
            path.setAttribute("aria-label", fullPath);
        }
        translated(document, "summaryTitle", "minesystem.saves.summary.title",
                PublicPersonaText.name(persona));
        translated(document, "dataHelp", "minesystem.saves.data.help");
        translated(document, "deleteHelp", protectedSlot ? "minesystem.saves.delete.protected"
                : "minesystem.saves.delete.help");
        setDeleteEnabled(document, !protectedSlot);
        // The slot already in use cannot be loaded again: its button reads "当前存档" and is off.
        // Any other slot offers "读取存档".
        setEnterEnabled(document, !current);
        translated(document, "activate", current ? "minesystem.saves.continue" : "minesystem.saves.activate");
    }

    private static void renderFive(Document document, CompanionState state) {
        Element host = byId(document, MINI_FIVE_ID);
        if (host == null) return;
        Document.runWithContext(document, () -> {
            // Keep the reference mini-stat structure stable: the canvas stays
            // in the left well, while the label and highest-dimension copy
            // share the right column.  SlotAffinityRadar owns the canvas and
            // its generated .radar-copy, so move only that copy into the
            // prepared right-column host after rendering.
            Element radarSlot = host.querySelector(".mini-radar-slot");
            Element radarCopy = host.querySelector(".mini-radar-copy");
            if (radarSlot == null || radarCopy == null) return;
            radarSlot.setTextContent("");
            radarCopy.setTextContent("");
            renderFiveContent(document, radarSlot, radarCopy, state);
            Element generatedCopy = radarSlot.querySelector(".radar-copy");
            if (generatedCopy != null) {
                radarSlot.removeChild(generatedCopy);
                radarCopy.appendChild(generatedCopy);
            }
            AuiDom.childrenChanged(radarSlot);
            AuiDom.childrenChanged(radarCopy);
            AuiDom.childrenChanged(host);
        });
    }

    private static void renderFiveContent(Document document, Element radarSlot, Element radarCopy,
                                          CompanionState state) {
        if (state == null || !state.hasAffinitySnapshot()) {
            Element unknown = AuiDom.create(document, "span", "empty");
            unknown.setTextContent(unknown());
            radarCopy.appendChild(unknown);
        } else {
            Affinity effective = state.effectiveAffinity();
            if (effective == null) {
                Element unknown = AuiDom.create(document, "span", "empty");
                unknown.setTextContent(unknown());
                radarCopy.appendChild(unknown);
            } else SlotAffinityRadar.render(document, radarSlot, effective.snapshot());
        }
    }

    private static void renderSummary(Document document, CompanionState state, Persona persona) {
        Element host = byId(document, SUMMARY_ID);
        if (host == null) return;
        Document.runWithContext(document, () -> {
            host.setTextContent("");
            List<AffinityLog.Entry> entries = state == null ? List.of() : state.affinityLog().recent(3);
            if (entries.isEmpty()) {
                host.setAttribute("class", "impression-summary empty");
                host.setTextContent(Component.translatable("minesystem.saves.summary.empty").getString());
            } else {
                host.setAttribute("class", "impression-summary");
                for (AffinityLog.Entry entry : entries) {
                    if (entry == null || entry.reason == null || entry.reason.isBlank()
                            || entry.dimension == null || !List.of(Affinity.DIMENSIONS).contains(entry.dimension)) continue;
                    String cleanedReason = AffinityLog.displayReason(entry);
                    if (cleanedReason.isBlank()) continue;
                    String reason = PublicPersonaText.redact(cleanedReason, persona);
                    Element line = AuiDom.create(document, "div", "summary-line");
                    String dimension = Component.translatable("minesystem.affinity.dimension." + entry.dimension).getString();
                    line.setTextContent(Component.translatable("minesystem.saves.summary.entry", dimension, reason).getString());
                    host.appendChild(line);
                }
                if (host.getChildren().isEmpty()) {
                    host.setAttribute("class", "impression-summary empty");
                    host.setTextContent(Component.translatable("minesystem.saves.summary.empty").getString());
                }
            }
            AuiDom.childrenChanged(host);
        });
    }

    public static String readNewName(Document document) { return readValue(document, NEW_NAME_ID); }
    public static String readName(Document document) { return readValue(document, NAME_ID); }
    public static void clearNewName(Document document) { setValue(document, NEW_NAME_ID, ""); }
    public static void setNameDraft(Document document, String value) { setValue(document, NAME_ID, value == null ? "" : value); }
    public static void setNewNameDraft(Document document, String value) { setValue(document, NEW_NAME_ID, value == null ? "" : value); }

    public static void setDeleteArmed(Document document, boolean armed) {
        Element button = byId(document, "remove");
        if (button == null) return;
        button.setTextContent(Component.translatable(armed ? "minesystem.saves.removeConfirm"
                : "minesystem.saves.remove").getString());
        if (armed) {
            button.setInlineStyleProperty("background", "var(--aisys-danger)");
            button.setInlineStyleProperty("border-color", "var(--aisys-danger)");
            button.setInlineStyleProperty("color", "var(--aisys-ink-on-accent)");
        } else {
            button.removeInlineStyleProperty("background");
            button.removeInlineStyleProperty("border-color");
            button.removeInlineStyleProperty("color");
        }
    }

    public static void setDeleteEnabled(Document document, boolean enabled) {
        Element button = byId(document, "remove");
        if (button == null) return;
        if (enabled) button.removeAttribute("disabled");
        else { button.setAttribute("disabled", "disabled"); setDeleteArmed(document, false); }
    }
    public static void setEnterEnabled(Document document, boolean enabled) {
        Element button = byId(document, "activate");
        if (button == null) return;
        if (enabled) button.removeAttribute("disabled"); else button.setAttribute("disabled", "disabled");
        // Also inline: an attribute change is not reliably recomputed by this engine.
        // The slot in use reads as a state, not a washed-out button: a quiet sky-blue tint at full opacity,
        // apart from the amber of the actions (white on a 60% amber fill was barely legible). The theme's
        // own sky ink keeps it readable on both the day and the night page.
        if (enabled) {
            for (String property : new String[]{"opacity", "cursor", "background", "color", "border-color"})
                button.removeInlineStyleProperty(property);
        } else {
            button.setInlineStyleProperty("opacity", "1");
            button.setInlineStyleProperty("cursor", "default");
            button.setInlineStyleProperty("background", "rgba(125, 156, 204, 0.16)");
            button.setInlineStyleProperty("color", "var(--sky-ink)");
            button.setInlineStyleProperty("border-color", "var(--sky-ink)");
        }
        AuiDom.touch(button);
    }
    public static void setStatus(Document document, String key, Object... args) {
        Element status = byId(document, STATUS_ID);
        if (status != null) AuiDom.setText(status, Component.translatable(key, args).getString());
    }
    public static void setError(Document document, String value) {
        Element error = byId(document, ERROR_ID);
        String message = value == null ? "" : value.startsWith("minesystem.")
                ? Component.translatable(value).getString() : value;
        if (error != null) AuiDom.setText(error, message);
        if (message != null && !message.isBlank()) {
            Element status = byId(document, STATUS_ID);
            if (status != null) AuiDom.setText(status, message);
        }
    }
    public static void clearError(Document document) { setError(document, ""); }

    private static String readValue(Document document, String id) {
        Element input = byId(document, id);
        if (input == null || input.getValue() == null) return "";
        return input.getValue().trim();
    }
    private static void setValue(Document document, String id, String value) {
        Element input = byId(document, id);
        // Native value attributes clamp the caret without forcing uncached page-wide layout before the first frame.
        if (input != null) Document.runWithContext(document, () -> {
            String text = value == null ? "" : value;
            input.setAttribute("value", text);
            if (NAME_ID.equals(id)) {
                int codePoints = text.codePointCount(0, text.length());
                input.setInlineStyleProperty("width", Math.max(4.0, codePoints + 1.5) + "em");
            }
        });
    }
    private static String compactPath(File dir) {
        if (dir == null) return unknown();
        String path = dir.getAbsolutePath().replace('\\', '/');
        String lower = path.toLowerCase(Locale.ROOT);
        String marker = "/config/minesystem/";
        int index = lower.indexOf(marker);
        if (index >= 0) return path.substring(index + 1);
        String leaf = dir.getName();
        return leaf == null || leaf.isBlank() ? path : leaf;
    }
    private static String unknownOr(Number value) { return value == null ? unknown() : String.valueOf(value); }
    private static String unknown() { return Component.translatable("minesystem.relationship.unknown").getString(); }
    private static String formatDate(long at) {
        try {
            return DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM).withLocale(Locale.getDefault())
                    .format(Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault()));
        } catch (RuntimeException ignored) { return unknown(); }
    }
}
