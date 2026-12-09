---
name: minesystem-dsh-setup
description: Install, verify, and operate the dsh-minesystem plugin and Minecraft MineSystem MCP bridge when a user asks to set up or connect their Minecraft system mod with DeepSeek Harness (DSH).
---

# MineSystem — DSH 安装与联动指南

当用户发来本机 `dsh-minesystem` 插件目录路径，或说「帮我安装/对接 Minecraft MineSystem 模组」「把 dsh-minesystem 装到 DSH」时，按以下最短步骤执行：

## 1. 从本地释放目录安装 DSH 插件
- 模组启动后会自动把插件释放到 `<游戏目录>/config/minesystem/dsh-plugin/dsh-minesystem`。
- 判断用户当前使用的 DSH Profile（桌面端通常是 `desktop`，网页端通常是 `web`），执行对应本地安装命令：
  - `dsh plugin --profile desktop add "<插件本地目录路径>"`
  - 或 `dsh plugin --profile web add "<插件本地目录路径>"`
- 提示用户重启 / 重载 DSH 使插件挂载生效。

## 2. 验证连接与模组安装
- 插件挂载后调用工具 `mc_install_status`：
  - 确认 **DSH 模型桥** 已在 `127.0.0.1` 启动且写入 `$DSH_HOME/minesystem-bridge.json`；
  - 若 **MC 游戏内 MCP** 尚未连接，检查本机是否已安装 `minesystem-*.jar`：
    - 若未安装，提示用户将 `minesystem-*.jar` 与必需前置 `ApricityUI 1.2.7` 放入 Minecraft 整合包 `mods` 目录；
    - 提示用户启动游戏进入存档，在首次链接页（或「设置 → 模型源」）选择 **DeepSeek Harness (DSH)** 一键直连（无需再填 API Key）。

## 3. 日常联动工具使用规范
- 查玩家实况 / 背包 / 任务目标：`mc_get_status`、`mc_get_inventory`、`mc_get_quests_and_goals`
- 查魔改整合包真实配方：`mc_lookup_recipe`（不要凭原版记忆编造魔改配方）
- 知识卡联动：`mc_search_cards`、`mc_get_card`、`mc_publish_card`（支持 `create` / `update` / `mention`，会在游戏内 K 键轮盘亮起对应角标）
- 直接向游戏内回复：
  - 需要把你在 DSH 整理好的结论/提醒直接以系统口吻播报到游戏 HUD 字幕和聊天记录 → 调用 `mc_speak`
  - 需要触发游戏内系统走完整原生对话或任务规划轮 → 调用 `mc_send_chat`
