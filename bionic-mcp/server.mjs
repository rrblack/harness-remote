#!/usr/bin/env node
// bionic-mcp — MCP (stdio, JSON-RPC) front end for Bionic, built on bionic-driver.mjs.
//
// OpenCode (or any MCP client) uses this to delegate coding work to Bionic
// sessions running local Basalt models. The planner stays in OpenCode
// (DeepSeek via OpenCode Go); workers run here, in Bionic, on the PC.
//
// Architecture: this process spawns one bionic-driver.mjs child per worker
// session (--create-in / --attach), translates MCP tool calls to the
// driver's stdin RPC (prompt / abort), and buffers the driver's stdout
// event stream so send_and_wait can return the finished answer in one call.
//
//   OpenCode -> MCP (this) -> bionic-driver.mjs -> Bionic (CDP) -> Basalt
//
// Zero dependencies: Node.js >= 18 standard library only (driver needs 22+).
//
// Env:
//   BIONIC_DRIVER            path to bionic-driver.mjs (default: ../bionic-driver.mjs
//                            next to this file, then ../../bionic-driver.mjs)
//   BIONIC_CDP_PORT          Bionic debug port (default: bionic.port in
//                            ~/.harness-remote/config.json, else 9223)
//   BIONIC_MCP_MAX_WORKERS   max concurrent workers (default 4; Basalt serves
//                            4 workers on the SAME model, so workers are
//                            batched by model and a different model is refused
//                            while workers are active)
import { spawn } from 'node:child_process';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import readline from 'node:readline';
import { fileURLToPath } from 'node:url';

const HERE = path.dirname(fileURLToPath(import.meta.url));
// Startup marker (tmpdir only): proves the client spawned us, vs a handshake hang.
try { fs.appendFileSync(path.join(os.tmpdir(), 'bionic-mcp-start.log'), `${new Date().toISOString()} pid=${process.pid} cwd=${process.cwd()} argv=${JSON.stringify(process.argv.slice(2))}\n`); } catch { /* diagnostics only */ }
const MAX_WORKERS = Math.max(1, Number(process.env.BIONIC_MCP_MAX_WORKERS || 4) || 4);
const DEFAULT_WAIT_MS = 600_000;
const MAX_WAIT_MS = 1_800_000;

function driverPath() {
  const candidates = [
    process.env.BIONIC_DRIVER,
    path.join(HERE, '..', 'bionic-driver.mjs'),
    path.join(HERE, '..', '..', 'bionic-driver.mjs'),
  ].filter(Boolean);
  for (const c of candidates) if (fs.existsSync(c)) return c;
  throw new Error(`bionic-driver.mjs not found (tried: ${candidates.join(', ')}). Set BIONIC_DRIVER.`);
}
function cdpPort() {
  if (process.env.BIONIC_CDP_PORT) return process.env.BIONIC_CDP_PORT;
  try {
    const c = JSON.parse(fs.readFileSync(path.join(os.homedir(), '.harness-remote', 'config.json'), 'utf8'));
    if (c?.bionic?.port) return String(c.bionic.port);
  } catch { /* fall through */ }
  return '9223';
}

let handleSeq = 0;
const workers = new Map(); // handle -> Worker

function errText(message) {
  return { content: [{ type: 'text', text: String(message) }], isError: true };
}
function okText(obj) {
  return { content: [{ type: 'text', text: JSON.stringify(obj, null, 2) }] };
}

class Worker {
  constructor({ projectId, sessionId, model, effort }) {
    this.handle = `w${++handleSeq}`;
    this.projectId = projectId;
    this.sessionId = sessionId || null;
    this.model = model || null;
    this.effort = effort || null;
    this.state = 'starting'; // starting | idle | running | error
    this.ready = false;
    this.turnText = '';
    this.turnTools = [];
    this.turnStartedAt = 0;
    this.lastError = null;
    this.waiters = [];
    this.child = null;
    this._readyResolve = null;
    this.readyPromise = new Promise((r) => { this._readyResolve = r; });
  }
  spawn() {
    const args = this.sessionId
      ? ['--attach', this.projectId, this.sessionId]
      : ['--create-in', this.projectId];
    const env = { ...process.env, BIONIC_CDP_PORT: cdpPort() };
    if (this.model) env.BIONIC_NEW_MODEL = this.model;
    if (this.effort) env.BIONIC_NEW_EFFORT = this.effort;
    // The driver writes its session map only when HARNESS_REMOTE_CONTROL is set;
    // that file is our readiness signal (a fresh --create-in session emits
    // nothing on stdout until a prompt is sent).
    this.mapFile = path.join(os.tmpdir(), `bionic-mcp-${process.pid}-${this.handle}.json`);
    env.HARNESS_REMOTE_CONTROL = this.mapFile;
    this.child = spawn(process.execPath, [driverPath(), ...args], {
      env, stdio: ['pipe', 'pipe', 'pipe'], windowsHide: true,
    });
    let buf = '';
    this.child.stdout.setEncoding('utf8');
    this.child.stdout.on('data', (chunk) => {
      buf += chunk;
      let i;
      while ((i = buf.indexOf('\n')) >= 0) {
        const line = buf.slice(0, i).trim();
        buf = buf.slice(i + 1);
        if (line) this.onEvent(line);
      }
    });
    this.child.stderr.on('data', (chunk) => process.stderr.write(`[bionic-mcp:${this.handle}] ${chunk}`));
    this.child.on('exit', (code) => {
      this.state = 'error';
      this.lastError = this.lastError || `driver exited (code ${code})`;
      this.failWaiters(new Error(this.lastError));
      workers.delete(this.handle);
    });
    this.child.on('error', (e) => {
      this.state = 'error';
      this.lastError = e.message;
      this.failWaiters(e);
      workers.delete(this.handle);
    });
  }
  // Poll the session map the driver writes on create/attach. Resolves with
  // the sessionId once the chat exists in Bionic.
  async waitForSession(timeoutMs = 30_000) {
    const deadline = Date.now() + timeoutMs;
    while (Date.now() < deadline) {
      if (this.child.exitCode !== null) throw new Error(`driver exited (${this.child.exitCode}) before creating a session: ${this.lastError || 'no details'}`);
      try {
        // The driver writes a shared bionic-sessions.json next to the control file.
        const map = JSON.parse(fs.readFileSync(path.join(path.dirname(this.mapFile), 'bionic-sessions.json'), 'utf8'));
        const entry = map[path.basename(this.mapFile)];
        if (entry?.sessionId) { this.sessionId = entry.sessionId; return this.sessionId; }
      } catch { /* not written yet */ }
      await new Promise((r) => setTimeout(r, 200));
    }
    throw new Error(`no Bionic session appeared within ${timeoutMs}ms (is Bionic running with --remote-debugging-port=${cdpPort()}?)`);
  }
  onEvent(line) {
    if (!this.ready) { this.ready = true; this._readyResolve(); }
    let ev;
    try { ev = JSON.parse(line); } catch { return; }
    switch (ev.type) {
      case 'agent_start':
        this.state = 'running';
        this.turnText = '';
        this.turnTools = [];
        this.turnStartedAt = Date.now();
        break;
      case 'agent_settled': {
        this.state = 'idle';
        const snap = {
          handle: this.handle,
          sessionId: this.sessionId,
          state: 'idle',
          text: this.turnText,
          tools: this.turnTools.map((t) => ({
            toolName: t.toolName, isError: !!t.isError, durationMs: t.durationMs ?? null,
          })),
          durationMs: this.turnStartedAt ? Date.now() - this.turnStartedAt : null,
          ...(this.lastError ? { error: this.lastError } : {}),
        };
        this.lastError = null;
        this.resolveWaiters(snap);
        break;
      }
      case 'session_name':
        if (ev.sessionId) this.sessionId = ev.sessionId;
        break;
      case 'message_update': {
        const e = ev.assistantMessageEvent;
        if (e?.type === 'text_delta' && typeof e.delta === 'string') this.turnText += e.delta;
        break;
      }
      case 'tool_execution_start':
        this.turnTools.push({ toolCallId: ev.toolCallId, toolName: ev.toolName, isError: false });
        break;
      case 'tool_execution_end': {
        const t = this.turnTools.find((x) => x.toolCallId === ev.toolCallId);
        if (t) { t.isError = !!ev.isError; t.durationMs = ev.durationMs ?? null; }
        break;
      }
      case 'response':
        if (ev.success === false && ev.error) this.lastError = ev.error;
        break;
      case 'extension_error':
        if (ev.error) this.lastError = ev.error;
        break;
    }
  }
  write(msg) {
    this.child.stdin.write(JSON.stringify(msg) + '\n');
  }
  prompt(text) {
    this.write({ type: 'prompt', message: text });
  }
  resolveWaiters(snap) {
    const ws = this.waiters.splice(0);
    for (const w of ws) { clearTimeout(w.timer); w.resolve(snap); }
  }
  failWaiters(e) {
    const ws = this.waiters.splice(0);
    for (const w of ws) { clearTimeout(w.timer); w.reject(e); }
  }
  waitForSettle(timeoutMs) {
    return new Promise((resolve, reject) => {
      const timer = setTimeout(() => {
        this.waiters = this.waiters.filter((w) => w.timer !== timer);
        reject(new Error(`worker ${this.handle} did not settle within ${timeoutMs}ms (still ${this.state})`));
      }, timeoutMs);
      this.waiters.push({ resolve, reject, timer });
    });
  }
  close() {
    try { this.child.stdin.end(); } catch { /* already closed */ }
    try { this.child.kill(); } catch { /* already dead */ }
    workers.delete(this.handle);
  }
}

async function runOneShot(args, timeoutMs = 30_000) {
  return new Promise((resolve, reject) => {
    const child = spawn(process.execPath, [driverPath(), ...args], {
      env: { ...process.env, BIONIC_CDP_PORT: cdpPort() },
      stdio: ['ignore', 'pipe', 'pipe'], windowsHide: true,
    });
    let out = '';
    const timer = setTimeout(() => { child.kill(); reject(new Error(`bionic-driver --${args[0]} timed out after ${timeoutMs}ms (is Bionic running with --remote-debugging-port=${cdpPort()}?)`)); }, timeoutMs);
    child.stdout.setEncoding('utf8');
    child.stdout.on('data', (d) => { out += d; });
    child.on('error', (e) => { clearTimeout(timer); reject(e); });
    child.on('exit', (code) => {
      clearTimeout(timer);
      const lines = out.split('\n').map((l) => l.trim()).filter(Boolean);
      for (let i = lines.length - 1; i >= 0; i--) {
        try {
          const j = JSON.parse(lines[i]);
          if (j.type === 'result') return resolve(j);
        } catch { /* keep scanning */ }
      }
      reject(new Error(`bionic-driver --${args[0]} exited ${code} with no result: ${out.slice(-400)}`));
    });
  });
}

function getWorker(handle) {
  const w = workers.get(handle);
  if (!w) throw new Error(`unknown worker handle "${handle}" (started: ${[...workers.keys()].join(', ') || 'none'})`);
  return w;
}

function checkCapacity(model) {
  if (workers.size >= MAX_WORKERS) {
    throw new Error(`worker limit reached (${MAX_WORKERS} active). Close a worker (bionic_close) before starting another.`);
  }
  if (model) {
    const other = [...workers.values()].find((w) => w.model && w.model !== model);
    if (other) {
      throw new Error(`Basalt serves 4 workers on the SAME model; ${other.handle} is running "${other.model}", not "${model}". Wait for it to finish or close it first.`);
    }
  }
}

async function startWorker({ projectId, sessionId, model, effort, prompt }) {
  if (!projectId) throw new Error('projectId is required');
  if (!sessionId && !prompt && !model) { /* creation is fine without a prompt */ }
  checkCapacity(model);
  const w = new Worker({ projectId, sessionId, model, effort });
  workers.set(w.handle, w);
  w.spawn();
  await w.waitForSession();
  if (prompt) w.prompt(prompt);
  return { handle: w.handle, projectId, sessionId: w.sessionId, model: w.model, effort: w.effort, state: prompt ? 'running' : 'idle', note: prompt ? 'initial prompt sent' : 'ready; use bionic_send / bionic_send_and_wait' };
}

const TOOLS = [
  {
    name: 'bionic_list',
    description: 'List Bionic projects, their chats (id, name, model, running), and the enabled external (Basalt/remote) model chip names. Use chip names as the `model` argument for bionic_start_worker.',
    inputSchema: { type: 'object', properties: {} },
  },
  {
    name: 'bionic_start_worker',
    description: 'Start a Bionic worker session (new chat in a project, or attach to an existing chat) running a local model, optionally sending an initial prompt. Up to 4 workers run concurrently, all on the SAME model. Returns a handle for bionic_send/bionic_status/bionic_close.',
    inputSchema: {
      type: 'object',
      properties: {
        projectId: { type: 'string', description: 'Bionic project id (from bionic_list)' },
        model: { type: 'string', description: 'External model chip name, e.g. "Qwen4-35B-A3B Uncensored via Basalt" or "Muse-Glimmer-1.5-30B via Basalt"' },
        effort: { type: 'string', description: 'Reasoning effort: off|low|medium|high|xhigh (must be a tier the model exposes)' },
        sessionId: { type: 'string', description: 'Attach to an existing chat instead of creating a new one' },
        prompt: { type: 'string', description: 'Initial task prompt to send immediately' },
      },
      required: ['projectId'],
    },
  },
  {
    name: 'bionic_send',
    description: 'Send a prompt to a worker without waiting. Use bionic_send_and_wait for the normal plan->code->review loop.',
    inputSchema: {
      type: 'object',
      properties: { handle: { type: 'string' }, text: { type: 'string' } },
      required: ['handle', 'text'],
    },
  },
  {
    name: 'bionic_send_and_wait',
    description: 'Send a prompt and wait until the worker settles. Returns the final assistant text plus a condensed tool log (name, isError, durationMs). This is the main tool for the planner/reviewer loop.',
    inputSchema: {
      type: 'object',
      properties: {
        handle: { type: 'string' },
        text: { type: 'string' },
        timeoutMs: { type: 'number', description: `Max wait in ms (default ${DEFAULT_WAIT_MS}, max ${MAX_WAIT_MS})` },
      },
      required: ['handle', 'text'],
    },
  },
  {
    name: 'bionic_status',
    description: 'Current state (starting|idle|running|error), session id, and current-turn text tail for a worker.',
    inputSchema: { type: 'object', properties: { handle: { type: 'string' } }, required: ['handle'] },
  },
  {
    name: 'bionic_abort',
    description: 'Stop the current run in a worker (does not close the session).',
    inputSchema: { type: 'object', properties: { handle: { type: 'string' } }, required: ['handle'] },
  },
  {
    name: 'bionic_close',
    description: 'Close a worker session driver. The Bionic chat itself remains in the app.',
    inputSchema: { type: 'object', properties: { handle: { type: 'string' } }, required: ['handle'] },
  },
];

async function callTool(name, args = {}) {
  switch (name) {
    case 'bionic_list': {
      const r = await runOneShot(['--list']);
      return okText({
        projects: r.projects ?? [],
        sessionsByProject: r.sessionsByProject ?? {},
        externalModels: r.externalModels ?? [],
        localModels: r.localModels ?? [],
        modelReasoning: r.modelReasoning ?? {},
      });
    }
    case 'bionic_start_worker':
      return okText(await startWorker(args));
    case 'bionic_send': {
      const w = getWorker(args.handle);
      w.prompt(args.text);
      return okText({ handle: w.handle, state: w.state });
    }
    case 'bionic_send_and_wait': {
      const w = getWorker(args.handle);
      const timeoutMs = Math.min(Math.max(Number(args.timeoutMs) || DEFAULT_WAIT_MS, 5_000), MAX_WAIT_MS);
      const pending = w.waitForSettle(timeoutMs);
      w.prompt(args.text);
      return okText(await pending);
    }
    case 'bionic_status': {
      const w = getWorker(args.handle);
      return okText({
        handle: w.handle, projectId: w.projectId, sessionId: w.sessionId,
        model: w.model, effort: w.effort, state: w.state,
        lastError: w.lastError, currentTurnTail: w.turnText.slice(-2000),
        toolsThisTurn: w.turnTools.length,
      });
    }
    case 'bionic_abort': {
      const w = getWorker(args.handle);
      w.write({ type: 'abort' });
      return okText({ handle: w.handle, state: 'abort requested' });
    }
    case 'bionic_close': {
      const w = getWorker(args.handle);
      w.close();
      return okText({ handle: w.handle, closed: true });
    }
    default:
      throw new Error(`unknown tool "${name}"`);
  }
}

function rpcResult(id, result) {
  process.stdout.write(JSON.stringify({ jsonrpc: '2.0', id, result }) + '\n');
}
function rpcError(id, code, message) {
  process.stdout.write(JSON.stringify({ jsonrpc: '2.0', id, error: { code, message } }) + '\n');
}

const rl = readline.createInterface({ input: process.stdin, terminal: false });
rl.on('line', async (line) => {
  if (!line.trim()) return;
  let msg;
  try { msg = JSON.parse(line); } catch { return; }
  if (msg.id === undefined || msg.id === null) return; // notification (e.g. notifications/initialized) — id 0 is a valid request id
  try {
    switch (msg.method) {
      case 'initialize':
        rpcResult(msg.id, {
          protocolVersion: msg.params?.protocolVersion || '2024-11-05',
          capabilities: { tools: {} },
          serverInfo: { name: 'bionic-mcp', version: '1.0.0' },
        });
        break;
      case 'ping':
        rpcResult(msg.id, {});
        break;
      case 'tools/list':
        rpcResult(msg.id, { tools: TOOLS });
        break;
      case 'tools/call': {
        try {
          rpcResult(msg.id, await callTool(msg.params?.name, msg.params?.arguments || {}));
        } catch (e) {
          rpcResult(msg.id, errText(e.message));
        }
        break;
      }
      default:
        rpcError(msg.id, -32601, `method not found: ${msg.method}`);
    }
  } catch (e) {
    rpcError(msg.id, -32603, e.message);
  }
});
process.on('exit', () => { for (const w of workers.values()) { try { w.child.kill(); } catch { /* dead */ } } });
