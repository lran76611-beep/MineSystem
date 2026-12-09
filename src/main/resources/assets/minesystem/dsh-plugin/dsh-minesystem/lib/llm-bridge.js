/**
 * Loopback-only OpenAI-compatible HTTP bridge backed by DSH's ctx.llm service.
 *
 * Security boundaries:
 * - Binds strictly to 127.0.0.1 (never 0.0.0.0).
 * - Requires a per-run random Bearer token on all /v1/* endpoints.
 * - Never reads, persists, or exposes upstream provider API keys.
 */
import http from 'node:http';
import { randomBytes, randomUUID } from 'node:crypto';
import {
  PLUGIN_NAME,
  PLUGIN_VERSION,
  atomicWriteJson,
  bearerMatches,
  bridgeDiscoveryPath,
  resolveDshHome,
  safeRemoveFile,
} from './discovery.js';

const MAX_BODY_BYTES = 8 * 1024 * 1024;

function isLoopbackAddress(addr) {
  return addr === '127.0.0.1' || addr === '::1' || addr === '::ffff:127.0.0.1';
}

function isLocalHostHeader(host) {
  if (typeof host !== 'string' || !host.trim()) return true;
  const clean = host.trim().toLowerCase();
  return /^127\.0\.0\.1(:\d+)?$/.test(clean)
    || /^localhost(:\d+)?$/.test(clean)
    || /^\[::1\](:\d+)?$/.test(clean);
}

function readBody(req, limitBytes = MAX_BODY_BYTES) {
  return new Promise((resolve, reject) => {
    const chunks = [];
    let total = 0;
    req.on('data', (chunk) => {
      total += chunk.length;
      if (total > limitBytes) {
        reject(Object.assign(new Error('Request body too large'), { statusCode: 413 }));
        req.destroy();
        return;
      }
      chunks.push(chunk);
    });
    req.on('end', () => resolve(Buffer.concat(chunks).toString('utf8')));
    req.on('error', reject);
  });
}

function sendJson(res, status, payload) {
  if (res.writableEnded) return;
  const body = JSON.stringify(payload);
  res.writeHead(status, {
    'Content-Type': 'application/json; charset=utf-8',
    'Cache-Control': 'no-store',
    'Content-Length': Buffer.byteLength(body, 'utf8'),
  });
  res.end(body);
}

function normalizeTextContent(content) {
  if (typeof content === 'string') return content;
  if (!Array.isArray(content)) return content == null ? '' : String(content);
  const parts = [];
  for (const item of content) {
    if (typeof item === 'string') parts.push(item);
    else if (item && typeof item === 'object' && typeof item.text === 'string') parts.push(item.text);
  }
  return parts.join('\n');
}

function safeParseJson(raw) {
  if (raw && typeof raw === 'object') return raw;
  if (typeof raw !== 'string' || !raw.trim()) return {};
  try {
    return JSON.parse(raw);
  } catch {
    return { _raw: raw };
  }
}

/** Converts OpenAI Chat Completions request payload into DSH ctx.llm.stream GenerateOptions. */
export function toDshGenerateOptions(body, resolvedTarget, signal) {
  const systemParts = [];
  const messages = [];
  const rawMessages = Array.isArray(body?.messages) ? body.messages : [];

  for (const msg of rawMessages) {
    if (!msg || typeof msg !== 'object') continue;
    const role = String(msg.role || '').toLowerCase();
    if (role === 'system' || role === 'developer') {
      const text = normalizeTextContent(msg.content);
      if (text) systemParts.push(text);
      continue;
    }
    if (role === 'user') {
      const text = normalizeTextContent(msg.content);
      messages.push({
        id: randomUUID(),
        role: 'user',
        source: { kind: 'user' },
        content: [{ type: 'text', text }],
      });
      continue;
    }
    if (role === 'assistant') {
      const blocks = [];
      if (typeof msg.reasoning_content === 'string' && msg.reasoning_content) {
        // DSH canonical block type is 'reasoning' with `.text` (both dsh-llm-deepseek and dsh-llm-pi-ai).
        blocks.push({ type: 'reasoning', text: msg.reasoning_content });
      }
      const text = normalizeTextContent(msg.content);
      if (text) blocks.push({ type: 'text', text });
      if (Array.isArray(msg.tool_calls)) {
        for (const call of msg.tool_calls) {
          if (!call || typeof call !== 'object') continue;
          const fn = call.function || {};
          const rawArgs = typeof fn.arguments === 'string'
            ? fn.arguments
            : JSON.stringify(fn.arguments ?? {});
          blocks.push({
            type: 'tool-call',
            id: String(call.id || `call_${randomBytes(4).toString('hex')}`),
            name: String(fn.name || call.name || ''),
            arguments: rawArgs,
          });
        }
      }
      if (blocks.length === 0) blocks.push({ type: 'text', text: '' });
      // Both LlmRuntime.forAdapter and provider replay validators require `source` on assistant messages.
      messages.push({
        id: randomUUID(),
        role: 'assistant',
        source: {
          kind: 'model',
          provider: resolvedTarget.provider,
          model: resolvedTarget.model,
        },
        content: blocks,
      });
      continue;
    }
    if (role === 'tool') {
      const text = normalizeTextContent(msg.content);
      const toolCallId = String(msg.tool_call_id || msg.toolCallId || '');
      messages.push({
        id: randomUUID(),
        role: 'tool',
        source: { kind: 'tool', callId: toolCallId },
        toolCallId,
        isError: Boolean(msg.is_error ?? msg.isError ?? false),
        content: [{ type: 'text', text }],
      });
    }
  }

  const tools = [];
  if (Array.isArray(body?.tools)) {
    for (const entry of body.tools) {
      if (!entry || typeof entry !== 'object') continue;
      const fn = entry.type === 'function' && entry.function ? entry.function : entry;
      if (!fn || typeof fn.name !== 'string' || !fn.name.trim()) continue;
      tools.push({
        name: fn.name.trim(),
        description: typeof fn.description === 'string' ? fn.description : '',
        parameters: fn.parameters && typeof fn.parameters === 'object'
          ? fn.parameters
          : { type: 'object', properties: {} },
      });
    }
  }

  const options = {
    provider: resolvedTarget.provider,
    model: resolvedTarget.model,
    messages,
    signal,
  };
  if (systemParts.length > 0) options.system = systemParts.join('\n\n');
  if (tools.length > 0) options.tools = tools;
  if (typeof body?.temperature === 'number' && Number.isFinite(body.temperature)) {
    options.temperature = body.temperature;
  }
  const maxTokens = typeof body?.max_completion_tokens === 'number'
    ? body.max_completion_tokens
    : typeof body?.max_tokens === 'number' ? body.max_tokens : undefined;
  if (typeof maxTokens === 'number' && maxTokens > 0) {
    options.maxTokens = maxTokens;
  }
  if (typeof body?.reasoning_effort === 'string' && body.reasoning_effort.trim()) {
    options.reasoningEffort = body.reasoning_effort.trim();
  } else if (body?.thinking && typeof body.thinking === 'object' && typeof body.thinking.type === 'string') {
    if (body.thinking.type === 'disabled') options.reasoningEffort = 'off';
    else if (body.thinking.type === 'enabled') options.reasoningEffort = 'high';
  }
  if (body?.tool_choice !== undefined) {
    options.toolChoice = body.tool_choice;
  }
  return options;
}

/** Normalizes usage metrics from DSH stream chunks into OpenAI + DeepSeek cache-compatible fields. */
export function normalizeUsage(raw) {
  if (!raw || typeof raw !== 'object') return null;
  const output = Number(raw.outputTokens ?? raw.output_tokens ?? raw.completion_tokens ?? 0) || 0;
  // OpenAI-format prompt_tokens already includes cached tokens; DSH/Anthropic inputTokens excludes cacheRead/cacheWrite.
  const hasOpenAiPrompt = typeof raw.prompt_tokens === 'number' && Number.isFinite(raw.prompt_tokens);
  const rawInput = Number(raw.inputTokens ?? raw.input_tokens ?? raw.prompt_tokens ?? 0) || 0;
  const cacheRead = raw.cacheReadTokens ?? raw.cache_read_input_tokens ?? raw.cachedTokens ?? raw.cached_tokens ?? raw.prompt_cache_hit_tokens;
  const cacheWrite = raw.cacheWriteTokens ?? raw.cache_creation_input_tokens;
  const hasCacheRead = typeof cacheRead === 'number' && Number.isFinite(cacheRead) && cacheRead >= 0;
  const hasCacheWrite = typeof cacheWrite === 'number' && Number.isFinite(cacheWrite) && cacheWrite >= 0;
  const cached = hasCacheRead ? cacheRead : (hasCacheWrite ? 0 : null);

  let promptTokens;
  let missTokens = null;
  if (hasOpenAiPrompt) {
    promptTokens = rawInput;
    if (cached !== null) missTokens = Math.max(0, promptTokens - cached);
  } else if (cached !== null || hasCacheWrite) {
    const write = hasCacheWrite ? cacheWrite : 0;
    const hit = cached ?? 0;
    promptTokens = rawInput + hit + write;
    missTokens = rawInput + write;
  } else {
    promptTokens = rawInput;
  }

  const usage = {
    prompt_tokens: promptTokens,
    completion_tokens: output,
    total_tokens: Number(raw.totalTokens ?? raw.total_tokens ?? (promptTokens + output)) || (promptTokens + output),
  };
  if (usage.total_tokens < promptTokens + output) usage.total_tokens = promptTokens + output;
  if (cached !== null) {
    usage.prompt_cache_hit_tokens = cached;
    usage.prompt_cache_miss_tokens = missTokens ?? Math.max(0, promptTokens - cached);
    usage.prompt_tokens_details = { cached_tokens: cached };
  }
  return usage;
}

function classifyFinishEvent(event, sawToolCall) {
  const reason = event?.reason;
  const reasonObj = reason && typeof reason === 'object' ? reason : null;
  const kind = String(reasonObj?.kind ?? (typeof reason === 'string' ? reason : '') ?? event?.finishReason ?? event?.kind ?? '').toLowerCase();
  if (kind === 'error' || kind === 'aborted') {
    const failure = reasonObj?.failure || event?.failure || {};
    const code = String(failure.code || (kind === 'aborted' ? 'ABORTED' : 'UPSTREAM_ERROR'));
    const message = String(failure.message || failure.detail || `DSH LLM stream failed (${code})`);
    let status = Number(failure.status);
    if (!Number.isInteger(status) || status < 400 || status > 599) {
      if (code === 'AUTH' || code === 'INVALID_CREDENTIAL') status = 401;
      else if (code === 'QUOTA' || code === 'ACCOUNT_QUOTA_EXCEEDED') status = 402;
      else if (code === 'RATE_LIMIT') status = 429;
      else if (code === 'INVALID_REQUEST' || code === 'UNSUPPORTED_CONTENT' || code === 'UNSUPPORTED_REASONING_EFFORT' || code === 'CONTEXT_WINDOW_EXCEEDED') status = 400;
      else if (code === 'ABORTED') status = 499;
      else status = 502;
    }
    return { isError: true, status, code, message, finishReason: 'stop' };
  }
  let finishReason = 'stop';
  if (kind === 'length' || kind === 'max_tokens' || kind === 'max-tokens') finishReason = 'length';
  else if (sawToolCall || kind === 'tool_calls' || kind === 'tool-calls') finishReason = 'tool_calls';
  return { isError: false, finishReason };
}

export class DshLlmBridge {
  /**
   * @param {object} deps
   * @param {object} deps.llm - DSH ctx.llm ({ listProviders, listModels, stream })
   * @param {() => ({ provider?: string, model?: string } | undefined)} [deps.defaultSelection]
   * @param {() => boolean} [deps.isMcConnected]
   * @param {string} [deps.dshHome]
   * @param {number} [deps.port] - 0 for automatic ephemeral loopback port
   * @param {(level: string, msg: string) => void} [deps.log]
   */
  constructor(deps) {
    this.llm = deps.llm;
    this.defaultSelection = deps.defaultSelection || (() => undefined);
    this.isMcConnected = deps.isMcConnected || (() => false);
    this.dshHome = deps.dshHome || resolveDshHome();
    this.preferredPort = Number.isInteger(deps.port) && deps.port >= 0 ? deps.port : 0;
    this.log = deps.log || (() => {});
    this.token = randomBytes(24).toString('hex');
    this.server = null;
    this.port = 0;
    this.discoveryPath = bridgeDiscoveryPath(this.dshHome);
    this.cachedCatalog = [];
  }

  get baseUrl() {
    return this.port > 0 ? `http://127.0.0.1:${this.port}/v1` : '';
  }

  get healthUrl() {
    return this.port > 0 ? `http://127.0.0.1:${this.port}/health` : '';
  }

  currentDefaultModelId() {
    try {
      const sel = this.defaultSelection();
      if (sel && sel.provider && sel.model) return `${sel.provider}/${sel.model}`;
      if (sel && sel.model) return String(sel.model);
    } catch { /* ignore */ }
    return '';
  }

  async listModelsCatalog() {
    const byId = new Map();
    const def = (() => {
      try { return this.defaultSelection(); } catch { return undefined; }
    })();
    const defaultFullId = def && def.provider && def.model ? `${def.provider}/${def.model}` : '';

    const upsertModel = (providerId, rawModel) => {
      if (!rawModel) return;
      const modelId = typeof rawModel === 'string'
        ? rawModel
        : String(rawModel.id || rawModel.model || rawModel.name || '');
      if (!modelId) return;
      const fullId = providerId ? `${providerId}/${modelId}` : modelId;
      const item = byId.get(fullId) || {
        id: fullId,
        object: 'model',
        created: Math.floor(Date.now() / 1000),
        owned_by: providerId || 'dsh',
        dsh_provider: providerId || '',
        dsh_model: modelId,
      };
      if (rawModel && typeof rawModel === 'object') {
        const ctxLen = Number(rawModel.contextWindow ?? rawModel.contextLength ?? rawModel.context_length ?? 0);
        if (ctxLen > 0) item.context_length = ctxLen;
        const maxOut = Number(rawModel.maxOutputTokens ?? rawModel.maxTokens ?? rawModel.max_tokens ?? 0);
        if (maxOut > 0) item.max_tokens = maxOut;
        if (typeof rawModel.displayName === 'string' && rawModel.displayName) item.name = rawModel.displayName;
      }
      byId.set(fullId, item);
    };

    const providers = (await Promise.resolve(this.llm?.listProviders?.())) || [];
    for (const p of providers) {
      const pid = typeof p === 'string' ? p : String(p?.id || p?.name || '');
      if (!pid) continue;
      try {
        const models = (await this.llm?.listModels?.(pid)) || [];
        for (const m of models) upsertModel(pid, m);
      } catch (err) {
        this.log('warn', `listModels failed for provider ${pid}: ${err?.message || err}`);
      }
    }

    if (def && def.provider && def.model) {
      upsertModel(String(def.provider), String(def.model));
    }

    const entries = Array.from(byId.values());
    if (defaultFullId) {
      const idx = entries.findIndex((e) => e.id === defaultFullId);
      if (idx > 0) {
        const [picked] = entries.splice(idx, 1);
        entries.unshift(picked);
      }
    }

    this.cachedCatalog = entries;
    return entries;
  }

  async resolveTarget(requestedModel) {
    const raw = typeof requestedModel === 'string' ? requestedModel.trim() : '';
    const def = (() => {
      try { return this.defaultSelection(); } catch { return undefined; }
    })();

    if (!raw || raw.toLowerCase() === 'default' || raw.toLowerCase() === 'dsh/default') {
      if (def?.provider && def?.model) {
        return { provider: String(def.provider), model: String(def.model), publicId: `${def.provider}/${def.model}` };
      }
      const catalog = this.cachedCatalog.length ? this.cachedCatalog : await this.listModelsCatalog();
      if (catalog.length > 0) {
        return { provider: catalog[0].dsh_provider, model: catalog[0].dsh_model, publicId: catalog[0].id };
      }
      throw Object.assign(new Error('DSH 中尚未配置可用模型，请先在 DSH 设置中配置一个模型供应商。'), { statusCode: 503 });
    }

    const slash = raw.indexOf('/');
    if (slash > 0 && slash < raw.length - 1) {
      const provider = raw.slice(0, slash);
      const model = raw.slice(slash + 1);
      return { provider, model, publicId: raw };
    }

    // Match bare model name against known catalog or fall back to DSH's default provider.
    const catalog = this.cachedCatalog.length ? this.cachedCatalog : await this.listModelsCatalog();
    const matched = catalog.find((entry) => entry.dsh_model === raw || entry.id === raw);
    if (matched) {
      return { provider: matched.dsh_provider, model: matched.dsh_model, publicId: matched.id };
    }
    if (def?.provider) {
      return { provider: String(def.provider), model: raw, publicId: `${def.provider}/${raw}` };
    }
    const providers = (await Promise.resolve(this.llm?.listProviders?.())) || [];
    const firstProvider = typeof providers[0] === 'string' ? providers[0] : providers[0]?.id;
    if (firstProvider) {
      return { provider: String(firstProvider), model: raw, publicId: `${firstProvider}/${raw}` };
    }
    throw Object.assign(new Error(`无法解析模型 ${raw} 对应的 DSH 供应商`), { statusCode: 400 });
  }

  async start() {
    if (this.server) return this.snapshot();
    this.server = http.createServer((req, res) => {
      this.handleRequest(req, res).catch((err) => {
        const code = err?.statusCode || 500;
        this.log('warn', `bridge error: ${err?.message || err}`);
        sendJson(res, code, { error: { message: String(err?.message || 'Internal bridge error'), type: 'dsh_bridge_error' } });
      });
    });

    await new Promise((resolve, reject) => {
      const onErr = (err) => {
        if (err.code === 'EADDRINUSE' && this.preferredPort !== 0) {
          this.preferredPort = 0;
          this.server.listen(0, '127.0.0.1');
          return;
        }
        reject(err);
      };
      this.server.once('error', onErr);
      this.server.listen(this.preferredPort, '127.0.0.1', () => {
        this.server.off('error', onErr);
        const addr = this.server.address();
        this.port = typeof addr === 'object' && addr ? addr.port : 0;
        resolve();
      });
    });

    const info = this.snapshot();
    atomicWriteJson(this.discoveryPath, info);
    this.log('info', `DSH LLM bridge listening on ${info.baseUrl}`);
    return info;
  }

  snapshot() {
    return {
      version: 1,
      plugin: PLUGIN_NAME,
      pluginVersion: PLUGIN_VERSION,
      host: '127.0.0.1',
      port: this.port,
      baseUrl: this.baseUrl,
      healthUrl: this.healthUrl,
      token: this.token,
      defaultModel: this.currentDefaultModelId(),
      pid: process.pid,
      updatedAt: Date.now(),
    };
  }

  async stop() {
    safeRemoveFile(this.discoveryPath);
    if (!this.server) return;
    const srv = this.server;
    this.server = null;
    this.port = 0;
    await new Promise((resolve) => srv.close(() => resolve()));
  }

  async handleRequest(req, res) {
    if (!isLoopbackAddress(req.socket?.remoteAddress) || !isLocalHostHeader(req.headers.host)) {
      sendJson(res, 403, { error: { message: 'Loopback access only' } });
      return;
    }

    const url = new URL(req.url || '/', `http://127.0.0.1:${this.port || 80}`);
    const pathname = url.pathname;

    if (req.method === 'GET' && pathname === '/health') {
      sendJson(res, 200, {
        ok: true,
        plugin: PLUGIN_NAME,
        version: PLUGIN_VERSION,
        defaultModel: this.currentDefaultModelId(),
        mcConnected: Boolean(this.isMcConnected()),
      });
      return;
    }

    if (!bearerMatches(req.headers.authorization, this.token)) {
      sendJson(res, 401, { error: { message: 'Unauthorized: invalid bridge token', type: 'authentication_error' } });
      return;
    }

    if (req.method === 'GET' && (pathname === '/v1/models' || pathname === '/models')) {
      const models = await this.listModelsCatalog();
      sendJson(res, 200, { object: 'list', data: models });
      return;
    }

    if (req.method === 'POST' && (pathname === '/v1/chat/completions' || pathname === '/chat/completions')) {
      const raw = await readBody(req);
      let body;
      try {
        body = JSON.parse(raw || '{}');
      } catch {
        sendJson(res, 400, { error: { message: 'Invalid JSON body', type: 'invalid_request_error' } });
        return;
      }
      await this.handleChatCompletions(req, res, body);
      return;
    }

    sendJson(res, 404, { error: { message: `Not found: ${pathname}` } });
  }

  async sanitizeReasoningEffort(options, signal) {
    if (options.reasoningEffort === undefined || typeof this.llm?.resolveModel !== 'function') return;
    try {
      const info = await this.llm.resolveModel(options.provider, options.model, signal);
      const efforts = info?.reasoning?.efforts;
      if (!Array.isArray(efforts) || efforts.length === 0) {
        delete options.reasoningEffort;
        return;
      }
      const ids = new Set(efforts.map((e) => e?.id).filter(Boolean));
      if (ids.has(options.reasoningEffort)) return;
      const req = String(options.reasoningEffort).toLowerCase();
      if (req === 'medium') {
        if (ids.has('low')) options.reasoningEffort = 'low';
        else if (ids.has('high')) options.reasoningEffort = 'high';
        else delete options.reasoningEffort;
      } else if (req === 'minimal' || req === 'none') {
        if (ids.has('off')) options.reasoningEffort = 'off';
        else if (ids.has('low')) options.reasoningEffort = 'low';
        else delete options.reasoningEffort;
      } else {
        delete options.reasoningEffort;
      }
    } catch {
      /* ignore metadata probe failure; adapter will validate */
    }
  }

  async handleChatCompletions(req, res, body) {
    const target = await this.resolveTarget(body?.model);
    const controller = new AbortController();
    req.on('close', () => {
      if (!res.writableEnded) controller.abort();
    });

    const options = toDshGenerateOptions(body, target, controller.signal);
    await this.sanitizeReasoningEffort(options, controller.signal);
    const streamMode = Boolean(body?.stream);
    const completionId = `chatcmpl-dsh-${randomBytes(8).toString('hex')}`;
    const created = Math.floor(Date.now() / 1000);

    if (streamMode) {
      let headersSent = false;
      const ensureSseHeaders = () => {
        if (headersSent || res.writableEnded) return;
        headersSent = true;
        res.writeHead(200, {
          'Content-Type': 'text/event-stream; charset=utf-8',
          'Cache-Control': 'no-cache, no-transform',
          Connection: 'keep-alive',
        });
      };
      const writeChunk = (delta, finishReason = null, usage = null) => {
        if (res.writableEnded) return;
        ensureSseHeaders();
        const payload = {
          id: completionId,
          object: 'chat.completion.chunk',
          created,
          model: target.publicId,
          choices: delta !== null || finishReason !== null
            ? [{ index: 0, delta: delta || {}, finish_reason: finishReason }]
            : [],
        };
        if (usage) payload.usage = usage;
        res.write(`data: ${JSON.stringify(payload)}\n\n`);
      };
      const writeSseError = (message, code = 'dsh_bridge_error') => {
        if (res.writableEnded) return;
        ensureSseHeaders();
        res.write(`data: ${JSON.stringify({ error: { message: String(message), type: code, code } })}\n\n`);
        res.write('data: [DONE]\n\n');
        res.end();
      };

      let toolIndex = -1;
      /** @type {Map<string|number, { idx: number, id: string, name: string, headerSent: boolean, argsSent: boolean }>} */
      const toolStateByBlock = new Map();
      const getOrCreateToolState = (key, initId = '', initName = '') => {
        let state = toolStateByBlock.get(key);
        if (!state) {
          toolIndex += 1;
          state = { idx: toolIndex, id: initId, name: initName, headerSent: false, argsSent: false };
          toolStateByBlock.set(key, state);
        } else {
          if (!state.id && initId) state.id = initId;
          if (!state.name && initName) state.name = initName;
        }
        return state;
      };
      let sawToolCall = false;
      let finalUsage = null;
      let finishReason = 'stop';

      try {
        for await (const event of this.llm.stream(options)) {
          if (!event || typeof event !== 'object') continue;
          const type = event.type;
          if (type === 'text-delta' || type === 'text_delta') {
            const text = event.text ?? event.delta ?? '';
            if (text) writeChunk({ content: String(text) });
          } else if (type === 'thinking-delta' || type === 'reasoning-delta' || type === 'reasoning_delta') {
            const reasoning = event.text ?? event.delta ?? event.thinking ?? event.reasoning ?? '';
            if (reasoning) writeChunk({ reasoning_content: String(reasoning) });
          } else if (type === 'block-start') {
            const block = event.block || event;
            const bType = block.blockType || block.type;
            if (bType === 'tool-call' || bType === 'tool_call') {
              sawToolCall = true;
              const key = event.index ?? event.blockIndex ?? block.id ?? `tool_${toolIndex + 1}`;
              const initId = typeof block.id === 'string' ? block.id : '';
              const initName = typeof block.name === 'string' ? block.name : '';
              const state = getOrCreateToolState(key, initId, initName);
              // Standard DSH block-start carries only { index, blockType } without id/name;
              // defer emitting the OpenAI tool_call header until id & name arrive on tool-call-delta
              // so OpenAiChatProtocol (which appends id/name strings) never sees empty name "".
              if (state.name && !state.headerSent) {
                state.headerSent = true;
                writeChunk({
                  tool_calls: [{
                    index: state.idx,
                    id: state.id || `call_${state.idx}`,
                    type: 'function',
                    function: { name: state.name, arguments: '' },
                  }],
                });
              }
            }
          } else if (type === 'tool-call-delta' || type === 'tool_call_delta') {
            sawToolCall = true;
            const key = event.index ?? event.blockIndex ?? event.id ?? 'default';
            const state = getOrCreateToolState(
              key,
              typeof event.id === 'string' ? event.id : '',
              typeof event.name === 'string' ? event.name : '',
            );
            const argsDelta = String(event.argumentsDelta ?? event.delta ?? '');
            if (!state.headerSent) {
              if (state.name || argsDelta) {
                state.headerSent = true;
                if (argsDelta) state.argsSent = true;
                writeChunk({
                  tool_calls: [{
                    index: state.idx,
                    id: state.id || `call_${state.idx}`,
                    type: 'function',
                    function: { name: state.name, arguments: argsDelta },
                  }],
                });
              }
            } else if (argsDelta) {
              state.argsSent = true;
              writeChunk({
                tool_calls: [{
                  index: state.idx,
                  function: { arguments: argsDelta },
                }],
              });
            }
          } else if (type === 'block-end') {
            const block = event.block;
            if (block && (block.type === 'tool-call' || block.type === 'tool_call')) {
              sawToolCall = true;
              const key = event.index ?? event.blockIndex ?? block.id ?? 'default';
              const state = getOrCreateToolState(
                key,
                typeof block.id === 'string' ? block.id : '',
                typeof block.name === 'string' ? block.name : '',
              );
              const fullArgs = typeof block.arguments === 'string'
                ? block.arguments
                : (block.arguments ? JSON.stringify(block.arguments) : '');
              if (!state.headerSent) {
                state.headerSent = true;
                if (fullArgs) state.argsSent = true;
                writeChunk({
                  tool_calls: [{
                    index: state.idx,
                    id: state.id || `call_${state.idx}`,
                    type: 'function',
                    function: { name: state.name, arguments: fullArgs },
                  }],
                });
              } else if (!state.argsSent && fullArgs) {
                state.argsSent = true;
                writeChunk({
                  tool_calls: [{
                    index: state.idx,
                    function: { arguments: fullArgs },
                  }],
                });
              }
            }
          } else if (type === 'usage') {
            finalUsage = normalizeUsage(event.usage || event);
          } else if (type === 'finish') {
            if (event.usage) finalUsage = normalizeUsage(event.usage) || finalUsage;
            const classified = classifyFinishEvent(event, sawToolCall);
            if (classified.isError) {
              this.log('warn', `DSH upstream error (${classified.code}): ${classified.message}`);
              if (!headersSent) {
                sendJson(res, classified.status, {
                  error: { message: classified.message, type: classified.code, code: classified.code },
                });
              } else {
                writeSseError(classified.message, classified.code);
              }
              return;
            }
            finishReason = classified.finishReason;
          }
        }
      } catch (err) {
        if (!controller.signal.aborted) {
          const msg = String(err?.message || err);
          this.log('warn', `bridge stream threw: ${msg}`);
          if (!headersSent) {
            sendJson(res, err?.statusCode || 502, {
              error: { message: msg, type: 'dsh_bridge_error' },
            });
          } else {
            writeSseError(msg, 'dsh_bridge_error');
          }
          return;
        }
      }

      if (sawToolCall && finishReason === 'stop') finishReason = 'tool_calls';
      writeChunk({}, finishReason);
      if (finalUsage) writeChunk(null, null, finalUsage);
      if (!res.writableEnded) {
        res.write('data: [DONE]\n\n');
        res.end();
      }
      return;
    }

    // Non-streaming JSON response
    const contentParts = [];
    const reasoningParts = [];
    const toolCalls = [];
    const toolByBlock = new Map();
    const getOrCreateEntry = (key, initId = '', initName = '') => {
      let entry = toolByBlock.get(key);
      if (!entry) {
        entry = {
          id: initId || `call_${toolCalls.length}`,
          type: 'function',
          function: { name: initName, arguments: '' },
          _hasRealId: Boolean(initId),
        };
        toolByBlock.set(key, entry);
        toolCalls.push(entry);
      } else {
        if (initId && !entry._hasRealId) {
          entry.id = initId;
          entry._hasRealId = true;
        }
        if (initName && !entry.function.name) {
          entry.function.name = initName;
        }
      }
      return entry;
    };
    let finalUsage = null;
    let finishReason = 'stop';

    for await (const event of this.llm.stream(options)) {
      if (!event || typeof event !== 'object') continue;
      const type = event.type;
      if (type === 'text-delta' || type === 'text_delta') {
        const text = event.text ?? event.delta ?? '';
        if (text) contentParts.push(String(text));
      } else if (type === 'thinking-delta' || type === 'reasoning-delta' || type === 'reasoning_delta') {
        const r = event.text ?? event.delta ?? event.thinking ?? event.reasoning ?? '';
        if (r) reasoningParts.push(String(r));
      } else if (type === 'block-start') {
        const block = event.block || event;
        const bType = block.blockType || block.type;
        if (bType === 'tool-call' || bType === 'tool_call') {
          const key = event.index ?? event.blockIndex ?? block.id ?? `tool_${toolCalls.length}`;
          getOrCreateEntry(
            key,
            typeof block.id === 'string' ? block.id : '',
            typeof block.name === 'string' ? block.name : '',
          );
        }
      } else if (type === 'tool-call-delta' || type === 'tool_call_delta') {
        const key = event.index ?? event.blockIndex ?? event.id ?? 'default';
        const entry = getOrCreateEntry(
          key,
          typeof event.id === 'string' ? event.id : '',
          typeof event.name === 'string' ? event.name : '',
        );
        entry.function.arguments += String(event.argumentsDelta ?? event.delta ?? '');
      } else if (type === 'block-end') {
        const block = event.block;
        if (block && (block.type === 'tool-call' || block.type === 'tool_call')) {
          const key = event.index ?? event.blockIndex ?? block.id ?? 'default';
          const entry = getOrCreateEntry(
            key,
            typeof block.id === 'string' ? block.id : '',
            typeof block.name === 'string' ? block.name : '',
          );
          if (!entry.function.arguments && block.arguments) {
            entry.function.arguments = typeof block.arguments === 'string'
              ? block.arguments
              : JSON.stringify(block.arguments);
          }
        }
      } else if (type === 'usage') {
        finalUsage = normalizeUsage(event.usage || event);
      } else if (type === 'finish') {
        if (event.usage) finalUsage = normalizeUsage(event.usage) || finalUsage;
        const classified = classifyFinishEvent(event, toolCalls.length > 0);
        if (classified.isError) {
          this.log('warn', `DSH upstream error (${classified.code}): ${classified.message}`);
          sendJson(res, classified.status, {
            error: { message: classified.message, type: classified.code, code: classified.code },
          });
          return;
        }
        finishReason = classified.finishReason;
      }
    }

    if (toolCalls.length > 0 && finishReason === 'stop') finishReason = 'tool_calls';
    const cleanedToolCalls = toolCalls.map(({ id, type, function: fn }) => ({ id, type, function: fn }));
    const message = {
      role: 'assistant',
      content: contentParts.join(''),
    };
    if (reasoningParts.length > 0) message.reasoning_content = reasoningParts.join('');
    if (cleanedToolCalls.length > 0) message.tool_calls = cleanedToolCalls;

    const responsePayload = {
      id: completionId,
      object: 'chat.completion',
      created,
      model: target.publicId,
      choices: [{ index: 0, message, finish_reason: finishReason }],
    };
    if (finalUsage) responsePayload.usage = finalUsage;
    sendJson(res, 200, responsePayload);
  }
}
