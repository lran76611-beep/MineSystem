# 提示词、主动开口、五维好感与阶段上限配置

本文档说明客户端核心行为调控文件，全部位于 `config/minesystem/` 与 `config/minesystem-client.toml`。

---

## 一、跨人格系统提示词（`config/minesystem/prompts.json`）

- **生效方式**：仅在客户端启动时加载一次，手工编辑后需**重启客户端**。
- **容错规则**：文件 JSON 语法损坏时**绝不覆盖原文件**，仅记录警告并临时回退内存默认值；缺失或 `null` 的字段会自动补齐默认值；**显式设为 `""`（空字符串）表示主动关闭该段提示词**，不会被自动补回。
- **类型校验**：全部 18 个配置键必须为字符串、`null` 或省略，填写数字或布尔会抛出解析错误。

### 1.1 全部 18 个字段与占位符

| 字段名 | 支持占位符 | 作用说明 | 是否支持旧默认值自动迁移 |
| :--- | :--- | :--- | :--- |
| `schemaVersion` | — | 整数，默认 `1` | — |
| `systemRole` | — | 建立「在 Minecraft 世界中扮演系统，而非通用助手/旁白」的核心定位 | 是 |
| `systemOrigin` | — | 共享内部世界观（生前经历与系统转化，仅供内部理解） | 是 |
| `memoryBoundary` | — | 失忆与坦白边界（若当前人格启用了 `actorKnowsBackstory` 或非空 `backstory.guard`，本段自动省略） | 是 |
| `conversationIntent` | — | 区分求助与闲聊，防止把日常聊天强行拉回任务 | 是 |
| `goalRules` | — | 目标线归属与推进边界（方向由用户选、达成由系统判） | 是 |
| `replyLength` | — | 对话长度动态跟随用户消息；长资料进知识卡 | 是 |
| `actorFrame` | — | 启用 `actorKnowsBackstory: true` 时包裹演员私下底稿的引导框 | **否** |
| `replyVariety` | `{openings}` | 仅附带在单次请求末尾的反开头复读提醒；设 `""` 关闭 | 是 |
| `toolGuidance` | — | 工具诚实度、旧卡先 `find_cards` 再 `show_card` 重发、`pin_message` 规则 | 是 |
| `storyDelivery` | — | 演出刚解锁的一章背景故事时的口吻要求 | 是 |
| `firstMeeting` | `{observation}` | 初次见面必须说明的公开代号、宿主绑定、大致职责、`@`/K 键/悬浮窗联络方式 | 是 |
| `firstMeetingSituation` | `{observation}` | 初次问候之后基于实时状态的处境说明提示 | 是 |
| `proactive` | `{observation}` | 普通主动开口的全局共用规则（排在人格 `proactive.prompt` 之前） | 是 |
| `proactivePlayerDeath` | — | 玩家死亡事件主动开口时追加的约束 | **否** |
| `proactiveGoalInvitation` | `{observation}` | 主动邀请玩家选择目标线时替代人格语境的提示词 | 是 |
| `proactiveNoTools` | — | 当 `proactive_chat` 技能未启用时，限制主动轮只用 `speak` 的兜底规则 | 是 |
| `affinityReview` | `{day}`, `{dimensions}` | 每日后台私密好感复盘提示词（结合近 24h 客观游戏事件交叉核验对话约定） | 是 |
| `compaction` | — | 滚动对话记忆压缩摘要指令（≤ 1000 字中文） | 是 |

### 1.2 自动迁移注意事项（重要踩坑提示！）

`PromptSettings` 升级旧默认值时采用**全字符串精确相等比对**（`RETIRED_*`）：
- 如果你**从未改过**某个字段，未来升级模组时该字段会自动平滑更新为新版默认值。
- 一旦你**手改了哪怕一个字符**，模组会尊重你的编辑，**以后更新版本不再自动覆盖它**。
- 尤其注意 `proactiveNoTools`（必须允许调用 `speak`，不能写「禁止调用任何工具」）和 `affinityReview`（保留 `{day}` 与 `{dimensions}` 占位符）。若更新版本后想恢复某个字段为新版默认，直接将该字段改为 `null` 或删除该键重启即可自动回填。

---

## 二、主动开口设置（`config/minesystem/proactive.json`）

- **生效方式**：在游戏内「设置 → 主动开口」界面调整时**立即生效并自动钳位保存**；外部手工编辑 JSON 需**重启客户端**。
- **容错注意**：与 `prompts.json` 不同，若 `proactive.json` 出现 JSON 语法错误，启动时会记录警告并**直接覆写为默认值**！且手工写入的越界数字在启动加载时不会被自动钳位（仅在 UI 保存时执行 `sanitise()`）。

```json
{
  "enabled": true,
  "minIntervalSeconds": 180,
  "silenceSeconds": 300,
  "environmentCooldownSeconds": 600,
  "triggers": {
    "journalEvent": true,
    "silence": true,
    "back": true,
    "environment": true,
    "firstMeeting": true
  }
}
```

| 字段 | 默认值 | UI 合法范围 | 说明 |
| :--- | :--- | :--- | :--- |
| `enabled` | `true` | `boolean` | 主动开口总开关 |
| `minIntervalSeconds` | `180` | `[0, 86400]` | 两次普通主动开口的最短间隔秒数（`0` 关闭冷却；死亡、首次问候现状、目标邀请与设置页「立即测试」跳过此冷却） |
| `silenceSeconds` | `300` | `[30, 86400]` | 距离上次对话沉默多久后触发 `silence` |
| `environmentCooldownSeconds` | `600` | `[30, 86400]` | 环境观察类提醒的独立冷却秒数 |
| `triggers.journalEvent` | `true` | `boolean` | 响应最新未读游玩里程碑日志（不含死亡事件） |
| `triggers.silence` | `true` | `boolean` | 允许沉默主动搭话 |
| `triggers.back` | `true` | `boolean` | 响应「好久没见回到游戏」事件（**注意：必须同时开启 `triggers.journalEvent: true` 才会触发**） |
| `triggers.environment` | `true` | `boolean` | 响应群系切换、昼夜交替、雨停/下雨、低血量（`≤ 25%`）、低饥饿（`≤ 6`）、主手工具低耐久（`maxDamage ≥ 20` 且剩余 `≤ max(5, max/10)`） |
| `triggers.firstMeeting` | `true` | `boolean` | 允许新档位触发初次见面问候 |

---

## 三、目标线好感阶段锁（`config/minesystem/affinity_stages.json`）

整合包作者可以为指定目标线设置**阶段好感上限**：玩家原始好感会继续在后台真实累计（不会白费），但在达成对应里程碑前，界面与剧情解锁看到的「有效好感」会受阶段上限约束；一旦达成里程碑，已攒下的好感会立即释放。

- **生效方式**：客户端首次启动自动生成 `{"goalSets":{}}`；修改后需**重启客户端**。JSON 或校验失败时保留上次有效规则，不覆写文件。

### 完整示例

```json
{
  "goalSets": {
    "ftb": {
      "baseCaps": {
        "closeness": 30,
        "regard": 35,
        "trust": 30,
        "familiarity": 40,
        "curiosity": 50
      },
      "stages": [
        {
          "id": "mid_game",
          "goalIds": ["ch1_0123456789ABCDEF"],
          "minCompletionPercent": 25,
          "caps": {
            "closeness": 65,
            "regard": 70,
            "trust": 65,
            "familiarity": 75,
            "curiosity": 80
          }
        },
        {
          "id": "late_game",
          "minCompletionPercent": 70,
          "caps": {
            "closeness": 100,
            "regard": 100,
            "trust": 100,
            "familiarity": 100,
            "curiosity": 100
          }
        }
      ]
    }
  }
}
```

### 校验与解锁规则（`AffinityStages.java`）

- 维度键仅限 `closeness`、`regard`、`trust`、`familiarity`、`curiosity`；上限值须为 `[0, 100]` 精确整数（`> 100` 或小数报错；负数会记警告并钳位为 `0`）。
- 每个 `stage` 必须有唯一非空 `id`（不做 trim）。
- **防误解锁保护**：如果一个 `stage` 同时既没有 `goalIds`（或为空）又没有 `minCompletionPercent`，该阶段**永远不会解锁**。
- 当 `goalIds` 与 `minCompletionPercent` 同时填写时为 **AND 关系**（全部指定节点完成且整条目标线完成百分比达标）；所有已解锁阶段的 `caps` 按维度取最大值合并。未在 `goalSets` 中配置的目标线默认五维上限均为 `100`。

---

## 四、五维好感体系与 4 条非规划「信任」路径（参考速查）

设计人格好感门槛、故事章节解锁阈值或 `affinity_stages.json` 时，请参考以下真实数值节奏：

- **范围与五档**：五维均从 `0` 起步，上限 `100`：
  - `very_low`：`0–9` ｜ `low`：`10–29` ｜ `neutral`：`30–54` ｜ `high`：`55–79` ｜ `very_high`：`80–100`
- **每 24 小时滚动上限（`AffinityPolicy`）**：
  - **玩法/任务/目标桶**（`gameplay`/`goal`/`quest`）：`regard ≤ 3`、`trust ≤ 4`、`familiarity ≤ 2`、`curiosity ≤ 3`、`closeness ≤ 2`（击杀末影龙与凋灵的 `regard +8` 豁免上限）。
  - **AI 调整桶**（`ai`，含每日复盘与 `adjust_affinity`）：每维每日上限 `12`，单次调整限制 `[-5, +5]`；禁止 AI 扣减 `regard` 或 `familiarity`；负向 `trust` 会被 `×3` 放大（单次封顶 `-8`）。
- **关闭「AI 自动规划」后依然畅通的 4 条「信任」路径（`0.15.238+`）**：
  1. **落实主动生存提醒**（`TRUST +1`，每类每日 1 次）：系统真实发出低血量、低饥饿、主手工具低耐久或入夜提醒后，玩家在 5 分钟内未死亡并及时补血、进食、收起/更换/修好工具或回到安全亮处/睡觉。
  2. **查配方 / 查物品 / 知识卡后做出或拿到目标物品**（`TRUST +1`，每物品每档 1 次，24h 有效）：对话轮调用 `find_recipes`、`item_info` 或带物品图标的 `make_card`/`update_card`/`show_card` 后，玩家合成、放置或背包持有量严格高于查询前基线（覆盖原版与模组产线）。
  3. **每日好感复盘交叉核验近 24h 游戏事实**：后台复盘除阅读近 24 条对话外，还会对照近 24h 至多 6 条客观事件日志，兑现对话约定或听取建议即可获得正向信任评价。
  4. **玩家主动请系统定下的协作任务**（`TRUST +1`，每日至多 1 次）：对话中请系统创建至少含 1 步游戏可检测步骤的任务（纯手工 `custom` 步不计），非多人镜像独立完成后结算。

---

## 五、客户端 TOML 关键项速查（`config/minesystem-client.toml`）

除界面设置页可直接修改的项外，以下几项常用于整合包调优：

| 分节与键名 | 默认值 | 合法范围 | 用途 |
| :--- | :--- | :--- | :--- |
| `[dialogue] speak_limit` | `5` | `[1, 10]` | 单轮对话最多调用 `speak` 拆句次数 |
| `[planning] wrap_up_round` | `20` | `[0, 500]` | 后台自动规划第几轮起提醒收尾（`0` 关闭） |
| `[planning] max_rounds` | `30` | `[0, 500]` | 后台自动规划最大轮次（`0` 不限） |
| `[planning] max_attempts` | `2` | `[0, 100]` | 单次自动规划失败最多重试次数（`0` 持续重试） |
| `[cards] max_rows` | `10` | `[1, 200]` | 知识卡单节最大展示行数 |
| `[hud] subtitle_speed` | `8` | `[4, 16]` | 字幕逐字流速（字符/秒） |
| `[hud] composer` | `true` | `boolean` | 是否启用 `@` 补全拉起左下角快捷对话输入框 |
| `[notices] dock` / `also_chat` | `true` / `false` | `boolean` | 通知停靠栏开关 / 是否同时镜像到聊天栏 |
| `[dsh] mcp_enabled` | `true` | `boolean` | 是否在 `127.0.0.1` 暴露本地 MCP 服务供外部 Agent 联动 |
