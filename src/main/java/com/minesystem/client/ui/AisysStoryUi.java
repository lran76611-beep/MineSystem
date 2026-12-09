package com.minesystem.client.ui;

import com.minesystem.persona.Persona;
import com.minesystem.persona.PersonaRegistry;
import com.minesystem.persona.StoryProgress;
import com.minesystem.state.CompanionState;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import net.minecraft.network.chat.Component;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Read-only story projection and unlocked-only manual reader, built to the Opus 5.5 reference: a table
 * of contents with a prologue and star markers on a thread, and a book page for the selected chapter.
 * Locked chapters show only their title and conditions; an unlocked chapter shows its recollection only
 * after the companion has told it.
 */
@OnlyIn(Dist.CLIENT)
public final class AisysStoryUi {
    public static final String CHAPTERS_ID = "chapters";
    /** @deprecated retained for compatibility; the prologue is the player-facing intro. */
    @Deprecated public static final String SUMMARY_ID = "summary";
    public static final String STATUS_ID = "storyStatus";
    /** The page body: literal text only, never child elements. */
    public static final String READER_ID = "reader";
    public static final String READER_PAGE_ID = "readerPage";
    public static final String READER_TITLE_ID = "readerTitle";
    public static final String READER_KICKER_ID = "readerKicker";
    public static final String READER_META_ID = "readerMeta";
    public static final String LOCKED_BOX_ID = "lockedBox";
    public static final String READ_BUTTON_ID = "markRead";
    public static final String COUNT_ID = "chapterCount";
    public static final String CLOSE_ID = "close";
    public static final String TITLE_ID = "pageTitle";
    public static final String HINT_ID = "hint";
    /** UI-only prologue selection; blank ids cannot identify an authored chapter. */
    public static final String INTRO_ID = "";
    public static final String LOCKED = "locked", PENDING = "pending", PRESENTED = "presented", UNLOCKED = "unlocked";
    private static final String UNPRESENTED_NOTICE = "似乎想起了什么，还没和你说。";
    private static final String EMPTY_RECOLLECTION = "这段往事已经讲给你听过了。";
    private AisysStoryUi() { }
    public static Element byId(Document document, String id) { return AuiDom.byId(document, id); }

    public static void localize(Document document) {
        setText(document, READ_BUTTON_ID, "minesystem.story.markRead");
        setText(document, "tocTitle", "minesystem.story.tocTitle");
        setText(document, "readerNote", "minesystem.story.hint");
    }

    private static void setText(Document document, String id, String key) {
        Element element = byId(document, id);
        if (element != null) AuiDom.setText(element, Component.translatable(key).getString());
    }

    public static String statusOf(boolean unlocked, boolean pending, boolean presented) {
        if (!unlocked) return LOCKED;
        if (presented) return PRESENTED;
        if (pending) return PENDING;
        return UNLOCKED;
    }

    public static boolean shouldRenderRecollection(String status) { return PRESENTED.equals(status); }

    public static void render(Document document, CompanionState state, String selectedId) {
        render(document, state, selectedId, state == null ? null : PersonaRegistry.all().get(state.personaId()));
    }

    public static void render(Document document, CompanionState state, String selectedId, Persona persona) {
        if (document == null || document.isDisposed()) return;
        Element chapters = byId(document, CHAPTERS_ID);
        if (state == null || persona == null || !state.personaId().equals(persona.id)
                || persona.backstory == null || persona.backstory.chapters == null) {
            AuiDom.setText(chapters, Component.translatable("minesystem.story.none").getString());
            clearPage(document);
            AuiDom.setText(byId(document, COUNT_ID), "");
            AuiDom.setText(byId(document, STATUS_ID), "");
            setReadEnabled(document, false);
            return;
        }
        StoryProgress progress = state.storyProgress();
        Map<String, Integer> affinity = state.effectiveAffinity().snapshot();
        List<Persona.Chapter> list = chapters(persona);
        Persona.Chapter upcoming = null;
        int opened = 0;
        for (Persona.Chapter chapter : list) {
            if (progress.isUnlocked(persona.id, chapter.id)) opened++;
            else if (upcoming == null) upcoming = chapter;
        }
        Persona.Chapter selected = null;
        if (selectedId != null) for (Persona.Chapter chapter : list)
            if (selectedId.equals(chapter.id)) { selected = chapter; break; }
        boolean intro = selected == null;
        String selectedKey = intro ? INTRO_ID : selected.id;
        RelationshipPaint.Palette palette = RelationshipPaint.palette(document);

        AuiDom.setText(byId(document, COUNT_ID), Component.translatable("minesystem.story.count", opened, list.size()).getString());
        AuiDom.setText(byId(document, STATUS_ID), "");
        if (chapters != null) {
            List<ChapterRowSpec> specs = new ArrayList<>(1 + list.size());
            specs.add(new ChapterRowSpec(INTRO_ID,
                    Component.translatable("minesystem.story.intro.title").getString(),
                    Component.translatable("minesystem.story.intro.sub", PublicPersonaText.name(persona)).getString(),
                    "open", INTRO_ID.equals(selectedKey), list.isEmpty()));
            for (int i = 0; i < list.size(); i++) {
                Persona.Chapter chapter = list.get(i);
                StoryProgress.ChapterState flags = progress.chapterState(persona.id, chapter.id);
                String status = statusOf(flags.unlocked(), flags.pending(), flags.presented());
                String look = flags.unlocked() ? "open" : chapter == upcoming ? "upcoming" : "locked";
                String sub;
                if (flags.unlocked()) {
                    sub = Component.translatable("minesystem.story.status." + status).getString();
                    if (progress.isRead(persona.id, chapter.id))
                        sub += " · " + Component.translatable("minesystem.story.status.read").getString();
                } else sub = Component.translatable(chapter == upcoming
                        ? "minesystem.story.sub.upcoming" : "minesystem.story.status.locked").getString();
                specs.add(new ChapterRowSpec(chapter.id, titleOf(chapter, persona), sub, look,
                        chapter.id.equals(selectedKey), i == list.size() - 1));
            }
            Document.runWithContext(document, () -> {
                List<Element> existing = chapters.querySelectorAll(".ch-btn");
                if (sameChapterRows(chapters, existing, specs, palette.amber())) {
                    for (int i = 0; i < specs.size(); i++) {
                        paintChapterButton(existing.get(i), specs.get(i).selected());
                    }
                } else {
                    chapters.setTextContent("");
                    chapters.setAttribute("data-theme", palette.amber());
                    for (int i = 0; i < specs.size(); i++) {
                        ChapterRowSpec spec = specs.get(i);
                        Element row = item(document, spec.id(), spec.title(), spec.sub(), spec.look(),
                                spec.selected(), spec.last(), palette);
                        row.setInlineStyleProperty("animation-delay", (40 + 30 * Math.min(i, 8)) + "ms");
                        chapters.appendChild(row);
                    }
                    AuiDom.childrenChanged(chapters);
                }
            });
        }
        Element readerPage = byId(document, READER_PAGE_ID);
        if (readerPage != null && !selectedKey.equals(readerPage.getAttribute("data-chapter"))) {
            readerPage.setAttribute("data-chapter", selectedKey);
            readerPage.getClassList().add("aisys-row-in");
            AuiDom.touch(readerPage);
        }

        if (intro) {
            // The prologue is the audience's intro only. backstory.summary is the actor's brief (second
            // person, instructions) and never reaches the page, even as a fallback.
            String text = persona.backstory.intro == null ? "" : persona.backstory.intro.strip();
            page(document, Component.translatable("minesystem.story.intro.kicker").getString(),
                    Component.translatable("minesystem.story.intro.title").getString(), "",
                    palette.amber(), text.isEmpty() ? Component.translatable("minesystem.story.intro.missing").getString()
                            : paragraphs(persona.realNameUnlocked(affinity) ? text : redactStoryName(text, persona)));
            locked(document, null, null, affinity);
            showRead(document, false);
        } else {
            int index = list.indexOf(selected) + 1;
            StoryProgress.ChapterState flags = progress.chapterState(persona.id, selected.id);
            String status = statusOf(flags.unlocked(), flags.pending(), flags.presented());
            String kicker = Component.translatable("minesystem.story.kicker", index).getString();
            String title = titleOf(selected, persona);
            if (LOCKED.equals(status)) {
                page(document, kicker, title, "", palette.line(), "");
                locked(document, selected, palette, affinity);
                showRead(document, false);
            } else {
                String body = UNPRESENTED_NOTICE;
                if (shouldRenderRecollection(status)) {
                    String recollection = selected.recollection;
                    if (recollection == null || recollection.isBlank()) body = EMPTY_RECOLLECTION;
                    else body = paragraphs(persona.realNameUnlocked(affinity)
                            ? recollection : redactStoryName(recollection, persona));
                }
                String meta = Component.translatable("minesystem.story.status." + status).getString();
                if (progress.isRead(persona.id, selected.id))
                    meta += " · " + Component.translatable("minesystem.story.status.read").getString();
                page(document, kicker, title, meta, palette.amber(), body);
                locked(document, null, null, affinity);
                showRead(document, true);
            }
        }
        setReadEnabled(document, selected != null && progress.isUnlocked(persona.id, selected.id)
                && !progress.isRead(persona.id, selected.id));
    }

    /** The chapters that can be listed: real ids only, in authored order. */
    private static List<Persona.Chapter> chapters(Persona persona) {
        List<Persona.Chapter> list = new ArrayList<>();
        for (Persona.Chapter chapter : persona.backstory.chapters)
            if (chapter != null && chapter.id != null && !chapter.id.isBlank()) list.add(chapter);
        return list;
    }

    private static String titleOf(Persona.Chapter chapter, Persona persona) {
        return redactStoryName(chapter.title == null || chapter.title.isBlank() ? chapter.id : chapter.title, persona);
    }

    /** Paragraphs read as the reference's spaced &lt;p&gt;s: one blank line between them. */
    private static String paragraphs(String text) {
        return text == null ? "" : text.strip().replaceAll("\\s*\\R\\s*", "\n\n");
    }

    private record ChapterRowSpec(String id, String title, String sub, String look, boolean selected, boolean last) {
        String stateKey() { return look + "|" + title + "|" + sub; }
    }

    private static boolean sameChapterRows(Element chapters, List<Element> existing,
                                           List<ChapterRowSpec> specs, String themeColor) {
        if (!themeColor.equals(chapters.getAttribute("data-theme"))) return false;
        if (existing.size() != specs.size()) return false;
        for (int i = 0; i < specs.size(); i++) {
            Element btn = existing.get(i);
            ChapterRowSpec spec = specs.get(i);
            if (!spec.id().equals(btn.getAttribute("data-id"))) return false;
            if (!spec.stateKey().equals(btn.getAttribute("data-state-key"))) return false;
        }
        return true;
    }

    private static void paintChapterButton(Element button, boolean selected) {
        button.setAttribute("class", selected ? "ch-btn on" : "ch-btn");
        if (selected) button.setAttribute("aria-current", "true");
        else button.removeAttribute("aria-current");
        button.setInlineStyleProperty("background", selected ? "var(--paper)" : "transparent");
        button.setInlineStyleProperty("box-shadow", selected ? "var(--aisys-shadow-paper)" : "none");
        AuiDom.touch(button);
    }

    /** One contents row: the thread to the next marker, then a button with the star, title and state. */
    private static Element item(Document document, String id, String title, String sub, String look,
                                boolean selected, boolean last, RelationshipPaint.Palette palette) {
        Element item = AuiDom.create(document, "div", "ch-item " + look + " aisys-row-in");
        if (!last) item.appendChild(AuiDom.create(document, "span", "open".equals(look) ? "ch-thread open" : "ch-thread"));
        Element button = AuiDom.create(document, "button", selected ? "ch-btn on" : "ch-btn");
        button.setAttribute("type", "button");
        button.setAttribute("data-id", id);
        button.setAttribute("data-state-key", look + "|" + title + "|" + sub);
        paintChapterButton(button, selected);
        String color = "open".equals(look) ? palette.amber() : "upcoming".equals(look) ? palette.skyInk() : palette.line();
        button.appendChild(RelationshipPaint.star(document, "ch-mk", color));
        Element copy = AuiDom.create(document, "span", "ch-copy");
        Element t = AuiDom.create(document, "span", "open".equals(look) ? "ch-t" : "ch-t dim");
        t.setTextContent(title);
        Element s = AuiDom.create(document, "span", "upcoming".equals(look) ? "ch-s upcoming" : "ch-s");
        s.setTextContent(sub);
        copy.appendChild(t);
        copy.appendChild(s);
        button.appendChild(copy);
        item.appendChild(button);
        return item;
    }

    /** Fills the page head and body. The body is set as one literal text node. */
    private static void page(Document document, String kicker, String title, String meta, String ornament, String body) {
        AuiDom.setText(byId(document, READER_KICKER_ID), kicker);
        AuiDom.setText(byId(document, READER_TITLE_ID), title);
        Element metaLine = byId(document, READER_META_ID);
        AuiDom.setText(metaLine, meta);
        if (metaLine != null) metaLine.setInlineStyleProperty("display", meta.isEmpty() ? "none" : "block");
        Element orn = byId(document, "readerOrn");
        if (orn != null) orn.setInlineStyleProperty("display", "flex");
        Element mark = byId(document, "readerOrnMark");
        if (mark != null) Document.runWithContext(document, () -> {
            mark.setTextContent("");
            mark.appendChild(RelationshipPaint.star(document, "orn-star", ornament));
            AuiDom.childrenChanged(mark);
        });
        Element reader = byId(document, READER_ID);
        AuiDom.setText(reader, body);
        if (reader != null) reader.setInlineStyleProperty("display", body.isEmpty() ? "none" : "block");
    }

    private static void clearPage(Document document) {
        for (String id : new String[]{READER_KICKER_ID, READER_TITLE_ID, READER_META_ID, READER_ID})
            AuiDom.setText(byId(document, id), "");
        Element orn = byId(document, "readerOrn");
        if (orn != null) orn.setInlineStyleProperty("display", "none");
        locked(document, null, null, null);
        showRead(document, false);
    }

    /** The dashed box of a locked chapter: what is needed, with a bar per condition. Hidden otherwise. */
    private static void locked(Document document, Persona.Chapter chapter, RelationshipPaint.Palette palette,
                               Map<String, Integer> affinity) {
        Element box = byId(document, LOCKED_BOX_ID);
        Element conds = byId(document, "conds");
        if (box == null) return;
        List<Condition> all = chapter == null || affinity == null ? List.of() : conditions(chapter, affinity);
        box.setInlineStyleProperty("display", chapter == null ? "none" : "flex");
        AuiDom.touch(box);
        AuiDom.setText(byId(document, "lockedHint"), chapter == null ? "" : Component.translatable(all.size() > 1
                ? "minesystem.story.locked.all" : "minesystem.story.locked.one").getString());
        if (conds == null) return;
        Document.runWithContext(document, () -> {
            conds.setTextContent("");
            for (Condition condition : all) {
                boolean met = condition.current() >= condition.minimum();
                Element row = AuiDom.create(document, "div", met ? "cond met" : "cond");
                Element name = AuiDom.create(document, "span", "cond-dim");
                name.setTextContent(AisysAffinityUi.label(condition.dimension()));
                Element bar = AuiDom.create(document, "span", "cond-bar");
                Element fill = AuiDom.create(document, "span", met ? "cond-fill met" : "cond-fill");
                double fraction = condition.minimum() <= 0 ? 1
                        : Math.max(0, Math.min(1, condition.current() / (double) condition.minimum()));
                fill.setInlineStyleProperty("width", String.format(java.util.Locale.ROOT, "%.2f%%", fraction * 100));
                bar.appendChild(fill);
                Element numbers = AuiDom.create(document, "span", met ? "cond-n met" : "cond-n");
                numbers.setTextContent(condition.current() + " / " + condition.minimum());
                row.appendChild(name);
                row.appendChild(bar);
                row.appendChild(numbers);
                conds.appendChild(row);
            }
            AuiDom.childrenChanged(conds);
        });
    }

    private static void showRead(Document document, boolean visible) {
        Element row = byId(document, "readRow");
        if (row == null) return;
        row.setInlineStyleProperty("display", visible ? "flex" : "none");
        AuiDom.touch(row);
    }

    // ---- next-chapter projection for the impression tab -----------------------------------------

    /** One unlock condition against the current (stage-effective) value. */
    public record Condition(String dimension, int minimum, int current) { }

    /**
     * The first chapter not yet unlocked: its id, public title, unmet conditions and whether its
     * conditions are already met (unlocking happens on the next progress refresh). {@code complete}
     * when every chapter is unlocked.
     */
    public record NextChapter(String id, String title, List<Condition> missing, boolean eligible, boolean complete) { }

    /** Null when the state or persona cannot be shown (wrong owner, no story). */
    public static NextChapter nextChapter(CompanionState state, Persona persona) {
        if (state == null || persona == null || !state.personaId().equals(persona.id)
                || persona.backstory == null || persona.backstory.chapters == null) return null;
        StoryProgress progress = state.storyProgress();
        Map<String, Integer> affinity = state.effectiveAffinity().snapshot();
        List<Persona.Chapter> list = chapters(persona);
        if (list.isEmpty()) return null;
        for (Persona.Chapter chapter : list) {
            if (progress.isUnlocked(persona.id, chapter.id)) continue;
            List<Condition> missing = new ArrayList<>();
            for (Condition condition : conditions(chapter, affinity))
                if (condition.current() < condition.minimum()) missing.add(condition);
            return new NextChapter(chapter.id, titleOf(chapter, persona), List.copyOf(missing),
                    chapter.unlockedBy(affinity), false);
        }
        return new NextChapter(null, "", List.of(), true, true);
    }

    private static List<Condition> conditions(Persona.Chapter chapter, Map<String, Integer> affinity) {
        List<Condition> out = new ArrayList<>();
        if (chapter.requires == null) return out;
        for (Map.Entry<String, Integer> entry : chapter.requires.entrySet()) {
            if (entry.getKey() == null || entry.getKey().isBlank() || entry.getValue() == null) continue;
            out.add(new Condition(entry.getKey(), entry.getValue(), affinity.getOrDefault(entry.getKey(), 0)));
        }
        return out;
    }

    /** A one-pass mask also withholds standalone name components without rewriting its own marker. */
    private static String redactStoryName(String text, Persona persona) {
        if (text == null || persona == null) return "";
        List<String> forms = new ArrayList<>();
        for (String form : new String[]{persona.realName, persona.realNameKana}) {
            if (form == null || form.isBlank()) continue;
            forms.add(form.strip());
            for (String part : form.strip().split("[·・•\\s]+")) {
                if (!part.isBlank()) forms.add(part);
            }
        }
        String alternatives = forms.stream().distinct()
                .sorted(java.util.Comparator.comparingInt(String::length).reversed())
                .map(java.util.regex.Pattern::quote).collect(java.util.stream.Collectors.joining("|"));
        if (alternatives.isEmpty()) return text;
        return java.util.regex.Pattern.compile(alternatives,
                        java.util.regex.Pattern.CASE_INSENSITIVE | java.util.regex.Pattern.UNICODE_CASE)
                .matcher(text).replaceAll(java.util.regex.Matcher.quoteReplacement("[private name]"));
    }

    /** Manual reading is eligible only for a real, already-unlocked unread chapter. */
    public static boolean canMarkRead(CompanionState state, String chapterId) {
        return canMarkRead(state, chapterId, state == null ? null : PersonaRegistry.all().get(state.personaId()));
    }

    public static boolean canMarkRead(CompanionState state, String chapterId, Persona persona) {
        return state != null && persona != null && state.personaId().equals(persona.id)
                && chapterId != null && !chapterId.isBlank()
                && persona.backstory != null && persona.backstory.chapters != null
                && persona.backstory.chapters.stream().anyMatch(chapter -> chapter != null && chapterId.equals(chapter.id))
                && state.storyProgress().isUnlocked(state.personaId(), chapterId)
                && !state.storyProgress().isRead(state.personaId(), chapterId);
    }

    /** Validates a chapter id against the selected persona before any reader action. */
    public static boolean chapterExists(CompanionState state, String chapterId) {
        if (state == null || chapterId == null || chapterId.isBlank()) return false;
        Persona persona = PersonaRegistry.all().get(state.personaId());
        if (persona == null || persona.backstory == null || persona.backstory.chapters == null) return false;
        for (Persona.Chapter chapter : persona.backstory.chapters)
            if (chapter != null && chapterId.equals(chapter.id)) return true;
        return false;
    }

    /** A contents row the reader may open: the prologue or a real chapter of the bound persona. */
    public static boolean selectable(CompanionState state, String chapterId) {
        return state != null && (INTRO_ID.equals(chapterId) || chapterExists(state, chapterId));
    }

    public static String clickedChapterId(com.sighs.apricityui.event.Event event) {
        if (event == null || !(event.target instanceof Element element)) return null;
        for (int i = 0; i < 6 && element != null; i++, element = element.parentElement)
            if (element.hasAttribute("data-id")) return element.getAttribute("data-id");
        return null;
    }

    public static String firstUnlockedId(CompanionState state) {
        if (state == null) return null;
        Persona persona = PersonaRegistry.all().get(state.personaId());
        if (persona == null || persona.backstory == null || persona.backstory.chapters == null) return null;
        for (Persona.Chapter chapter : persona.backstory.chapters)
            if (chapter != null && chapter.id != null && state.storyProgress().isUnlocked(persona.id, chapter.id)) return chapter.id;
        return null;
    }

    public static String firstChapterId(CompanionState state) {
        if (state == null) return null;
        Persona persona = PersonaRegistry.all().get(state.personaId());
        if (persona == null || persona.backstory == null || persona.backstory.chapters == null) return null;
        for (Persona.Chapter chapter : persona.backstory.chapters)
            if (chapter != null && chapter.id != null && !chapter.id.isBlank()) return chapter.id;
        return null;
    }

    public static void setReadEnabled(Document document, boolean enabled) {
        Element button = byId(document, READ_BUTTON_ID);
        if (button == null) return;
        if (enabled) button.removeAttribute("disabled"); else button.setAttribute("disabled", "disabled");
    }
}
