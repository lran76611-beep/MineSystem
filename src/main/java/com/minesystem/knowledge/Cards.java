package com.minesystem.knowledge;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Shared card plumbing for the knowledge tools.
 *
 * <p>Cards are written by the model, not laid out from a tool's raw output. The tools
 * gather material; the model decides what the answer actually is and writes it in the
 * card format, through {@link Make}. That division is deliberate: a tool's output is a
 * set of candidates (a search hit list, a registry range), and only the model knows which
 * of them answer the question. Laying the output out mechanically is what produced cards
 * whose body was a search page — candidates, unrelated hits and navigation text included.
 *
 * <p>The one exception is the two tools whose output already <em>is</em> the answer
 * ({@code item_info}, {@code find_recipes}): their cards stay mechanically built, because
 * the content is a fixed set of registry fields and transcribing them cannot go wrong.
 */
@OnlyIn(Dist.CLIENT)
public final class Cards {

    /** Id prefixes, so a card's origin is legible in the library without opening it. */
    static final String PREFIX = "card-";

    /** Bounds on a model-written card, so a runaway reply cannot create a huge one. */
    private static final int MAX_FIELDS = 12;
    private static final int MAX_TITLE_CHARS = 60;
    private static final int MAX_SUMMARY_CHARS = 160;
    private static final int MAX_VALUE_CHARS = 1200;
    private static final int MAX_EXTRA_LABEL_CHARS = 40;
    private static final int MAX_SHOWN_BODY_CHARS = 1400;
    private static final int MAX_LINKED_CARDS = 3;

    private static final java.util.regex.Pattern EXPLICIT_CARD_ID = java.util.regex.Pattern.compile(
            "\\b(card-[a-z0-9]{4,24}-[a-f0-9]{1,8})\\b", java.util.regex.Pattern.CASE_INSENSITIVE);
    private static final java.util.regex.Pattern CARD_CONTEXT_CUE = java.util.regex.Pattern.compile(
            "知识卡|手账|卡片|卡里");
    private static final java.util.regex.Pattern BRACKETED_TITLE = java.util.regex.Pattern.compile(
            "[「《【]([^「」《》【】\\r\\n]{2,70})[」》】]");

    /**
     * Shown for a field the material did not cover.
     *
     * <p>The alternative — leaving the field out — was tried and is worse: a card missing
     * "掉落物" reads as "this mob drops nothing" rather than "we did not find out", and the
     * player has no way to tell which. Writing the gap down keeps the card honest and keeps
     * its shape stable, so two cards of the same kind can be read the same way.
     */
    static final String UNKNOWN = "暂无信息";

    /**
     * The fields a card of each kind must have, in reading order.
     *
     * <p>Fixed per kind rather than free-form sections, because free-form let the model
     * omit whatever it had not found — which is exactly the field the player wanted. The
     * model supplies values by {@code key}; the labels, order and presence come from here.
     *
     * @param kind   stored on the card
     * @param label  named in the tool description, so the model knows which kind to pick
     * @param fields key/label pairs, in order
     */
    enum Subject {
        ITEM("item", "物品", new String[][]{
                {"obtain", "获取方式"}, {"use", "用途"}, {"numbers", "关键数值"}, {"related", "相关物品"}}),
        MOB("mob", "生物", new String[][]{
                {"spawn", "出现地点"}, {"stats", "生命与伤害"}, {"drops", "掉落物"},
                {"combat", "打法"}, {"notes", "注意事项"}}),
        STRUCTURE("structure", "结构", new String[][]{
                {"find", "寻找方式"}, {"inside", "内部内容"}, {"danger", "危险"}, {"loot", "值得拿的"}}),
        EVENT("event", "事件", new String[][]{
                {"trigger", "触发方式"}, {"what", "会发生什么"}, {"outcome", "结果与影响"},
                {"response", "应对方法"}}),
        ENCHANTMENT("enchantment", "附魔", new String[][]{
                {"effect", "效果"}, {"maxLevel", "最高等级"}, {"conflicts", "互斥附魔"},
                {"obtain", "获取方式"}}),
        POTION("potion", "药水与状态效果", new String[][]{
                {"effect", "效果与数值"}, {"duration", "持续时间"}, {"brew", "酿造或获取"},
                {"notes", "注意事项"}}),
        MECHANIC("mechanic", "机制", new String[][]{
                {"what", "是什么"}, {"how", "怎么用"}, {"rules", "规则与限制"}});

        final String kind;
        final String label;
        final String[][] fields;

        /**
         * Words a model reaches for that name one of the kinds above rather than being one.
         *
         * <p>Taken from a real failure: asked how to craft a ritual hammer's scroll, the model
         * sent {@code kind: "recipe"} and the call was refused. Nothing about the request was
         * wrong - a crafting recipe is a mechanic card, and the model's own title said "撰写机制" -
         * so the alias costs nothing and saves a whole round, which on a reasoning model is minutes.
         */
        private static final Map<String, String> ALIASES = Map.of(
                "recipe", "mechanic",
                "crafting", "mechanic",
                "craft", "mechanic");

        Subject(String kind, String label, String[][] fields) {
            this.kind = kind;
            this.label = label;
            this.fields = fields;
        }

        static Subject byKind(String kind) {
            if (kind == null) return null;
            String wanted = kind.trim().toLowerCase(java.util.Locale.ROOT);
            for (Subject subject : values()) {
                if (subject.kind.equals(wanted)) return subject;
            }
            String aliased = ALIASES.get(wanted);
            if (aliased == null) return null;
            for (Subject subject : values()) {
                if (subject.kind.equals(aliased)) return subject;
            }
            return null;
        }
    }

    private Cards() {
    }

    /**
     * Builds, stores and queues a card.
     *
     * @param kind    one of the {@link KnowledgeCard} KIND constants
     * @param title   display title, usually the subject
     * @param summary one-line conclusion
     * @param icon    item id for the icon, or empty
     * @param source  where the facts came from
     * @return the stored card
     */
    public static KnowledgeCard make(String kind, String title, String summary, String icon,
                                     String source, List<KnowledgeCard.Section> sections) {
        return make(kind, title, summary, icon, source, sections, List.of());
    }

    public static KnowledgeCard make(String kind, String title, String summary, String icon,
                                     String source, List<KnowledgeCard.Section> sections, List<String> tags) {
        KnowledgeCard card = new KnowledgeCard();
        card.kind = kind == null || kind.isBlank() ? KnowledgeCard.KIND_ITEM : kind;
        card.title = title == null ? "" : title.trim();
        card.summary = summary == null ? "" : summary.trim();
        card.icon = icon == null ? "" : icon.trim();
        card.source = source == null ? "" : source.trim();
        card.sections = sections == null ? new ArrayList<>() : new ArrayList<>(sections);
        card.tags = tags == null ? new ArrayList<>() : new ArrayList<>(tags);
        CardTags.normalize(card);
        card.createdAt = System.currentTimeMillis();
        // Time-prefixed so the id is unique even for two lookups in the same
        // millisecond, and stays readable in a filename.
        card.id = PREFIX + Long.toString(card.createdAt, 36)
                + "-" + Integer.toHexString(card.title.hashCode() & 0xFFFF);

        // Failure must stop before transcript pointers or success notices can escape.
        if (CardStore.save(card) != card) {
            throw new IllegalStateException("Knowledge card could not be saved; no card was published.");
        }
        CardStore.post(card.id);
        // Also record the pointer in the conversation. Done here rather than by the
        // UI so it happens even when no chat page is open — a card made from a voice
        // exchange or from being addressed in chat is still in the history, and the
        // page renders it the next time it opens.
        try {
            CardStore.recordReference(com.minesystem.AisysMod.getChatStore(), card.id);
        } catch (Throwable t) {
            // A card is still usable this session even if the log write fails.
        }
        // Announced on the chat bar rather than left for the page: a card written from a voice
        // exchange or from a passing question is finished work the player never watched arrive.
        // The HUD notice dock announces new cards itself while it is on screen.
        if (!com.minesystem.client.NoticeFeed.routesToHud("card")
                || com.minesystem.client.NoticeFeed.alsoChat())
            com.minesystem.chat.Notices.send(
                    com.minesystem.chat.Notices.cardCreated(card.id, card.title));
        return card;
    }

    /**
     * Updates an existing card in place, preserving its id and creation timestamp, recording a fresh
     * transcript pointer, and surfacing an update notice to the player. Returns null when {@code id}
     * does not exist in the card library.
     */
    public static KnowledgeCard update(String id, String kind, String title, String summary, String icon,
                                       String source, List<KnowledgeCard.Section> sections, List<String> tags) {
        if (id == null || id.isBlank()) return null;
        KnowledgeCard existing = CardStore.get(id.trim());
        if (existing == null) return null;

        KnowledgeCard updated = new KnowledgeCard();
        updated.id = existing.id;
        updated.kind = kind == null || kind.isBlank() ? existing.kind : kind;
        updated.title = title == null || title.isBlank() ? existing.title : title.trim();
        updated.summary = summary == null ? "" : summary.trim();
        updated.icon = icon == null || icon.isBlank() ? (existing.icon == null ? "" : existing.icon) : icon.trim();
        updated.source = source == null || source.isBlank()
                ? (existing.source == null ? "" : existing.source) : source.trim();
        updated.sections = sections == null ? new ArrayList<>() : new ArrayList<>(sections);
        updated.tags = tags == null ? new ArrayList<>() : new ArrayList<>(tags);
        CardTags.normalize(updated);
        updated.createdAt = existing.createdAt;

        long previousUpdatedAt = existing.updatedAt;
        if (CardStore.save(updated) != updated) {
            throw new IllegalStateException("Knowledge card could not be updated; no card was published.");
        }
        CardStore.post(updated.id);
        try {
            CardStore.recordReference(com.minesystem.AisysMod.getChatStore(), updated.id);
        } catch (Throwable t) {
            // A card is still usable this session even if the log write fails.
        }
        boolean contentChanged = updated.updatedAt != previousUpdatedAt
                || CardStore.readState(updated) != CardStore.ReadState.READ;
        if (!contentChanged) {
            // Content matched verbatim; still mark mentioned so the radial wheel and cards library surface it.
            CardStore.markMentioned(updated.id);
        }
        if (!com.minesystem.client.NoticeFeed.routesToHud("card")
                || com.minesystem.client.NoticeFeed.alsoChat()) {
            com.minesystem.chat.Notices.send(
                    com.minesystem.chat.Notices.cardUpdated(updated.id, updated.title));
        }
        return updated;
    }

    /**
     * Surfaces an existing card to the player across every active surface: marks the card as
     * {@link CardStore.ReadState#MENTIONED} (so the radial wheel badge, HUD notice dock, and cards
     * library highlight and float it to the top), writes a clickable card row in the conversation
     * transcript (Full Chat and Quick Chat), and sends a clickable chat-bar fallback when HUD
     * routing is off.
     */
    public static KnowledgeCard deliverExistingCard(String cardId) {
        if (cardId == null || cardId.isBlank()) return null;
        KnowledgeCard card = CardStore.get(cardId.trim());
        if (card == null) return null;
        deliverExistingCard(card);
        return card;
    }

    public static void deliverExistingCard(KnowledgeCard card) {
        if (card == null || card.id == null || card.id.isBlank()) return;
        CardStore.post(card.id);
        try {
            CardStore.recordReference(com.minesystem.AisysMod.getChatStore(), card.id);
        } catch (Throwable t) {
            // Transcript write failure must not prevent read-state or chat-bar delivery.
        }
        CardStore.markMentioned(card.id);
        if (!com.minesystem.client.NoticeFeed.routesToHud("card")
                || com.minesystem.client.NoticeFeed.alsoChat()) {
            com.minesystem.chat.Notices.send(
                    com.minesystem.chat.Notices.cardShown(card.id, card.title));
        }
    }

    /** Compact structured body returned to the model by {@code show_card} so it can read reused facts. */
    public static String formatBody(KnowledgeCard card) {
        if (card == null) return "";
        StringBuilder sb = new StringBuilder();
        if (card.summary != null && !card.summary.isBlank()) {
            sb.append("摘要：").append(card.summary.strip()).append('\n');
        }
        if (card.tags != null && !card.tags.isEmpty()) {
            sb.append("标签：").append(String.join(", ", card.tags)).append('\n');
        }
        if (card.sections != null) {
            for (KnowledgeCard.Section section : card.sections) {
                if (section == null) continue;
                String heading = section.heading == null ? "" : section.heading.strip();
                if (section.text != null && !section.text.isBlank()) {
                    if (!heading.isEmpty()) sb.append(heading).append("：");
                    sb.append(section.text.strip()).append('\n');
                } else if (section.items != null && !section.items.isEmpty()) {
                    if (!heading.isEmpty()) sb.append(heading).append("：\n");
                    for (String item : section.items) {
                        if (item != null && !item.isBlank()) sb.append("- ").append(item.strip()).append('\n');
                    }
                }
                if (sb.length() >= MAX_SHOWN_BODY_CHARS) break;
            }
        }
        String text = sb.toString().strip();
        return text.length() <= MAX_SHOWN_BODY_CHARS
                ? text : text.substring(0, MAX_SHOWN_BODY_CHARS).strip() + "…";
    }

    /**
     * Resolves existing cards explicitly referenced in prose (by {@code card-...} id, or by an exact /
     * unambiguous bracketed title alongside a card cue like "知识卡/手账/卡片").
     */
    public static List<KnowledgeCard> resolveMentionedCards(String text) {
        if (text == null || text.isBlank()) return List.of();
        java.util.LinkedHashMap<String, KnowledgeCard> found = new java.util.LinkedHashMap<>();
        java.util.regex.Matcher idMatcher = EXPLICIT_CARD_ID.matcher(text);
        while (idMatcher.find()) {
            String id = idMatcher.group(1);
            KnowledgeCard card = CardStore.get(id);
            if (card != null) found.putIfAbsent(card.id, card);
        }
        if (CARD_CONTEXT_CUE.matcher(text).find()) {
            List<KnowledgeCard> all = CardStore.all();
            if (!all.isEmpty()) {
                java.util.regex.Matcher titleMatcher = BRACKETED_TITLE.matcher(text);
                while (titleMatcher.find()) {
                    String candidate = titleMatcher.group(1) == null ? "" : titleMatcher.group(1).strip();
                    KnowledgeCard match = matchCardByTitle(all, candidate);
                    if (match != null) found.putIfAbsent(match.id, match);
                }
            }
        }
        return new ArrayList<>(found.values());
    }

    private static KnowledgeCard matchCardByTitle(List<KnowledgeCard> all, String candidate) {
        if (candidate == null || candidate.isBlank()) return null;
        String needle = candidate.strip().toLowerCase(java.util.Locale.ROOT);
        for (KnowledgeCard card : all) {
            if (card == null || card.title == null) continue;
            if (card.title.strip().equalsIgnoreCase(needle)) return card;
        }
        if (needle.length() < 4) return null;
        KnowledgeCard unique = null;
        for (KnowledgeCard card : all) {
            if (card == null || card.title == null) continue;
            String title = card.title.strip().toLowerCase(java.util.Locale.ROOT);
            if (title.length() < 4) continue;
            if (title.startsWith(needle) || needle.startsWith(title)
                    || (needle.length() >= 5 && title.contains(needle))) {
                if (unique != null) return null; // ambiguous — never guess
                unique = card;
            }
        }
        return unique;
    }

    /**
     * Safety net for spoken replies: if the model verbally mentioned an existing card by title or id
     * without calling {@code show_card}/{@code make_card} for it in this turn, deliver it automatically
     * so the player gets a clickable card instead of having to hunt through the library.
     */
    public static List<KnowledgeCard> surfaceMentionedCards(String text, java.util.Collection<String> alreadyDeliveredIds) {
        List<KnowledgeCard> mentioned = resolveMentionedCards(text);
        if (mentioned.isEmpty()) return List.of();
        java.util.Set<String> seen = new java.util.HashSet<>();
        if (alreadyDeliveredIds != null) {
            for (String id : alreadyDeliveredIds) {
                if (id != null && !id.isBlank()) seen.add(id.strip());
            }
        }
        List<KnowledgeCard> delivered = new ArrayList<>();
        for (KnowledgeCard card : mentioned) {
            if (card == null || card.id == null || !seen.add(card.id)) continue;
            deliverExistingCard(card);
            delivered.add(card);
            if (delivered.size() >= MAX_LINKED_CARDS) break;
        }
        return delivered;
    }

    /**
     * Resolves clickable cards attached to a task or goal: explicit stored ids first, then exact/unambiguous
     * card titles mentioned in text fields (e.g. "详见知识卡「…」"), deduplicated and capped.
     */
    public static List<KnowledgeCard> resolveLinkedCards(java.util.Collection<String> explicitIds, String... textSources) {
        java.util.LinkedHashMap<String, KnowledgeCard> out = new java.util.LinkedHashMap<>();
        if (explicitIds != null) {
            for (String id : explicitIds) {
                if (id == null || id.isBlank()) continue;
                KnowledgeCard card = CardStore.get(id.strip());
                if (card != null) out.putIfAbsent(card.id, card);
                if (out.size() >= MAX_LINKED_CARDS) return new ArrayList<>(out.values());
            }
        }
        if (textSources != null) {
            for (String text : textSources) {
                if (text == null || text.isBlank()) continue;
                for (KnowledgeCard card : resolveMentionedCards(text)) {
                    out.putIfAbsent(card.id, card);
                    if (out.size() >= MAX_LINKED_CARDS) return new ArrayList<>(out.values());
                }
            }
        }
        return new ArrayList<>(out.values());
    }

    /**
     * The {@code as_card} argument for the tools whose output is already the answer
     * ({@code item_info}, {@code find_recipes}).
     *
     * <p>Their cards are laid out mechanically, because the content is a fixed set of
     * registry fields and transcribing them cannot invent anything. Search-type tools do
     * NOT offer this — they return candidates, not an answer, and the model must curate
     * those through {@link Make}. See {@link #addSourceProperty}.
     */
    public static void addAsCardProperty(JsonObject props) {
        JsonObject asCard = new JsonObject();
        asCard.addProperty("type", "boolean");
        asCard.addProperty("description", "Set true to also show these facts as a card (reply then gives conclusion only).");
        props.add("as_card", asCard);
    }

    /**
     * The {@code as_card} argument for search-type tools, where a card must be curated.
     *
     * <p>Opting in does not build a card — it says the model intends to write one, and the
     * tool replies with what that requires: the material to draw on, and the requirement
     * that every line be traceable to it. The model then calls {@link Make}. Laying the
     * search output out directly is what produced cards whose body was a result list.
     */
    public static void addSourceProperty(JsonObject props) {
        JsonObject asCard = new JsonObject();
        asCard.addProperty("type", "boolean");
        asCard.addProperty("description", "Set true if you intend to curate a card via make_card.");
        props.add("as_card", asCard);
    }

    /**
     * The requirement appended when a search-type tool is asked for card material.
     *
     * <p>Stated by the tool rather than only in the system prompt because this is where it
     * binds: a result is in hand and the model is about to write from it. A fact invented
     * here would be stored on a card the player keeps and reads later, so the rule is that
     * a card may contain only what the returned material supports — anything else is a
     * guess wearing the authority of a reference.
     */
    public static String curateNote(int candidateCount) {
        // One line: the full sourcing rules are in make_card's description, which the model reads
        // with every request; this only binds them to the result in hand.
        return "\n" + ReceiptText.t("minesystem.receipt.card.curate", candidateCount, UNKNOWN);
    }

    /** True when the caller asked for a card. */
    public static boolean wantsCard(JsonObject args) {
        try {
            return args != null && args.has("as_card") && !args.get("as_card").isJsonNull()
                    && args.get("as_card").getAsBoolean();
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** One line appended to a tool result so the model knows a card was shown. */
    public static String postedNote(KnowledgeCard card) {
        return "\n" + ReceiptText.t("minesystem.receipt.card.shown", card.id, card.title);
    }

    // ---- tools ------------------------------------------------------------

    /**
     * Writes a knowledge card from content the model supplies.
     *
     * <p>This is the authoring path for anything a tool cannot lay out correctly — above
     * all search results, where the tool has candidates and only the model knows which ones
     * answer the question.
     *
     * <p>The card's shape is not the model's to choose: it names a {@code kind} and fills
     * that kind's fields by key. Every field of the kind ends up on the card, in a fixed
     * order, with {@link #UNKNOWN} standing in for anything the material did not cover. That
     * is the point of the template — a card missing a field reads as a definite absence
     * rather than a gap, and the player cannot tell those apart.
     */
    public static final class Make implements com.minesystem.agent.Tool {
        @Override public String name() {
            return "make_card";
        }

        @Override public String description() {
            StringBuilder sb = new StringBuilder();
            sb.append("知识卡是用户的资料库（换存档也还在，不会被新消息冲走）。写前先 find_cards：有现成卡就 show_card(id) 重发（勿只口头提）；改错传 id 原地更新。\n"
                    + "该写卡的时候：配方/获取/机制/数值/多步流程且后续有用；一句话说不完；用户要求整理；规划时查清了一个目标的完成方法。\n"
                    + "不写卡：闲聊、一句话能答完或无依据内容。\n"
                    + "规则：仅写资料支持的内容，不贴原始输出，不补常识；按 kind 填全字段，缺资料写「").append(UNKNOWN)
                    .append("」，不要省略字段。各 kind 字段：\n");
            for (Subject subject : Subject.values()) {
                sb.append("- ").append(subject.kind).append("（").append(subject.label).append("）：");
                for (int i = 0; i < subject.fields.length; i++) {
                    if (i > 0) sb.append(", ");
                    sb.append(subject.fields[i][0]).append('=').append(subject.fields[i][1]);
                }
                sb.append('\n');
            }
            sb.append("mods 填资料里确认过的模组名（原版写 Minecraft），不要凭装饰图标推断模组；tags 选填主题。\n"
                    + "每条事实显示一行：多条事实时分行写，每行“简称：内容”（带冒号），别写成一段。写了卡后话里只说结论。");
            // Collapsed: the model mirrors the spacing of what it is shown, and a
            // blank line here comes back as a paragraph break in its own reply.
            return sb.toString().replaceAll("\n{2,}", "\n").strip();
        }

        @Override public JsonObject parametersSchema() {
            JsonObject schema = new JsonObject();
            schema.addProperty("type", "object");
            JsonObject props = new JsonObject();

            JsonObject id = new JsonObject();
            id.addProperty("type", "string");
            id.addProperty("description", "Existing id to update.");
            props.add("id", id);

            JsonObject kind = new JsonObject();
            kind.addProperty("type", "string");
            kind.addProperty("description", "item, mob, structure, event, enchantment, potion, or mechanic.");
            props.add("kind", kind);

            JsonObject title = new JsonObject();
            title.addProperty("type", "string");
            title.addProperty("description", "Card title.");
            props.add("title", title);

            JsonObject summary = new JsonObject();
            summary.addProperty("type", "string");
            summary.addProperty("description", "One-line preview.");
            props.add("summary", summary);

            JsonObject icon = new JsonObject();
            icon.addProperty("type", "string");
            icon.addProperty("description", "Verified item id.");
            props.add("icon", icon);

            JsonObject tag = new JsonObject();
            tag.addProperty("type", "string");
            tag.addProperty("maxLength", CardTags.MAX_LENGTH);
            JsonObject mods = itemArray("Confirmed mod names/IDs (Minecraft for vanilla; min 1).", tag);
            mods.addProperty("minItems", 1);
            mods.addProperty("maxItems", 16);
            props.add("mods", mods);
            JsonObject tags = itemArray("Optional grounded topic tags (no mod:/category: prefixes).", tag);
            tags.addProperty("maxItems", 16);
            props.add("tags", tags);

            JsonObject field = new JsonObject();
            field.addProperty("type", "object");
            JsonObject fieldProps = new JsonObject();
            JsonObject key = new JsonObject();
            key.addProperty("type", "string");
            key.addProperty("description", "Field key for this kind.");
            fieldProps.add("key", key);
            JsonObject value = new JsonObject();
            value.addProperty("type", "string");
            value.addProperty("description", "Fact text or \"" + UNKNOWN + "\"; one fact per line.");
            fieldProps.add("value", value);
            field.add("properties", fieldProps);
            props.add("fields", itemArray("Card fields by key.", field));

            schema.add("properties", props);
            JsonArray required = new JsonArray();
            required.add("kind");
            required.add("title");
            required.add("fields");
            required.add("mods");
            schema.add("required", required);
            return schema;
        }

        @Override public String execute(JsonObject args) {
            String title = clip(str(args, "title"), MAX_TITLE_CHARS);
            if (title.isBlank()) return ReceiptText.error("minesystem.receipt.error.required", "title");

            String kindArg = str(args, "kind");
            Subject subject = Subject.byKind(kindArg);
            if (subject == null) {
                StringBuilder names = new StringBuilder();
                for (Subject s : Subject.values()) {
                    if (names.length() > 0) names.append(", ");
                    names.append(s.kind);
                }
                return ReceiptText.error("minesystem.receipt.card.error.kind", names, kindArg);
            }

            List<String> mods = strings(args, "mods");
            if (mods.isEmpty() || mods.size() > 16 || mods.stream().anyMatch(mod ->
                    mod.isBlank() || mod.length() > CardTags.MAX_LENGTH
                            || CardTags.modName(mod).isBlank() || CardTags.modName(mod).equals("unknown"))) {
                return ReceiptText.error("minesystem.receipt.card.error.mods");
            }
            List<KnowledgeCard.Section> sections = buildFields(subject, args);
            String summary = clip(str(args, "summary"), MAX_SUMMARY_CHARS);
            String icon = str(args, "icon").trim();
            List<String> authorTags = CardTags.authorTags(mods, strings(args, "tags"));
            String updateId = str(args, "id");
            if (!updateId.isBlank()) {
                KnowledgeCard updated = Cards.update(updateId, subject.kind, title, summary, icon,
                        "由对话整理", sections, authorTags);
                if (updated == null) return ReceiptText.t("minesystem.receipt.card.none", updateId);
                recordAdvisedCardIcon(updated.icon);
                return ReceiptText.t("minesystem.receipt.card.updated", updated.id, updated.title, subject.label);
            }

            KnowledgeCard card = Cards.make(subject.kind, title, summary, icon,
                    "由对话整理", sections, authorTags);
            recordAdvisedCardIcon(card.icon);
            return ReceiptText.t("minesystem.receipt.card.created", card.id, card.title, subject.label);
        }
    }

    /**
     * Lays the model's values onto the kind's template.
     *
     * <p>Every template field appears, in order, with {@link #UNKNOWN} when the model left it
     * blank. Values the model supplied for keys outside the template are appended rather
     * than dropped — a useful fact the template did not anticipate is better kept than
     * silently lost. Matching accepts either the key or the label, since a model may well
     * answer with the Chinese heading it saw in the description.
     */
    private static List<KnowledgeCard.Section> buildFields(Subject subject, JsonObject args) {
        Map<String, String> supplied = new java.util.HashMap<>();
        List<String[]> extras = new ArrayList<>();
        if (args.has("fields") && args.get("fields").isJsonArray()) {
            for (com.google.gson.JsonElement element : args.getAsJsonArray("fields")) {
                if (element == null || !element.isJsonObject()) continue;
                JsonObject spec = element.getAsJsonObject();
                String key = str(spec, "key");
                String value = str(spec, "value");
                if (key.isBlank() || value.isBlank()) continue;
                supplied.put(key.trim().toLowerCase(java.util.Locale.ROOT), value);
                extras.add(new String[]{key, value});
            }
        }

        List<KnowledgeCard.Section> sections = new ArrayList<>();
        List<String> consumed = new ArrayList<>();
        for (String[] field : subject.fields) {
            String key = field[0];
            String label = field[1];
            consumed.add(key);
            String value = supplied.get(key.toLowerCase(java.util.Locale.ROOT));
            if (value == null) value = supplied.get(label.toLowerCase(java.util.Locale.ROOT));
            sections.add(KnowledgeCard.Section.prose(label,
                    clip(value == null || value.isBlank() ? UNKNOWN : value, MAX_VALUE_CHARS)));
            if (sections.size() >= MAX_FIELDS) break;
        }

        // Anything the model sent that the template did not name.
        for (String[] extra : extras) {
            if (sections.size() >= MAX_FIELDS) break;
            if (consumed.contains(extra[0])) continue;
            String label = clip(extra[0], MAX_EXTRA_LABEL_CHARS);
            if (subjectLabelExists(subject, label)) continue;
            sections.add(KnowledgeCard.Section.prose(label, clip(extra[1], MAX_VALUE_CHARS)));
        }
        return sections;
    }

    /** True when {@code label} is a template label, checked case-insensitively. */
    private static boolean subjectLabelExists(Subject subject, String label) {
        for (String[] field : subject.fields) {
            if (field[1].equalsIgnoreCase(label)) return true;
        }
        return false;
    }

    /** An array-of-objects schema fragment, since two tools need the same shape. */
    private static JsonObject itemArray(String description, JsonObject itemSchema) {
        JsonObject array = new JsonObject();
        array.addProperty("type", "array");
        array.addProperty("description", description);
        array.add("items", itemSchema);
        return array;
    }

    private static List<String> strings(JsonObject obj, String name) {
        List<String> result = new ArrayList<>();
        if (obj == null || !obj.has(name) || !obj.get(name).isJsonArray()) return result;
        for (var value : obj.getAsJsonArray(name)) {
            if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) return List.of();
            result.add(value.getAsString().strip());
        }
        return result;
    }

    private static String str(JsonObject obj, String key) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) return "";
        try {
            return obj.get(key).getAsString().trim();
        } catch (RuntimeException e) {
            return "";
        }
    }

    private static String clip(String value, int max) {
        if (value == null) return "";
        String trimmed = value.trim();
        return trimmed.length() <= max ? trimmed : trimmed.substring(0, max).trim() + "…";
    }

    /** Re-posts an existing card, so the player can see one again without re-asking. */
    public static final class Show implements com.minesystem.agent.Tool {
        @Override public String name() {
            return "show_card";
        }

        @Override public String description() {
            return "Re-deliver an existing knowledge card to the player (puts a clickable card link into chat "
                    + "and surfaces it on the HUD notice dock) and return the card's stored content so you can "
                    + "read and cite it accurately. Always call this whenever reusing an existing card from "
                    + "find_cards instead of only mentioning the card title verbally.";
        }

        @Override public JsonObject parametersSchema() {
            JsonObject schema = new JsonObject();
            schema.addProperty("type", "object");
            JsonObject props = new JsonObject();
            JsonObject id = new JsonObject();
            id.addProperty("type", "string");
            id.addProperty("description", "Card id, as returned by find_cards.");
            props.add("id", id);
            schema.add("properties", props);
            JsonArray required = new JsonArray();
            required.add("id");
            schema.add("required", required);
            return schema;
        }

        @Override public String execute(JsonObject args) {
            String id = args.has("id") && !args.get("id").isJsonNull() ? args.get("id").getAsString().trim() : "";
            if (id.isBlank()) return ReceiptText.error("minesystem.receipt.error.required", "id");

            KnowledgeCard card = CardStore.get(id);
            if (card == null) return ReceiptText.t("minesystem.receipt.card.none", id);
            deliverExistingCard(card);
            recordAdvisedCardIcon(card.icon);
            String receipt = ReceiptText.t("minesystem.receipt.card.shown", card.id, card.title);
            String body = formatBody(card);
            return body.isEmpty() ? receipt : receipt + "\n" + body;
        }
    }

    /** Records a valid item-icon card as advised during an active conversation turn. */
    private static void recordAdvisedCardIcon(String icon) {
        String itemId = com.minesystem.affinity.PublishedAdviceEvidence.normalizeItemId(icon);
        if (itemId == null) return;
        int baseline = 0;
        try {
            Integer counted = KnowledgeSupport.onClientThread(() -> {
                net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
                return mc == null || mc.player == null ? 0 : ItemInfoTool.countInInventory(mc.player, itemId);
            }, 0);
            if (counted != null && counted > 0) baseline = counted;
        } catch (Throwable ignored) {
            // Headless tests without Minecraft runtime simply use baseline 0.
        }
        com.minesystem.affinity.AdvicePublication.itemAdvised(itemId, baseline);
    }

    /** Finds cards already in the library, by keyword. */
    public static final class Find implements com.minesystem.agent.Tool {
        @Override public String name() {
            return "find_cards";
        }

        @Override public String description() {
            return "Search the knowledge cards you have already made. Returns ids and titles. "
                    + "Use it before show_card, or to check whether you have already looked something up.";
        }

        @Override public JsonObject parametersSchema() {
            JsonObject schema = new JsonObject();
            schema.addProperty("type", "object");
            JsonObject props = new JsonObject();
            JsonObject query = new JsonObject();
            query.addProperty("type", "string");
            query.addProperty("description", "Keyword to match against card titles, bodies and tags. "
                    + "Empty lists the most recent cards.");
            props.add("query", query);
            schema.add("properties", props);
            schema.add("required", new JsonArray());
            return schema;
        }

        @Override public String execute(JsonObject args) {
            String query = args.has("query") && !args.get("query").isJsonNull()
                    ? args.get("query").getAsString() : "";
            List<KnowledgeCard> found = CardStore.search(query);
            if (found.isEmpty()) {
                return query.isBlank()
                        ? "No cards yet."
                        : "No card matches '" + query + "'.";
            }
            StringBuilder sb = new StringBuilder();
            sb.append(found.size()).append(" card(s):");
            int shown = 0;
            for (KnowledgeCard card : found) {
                if (shown++ >= 20) break;   // ids are for referencing, not for dumping
                sb.append("\n  ").append(card.id).append(" — ").append(card.title);
                sb.append(" [").append(String.join(", ", card.tags)).append(']');
                if (card.summary != null && !card.summary.isBlank()) {
                    sb.append("（").append(card.summary).append("）");
                }
            }
            return sb.toString();
        }
    }

    /** The library as id -> title, for callers that want a map rather than a tool. */
    public static Map<String, String> index() {
        return CardStore.index();
    }
}
