package com.minesystem.agent;

import com.mojang.logging.LogUtils;
import org.slf4j.Logger;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Progressive-disclosure action guides ("skills") stored as editable Markdown files under
 * {@code config/minesystem/skills/*.md}.
 *
 * <p>On first run, built-in skills are seeded without overwriting existing user edits.
 * On-demand skills appear as a tiny catalog in the stable system prompt and are fetched via
 * {@link SkillTool} ({@code load_skill}) only when needed; scene skills (such as
 * {@code proactive_chat}) are auto-injected by code for their specific turn type.
 *
 * <p>Changes made to {@code skills/*.md} on disk hot-reload automatically without restarting
 * the client.
 */
public final class SkillStore {

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final String SKILLS_REL = "minesystem/skills";
    private static final long RELOAD_CHECK_INTERVAL_MS = 2000L;

    public static final String MODE_ON_DEMAND = "on_demand";
    public static final String MODE_SCENE_PROACTIVE = "scene_proactive";
    public static final String MODE_DISABLED = "disabled";

    public static final String ID_CRAFTING_LOOKUP = "crafting_lookup";
    public static final String ID_MOD_CONCEPT_LOOKUP = "mod_concept_lookup";
    public static final String ID_GOAL_AND_QUEST_OPS = "goal_and_quest_ops";
    public static final String ID_PROACTIVE_CHAT = "proactive_chat";

    public record Skill(String id, String summary, String trigger, String body, String mode) {
        public boolean isOnDemand() {
            return MODE_ON_DEMAND.equals(mode) && !body.isBlank();
        }

        public boolean isProactiveScene() {
            return MODE_SCENE_PROACTIVE.equals(mode) && !body.isBlank();
        }
    }

    private static final List<String> BUILTIN_ORDER = List.of(
            ID_CRAFTING_LOOKUP,
            ID_MOD_CONCEPT_LOOKUP,
            ID_GOAL_AND_QUEST_OPS,
            ID_PROACTIVE_CHAT
    );

    private static final Map<String, String> BUILTIN_MARKDOWN = createBuiltins();

    private static volatile File skillsDir;
    private static volatile Map<String, Skill> cached = parseBuiltins();
    private static volatile String lastSignature = "";
    private static volatile long lastCheckedAt = 0L;

    private SkillStore() {
    }

    /** Seeds missing built-in skills into {@code <configDir>/minesystem/skills/} and loads all skills. */
    public static synchronized int load(File configDir) {
        if (configDir == null) {
            skillsDir = null;
            cached = parseBuiltins();
            lastSignature = "";
            lastCheckedAt = System.currentTimeMillis();
            return 0;
        }
        File dir = new File(configDir, SKILLS_REL);
        skillsDir = dir;
        int seeded = seedMissing(dir);
        reloadNow();
        return seeded;
    }

    /** Resets to in-memory built-in defaults (useful in unit tests). */
    public static synchronized void resetToBuiltins() {
        skillsDir = null;
        cached = parseBuiltins();
        lastSignature = "";
        lastCheckedAt = 0L;
    }

    /** Forces an immediate re-scan of the active skills directory. */
    public static synchronized void reloadNow() {
        File dir = skillsDir;
        if (dir == null || !dir.isDirectory()) {
            cached = parseBuiltins();
            lastSignature = "";
            lastCheckedAt = System.currentTimeMillis();
            return;
        }
        Map<String, Skill> loaded = readDirectory(dir);
        cached = loaded;
        lastSignature = directorySignature(dir);
        lastCheckedAt = System.currentTimeMillis();
    }

    private static Map<String, Skill> activeMap() {
        File dir = skillsDir;
        if (dir == null) return cached;
        long now = System.currentTimeMillis();
        if (now - lastCheckedAt < RELOAD_CHECK_INTERVAL_MS) return cached;
        synchronized (SkillStore.class) {
            if (skillsDir == null) return cached;
            long again = System.currentTimeMillis();
            if (again - lastCheckedAt < RELOAD_CHECK_INTERVAL_MS) return cached;
            lastCheckedAt = again;
            String sig = directorySignature(skillsDir);
            if (!sig.equals(lastSignature)) {
                cached = readDirectory(skillsDir);
                lastSignature = sig;
                LOGGER.info("[minesystem] hot-reloaded {} skill(s) from {}", cached.size(), skillsDir);
            }
            return cached;
        }
    }

    /** Returns every currently loaded on-demand skill in stable order (built-ins first, custom sorted). */
    public static List<Skill> onDemandSkills() {
        List<Skill> out = new ArrayList<>();
        for (Skill skill : activeMap().values()) {
            if (skill.isOnDemand()) out.add(skill);
        }
        return out;
    }

    /** Returns the ids of all on-demand skills, used to populate {@code load_skill}'s enum. */
    public static List<String> onDemandIds() {
        List<String> ids = new ArrayList<>();
        for (Skill skill : onDemandSkills()) ids.add(skill.id());
        return ids;
    }

    /** Looks up a skill by exact or case-insensitive id (null if unknown or disabled). */
    public static Skill get(String id) {
        if (id == null || id.isBlank()) return null;
        String wanted = id.trim().toLowerCase(Locale.ROOT);
        Skill hit = activeMap().get(wanted);
        if (hit == null || MODE_DISABLED.equals(hit.mode()) || hit.body().isBlank()) return null;
        return hit;
    }

    /** Compact catalog block appended to the stable system prompt, or empty if no on-demand skills exist. */
    public static String catalogSection() {
        List<Skill> skills = onDemandSkills();
        if (skills.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        sb.append("\n# 按需行动指南（load_skill）\n");
        sb.append("多步查证或复杂操作先调 load_skill(name) 读指南，闲聊不调：\n");
        for (Skill skill : skills) {
            sb.append("- ").append(skill.id()).append("：").append(skill.trigger()).append('\n');
        }
        return sb.toString();
    }

    /** Combined body of active proactive scene skill(s), or empty if disabled/empty. */
    public static String proactiveGuide() {
        StringBuilder sb = new StringBuilder();
        for (Skill skill : activeMap().values()) {
            if (!skill.isProactiveScene()) continue;
            if (!sb.isEmpty()) sb.append("\n\n");
            sb.append(skill.body().strip());
        }
        return sb.toString();
    }

    /** Writes any missing built-in skill markdown files; never overwrites an existing file. */
    static int seedMissing(File dir) {
        if (dir == null) return 0;
        if (!dir.exists() && !dir.mkdirs()) {
            LOGGER.warn("[minesystem] cannot create skills folder {}", dir);
            return 0;
        }
        int written = 0;
        for (String id : BUILTIN_ORDER) {
            File file = new File(dir, id + ".md");
            if (file.isFile()) continue;
            try {
                Files.writeString(file.toPath(), BUILTIN_MARKDOWN.get(id), StandardCharsets.UTF_8);
                written++;
            } catch (Exception e) {
                LOGGER.warn("[minesystem] failed to seed skill {}: {}", id, e.toString());
            }
        }
        return written;
    }

    private static Map<String, Skill> readDirectory(File dir) {
        Map<String, Skill> parsed = new LinkedHashMap<>();
        File[] files = dir.listFiles((d, name) -> name.toLowerCase(Locale.ROOT).endsWith(".md"));
        if (files == null || files.length == 0) return parsed;
        Arrays.sort(files, Comparator
                .comparingInt((File f) -> builtinRank(stem(f.getName())))
                .thenComparing(f -> f.getName().toLowerCase(Locale.ROOT)));
        for (File file : files) {
            if (!file.isFile()) continue;
            try {
                String raw = Files.readString(file.toPath(), StandardCharsets.UTF_8);
                Skill skill = parseMarkdown(stem(file.getName()), raw);
                if (skill != null && !skill.id().isBlank()) {
                    parsed.put(skill.id(), skill);
                }
            } catch (Exception e) {
                LOGGER.warn("[minesystem] failed to read skill {}: {}", file.getName(), e.toString());
            }
        }
        return parsed;
    }

    private static int builtinRank(String stem) {
        int idx = BUILTIN_ORDER.indexOf(stem.toLowerCase(Locale.ROOT));
        return idx >= 0 ? idx : Integer.MAX_VALUE;
    }

    private static String stem(String filename) {
        int dot = filename.lastIndexOf('.');
        String base = dot > 0 ? filename.substring(0, dot) : filename;
        return base.trim().toLowerCase(Locale.ROOT);
    }

    private static String directorySignature(File dir) {
        File[] files = dir.listFiles((d, name) -> name.toLowerCase(Locale.ROOT).endsWith(".md"));
        if (files == null || files.length == 0) return "";
        Arrays.sort(files, Comparator.comparing(f -> f.getName().toLowerCase(Locale.ROOT)));
        StringBuilder sb = new StringBuilder();
        for (File f : files) {
            sb.append(f.getName()).append(':').append(f.length()).append(':').append(f.lastModified()).append(';');
        }
        return sb.toString();
    }

    /** Parses optional YAML-style frontmatter + Markdown body into a Skill. */
    static Skill parseMarkdown(String fallbackId, String raw) {
        if (raw == null) return null;
        String text = raw.replace("\r\n", "\n").replace('\r', '\n');
        if (text.startsWith("\uFEFF")) text = text.substring(1);

        String id = fallbackId == null ? "" : fallbackId.trim().toLowerCase(Locale.ROOT);
        String summary = "";
        String trigger = "";
        String mode = MODE_ON_DEMAND;
        String body = text.strip();

        if (text.startsWith("---\n")) {
            int end = text.indexOf("\n---", 4);
            if (end >= 0) {
                String header = text.substring(4, end);
                int bodyStart = end + 4;
                if (bodyStart < text.length() && text.charAt(bodyStart) == '\n') bodyStart++;
                body = text.substring(bodyStart).strip();
                for (String line : header.split("\n")) {
                    int colon = line.indexOf(':');
                    if (colon <= 0) continue;
                    String key = line.substring(0, colon).trim().toLowerCase(Locale.ROOT);
                    String value = stripQuotes(line.substring(colon + 1).trim());
                    switch (key) {
                        case "id", "name" -> { if (!value.isBlank()) id = value.toLowerCase(Locale.ROOT); }
                        case "summary", "title" -> summary = value;
                        case "trigger", "description" -> trigger = value;
                        case "mode" -> {
                            String normalized = value.toLowerCase(Locale.ROOT);
                            if (MODE_ON_DEMAND.equals(normalized) || MODE_SCENE_PROACTIVE.equals(normalized)
                                    || MODE_DISABLED.equals(normalized)) {
                                mode = normalized;
                            }
                        }
                        default -> { }
                    }
                }
            }
        }
        if (id.isBlank()) return null;
        if (summary.isBlank()) summary = firstHeading(body, id);
        if (trigger.isBlank()) trigger = summary;
        return new Skill(id, summary, trigger, body, mode);
    }

    private static String stripQuotes(String value) {
        if (value.length() >= 2
                && ((value.startsWith("\"") && value.endsWith("\""))
                || (value.startsWith("'") && value.endsWith("'")))) {
            return value.substring(1, value.length() - 1).trim();
        }
        return value;
    }

    private static String firstHeading(String body, String fallback) {
        for (String line : body.split("\n")) {
            String trimmed = line.strip();
            if (trimmed.startsWith("#")) {
                String title = trimmed.replaceFirst("^#+\\s*", "").strip();
                if (!title.isBlank()) return title;
            }
        }
        return fallback;
    }

    private static Map<String, Skill> parseBuiltins() {
        Map<String, Skill> map = new LinkedHashMap<>();
        for (String id : BUILTIN_ORDER) {
            Skill skill = parseMarkdown(id, BUILTIN_MARKDOWN.get(id));
            if (skill != null) map.put(skill.id(), skill);
        }
        return map;
    }

    public static Path skillsPath() {
        return skillsDir == null ? null : skillsDir.toPath();
    }

    private static Map<String, String> createBuiltins() {
        Map<String, String> map = new LinkedHashMap<>();
        map.put(ID_CRAFTING_LOOKUP, """
                ---
                id: crafting_lookup
                summary: 合成与加工路线查证
                trigger: 查合成、加工机器、子原料链、配方异常或背包材料够不够
                mode: on_demand
                ---
                # 合成与加工路线查证指南
                ## 一、查证顺序
                1. **先认物再查方**：物品名不清或可能是魔改物品时，先调 `item_info`（必要时加 `keys: ["shift"]` 看模组 tooltip 写明的获取/用途提示）；需要判断材料够不够时顺手调 `list_inventory`。
                2. **两步分层查 `find_recipes`**：先调 `find_recipes(output=物品)`。若返回「合成方式目录 + 可用方块」，挑玩家当前阶段能用的 1～2 种方式，再传 `category` 展开配方；若某条配方行尾带 `*`（槽位不全）或概率/条件存疑，再用 `category + recipe_index + detail=true` 精查单条。
                3. **只追背包缺少的子原料**：背包已有的中间产物不必再追；遇到 `#标签` 或多选一材料时如实告知可选范围。注意「材料齐」只核对了物品数量，**流体、能量/应力、热源与多方块机器条件**需单独核实或提醒。
                4. **处理盲区**：`find_recipes` 查不到不等于游戏里不存在（如多方块仪式、世界交互、生物掉落、特殊脚本）；先看 `item_info(keys=["shift"])`，再查 `mcmod_query` / `wiki_query` 找机制线索。

                ## 二、结果如何看待（证据优先级）
                - **`find_recipes` + `item_info`（游戏内实机数据）＝最高权威**：魔改整合包中，一切合成原料、产物数量、可用机器方块以实机查询为准。即使任务说明或执行计划里提到了某个物品，只要本对话和已核实配方里没给出它的实际配方，仍须先调 `find_recipes`，绝不按原版配方直答。
                - **`mcmod_query` / `wiki_query`（百科）＝机制与搭建线索**：用来了解机器怎么搭、热源/应力/仪式怎么触发；若百科配方与 `find_recipes` 冲突，一律听游戏的，并直接告诉玩家整合包改过配方。

                ## 三、回复与建卡
                - 涉及多步加工链或之后还会查的内容，先 `find_cards`：有准确现成卡则必须调 `show_card(id=...)` 推给用户（不要只口头提卡名），旧卡有错漏则传 `id` 给 `make_card` 原地更新，无现成再 `make_card` 存档；话里只说结论与还缺的材料。
                """);

        map.put(ID_MOD_CONCEPT_LOOKUP, """
                ---
                id: mod_concept_lookup
                summary: 模组附魔、药水与机制概念查证
                trigger: 查模组附魔、药水/效果、生物、结构、词条或模组机制
                mode: on_demand
                ---
                # 模组概念查证指南（附魔 / 药水 / 生物 / 机制）
                ## 一、查证顺序（不要一上来盲搜百科）
                1. **先在游戏内定模组与读原文**：涉及附魔书、药水、装备、方块或物品时，先调 `item_info`（善用 `keys: ["shift"]`、`["ctrl"]` 读隐藏说明）或 `list_items(search=...)` 确认**真实模组名与游戏内 tooltip**；不确定整合包装了哪个模组先查 `pack_info`。
                2. **按来源选百科**：
                   - 原版附魔、药水、生物与机制 → 优先 `wiki_query`。
                   - 模组概念 → 优先 `mcmod_query`，**严格走最窄路径**：`mod=<模组名>` 查内容分类 → `mod + type` 查条目列表 → **`page=<id>` 读条目正文**；`search=` 仅在确认不了模组归属时兜底。
                3. **列表不是正文**：搜索结果和分类列表只有标题，**绝不能只看标题就作答**，必须调 `page=<id>` 读正文（长页按 `offset` 翻页）。
                4. **顺手核对获取方式**：若概念涉及具体物品/附魔书/药水的获取或合成，补调 `find_recipes` 确认整合包是否有魔改。

                ## 二、三类结果如何看待（交叉校准）
                - **`item_info` / `list_items`**：决定游戏里真实存在的名称、模组归属、标签与当前版本的 tooltip 说明。
                - **`find_recipes`**：决定当前整合包里实际的合成、酿造或加工路线。
                - **`mcmod_query` / `wiki_query`**：解释机制原理、触发条件、冲突限制与数值公式；魔改整合包可能改过配置或数值，不确定时注明「按百科通常如此，具体数值以游戏内实测为准」。查不到就坦承没查到，绝不用原版常识脑补模组机制。

                ## 三、回复与建卡
                - 查清的复杂附魔/药水/生物/机制，先 `find_cards`：有准确现成卡则必须调 `show_card(id=...)` 推给用户（不要只口头提卡名），旧卡有错漏或实机核对有出入则传 `id` 给 `make_card` 原地更新，无现成再用对应模板 `make_card`（缺资料的字段写「暂无信息」，不要编）。
                """);

        map.put(ID_GOAL_AND_QUEST_OPS, """
                ---
                id: goal_and_quest_ops
                summary: 目标路线与任务调整操作
                trigger: 查整包路线、重拉后台任务规划、放弃/更换当前任务或核对 FTB 条件奖励
                mode: on_demand
                ---
                # 目标路线与任务调整指南
                1. **查看整包发展路线**：先调 `pack_route(action="read")`（可传 `chapter` 查单章）。若尚无有效路线、未暂停且 `analysis_running=false`，调一次 `pack_route(action="begin")` 启动后台分析并告知玩家稍候，不要轮询；玩家要求暂缓时用 `pause`（传 `read` 返回的 `revision`），仅明确要求恢复时才 `resume`。
                2. **用户要新任务 / 反馈没出任务（优先重拉后台规划）**：当玩家说“没有新任务”“给我安排下一步”或后台规划没产出任务时，优先调 `pack_route(action="plan")` 重新拉起后台规划轮（由后台统一核对本包配方并排满后续阶段），简短告诉玩家正在后台重新规划、稍候会自动更新即可，**不要在主对话轮自己翻全包目标或手建引导任务**。
                3. **放弃/跳过/换掉当前追踪任务（本轮一次办完）**：
                   - 先 `query_quests` 找到当前追踪任务，取 `id` 和 `task_token`；
                   - 调 `abandon_quest` 放弃本人创建的自定义引导任务（会自动释放其目标并标记为用户已跳过）；
                   - 放弃后优先调 `pack_route(action="plan")` 重新拉起后台规划轮安排下一阶段（仅当玩家明确指定具体目标与步骤时，才用 `query_goals` + `goal_guidance(action="save")` + `create_quest` 在主对话手建）；
                   - 最后简短告知玩家已放弃旧任务并正在重新规划。若玩家只是抱怨、没要求换任务，先询问不要擅自放弃。
                4. **核对 FTB 任务与奖励**：查目标详情用 `query_goals(goal_id=...)`；FTB 勾选动作必须用详情里的原始 `ftb_task` ID，整项 FTB 任务可绑定 `ftb_quest`。任务完成不等于 FTB 目标完成，FTB 完成状态与领奖均以游戏内 FTB 任务书为准。
                """);

        map.put(ID_PROACTIVE_CHAT, """
                ---
                id: proactive_chat
                summary: 主动聊天观察与找话题指南
                trigger: 系统在普通主动聊天回合自动注入
                mode: scene_proactive
                ---
                # 主动聊天行动指南（先观察，再自然找话题）
                1. **先看已给的当轮处境**：先读 `## 现在`（时间/天气/群系/血食/手持）、`## 最近的活动`（近半小时真正在忙什么）、`## 你记下的事` 与 `## 目标与任务`（含当前追踪任务与待领奖）。
                2. **按需补看 1 轮本地信息（可选，最多 1 轮）**：如果玩家手里拿着你不确定作用的模组物品、你想看看背包里刚收获了什么、或想确认当前追踪任务卡在哪一步，可先调用 1 次本地只读工具（仅限 `item_info`、`list_inventory`、`query_quests`、`player_status`），拿到结果后下一轮再用 `speak` 说话。**已有足够信息时直接 `speak`，禁止调用百科或任何修改类工具。**
                3. **挑一个具体切入点（优先级）**：
                   - ① **眼下变化/强事件**：刚死亡、低血低饱食、进新维度/新群系、连续很久专注同一件事（挖矿/盖房/打怪）；
                   - ② **细节吐槽或好奇**：手持的陌生物品、刚入手的稀有东西、当前任务卡住或刚推进、雨夜/入夜氛围；
                   - ③ **轻松陪伴**：久未对话或玩家在闲逛发呆时，顺着上次话题或眼前景色随口说一两句。
                4. **严格避坑**：不念属性面板数值（如“血量20、饱食度18、坐标X=…”），不把多件无关事实拼成汇报，不把闲逛强行拉回催任务。只挑一件事，用当前人格口吻自然说一两句。
                """);
        return map;
    }
}
