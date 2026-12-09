# 自定义目标线、预设任务线与 FTB Quests 联动

本文档涵盖 MineSystem 中与「进度推进」相关的三类配置与联动机制：

1. **整合包目标线（GoalSet）**：`config/minesystem/presets/goals/*.json`（供系统识别长线里程碑、拆解阶段任务与分析整包路线）
2. **预设任务线（QuestLine）**：`config/minesystem/presets/quests/*.json`（手工编写固定步骤与奖励的整合包任务）
3. **FTB Quests 自动导入**：服务端启动时将 `config/ftbquests/quests/chapters/*.snbt` 自动编译为目标线 `ftb.json`

> **关键区别**：完成「任务（Quest）」**不会**自动完成所关联的「目标（Goal）」；目标仅在自身 `completion` / `completions` 条件被游戏内客观满足（或 FTB 进度同步）时完成。

---

## 一、目录位置与生效方式

| 配置类型 | 路径（相对于游戏/服务端根目录） | 读取端 | 热重载方式 |
| :--- | :--- | :--- | :--- |
| 自定义目标线 | `config/minesystem/presets/goals/*.json` | 服务端（独立服登录时自动压缩下发给客户端） | **无热重载命令**：修改后需重启服务端（独立服客户端需重连） |
| 自定义任务线 | `config/minesystem/presets/quests/*.json` | 服务端 | `/minesystemserver quests reload`（需 OP 权限等级 2） |
| FTB Quests 源目录 | `config/ftbquests/quests/chapters/*.snbt` | 服务端（`ServerStartingEvent` 自动导入） | 修改 SNBT 后重启服务端，自动比对哈希刷新 `goals/ftb.json` |
| 世界进度账本（勿手改） | `<world>/data/minesystem_quests.dat` | 服务端权威保存 | 运行时自动读写 |

> **单机与联机注意**：
> - `minesystem` 默认**不内置**任何 `goals/*.json` 或 `quests/*.json` 预设。
> - 多人独立服上，服务端在玩家登录时通过 `GoalDefinitionPacket` 将 `config/minesystem/presets/goals/*.json` 全量下发给客户端并覆盖客户端本地列表（单文件上限 **8 MiB 未压缩** / **约 2.08 MB GZIP 压缩后**，文件名 ≤ 128 字符，超限会跳过）。
> - 整合包作者只需将自定义目标线与任务线放进服务端（或单机整合包）的 `config/minesystem/presets/` 目录即可。

---

## 二、自定义目标线（`config/minesystem/presets/goals/*.json`）

目录内所有 `.json` 文件（不区分大小写）按**文件名字典序**加载。若多个文件声明相同 `id`，后加载的文件会覆盖前者。

### 2.1 顶层结构（`GoalSet`）

| 字段 | 类型 | 必填 | 默认值 | 说明 |
| :--- | :--- | :--- | :--- | :--- |
| `id` | `string` | **是** | `""` | 目标线唯一 ID，留空将被直接跳过 |
| `title` | `string` | 推荐 | `""` | 目标线显示标题 |
| `desc` | `string` | 否 | `""` | 目标线简介 |
| `requiresMod` | `string[]` | 否 | `[]` | 模组前置列表（如 `["mekanism"]`）；全部加载后此目标线才可见 |
| `chapters` | `Chapter[]` | 否 | `[]` | 章节分组与排序；留空视为单一未命名分组 |
| `nodes` | `BaseGoal[]` | **是** | `[]` | 有向目标节点图 |
| `importedHash` | `string` | 否 | `""` | **手写文件请勿填写**（仅 `FtbImport` 自动写入用于缓存校验） |

### 2.2 章节对象（`chapters[]`）

| 字段 | 类型 | 默认值 | 说明 |
| :--- | :--- | :--- | :--- |
| `id` | `string` | `""` | 章节 ID（空值会被忽略）；若节点引用了未在 `chapters` 中声明的章节 ID，系统会自动补建并排在末尾 |
| `title` | `string` | `""` | 章节标题（支持语言键与物品 ID 自动解析，会自动剥离 `&`/`§` 颜色码） |
| `order` | `int` | `0` | 显示顺序，数值越小越靠前 |
| `desc` | `string` | `""` | 章节说明 |

### 2.3 目标节点对象（`nodes[]` / `BaseGoal`）

| 字段 | 类型 | 必填 | 默认值 | 说明 |
| :--- | :--- | :--- | :--- | :--- |
| `id` | `string` | **是** | `""` | 节点 ID，在当前 `GoalSet` 内必须唯一 |
| `title` | `string` | 推荐 | `""` | 节点标题（支持 `{lang.key}`、语言键和 `ns:item ×N` 解析） |
| `desc` | `string` | 否 | `""` | 节点说明 |
| `chapter` | `string` | 否 | `""` | 所属章节 `id` |
| `requires` | `string[]` | 否 | `[]` | 前置节点 `id` 列表（仅限同一 `GoalSet` 内） |
| `minRequired` | `int` | 否 | `0` | 前置满足数：`<= 0` 或 `>= requires.length` 表示需全部完成；`1` 表示任选其一；`N` 表示满足任意 N 项 |
| `branch` | `string` | 否 | `""` | 互斥分支组名；同一分支组内完成或选定一项后，其余同组节点锁定 |
| `completion` | `Completion` | 否 | `manual` | 单条件写法；当 `completions` 为空时生效 |
| `completions` | `Completion[]` | 否 | `[]` | 多条件写法（需**全部**满足）；非空时优先于 `completion` |
| `rewards` | `Reward[]` | 否 | `[]` | 完成该目标后一次性发放的奖励（结构见第四节） |
| `taskHints` | `string` | 否 | `""` | 给 AI 拆解任务时的提示说明 |
| `information` | `string` | 否 | `""` | 供系统只读检索的补充资料文本 |
| `requirementItems` | `string[]` | 否 | `[]` | 展示/检索用前置物品 ID 或 `#tag`（不含 NBT） |
| `rewardItems` | `string[]` | 否 | `[]` | 展示/检索用奖励物品 ID 或 `#tag` |
| `optional` | `boolean` | 否 | `null` | 设为 `true` 标记为可选/支线节点 |
| `requiresMod` | `string[]` | 否 | `[]` | 单节点级模组前置 |
| `x`, `y` | `number` | 否 | `null` | 可选节点图坐标 |
| `ftbQuestId` | `string` | 否 | `""` | **手写目标请留空**！非空会将其标记为 FTB 托管节点，本地与服务端均拒绝独立推进或直接发奖 |

### 2.4 目标完成条件（`Completion`）

```json
{
  "type": "collect",
  "target": "minecraft:iron_ingot",
  "amount": 16
}
```

| 字段 | 类型 | 默认值 | 说明 |
| :--- | :--- | :--- | :--- |
| `type` | `string` | `"manual"` | 条件类型，见第三节完整列表 |
| `target` | `string` | `""` | 目标表达式，见第三节匹配规则 |
| `amount` | `int` | `1` | 需求数量，运行时强制 `>= 1` |
| `originalType` | `string` | `""` | 可选原始类型标记（如 `"checkmark"`；若所有条件均为 `checkmark`，完成时静默不弹横幅通知） |

### 2.5 目标线加载期自检警告（`GoalSet.validate()`）

以下问题不会阻断加载，但会在日志输出警告并可能造成死路，**编写或 Agent 生成时必须全部规避**：
1. 节点缺少或空白 `id`。
2. 同一个 `GoalSet` 内存在重复的节点 `id`。
3. `requires` 引用了不存在的节点 `id`。
4. 非分支节点（或不同分支组节点）将某个 `branch` 组内的节点写进 `requires`（会导致不可达死路）。
5. 同一个 `branch` 组内的兄弟节点拥有不一致的 `requires` 列表。

### 2.6 最小可运行目标线模板

保存为 `config/minesystem/presets/goals/tech_starter.json`：

```json
{
  "id": "tech_starter",
  "title": "工业起步路线",
  "desc": "从原版熔炼过渡到基础工业机器的示例目标线。",
  "requiresMod": [],
  "chapters": [
    { "id": "ch1", "title": "第一章：铁器时代", "order": 1, "desc": "准备初期金属与基础工作台" },
    { "id": "ch2", "title": "第二章：进入下界", "order": 2, "desc": "获取烈焰与石英资源" }
  ],
  "nodes": [
    {
      "id": "get_iron",
      "chapter": "ch1",
      "title": "收集首批铁锭",
      "desc": "采掘并熔炼 16 个铁锭作为起步金属。",
      "completion": { "type": "collect", "target": "minecraft:iron_ingot", "amount": 16 },
      "requirementItems": ["minecraft:iron_ingot"],
      "taskHints": "引导用户先做石镐挖铁矿并用熔炉烧制。",
      "rewards": [
        { "id": "r1", "type": "points", "amount": 40, "note": "铁器起步积分" }
      ]
    },
    {
      "id": "branch_blast",
      "chapter": "ch1",
      "title": "高炉路线",
      "desc": "制作并放置一台高炉加速矿石熔炼。",
      "requires": ["get_iron"],
      "branch": "smelt_choice",
      "completion": { "type": "place", "target": "minecraft:blast_furnace", "amount": 1 },
      "rewards": [
        { "id": "r1", "type": "item", "target": "minecraft:coal", "amount": 32 }
      ]
    },
    {
      "id": "branch_smoker",
      "chapter": "ch1",
      "title": "烟熏炉路线",
      "desc": "制作并放置一台烟熏炉保障食物供给。",
      "requires": ["get_iron"],
      "branch": "smelt_choice",
      "completion": { "type": "place", "target": "minecraft:smoker", "amount": 1 },
      "rewards": [
        { "id": "r1", "type": "item", "target": "minecraft:cooked_beef", "amount": 16 }
      ]
    },
    {
      "id": "enter_nether",
      "chapter": "ch2",
      "title": "踏入下界",
      "desc": "搭建传送门并进入下界。",
      "requires": ["get_iron"],
      "completions": [
        { "type": "visit", "target": "minecraft:the_nether", "amount": 1 },
        { "type": "collect", "target": "minecraft:quartz", "amount": 16 }
      ],
      "rewards": [
        { "id": "r1", "type": "points", "amount": 100, "note": "下界开拓奖励" },
        { "id": "r2", "type": "xplevel", "amount": 5 }
      ]
    }
  ]
}
```

---

## 三、条件检测引擎与 Target 匹配语法（目标 & 任务共用）

### 3.1 全部 9 种内置条件类型（`Checks.java`）

| `type` | 累计语义 | 检测方式 | 归属端 | 说明 |
| :--- | :--- | :--- | :--- | :--- |
| `collect` | `STATE`（高水位，消耗不回退） | 1 秒轮询主背包（`inventory.items`，不含副手/护甲） | 客户端观察 -> 服务端核验 | 统计满足 `target` 的物品总数 |
| `craft` | `COUNTER`（单调累加） | 事件驱动（`ItemCraftedEvent`） | **仅服务端权威** | 合成物品时累加产物堆叠数（注：AI 自建任务存盘时会将 `craft`/`smelt` 迁移为 `collect`，但预设任务线与目标线保留原事件计数） |
| `smelt` | `COUNTER` | 事件驱动（`ItemSmeltedEvent`） | **仅服务端权威** | 从熔炉取出烧制产物时累加数量 |
| `place` | `COUNTER` | 事件驱动（`EntityPlaceEvent`） | **仅服务端权威** | 玩家放置方块时 +1 |
| `kill` | `COUNTER` | 事件驱动（`LivingDeathEvent`，含弹射物归属） | **仅服务端权威** | 击杀非玩家生物时 +1 |
| `visit` | `FLAG`（达成即 1） | 1 秒轮询位置/维度/群系 | 客户端观察 -> 服务端核验 | 到达指定维度、群系或高度以下 |
| `advancement` | `FLAG` | 事件驱动（`AdvancementEvent`） | **仅服务端权威** | 达成指定进度或单个进度判据 |
| `xp` | `COUNTER` | 事件驱动（`PickupXp`） | **仅服务端权威** | 拾取经验球累加经验值（忽略 `target`） |
| `manual` | `FLAG`（不自动检测） | 不自动完成 | — | `custom`、`chat` 及任意未知类型均安全回退为 `manual` |

> **FTB 专用步骤类型**（仅限绑定 FTB 目标时使用，手写普通目标/任务不要使用）：
> - `ftb_task`（匹配 FTB 勾选任务 16 进制 ID，要求 `amount: 1`, `consume: false`）
> - `ftb_quest`（匹配 FTB 任务节点 16 进制 ID，要求 `amount: 1`, `consume: false`）

### 3.2 `target` 目标匹配语法（`Targets.java`）

| 条件类型 | 支持写法 | 示例 | 注意事项 |
| :--- | :--- | :--- | :--- |
| **物品**（`collect` / `craft` / `smelt`） | `ns:path`、`#ns:tag`、管道符 OR `a\|b\|c` | `"#forge:ingots/iron"`、`"minecraft:coal\|minecraft:charcoal"` | 禁止写 `itemfilters:*` 或 `ftbfiltersystem:*` 占位符（会被直接拒绝）；建议始终带命名空间，避免裸名跨模组歧义 |
| **方块**（`place`） | `ns:path`、`#ns:tag`、管道符 OR `a\|b\|c` | `"minecraft:blast_furnace\|minecraft:smoker"`、`"#minecraft:beds"` | **必须带命名空间**，不支持裸名回退 |
| **实体**（`kill`） | `"any_hostile"`（任意敌对生物）、`"any"`、`#ns:tag`、`ns:path`、裸路径名 | `"any_hostile"`、`"minecraft:blaze"`、`"#minecraft:skeletons"` | 不支持管道符 `\|` |
| **到达**（`visit`） | `"y_below_<整数>"`、`"biome:<群系>"`、维度 ID 或维度后缀 | `"y_below_0"`、`"biome:minecraft:deep_dark"`、`"minecraft:the_nether"`、`"the_end"` | 带 `:` 且不以 `biome:` 开头时仅匹配维度 ID |
| **进度**（`advancement`） | `ns:path` 或 `ns:path#criterion` | `"minecraft:story/mine_diamond"`、`"minecraft:story/iron_tools#iron_pickaxe"` | 进度 ID 不区分大小写；`#` 后判据名精确区分大小写 |

---

## 四、预设任务线（`config/minesystem/presets/quests/*.json`）与奖励（`Reward`）

预设任务线用于整合包作者提供**结构固定的精选任务**（与 AI 动态创建的任务互补）。预设任务不可被 AI 或玩家随意删除或篡改。

### 4.1 `QuestLine` 结构

| 字段 | 类型 | 必填 | 说明 |
| :--- | :--- | :--- | :--- |
| `id` | `string` | **是** | 任务线 ID；留空跳过。重复 ID 时后加载文件覆盖并输出警告 |
| `title` | `string` | 推荐 | 任务线标题 |
| `desc` | `string` | 否 | 任务线描述 |
| `requiresMod` | `string[]` | 否 | 所需模组 ID 列表，全部加载才启用 |
| `quests` | `Quest[]` | **是** | 任务列表 |

> **自动命名空间规则**：加载时若 `quest.id` 不含 `:`，会自动改写为 `<lineId>:<questId>`；`quest.requires` 中不含 `:` 的前置 ID 也会自动加上 `<lineId>:`；同时强制标记 `quest.source = "line"`。

### 4.2 `Quest` 与 `Step` 字段

#### `Quest`
| 字段 | 类型 | 必填 | 默认值 | 说明 |
| :--- | :--- | :--- | :--- | :--- |
| `id` | `string` | **是** | — | 任务 ID（可写简名，自动拼 `<lineId>:`） |
| `title` | `string` | 推荐 | 同 `id` | 任务标题 |
| `desc` | `string` | 否 | `""` | 任务说明 |
| `requires` | `string[]` | 否 | `[]` | 前置任务 ID 列表 |
| `minRequired` | `int` | 否 | `0` | `<= 0` 全部前置，`1` 任选其一，否则取 `min(minRequired, requires.length)` |
| `goalSetId`, `goalId` | `string` | 否 | `""` | 可选关联的目标线 ID 与目标节点 ID（仅作指引关联） |
| `cardIds` | `string[]` | 否 | `[]` | 可选关联知识卡 ID（最多 6 条，单条 ≤ 64 字符） |
| `steps` | `Step[]` | **是** | `[]` | 至少包含 1 个步骤，否则永远无法完成 |
| `rewards` | `Reward[]` | 否 | `[]` | 完成后发放的奖励列表 |

#### `Step`
| 字段 | 类型 | 必填 | 默认值 | 说明 |
| :--- | :--- | :--- | :--- | :--- |
| `id` | `string` | **是** | — | 步骤 ID（任务内唯一） |
| `type` | `string` | **是** | `"custom"` | 同第三节条件类型（`collect`/`craft`/`smelt`/`place`/`kill`/`visit`/`advancement`/`xp`/`custom`） |
| `target` | `string` | 视类型 | `""` | 同第三节 `target` 规则 |
| `amount` | `int` | 否 | `1` | 需求数量，最小 `1` |
| `desc` | `string` | 推荐 | `""` | 步骤说明（界面渲染上限 160 字符） |
| `consume` | `boolean` | 否 | `false` | 设为 `true` 时，完成该步骤会从玩家背包扣除 `amount` 个匹配物品 |

### 4.3 奖励对象（`Reward`，目标线与任务线通用）

| 字段 | 类型 | 默认值 | 说明 |
| :--- | :--- | :--- | :--- |
| `id` | `string` | `""` | 奖励 ID（同一任务/目标内必须唯一，用于去重发奖） |
| `type` | `string` | `"text"` | `"item"` / `"xp"` / `"xplevel"` / `"command"` / `"points"` / `"text"` |
| `target` | `string` | `""` | `item`：物品 ID；`command`：命令正文（自动剥离前导 `/`）；`points`（AI 任务）：档位 ID；其他类型可留空 |
| `amount` | `int` | `1` | 数量/经验点数/经验等级/系统积分值（`points` 需 `> 0`） |
| `note` | `string` | `""` | 奖励备注或 `text` 奖励展示文字 |

> **权限差异（防踩坑）**：
> - 任务/目标中的 `Reward(type="command")` 在 `ServerRewards.runCommand` 里以**玩家自身权限等级**执行（不会提权到 `permissionLevel`），适合普通玩家可执行命令；若需 OP 提权发放礼包/Buff，请使用**系统积分商店的 `command` 商品**（详见 [03-shop.md](03-shop.md)）。
> - AI 动态创建任务时，除非在 `config/minesystem/shop/tiers.json` 中将 `ai.allowItemRewards` 设为 `true`，否则仅允许按 `tiers.json` 档位发放 `points` 积分奖励，其他奖励类型会被服务端自动拦截。

### 4.4 最小可运行预设任务线模板

保存为 `config/minesystem/presets/quests/starter_line.json`：

```json
{
  "id": "starter_line",
  "title": "开荒补给线",
  "desc": "整合包附带的固定教学与补给任务。",
  "requiresMod": [],
  "quests": [
    {
      "id": "first_wood",
      "title": "收集第一批原木",
      "desc": "砍伐任意原木，准备基础工具。",
      "steps": [
        {
          "id": "s1",
          "type": "collect",
          "target": "#minecraft:logs",
          "amount": 16,
          "desc": "收集 16 个任意原木"
        }
      ],
      "rewards": [
        { "id": "r1", "type": "points", "amount": 20, "note": "开荒启动积分" },
        { "id": "r2", "type": "item", "target": "minecraft:bread", "amount": 8 }
      ]
    },
    {
      "id": "turn_in_coal",
      "title": "上交煤炭样本",
      "desc": "演示带消耗（consume: true）的收集步骤。",
      "requires": ["first_wood"],
      "steps": [
        {
          "id": "s1",
          "type": "collect",
          "target": "minecraft:coal",
          "amount": 8,
          "consume": true,
          "desc": "上交 8 块煤炭"
        }
      ],
      "rewards": [
        { "id": "r1", "type": "points", "amount": 60, "note": "样本提交奖励" },
        { "id": "r2", "type": "xp", "amount": 100 }
      ]
    }
  ]
}
```

保存后在游戏中执行：
```text
/minesystemserver quests reload
```

---

## 五、FTB Quests 自动导入机制

若整合包安装了 FTB Quests 且存在 `config/ftbquests/quests/chapters/*.snbt`：

1. **服务端启动自动导入**：`ServerStartingEvent` 自动解析章节、依赖、任务与奖励，输出到 `config/minesystem/presets/goals/ftb.json`（目标线 ID 固定为 `"ftb"`）。
2. **自动回填进度**：玩家登录时服务端按 FTB Teams 归属自动读取 `<world>/ftbquests/<team-uuid>.snbt` 回填已完成节点（**不会**重复发放奖励）。
3. **归属与防刷保护**：
   - FTB 托管节点（`ftbQuestId` 非空）的所有奖励仍由 FTB Quests 自身领取，MineSystem 不越权发奖。
   - 多人共享 FTB 小队下，他人代完成的 FTB 镜像任务会被服务端标记 `ftbMirroredCompletion = true`，不会白刷好感信任；单人小队或个人队伍则正常归属本人。
4. **不要手工编辑 `ftb.json`**：下次启动检测到 SNBT 哈希变化会被自动覆盖；如需补充自定义目标线，请另建独立文件（如 `custom_goals.json`）。
