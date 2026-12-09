# MineSystem Agent 自定义总入口（AGENTS.md）

> **致 AI Agent**：本目录是 **MineSystem `0.15.243`（Minecraft 1.20.1 Forge · `mod_id: minesystem`）** 面向自定义内容生成的权威参考手册。所有路径、字段名、正则、枚举、上限与生效方式均直接提取自封版源码。**按需只读目标专题文档，严禁凭猜测编造字段或沿用旧模组名 `aisyscompanion`。**

---

## 一、快速任务路由表

根据用户需求，**只读取对应专题文档并只修改目标路径**：

| 用户想要做什么 | 必读文档 | 写入路径 | 生效方式 |
| :--- | :--- | :--- | :--- |
| 创建/修改**系统人格**（性格、说话风格、立绘、表情动画、背景故事、真名、主动开口语境） | [01-personas.md](01-personas.md) | `config/minesystem/presets/personas/<id>/persona.json`（及同目录 `portraits/`、`animations/`、`reference/`） | 重启客户端 |
| 编写/修改**整合包目标线**（章节、节点依赖、互斥分支、完成条件、里程碑奖励） | [02-goals-and-quests.md](02-goals-and-quests.md) | `config/minesystem/presets/goals/<name>.json` | 重启服务端（独立服需重连） |
| 编写/修改**固定预设任务线**（带固定步骤、消耗提交或奖励的任务） | [02-goals-and-quests.md](02-goals-and-quests.md) | `config/minesystem/presets/quests/<name>.json` | `/minesystemserver quests reload` |
| 配置/魔改**系统积分商店**（货币名、AI 积分档位、商品、NBT 道具、命令礼包、限购、解锁门槛） | [03-shop.md](03-shop.md) | `config/minesystem/shop/tiers.json`、`config/minesystem/shop/catalog/*.json` | `/minesystemserver shop reload`（全服热推送） |
| 编写/覆盖/禁用**系统行为技能**（按需查阅手册或主动聊天观察指南） | [04-skills.md](04-skills.md) | `config/minesystem/skills/<id>.md` | **2 秒自动热重载**（无需重启） |
| 调整**跨人格提示词、主动开口冷却、好感阶段锁**或了解五维好感规则 | [05-prompts-proactive-affinity.md](05-prompts-proactive-affinity.md) | `config/minesystem/prompts.json`、`proactive.json`、`affinity_stages.json` | 多数需重启客户端（`proactive.json` 界面修改即时生效） |
| 接入新的 **TTS 语音合成后端**（OpenAI 兼容 HTTP 或本地 Gradio WebUI） | [06-voice-tts.md](06-voice-tts.md) | `config/minesystem/tts/<id>.json` | 重启客户端 |
| 适配模组装甲分级/工作站识别、改动终端配方、编写服务端脚本或对接**本地 MCP** | [07-datapack-and-server.md](07-datapack-and-server.md) | 数据包 `data/minesystem/...`、`config/minesystem-common.toml`、`$DSH_HOME/minesystem-mc-mcp.json` | 数据包 `/reload`；TOML 重启或 `/reload` |

---

## 二、全仓通用铁律（Agent 生成前必检）

1. **命名空间与口径唯一**：
   - 模组 ID、配置目录、数据包命名空间、物品 ID、指令根一律为 **`minesystem`**（例如 `config/minesystem/`、`minesystem:system_link`、`/minesystemserver`），**绝不要写成旧名 `aisyscompanion` 或 `/aisys`**。
   - 游戏内中文统一称呼为**「系统」**，避免混入「伴侣」「伙伴」「同伴」「陪伴者」。
2. **文件编码统一 UTF-8（无 BOM）**：
   - 所有 `.json`、`.md` 文件统一保存为 UTF-8（无 BOM），并在写入后做一次严格 JSON 语法解析检查（无尾逗号、无注释）。
3. **严禁触碰密钥文件**：
   - `config/minesystem/sources.json` 与 `config/minesystem/voice.json` 以及 `$DSH_HOME/minesystem-mc-mcp.json` 含有明文 API Key 或本地认证 Token。**除非用户明确要求且已确认脱敏边界，否则不要读取、打印或复制它们的内容。**
4. **不要手改运行时自动生成/托管文件**：
   - `config/minesystem/presets/goals/ftb.json`（由 FTB Quests 自动覆盖）
   - `<world>/data/minesystem_quests.dat`、`<world>/data/minesystem_shop.dat`（二进制 `SavedData` 账本）
   - `config/minesystem/saves/` 下的存档目录（由模组运行时维护）
5. **客户端与服务端归属边界**：
   - **客户端文件**：`personas/`、`skills/`、`prompts.json`、`proactive.json`、`affinity_stages.json`、`tts/`、`voice.json`、`sources.json`、`minesystem-client.toml`。
   - **服务端权威文件**：`presets/goals/`、`presets/quests/`、`shop/`、`data/minesystem/` 数据包、`minesystem-common.toml`。联机服修改后务必落在**服务端**目录。

---

## 三、高频致命踩坑速查（校验器会直接拒载或静默失效）

- **人格 (`persona.json`)**：
  - `speechExamples` 和 `speechScenes[].line` 里出现的每一个 `[e:xxx]` 表情标签，都**必须在 `expressions` 对象中声明过**，否则 `PersonaValidator` 报 `ERROR` 直接跳过整个人格！
  - 填了非空 `realName` 时，**必须**同时填非空 `realNameFacet`，且该值必须精确匹配 `facets[].title` 中的某一项（当 `schemaVersion` 存在时缺失直接 `ERROR`）。
  - `proactive.affinityGates[]` 中如果写了 `"minValue"` 键（哪怕值是 `null`），校验器都强制要求它是 `[0, 100]` 精确整数；想按档位门控就**完全省略 `minValue` 键**，只写 `minTier`。
  - **美术资源宽高比与编码铁律**：
    - `portraits/avatar.png` 必须是 **`1:1` 正方形**（推荐 `256×256` PNG，勿手裁圆角）；
    - `portraits/still.png` 与 `animations/` 下**全部表情视频/差分图必须保持完全一致的竖图宽高比**（推荐 **`0.63:1`**，即 **`720×1142`**，范围 `0.60~0.75`，头眼位于画布上方 15%–45% 适配顶部对齐裁切），比例不一致会导致切换表情拉伸错位；
    - MP4 表情动画必须是 **偶数尺寸 + `yuv420p` + 无 B 帧 H.264（`-bf 0 -an`）**，且展开为 JPEG 序列后无透明通道，须自带完整背景。
- **目标线与任务线 (`goals/*.json` / `quests/*.json`)**：
  - 手写目标节点**不要填写 `ftbQuestId`**（非空会变为 FTB 托管节点，本地和服务端均拒绝独立推进/发奖）。
  - `branch` 互斥分支组内所有兄弟节点的 `requires` 必须完全一致，且其他普通节点不得将分支组内节点写进 `requires`。
  - 目标/任务里的 `Reward(type="command")` **以玩家自身权限执行**（不提权）；需要 OP 提权发物品/Buff 请放进商店 `command` 商品。
- **商店 (`shop/catalog/*.json`)**：
  - 仅加载小写 `.json` 后缀；商品 `type: "item"` 时 `item` 必须在游戏注册表中真实存在（否则启动/重载直接剔除），`count` 范围 `[1, 6400]`，`price > 0`。
  - `command` 商品的 `permissionLevel` 必须在 `[0, 4]`，`commands` 至少 1 条非空命令。
- **技能 (`skills/*.md`)**：
  - 想要永久禁用内置技能（如 `proactive_chat`），**不要删除 `.md` 文件**（下次启动会自动补回），而应把 Frontmatter 改为 `mode: disabled`。
- **提示词与好感 (`prompts.json` / `proactive.json` / `affinity_stages.json`)**：
  - `prompts.json` 自动升级只认「未改过一字」的旧默认值；手改过任何一字后，未来版本更新不会自动迁移该字段。
  - `proactive.json` 解析失败会被**直接覆写为默认值**，修改后务必验证 JSON 语法；且 `triggers.back` 需要 `triggers.journalEvent: true` 才会触发。
  - `affinity_stages.json` 中若某个阶段同时省略 `goalIds` 和 `minCompletionPercent`，该阶段**永远不会解锁**。
- **数据包装备标签**：
  - `#minesystem:affinity_equipment_tier_1..4` 仅用于模组自定义护甲（`ArmorItem`），且**严格互斥**：同一件装备同时放进两个 tier 标签会被判为 `0`（不触发认可加分）。

---

## 四、写入后的最小自检清单

每次由 Agent 生成或修改配置后，必须依次核对：
1. **JSON / Frontmatter 语法有效**：能被标准 JSON 解析器通过，无注释/尾逗号，UTF-8 无 BOM。
2. **跨字段引用闭合**：
   - 人格：`[e:...]` ⊆ `expressions`、`loopingExpressions` ⊆ `expressions`、`expressionHints` keys ⊆ `expressions`、`realNameFacet` ∈ `facets[].title`、好感维度 ∈ `{closeness, regard, trust, familiarity, curiosity}`、所有阈值 ∈ `[0, 100]`；美术资源满足 `avatar.png` 为 `1:1`、`still.png` 与全部 `animations/*` 宽高比一致（推荐 `720×1142` / `0.63:1`）且 MP4 无 B 帧。
   - 目标线：所有 `requires` 指向同文件存在的 `node.id`、`branch` 组无死路、`target` 使用带命名空间的准确 ID/标签。
   - 商店：所有 `id` 匹配 `[a-z0-9_.\-:/]{1,64}`，所有 `item`/`icon` 匹配 `[a-z0-9_.\-]+:[a-z0-9_.\-/]+` 且真实存在于当前整合包。
3. **告知用户准确生效方式**：
   - 商店改完提示运行 `/minesystemserver shop reload`；
   - 预设任务线改完提示运行 `/minesystemserver quests reload`；
   - 技能改完提示等待 2 秒自动热重载；
   - 人格 / 目标线 / 提示词 / 好感阶段 / TTS 适配器改完明确提示重启客户端或服务端。

---

## 五、给玩家的「直接丢给 Agent 的提示词模板」

把本目录路径发给你的 AI Agent 后，可以直接这样下指令：

- **定制新人格**：
  > 请先阅读 `AGENTS.md` 和 `01-personas.md`，然后在 `<我的游戏目录>/config/minesystem/presets/personas/alchemist/` 下帮我创建一个「嘴硬心软的炼金术士系统」人格，带 4 个表情、3 个循序解锁的背景章节、1 个真名切面和对应的 `toolLabels`，并按自检清单核对无误。
- **为整合包配目标线与商店**：
  > 请先阅读 `AGENTS.md`、`02-goals-and-quests.md` 和 `03-shop.md`，结合我的整合包里的科技模组，在 `config/minesystem/shop/catalog/10-pack.json` 写一套分阶段补给商店，并在 `config/minesystem/presets/goals/pack_main.json` 写一条 3 章主线目标，完成后校验全部 JSON。
- **接入本地 TTS**：
  > 请先阅读 `AGENTS.md` 和 `06-voice-tts.md`，我的本地 TTS 服务跑在 `http://127.0.0.1:8000/synthesize`（JSON 参数是 `text` 和 `speaker`），帮我在 `config/minesystem/tts/` 写一个新的适配器 JSON。
