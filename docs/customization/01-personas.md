# 自定义系统人格、立绘、表情动画与背景故事

MineSystem 的每一个「系统人格」都是一个自包含目录，包含人格设定 JSON、静态立绘、表情动画/差分图以及可选的语音克隆参考音频。

---

## 一、目录结构、优先级与生效方式

- **存放目录（客户端）**：`config/minesystem/presets/personas/`
- **推荐目录结构**（支持立绘、动画与参考音频）：
  ```text
  config/minesystem/presets/personas/<id>/
  ├── persona.json              # 必填：人格完整定义
  ├── portraits/
  │   ├── avatar.png            # HUD / 对话列表小头像（对应 portraitFile）
  │   └── still.png             # 完整静图立绘（人格选择页 & 动画兜底，对应 stillFile）
  ├── animations/               # 表情动画或单张表情静图（对应 animationDir）
  │   ├── idle.mp4              # 待命循环动画（启动时自动解帧到 animations/idle/）
  │   ├── smile.mp4             # 单次表情动画（播完以 420ms 交叉淡化回待命态）
  │   └── serious.png           # 也可直接放单张图片文件作为单帧表情
  └── reference/
      └── prompt.wav            # 可选：TTS 语音克隆参考音频（对应 referenceFile）
  ```
- **兼容扁平写法**：也支持 `config/minesystem/presets/personas/<id>.json`，但**没有独立素材目录**（无法挂载自定义本地图片/动画/音频）。
- **加载优先级与内置初始化**：
  1. 客户端首次启动会自动将内置人格 `observer`（观测者）和 `demon`（恶魔）的 `persona.json`、`portraits/avatar.png`、`portraits/still.png`、`reference/prompt.wav` 释放到配置目录；**只要目标文件已存在，绝不覆盖用户修改**。
  2. 外部目录按目录名字典序优先加载，其次按字典序加载扁平 `*.json`；同 `id` 以先加载者为准，后加载者报警告跳过。
  3. 若内置 `observer` 或 `demon` 的外部文件损坏未通过校验，会从 JAR 内置安全网回退加载。
  4. **生效方式**：修改或新增 `persona.json` 后需**重启客户端**生效（目录安全策略禁止所有资产路径使用绝对路径或 `..` 逃逸）。

---

## 二、`persona.json` 完整 Schema

### 2.1 基础身份与称呼

| 字段 | 类型 | 必填 | 默认值 | 说明 |
| :--- | :--- | :--- | :--- | :--- |
| `schemaVersion` | `int` | **强烈建议 `1`** | `1` | 缺失报 `WARNING`；`< 1` 或非整数报 `ERROR` 拒载 |
| `id` | `string` | 推荐 | 目录名 / 文件名 | 不可含 `/`、`\`、`..`；留空回退目录名 |
| `name` | `string` | **是** | `"观测者"` | 显示名称，始终可被 `@` 呼唤 |
| `codename` | `string` | 推荐 | `""` | 公开代号（如 `"观测者"`），始终可被 `@` 呼唤 |
| `aliases` | `string[]` | 否 | `[]` | 额外称呼列表，始终可被 `@` 呼唤 |
| `realName` | `string` | 否 | `""` | 真名；**未解锁前绝不会出现在 `@` 补全列表中，且在演员备注中自动脱敏** |
| `realNameKana` | `string` | 否 | `""` | 真名英文/拉丁/音译写法；同样会在演员备注中按整词及 `[·・•\s]+` 分词自动脱敏 |
| `realNameFacet` | `string` | 填了 `realName` 时**必填** | `"真名"` | 守卫 `realName` 解锁的切面标题，**必须精确匹配 `facets[].title` 中某一项** |

### 2.2 性格、语风与召唤台词

| 字段 | 类型 | 默认值 | 说明 |
| :--- | :--- | :--- | :--- |
| `identity` | `string` | `""` | 我是谁、以何种姿态作为与用户绑定的系统存在 |
| `coreTension` | `string` | `""` | 角色核心内在张力（防止性格扁平化） |
| `values` | `string[]` | `[]` | 按优先级排列的核心价值观 |
| `relationship` | `string` | `""` | 与宿主的相处立场与边界 |
| `speechStyle` | `string` | `""` | 措辞习惯、语气长短、口癖与禁语 |
| `speechExamples` | `string[]` | `[]` | 裸台词示例；若带 `[e:<expr>]` 标签，`<expr>` **必须在 `expressions` 中声明** |
| `speechScenes` | `SpeechScene[]` | `[]` | 情境示例：`{ "context": "场景描述", "line": "[e:idle] 台词" }`；`line` 不可为空且 `[e:...]` 须合法 |
| `habits` | `string[]` | `[]` | 失去生前具体记忆后仍残留的行为习惯（渲染在 `# 留下来的习惯` 段） |
| `bottomLine` | `string[]` | `[]` | 绝不逾越的角色底线 |
| `summons` | `string[]` | `[]` | 激活系统前，系统终端在背包里发出的召唤短句（建议 30 字以内）；写 `[]` 表示保持静默 |
| `actorKnowsBackstory` | `boolean` | `false` | 设为 `true` 时，将全部 `backstory.chapters` 自动脱敏后以「演员私下底稿」方式喂给模型（受 `PromptSettings.actorFrame` 约束，未解锁前只影响潜台词不可说破） |

### 2.3 五维好感表达、切面与背景故事

合法五维键名（`Affinity.DIMENSIONS`）：`closeness`（亲近）、`regard`（认可）、`trust`（信任）、`familiarity`（熟悉）、`curiosity`（好奇）。
合法五档键名：`very_low`（0–9）、`low`（10–29）、`neutral`（30–54）、`high`（55–79）、`very_high`（80–100）。

| 字段 | 类型 | 说明与校验红线 |
| :--- | :--- | :--- |
| `affinityLines` | `Record<维度, Record<档位, string>>` | 描述不同维度处于不同档位时的态度变化；维度键与档位键均严格校验，值不可为空字符串 |
| `facets` | `Facet[]` | 关系解锁切面：`{ "title": "唯一非空标题", "line": "解锁后的相处变化", "requires": { "<维度>": 0..100整数 } }`；`requires` 为空对象表示初始即解锁 |
| `backstory.intro` | `string` | 故事页序幕文字（**仅展示给玩家看，绝不发给大模型**） |
| `backstory.summary` | `string` | 给大模型看的简短背景摘要 |
| `backstory.guard` | `string` | 自定义记忆边界规则（非空时会替代全局 `PromptSettings.memoryBoundary`） |
| `backstory.chapters` | `Chapter[]` | 记忆章节数组，按顺序评估解锁：`{ "id": "唯一非空ID", "title": "章节标题", "text": "第二人称演员脚本（发给模型演出，不直接展示原文）", "recollection": "第一人称故事页正文（展示给玩家阅读，不发给模型）", "requires": { "<维度>": 0..100整数 } }` |

### 2.4 表情、动画、立绘、语音与工具标签

| 字段 | 类型 | 默认值 | 说明与校验红线 |
| :--- | :--- | :--- | :--- |
| `expressions` | `Record<string, string>` | `{}` | `表情名 -> 相对路径`（相对于 `animationDir`）；如 `{"idle": "idle", "smile": "smile"}`（目录或图片文件名，不可为绝对路径或含 `..`） |
| `loopingExpressions` | `string[]` | `[]` | 循环播放的表情名列表（通常填 `["idle"]`），须全部存在于 `expressions` 中且无重复；其余表情单次播完后停留末帧，由舞台在 420ms 交叉淡化中平滑回到待命表情（首个循环表情） |
| `expressionHints` | `Record<string, string>` | `{}` | 给模型看的各表情使用时机提示；键必须全部存在于 `expressions` |
| `animationDir` | `string` | `"animations"` | 动画/表情图子目录（**不可留空**） |
| `portraitDir` | `string` | `"portraits"` | 静态立绘子目录（**不可留空**） |
| `portraitFile` | `string` | `"avatar.png"` | 头像文件名（**不可留空**） |
| `stillFile` | `string` | `"still.png"` | 全身/半身静图文件名（**不可留空**） |
| `stillAspect` | `float` | `0.75` | 声明宽高比元数据（实际渲染会直接读取图片像素尺寸） |
| `referenceFile` | `string` | `"reference/prompt.wav"` | TTS 语音克隆参考音频相对路径；**允许留空 `""`**（表示无默认参考音频） |
| `referenceText` | `string` | `""` | `referenceFile` 对应的精确逐字转写文本 |
| `toolLabels` | `Record<string, string>` | `{}` | 玩家可见的工具执行状态文案（**不发给模型**），支持 `tool` 或 `tool.action`（后者优先）以及 `{subject}` 占位符，例如 `"find_recipes": "正在翻找 {subject} 的配方"`、`"pack_route.read": "正在核对整包路线"` |

### 2.5 主动开口设置（`proactive`）

| 字段 | 类型 | 默认值 | 校验红线 |
| :--- | :--- | :--- | :--- |
| `proactive.enabled` | `boolean` | `false` | 设为 `true` 时，`proactive.prompt` **必须为非空字符串** |
| `proactive.prompt` | `string` | `""` | 主动开口时追加在全局 `PromptSettings.proactive` 之后的人格语境指令；支持 `{observation}` 占位符 |
| `proactive.affinityGates` | `Gate[]` | `[]` | 主动开口好感门槛列表（全部满足才允许主动搭话）：<br>- 按数值：`{ "dimension": "closeness", "minValue": 10 }`（`minValue` 必须为 `[0, 100]` 精确整数）<br>- 按档位：`{ "dimension": "curiosity", "minTier": "low" }`（**务必完全省略 `minValue` 键**，不要写 `"minValue": null`，否则校验器报 `ERROR`！） |

---

## 三、美术与音频资源规格（分辨率、宽高比与编码硬要求）

制作或用 Agent / 图像生成工具准备人格素材时，请严格对照以下规格，避免立绘裁切偏移、切换拉伸变形或动画抖动。

### 3.1 各类资源规格总表（对照内置 `observer` / `demon` 实测值）

| 资源文件 | 用途 | 推荐宽高比 | 推荐分辨率（内置实测参考） | 格式与通道要求 | 关键说明 |
| :--- | :--- | :--- | :--- | :--- | :--- |
| `portraits/avatar.png`（`portraitFile`） | HUD 头像、对话小头像、档位/关系页圆形头像、轮盘中心 | **严格 `1:1`（正方形）** | **`256 × 256`**（高清可用 `512 × 512`；内置两款均为 `256 × 256`） | PNG（RGB 或 RGBA） | **无需手裁圆形或圆角**，框架自动裁圆；人物脸部居中并留出四周安全边距，防圆形裁切削掉头顶/下巴 |
| `portraits/still.png`（`stillFile`） | 人格选择页卡片、初次链接页预览、动画加载前兜底立绘 | **竖构图 `0.63:1`**（约 `5:8`；安全范围 `0.60 ~ 0.75`） | **`720 × 1142`** 或 **`720 × 1143`**（轻量可用 `448 × 711`；内置 `demon` `720×1143`、`observer` `448×711`） | PNG（RGB 或 RGBA） | 人格选择卡使用**顶部对齐 `cover` 裁切**（优先展示上半身，底部溢出裁掉），请把角色头眼放在画面**上方 15%–45%** 处；`stillAspect` 建议填对应比值（如 `0.63`） |
| `animations/<expr>.mp4` | 对话页动态表情循环与触发动画 | **与 `still.png` 及所有表情完全一致，推荐 `0.63:1`** | **`720 × 1142`**（宽高**必须为偶数**以兼容 `yuv420p`；内置 9 段 MP4 全部为 `720 × 1142`） | H.264（`libx264`）、`yuv420p`、**无 B 帧（`-bf 0`）**、无音轨（`-an`） | 展开后会转成 **92% 质量 JPEG 序列帧（不含 Alpha 透明通道）**，因此 MP4 画面必须自带完整和谐的背景底色 |
| `animations/<expr>.png` | 不用视频时的静态表情差分图 | **与 `still.png` 及所有表情完全一致，推荐 `0.63:1`** | **`720 × 1142`**（或 `512 × 812`） | PNG / JPG（PNG 可保留透明通道） | `expressions` 直接指向文件名（如 `"idle": "idle.png"`），同样支持 420ms 平滑交叉淡化 |
| `reference/prompt.wav`（`referenceFile`） | TTS 音色克隆参考音频（可选） | — | `48 kHz`（或 `24 kHz`），**单声道（1ch），16-bit PCM** | WAV，时长 **4 ~ 10 秒**（内置 `observer` 4.8s、`demon` 8.75s） | 干净人声无 BGM；`persona.json` 中 `referenceText` 须与音频逐字完全一致 |

### 3.2 宽高比与布局适配硬规则（务必遵守）

1. **同一人格下所有立绘与表情必须同比例（铁律！）**：
   - `AisysPortraitStage` 会在进入对话页时读取**待命表情**（`loopingExpressions` 第一个，通常是 `idle`）的真实像素宽高比并锁定整个立绘舞台。
   - 所有表情层共享同一个叠层框进行 **420ms 交叉淡化**。如果 `still.png`、`idle.mp4`、`smile.mp4` 之间宽高比不一致，切换表情时画面会被**强行拉伸变形或产生重影错位**！
2. **为什么推荐 `0.63:1` 竖图而不是横图 / 过长全身图**：
   - 对话页右侧立绘容器会根据图片宽高比自动撑宽，但宽度被硬限制在对话框总宽度的 **`20% ~ 42%`**（`FRAME_MIN_SHARE = 0.20`、`FRAME_MAX_SHARE = 0.42`），图片在容器内等比居中显示（不会拉扁）。
   - 横图（如 `16:9`）或正方形大立绘会被限制在 `42%` 宽度上限内，导致上下出现大片空边；而 **`0.60 ~ 0.75`（最佳 `0.63:1`）** 的半身/七分身竖图既能在对话页铺满高度，也能在人格选择卡的顶部对齐裁切中完整露出脸部与肩部。
3. **MP4 帧率、时长与磁盘体积建议**：
   - 帧率推荐 **`24 fps` 或 `30 fps`**（内置 `demon` 24 fps、`observer` 30 fps）。
   - 待命循环（`idle.mp4`）建议 **`4.5 ~ 5.5 秒`**（约 120–140 帧），首尾姿态尽量衔接自然；单次触发表情（`smile` / `serious` 等）建议 **`1.6 ~ 4.2 秒`**（约 40–125 帧），播完停留末帧并自动淡回待命态。
   - 客户端启动时 `PersonaArt` 会用内置 JCodec 把 MP4 逐帧解成 `animations/<expr>/f0000.jpg ...` + `clip.json`（按文件大小与修改时间指纹缓存，覆盖 MP4 后下次启动自动重解）。1 个人格 4–5 段 `720 × 1142` 视频展开约占 **40 ~ 100 MB** 磁盘，请避免使用 1080p/4K 或超过 10 秒的长视频。
4. **必须关闭 B 帧（`-bf 0`）**：
   - 内置纯 Java 解码器 `JCodec` 对 B 帧的重建误差高于微动幅度，带 B 帧的 MP4 解帧后会出现肉眼明显的立绘抖动。请统一使用以下 FFmpeg 命令转码（同时锁定 `720×1142` 偶数尺寸、`yuv420p`、无 B 帧与去音轨）：
     ```bash
     ffmpeg -i input.mp4 -vf "scale=720:1142:force_original_aspect_ratio=increase,crop=720:1142" -c:v libx264 -pix_fmt yuv420p -bf 0 -r 24 -crf 18 -an idle.mp4
     ```
     *(若原视频已是 `0.63:1` 只需缩放到 `720×1142` 无裁切，把 `-vf` 改为 `scale=720:1142` 即可。)*

---

## 四、最小可运行完整人格模板

保存为 `config/minesystem/presets/personas/alchemist/persona.json`（并在同目录放好 `portraits/avatar.png`、`portraits/still.png`、`animations/idle.png`、`animations/smile.png`）：

```json
{
  "schemaVersion": 1,
  "id": "alchemist",
  "name": "炼金术士",
  "codename": "炼金术士",
  "realName": "瑟琳娜·维尔",
  "realNameKana": "Serena Vale",
  "realNameFacet": "真名",
  "aliases": ["术士"],
  "identity": "你是「炼金术士」，与用户绑定的系统。你习惯把世界看成材料、反应与等价交换，说话干脆利落，略带挑剔但极重实证。",
  "coreTension": "嘴上嫌宿主不够严谨，心里却最怕对方在危险实验里吃亏。",
  "values": [
    "实证：配方和机理先查清楚再开口，绝不靠猜。",
    "守约：定好的步骤会盯到底，但不越权替宿主做主。"
  ],
  "relationship": "从冷静的合作关系开始，随相处逐步流露关切；方向始终由宿主决定。",
  "speechStyle": "短句为主，带一点实验记录员式的精准感；不敷衍、不用客服腔。",
  "speechExamples": [],
  "speechScenes": [
    {
      "context": "宿主刚进入世界",
      "line": "[e:idle] 绑定完成了。材料表还是空的，先看看手边有什么吧。"
    },
    {
      "context": "宿主成功做出关键机器",
      "line": "[e:smile] 一次成型，比我预估的利落。"
    }
  ],
  "habits": [
    "看到新模组矿物时会下意识估算它的加工链长度。"
  ],
  "summons": [
    "终端已就绪。右键开启链接，别让材料在背包里落灰。"
  ],
  "actorKnowsBackstory": true,
  "affinityLines": {
    "closeness": {
      "very_low": "保持公事公办的距离。",
      "neutral": "会顺口多问一句你的打算。",
      "very_high": "愿意坦白自己的担忧与旧忆。"
    },
    "trust": {
      "very_low": "提醒风险只说最关键的数据。",
      "high": "知道你会把提醒听进去，敢于交托更复杂的路线建议。"
    }
  },
  "bottomLine": [
    "绝不伪造未查到的配方或进度。",
    "不替宿主强行改路线。"
  ],
  "facets": [
    {
      "title": "笔记共享",
      "line": "整理知识卡时会多写一句避坑备注。",
      "requires": { "familiarity": 25 }
    },
    {
      "title": "真名",
      "line": "愿意把生前的真名交给你，由你决定怎么称呼。",
      "requires": { "closeness": 80, "trust": 75, "familiarity": 75 }
    }
  ],
  "backstory": {
    "intro": "她在成为系统之前，似乎曾在某座充满铜管与蒸馏器的工坊里待过很久。",
    "summary": "曾是执着于安全炼成的炼金学者，现以「炼金术士」代号作为系统绑定在宿主身边。",
    "guard": "",
    "chapters": [
      {
        "id": "copper_notes",
        "title": "焦痕笔记",
        "text": "你想起一本边角被烧焦的铜扣笔记，里面写满失败配方的纠错记录。此刻你只记得那种反复核对数据的执念，还想不起工坊的名字。",
        "recollection": "我刚才突然想起一本边角被烧焦的铜扣笔记，里面记满了我以前做砸过的配方。工坊叫什么还想不起来，只记得我讨厌拿别人的安全去赌运气。",
        "requires": { "familiarity": 20 }
      },
      {
        "id": "true_name",
        "title": "署名",
        "text": "你终于想起签在笔记扉页的名字：瑟琳娜·维尔，Serena Vale。现在你可以亲口告诉宿主，对方可以叫你瑟琳娜，也可以继续叫炼金术士。",
        "recollection": "扉页上的署名我想起来了——瑟琳娜·维尔，Serena Vale。你可以叫我瑟琳娜，也可以继续叫我炼金术士，随你。",
        "requires": { "closeness": 80, "trust": 75, "familiarity": 75 }
      }
    ]
  },
  "expressions": {
    "idle": "idle.png",
    "smile": "smile.png"
  },
  "loopingExpressions": ["idle"],
  "expressionHints": {
    "idle": "常态观察与冷静说明",
    "smile": "宿主的做法漂亮或达成里程碑时的轻笑"
  },
  "toolLabels": {
    "find_recipes": "正在核对 {subject} 的配方",
    "item_info": "正在检视 {subject} 的条目",
    "make_card": "正在整理知识卡：{subject}"
  },
  "animationDir": "animations",
  "portraitDir": "portraits",
  "portraitFile": "avatar.png",
  "stillFile": "still.png",
  "stillAspect": 0.63,
  "referenceFile": "",
  "referenceText": "",
  "proactive": {
    "enabled": true,
    "affinityGates": [
      { "dimension": "closeness", "minValue": 0 }
    ],
    "prompt": "观察到：{observation}。用炼金术士冷静简洁的口吻说一两句有用的提醒或感想。"
  },
  "requiresMod": []
}
```

---

## 五、人格提交前校验对照表（`PersonaValidator` 全部 `ERROR` 项）

- [ ] 根节点是合法 JSON 对象；`schemaVersion` 为 `1`。
- [ ] `id` 非空，不含 `/`、`\`、`..`。
- [ ] `affinityLines` 的维度键 ∈ `{closeness, regard, trust, familiarity, curiosity}`，档位键 ∈ `{very_low, low, neutral, high, very_high}`，值全为非空字符串。
- [ ] `backstory.chapters[].id` 非空且唯一；`facets[].title` 非空且唯一；所有 `requires` 维度合法且值为 `[0, 100]` 整数。
- [ ] 若 `realName` 非空：`realNameFacet` 非空且与某个 `facets[].title` 完全一致。
- [ ] `expressions` 值均为非空相对路径；`expressionHints` 键与 `loopingExpressions` 项全部存在于 `expressions`（且 `loopingExpressions` 无重复）。
- [ ] `speechExamples` 与 `speechScenes[].line` 中所有 `[e:...]` 标签均在 `expressions` 中有定义。
- [ ] 若 `proactive.enabled == true`，`proactive.prompt` 非空；每个 `affinityGates` 项若含 `minValue` 键则必须为 `[0, 100]` 整数，否则 `minTier` 为合法档位。
- [ ] `animationDir`、`portraitDir`、`portraitFile`、`stillFile` 均为非空相对路径；`referenceFile` 可空但不可越界。
- [ ] `avatar.png` 为 `1:1` 正方形（推荐 `256×256`）；`still.png` 与 `animations/` 下全部表情图/视频**分辨率与宽高比一致**（推荐 `720×1142` / `0.63:1`），且 MP4 已用 `-pix_fmt yuv420p -bf 0 -an` 编码。
