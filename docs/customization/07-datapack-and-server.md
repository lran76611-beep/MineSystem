# 数据包自定义、指令运维、模型源与本地 MCP 桥接

本文档涵盖 MineSystem 的整合包数据包扩展、终端发放与配方控制、全量客户端/服务端指令与快捷键、大模型源结构，以及面向外部 Agent 的本地 MCP 服务接口。

---

## 一、数据包自定义（`data/minesystem/...`）

整合包作者可通过标准 Minecraft 数据包（或 KubeJS / Global Packs）扩展以下标签与配方，修改后在游戏内执行 `/reload` 即生效：

### 1.1 模组护甲分级标签（触发首次制作「认可 +1」）

原版工具/武器与原版护甲已内置分级；对于**第三方模组自定义护甲（`ArmorItem`）**，将其物品 ID 加入对应阶层标签即可在玩家首次合成该档位装备时触发 `Regard +1`：

- `data/minesystem/tags/items/affinity_equipment_tier_1.json`（1 阶：锁链/金级）
- `data/minesystem/tags/items/affinity_equipment_tier_2.json`（2 阶：铁级）
- `data/minesystem/tags/items/affinity_equipment_tier_3.json`（3 阶：钻石级）
- `data/minesystem/tags/items/affinity_equipment_tier_4.json`（4 阶：下界合金及以上）

> **严格互斥规则（防踩坑！）**：`GameplayEvidenceClassifier.semanticTierLevel` 要求同一件模组护甲**只能出现在这 4 个标签中的恰好 1 个里**；若同时放进 2 个及以上标签，系统会判为 `0`（不触发任何档位认可加分）。
> 另外，任何非 `minecraft` 命名空间模组物品的首次合成或使用，还会独立触发一次该模组的 `Curiosity +1`（无需额外打标签）。

示例（`data/minesystem/tags/items/affinity_equipment_tier_3.json`）：
```json
{
  "replace": false,
  "values": [
    { "id": "mekanismtools:refined_obsidian_helmet", "required": false },
    { "id": "mekanismtools:refined_obsidian_chestplate", "required": false },
    { "id": "mekanismtools:refined_obsidian_leggings", "required": false },
    { "id": "mekanismtools:refined_obsidian_boots", "required": false }
  ]
}
```

### 1.2 模组工作站方块标签（触发首次放置「认可 +1」与建议物品结算）

- 文件：`data/minesystem/tags/blocks/affinity_workstations.json`（默认包含原版工作台、锻造台、铁砧、高炉、烟熏炉、切石机、酿造台）。
- 将整合包核心机器/工作站方块加入该标签，玩家首次放置时不仅会触发 `Regard +1` 与里程碑日记记录，若此前系统刚推荐/查过该机器配方，还会同步触发「采纳建议 `Trust +1`」：

```json
{
  "replace": false,
  "values": [
    { "id": "mekanism:metallurgic_infuser", "required": false },
    { "id": "create:mechanical_press", "required": false }
  ]
}
```

### 1.3 系统终端发放与合成配方控制（`config/minesystem-common.toml`）

- 物品注册 ID：`minesystem:system_link`（不可堆叠）。
- 默认无序配方（`data/minesystem/recipes/system_link.json`）：`minecraft:book` + `#forge:glass_panes` + `#forge:ingots/copper`，受自定义配方条件 `"minesystem:terminal_recipe_enabled"` 控制。
- 通用配置文件 `config/minesystem-common.toml`：

```toml
[terminal]
  # 玩家首次进服且未绑定时是否自动发放一台系统终端（第 40 tick 防 StarterKit 补发后写死持久标记，之后丢弃/存放重登不再重复补发）
  grantOnJoin = true
  # 是否启用系统终端默认合成配方（配合数据包 /reload 生效）
  recipeEnabled = true
```

---

## 二、大模型源配置结构（`config/minesystem/sources.json`）

> 推荐通过游戏内「初次链接」或「设置 → 模型源」可视化配置。以下仅供了解结构，**请勿把含真实 `apiKey` 的 `sources.json` 提交或泄露**。

- **支持的 4 种协议（`protocol`）**：
  - `"openai_chat"`（`POST {base}/chat/completions`，兼容 DeepSeek / OpenAI / OpenRouter / Ollama / DSH）
  - `"openai_responses"`（`POST {base}/responses`）
  - `"anthropic_messages"`（`POST {base}/messages`，支持 `x-api-key` 与缓存断点）
  - `"gemini"`（`POST {base}/models/{model}:streamGenerateContent?alt=sse`，支持 `x-goog-api-key`）
- **URL 精确模式技巧**：在 `baseUrl` 末尾加上 `#`（如 `https://example.com/custom/chat#`）即可禁止自动补全 `/v1` 或拼接后缀，按字面地址直发。
- **推理强度（`reasoningEffort`）**：`"default"` / `"off"` / `"low"` / `"medium"` / `"high"`（Gemini 3/4 不支持 `off`）。
- **单源最小结构示例**：

```json
{
  "active": "s1",
  "sources": [
    {
      "id": "s1",
      "name": "DeepSeek",
      "preset": "deepseek",
      "protocol": "openai_chat",
      "baseUrl": "https://api.deepseek.com",
      "apiKey": "",
      "currentModel": "deepseek-chat",
      "enabled": true,
      "temperature": 0.7,
      "maxTokens": 4096,
      "reasoningEffort": "default",
      "extraJson": ""
    }
  ]
}
```

---

## 三、全量指令与快捷键速查

### 3.1 客户端指令（`/minesystem`，须已激活系统）

| 指令 | 作用 |
| :--- | :--- |
| `/minesystem chat` / `quests` / `goals` / `settings`（别名 `sources`） | 直接打开对应面板 |
| `/minesystem affinity` | 在聊天栏打印当前五维好感数值 |
| `/minesystem say <文本>` | 直接在聊天栏向系统发话并接收回复 |
| `/minesystem clear` | 清空当前档位对话记忆与摘要（系统思考中拒绝执行） |
| `/minesystem status` | 查看当前生效的大模型源、协议、模型名与密钥状态 |
| `/minesystem hud [on\|off]` | 开关 HUD 立绘与悬浮信息 |
| `/minesystem voice [on\|off\|stop]` | 开关语音模式或停止当前播报 |
| `/minesystem voice speak <文本>` / `play <音频路径>` | 测试 TTS 播报或播放本地音频 |
| `/minesystem recipes diagnose` | 输出当前 JEI / 配方查询环境诊断信息 |
| `/minesystem link` | 单机/本地服环境下给自己补发一台系统终端 |

### 3.2 服务端管理指令（`/minesystemserver`，须 OP 权限等级 2）

| 指令 | 作用 |
| :--- | :--- |
| `/minesystemserver shop reload` | 重载 `config/minesystem/shop/` 并**推送给全体在线玩家**（最多展示 20 条配置问题） |
| `/minesystemserver points <玩家> get` | 查询玩家系统积分余额 |
| `/minesystemserver points <玩家> add\|take\|set <数量>` | 增减或设置玩家系统积分（单次 `0..1,000,000,000`） |
| `/minesystemserver quests` | 查看自身任务总数、已完成、已领奖与 AI 自建任务数 |
| `/minesystemserver quests reload` | 重载 `config/minesystem/presets/quests/*.json` 并同步执行者 |
| `/minesystemserver sync` | 手动重同步任务账本 |

*(内置点击交互根指令，无需手敲：`/minesystempanel <cards|quests|goals|ftb> [id] [goalSetId]`、`/minesystemcard receive <uuid>`。)*

### 3.3 默认快捷键（按键分类：`MineSystem`）

| 键位 | 动作 |
| :--- | :--- |
| **`K`**（按住） | 打开系统轮盘（数字键 `1`–`9`、`0` 依次对应：对话、任务、目标、印象、故事、知识卡、设置、系统、商店、指南） |
| **`P`** | 显示/隐藏角落常驻小窗 |
| **`H`** | 开关 HUD |
| **`V`** | 按键说话（Push-to-Talk） |
| 聊天栏 **`@`** | 自动补全已解锁系统称呼，按 `Tab` 进入快捷对话或直接发送私聊 |
| 未绑定（可自行设置） | 直达对话 / 任务 / 目标 / 知识卡 / 设置 / 快捷对话 |

---

## 四、内置 DSH 插件与本地 MCP 服务（供外部 AI Agent 实时读写游戏）

客户端启动后（当 `config/minesystem-client.toml` 中 `[dsh] mcp_enabled = true`，默认开启），会自动完成两件事：
1. **自动释放内嵌 DSH 插件**：将随 JAR 内嵌的 `dsh-minesystem`（v0.2.0）释放至 `<游戏目录>/config/minesystem/dsh-plugin/dsh-minesystem/`（带 `.bundle-version` 标记，升级模组自动刷新）。在游戏内「初次链接」或 `K` 键「指南 → DSH 联动」点击「复制 DSH 口令」，即可直接复制指向该本机目录的安装指令（零 GitHub 依赖，国内离线/直连均可安装）。
2. **启动纯本地回环 MCP 服务**：在 **`127.0.0.1` 随机端口**启动 Streamable HTTP MCP 服务（协议版本 `2025-03-26`），拒绝任何非回环来源与非本地 `Host` 头。

### 4.1 发现文件位置与格式

启动后自动原子写入 `$DSH_HOME/minesystem-mc-mcp.json`（未设置 `DSH_HOME` 时为 `~/.dsh/minesystem-mc-mcp.json`），游戏退出时自动删除：

```json
{
  "version": 1,
  "host": "127.0.0.1",
  "port": 54321,
  "mcpUrl": "http://127.0.0.1:54321/mcp",
  "healthUrl": "http://127.0.0.1:54321/health",
  "token": "<48位随机十六进制Bearer令牌>",
  "modVersion": "0.15.243",
  "world": "<当前世界与存档键>",
  "activated": true,
  "pid": 12345,
  "updatedAt": 1700000000000
}
```

- `GET /health`：无需认证，返回服务健康状态、当前世界、激活状态与可用工具名列表。
- `POST /mcp`：须携带 `Authorization: Bearer <token>`（单请求体上限 512 KiB），支持 `initialize`、`ping`、`tools/list`、`tools/call`。

### 4.2 暴露的 9 个 MCP 工具

| 工具名 | 参数（`*` 为必填） | 前置条件与说明 |
| :--- | :--- | :--- |
| `mc_get_status` | 无 | 须在世界内；读取玩家生命、饥饿、坐标、维度、群系与当前系统人格 |
| `mc_get_inventory` | `filter?: string`（别名 `search`） | 须在世界内；按关键词检索背包物品 |
| `mc_get_quests_and_goals` | `status?: "active" \| "done" \| "all"` | 须在世界内；联合返回任务与目标进度 |
| `mc_search_cards` | `query?: string`, `limit?: 1..30`（默认 `10`） | 菜单界面也可用；搜索已保存知识卡 |
| `mc_get_card` | `*id: string` | 菜单界面也可用；读取单张知识卡完整正文 |
| `mc_lookup_recipe` | `*query: string` | 须在世界内；联合调用 JEI 配方查询与物品提示 |
| `mc_publish_card` | `action?: "create"\|"update"\|"mention"`, `id?`, `kind?`, `title?`, `summary?`, `body?`, `icon?`, `tags?: string[]` | 创建、更新或重提一张知识卡并推送到 HUD/聊天栏（`kind` 支持 `item`/`mob`/`structure`/`event`/`enchantment`/`potion`/`mechanic`） |
| `mc_speak` | `*text: string` | 须已进世界且激活系统；直接以当前系统身份输出 HUD 字幕、写入聊天记录并触发可选 TTS |
| `mc_send_chat` | `*message: string`, `timeout_ms?: 5000..120000`（默认 `45000`） | 须已进世界且激活系统；将消息送入游戏内完整对话/工具循环并返回系统回复 |
