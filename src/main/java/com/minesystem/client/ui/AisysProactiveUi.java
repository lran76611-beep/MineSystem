package com.minesystem.client.ui;

import com.minesystem.affinity.Affinity;
import com.minesystem.persona.Persona;
import com.minesystem.proactive.ProactiveSettings;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import net.minecraft.network.chat.Component;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;

/**
 * DOM bridge for the settings page's unprompted-speech tab: fills the form from the settings and reports
 * back what the player typed. The screen owns saving and the try-now line.
 *
 * <p>Its elements live in {@code screens/settings.html} rather than a page of their own - the form was a
 * separate screen until it was merged in, and the ids here are the {@code pro}-prefixed ones because that
 * markup shares one document with the source and audio forms.
 *
 * <p>Since 0.15.85 the tab follows the Opus reference: switches instead of checkboxes, the timing fields
 * nested under the trigger they belong to, and a side column that says what she will do and why. The
 * switches are buttons over hidden checkboxes; the checkboxes stay the values {@link #apply} reads, and
 * every visual state is written inline because a class change is not recomputed by this engine.
 */
@OnlyIn(Dist.CLIENT)
public final class AisysProactiveUi {

    /** Shared with the settings page, which owns the one status line. */
    public static final String STATUS_ID = "status";
    /** Shared with the settings page, which owns the one error line. */
    public static final String ERROR_ID = "error";
    /** The persona's affinity gates, one row each. */
    public static final String PERSONA_READOUT_ID = "proPersonaReadout";
    public static final String REASON_READOUT_ID = "proReasonReadout";
    public static final String PROMPT_TOGGLE_ID = "proPromptToggle";
    public static final String PROMPT_READOUT_ID = "proPromptReadout";
    public static final String PROMPT_CHEVRON_ID = "proPromptChev";
    public static final String ENABLED_ID = "proEnabled";
    public static final String MIN_INTERVAL_ID = "proMinInterval";
    public static final String SILENCE_ID = "proSilenceSeconds";
    public static final String ENV_COOLDOWN_ID = "proEnvCooldown";
    public static final String FILE_NOTE_ID = "proFileNote";
    public static final String TRIG_JOURNAL_ID = "proTrigJournal";
    public static final String TRIG_SILENCE_ID = "proTrigSilence";
    public static final String TRIG_BACK_ID = "proTrigBack";
    public static final String TRIG_ENVIRONMENT_ID = "proTrigEnvironment";
    public static final String TRIG_FIRST_ID = "proTrigFirstMeeting";
    public static final String SAVE_ID = "proSave";
    public static final String TRY_ID = "proTryNow";
    public static final String STATE_TITLE_ID = "proStateTitle";
    public static final String STATE_TEXT_ID = "proStateText";
    public static final String GATES_HEAD_ID = "proHead";
    public static final String COUNTDOWN_TEXT_ID = "proCountdownText";
    public static final String COUNTDOWN_BAR_ID = "proCountdownBar";
    public static final String TRIGGER_COUNT_ID = "proTriggerCount";

    /** Each switch button and the hidden checkbox it stands for, in page order. */
    public static final String[][] SWITCHES = {
            {"proEnabledSwitch", ENABLED_ID},
            {"proTrigJournalSwitch", TRIG_JOURNAL_ID},
            {"proTrigSilenceSwitch", TRIG_SILENCE_ID},
            {"proTrigBackSwitch", TRIG_BACK_ID},
            {"proTrigEnvironmentSwitch", TRIG_ENVIRONMENT_ID},
            {"proTrigFirstSwitch", TRIG_FIRST_ID},
    };
    /** The five trigger checkboxes, for the "n / 5" count. */
    static final String[] TRIGGERS = {TRIG_JOURNAL_ID, TRIG_SILENCE_ID, TRIG_BACK_ID, TRIG_ENVIRONMENT_ID, TRIG_FIRST_ID};

    private AisysProactiveUi() {
    }

    public static Element byId(Document document, String id) {
        if (document == null || document.isDisposed()) return null;
        return document.getElementById(id);
    }

    /**
     * The proactive tab's static chrome.
     *
     * <p>No page title or close button: this is a tab of the settings page now, and that page already
     * has both. Setting them here would have two writers for one element.
     */
    public static void localize(Document document) {
        setText(document, "proTitle", "minesystem.proactive.title");
        setText(document, "proEnabledLabel", "minesystem.proactive.enabled");
        setText(document, "proRhythmHead", "minesystem.proactive.rhythmHead");
        setText(document, "lblProMinInterval", "minesystem.proactive.field.minInterval");
        setText(document, "lblProSilence", "minesystem.proactive.field.silence");
        setText(document, "lblProEnvCooldown", "minesystem.proactive.field.envCooldown");
        for (String unit : new String[]{"proMinIntervalUnit", "proSilenceUnit", "proEnvUnit"}) {
            setText(document, unit, "minesystem.iface.unit.seconds");
        }
        setText(document, "proTriggersHead", "minesystem.proactive.triggersHead");
        setText(document, "lblProTrigJournal", "minesystem.proactive.trig.journal");
        setText(document, "lblProTrigSilence", "minesystem.proactive.trig.silence");
        setText(document, "lblProTrigBack", "minesystem.proactive.trig.back");
        setText(document, "lblProTrigEnvironment", "minesystem.proactive.trig.environment");
        setText(document, "lblProTrigFirst", "minesystem.proactive.trig.firstMeeting");
        setText(document, "proTrigJournalSub", "minesystem.proactive.trig.journal.sub");
        setText(document, "proTrigSilenceSub", "minesystem.proactive.trig.silence.sub");
        setText(document, "proTrigBackSub", "minesystem.proactive.trig.back.sub");
        setText(document, "proTrigEnvironmentSub", "minesystem.proactive.trig.environment.sub");
        setText(document, "proTrigFirstSub", "minesystem.proactive.trig.firstMeeting.sub");
        setText(document, "proNowLabel", "minesystem.proactive.nowLabel");
        setText(document, SAVE_ID, "minesystem.proactive.save");
        setText(document, TRY_ID, "minesystem.proactive.tryNow");
        setText(document, "proTryNote", "minesystem.proactive.tryNote");
        setText(document, FILE_NOTE_ID, "minesystem.proactive.fileNote");
        setText(document, "proPromptLabel", "minesystem.proactive.promptDisclosure");
    }

    private static void setText(Document document, String id, String translationKey) {
        Element element = byId(document, id);
        if (element != null) {
            element.setTextContent(Component.translatable(translationKey).getString());
        }
    }

    /** Pushes the stored settings into the form. */
    public static void show(Document document, ProactiveSettings settings) {
        if (settings == null) return;
        setChecked(document, ENABLED_ID, settings.enabled);
        setValue(document, MIN_INTERVAL_ID, Integer.toString(settings.minIntervalSeconds));
        setValue(document, SILENCE_ID, Integer.toString(settings.silenceSeconds));
        setValue(document, ENV_COOLDOWN_ID, Integer.toString(settings.environmentCooldownSeconds));
        setChecked(document, TRIG_JOURNAL_ID, settings.triggers.journalEvent);
        setChecked(document, TRIG_SILENCE_ID, settings.triggers.silence);
        setChecked(document, TRIG_BACK_ID, settings.triggers.back);
        setChecked(document, TRIG_ENVIRONMENT_ID, settings.triggers.environment);
        setChecked(document, TRIG_FIRST_ID, settings.triggers.firstMeeting);
        paint(document);
    }

    /** Copies the form back onto the settings object (not saved). */
    public static void apply(Document document, ProactiveSettings settings) {
        if (settings == null) return;
        settings.enabled = checked(document, ENABLED_ID);
        settings.minIntervalSeconds = intOr(read(document, MIN_INTERVAL_ID), settings.minIntervalSeconds);
        settings.silenceSeconds = intOr(read(document, SILENCE_ID), settings.silenceSeconds);
        settings.environmentCooldownSeconds = intOr(read(document, ENV_COOLDOWN_ID),
                settings.environmentCooldownSeconds);
        settings.triggers.journalEvent = checked(document, TRIG_JOURNAL_ID);
        settings.triggers.silence = checked(document, TRIG_SILENCE_ID);
        settings.triggers.back = checked(document, TRIG_BACK_ID);
        settings.triggers.environment = checked(document, TRIG_ENVIRONMENT_ID);
        settings.triggers.firstMeeting = checked(document, TRIG_FIRST_ID);
        settings.sanitise();
    }

    // ---- switches and the notes that follow the form ----------------------

    /** A switch was pressed: flips the checkbox it stands for and repaints the form. */
    public static void toggleSwitch(Document document, String checkboxId) {
        setChecked(document, checkboxId, !checked(document, checkboxId));
        paint(document);
    }

    /** The checkbox a switch button stands for, or null when the id is not a switch. */
    public static String checkboxFor(String switchId) {
        for (String[] pair : SWITCHES) if (pair[0].equals(switchId)) return pair[1];
        return null;
    }

    /**
     * Paints everything that follows the form's current values: each switch, the trigger count, the dimmed
     * timing field of a trigger that is off, and the one-line notes under the timing fields.
     */
    public static void paint(Document document) {
        if (document == null || document.isDisposed()) return;
        boolean dark = AisysPageTheme.isNight(document);
        for (String[] pair : SWITCHES) paintSwitch(byId(document, pair[0]), checked(document, pair[1]), dark);
        int on = 0;
        for (String id : TRIGGERS) if (checked(document, id)) on++;
        AuiDom.setText(byId(document, TRIGGER_COUNT_ID), on + " / " + TRIGGERS.length);
        dim(byId(document, "proSilenceGroup"), !checked(document, TRIG_SILENCE_ID));
        dim(byId(document, "proEnvGroup"), !checked(document, TRIG_ENVIRONMENT_ID));
        noteDuration(document, "proMinIntervalNote", "minesystem.proactive.note.minInterval", MIN_INTERVAL_ID);
        noteDuration(document, "proSilenceNote", "minesystem.proactive.note.silence", SILENCE_ID);
        noteDuration(document, "proEnvNote", "minesystem.proactive.note.envCooldown", ENV_COOLDOWN_ID);
    }

    /** Track colour and knob side, inline. The colours are amber.css's sky-ink and line for each theme. */
    static void paintSwitch(Element button, boolean on, boolean dark) {
        if (button == null) return;
        String track = on ? (dark ? "#9DB8E6" : "#6F8FBF") : (dark ? "#3F4862" : "#D5D4E0");
        if (!track.equals(button.getInlineStylePropertyValue("background"))) {
            button.setInlineStyleProperty("background", track);
            button.setInlineStyleProperty("justify-content", on ? "flex-end" : "flex-start");
            button.setAttribute("aria-pressed", Boolean.toString(on));
            AuiDom.touch(button);
        }
    }

    private static void dim(Element group, boolean off) {
        if (group == null) return;
        String opacity = off ? "0.5" : "1";
        if (opacity.equals(group.getInlineStylePropertyValue("opacity"))) return;
        group.setInlineStyleProperty("opacity", opacity);
        AuiDom.touch(group);
    }

    private static void noteDuration(Document document, String noteId, String key, String fieldId) {
        Element note = byId(document, noteId);
        if (note == null) return;
        int seconds = intOr(read(document, fieldId), -1);
        String text = seconds < 0 ? "" : Component.translatable(key, duration(seconds)).getString();
        if (!text.equals(note.getTextContent())) AuiDom.setText(note, text);
    }

    /** "3 分钟", "90 秒", "2 分 30 秒": how a number of seconds is read in the notes. */
    static String duration(int seconds) {
        if (seconds < 60) return Component.translatable("minesystem.proactive.duration.seconds", seconds).getString();
        if (seconds % 60 == 0) {
            return Component.translatable("minesystem.proactive.duration.minutes", seconds / 60).getString();
        }
        return Component.translatable("minesystem.proactive.duration.mixed", seconds / 60, seconds % 60).getString();
    }

    // ---- the side column --------------------------------------------------

    /**
     * Shows the persona's own terms - whether it may speak, which affinity gates
     * it declares, and its wording - so the player can see what the file says and
     * knows those are edited in the persona, not here.
     */
    public static void showPersona(Document document, Persona persona) {
        showPersonaState(document, persona);
        if (persona == null || persona.proactive == null || !persona.proactive.enabled) {
            renderPersonaPrompt(document, "");
        } else {
            renderPersonaPrompt(document, persona.proactive.prompt);
        }
    }

    /** Refreshes live affinity gates without resetting the prompt disclosure state. */
    public static void showPersonaState(Document document, Persona persona) {
        if (byId(document, PERSONA_READOUT_ID) == null) return;
        com.minesystem.state.CompanionContext context = persona != null && persona.proactive != null
                && persona.proactive.enabled ? com.minesystem.AisysMod.companion() : null;
        com.minesystem.state.CompanionState state = context != null && context.isActivated()
                ? context.state() : null;
        showPersonaState(document, persona, state == null ? null : state.effectiveAffinity());
    }

    /**
     * Renders an already resolved effective snapshot without binding or activating a slot: the state card
     * at the top of the side column, then one row per usable gate ("亲近达到「较高」 / 现在：中性 19（未满足）").
     * Called every tick on this tab, so the rows are rebuilt only when their text changes.
     */
    static void showPersonaState(Document document, Persona persona, Affinity affinity) {
        Element list = byId(document, PERSONA_READOUT_ID);
        if (list == null) return;
        boolean personaOn = persona != null && persona.proactive != null && persona.proactive.enabled;
        showStateCard(document, persona, personaOn);

        java.util.List<String[]> rows = new java.util.ArrayList<>();
        if (personaOn && persona.proactive.affinityGates != null) {
            for (Persona.Proactive.Gate gate : persona.proactive.affinityGates) {
                if (gate == null || !gate.isUsable()) continue;
                String dimension = dimensionLabel(gate.dimension);
                String required = gate.minValue != null ? "≥" + gate.minValue : gatedTierLabel(gate.minTier);
                String need = Component.translatable("minesystem.proactive.gateNeed", dimension, required).getString();
                String now;
                if (affinity == null) {
                    now = Component.translatable("minesystem.proactive.gateNowUnavailable").getString();
                } else {
                    int value = affinity.get(gate.dimension);
                    String met = Component.translatable(gate.isMet(affinity)
                            ? "minesystem.proactive.gateMet" : "minesystem.proactive.gateNotMet").getString();
                    now = Component.translatable("minesystem.proactive.gateNow",
                            gatedTierLabel(affinity.tier(gate.dimension)), signed(value), met).getString();
                }
                rows.add(new String[]{need, now});
            }
        }
        StringBuilder signature = new StringBuilder();
        for (String[] row : rows) signature.append(row[0]).append('\u0001').append(row[1]).append('\u0002');
        Element head = byId(document, GATES_HEAD_ID);
        if (head != null) {
            String title = Component.translatable("minesystem.proactive.gatesHead", personaName(persona)).getString();
            if (!title.equals(head.getTextContent())) AuiDom.setText(head, title);
            String display = rows.isEmpty() ? "none" : "block";
            // Compared with the live value, not a cache: switching tabs clears this inline display.
            if (!display.equals(head.getInlineStylePropertyValue("display"))) {
                head.setInlineStyleProperty("display", display);
                AuiDom.touch(head);
            }
        }
        if (signature.toString().equals(list.getAttribute("data-signature"))) return;
        list.setAttribute("data-signature", signature.toString());
        Document.runWithContext(document, () -> {
            list.setTextContent("");
            for (String[] row : rows) {
                Element line = AuiDom.create(document, "div", "pro-gate");
                line.appendChild(AuiDom.create(document, "span", "star-mark"));
                Element need = AuiDom.create(document, "span", "pro-gate-need");
                need.setTextContent(row[0]);
                line.appendChild(need);
                Element now = AuiDom.create(document, "span", "pro-gate-now");
                now.setTextContent(row[1]);
                line.appendChild(now);
                list.appendChild(line);
                AuiDom.childrenChanged(line);
            }
            AuiDom.childrenChanged(list);
        });
    }

    /** The card at the top of the side column: will she speak, and on what terms. */
    private static void showStateCard(Document document, Persona persona, boolean personaOn) {
        String title;
        String text;
        if (!personaOn) {
            title = Component.translatable("minesystem.proactive.state.personaOff.title").getString();
            text = Component.translatable("minesystem.proactive.personaOff", personaName(persona)).getString();
        } else if (!checked(document, ENABLED_ID)) {
            title = Component.translatable("minesystem.proactive.state.off.title").getString();
            text = Component.translatable("minesystem.proactive.state.off.text").getString();
        } else {
            title = Component.translatable("minesystem.proactive.state.on.title").getString();
            text = Component.translatable("minesystem.proactive.state.on.text").getString();
        }
        Element titleElement = byId(document, STATE_TITLE_ID);
        if (titleElement != null && !title.equals(titleElement.getTextContent())) AuiDom.setText(titleElement, title);
        Element textElement = byId(document, STATE_TEXT_ID);
        if (textElement != null && !text.equals(textElement.getTextContent())) AuiDom.setText(textElement, text);
    }

    static void renderPersonaPrompt(Document document, String prompt) {
        Element toggle = byId(document, PROMPT_TOGGLE_ID);
        Element readout = byId(document, PROMPT_READOUT_ID);
        if (toggle == null || readout == null) return;
        if (prompt == null || prompt.isBlank()) {
            toggle.setInlineStyleProperty("display", "none");
            readout.setInlineStyleProperty("display", "none");
            readout.setTextContent("");
            toggle.setAttribute("aria-expanded", "false");
            pointChevron(document, false);
            return;
        }
        toggle.removeInlineStyleProperty("display");
        toggle.setAttribute("aria-expanded", "false");
        pointChevron(document, false);
        readout.setInlineStyleProperty("display", "none");
        readout.setTextContent("");
        for (String promptLine : prompt.split("\\R", -1)) {
            Element line = AuiDom.create(document, "div", "pro-prompt-line");
            appendHighlightedPrompt(line, promptLine);
            readout.appendChild(line);
            AuiDom.childrenChanged(line);
        }
        AuiDom.childrenChanged(readout);
    }

    private static void appendHighlightedPrompt(Element line, String text) {
        int cursor = 0;
        while (cursor < text.length()) {
            int open = text.indexOf('{', cursor);
            if (open < 0) break;
            int close = text.indexOf('}', open + 1);
            if (close < 0 || !isPromptVariable(text, open + 1, close)) {
                cursor = open + 1;
                continue;
            }
            appendPromptText(line, text.substring(cursor, open));
            Element highlighted = AuiDom.create(line.document, "span", "pro-variable");
            highlighted.setTextContent(text.substring(open, close + 1));
            line.appendChild(highlighted);
            cursor = close + 1;
        }
        appendPromptText(line, text.substring(cursor));
    }

    private static boolean isPromptVariable(String text, int start, int end) {
        if (start >= end || !Character.isLetter(text.charAt(start))) return false;
        for (int i = start + 1; i < end; i++) {
            char c = text.charAt(i);
            if (!Character.isLetterOrDigit(c) && c != '_') return false;
        }
        return true;
    }

    private static void appendPromptText(Element line, String text) {
        if (text.isEmpty()) return;
        Element span = AuiDom.create(line.document, "span", "pro-prompt-text");
        span.setTextContent(text);
        line.appendChild(span);
    }

    public static void togglePrompt(Document document) {
        Element toggle = byId(document, PROMPT_TOGGLE_ID);
        Element readout = byId(document, PROMPT_READOUT_ID);
        if (toggle == null || readout == null) return;
        boolean expand = !"true".equals(toggle.getAttribute("aria-expanded"));
        toggle.setAttribute("aria-expanded", Boolean.toString(expand));
        if (expand) readout.removeInlineStyleProperty("display");
        else readout.setInlineStyleProperty("display", "none");
        pointChevron(document, expand);
    }

    private static void pointChevron(Document document, boolean open) {
        Element chevron = byId(document, PROMPT_CHEVRON_ID);
        if (chevron == null) return;
        chevron.setInlineStyleProperty("transform", open ? "rotate(45deg)" : "rotate(-45deg)");
        AuiDom.touch(chevron);
    }

    /**
     * What she is doing about speaking: waiting for a moment, nothing to say, or why the last attempt was
     * held back. The latest reply is no longer quoted here - it was the raw stored text, expression tag
     * and all, and the reference shows only the state.
     */
    public static void showReason(Document document, String refusal, boolean waiting) {
        Element readout = byId(document, REASON_READOUT_ID);
        if (readout == null) return;
        String text;
        if (waiting) {
            text = Component.translatable("minesystem.proactive.reason.waiting").getString();
        } else if (refusal == null || refusal.isBlank()) {
            text = Component.translatable("minesystem.proactive.reason.idle").getString();
        } else {
            text = Component.translatable("minesystem.proactive.reason.refused", refusal).getString();
        }
        if (!text.equals(readout.getTextContent())) AuiDom.setText(readout, text);
    }

    /**
     * "距离下次可以开口还有 50 秒" and a bar of how much of the shortest interval has passed. Hidden
     * while she is switched off, since there is nothing to count towards.
     */
    public static void showCountdown(Document document, long remainingSeconds, int intervalSeconds) {
        Element text = byId(document, COUNTDOWN_TEXT_ID);
        Element bar = byId(document, COUNTDOWN_BAR_ID);
        boolean off = !checked(document, ENABLED_ID);
        String label = off ? "" : remainingSeconds > 0
                ? Component.translatable("minesystem.proactive.countdown", remainingSeconds).getString()
                : Component.translatable("minesystem.proactive.countdown.ready").getString();
        if (text != null && !label.equals(text.getTextContent())) AuiDom.setText(text, label);
        if (bar == null) return;
        int percent = off ? 0 : intervalSeconds <= 0 || remainingSeconds <= 0 ? 100
                : (int) Math.max(0, Math.min(100, 100 - remainingSeconds * 100 / intervalSeconds));
        String width = percent + "%";
        if (!width.equals(bar.getInlineStylePropertyValue("width"))) {
            bar.setInlineStyleProperty("width", width);
            AuiDom.touch(bar);
        }
    }

    public static void setStatus(Document document, String translationKey, Object... args) {
        Element status = byId(document, STATUS_ID);
        if (status == null) return;
        AuiDom.setText(status, Component.translatable(translationKey, args).getString());
    }

    public static void setError(Document document, String text) {
        Element error = byId(document, ERROR_ID);
        if (error != null) AuiDom.setText(error, text == null ? "" : text);
    }

    private static String personaName(Persona persona) {
        if (persona == null) return "";
        return persona.name == null || persona.name.isBlank() ? persona.id : persona.name;
    }

    private static String signed(int value) {
        return value > 0 ? "+" + value : Integer.toString(value);
    }

    private static String dimensionLabel(String dimension) {
        return Component.translatable("minesystem.affinity.dimension." + dimension).getString();
    }

    private static String gatedTierLabel(String tier) {
        return Component.translatable("minesystem.affinity.tier." + tier).getString();
    }

    private static String read(Document document, String id) {
        Element element = byId(document, id);
        if (element == null) return "";
        String value = element.getValue();
        return value == null ? "" : value.trim();
    }

    private static int intOr(String value, int fallback) {
        if (value == null || value.isBlank()) return fallback;
        try {
            return Integer.parseInt(value.trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static void setValue(Document document, String id, String value) {
        Element element = byId(document, id);
        if (element != null) {
            Document.runWithContext(document, () -> AuiDom.setControlValue(element, value));
        }
    }

    private static void setChecked(Document document, String id, boolean checked) {
        Element element = byId(document, id);
        if (element == null) return;
        Document.runWithContext(document, () -> element.setChecked(checked));
    }

    private static boolean checked(Document document, String id) {
        Element element = byId(document, id);
        return element != null && element.isChecked();
    }
}
