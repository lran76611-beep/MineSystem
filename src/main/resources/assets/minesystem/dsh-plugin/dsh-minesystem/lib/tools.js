/**
 * Registers Minecraft MineSystem tools into DSH via ctx.tools.
 * Every gameplay tool proxies over loopback Streamable HTTP MCP to the live Mod.
 */
import { PLUGIN_NAME, PLUGIN_VERSION } from './discovery.js';
import { scanLocalModInstallations } from './mc-mcp-client.js';

function textOutput() {
  return {
    schema: {
      type: 'object',
      properties: {
        ok: { type: 'boolean' },
        text: { type: 'string' },
      },
      required: ['ok', 'text'],
      additionalProperties: true,
    },
    render: (_args, value) => [{ type: 'text', text: typeof value === 'string' ? value : value?.text || JSON.stringify(value) }],
  };
}

/** Compiles shorthand parameter specs into standard JSON Schema object definitions expected by DSH gateways. */
export function compileParametersSchema(spec) {
  if (spec && typeof spec === 'object' && spec.type === 'object' && spec.properties) return spec;
  const properties = {};
  const required = [];
  for (const [key, raw] of Object.entries(spec || {})) {
    if (!raw || typeof raw !== 'object') continue;
    const prop = { type: raw.type || 'string' };
    if (typeof raw.description === 'string' && raw.description) prop.description = raw.description;
    if (raw.items && typeof raw.items === 'object') prop.items = raw.items;
    if (Array.isArray(raw.enum)) prop.enum = raw.enum;
    properties[key] = prop;
    if (raw.required) required.push(key);
  }
  return required.length > 0
    ? { type: 'object', properties, required }
    : { type: 'object', properties };
}

/** Tool definitions exported cleanly so unit tests and DSH host share one source of truth. */
export function createToolSpecs(mcClient, bridge) {
  const proxy = (toolName) => async (args) => {
    const res = await mcClient.callTool(toolName, args || {});
    return { ok: !res.isError, text: res.text };
  };

  return [
    {
      name: 'mc_get_status',
      description: '读取当前 Minecraft 存档的玩家实时状态（血量、饥饿、坐标、维度、生物群系、当前系统人格与在线状态）。',
      parameters: {},
      execute: proxy('mc_get_status'),
    },
    {
      name: 'mc_get_inventory',
      description: '读取当前 Minecraft 玩家的背包物品、主副手与装备摘要。',
      parameters: {
        filter: { type: 'string', description: '可选：按名称或物品 ID 关键词过滤' },
      },
      execute: proxy('mc_get_inventory'),
    },
    {
      name: 'mc_get_quests_and_goals',
      description: '读取当前 Minecraft 追踪任务、进行中任务列表、整合包目标路线进度及待领奖提醒。',
      parameters: {
        status: { type: 'string', description: '可选：active / done / all（默认 active）' },
      },
      execute: proxy('mc_get_quests_and_goals'),
    },
    {
      name: 'mc_search_cards',
      description: '按关键词搜索玩家在 Minecraft 中已保存的知识卡库（支持多词分词检索）。',
      parameters: {
        query: { type: 'string', description: '搜索关键词（可留空列出最新知识卡）' },
        limit: { type: 'number', description: '最多返回条数（默认 10）' },
      },
      execute: proxy('mc_search_cards'),
    },
    {
      name: 'mc_get_card',
      description: '按知识卡 ID 读取某张知识卡的完整结构化正文。',
      parameters: {
        id: { type: 'string', required: true, description: '知识卡 ID（例如 card-xxx）' },
      },
      execute: proxy('mc_get_card'),
    },
    {
      name: 'mc_lookup_recipe',
      description: '查询当前 Minecraft 整合包中某个物品/配方的真实信息（基于游戏内注册表与配方库，避免魔改包编造配方）。',
      parameters: {
        query: { type: 'string', required: true, description: '物品中文名、英文名或物品 ID' },
      },
      execute: proxy('mc_lookup_recipe'),
    },
    {
      name: 'mc_publish_card',
      description: '向游戏内推送一张知识卡：新建（create）、原地更新（update）或提及已有知识卡（mention），会在游戏内 K 键轮盘点亮对应提示角标。',
      parameters: {
        action: { type: 'string', description: 'create / update / mention（默认：传 id 且无正文时为 mention，有正文时为 update，否则 create）' },
        id: { type: 'string', description: '已有知识卡 ID（update / mention 时必填）' },
        kind: { type: 'string', description: '卡片类型：item / mob / structure / event / enchantment / potion / mechanic' },
        title: { type: 'string', description: '卡片标题' },
        summary: { type: 'string', description: '一句话结论摘要' },
        body: { type: 'string', description: '正文内容（支持多行要点）' },
        icon: { type: 'string', description: '可选物品 ID 图标（如 minecraft:iron_ingot）' },
        tags: { type: 'array', items: { type: 'string' }, description: '可选标签列表' },
      },
      execute: proxy('mc_publish_card'),
    },
    {
      name: 'mc_speak',
      description: '直接以游戏内系统身份在 Minecraft 画面中向玩家回复或播报（触发 HUD 字幕、表情、语音播报并写入游戏聊天记录）。',
      parameters: {
        text: { type: 'string', required: true, description: '要对游戏内玩家说的内容（可含表情标签）' },
      },
      execute: proxy('mc_speak'),
    },
    {
      name: 'mc_send_chat',
      description: '向游戏内系统发送一条对话消息，触发游戏内原生系统完整对话/规划流程，并返回系统的回复结果。',
      parameters: {
        message: { type: 'string', required: true, description: '发给游戏内系统的话或指令' },
        timeout_ms: { type: 'number', description: '可选等待回复超时毫秒数（默认 45000）' },
      },
      execute: proxy('mc_send_chat'),
    },
    {
      name: 'mc_install_status',
      description: '检查本机 DSH 桥接状态、Minecraft 模组是否已运行并连接，以及常见启动器目录中是否已安装 minesystem JAR。',
      parameters: {},
      execute: async () => {
        const mc = await mcClient.probeStatus();
        const jars = scanLocalModInstallations();
        const b = bridge.snapshot();
        const lines = [
          `插件：${PLUGIN_NAME} v${PLUGIN_VERSION}`,
          `DSH 模型桥：运行中（${b.baseUrl || '未启动'}，默认模型：${b.defaultModel || '未设置'}）`,
          `MC 游戏内 MCP：${mc.connected ? `已连接（Mod ${mc.modVersion || '未知'}，存档 ${mc.world || '当前世界'}）` : `未连接（${mc.reason || '游戏未启动或未进存档'}）`}`,
          `已发现本机模组 JAR：${jars.length ? jars.join(' ; ') : '常见默认目录未扫描到（若使用第三方启动器如 PCL/HMCL/Prism，请询问玩家整合包 mods 路径）'}`,
        ];
        return { ok: true, text: lines.join('\n') };
      },
    },
  ];
}

export async function registerMcTools(ctx, mcClient, bridge, log = () => {}) {
  // Optional service: under cordis 4 a bare `ctx.tools` access throws
  // `cannot get property "tools" without inject` unless 'tools' is declared in
  // the plugin's inject; ctx.get() reads it without that requirement.
  const tools = typeof ctx?.get === 'function' ? ctx.get('tools') : ctx?.tools;
  if (!tools?.register) {
    log('warn', 'ctx.tools.register unavailable; skipping DSH tool registration');
    return () => {};
  }
  const disposers = [];
  for (const spec of createToolSpecs(mcClient, bridge)) {
    const tool = {
      name: spec.name,
      description: spec.description,
      parameters: compileParametersSchema(spec.parameters),
      output: textOutput(),
      execute: async (args) => spec.execute(args || {}),
    };
    const dispose = tools.register(tool);
    if (typeof dispose === 'function') disposers.push(dispose);
  }
  return () => {
    for (const fn of disposers) {
      try { fn(); } catch { /* ignore */ }
    }
  };
}
