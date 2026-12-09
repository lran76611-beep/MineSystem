<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="docs/assets/logo-dark.png">
    <source media="(prefers-color-scheme: light)" srcset="docs/assets/logo-light.png">
    <img alt="MineSystem Logo" src="docs/assets/logo-dark.png" width="760">
  </picture>
</p>

<h1 align="center">MineSystem</h1>

<p align="center">
  <strong>Minecraft 1.20.1 (Forge) · 世界内 AI「觉醒系统」模组 / In-World AI "System" Mod</strong><br>
  <code>mod_id: minesystem</code> · <code>v0.15.243 (Beta 1)</code> · <code>ApricityUI 1.3.2+</code>
</p>

---

## 简介 / Overview

**MineSystem** 是一款运行在 Minecraft 1.20.1（Forge）中的世界内 AI「系统」模组，致力于在 MC 中还原类似网络小说中的「觉醒系统」体验。进入游戏后，你将自动获得一台**系统终端**（也可自行合成），填入任意 OpenAI 兼容 API Key（或连接本地模型 / DSH），即可唤醒并绑定属于你的游戏内系统。

> **English:** **MineSystem** brings the Chinese web-novel "awakening System" experience into Minecraft 1.20.1 (Forge). Receive your **System Terminal** upon joining a world (or craft one), connect your own OpenAI-compatible API key (or local model), and unlock an in-world AI System with real JEI recipe lookup, FTB Quests goal-route planning, dynamic tasks & point shop, shareable knowledge cards, affinity-driven persona stories, optional voice, and full file-driven customization.

### 核心功能 / Key Features
1. **原生对话与世界感知**：支持快捷 `@` 私聊、完整对话面板、HUD 常驻小窗与字幕、主动开口触发，支持接入 DeepSeek / OpenAI / Gemini / Claude / OpenRouter / Ollama / DSH 等 OpenAI 兼容接口。
2. **真实 JEI 物品与合成查询**：基于 JEI 布局与物品 Tooltip 实时查询原版及各类魔改机器合成表，减少幻觉。
3. **目标线、AI 任务与积分商店**：自动导入并分析整合包 **FTB Quests** 章节转化为目标路线；系统可围绕目标动态发布任务并结算系统积分，在服务端权威的积分商店兑换物品或指令礼包（亦支持关闭自动规划，纯自主探索成长）。
4. **知识卡沉淀与分享**：将攻略、配方与经验整理为可搜索、可反复查看、可提及与分享的知识卡。
5. **五维好感与动态人格**：内置**观测者（Observer）**与**恶魔（Demon）**两套带动态表情与阶段故事的人格，随五维关系逐层解锁故事与互动。
6. **零代码全量自定义（对 AI Agent 友好）**：人格（含立绘与 MP4 动画）、目标线、任务线、积分商店、行为技能、提示词与 TTS 适配器全部文件驱动，并附带完整规范文档与 Agent 总入口 [`docs/customization/AGENTS.md`](docs/customization/AGENTS.md)。

> **Beta 预览提示**：当前为首个公开 Beta 版本，国际化支持仍在持续完善中，欢迎通过 [Issues](https://github.com/lran76611-beep/MineSystem/issues) 反馈 Bug 或提出建议！

---

## 环境要求与前置依赖 / Requirements & Dependencies

| 依赖 / Dependency | 版本要求 / Version | 安装端 / Side | 说明 / Notes |
| :--- | :--- | :--- | :--- |
| **Minecraft** | `1.20.1` | 服务端 + 客户端 | — |
| **Forge** | `47.x`（实测 `47.4.0` / `47.4.20`） | 服务端 + 客户端 | Java 17 |
| **[ApricityUI (晴雪UI)](https://www.curseforge.com/minecraft/mc-mods/apricityui)** ([Modrinth](https://modrinth.com/mod/apricityui)) | **`>= 1.3.2`（必需）** | **服务端 + 客户端** | 负责全套原生 UI 面板与 HUD；**联机时双端均须安装** |
| **[Just Enough Items (JEI)](https://www.curseforge.com/minecraft/mc-mods/jei)** | `>= 15`（可选，强烈推荐） | 客户端 | 解锁真实魔改配方与物品提示查询 |
| **[FTB Quests](https://www.curseforge.com/minecraft/mc-mods/ftb-quests-neoforge)** & **[FTB Teams](https://www.curseforge.com/minecraft/mc-mods/ftb-teams-neoforge)** | 可选 | 服务端 + 客户端 | 自动导入整合包任务章节为目标线，并按小队同步进度 |

- **自备 API Key（BYOK）**：模组不内置免费大模型后端，需要自行填入 API Key 或本地 Ollama / vLLM / DSH 端点。密钥仅保存在玩家本地客户端，**不会**上传至多人服务器。
- **联机说明**：MineSystem 不是纯客户端模组。AI 密钥、界面与语音在客户端，但**任务结算、奖励发放、积分商店与 FTB 目标导入均由服务端权威负责**，联机时双端必须同时安装 `MineSystem` 与 `ApricityUI 1.3.2+`。
- **内置编解码**：语音 MP3 解码（私有重定位 JLayer）与动态立绘 MP4 解帧（JCodec）均已内置，无需额外安装 FFmpeg。

---

## 快速上手 / Quick Start

1. 将 `minesystem-0.15.243.jar` 与 `ApricityUI-forge-1.20.1-1.3.2.jar` 放入 `mods/` 目录后启动游戏。
2. 首次进入世界会自动获赠一台 **「系统终端」（`minesystem:system_link`）**（亦可随时用 `书 + 玻璃板 + 铜锭` 合成）。
3. 右键系统终端开启初次链接向导：选择人格 → 填入模型源与 API Key（支持密文防直播泄露）→ 选择是否开启自动规划 → 激活绑定。
4. 常用快捷键：
   - 聊天栏输入 **`@`** 快速补全系统称呼呼出快捷聊天；
   - 按住 **`K`** 打开功能轮盘（数字键 `1`–`9`、`0` 直达全部面板）；
   - **`P`** 切换角落常驻小窗 · **`H`** 开关 HUD · **`V`** 按键说话。

---

## 自定义文档导航 / Customization Docs (Human & AI-Agent Ready)

> **想让 AI Agent（如 Claude Code / Cursor / Codex / Antigravity）帮你自动定制人格、商店或整合包目标线？**  
> 直接将 [`docs/customization/AGENTS.md`](docs/customization/AGENTS.md) 和对应专题文档提供给 Agent 即可，内含精确路径路由、字段红线、美术比例规范与防踩坑清单。

| 文档 | 主题 | 适合谁看 |
| :--- | :--- | :--- |
| [`AGENTS.md`](docs/customization/AGENTS.md) | **AI Agent 专用总入口、任务路由与防错红线** | 用 AI 自动化定制的用户 & Agent |
| [`01-personas.md`](docs/customization/01-personas.md) | **自定义系统人格**：`persona.json`、立绘比例、无 B 帧 MP4 动画、故事章节与好感门控 | 角色创作者 / Agent |
| [`02-goals-and-quests.md`](docs/customization/02-goals-and-quests.md) | **自定义目标线与任务线**：`GoalSet`、`QuestLine`、9 种条件引擎与 FTB 导入 | 整合包作者 / Agent |
| [`03-shop.md`](docs/customization/03-shop.md) | **自定义积分商店**：`tiers.json`、`catalog/*.json`、NBT 道具与命令礼包 | 整合包作者 / 服主 / Agent |
| [`04-skills.md`](docs/customization/04-skills.md) | **自定义行为技能**：`skills/*.md` Frontmatter 与 2 秒热重载 | 进阶玩家 / 整合包作者 |
| [`05-prompts-proactive-affinity.md`](docs/customization/05-prompts-proactive-affinity.md) | **提示词、主动开口与好感机制**：`prompts.json`、`proactive.json`、`affinity_stages.json` 与非规划信任路径 | 调教爱好者 / 整合包作者 |
| [`06-voice-tts.md`](docs/customization/06-voice-tts.md) | **语音合成与语音配置**：OpenAI / Gradio TTS 适配器编写与 `voice.json` | 本地 TTS 玩家 / Agent |
| [`07-datapack-and-server.md`](docs/customization/07-datapack-and-server.md) | **数据包、指令运维与本地 MCP / DSH 桥接**：标签、指令、快捷键与 9 个 MCP 工具 | 整合包作者 / 服主 / 开发者 |

---

## 从源码构建 / Building from Source

需要 **JDK 17+**（Gradle 工具链目标为 Java 17）：

```bash
git clone https://github.com/lran76611-beep/MineSystem.git
cd MineSystem
./gradlew test build
```

Windows PowerShell：

```powershell
.\gradlew.bat test build
```

构建产物位于 `build/libs/minesystem-<version>.jar`（所有编译期可选依赖均从官方 Maven 仓库自动拉取，仓库内不打包任何第三方二进制 JAR）。

---

## 开源致谢 / Acknowledgements

衷心感谢以下优秀开源项目与作者为本模组提供的底层支持与生态集成（完整许可清单见 [`THIRD_PARTY_NOTICES.md`](THIRD_PARTY_NOTICES.md)）：

- **[ApricityUI (晴雪UI)](https://www.curseforge.com/minecraft/mc-mods/apricityui)**（by **MerrySnow / Tower of Sighs**，LGPL-2.1）— 为 Minecraft 带来现代 HTML/CSS/JS 原生 UI 与 HUD 渲染能力，是 MineSystem 全部界面的核心基石。
- **[MinecraftForge](https://github.com/MinecraftForge/MinecraftForge)**（LGPL-2.1）— Minecraft 1.20.1 模组加载器与 ForgeGradle 构建工具链。
- **[Just Enough Items (JEI)](https://github.com/mezz/JustEnoughItems)**（by **mezz**，MIT）— 强大的配方与物品查询生态，让系统能够可靠查证魔改合成表。
- **[FTB Quests](https://github.com/FTBTeam/FTB-Quests)** / **[FTB Teams](https://github.com/FTBTeam/FTB-Teams)** / **[FTB Library](https://github.com/FTBTeam/FTB-Library)**（by **FTB Team**）— 整合包任务与小队生态（仅编译期按官方 Maven 接入，未包含其代码或 JAR）。
- **[JLayer](https://github.com/umjammer/jlayer)**（LGPL-2.1）与 **[JCodec](https://github.com/jcodec/jcodec)**（BSD-2-Clause）— 纯 Java MP3 语音解码与 H.264/MP4 动态立绘解帧支持。
- **[DeepSeek Harness (DSH)](https://github.com/deepseek-ai)** / **Cordis** 与 **Model Context Protocol (MCP)** 生态 — 支撑本地代理桥接与 `dsh-minesystem` 联动体验。
- **[OW2 ASM](https://asm.ow2.io/)**（BSD-3-Clause）与 **[JUnit 5](https://junit.org/junit5/)**（EPL-2.0）— 构建期依赖隔离重定位与 2,800+ 项自动化测试保障。

---

## 许可协议 / License

- **代码（`src/main/java/**`、`src/test/java/**`、`build-tools/**`、内嵌 `dsh-minesystem`）**：[MIT License](LICENSE)
- **内置美术与文案资源（`src/main/resources/**`、`docs/assets/**`）**：[CC-BY-4.0](https://creativecommons.org/licenses/by/4.0/)
- 详见 [`LICENSE`](LICENSE) 与 [`THIRD_PARTY_NOTICES.md`](THIRD_PARTY_NOTICES.md)。
