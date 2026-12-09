# 自定义语音合成（TTS 适配器）与语音配置

MineSystem 支持 **语音识别（ASR，按键说话或常开 VAD）** 与 **逐句流式语音合成（TTS，内置 WAV 及私密重定位的 MP3 解码器）**。除了内置的 5 个 TTS 预设外，任何 HTTP JSON 接口或本地 Gradio WebUI 都可以通过在 `config/minesystem/tts/` 新增一个 `.json` 文件直接接入。

---

## 一、目录位置与内置 TTS 适配器

- **适配器目录（客户端）**：`config/minesystem/tts/*.json`（不区分 `.json` 大小写，按 `name` 排序展示；修改或新增后需**重启客户端**）。
- **语音主配置（客户端）**：`config/minesystem/voice.json`（含明文 API Key，**不要提交到公开仓库或让无关 Agent 打印**；推荐在游戏内「设置 → 语音」页修改并实时生效）。
- **内置 5 个默认适配器**（首次启动自动释放，不覆盖已有修改）：

| 文件 / `id` | `kind` | 默认 `baseUrl` | 典型用途 |
| :--- | :--- | :--- | :--- |
| `openai.json` | `openai` | `""`（回退 `https://api.openai.com/v1`） | 标准 OpenAI `/audio/speech` 及各类兼容代理网关 |
| `siliconflow.json` | `openai` | `https://api.siliconflow.cn/v1` | SiliconFlow 国内站（CosyVoice2 / IndexTTS-2，支持上传参考音频克隆音色） |
| `siliconflow-global.json` | `openai` | `https://api.siliconflow.com/v1` | SiliconFlow 国际站（同上，支持音色克隆） |
| `gpt-sovits-api2.json` | `openai` | `http://127.0.0.1:9880` | 本机 GPT-SoVITS `api_v2`（演示如何用 `extra` + 占位符对接自有 JSON 协议） |
| `voxcpm-webui.json` | `gradio` | `http://127.0.0.1:8808` | 本地 VoxCPM2 Gradio WebUI（演示 `gradio` 位置参数、常量与随机种子映射） |

---

## 二、`TtsAdapter` 完整 Schema（`config/minesystem/tts/*.json`）

### 2.1 通用字段

| 字段 | 类型 | 必填 | 默认值 | 说明 |
| :--- | :--- | :--- | :--- | :--- |
| `id` | `string` | **是** | `""` | 适配器唯一 ID，留空则跳过文件 |
| `name` | `string` | 推荐 | `""` | 设置页下拉框显示名称 |
| `description` | `string` | 否 | `""` | 设置页说明文字 |
| `kind` | `string` | **是** | `"openai"` | 仅支持 **`"openai"`**（任意 HTTP JSON POST）或 **`"gradio"`**（Gradio 队列 SSE 协议）；其他值直接跳过 |
| `baseUrl` | `string` | 否 | `""` | 默认服务地址（`localhost` 会自动改写为 `http://127.0.0.1`，无协议头自动补 `http://`） |

### 2.2 `kind: "openai"`（任意 HTTP JSON 接口）专用字段

发送 `POST {baseUrl}{path}`（连接超时 15s，读取超时 90s），若 `voice.json` 配了 `tts.apiKey` 则附带 `Authorization: Bearer <key>`；响应体直接作为音频字节流解码（支持 WAV / MP3）。

| 字段 | 类型 | 默认值 | 说明 |
| :--- | :--- | :--- | :--- |
| `path` | `string` | `"/audio/speech"` | 请求路径（留空回退 `"/audio/speech"`） |
| `inputField` | `string` | `"input"` | 待合成文本的 JSON 键名（留空回退 `"input"`） |
| `modelField` | `string` | `"model"` | 模型名 JSON 键名；**设 `""` 则省略该字段且设置页隐藏模型框** |
| `voiceField` | `string` | `"voice"` | 音色名 JSON 键名；**设 `""` 则省略该字段且设置页隐藏音色框** |
| `formatField` | `string` | `"response_format"` | 音频格式 JSON 键名；**设 `""` 则省略该字段且设置页隐藏格式框**（格式自动规范为 `mp3/wav/opus/flac/aac`，其余回退 `wav`） |
| `clonePath` | `string` | `""` | 音色克隆上传接口路径（如 `"/uploads/audio/voice"`），非空时设置页显示克隆按钮与音色名框 |
| `extra` | `Record<string, string>` | `{}` | 附加顶层 JSON 键值，支持下方占位符替换（**注意**：`extra` 中所有值在序列化时均按 JSON 字符串写入，如 `false` 会序列化为 `"false"`） |

**`extra` 支持的占位符**：
- `{text}`、`{model}`、`{voice}`、`{format}`、`{control}`（设置页音色控制指令）
- `{refText}`（参考音频转写文字，留空时回退当前人格的 `referenceText`）
- `{refPath}`（参考音频本机绝对路径，留空时回退当前人格的 `referenceFile`）
- `{refB64}`（参考音频 Base64 编码）
- `{refDataUri}`（带自动嗅探 MIME 头的 Data URI，如 `data:audio/wav;base64,...`）
- **自动省略规则**：若某条 `extra` 值含 `{refPath}` / `{refB64}` / `{refDataUri}` 但未找到有效参考音频文件，**整条键会被自动省略**，不会发送失效占位符。

### 2.3 `kind: "gradio"`（本地 Gradio WebUI）专用字段

执行完整 Gradio 流程：`GET /config`（解析 `fn_index`）→（可选）`POST /gradio_api/upload` 上传参考音频 → `POST /gradio_api/queue/join` → `GET /gradio_api/queue/data` 监听 SSE 直到 `process_completed` → `GET` 下载音频。

| 字段 | 类型 | 默认值 | 说明 |
| :--- | :--- | :--- | :--- |
| `apiName` | `string` | `"generate"` | 当 `fnIndex` 为空时，用于匹配 `/config` 中 `dependencies[].api_name` |
| `fnIndex` | `int \| null` | `null` | 显式指定 Gradio 函数索引；省略或 `null` 时自动从 `/config` 解析并按 `baseUrl` 缓存 |
| `argCount` | `int` | `0` | Gradio 位置参数数组 `data` 的总长度 |
| `args` | `Record<string, int>` | `{}` | 动态槽位映射（0 起始下标），合法键名：`"text"`、`"control"`、`"reference"`（自动上传并包装为 `gradio.FileData`）、`"refText"`、`"refTextToggle"`（布尔：参考文本非空即 `true`） |
| `constants` | `Record<string, any>` | `{}` | 固定参数表，键为字符串下标（如 `"5"`），值支持数字、布尔、字符串（先于 `args` 填充） |
| `seedIndex` | `int \| null` | `null` | 随机种子槽位下标（自动填入 `[0, 2^31)` 随机整数） |
| `timeoutSeconds` | `int` | `300` | SSE 队列等待超时秒数（`<= 0` 回退 `300`） |

> 设置页会根据你写的 `args` / `extra` 占位符**自动决定显示哪些输入框**：例如只有 `extra` 用到 `{control}` 或 Gradio `args` 含 `"control"` 时才显示「音色控制指令」框。

---

## 三、自定义适配器示例

### 示例 A：接入自定义本地 HTTP TTS（`config/minesystem/tts/my-local-tts.json`）

```json
{
  "id": "my-local-tts",
  "name": "本地自定义 TTS（端口 8000）",
  "description": "通过 JSON POST /synthesize 合成 WAV 音频，支持参考音频与转写文本。",
  "kind": "openai",
  "baseUrl": "http://127.0.0.1:8000",
  "path": "/synthesize",
  "inputField": "text",
  "modelField": "",
  "voiceField": "speaker",
  "formatField": "",
  "extra": {
    "lang": "zh",
    "prompt_text": "{refText}",
    "prompt_wav": "{refPath}",
    "style_prompt": "{control}"
  }
}
```

### 示例 B：接入本地 Gradio TTS（`config/minesystem/tts/my-gradio-tts.json`）

```json
{
  "id": "my-gradio-tts",
  "name": "自定义 Gradio TTS（端口 7860）",
  "description": "对接本地 Gradio 6 /predict 接口。",
  "kind": "gradio",
  "baseUrl": "http://127.0.0.1:7860",
  "apiName": "predict",
  "argCount": 6,
  "args": {
    "text": 0,
    "reference": 1,
    "refText": 2,
    "control": 3
  },
  "constants": {
    "4": 1.0
  },
  "seedIndex": 5,
  "timeoutSeconds": 180
}
```

---

## 四、`voice.json` 结构速查（字段参考）

`config/minesystem/voice.json` 结构如下（不含真实密钥，仅作结构参考）：

```json
{
  "voiceEnabled": false,
  "asr": {
    "baseUrl": "https://api.siliconflow.cn/v1",
    "apiKey": "",
    "model": "FunAudioLLM/SenseVoiceSmall",
    "language": "zh"
  },
  "tts": {
    "enabled": false,
    "adapterId": "openai",
    "baseUrl": "https://api.openai.com/v1",
    "apiKey": "",
    "model": "tts-1",
    "voice": "alloy",
    "control": "",
    "format": "wav",
    "volume": 1.0,
    "refAudioPath": "",
    "refText": "",
    "cloneName": ""
  },
  "listen": {
    "alwaysOn": false,
    "micSeconds": 15,
    "silenceMs": 900,
    "minSpeechMs": 300,
    "energyThreshold": 500,
    "preRollMs": 300
  }
}
```

- **监听与 VAD 运行时钳位范围**：
  - `listen.micSeconds`：`[2, 120]` 秒；`listen.silenceMs`：`[200, 5000]` 毫秒；`listen.minSpeechMs`：`[100, 3000]` 毫秒；`listen.energyThreshold`：`>= 0`（16 kHz 单声道 20ms 帧 RMS；预设：安静 `300` / 正常 `500` / 嘈杂 `900`）；`listen.preRollMs`：`[0, 2000]` 毫秒；`tts.volume`：`[0.0, 1.0]`。
- **游戏内测试命令**：
  - `/minesystem voice on|off`：开关语音总开关
  - `/minesystem voice stop`：立即停止当前播报
  - `/minesystem voice speak <测试文本>`：直接测试当前 TTS 配置
  - `/minesystem voice play <本地音频路径>`：播放本地 WAV/MP3 验证音频输出
