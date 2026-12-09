# 自定义行为技能（Skills Markdown）

MineSystem 内置轻量级 **Skill 系统**：系统平时只看到一份极短的技能目录（节省 Prompt Token），需要执行特定复杂流程时才通过 `load_skill` 按需加载对应 `.md` 正文；主动聊天场景则按 `mode: scene_proactive` 自动挂载观察指南。

**最大亮点**：`config/minesystem/skills/*.md` 支持 **2 秒自动热重载**，写完保存立刻在下一轮对话中生效，无需重启游戏。

---

## 一、目录位置与内置技能

- **存放目录（客户端）**：`config/minesystem/skills/*.md`（仅扫描该目录顶层 `.md` 文件，不递归子目录；UTF-8 编码，自动剥离 BOM）。
- **内置 4 份默认技能**（客户端首次启动自动释放缺失文件，**绝不覆盖**已存在的文件）：

| 文件 / `id` | 默认 `mode` | 用途 |
| :--- | :--- | :--- |
| `crafting_lookup.md` | `on_demand` | 合成与加工路线查证流程（配合 JEI `find_recipes`、`item_info`、`make_card`） |
| `mod_concept_lookup.md` | `on_demand` | 模组附魔、药水与机制概念查证流程 |
| `goal_and_quest_ops.md` | `on_demand` | 目标路线选择与任务调整操作规范 |
| `proactive_chat.md` | `scene_proactive` | 主动开口时的观察策略与找话题指南（配合受限只读工具集 `item_info` / `list_inventory` / `query_quests` / `player_status`，最多 1 轮观察） |

---

## 二、Markdown Frontmatter Schema（`SkillStore.java`）

Frontmatter 为**可选项**，仅当文件以 `---\n` 开头且包含闭合 `\n---` 时解析；闭合行之后的全部正文即为注入模型的技能内容。

```markdown
---
id: gregtech_voltage_check
summary: 格雷科技电压与线缆核查
trigger: 宿主询问格雷科技机器爆炸、电压等级、线缆损耗或能量仓搭配时
mode: on_demand
---

# 格雷科技电压与线缆核查流程

1. 先用 `item_info` 查看目标机器或线缆的 tooltip，确认额定电压（LV/MV/HV/EV...）与安培数。
2. 明确提醒：机器接高于额定电压的电源会直接爆炸；未覆盖橡胶的裸线有电击风险。
3. 超过 3 步的供电或产线拓扑请用 `make_card` 整理成知识卡，对话里只给核心结论。
```

### 字段与别名表

| 规范字段 | 支持的 Frontmatter 键名 | 默认 / 回退规则 | 允许值与说明 |
| :--- | :--- | :--- | :--- |
| `id` | `id`、`name` | 文件名去 `.md` 后去空格转小写 | 不可为空（为空则跳过该文件）；大小写不敏感 |
| `summary` | `summary`、`title` | 正文第一行 Markdown `#` 标题（去 `#`），再否则取 `id` | 玩家界面工具条显示为 `翻阅指南：<summary>` |
| `trigger` | `trigger`、`description` | 回退 `summary` | 写入稳定系统提示词目录行 `- <id>：<trigger>`，决定模型何时调用 `load_skill` |
| `mode` | `mode` | `"on_demand"` | 仅识别以下 3 种（不区分大小写；写错会静默回退 `"on_demand"`）：<br>- `on_demand`：进入系统提示词目录与 `load_skill` 枚举，按需拉取<br>- `scene_proactive`：自动拼接进主动聊天指令（多份以 `\n\n` 连接）<br>- `disabled`：完全禁用 |

---

## 三、覆盖、禁用与热重载细节

1. **新增自定义技能**：直接在 `config/minesystem/skills/` 下新建 `<my_skill>.md`，保存 2 秒后即可在下一轮对话中被系统发现并按需调用。
2. **覆盖内置技能**：
   - 直接编辑对应的 `crafting_lookup.md` 等内置文件即可持久化生效；
   - 或在排序靠后的新 `.md` 中声明相同 `id`（加载顺序为：4 个内置文件名优先，其次自定义文件按小写文件名字典序；后加载的同 `id` 会覆盖前者）。
3. **永久禁用内置技能（防踩坑！）**：
   - **不要直接删除内置 `.md` 文件**——删掉只在当前游戏会话中生效，下次启动客户端时 `seedMissing()` 会重新释放一份默认文件。
   - 正确做法：保留文件，将 Frontmatter 中的 `mode` 改为 **`disabled`**（或清空正文）。
   - 若把 `proactive_chat.md` 设为 `mode: disabled`，主动开口将自动回退到 `PromptSettings.proactiveNoTools`（不调用观察工具，只直接说话）。
4. **长度与提示词缓存建议**：
   - 代码对技能数量和正文长度没有硬上限，但 `on_demand` 的 `trigger` 会常驻每轮系统提示词，建议保持在 **25–50 字以内**，正文控制在 **300–1200 字以内**。
   - 修改 `on_demand` 技能的 `id` / `trigger` 会刷新系统提示词前缀，仅会导致紧接着的下一轮重建一次大模型 Prompt Cache，之后恢复稳定命中。
