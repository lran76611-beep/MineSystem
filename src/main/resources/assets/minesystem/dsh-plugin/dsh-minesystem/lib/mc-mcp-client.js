/**
 * Lightweight MCP Streamable HTTP client for connecting DSH to the running
 * Minecraft MineSystem LocalMcpServer (auto-discovered via $DSH_HOME).
 */
import { existsSync, readdirSync } from 'node:fs';
import { homedir } from 'node:os';
import { join } from 'node:path';
import {
  PLUGIN_NAME,
  PLUGIN_VERSION,
  mcMcpDiscoveryPath,
  readJsonQuiet,
  resolveDshHome,
} from './discovery.js';

export class McMcpClient {
  constructor(options = {}) {
    this.dshHome = options.dshHome || resolveDshHome();
    this.discoveryPath = mcMcpDiscoveryPath(this.dshHome);
    this.timeoutMs = options.timeoutMs || 30_000;
    this.nextRpcId = 1;
    this.sessionKey = '';
    this.sessionId = '';
    this.lastConnectedAt = 0;
  }

  readEndpoint() {
    const info = readJsonQuiet(this.discoveryPath);
    if (!info || typeof info.mcpUrl !== 'string' || !info.mcpUrl.startsWith('http://127.0.0.1:')) {
      return null;
    }
    return {
      mcpUrl: info.mcpUrl,
      healthUrl: typeof info.healthUrl === 'string' ? info.healthUrl : '',
      token: typeof info.token === 'string' ? info.token : '',
      modVersion: typeof info.modVersion === 'string' ? info.modVersion : '',
      world: typeof info.world === 'string' ? info.world : '',
      pid: info.pid,
    };
  }

  isLikelyConnected() {
    return this.readEndpoint() !== null;
  }

  async rpc(endpoint, method, params = {}) {
    const headers = {
      'Content-Type': 'application/json',
      Accept: 'application/json, text/event-stream',
    };
    if (endpoint.token) headers.Authorization = `Bearer ${endpoint.token}`;
    if (this.sessionId && method !== 'initialize') headers['Mcp-Session-Id'] = this.sessionId;

    const controller = new AbortController();
    const timer = setTimeout(() => controller.abort(), this.timeoutMs);
    try {
      const response = await fetch(endpoint.mcpUrl, {
        method: 'POST',
        headers,
        body: JSON.stringify({
          jsonrpc: '2.0',
          id: this.nextRpcId++,
          method,
          params,
        }),
        signal: controller.signal,
      });
      const sid = response.headers.get('mcp-session-id');
      if (sid) this.sessionId = sid;
      if (!response.ok) {
        const errText = await response.text().catch(() => '');
        throw new Error(`MC MCP HTTP ${response.status}${errText ? `: ${errText.slice(0, 200)}` : ''}`);
      }
      const data = await response.json();
      if (data.error) {
        throw new Error(data.error.message || `MCP error ${data.error.code}`);
      }
      this.lastConnectedAt = Date.now();
      return data.result;
    } finally {
      clearTimeout(timer);
    }
  }

  async ensureInitialized(endpoint) {
    const key = `${endpoint.mcpUrl}|${endpoint.token}`;
    if (this.sessionKey === key && this.sessionId) return;
    this.sessionKey = key;
    this.sessionId = '';
    await this.rpc(endpoint, 'initialize', {
      protocolVersion: '2025-03-26',
      capabilities: {},
      clientInfo: { name: PLUGIN_NAME, version: PLUGIN_VERSION },
    });
  }

  async listTools() {
    const endpoint = this.readEndpoint();
    if (!endpoint) {
      throw new Error('未检测到正在运行的 Minecraft 系统模组（请先启动游戏并进入已激活系统的世界）。');
    }
    await this.ensureInitialized(endpoint);
    const result = await this.rpc(endpoint, 'tools/list', {});
    return Array.isArray(result?.tools) ? result.tools : [];
  }

  async callTool(name, args = {}) {
    const endpoint = this.readEndpoint();
    if (!endpoint) {
      return {
        isError: true,
        text: '当前未连接到 Minecraft 游戏内系统：请确认已安装 MineSystem 模组并进入已激活系统的存档。',
      };
    }
    try {
      await this.ensureInitialized(endpoint);
      const result = await this.rpc(endpoint, 'tools/call', {
        name,
        arguments: args && typeof args === 'object' ? args : {},
      });
      const blocks = Array.isArray(result?.content) ? result.content : [];
      const text = blocks
        .filter((b) => b && b.type === 'text' && typeof b.text === 'string')
        .map((b) => b.text)
        .join('\n')
        .trim();
      return {
        isError: Boolean(result?.isError),
        text: text || JSON.stringify(result ?? {}),
        raw: result,
      };
    } catch (err) {
      // Clear cached session so next call re-initializes if MC restarted.
      this.sessionKey = '';
      this.sessionId = '';
      return {
        isError: true,
        text: `连接游戏内系统失败（游戏可能已退出或正在切换存档）：${err?.message || err}`,
      };
    }
  }

  async probeStatus() {
    const endpoint = this.readEndpoint();
    if (!endpoint) {
      return { connected: false, reason: 'discovery_missing' };
    }
    try {
      const target = endpoint.healthUrl || endpoint.mcpUrl;
      const controller = new AbortController();
      const timer = setTimeout(() => controller.abort(), 1500);
      try {
        const res = await fetch(target, { signal: controller.signal });
        if (res.ok) {
          const data = await res.json().catch(() => ({}));
          return { connected: true, ...endpoint, health: data };
        }
        return { connected: false, reason: `http_${res.status}`, mcpUrl: endpoint.mcpUrl };
      } finally {
        clearTimeout(timer);
      }
    } catch (err) {
      return { connected: false, reason: err?.message || 'unreachable', mcpUrl: endpoint.mcpUrl };
    }
  }
}

/** Scans common Minecraft launcher mod folders so DSH AI can verify mod installation. */
export function scanLocalModInstallations() {
  const candidates = [];
  const home = homedir();
  const appData = process.env.APPDATA || '';
  if (appData) {
    candidates.push(join(appData, '.minecraft', 'mods'));
    candidates.push(join(appData, '.minecraft', 'versions'));
  }
  if (home) {
    candidates.push(join(home, '.minecraft', 'mods'));
    candidates.push(join(home, 'Library', 'Application Support', 'minecraft', 'mods'));
  }

  const found = [];
  const checkDir = (dir) => {
    if (!existsSync(dir)) return;
    try {
      for (const entry of readdirSync(dir)) {
        if (/^minesystem-.*\.jar$/i.test(entry)) {
          found.push(join(dir, entry));
        }
      }
    } catch { /* ignore unreadable dirs */ }
  };

  for (const dir of candidates) {
    if (!existsSync(dir)) continue;
    if (dir.endsWith('versions')) {
      try {
        for (const ver of readdirSync(dir)) {
          checkDir(join(dir, ver, 'mods'));
        }
      } catch { /* ignore */ }
    } else {
      checkDir(dir);
    }
  }
  return found;
}
