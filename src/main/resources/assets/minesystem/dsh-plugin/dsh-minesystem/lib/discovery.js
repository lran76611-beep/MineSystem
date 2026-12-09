/**
 * Shared constants and loopback discovery helpers for dsh-minesystem.
 *
 * The plugin is bundled directly inside MineSystem's mod JAR and auto-extracted
 * to <game>/config/minesystem/dsh-plugin/dsh-minesystem/ on client startup.
 */
import { homedir } from 'node:os';
import { dirname, join } from 'node:path';
import { mkdirSync, readFileSync, renameSync, rmSync, writeFileSync } from 'node:fs';
import { randomBytes, timingSafeEqual } from 'node:crypto';

export const PLUGIN_NAME = 'dsh-minesystem';
export const PLUGIN_VERSION = '0.2.0';
export const BRIDGE_FILE_NAME = 'minesystem-bridge.json';
export const MC_MCP_FILE_NAME = 'minesystem-mc-mcp.json';

/** Resolves $DSH_HOME or ~/.dsh reliably on Windows, macOS, and Linux. */
export function resolveDshHome(env = process.env) {
  const explicit = typeof env.DSH_HOME === 'string' ? env.DSH_HOME.trim() : '';
  if (explicit) return explicit;
  return join(homedir() || '.', '.dsh');
}

export function bridgeDiscoveryPath(dshHome = resolveDshHome()) {
  return join(dshHome, BRIDGE_FILE_NAME);
}

export function mcMcpDiscoveryPath(dshHome = resolveDshHome()) {
  return join(dshHome, MC_MCP_FILE_NAME);
}

/** Writes JSON atomically (write temp + rename) with owner-only permissions where supported. */
export function atomicWriteJson(targetPath, data) {
  const dir = dirname(targetPath);
  mkdirSync(dir, { recursive: true });
  const tmpPath = `${targetPath}.${process.pid}.${randomBytes(4).toString('hex')}.tmp`;
  const text = JSON.stringify(data, null, 2);
  try {
    writeFileSync(tmpPath, text, { encoding: 'utf8', mode: 0o600 });
    renameSync(tmpPath, targetPath);
  } catch (err) {
    try { rmSync(tmpPath, { force: true }); } catch { /* ignore */ }
    throw err;
  }
}

export function readJsonQuiet(targetPath) {
  try {
    const raw = readFileSync(targetPath, 'utf8');
    const parsed = JSON.parse(raw);
    return parsed && typeof parsed === 'object' ? parsed : null;
  } catch {
    return null;
  }
}

export function safeRemoveFile(targetPath) {
  try {
    rmSync(targetPath, { force: true });
  } catch {
    /* best effort */
  }
}

export function bearerMatches(authHeader, expectedToken) {
  if (typeof authHeader !== 'string' || typeof expectedToken !== 'string' || !expectedToken) {
    return false;
  }
  const match = /^Bearer\s+(.+)$/i.exec(authHeader.trim());
  if (!match) return false;
  const given = Buffer.from(match[1].trim(), 'utf8');
  const want = Buffer.from(expectedToken, 'utf8');
  if (given.length !== want.length) return false;
  return timingSafeEqual(given, want);
}
