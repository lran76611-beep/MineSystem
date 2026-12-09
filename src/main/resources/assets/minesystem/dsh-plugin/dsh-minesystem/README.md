# dsh-minesystem

让 **DeepSeek Harness (DSH)** 与 **MineSystem（Minecraft 1.20.1 Forge 系统模组）** 原生双向互通的官方插件与 MCP 桥接包。本插件已直接内嵌在 `minesystem` 模组 JAR 内，启动游戏时自动释放至：

```text
<游戏目录>/config/minesystem/dsh-plugin/dsh-minesystem/
```

- **在 MC 游戏里玩**：直接复用你在 DSH 里已经配好的模型，**免填 API Key**，对话、后台规划、知识卡「提及」与轮盘角标、语音、表情、60FPS HUD **100% 保持原模组完整体验**。
- **在 DSH 桌面里聊 MC**：自动发现本机运行中的 Minecraft 模组 MCP 服务，查玩家状态 / 背包 / 任务 / 目标 / 魔改配方 / 知识卡，还能直接 **往游戏推送或提及知识卡**、**以系统身份在游戏画面出字幕/回复（`mc_speak`）**，或 **发消息给游戏内系统执行原生对话（`mc_send_chat`）**。

---

## 一句话让 DSH 自动装好（推荐，无需联网访问 GitHub）

1. 启动一次装有 `MineSystem` 的 Minecraft，模组会自动把本插件释放到 `<游戏目录>/config/minesystem/dsh-plugin/dsh-minesystem/`。
2. 在游戏内初次链接页（或按 `K` 打开指南 → `DSH 联动`）点击 **「一键复制给 DSH 的安装口令」**，直接粘贴发送给你的 **DSH（桌面端或 Web 端）** 即可。

---

## 手动安装命令

```bash
# DSH 桌面端（desktop profile）
dsh plugin --profile desktop add "<游戏目录>/config/minesystem/dsh-plugin/dsh-minesystem"

# DSH Web 端（web profile）
dsh plugin --profile web add "<游戏目录>/config/minesystem/dsh-plugin/dsh-minesystem"
```

安装后重启一次 DSH，切回 Minecraft 打开首次链接页（或「设置 → 模型源」），选择 **DeepSeek Harness (DSH)** 点击「检测并读取 DSH 模型」即可一键直连。

---

## 安全与边界

- 所有桥接端口（DSH 模型桥与 MC 本地 MCP）严格只绑定 `127.0.0.1`，不对外网/局域网暴露。
- 每次启动生成独立随机 Bearer Token，真实上游 API Key 永远留在 DSH 进程内存里，不写入发现文件也不透传给 Minecraft。
- 发现文件位于 `$DSH_HOME/minesystem-bridge.json`（DSH → MC）与 `$DSH_HOME/minesystem-mc-mcp.json`（MC → DSH），进程退出自动清理。

---

## 本地测试

```bash
node --test test/*.test.mjs
```
