/**
 * dsh-minesystem — DeepSeek Harness (DSH) Cordis plugin for Minecraft MineSystem.
 *
 * 1. Exposes a loopback-only OpenAI-compatible bridge backed by DSH's ctx.llm so the Minecraft mod
 *    can reuse DSH's configured models with zero API-key re-entry and 100% native in-game UX.
 * 2. Auto-discovers the Minecraft mod's local Streamable HTTP MCP server so DSH can inspect live
 *    gameplay state/inventory/quests/recipes/cards, push or mention knowledge cards, and speak or
 *    chat directly back into Minecraft.
 */
import { PLUGIN_NAME, resolveDshHome } from './discovery.js';
import { DshLlmBridge } from './llm-bridge.js';
import { McMcpClient } from './mc-mcp-client.js';
import { registerMcTools } from './tools.js';

let z = null;
try {
  ({ default: z } = await import('@deepseek-ai/schemastery'));
} catch {
  /* optional when running standalone unit tests */
}

export const name = PLUGIN_NAME;
// cordis 4 (@deepseek-ai/cordis ^4) resolves `inject` into a service→intercept
// map: an array lists required services, an object maps *service names* to
// intercept config. The `{ required, optional }` shape is not supported — it
// would be read as services literally named "required"/"optional" and the
// plugin would stay pending forever (no error, apply() never runs). Optional
// services are read with ctx.get() instead; see defaultSelection below.
export const inject = ['llm'];

export const Config = z
  ? z.object({
      port: z.number().default(0).description('本机模型桥监听端口（0 = 自动分配空闲端口，固定仅监听 127.0.0.1）'),
      registerMcTools: z.boolean().default(true).description('是否在 DSH 对话中自动注册 Minecraft 联动工具（查状态/背包/配方/知识卡/游戏内回复）'),
      mcpTimeoutMs: z.number().default(45_000).description('调用游戏内 MCP 工具的超时毫秒数（mc_send_chat 需要留足系统回复时间）'),
    })
  : undefined;

export function apply(ctx, config = {}) {
  const log = (level, msg) => {
    const line = `[${PLUGIN_NAME}] ${msg}`;
    if (level === 'warn' || level === 'error') console.warn(line);
    else console.info(line);
  };

  const dshHome = resolveDshHome();
  const mcClient = new McMcpClient({
    dshHome,
    timeoutMs: Number(config?.mcpTimeoutMs) > 0 ? Number(config.mcpTimeoutMs) : 45_000,
  });

  const bridge = new DshLlmBridge({
    llm: ctx.llm,
    defaultSelection: () => {
      try {
        // Optional service: read through ctx.get() — a bare property access
        // throws `cannot get property "..." without inject` under cordis 4.
        const agentDefaultModel = typeof ctx.get === 'function' ? ctx.get('agentDefaultModel') : undefined;
        return agentDefaultModel?.currentSelection?.();
      } catch {
        return undefined;
      }
    },
    isMcConnected: () => mcClient.isLikelyConnected(),
    dshHome,
    port: Number.isInteger(config?.port) ? config.port : 0,
    log,
  });

  ctx.effect(() => {
    let disposeTools = () => {};
    let disposed = false;

    const cleanupOnExit = () => {
      bridge.stop().catch(() => {});
    };
    process.once('exit', cleanupOnExit);

    (async () => {
      try {
        await bridge.start();
        if (disposed) {
          await bridge.stop();
          return;
        }
        if (config?.registerMcTools !== false) {
          disposeTools = await registerMcTools(ctx, mcClient, bridge, log);
          if (disposed) disposeTools();
        }
      } catch (err) {
        log('error', `启动失败：${err?.message || err}`);
      }
    })();

    return () => {
      disposed = true;
      process.off('exit', cleanupOnExit);
      try { disposeTools(); } catch { /* ignore */ }
      bridge.stop().catch(() => {});
    };
  });
}
