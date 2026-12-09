# 自定义系统积分商店与奖励档位

MineSystem 内置服务端权威的「系统积分商店」：玩家完成任务/目标获取系统积分，在轮盘「商店」页兑换整合包作者配置的物品、带 NBT 道具或命令礼包。

---

## 一、文件位置、初始化与热重载

| 文件 / 命令 | 位置或用法 | 说明 |
| :--- | :--- | :--- |
| 档位与货币配置 | `config/minesystem/shop/tiers.json` | 货币名称、AI 任务积分档位表、是否允许 AI 发放物品奖励 |
| 商品目录（支持多文件合并） | `config/minesystem/shop/catalog/*.json` | 仅读取严格以 `.json`（小写）结尾的文件，按文件名字典序合并 |
| 世界积分账本（勿手改） | `<world>/data/minesystem_shop.dat` | 服务端持久化每名玩家的余额、购买限购计数与最近 50 条流水 |
| **热重载命令**（OP 等级 2） | `/minesystemserver shop reload` | 重新读取商店配置、校验物品注册表，并**立即推送给全体在线玩家**（最多在聊天栏输出 20 条配置告警） |
| 积分运维命令（OP 等级 2） | `/minesystemserver points <玩家> get\|add\|take\|set [数量]` | 查询或调整玩家积分（单次调整上限 `1,000,000,000`，余额自动夹紧至 `[0, Long.MAX_VALUE]`） |

> **自动初始化规则**：仅当 `config/minesystem/shop/` 目录**完全不存在**时，服务端启动会自动释放默认模板 `tiers.json` 与 `catalog/00-vanilla.json`；一旦该目录存在，服务端永不覆盖你的修改。
> **服务端权威**：客户端从不读取本地 `config/minesystem/shop/`，联机时只需维护服务端配置并执行 `/minesystemserver shop reload` 即可。

---

## 二、`tiers.json` 完整 Schema

```json
{
  "schemaVersion": 1,
  "currency": {
    "name": "系统积分",
    "nameKey": "minesystem.shop.currency",
    "unit": "分"
  },
  "ai": {
    "allowItemRewards": false
  },
  "tiers": [
    {
      "id": "small",
      "points": 20,
      "label": "小任务",
      "labelKey": "minesystem.shop.tier.small",
      "hint": "几分钟能完成的小步，例如挖一点基础矿、做一件早期工具"
    },
    {
      "id": "medium",
      "points": 60,
      "label": "中任务",
      "labelKey": "minesystem.shop.tier.medium",
      "hint": "需要准备材料或多步合成的常规任务"
    },
    {
      "id": "large",
      "points": 150,
      "label": "大任务",
      "labelKey": "minesystem.shop.tier.large",
      "hint": "跨阶段准备或明显消耗时间的长步骤"
    },
    {
      "id": "milestone",
      "points": 400,
      "label": "里程碑",
      "labelKey": "minesystem.shop.tier.milestone",
      "hint": "关键科技节点、Boss 击杀或完整阶段收尾"
    }
  ]
}
```

### 字段说明与约束

| 字段路径 | 类型 | 必填 | 默认值 | 校验规则与说明 |
| :--- | :--- | :--- | :--- | :--- |
| `schemaVersion` | `int` | 否 | `1` | 架构版本号 |
| `currency.name` | `string` | 否 | `"系统积分"` | 货币展示名（当 `nameKey` 未配置或无翻译时使用） |
| `currency.nameKey` | `string` | 否 | `""` | 语言键；存在对应翻译时优先于 `name` |
| `currency.unit` | `string` | 否 | `"分"` | 短单位；留空时回退语言键 `minesystem.shop.unit` |
| `ai.allowItemRewards` | `boolean` | 否 | `false` | `false` 时，AI 自建任务只允许按 `tiers` 档位发放积分；设为 `true` 后才允许 AI 任务直接发放 `item`/`xp`/`xplevel`/`command` 奖励 |
| `tiers` | `Tier[]` | **是** | 4 个内置档位 | 必须至少包含 **1 个**合法档位，否则整份文件回退至上次有效配置或内置默认值 |
| `tiers[].id` | `string` | **是** | `""` | 仅允许 `[a-z0-9_.\-:/]{1,64}`（自动去空格转小写），档位内不可重复 |
| `tiers[].points` | `int` | **是** | `0` | 必须 `> 0` |
| `tiers[].label` / `labelKey` | `string` | 推荐 | `""` | 档位展示名（`labelKey` 优先） |
| `tiers[].hint` | `string` | 推荐 | `""` | 注入给 AI 判断任务难度的尺度说明 |

---

## 三、`catalog/*.json` 完整 Schema

目录中可以拆分为多个文件，例如 `00-vanilla.json`、`10-mekanism.json`、`20-pack-overrides.json`：
- 按文件名升序合并；后加载文件中相同 `category.id` 或 `entry.id` 会**覆盖**先前的定义（整合包想改原版商品价格或隐藏某件默认商品时，建议新建 `99-override.json` 覆盖，而不是直接删 `00-vanilla.json`）。
- 单条商品配置出错仅跳过该条目并报告告警，不影响同文件其他商品加载。

### 3.1 顶层结构

| 字段 | 类型 | 默认值 | 说明 |
| :--- | :--- | :--- | :--- |
| `schemaVersion` | `int` | `1` | 架构版本号 |
| `categories` | `Category[]` | `[]` | 分类页签定义 |
| `entries` | `Entry[]` | `[]` | 商品条目列表 |

### 3.2 分类对象（`categories[]`）

| 字段 | 类型 | 必填 | 默认值 | 校验规则与说明 |
| :--- | :--- | :--- | :--- | :--- |
| `id` | `string` | **是** | `""` | 匹配 `[a-z0-9_.\-:/]{1,64}`（去空格转小写） |
| `label` / `labelKey` | `string` | 推荐 | `""` | 分类显示名（`labelKey` 优先） |
| `icon` | `string` | 否 | `""` | 分类图标物品 ID（如 `"minecraft:bread"`） |
| `order` | `int` | 否 | `100` | 排序权重：升序排列，同权重按 `id` 字典序 |

### 3.3 商品对象（`entries[]`）

| 字段 | 类型 | 必填 | 默认值 | 校验规则与说明 |
| :--- | :--- | :--- | :--- | :--- |
| `id` | `string` | **是** | `""` | 唯一商品 ID，匹配 `[a-z0-9_.\-:/]{1,64}` |
| `category` | `string` | 推荐 | `""` | 所属分类 `id`（自动转小写） |
| `price` | `int` | **是** | `0` | 单价积分，必须 **`> 0`** |
| `type` | `string` | 否 | `"item"` | 仅支持 **`"item"`** 或 **`"command"`** |
| `item` | `string` | `item` 型必填 | `""` | 物品注册表 ID，匹配 `[a-z0-9_.\-]+:[a-z0-9_.\-/]+`；**服务端会校验物品在注册表中真实存在（不能为空气），不存在则剔除并告警** |
| `count` | `int` | 否 | `1` | `item` 型单次购买发放数量，范围 **`[1, 6400]`** |
| `nbt` | `string` | 否 | `""` | `item` 型可选 SNBT 标签（如 `"{Enchantments:[{id:\"minecraft:unbreaking\",lvl:3s}]}"`）；购买时解析，非法 SNBT 会拒单且**不扣分** |
| `commands` | `string[]` | `command` 型必填 | `[]` | 至少包含 1 条非空命令（自动去前导 `/`）；支持 `@s` 指代购买者。批量买 N 份会依次重复执行 N 遍 |
| `permissionLevel` | `int` | 否 | `2` | `command` 型执行提权等级，范围 **`[0, 4]`** |
| `contents` | `Content[]` | 否 | `[]` | 仅供界面预览的礼包内容清单（常配合 `command` 礼包展示）：每项含 `item`（匹配物品 ID 正则）与 `count`（`[1, 6400]`，默认 `1`） |
| `name` / `nameKey` | `string` | 否 | `""` | 展示名称（优先级：`nameKey` > `name` > 物品名 > `id`） |
| `description` / `descriptionKey` | `string` | 否 | `""` | 商品说明 |
| `line` / `lineKey` | `string` | 否 | `""` | 系统口吻评语/补充说明 |
| `icon` | `string` | 否 | `""` | 自定义图标物品 ID（须全小写并匹配物品 ID 正则；`item` 型默认取 `item`） |
| `limit` | `Limit` | 否 | `null` | 限购规则：`{ "count": >=1, "per": "forever" \| "day" \| "realday" }`（默认 `per = "forever"`） |
| `requires` | `Requires` | 否 | `null` | 目标解锁门槛：`{ "goals": ["goalSetId/goalId", "bareGoalId"] }`（须对应目标在世界账本中已完成） |
| `hidden` | `boolean` | 否 | `false` | 设为 `true` 隐藏并禁止购买（常用于覆盖屏蔽默认商品） |

### 3.4 限购周期与单次购买上限

- 单次购买数量上限：`ShopCatalog.MAX_QUANTITY = 64`。
- `limit.per` 周期定义：
  - `"forever"`：该存档永久累计上限。
  - `"day"`：按游戏内天数（`level.getDayTime() / 24000L`）每日重置。
  - `"realday"`：按服务端系统本地日历日期每日重置。
- **命令型退款机制**：执行 `commands` 任一条抛出异常或返回 `<= 0` 时，服务端自动中止、撤销本次限购计数并**全额退还积分**（注意：同批次中已经执行成功的前置命令无法自动回滚，建议礼包内放幂等或单纯发物品命令）。
- **整店快照大小上限**：同步给客户端的序列化 JSON 上限为 `1,048,576` 字符（1 MiB），超大目录请适当精简文案。

---

## 四、实用扩展示例

新建 `config/minesystem/shop/catalog/10-pack-custom.json`（保留 `00-vanilla.json`，增量添加新分类、带 NBT 道具、目标解锁商品，并隐藏原版钻石）：

```json
{
  "schemaVersion": 1,
  "categories": [
    {
      "id": "tech_supply",
      "label": "科技补给",
      "icon": "minecraft:redstone",
      "order": 35
    }
  ],
  "entries": [
    {
      "id": "diamond",
      "category": "rare",
      "price": 250,
      "type": "item",
      "item": "minecraft:diamond",
      "hidden": true
    },
    {
      "id": "unbreaking_iron_pick",
      "category": "tech_supply",
      "price": 120,
      "type": "item",
      "item": "minecraft:iron_pickaxe",
      "count": 1,
      "nbt": "{Enchantments:[{id:\"minecraft:unbreaking\",lvl:2s},{id:\"minecraft:efficiency\",lvl:2s}]}",
      "name": "精工铁镐",
      "description": "附带耐久 II 与效率 II 的开荒工具。",
      "limit": { "count": 2, "per": "forever" },
      "requires": { "goals": ["tech_starter/get_iron"] }
    },
    {
      "id": "nether_prep_kit",
      "category": "tech_supply",
      "price": 180,
      "type": "command",
      "icon": "minecraft:obsidian",
      "name": "下界探险包",
      "description": "防火与传送门应急补给，需先完成铁器目标解锁。",
      "permissionLevel": 2,
      "commands": [
        "give @s minecraft:obsidian 10",
        "give @s minecraft:flint_and_steel 1",
        "give @s minecraft:potion{Potion:\"minecraft:fire_resistance\"} 1"
      ],
      "contents": [
        { "item": "minecraft:obsidian", "count": 10 },
        { "item": "minecraft:flint_and_steel", "count": 1 },
        { "item": "minecraft:potion", "count": 1 }
      ],
      "limit": { "count": 1, "per": "realday" },
      "requires": { "goals": ["get_iron"] }
    }
  ]
}
```

保存后在游戏内执行 `/minesystemserver shop reload` 即可立刻生效并看到全部校验结果。
