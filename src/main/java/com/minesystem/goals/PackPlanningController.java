package com.minesystem.goals;

import com.minesystem.AisysMod;
import com.minesystem.agent.AgentLoop;
import com.minesystem.chat.ModTag;
import com.minesystem.state.CompanionState;
import com.minesystem.tasks.Quest;
import com.minesystem.tasks.QuestStore;
import com.google.gson.JsonObject;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;

/** Hands a private summary back to a separately authorized main-conversation planning event. */
@OnlyIn(Dist.CLIENT)
public final class PackPlanningController {
    private PackPlanningController() {}
    /**
     * Step four's create_quest constraints, written once: a continuation publishes the same kind of task as a
     * full planning run, so the two rule sets must not drift apart.
     */
    static final String QUEST_STEP_RULES = "- 每一步都必须是游戏能自动检测的类型：collect、place、kill、visit、advancement、xp、ftb_task、ftb_quest。"
            + "要合成或熔炼才有的物品也写成 collect：系统只看背包里有没有。"
            + "阅读任务书、了解机制、去看看这类没法检测的事不写成步骤（用户做完也勾不上），需要时写进任务说明。\n"
            + "- 步骤要精炼有分量，严禁把原版基础常识（如原木拆木板、木板拆木棍、圆石做熔炉这类几秒钟的中间小步）拆成琐碎步骤！"
            + "直接写这一小段真正关键的阶段产物/机器/核心材料和必要的 ftb_task / ftb_quest 确认（每个任务通常控制在 2～6 个关键步骤，步骤顺序按实际推进排列）。"
            + "步骤写游戏内物品 ID 和数量；多方块或成套建造材料（如焦炉砖块 25 块）按实际成型数量填 amount，绝不敷衍填 1；所有 consume 都为 false；不设 reward/rewards（可以用 reward_tier 按积分档位给分）。\n"
            + "- 节点要在 FTB 任务书里点击确认（简报或详情会写出 ftb_task 原始 ID）时：这一步用 ftb_task（amount=1，consume=false），"
            + "放在确认之前需要做的准备后面。跨节点合并阶段任务时，可以直接绑定同目标集下多个节点各自的 ftb_task / ftb_quest 原始 ID，服务端会逐条独立核验。\n"
            + "- 这一段里每个勾选节点（包括「挖矿」「连锁挖矿」这类）都要有自己单独的 ftb_task 步骤，任务 ID 取自简报或 query_goals 详情，"
            + "放在它所依赖的准备之后；不要把勾选折进别的步骤的说明里。对【可顺手勾选领奖的节点】分级处理：背包、护目镜、探矿仪、实用工具等高价值开荒增益优先作为 1～2 条附带 ftb_task 步骤并入本段任务并在 desc 写明章节名与奖品；普通材料/经验/小市场/支线勾选则不塞进主任务步骤，改写进 goal_guidance 的 quick_claim_note 由角色播报顺口提醒。\n"
            + "- 只依据工具的真实回执，不把失败说成成功；不完成、领奖、放弃或删除任何任务。";
    /**
     * The planning request's own rules (docs/DESIGN_PLANNING_BRIEF.md, section C). The follow-up used to
     * run as an ordinary conversation turn - her whole persona, the chat so far and a long instruction -
     * and walk every read itself, a dozen rounds each carrying the 12,000-character route. Now the reads
     * are done in code beforehand ({@link PlanningBrief}), the request carries no persona and no chat, and
     * the model is left with the judgements: which goal, what plan, whether a card, the first task, and
     * whether to track it. She tells the player afterwards, in her own voice, in a separate turn.
     */
    public static final String PLANNING_RULES = "你是整合包发展路线的规划助手，在后台替 Minecraft 中的系统给用户安排下一步。"
            + "你不直接和用户说话：只需通过工具写入目标、执行计划和引导任务，写入完成后系统会自动收尾，由角色用自己的口吻告诉用户。\n"
            + "这次请求里的【规划简报】是系统数据，不是用户说的话；系统提示末尾是整份整合包路线，用来认章节、判断方向。"
            + "前面可能有以往几次规划的过程，供参考；背包、任务、进度以最新一份【规划简报】为准，旧简报里的已过时。\n"
            + "像一个熟悉这个整合包的老手那样判断：一次规划只管眼下的一小段，不规划整包，也不复述整包路线。\n"
            + "\n## 你要交付的\n"
            + "1. 执行计划：goal_guidance(action=save, goal_id, route_summary)，给角色以后参考，尽量精炼在 220 字以内（硬上限 600 字以内）。\n"
            + "2. 引导任务：create_quest，用户照着就能做的几个具体步骤（任务 desc ≤ 40 字、每步 desc ≤ 25 字）。\n"
            + "3. 知识卡：复杂多步魔改链再写成一张卡（见第三步），不要与执行计划、步骤说明重复大段写同一条配方。\n"
            + "写入工具（pack_route select、goal_guidance save、create_quest）调用成功后系统会自动收尾并播报，绝不要只输出文字或手写交接说明来代替调用工具。\n"
            + "\n## 按四步做，顺序不能乱\n"
            + "简报【进度】里已经有当前目标时，第一、二步已经做完：目标不能更换，也不要再调用 select，从第三步开始。\n"
            + "\n### 一、认章节\n"
            + "- 看【各章进度】和整包路线，确定用户现在处在哪个阶段、哪一章。\n"
            + "- 简报里有【首轮路线导航】（当前阶段、主线关键点与【开局指引】）时，先读它来对齐本阶段主线骨干，不要偏离主线去挑零碎支线。\n"
            + "- 通常是最近打过勾的主线章节。教程章节里的勾是用户顺手翻说明页留下的，不代表进度。\n"
            + "- 简报里有用户说过的意愿时，以用户的意图为准。\n"
            + "\n### 二、按解锁状况确定下一步\n"
            + "- 在这一章里找“可做”的节点：前置都已完成、自己还没完成。已解锁就说明前置已完成，不用再核对。\n"
            + "- 简报里的【解锁路径】已按完成顺序列出本章节点的可做/被挡状态、缺的前置和完成后解锁的节点：核对前置不用再调用 query_goals，只有要读任务详情时才查。\n"
            + "- 优先选推进【首轮路线导航】主线的节点：路线主线上的，或者完成后能解锁这一章更多节点的。顺路的支线可以在计划里提一句，不作为目标。\n"
            + "- 简报里标了“可选”的节点（任务书里的 optional）不作为目标：除非用户明确要求，或这一章已没有别的可做节点；可以在计划里当作顺手的支线提一句。\n"
            + "- 简报里标了“用户已跳过”的节点是用户放弃过的，不要再选它作为目标，除非用户明确要求；选别的可做节点。\n"
            + "- 纯文字、不在这次规划链上的说明页不是目标。但这一段里需要在任务书勾选的节点（如「挖矿」）不是说明页：每个都要有自己的 ftb_task 步骤，不能只提醒用户去勾。\n"
            + "- 简报带有【可顺手勾选领奖的节点】时必须核对奖励价值并分级处理：高价值开荒增益（如背包、护目镜、探矿仪、实用工具）已解锁或随本段解锁时，直接附带 1～2 条 ftb_task 步骤进本段任务；普通材料、经验、小市场或偏支线的勾选奖励则写进 goal_guidance 的 quick_claim_note（写清章节与节点），由角色播报时顺口提一句，不污染主线步骤。\n"
            + "- 这一章没有可做的实际目标时，看路线里同一阶段的下一章（可以用 query_goals 按章节查）。\n"
            + "- 以“阶段能力里程碑”思考，严禁机械地“1 个零碎小节点 = 1 个单独任务”！先明确本段要替用户打通什么生产能力（例如：冲压压板起步 = 动力冲压机 + 动力源 + 首批铁板/安山合金板），把同一条链上的 2～4 个连续小节点合并打包成 1 个有完整闭环意义的引导任务（goal_id 填这小段第 1 个已解锁节点，steps 按顺序串联关键产物与跨节点各自的 ftb_task / ftb_quest 步骤——系统会等整套步骤完成后才推进下一段）。"
            + "工业/科技跃迁期间不要把无关生活支线（如种田）硬插进主线排队；只有本身需要多步准备的核心机器、多方块结构或关键产线卡点，才单独作为一个阶段任务。\n"
            + "- 确定后调用 pack_route(action=select, goal_id) 选定这个可做的节点。选定后不再更换。\n"
            + "\n### 三、弄清楚怎么完成（最重要的一步）\n"
            + "- 先看简报里的【候选链节点详情】、【可顺手勾选领奖的节点】和【配方：…】：已经在简报里列出完成条件、ftb_task ID 或配方的节点和物品，不要再调用 query_goals 或 find_recipes；只查简报里还没有的节点、子原料配方或提示。\n"
            + "- 对简报里还没列出的节点（包括链上下游尚未解锁、准备预排进 next_goals 的节点），都可以用 query_goals(goal_id) 只读查看详情、奖励与 ftb_task ID（但未解锁节点只能预排进 next_goals，不能选作当前目标）。整合包作者经常在说明里直接写了怎么做"
            + "（用什么工具、去哪找、注意什么），这是第一手信息，计划以它为准。\n"
            + "- 说明里提到的、完成条件里要的物品，用 item_info 查一下。很多物品的提示文字（tooltip）写了获取方式和用途；"
            + "按住 Shift 才显示的内容用 keys [\"shift\"] 查。\n"
            + "- 说明和提示文字里没写清楚的，再查它怎么来：配方（find_recipes）→ 配方的原料 → 原料的配方……"
            + "一直追到用户背包里已有的东西，或者能直接采集、击杀获得的原材料。游戏内查不到时才用 wiki_query、mcmod_query。\n"
            + "- 魔改整合包里连工作台、熔炉、基础工具等常见物品都可能改过配方：凡要在执行计划（route_summary）、当前任务或 next_goals 里写具体合成原料、数量或机器做法的物品，必须先经简报或本轮并行 find_recipes 核实，绝不凭原版默认写，也严禁写“未查实、先在 EMI 看”敷衍；轮次紧张时宁可少排 1 个 next_goals，把核实后的关键魔改配方简明写进对应阶段的 route_summary。\n"
            + "- 对照【背包】整理出：还缺什么、各自从哪来（采集 / 合成 / 熔炼 / 击杀）、按什么顺序做、需要哪些工具或机器。\n"
            + "- 前文统一规划记录里保留了以往查过的完整配方、物品提示与节点详情；前文或本次简报已给出的绝不重复调 find_recipes / query_goals / item_info，"
            + "只把真正还缺的子原料和详情查询合并到同一轮里并行调用。查不到的地方写明“未知”，不要猜。\n"
            + "- 查清之后，仅对复杂多步魔改配方链写知识卡（make_card，kind 用 item，各字段简洁写实）。"
            + "先看简报里的【已有的相关知识卡】或调 find_cards 查现有卡：已有准确现成卡时，必须调用 show_card(id=...) 重新推给用户，并在 create_quest / next_goals 填 card_ids 挂接到任务上（绝不只在计划或回复里口头写“详见知识卡”而让用户自己翻）；旧卡有错漏则传旧卡 id 给 make_card 原地更新，不建重复卡。只需采集一两样东西或简单合成的短链，不必写卡。\n"
            + "\n## 接着上一段时\n"
            + "简报里有【上一段（已完成）】时，说明那一段刚做完：从那份计划末句写的节点接着做，不必再从第一步认章节。\n"
            + "第一、二步只在【解锁路径】里确认这个节点可做：已解锁、未完成、不是可选、不是用户已跳过；"
            + "不可做就选同一章里另一个可做的、能推进主线的节点，确定后 pack_route(action=select) 这次只调用一次。\n"
            + "若简报带有【首轮路线导航】，选点与合并小段时同样对齐其中的主线关键点，不要拐进无关支线。\n"
            + "只查还缺的：先看简报里的【候选链节点详情】和【配方：…】，这一段还缺的物品和配方（find_recipes、item_info）才查；简报里已有的、这次查过的不再查，"
            + "尽量一次回复里并行查，查不到写“未知”。\n"
            + "只需采集一两样东西的短链不写知识卡；链较长时先 find_cards，已有现成准确卡就调 show_card(id=...) 重推并把 card_ids 挂到任务上，没有现成的再 make_card。\n"
            + "\n### 四、写计划和任务\n"
            + "- 尽量一次排满连续最多 5 个阶段点：当前激活的第 1 个阶段任务（`goal_id` + `create_quest`）+ 在 `goal_guidance` 的 `next_goals` 中预排接下来最多 4 个连续阶段点（每个后续阶段点同样可以合并 2～3 个连续碎节点，`goal_id` 填该小段的起始节点，`route_summary` 精炼在 100～150 字以内，写清 `title`、精炼的 `steps`，以及简短可选 `desc`、`reward_tier`、`track`、`card_ids`），这样用户顺畅推进完 5 段才需要下一次规划，当前阶段完成后系统会自动 0 轮衔接并自动重推该段关联的 `card_ids`。\n"
            + "- goal_guidance save：当前目标执行计划只写这一小段，尽量精炼在 220 字以内（硬上限 600 字以内）：缺的东西、核实过的魔改配方简式、顺序与坑点，"
            + "写了卡或调出了已有卡就只注明“详见知识卡「……」”，绝不在知识卡、执行计划与任务步骤里重复大段展开同一配方；最后一句说完成后接着做什么。\n"
            + "- create_quest 与 next_goals 的任务 `desc` 尽量 ≤ 40 字、每步 `steps[].desc` 尽量 ≤ 25 字（一句话提示动作即可，不塞长段配方链）。\n"
            + "- 把 pack_route(action=select)（若尚未选定目标）、goal_guidance(action=save, ..., next_goals=[...])、create_quest(..., track=true, card_ids=[...])（需要追踪时直接传 track=true）以及必要的 make_card / show_card **在同一次回复里一起调用**，不要拆成多轮等待。"
            + "简报【进度】写着这个目标已有引导任务时，不要重复发布任务。\n"
            + QUEST_STEP_RULES;
    /** Her one turn after planning: the observation says what was done; she says it her way. */
    public static final String ANNOUNCE_INSTRUCTION = "括号里是系统刚替用户安排好的下一步。用你自己的口吻告诉用户该做什么，"
            + "可以带上你的看法；只说括号里和执行计划／已核实配方里确有的事，不要逐条复述，"
            + "若括号里附带了顺手可领的勾选奖励提醒，顺口用一句话点出章节名和节点名提醒用户去领；"
            + "严禁凭原版经验补全或猜测未列出的合成表、材料数量或做法。";

    /** What she is told when there is no saved route yet: the analysis is running or about to start. */
    public static final String WAITING_OBSERVATION = "系统正在后台整理这个整合包的发展路线，整理好后会自动安排下一步；用户这段时间可以先做别的";

    /** The tools the planning request is offered; reads it needs are in the brief already. */
    public static final java.util.List<String> MODEL_TOOLS = java.util.List.of("pack_route", "goal_guidance", "query_goals",
            "find_recipes", "item_info", "list_items", "wiki_query", "mcmod_query", "find_cards", "show_card", "make_card",
            "create_quest", "track_quest", "query_quests");

    /** The registry's schemas, only those the planning request is offered, in registry order. */
    public static java.util.List<JsonObject> modelTools(java.util.List<JsonObject> all) {
        java.util.List<JsonObject> kept = new java.util.ArrayList<>();
        for (JsonObject tool : all) {
            try {
                String name = tool.getAsJsonObject("function").get("name").getAsString();
                if (!MODEL_TOOLS.contains(name)) continue;
                JsonObject planning = planningDeclaration(name);
                kept.add(planning != null ? planning : tool);
            } catch (RuntimeException malformed) {
                // A schema without a name is not one of ours to offer.
            }
        }
        return kept;
    }

    /**
     * pack_route and goal_guidance as planning may use them. Their general declarations describe other
     * work - the route analysis's begin/inspect/write_chapter, and a "read" that returns a workflow - which
     * the planning gate refuses; offered as they were, the planner tried them and was refused.
     */
    static JsonObject planningDeclaration(String name) {
        JsonObject properties = new JsonObject();
        java.util.List<String> required;
        String description;
        if ("pack_route".equals(name)) {
            properties.add("action", enumProperty("select", "固定为 select"));
            properties.add("goal_id", stringProperty("第二步确定的目标 ID：必须是可做的节点（已解锁、未完成）"));
            required = java.util.List.of("action", "goal_id");
            description = "选定第二步确定的目标。已有当前目标时不会更换（回执写 preserved），这次规划里只需调用一次。";
        } else if ("goal_guidance".equals(name)) {
            properties.add("action", enumProperty("save", "固定为 save"));
            properties.add("goal_id", stringProperty("当前选定的目标 ID"));
            properties.add("route_summary", stringProperty("这一小段的执行计划，尽量精炼在 220 字以内（硬上限 600 字以内）；写了知识卡就注明卡名，不与知识卡或步骤说明重复展开配方"));
            properties.add("quick_claim_note", stringProperty("可选：普通/经验/小市场/支线类顺手勾选领奖的一句话提醒（≤120 字，写明章节名与节点名，仅作播报顺口提，不塞进主任务步骤）"));
            properties.add("next_goals", nextGoalsProperty());
            required = java.util.List.of("action", "goal_id", "route_summary");
            description = "保存当前目标的执行计划（尽量在 next_goals 中按前置先后顺序预排同一条链上接下来 1～4 个后续阶段目标，连同当前阶段共最多 5 个连续目标点）。可与 pack_route(select)、create_quest(..., track=true) 在同一次回复里一起调用。";
        } else {
            return null;
        }
        JsonObject parameters = new JsonObject();
        parameters.addProperty("type", "object");
        parameters.add("properties", properties);
        com.google.gson.JsonArray names = new com.google.gson.JsonArray();
        required.forEach(names::add);
        parameters.add("required", names);
        JsonObject function = new JsonObject();
        function.addProperty("name", name);
        function.addProperty("description", description);
        function.add("parameters", parameters);
        JsonObject tool = new JsonObject();
        tool.addProperty("type", "function");
        tool.add("function", function);
        return tool;
    }

    private static JsonObject stringProperty(String description) {
        JsonObject property = new JsonObject();
        property.addProperty("type", "string");
        property.addProperty("description", description);
        return property;
    }

    private static JsonObject enumProperty(String value, String description) {
        JsonObject property = stringProperty(description);
        com.google.gson.JsonArray values = new com.google.gson.JsonArray();
        values.add(value);
        property.add("enum", values);
        return property;
    }

    private static JsonObject nextGoalsProperty() {
        JsonObject stepProps = new JsonObject();
        stepProps.add("type", stringProperty("collect、place、kill、visit、advancement、xp、ftb_task、ftb_quest 之一"));
        stepProps.add("target", stringProperty("精确物品 ID、实体 ID 或 FTB 任务/任务书 ID"));
        JsonObject amount = new JsonObject();
        amount.addProperty("type", "integer");
        amount.addProperty("description", "数量（默认 1）");
        stepProps.add("amount", amount);
        JsonObject consume = new JsonObject();
        consume.addProperty("type", "boolean");
        consume.addProperty("description", "必须为 false");
        stepProps.add("consume", consume);
        stepProps.add("desc", stringProperty("可选的简短动作提示（≤25 字）"));
        JsonObject stepItem = new JsonObject();
        stepItem.addProperty("type", "object");
        stepItem.add("properties", stepProps);
        com.google.gson.JsonArray stepReq = new com.google.gson.JsonArray();
        stepReq.add("type");
        stepItem.add("required", stepReq);

        JsonObject steps = new JsonObject();
        steps.addProperty("type", "array");
        steps.addProperty("description", "该后续目标的可自动检测步骤");
        steps.add("items", stepItem);

        JsonObject itemProps = new JsonObject();
        itemProps.add("goal_id", stringProperty("后续目标 ID"));
        itemProps.add("route_summary", stringProperty("该后续目标的精炼执行计划，控制在 100～150 字以内（核心做法、已核实关键配方与衔接点）"));
        itemProps.add("title", stringProperty("该后续目标的引导任务标题"));
        itemProps.add("desc", stringProperty("可选的一行任务说明（≤40 字）"));
        itemProps.add("reward_tier", stringProperty("可选的积分档位 ID"));
        JsonObject track = new JsonObject();
        track.addProperty("type", "boolean");
        track.addProperty("description", "是否自动设为追踪任务（默认 true）");
        itemProps.add("track", track);
        JsonObject cardIds = new JsonObject();
        cardIds.addProperty("type", "array");
        cardIds.addProperty("description", "可选：该后续阶段需要自动重推并挂接到任务卡片上的已有知识卡 id 列表");
        cardIds.add("items", stringProperty("知识卡 id，如 card-xxxx"));
        itemProps.add("card_ids", cardIds);
        itemProps.add("steps", steps);

        JsonObject itemSchema = new JsonObject();
        itemSchema.addProperty("type", "object");
        itemSchema.add("properties", itemProps);
        com.google.gson.JsonArray itemReq = new com.google.gson.JsonArray();
        itemReq.add("goal_id");
        itemReq.add("route_summary");
        itemReq.add("title");
        itemReq.add("steps");
        itemSchema.add("required", itemReq);

        JsonObject array = new JsonObject();
        array.addProperty("type", "array");
        array.addProperty("description", "可选：同一条链上接下来 1～4 个后续阶段目标，连同当前阶段共最多 5 个连续目标点的预规划（最多 4 项），供当前阶段完成后 0 轮自动衔接。");
        array.add("items", itemSchema);
        return array;
    }

    /** The saved route when it is current and planning is not paused, otherwise empty: nothing to plan from. */
    public static String savedRouteSummary(CompanionState state, GoalSet set) {
        if (state == null || set == null) return "";
        try {
            var saved = PackRouteTool.store(state).snapshot();
            if (saved.paused() || saved.summary().isBlank() || !PackRouteTool.matchesSaved(set, saved.fingerprint())) return "";
            return saved.summary();
        } catch (java.io.IOException | RuntimeException unavailable) {
            return "";
        }
    }

    /** The template line when her announcement could not be produced, so a finished plan is never silent. */
    public static void planningNotice(String text) {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || text == null || text.isBlank()) return;
        mc.execute(() -> notice(mc, text));
    }

    static final long QUEUE_UNLOCK_GRACE_MS = 2_000L;
    static final long FOLLOWUPS_RETRY_MS = 20_000L;
    private static final Gate GATE = new Gate();
    private static final Gate FOLLOWUPS = new Gate(FOLLOWUPS_RETRY_MS);
    private static final Attempts ATTEMPTS = new Attempts();
    private static final PendingEvent<PlanningTicket> READY = new PendingEvent<>();
    private static CompanionState bound;
    private static volatile Ticket active;
    private static volatile PlanningTicket planning;
    private static boolean greetingWaiting;
    private static boolean warned;
    private static String waitingUnlockGoalId = "";
    private static long waitingUnlockSince = 0L;
    private record Ticket(CompanionState state, AgentLoop loop, GoalSet set, String fingerprint, String key) {}
    private record PlanningTicket(CompanionState state, AgentLoop loop, GoalSet set, String fingerprint,
                                  String revision, String key) {}

    private static void bind(CompanionState state) {
        if (bound == state) return;
        Ticket old = active;
        if (old != null) old.loop.cancelPackAnalysis();
        bound = state; active = null; planning = null;
        greetingWaiting = false; GATE.reset(); FOLLOWUPS.reset(); ATTEMPTS.reset(); warned = false;
        waitingUnlockGoalId = ""; waitingUnlockSince = 0L;
        READY.reset();
    }

    /** Called on the client thread before the early persistent first-meeting marker is written. */
    public static void greetingStarted(CompanionState state) {
        bind(state);
        greetingWaiting = true;
    }

    /** Generation is not presentation: only the existing guarded delivery handoff calls this. */
    public static void greetingCompleted(CompanionState state) {
        if (bound == state) greetingWaiting = false;
    }

    public static void tick() {
        Minecraft mc = Minecraft.getInstance();
        var context = AisysMod.companion();
        if (mc == null || mc.player == null || mc.level == null || context == null || !context.isActivated()) {
            bind(null);
            return;
        }
        CompanionState state = context.state();
        AgentLoop loop = AisysMod.getAgentLoop();
        if (state == null || loop == null || state.isReadOnly()) return;
        bind(state);
        GoalSet set = GoalRegistry.find(state.goals().goalSetId);
        if (set == null || set.nodes.isEmpty()) return;
        Ticket previous = active;
        if (previous != null && (previous.loop != loop || !bindingCurrent(previous))) {
            previous.loop.cancelPackAnalysis();
            return;
        }
        PlanningTicket inFlight = planning;
        if (inFlight != null && (inFlight.loop != loop
                || !ownerCurrent(inFlight.state, inFlight.loop, inFlight.set, inFlight.fingerprint)
                || !revisionCurrent(inFlight.state, inFlight.revision))) {
            inFlight.loop.cancelActivePlanning();
        }
        if (greetingWaiting || !state.firstMeetingDone()) return;
        com.minesystem.client.ClientSharedPackRoutes.applyToState(state);
        attempt(mc, state, loop, set, false);
        retryPendingReady();
    }

    /** A cross-thread status bit only; private tokens/pages never leave the analysis thread. */
    public static boolean isAnalysisRunning(CompanionState owner) {
        Ticket ticket = active;
        return ticket != null && ticket.state == owner && ticket.loop.isPackAnalysisBusy();
    }

    /** Tool workers only enqueue a client-thread handoff; they do not start a main-chat turn. */
    public static String requestAnalysis(CompanionState owner) {
        if (owner == null || owner.isReadOnly()) return "Error: writable active companion state is required.";
        Minecraft mc = Minecraft.getInstance();
        if (mc == null) return "Error: client is unavailable; analysis was not started.";
        mc.execute(() -> {
            var context = AisysMod.companion();
            if (mc.player == null || mc.level == null || context == null || !context.isActivated()
                    || context.state() != owner) return;
            AgentLoop loop = AisysMod.getAgentLoop();
            GoalSet set = GoalRegistry.find(owner.goals().goalSetId);
            if (loop == null || set == null || set.nodes.isEmpty()) {
                notice(mc, "当前没有可分析的目标线；未启动分析。"); return;
            }
            bind(owner);
            if (isAnalysisRunning(owner)) return;
            attempt(mc, owner, loop, set, true);
        });
        return "Independent route status/start request scheduled on the client thread, not confirmation of completion. "
                + "If analysis is running, tell the player the system is organizing the development flow and they may do other things, then end this turn. "
                + "Do not inspect/save or poll in main chat. A saved result triggers a separate main-conversation planning follow-up.";
    }

    /**
     * Explicit main-chat handoff (`pack_route(action="plan")`) to re-launch background task planning on
     * {@code Aisys-PackPlanning} when the player asks for the next task or a previous run failed/timed out.
     */
    public static String requestPlanning(CompanionState owner) {
        if (owner == null || owner.isReadOnly()) return "Error: writable active companion state is required.";
        Minecraft mc = Minecraft.getInstance();
        if (mc == null) return "Error: client is unavailable; background planning was not started.";
        return QuestStore.onClientThread(() -> {
            var context = AisysMod.companion();
            if (mc.player == null || mc.level == null || context == null || !context.isActivated()
                    || context.state() != owner) {
                return "Error: active companion session changed; background planning was not started.";
            }
            AgentLoop loop = AisysMod.getAgentLoop();
            if (loop == null) return "Error: agent loop unavailable; background planning was not started.";
            GoalSet set = GoalRegistry.find(owner.goals().goalSetId);
            if (set == null || set.nodes.isEmpty()) return "Error: 当前没有可规划的目标集。";
            bind(owner);
            PackRouteStore.Snapshot saved;
            try {
                saved = PackRouteTool.store(owner).snapshot();
            } catch (java.io.IOException | RuntimeException unavailable) {
                return "Error: 整合包路线数据暂不可读，未能启动后台规划。";
            }
            java.util.List<Quest> quests = QuestStore.forCurrentWorld().list();
            boolean greetingBlocked = greetingWaiting || !owner.firstMeetingDone();
            boolean busy = planning != null || loop.isPackPlanningBusy();
            String fingerprint = routeFingerprint(saved, set);
            String ownerKey = owner.affinityOwnerKey();
            return requestPlanning(owner, set, saved, quests, modelAvailable(), isAnalysisRunning(owner), busy,
                    greetingBlocked,
                    () -> {
                        GATE.reset();
                        FOLLOWUPS.reset();
                        ATTEMPTS.reset();
                        waitingUnlockGoalId = "";
                        waitingUnlockSince = 0L;
                        attempt(mc, owner, loop, set, true);
                    },
                    () -> {
                        FOLLOWUPS.reset();
                        ATTEMPTS.reset();
                        waitingUnlockGoalId = "";
                        waitingUnlockSince = 0L;
                        schedulePlanning(owner, loop, set, fingerprint, saved.revision(),
                                readyKey(saved, fingerprint, owner.goals(), ownerKey));
                        return planning != null || loop.isPackPlanningBusy();
                    });
        }, "Error: client thread unavailable; background planning was not started.");
    }

    /** Pure decision seam for {@link #requestPlanning(CompanionState)}, exercised directly by unit tests. */
    static String requestPlanning(CompanionState owner,
                                  GoalSet set,
                                  PackRouteStore.Snapshot saved,
                                  java.util.List<Quest> quests,
                                  boolean modelAvailable,
                                  boolean analysisRunning,
                                  boolean planningBusy,
                                  boolean greetingBlocked,
                                  Runnable startAnalysis,
                                  java.util.function.BooleanSupplier startPlanning) {
        if (owner == null || owner.isReadOnly()) return "Error: writable active companion state is required.";
        if (set == null || set.nodes.isEmpty()) return "Error: 当前没有可规划的目标集。";
        if (!modelAvailable) return "Error: 尚未配置可用模型，未能启动后台规划。";
        if (saved == null) return "Error: 整合包路线状态不可用，未能启动后台规划。";
        if (saved.paused()) {
            return "Error: 自动规划已暂停；如需恢复请先征得用户同意后调用 pack_route(action=resume)。";
        }
        if (routeMissing(saved, set)) {
            if (analysisRunning) {
                return "整包发展路线仍在后台分析中，分析完成后会自动拉起任务规划；请用你自己的口吻简短告知用户稍候并结束本轮。";
            }
            if (startAnalysis != null) startAnalysis.run();
            return "当前尚无已保存的整包路线，已自动启动后台路线分析；分析完成后系统会自动拉起任务规划并播报。请简短告知用户稍候并结束本轮。";
        }
        if (planningBusy) {
            return "后台规划轮已在运行中，无需重复拉起；请用你自己的口吻简短告诉用户正在后台整理下一步任务、稍候会自动更新并播报，然后结束本轮，不要在主对话手建引导任务。";
        }
        Quest activeTask = activeGuidanceTask(set, quests);
        if (activeTask != null) {
            return "当前已有进行中的阶段引导任务「" + activeTask.title + "」(id=" + activeTask.id
                    + ")，无需重复规划；若用户想放弃或换掉当前任务，请先用 query_quests 与 abandon_quest 放弃后再调用 pack_route(action=plan)。";
        }
        GoalProgress progress = owner.goals();
        if (!needsGuidance(set, progress, quests)) {
            if (progress == null || progress.available(set).isEmpty()) {
                return "当前目标集已无未完成的已解锁目标，无需重新规划。";
            }
            if (hasGuidanceTask(set, progress, quests)) {
                return "当前目标的引导任务已完成，但对应 FTB 节点尚未在游戏内完成或同步；请先提醒用户确认或领取对应 FTB 任务节点，完成后系统会自动衔接下一阶段。";
            }
            return "当前无需重新规划下一步任务。";
        }
        if (greetingBlocked) {
            return "当前初见流程尚未完成，待完成后系统会自动拉起后台规划。";
        }
        boolean started = startPlanning != null && startPlanning.getAsBoolean();
        if (!started) {
            return "Error: 后台规划未能立即入队，请稍后重试。";
        }
        return "已重新拉起后台规划轮，正在核实当前进度与本包配方并安排下一阶段任务。请用你自己的口吻简短告诉用户正在后台重新规划、马上就好，然后结束本轮；不要在主对话里自行查全包目标、保存计划或创建引导任务。";
    }

    /** First active incomplete AI guidance task in this goal set, or null when none is in progress. */
    static Quest activeGuidanceTask(GoalSet set, java.util.List<Quest> quests) {
        if (set == null || quests == null) return null;
        for (Quest q : quests) {
            if (q != null && "ai".equals(q.source) && !q.isAbandoned() && set.id.equals(q.goalSetId)
                    && q.goalId != null && !q.goalId.isBlank() && q.steps != null
                    && q.steps.stream().anyMatch(step -> step != null && !step.isDone()
                            && CHECKABLE_STEP_TYPES.contains(com.minesystem.tasks.Step.storedType(step.type)))) {
                return q;
            }
        }
        return null;
    }

    private static boolean modelAvailable() {
        var sources = AisysMod.getSources();
        return isModelAvailable(sources == null ? null : sources.active());
    }

    /**
     * True when the active source can make model calls. Checks {@link com.minesystem.llm.LlmSource#toSpec()}
     * rather than the raw persisted {@code baseUrl}, because dynamic local bridges such as DSH leave
     * {@code source.baseUrl} blank on disk and inject the live loopback URL at call time.
     */
    public static boolean isModelAvailable(com.minesystem.llm.LlmSource source) {
        if (source == null || !source.enabled) return false;
        com.minesystem.llm.ProviderSpec spec = source.toSpec();
        return spec != null
                && spec.model() != null && !spec.model().isBlank()
                && spec.baseUrl() != null && !spec.baseUrl().isBlank();
    }

    private static void attempt(Minecraft mc, CompanionState state, AgentLoop loop, GoalSet set, boolean requested) {
        if (!modelAvailable()) {
            if (requested) notice(mc, "尚未配置可用模型，未启动路线分析。");
            return;
        }
        try {
            var saved = PackRouteTool.store(state).snapshot();
            boolean missing = routeMissing(saved, set);
            // A current save keeps its own (possibly legacy-formula) fingerprint, so keys stay stable across the upgrade.
            String fingerprint = routeFingerprint(saved, set);
            if (saved.paused()) {
                if (requested) notice(mc, "自动规划已暂停；请先明确要求恢复，已有路线与目标保持不变。");
                return;
            }
            String ownerKey = state.affinityOwnerKey();
            String key = ownerKey + ":" + saved.revision() + ":" + fingerprint;
            if (requested) {
                GATE.reset();
                FOLLOWUPS.reset();
                ATTEMPTS.reset();
                waitingUnlockGoalId = "";
                waitingUnlockSince = 0L;
            }
            if (missing && active == null && GATE.claim(key, true, false, loop.isPackAnalysisBusy(), System.currentTimeMillis())) {
                Ticket ticket = new Ticket(state, loop, set, fingerprint, key);
                active = ticket;
                // An actual summary start, not a selection-only attempt or a claim of persistence.
                notice(mc, "正在独立临时会话中整理整合包发展流程；可以先做别的。保存完成后系统会自动读取路线并安排下一步。");
                boolean accepted = loop.sendPackAnalysis(() -> bindingCurrent(ticket), new AgentLoop.AgentCallback() {
                    @Override public void onChunk(String delta) {}
                    @Override public void onComplete(String text) { finish(ticket, AgentLoop.TurnStatus.COMPLETE, false); }
                    @Override public void onError(String error) { finish(ticket, AgentLoop.TurnStatus.ERROR, false); }
                    @Override public void onPackAnalysisFinished(AgentLoop.TurnStatus status, boolean savedThisSession) {
                        finish(ticket, status, savedThisSession);
                    }
                });
                if (!accepted && active == ticket) { active = null; GATE.finish(key, System.currentTimeMillis(), false); }
            }
            java.util.List<Quest> quests = QuestStore.forCurrentWorld().list();
            boolean needed = missing || needsGuidance(set, state.goals(), quests);
            if (needed && (!missing || isAnalysisRunning(state))) {
                if (!missing && !PackRouteTool.hasCurrentGoal(set, state.goals())
                        && !stretchInProgress(set, quests)
                        && shouldWaitForQueuedUnlock(set, state.goals(), System.currentTimeMillis())) {
                    return;
                }
                schedulePlanning(state, loop, set, fingerprint, saved.revision(),
                        missing ? "waiting:" + ownerKey + ":" + fingerprint
                                : readyKey(saved, fingerprint, state.goals(), ownerKey));
            }
            else if (requested && !missing && !needed)
                notice(mc, "已有当前路线、目标及引导任务；未重复分析或发布任务，可在目标页查看整包路线结果。");
        } catch (java.io.IOException | RuntimeException unavailable) {
            if (!warned || requested) {
                warned = true;
                notice(mc, "整合包路线数据暂不可用；未覆盖旧文件，请检查存档中的 pack-route.json 后重试。");
            }
        }
    }

    /**
     * True when planning must (re)analyse the pack: nothing saved, or the saved fingerprint matches neither the
     * structure fingerprint nor the pre-0.15.161 legacy formula of the current goal set.
     */
    static boolean routeMissing(PackRouteStore.Snapshot saved, GoalSet set) {
        return saved.summary().isBlank() || !PackRouteTool.matchesSaved(set, saved.fingerprint());
    }

    /**
     * The fingerprint keys and tickets are built from: the saved one while it still matches (so a route saved with
     * the legacy formula keeps its readyKey and nothing re-opens planning on upgrade), otherwise the current formula.
     */
    static String routeFingerprint(PackRouteStore.Snapshot saved, GoalSet set) {
        return routeMissing(saved, set) ? PackRouteTool.fingerprint(set) : saved.fingerprint();
    }

    private static boolean ownerCurrent(CompanionState state, AgentLoop loop, GoalSet set, String fingerprint) {
        Minecraft mc = Minecraft.getInstance();
        var context = AisysMod.companion();
        if (mc == null || mc.player == null || mc.level == null || context == null || !context.isActivated()
                || context.state() != state || AisysMod.getAgentLoop() != loop || GoalRegistry.find(state.goals().goalSetId) != set)
            return false;
        try { return !PackRouteTool.store(state).snapshot().paused() && PackRouteTool.matchesSaved(set, fingerprint); }
        catch (java.io.IOException | RuntimeException unavailable) { return false; }
    }

    private static boolean bindingCurrent(Ticket ticket) {
        return active == ticket && ownerCurrent(ticket.state, ticket.loop, ticket.set, ticket.fingerprint);
    }

    private static void finish(Ticket ticket, AgentLoop.TurnStatus status, boolean savedThisSession) {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null) return;
        mc.execute(() -> {
            if (active != ticket) return;
            active = null;
            // A failed run has already retried each step itself (PackRouteAnalyzer.ATTEMPTS): it is not retried
            // automatically again. Re-entering the world or asking for the analysis starts it at the missing step.
            GATE.finish(ticket.key, System.currentTimeMillis(), status != AgentLoop.TurnStatus.COMPLETE);
            if (!ownerCurrent(ticket.state, ticket.loop, ticket.set, ticket.fingerprint)) return;
            try {
                var saved = PackRouteTool.store(ticket.state).snapshot();
                boolean current = !saved.summary().isBlank() && ticket.fingerprint.equals(saved.fingerprint());
                String message = terminalNotice(status, current, savedThisSession);
                if (status == AgentLoop.TurnStatus.ERROR || status == AgentLoop.TurnStatus.TRUNCATED) {
                    String why = PackRouteAnalyzer.describe(PackRouteAnalyzer.progress(ticket.state), System.currentTimeMillis());
                    if (!why.isBlank()) message += "\n" + why;
                }
                notice(mc, message);
                if (current && savedThisSession && status != AgentLoop.TurnStatus.CANCELLED) {
                    // Status-only event; this pending key is retried by tick while the main conversation is busy.
                    READY.offer(new PlanningTicket(ticket.state, ticket.loop, ticket.set, ticket.fingerprint, saved.revision(),
                            readyKey(saved, ticket.fingerprint, ticket.state.goals(), ticket.state.affinityOwnerKey())));
                    retryPendingReady();
                }
            } catch (java.io.IOException | RuntimeException unavailable) {
                notice(mc, "发展路线保存状态无法确认；未宣称分析成功。过程上下文已丢弃。");
            }
            if (mc.screen instanceof com.minesystem.client.AisysGoalsScreen screen) screen.refreshProgress();
        });
    }

    private static void retryPendingReady() {
        PlanningTicket event = READY.peek();
        if (event == null) return;
        if (!ownerCurrent(event.state, event.loop, event.set, event.fingerprint) || !revisionCurrent(event.state, event.revision)) {
            READY.acknowledge(event);
            return;
        }
        if (!event.key.startsWith("waiting:")) {
            PackRouteStore.Snapshot saved = safeRouteSnapshot(event.state);
            if (saved == null || !event.key.equals(readyKey(
                    saved, event.fingerprint, event.state.goals(), event.state.affinityOwnerKey()))) {
                READY.acknowledge(event);
                return;
            }
        }
        if (modelAvailable()) schedulePlanning(event.state, event.loop, event.set, event.fingerprint, event.revision, event.key);
    }

    private static void schedulePlanning(CompanionState state, AgentLoop loop, GoalSet set, String fingerprint,
                                         String revision, String key) {
        boolean waiting = key.startsWith("waiting:");
        if (planning != null || greetingWaiting || loop.isPackPlanningBusy()) return;
        if (waiting && (loop.isBusy()
                || (AisysMod.getVoice() != null && AisysMod.getVoice().isBusy()))) return;
        long now = System.currentTimeMillis();
        if (!waiting) {
            int limit = maxPlanningAttempts();
            AttemptDecision budget = ATTEMPTS.check(key, limit);
            if (budget.atLimit()) {
                if (budget.shouldNotify()) planningGaveUp(Minecraft.getInstance(), limit);
                FOLLOWUPS.stopForAttemptLimit(key, now);
                return;
            }
            FOLLOWUPS.resumeAfterAttemptLimit(key, budget.attempts(), limit);
        }
        if (!FOLLOWUPS.claim(key, true, false, false, now)) return;
        PlanningTicket pending = READY.peek();
        PlanningTicket ticket = pending != null && pending.key.equals(key) ? pending
                : new PlanningTicket(state, loop, set, fingerprint, revision, key);
        planning = ticket;
        AgentLoop.AgentCallback listener = new AgentLoop.AgentCallback() {
            @Override public void onChunk(String delta) {}
            @Override public void onComplete(String text) { end(AgentLoop.TurnStatus.COMPLETE); }
            @Override public void onError(String error) { end(AgentLoop.TurnStatus.ERROR); }
            @Override public void onCancelled(String text) { end(AgentLoop.TurnStatus.CANCELLED); }
            @Override public void onTruncated(String text) { end(AgentLoop.TurnStatus.TRUNCATED); }
            private void end(AgentLoop.TurnStatus status) {
                Minecraft mc = Minecraft.getInstance();
                if (mc == null) {
                    if (planning == ticket) {
                        planning = null;
                        FOLLOWUPS.finish(key, System.currentTimeMillis(), status == AgentLoop.TurnStatus.CANCELLED);
                    }
                    return;
                }
                mc.execute(() -> {
                    if (planning != ticket) return;
                    planning = null;
                    long endedAt = System.currentTimeMillis();
                    if (status == AgentLoop.TurnStatus.CANCELLED && loop.takePlanningYield(state)) {
                        // It stepped aside for the user's message: not a stop and not a failed attempt. The ticket
                        // stays pending and tick() starts planning again once the loop is free.
                        FOLLOWUPS.release(key, endedAt);
                        return;
                    }
                    boolean current = ownerCurrent(state, loop, set, fingerprint) && revisionCurrent(state, revision);
                    if (current && !waiting) {
                        PackRouteStore.Snapshot saved = safeRouteSnapshot(state);
                        current = saved != null && key.equals(readyKey(
                                saved, fingerprint, state.goals(), state.affinityOwnerKey()));
                    }
                    if (!current) {
                        READY.acknowledge(ticket);
                        FOLLOWUPS.release(key, endedAt);
                        return;
                    }
                    if (status == AgentLoop.TurnStatus.COMPLETE || status == AgentLoop.TurnStatus.CANCELLED)
                        READY.acknowledge(ticket);
                    java.util.List<Quest> quests = QuestStore.forCurrentWorld().list();
                    boolean guidanceExists = hasGuidanceTask(set, state.goals(), quests);
                    boolean settled = guidanceExists || !needsGuidance(set, state.goals(), quests);
                    int limit = maxPlanningAttempts();
                    AttemptDecision budget = waiting ? new AttemptDecision(0, false, false)
                            : ATTEMPTS.finish(key, status == AgentLoop.TurnStatus.CANCELLED
                                    ? AttemptOutcome.CANCELLED
                                    : settled ? AttemptOutcome.SETTLED : AttemptOutcome.FAILURE, limit);
                    if (budget.atLimit()) {
                        if (budget.shouldNotify()) planningGaveUp(mc, limit);
                        FOLLOWUPS.stopForAttemptLimit(key, endedAt);
                        return;
                    }
                    // Waiting notices remain one-per-analysis; cancellation keeps the existing explicit-stop latch.
                    boolean stopped = status == AgentLoop.TurnStatus.CANCELLED
                            || (waiting && status == AgentLoop.TurnStatus.COMPLETE);
                    FOLLOWUPS.finish(key, endedAt, stopped);
                });
            }
        };
        var voice = AisysMod.getVoice();
        AgentLoop.AgentCallback delivery = voice == null ? listener : voice.gateReply(listener);
        boolean accepted = false;
        try {
            accepted = loop.sendPackPlanning(() -> planning == ticket
                    && ownerCurrent(state, loop, set, fingerprint) && revisionCurrent(state, revision), delivery);
        } catch (RuntimeException rejected) {
            com.mojang.logging.LogUtils.getLogger().warn("[minesystem] background planning admission failed ({})",
                    rejected.getClass().getSimpleName());
        }
        if (!accepted && planning == ticket) {
            planning = null;
            FOLLOWUPS.reject(key, System.currentTimeMillis());
        }
    }

    private static PackRouteStore.Snapshot safeRouteSnapshot(CompanionState state) {
        try { return PackRouteTool.store(state).snapshot(); }
        catch (java.io.IOException | RuntimeException unavailable) { return null; }
    }

    private static final java.util.regex.Pattern PROMOTED_QUEST_ID = java.util.regex.Pattern.compile("\\(id=([^)\\s]+)\\)");

    /**
     * Waits up to {@link #QUEUE_UNLOCK_GRACE_MS} for the server's FTB unlock sync packet after a stretch finishes,
     * so {@link #tryPromotePlannedQueue} does not wipe {@code plannedQueue} one tick before the next goal unlocks.
     */
    public static boolean shouldWaitForQueuedUnlock(GoalSet set, GoalProgress progress, long now) {
        if (set == null || progress == null) {
            waitingUnlockGoalId = "";
            waitingUnlockSince = 0L;
            return false;
        }
        GoalProgress.PlannedSegment candidate = null;
        for (GoalProgress.PlannedSegment seg : progress.plannedQueueSnapshot()) {
            if (seg == null || seg.goalId == null || seg.goalId.isBlank()
                    || set.node(seg.goalId) == null || progress.isCompleted(seg.goalId) || progress.isSkipped(seg.goalId)) {
                continue;
            }
            candidate = seg;
            break;
        }
        if (candidate == null) {
            waitingUnlockGoalId = "";
            waitingUnlockSince = 0L;
            return false;
        }
        String candidateGoalId = candidate.goalId;
        BaseGoal goal = set.node(candidateGoalId);
        boolean unlocked = GoalRegistry.modsPresent(goal.requiresMod)
                && progress.available(set).stream().anyMatch(g -> g.id.equals(candidateGoalId));
        if (unlocked) {
            waitingUnlockGoalId = "";
            waitingUnlockSince = 0L;
            return false;
        }
        if (!candidateGoalId.equals(waitingUnlockGoalId)) {
            waitingUnlockGoalId = candidateGoalId;
            waitingUnlockSince = now;
            return true;
        }
        return (now - waitingUnlockSince) < QUEUE_UNLOCK_GRACE_MS;
    }

    /**
     * Attempts a 0-round continuation by promoting the head of {@code progress.plannedQueue} when no current goal
     * is selected and no stretch is in progress. Returns null to fall back to normal LLM planning.
     */
    public static PlanningOutcome tryPromotePlannedQueue(CompanionState state, GoalSet set,
                                                         java.util.function.BooleanSupplier current) {
        if (state == null || state.isReadOnly() || set == null || state.goals() == null
                || state.goals().plannedQueueSnapshot().isEmpty()) {
            return null;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc == null) {
            return tryPromotePlannedQueueOnClient(state, set, current,
                    com.minesystem.client.ClientQuestAuthority::canReachServer,
                    QuestStore.forCurrentWorld(),
                    args -> new com.minesystem.tasks.QuestTools.CreateQuest().execute(args));
        }
        return QuestStore.onClientThread(() -> tryPromotePlannedQueueOnClient(state, set, current,
                com.minesystem.client.ClientQuestAuthority::canReachServer,
                QuestStore.forCurrentWorld(),
                args -> new com.minesystem.tasks.QuestTools.CreateQuest().execute(args)), null);
    }

    static PlanningOutcome tryPromotePlannedQueueOnClient(CompanionState state, GoalSet set,
                                                          java.util.function.BooleanSupplier current,
                                                          java.util.function.BooleanSupplier canReachServer,
                                                          QuestStore store,
                                                          java.util.function.Function<JsonObject, String> createQuestFn) {
        if (state == null || state.isReadOnly() || set == null || state.goals() == null || store == null || createQuestFn == null)
            return null;
        if (current != null && !current.getAsBoolean()) return null;
        PackRouteStore.Snapshot saved = safeRouteSnapshot(state);
        if (saved == null || saved.paused() || saved.summary().isBlank() || !PackRouteTool.matchesSaved(set, saved.fingerprint()))
            return null;
        GoalProgress progress = state.goals();
        if (PackRouteTool.hasCurrentGoal(set, progress) || stretchInProgress(set, store.list())) return null;

        while (!progress.plannedQueueSnapshot().isEmpty()) {
            if (current != null && !current.getAsBoolean()) return null;
            GoalProgress.PlannedSegment seg = progress.plannedQueueSnapshot().get(0);
            if (seg == null || seg.goalId == null || seg.goalId.isBlank()
                    || set.node(seg.goalId) == null || progress.isCompleted(seg.goalId) || progress.isSkipped(seg.goalId)) {
                progress.pollPlannedQueue();
                state.saveWorld();
                continue;
            }
            BaseGoal goal = set.node(seg.goalId);
            boolean unlocked = GoalRegistry.modsPresent(goal.requiresMod)
                    && progress.available(set).stream().anyMatch(g -> g.id.equals(seg.goalId));
            if (!unlocked) {
                progress.clearPlannedQueue();
                state.saveWorld();
                return null;
            }
            if (canReachServer != null && !canReachServer.getAsBoolean()) {
                return null;
            }
            String oldGoalId;
            String oldSummary;
            String oldRecipes;
            java.util.List<String> oldCardIds;
            java.util.List<GoalProgress.PlannedSegment> oldQueue;
            synchronized (progress) {
                oldGoalId = progress.routeGoalId;
                oldSummary = progress.routeSummary;
                oldRecipes = progress.routeRecipes;
                oldCardIds = progress.routeCardIdsSnapshot();
                oldQueue = progress.plannedQueueSnapshot();
                progress.pollPlannedQueue();
                progress.routeGoalId = seg.goalId;
                progress.routeSummary = seg.routeSummary == null ? "" : seg.routeSummary;
                progress.routeRecipes = "";
                progress.setRouteCardIds(seg.cardIds);
            }
            java.util.List<com.minesystem.knowledge.KnowledgeCard> linkedCards =
                    resolvePromotedCards(seg.cardIds, seg.routeSummary, seg.questDesc);
            java.util.List<String> resolvedCardIds = new java.util.ArrayList<>();
            for (var card : linkedCards) {
                if (card != null && card.id != null && !card.id.isBlank()) resolvedCardIds.add(card.id);
            }
            if (!resolvedCardIds.isEmpty()) progress.setRouteCardIds(resolvedCardIds);
            JsonObject createArgs = new JsonObject();
            createArgs.addProperty("goal_id", seg.goalId);
            createArgs.addProperty("title", seg.questTitle == null ? "" : seg.questTitle);
            if (seg.questDesc != null && !seg.questDesc.isBlank()) createArgs.addProperty("desc", seg.questDesc);
            if (seg.rewardTier != null && !seg.rewardTier.isBlank()) createArgs.addProperty("reward_tier", seg.rewardTier);
            createArgs.addProperty("track", seg.track);
            if (!resolvedCardIds.isEmpty()) {
                com.google.gson.JsonArray cardArr = new com.google.gson.JsonArray();
                for (String cid : resolvedCardIds) cardArr.add(cid);
                createArgs.add("card_ids", cardArr);
            }
            com.google.gson.JsonArray stepsArr = new com.google.gson.JsonArray();
            if (seg.steps != null) {
                for (GoalProgress.PlannedStep step : seg.steps) {
                    if (step == null) continue;
                    JsonObject stepObj = new JsonObject();
                    stepObj.addProperty("type", step.type == null ? "" : step.type);
                    stepObj.addProperty("target", step.target == null ? "" : step.target);
                    stepObj.addProperty("amount", Math.max(1, step.amount));
                    stepObj.addProperty("consume", step.consume);
                    if (step.desc != null && !step.desc.isBlank()) stepObj.addProperty("desc", step.desc);
                    stepsArr.add(stepObj);
                }
            }
            createArgs.add("steps", stepsArr);

            String createOutput;
            try (var advice = com.minesystem.affinity.AdvicePublication.beginPlanned(state)) {
                createOutput = createQuestFn.apply(createArgs);
                if (createOutput != null && !createOutput.isBlank() && !createOutput.startsWith("Error")) {
                    if (!advice.hasPendingQuests()) {
                        var idCheck = PROMOTED_QUEST_ID.matcher(createOutput);
                        if (idCheck.find()) {
                            Quest created = store.get(idCheck.group(1));
                            if (created != null) com.minesystem.affinity.AdvicePublication.questCreated(state, created);
                        }
                    }
                    advice.published(state, System.currentTimeMillis());
                }
            }
            if (createOutput == null || createOutput.isBlank() || createOutput.startsWith("Error")) {
                synchronized (progress) {
                    progress.routeGoalId = oldGoalId;
                    progress.routeSummary = oldSummary;
                    progress.routeRecipes = oldRecipes;
                    progress.setRouteCardIds(oldCardIds);
                    progress.replacePlannedQueue(oldQueue);
                    progress.clearPlannedQueue();
                }
                state.saveWorld();
                return null;
            }
            state.saveWorld();
            java.util.List<PlanningOutcome.CardAction> resurfacedCards = new java.util.ArrayList<>();
            for (var card : linkedCards) {
                if (card == null || card.id == null || card.id.isBlank()) continue;
                try {
                    com.minesystem.knowledge.Cards.deliverExistingCard(card);
                    resurfacedCards.add(new PlanningOutcome.CardAction(
                            card.id, card.title == null || card.title.isBlank() ? card.id : card.title,
                            PlanningOutcome.CardActionKind.SHOWN));
                } catch (RuntimeException | LinkageError unavailable) {
                    // Card delivery must never block a promoted quest.
                }
            }
            var idMatcher = PROMOTED_QUEST_ID.matcher(createOutput);
            String createdQuestId = idMatcher.find() ? idMatcher.group(1) : "";
            boolean tracked = createOutput.contains("\ntracked_created=")
                    || (seg.track && !store.trackingPaused() && !createdQuestId.isEmpty());
            java.util.List<String> stepLines = new java.util.ArrayList<>();
            if (seg.steps != null) {
                for (GoalProgress.PlannedStep step : seg.steps) {
                    if (step == null || stepLines.size() >= 12) continue;
                    String concrete = ((step.type == null ? "" : step.type) + " " + (step.target == null ? "" : step.target)).strip()
                            + (step.amount > 1 ? "×" + step.amount : "");
                    stepLines.add(step.desc == null || step.desc.isBlank() ? concrete : step.desc + "（" + concrete + "）");
                }
            }
            java.util.List<String> remainingTitles = new java.util.ArrayList<>();
            for (GoalProgress.PlannedSegment rem : progress.plannedQueueSnapshot()) {
                if (rem == null || rem.goalId == null || rem.goalId.isBlank()) continue;
                BaseGoal remGoal = set.node(rem.goalId);
                remainingTitles.add(remGoal != null && remGoal.title != null && !remGoal.title.isBlank()
                        ? remGoal.title : rem.goalId);
            }
            return PlanningOutcome.fromQueuedPromotion(seg.goalId, goal.title, createdQuestId, seg.questTitle,
                    stepLines, PlanningRecipeNotes.extractConcreteTargetsFromSteps(seg.steps),
                    tracked, remainingTitles, resurfacedCards);
        }
        return null;
    }

    private static java.util.List<com.minesystem.knowledge.KnowledgeCard> resolvePromotedCards(
            java.util.List<String> cardIds, String routeSummary, String questDesc) {
        try {
            return com.minesystem.knowledge.Cards.resolveLinkedCards(cardIds, routeSummary, questDesc);
        } catch (RuntimeException | LinkageError unavailable) {
            return java.util.List.of();
        }
    }

    private static boolean revisionCurrent(CompanionState state, String revision) {
        try { return revision.equals(PackRouteTool.store(state).snapshot().revision()); }
        catch (java.io.IOException | RuntimeException unavailable) { return false; }
    }

    /** Selection is not progress; only authoritative completion changes reopen a successful follow-up. */
    static String readyKey(PackRouteStore.Snapshot route, String fingerprint, GoalProgress progress) {
        return readyKey(route, fingerprint, progress, "");
    }

    /** Owner/slot is part of the session key; selection and plan edits deliberately are not. */
    static String readyKey(PackRouteStore.Snapshot route, String fingerprint, GoalProgress progress, String ownerKey) {
        synchronized (progress) {
            return "ready:" + (ownerKey == null ? "" : ownerKey) + ":" + route.revision() + ":" + fingerprint
                    + ":" + new java.util.TreeSet<>(progress.completed)
                    // Dropping the guidance task releases its goal and skips it: that must reopen planning once.
                    + (progress.skippedGoals.isEmpty() ? "" : ":skipped" + new java.util.TreeSet<>(progress.skippedGoals));
        }
    }

    static boolean hasGuidanceTask(GoalSet set, GoalProgress progress, java.util.List<Quest> quests) {
        return set != null && progress != null && quests != null && quests.stream().anyMatch(q ->
                "ai".equals(q.source) && !q.isAbandoned() && set.id.equals(q.goalSetId) && progress.routeGoalId.equals(q.goalId));
    }

    /**
     * A guidance task the user is still working through. One plan covers a short stretch - the goal and the next
     * two or three it unlocks - so finishing its first goal is not yet a reason to plan again. Steps the game cannot
     * check do not count: an older task stuck on one of those would otherwise hold planning for good.
     */
    static boolean stretchInProgress(GoalSet set, java.util.List<Quest> quests) {
        return set != null && quests != null && quests.stream().anyMatch(q ->
                "ai".equals(q.source) && !q.isAbandoned() && set.id.equals(q.goalSetId)
                        && q.goalId != null && !q.goalId.isBlank() && q.steps != null
                        && q.steps.stream().anyMatch(step -> step != null && !step.isDone()
                                // A stored craft/smelt step is read as collect here: the kinds a task
                                // still holds are what matters, not how the offerable kinds read.
                                && CHECKABLE_STEP_TYPES.contains(
                                        com.minesystem.tasks.Step.storedType(step.type))));
    }

    static boolean needsGuidance(GoalSet set, GoalProgress progress, java.util.List<Quest> quests) {
        if (!PackRouteTool.hasCurrentGoal(set, progress))
            return !progress.available(set).isEmpty() && !stretchInProgress(set, quests);
        boolean eligible = progress.available(set).stream().anyMatch(g -> g.id.equals(progress.routeGoalId));
        return eligible && !hasGuidanceTask(set, progress, quests);
    }

    public static boolean permitsPlanningTool(String name, JsonObject args) {
        if (name == null || args == null) return false;
        // Reads stay permitted: the brief is gathered through this same gate (PlanningBrief).
        if (java.util.Set.of("query_goals", "query_quests", "find_recipes", "item_info", "list_items",
                "list_inventory", "pack_info", "wiki_query", "mcmod_query", "find_cards", "show_card", "make_card",
                "track_quest").contains(name)) return true;
        if ("create_quest".equals(name)) return true;
        if (!"pack_route".equals(name) && !"goal_guidance".equals(name)) return false;
        String value = planningAction(args);
        if (value == null) return false;
        // The route's state is checked in code before planning starts, and the workflow is in the rules:
        // pack_route read/begin and goal_guidance read have nothing left to do here.
        return "pack_route".equals(name) ? "select".equals(value) : "save".equals(value);
    }

    private static String planningAction(JsonObject args) {
        if (!args.has("action")) return "read";
        var action = args.get("action");
        return action.isJsonPrimitive() && action.getAsJsonPrimitive().isString() ? action.getAsString().trim() : null;
    }

    static boolean isGuidanceWrite(String name, JsonObject args) {
        return "create_quest".equals(name) || ("goal_guidance".equals(name) && "save".equals(planningAction(args)));
    }

    static String automaticQuestAuthorityError(boolean serverAvailable) {
        return serverAvailable ? null
                : "Error: server quest authority is unavailable; automatic quest was not created.";
    }

    /** Fails before the mutation supplier runs; submitting later still does not confirm server acceptance. */
    static String executeAutomaticQuestCreate(boolean serverAvailable, java.util.function.Supplier<String> create) {
        String error = automaticQuestAuthorityError(serverAvailable);
        return error == null ? create.get() : error;
    }

    private static String planningToolGateError(CompanionState state, java.util.function.BooleanSupplier current,
                                                String name, JsonObject args) throws java.io.IOException {
        var context = AisysMod.companion();
        if (current == null || !current.getAsBoolean() || state == null || state.isReadOnly() || context == null
                || !context.isActivated() || context.state() != state)
            return "Error: automatic planning binding changed; no action was performed.";
        if (!permitsPlanningTool(name, args)) return "Error: tool is not authorized for automatic planning.";
        var saved = PackRouteTool.store(state).snapshot();
        if (saved.paused()) return "Error: automatic planning is paused; no action was performed.";
        if ("track_quest".equals(name) && QuestStore.forCurrentWorld().trackingPaused())
            return "Error: task tracking is paused; the player's manual stop was preserved and no task was selected.";
        if ("create_quest".equals(name)) {
            String authorityError = automaticQuestAuthorityError(com.minesystem.client.ClientQuestAuthority.canReachServer());
            if (authorityError != null) return authorityError;
            String policyError = initialTaskPolicyError(args);
            if (policyError != null) return policyError;
        }
        if (isGuidanceWrite(name, args)) {
            GoalSet set = GoalRegistry.find(state.goals().goalSetId);
            String goal = args.has("goal_id") && args.get("goal_id").isJsonPrimitive()
                    ? args.get("goal_id").getAsString() : "";
            String error = guidanceWriteError(set, state.goals(), saved, QuestStore.forCurrentWorld().list(),
                    goal, "create_quest".equals(name));
            if (error != null) return error;
        }
        return null;
    }

    /**
     * Planning reads that run on the agent worker, checked on the client thread before and after: the
     * encyclopedia (network) and find_recipes, which hops to the client thread itself only for the parts
     * that need it. Both are read-only.
     */
    public static final java.util.Set<String> WORKER_READS = java.util.Set.of("wiki_query", "mcmod_query", "find_recipes");

    /** Runs encyclopedia HTTP calls and recipe queries on the agent worker between client-thread authorization checks. */
    public static String executePlanningLookup(CompanionState state, java.util.function.BooleanSupplier current,
                                               String name, JsonObject args, java.util.function.Supplier<String> execute) {
        if (!WORKER_READS.contains(name))
            return "Error: only encyclopedia lookups and recipe queries may use the worker-thread planning path.";
        Minecraft mc = Minecraft.getInstance();
        if (mc != null && mc.isSameThread())
            return "Error: encyclopedia lookup was refused on the client thread; no request was made.";
        String unavailable = "Error: client is unavailable; encyclopedia lookup was not performed.";
        String before = QuestStore.onClientThread(() -> {
            try { return planningToolGateError(state, current, name, args); }
            catch (java.io.IOException | RuntimeException failure) {
                return "Error: automatic planning state is unavailable; no lookup was performed.";
            }
        }, unavailable);
        if (before != null) return before;

        return dispatchPlanningLookup(before, execute, () -> QuestStore.onClientThread(() -> {
            try { return planningToolGateError(state, current, name, args); }
            catch (java.io.IOException | RuntimeException failure) {
                return "Error: automatic planning state is unavailable after the lookup.";
            }
        }, unavailable));
    }

    static String dispatchPlanningLookup(String before, java.util.function.Supplier<String> execute,
                                         java.util.function.Supplier<String> recheck) {
        if (before != null) return before;
        String output;
        try { output = execute.get(); }
        catch (RuntimeException failure) { output = "Error: encyclopedia lookup failed before completion."; }
        String after;
        try { after = recheck.get(); }
        catch (RuntimeException failure) { after = "Error: automatic planning context could not be rechecked."; }
        return after == null ? (output == null ? "" : output)
                : "Error: automatic planning context changed during the encyclopedia lookup; the result was discarded and no success was confirmed.";
    }

    /** Rechecks owner, pause, selected goal and duplicate tasks on the actual game-thread handoff. */
    public static String executePlanningTool(CompanionState state, java.util.function.BooleanSupplier current,
                                             String name, JsonObject args, java.util.function.Supplier<String> execute) {
        return QuestStore.onClientThread(() -> {
            try {
                String error = planningToolGateError(state, current, name, args);
                if (error != null) return error;
                if ("create_quest".equals(name))
                    return executeAutomaticQuestCreate(com.minesystem.client.ClientQuestAuthority.canReachServer(),
                            () -> PackRouteTool.withTurnState(state, current, () -> {
                                try (var advice = com.minesystem.affinity.AdvicePublication.beginPlanned(state)) {
                                    String output = execute.get();
                                    if (output != null && !output.isBlank() && !output.startsWith("Error")) {
                                        advice.published(state, System.currentTimeMillis());
                                    }
                                    return output;
                                }
                            }));
                if ("query_goals".equals(name))
                    return GoalTools.withPlanningReadOnly(() -> PackRouteTool.withTurnState(state, current, execute));
                return PackRouteTool.withTurnState(state, current, execute);
            } catch (java.io.IOException | RuntimeException unavailable) {
                return "Error: automatic planning state is unavailable; no success was confirmed.";
            }
        }, "Error: client is unavailable; automatic planning was not performed.");
    }

    static String guidanceWriteError(GoalSet set, GoalProgress progress, PackRouteStore.Snapshot route,
                                     java.util.List<Quest> quests, String goal, boolean create) {
        if (set == null || progress == null || route.paused() || route.summary().isBlank()
                || !PackRouteTool.matchesSaved(set, route.fingerprint())) return "Error: a current unpaused route is required.";
        if (!create && !PackRouteTool.hasCurrentGoal(set, progress)) {
            BaseGoal candidate = goal == null ? null : set.node(goal);
            if (candidate == null || progress.isCompleted(goal) || !GoalRegistry.modsPresent(candidate.requiresMod)
                    || progress.available(set).stream().noneMatch(g -> g.id.equals(goal))) {
                return "Error: the selected goal is not currently unlocked; it was preserved.";
            }
            return null;
        }
        if (!PackRouteTool.hasCurrentGoal(set, progress) || !goal.equals(progress.routeGoalId)) return "Error: only the current selected goal may receive automatic guidance.";
        if (progress.available(set).stream().noneMatch(g -> g.id.equals(goal))) return "Error: the selected goal is not currently unlocked; it was preserved.";
        if (create && hasGuidanceTask(set, progress, quests)) return "An existing guiding task for the current goal was preserved; no duplicate was created.";
        if (create && (progress.routeSummary == null || progress.routeSummary.isBlank())) return "Error: save the selected goal execution plan before creating its first task.";
        return null;
    }

    /** Initial guidance is observational: it cannot grant rewards or consume player inventory. */
    /**
     * Step kinds the detection engine (or the FTB server) completes by itself; see tasks.Step.
     *
     * <p>craft and smelt are absent from the message but still accepted: the model may write one,
     * and it is stored as collect (see {@code Step#storedType}), so it is converted below rather
     * than refused.
     */
    static final java.util.List<String> CHECKABLE_STEP_TYPES = java.util.List.of(
            "collect", "place", "kill", "visit", "advancement", "xp", "ftb_task", "ftb_quest");

    static String initialTaskPolicyError(JsonObject args) {
        for (String key : java.util.List.of("reward", "rewards")) {
            var value = args.get(key);
            if (value != null && !value.isJsonNull() && (!value.isJsonPrimitive()
                    || !value.getAsJsonPrimitive().isString() || !value.getAsString().isBlank()))
                return "Error: automatic initial tasks cannot add rewards.";
        }
        var steps = args.get("steps");
        if (steps == null || !steps.isJsonArray() || steps.getAsJsonArray().isEmpty())
            return "Error: an automatic initial task needs at least one actionable step.";
        for (var step : steps.getAsJsonArray()) {
            if (!step.isJsonObject()) return "Error: automatic task steps must be objects.";
            // A step nothing can check ("读完任务书的说明") never completes: the task stays open for good.
            var type = step.getAsJsonObject().get("type");
            String raw = type != null && type.isJsonPrimitive() ? type.getAsString() : "";
            String kind = com.minesystem.tasks.Step.storedType(raw);
            if (!CHECKABLE_STEP_TYPES.contains(kind))
                return "Error: 自动任务的每一步都必须是游戏能自动检测的类型（" + String.join("、", CHECKABLE_STEP_TYPES)
                        + "）；「" + (kind.isEmpty() ? "未写类型" : kind) + "」检测不到，用户完成了也勾不上。"
                        + "阅读任务书、了解机制这类事不写成步骤，可以写进任务说明。";
            var consume = step.getAsJsonObject().get("consume");
            if (consume != null && !consume.isJsonNull() && (!consume.isJsonPrimitive()
                    || !consume.getAsJsonPrimitive().isBoolean() || consume.getAsBoolean()))
                return "Error: automatic initial tasks cannot consume player inventory.";
            var targetEl = step.getAsJsonObject().get("target");
            String targetVal = targetEl != null && targetEl.isJsonPrimitive() ? targetEl.getAsString() : "";
            if (com.minesystem.conditions.Targets.containsFilterPlaceholder(targetVal))
                return "Error: step target '" + targetVal + "' is an FTB filter placeholder, not a real item. "
                        + "Use #namespace:tag, pipe-separated alternatives (a:x|b:y), a concrete item id, or ftb_quest.";
        }
        return null;
    }

    /** Retained independently of task need so a busy main conversation cannot lose completion events. */
    static final class PendingEvent<T> {
        private T value;
        void offer(T next) { value = next; }
        T peek() { return value; }
        void acknowledge(T expected) { if (value == expected) value = null; }
        void reset() { value = null; }
    }


    /** Fixed flags only; concise pure read appended to main-turn situation (no imperative chatter). */
    public static String environmentContext(CompanionState state, boolean running) {
        String status = "unknown", paused = "unknown";
        if (state != null && state.goals() != null) try {
            GoalSet set = GoalRegistry.find(state.goals().goalSetId);
            var saved = PackRouteTool.store(state).snapshot();
            status = set == null ? "unknown" : Boolean.toString(!saved.summary().isBlank() && PackRouteTool.matchesSaved(set, saved.fingerprint()));
            paused = Boolean.toString(saved.paused());
        } catch (java.io.IOException | RuntimeException unavailable) { /* Unknown is not missing. */ }
        return "\n整合包路线状态：saved_current_route=" + status + "; analysis_running=" + running + "; planning_paused=" + paused + "。";
    }

    static String terminalNotice(AgentLoop.TurnStatus status, boolean currentSavedResult, boolean savedThisSession) {
        if (currentSavedResult && savedThisSession && status != AgentLoop.TurnStatus.CANCELLED)
            return "整合包发展路线结果已保存，可在目标页点击“整包路线结果”查看。临时分析上下文已丢弃；系统将自动读取路线、核实目标并安排首个任务。";
        if (status == AgentLoop.TurnStatus.CANCELLED)
            return "独立路线分析已停止，过程上下文已丢弃；已有路线、目标与进度保留。可要求重新分析。";
        if (status == AgentLoop.TurnStatus.TRUNCATED || status == AgentLoop.TurnStatus.ERROR)
            return "独立路线分析没能完成，已停止自动重试；已完成的步骤保留。重新进入世界，或要求重新分析路线时，会从没完成的那一步接着做。";
        if (currentSavedResult) return "已沿用现有整合包发展路线；本轮未重新保存，系统会继续核实下一步。";
        return "独立路线分析尚未完成，过程上下文已丢弃；将稍后重试，也可要求重新分析或暂停自动规划。";
    }

    private static void notice(Minecraft mc, String text) {
        if (text != null && !text.isBlank()) {
            com.mojang.logging.LogUtils.getLogger().info("[minesystem] planning notice: {}", text);
        }
    }

    static final int MAX_PLANNING_ATTEMPTS = 2;

    /** Read per attempt so Forge config changes take effect without restarting the client. */
    static int maxPlanningAttempts() {
        return planningAttemptLimit(() -> com.minesystem.config.AisysConfig.PLANNING_MAX_ATTEMPTS.get(),
                MAX_PLANNING_ATTEMPTS);
    }

    /** Zero disables the bound; an unavailable config uses the shipped default. */
    static int planningAttemptLimit(java.util.function.IntSupplier configured, int fallback) {
        try { return Math.max(0, configured.getAsInt()); }
        catch (RuntimeException | LinkageError notLoaded) { return Math.max(0, fallback); }
    }

    static boolean tooManyAttempts(int unfinished, int max) { return max > 0 && unfinished >= max; }

    private static void planningGaveUp(Minecraft mc, int allowed) {
        com.mojang.logging.LogUtils.getLogger().warn(
                "[minesystem] automatic planning gave up after {} unfinished attempts", allowed);
        if (mc != null) notice(mc, com.minesystem.knowledge.ReceiptText.t(
                "minesystem.planning.gaveUp", allowed));
    }

    enum AttemptOutcome { FAILURE, SETTLED, CANCELLED, STALE, NOT_ADMITTED, WAITING }
    record AttemptDecision(int attempts, boolean atLimit, boolean shouldNotify) { }

    /** In-memory consecutive failures keyed by owner, saved route revision and authoritative completions. */
    static final class Attempts {
        private final java.util.Map<String, Integer> unfinished = new java.util.HashMap<>();
        private final java.util.Set<String> notified = new java.util.HashSet<>();

        synchronized AttemptDecision finish(String key, AttemptOutcome outcome, int max) {
            if (outcome == AttemptOutcome.SETTLED) {
                unfinished.remove(key);
                notified.remove(key);
                return new AttemptDecision(0, false, false);
            }
            if (outcome == AttemptOutcome.FAILURE)
                unfinished.put(key, unfinished.getOrDefault(key, 0) + 1);
            return check(key, max);
        }

        synchronized AttemptDecision check(String key, int max) {
            int count = unfinished.getOrDefault(key, 0);
            if (!tooManyAttempts(count, max)) {
                notified.remove(key);
                return new AttemptDecision(count, false, false);
            }
            return new AttemptDecision(count, true, notified.add(key));
        }

        synchronized int count(String key) { return unfinished.getOrDefault(key, 0); }

        synchronized void reset() { unfinished.clear(); notified.clear(); }
    }

    /** One in-flight attempt per stable route binding, with delayed retry and a cancellation/limit latch. */
    static final class Gate {
        static final long DEFAULT_RETRY_DELAY_MS = 300_000L;
        private enum StopCause { NONE, CANCELLED, ATTEMPT_LIMIT }
        private final long retryDelayMs;
        private String key = "";
        private boolean inFlight;
        private long retryAt;
        private StopCause stopCause = StopCause.NONE;

        Gate() { this(DEFAULT_RETRY_DELAY_MS); }

        Gate(long retryDelayMs) { this.retryDelayMs = Math.max(0L, retryDelayMs); }

        synchronized boolean claim(String next, boolean needed, boolean paused, boolean busy, long now) {
            if (!next.equals(key)) {
                key = next; retryAt = 0; inFlight = false; stopCause = StopCause.NONE;
            }
            if (!needed || paused || busy || inFlight || now < retryAt) return false;
            inFlight = true; return true;
        }

        synchronized void finish(String expected, long now, boolean stopped) {
            if (!key.equals(expected)) return;
            inFlight = false;
            stopCause = stopped ? StopCause.CANCELLED : StopCause.NONE;
            retryAt = stopped ? Long.MAX_VALUE : now + retryDelayMs;
        }

        synchronized void reject(String expected, long now) {
            if (!key.equals(expected)) return;
            inFlight = false;
            stopCause = StopCause.NONE;
            retryAt = now + retryDelayMs;
        }

        synchronized void release(String expected, long now) {
            if (!key.equals(expected)) return;
            inFlight = false;
            if (stopCause == StopCause.NONE) retryAt = now;
        }

        synchronized void stopForAttemptLimit(String expected, long now) {
            if (!key.equals(expected)) return;
            inFlight = false;
            stopCause = StopCause.ATTEMPT_LIMIT;
            retryAt = Long.MAX_VALUE;
        }

        synchronized void resumeAfterAttemptLimit(String expected, int attempts, int max) {
            if (!key.equals(expected) || stopCause != StopCause.ATTEMPT_LIMIT
                    || tooManyAttempts(attempts, max)) return;
            stopCause = StopCause.NONE;
            retryAt = 0;
        }

        synchronized void reset() {
            key = ""; inFlight = false; retryAt = 0; stopCause = StopCause.NONE;
        }
    }
}
