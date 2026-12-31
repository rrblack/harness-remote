#!/usr/bin/env node
// Harness Bridge - runs on the computer that hosts your agent harnesses and local models.
// Exposes a small authenticated WebSocket API that the Harness Remote Android app talks to.
// Zero dependencies: Node.js >= 18 standard library only.

import http from 'node:http';
import https from 'node:https';
import crypto from 'node:crypto';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { execFile, execFileSync, spawn } from 'node:child_process';
import { Transform } from 'node:stream';
import { pipeline } from 'node:stream/promises';
import { fileURLToPath } from 'node:url';

const VERSION = '1.5.85';
const PROTOCOL = 1;
const WS_GUID = '258EAFA5-E914-47DA-95CA-C5AB0DC85B11';
const MAX_MESSAGE = 24 * 1024 * 1024;
const MAX_IMAGES = 10;
// File attachments (any type) on a send: count per message and size per file. Small files ride inside the
// send message as base64 (that path is still bounded by MAX_MESSAGE); big ones arrive first over POST /upload
// in chunks streamed to disk, and the send only names them. Keep in step with PHONE_MAX_FILE_BYTES in the app (ui/Files.kt).
const MAX_FILES = 8;
const MAX_FILE_BYTES = 1024 * 1024 * 1024;
// POST /upload: largest chunk body (the app sends 1 MiB), and how long an unfinished or unsent upload is kept.
const UPLOAD_CHUNK_MAX = 4 * 1024 * 1024;
const UPLOAD_IDLE_MS = 10 * 60 * 1000;
const UPLOAD_ID_RE = /^[A-Za-z0-9_-]{1,64}$/;
const EFFORTS = ['off', 'minimal', 'low', 'medium', 'high', 'xhigh', 'max'];
const MAX_PROMPT = 100 * 1024;
const MAX_EVENTS = 4000;
const FLUSH_MS = 80;
const WAITING_MS = 1500;
const IS_WIN = process.platform === 'win32';
const WAITING_RE = /(\?|\[y\/n\]|\(y\/n\)|\(yes\/no\)|:|>|›|❯|\$|#)\s*$/i;

if (Number(process.versions.node.split('.')[0]) < 18) {
  console.error(`Harness Bridge needs Node.js 18 or newer. You have ${process.version}. Download it from https://nodejs.org`);
  process.exit(1);
}

// ---------------------------------------------------------------- arguments

const argv = process.argv.slice(2);
const flag = (name) => {
  const i = argv.indexOf(name);
  return i >= 0 ? (argv[i + 1] ?? true) : undefined;
};
if (argv.includes('--help') || argv.includes('-h')) {
  console.log(`Harness Bridge ${VERSION}

Usage: node harness-bridge.mjs [options]

  --config <file>     Config file (default ~/.harness-remote/config.json)
  --host <addr>       Bind address (default from config, else 0.0.0.0)
  --port <n>          Port (default from config, else 8787)
  --rotate-token      Generate a new access token (unpairs every phone)
  --print-config      Print the effective harness list and exit
`);
  process.exit(0);
}

const dataDir = path.join(os.homedir(), '.harness-remote');
const configPath = path.resolve(flag('--config') || path.join(dataDir, 'config.json'));
const sessionsPath = path.join(path.dirname(configPath), 'sessions.json');
fs.mkdirSync(path.dirname(configPath), { recursive: true });

// ---------------------------------------------------------------- keyframe re-encode (scrub)
//
// MiniMax/ComfyUI clips ship with a single keyframe at t=0 (ffprobe-verified), so on the phone
// every scrub seek decodes forward from the start — a ~1s stall mid-clip — and thumbnail
// extraction snaps to frame 0. When a video is requested, re-encode it once with a keyframe
// every second (libx264 crf 20 veryfast, audio stream-copied, +faststart) into
// ~/.harness-remote/kf-cache, keyed by source path+mtime+size, and serve that. Sources that
// are already keyframe-dense (screen recordings etc.) are served untouched; anything that
// fails (no ffmpeg, odd codec, timeout) falls back to the original bytes.

const KF_CACHE_DIR = path.join(dataDir, 'kf-cache');
const KF_VIDEO_EXTS = new Set(['.mp4', '.mov', '.mkv', '.webm']);
const kfInFlight = new Map();

// ffmpeg/ffprobe resolution: PATH first, then the winget package folder (the bridge can run
// with a PATH that predates a winget install — the first live probe served the original bytes
// with the error swallowed, so failures get logged now too).
const kfBinCache = {};
function kfResolve(bin) {
  if (kfBinCache[bin]) return kfBinCache[bin];
  const candidates = [];
  try {
    const pkgs = path.join(process.env.LOCALAPPDATA || '', 'Microsoft', 'WinGet', 'Packages');
    for (const d of fs.readdirSync(pkgs)) {
      if (/^Gyan\.FFmpeg/i.test(d)) {
        for (const sub of fs.readdirSync(path.join(pkgs, d))) {
          candidates.push(path.join(pkgs, d, sub, 'bin', bin + '.exe'));
        }
      }
    }
  } catch {}
  candidates.push(bin);
  for (const c of candidates) {
    if (c === bin) continue;
    try { fs.statSync(c); kfBinCache[bin] = c; return c; } catch {}
  }
  kfBinCache[bin] = bin; // last resort: let execFile try PATH
  return bin;
}

function kfRun(bin, args) {
  return new Promise((resolve) => {
    execFile(kfResolve(bin), args, { timeout: 30000, maxBuffer: 64 * 1024 * 1024 }, (err, stdout) => resolve(err ? null : String(stdout)));
  });
}

async function kfAlreadyDense(real) {
  // Keyframes roughly every ≤2s already? Leave the original alone — no re-encode, no quality pass.
  const durOut = await kfRun('ffprobe', ['-v', 'error', '-show_entries', 'format=duration', '-of', 'csv=p=0', real]);
  if (durOut === null) return true; // can't tell → don't touch it
  const dur = Number(durOut.trim());
  const pktOut = await kfRun('ffprobe', ['-v', 'error', '-select_streams', 'v:0', '-show_entries', 'packet=flags', '-of', 'csv=p=0', real]);
  if (pktOut === null) return true;
  const keys = pktOut.split('\n').filter((l) => l.includes('K')).length;
  return Number.isFinite(dur) && dur > 0 && keys >= Math.max(2, dur / 2);
}

async function kfVariantFor(real, st) {
  if (st.size > 100 * 1024 * 1024) return null;
  if (await kfAlreadyDense(real)) return null;
  const key = crypto.createHash('sha256').update(real + '|' + st.mtimeMs + '|' + st.size).digest('hex').slice(0, 32) + '.mp4';
  const out = path.join(KF_CACHE_DIR, key);
  try { if (fs.statSync(out).size > 0) return out; } catch {}
  if (kfInFlight.has(key)) return kfInFlight.get(key);
  const job = (async () => {
    // The .mp4 suffix matters: ffmpeg's muxer picks the container from the output extension,
    // and a bare ".part" made it fail with "Error opening output files: Invalid argument".
    const tmp = out.replace(/\.mp4$/, '') + '.' + process.pid + '.part.mp4';
    try {
      fs.mkdirSync(KF_CACHE_DIR, { recursive: true });
      await new Promise((resolve, reject) => {
        execFile(kfResolve('ffmpeg'), ['-hide_banner', '-loglevel', 'error', '-y', '-i', real,
          '-c:v', 'libx264', '-preset', 'veryfast', '-crf', '20',
          '-g', '24', '-keyint_min', '24', '-sc_threshold', '0',
          '-force_key_frames', 'expr:gte(t,n_forced*1)',
          '-c:a', 'copy', '-movflags', '+faststart', tmp],
          { timeout: 180000 }, (err) => (err ? reject(err) : resolve()));
      });
      fs.renameSync(tmp, out);
      return out;
    } catch (err) {
      console.error('[kf] variant failed for ' + real + ': ' + (err && (err.message || err.code || String(err))));
      try { fs.unlinkSync(tmp); } catch {}
      return null;
    } finally {
      kfInFlight.delete(key);
    }
  })();
  kfInFlight.set(key, job);
  return job;
}

// ---------------------------------------------------------------- config

function loadJson(file, fallback) {
  try { return JSON.parse(fs.readFileSync(file, 'utf8')); } catch { return fallback; }
}

function saveJson(file, value, mode) {
  const tmp = `${file}.${process.pid}.tmp`;
  fs.writeFileSync(tmp, JSON.stringify(value, null, 2), { mode });
  fs.renameSync(tmp, file);
}

const config = loadJson(configPath, {});
let configDirty = !fs.existsSync(configPath);
if (!config.token || argv.includes('--rotate-token')) {
  config.token = crypto.randomBytes(24).toString('base64url');
  configDirty = true;
}
if (config.port == null) config.port = 8787;
if (config.host == null) config.host = '0.0.0.0';
// Older versions wrote the home folder here by default, which hid C:\, Program Files and other drives
// from the folder picker. That default is now the whole computer; a list the user chose is kept.
const normDir = (p) => {
  const r = path.resolve(String(p).replace(/^~(?=$|[\\/])/, os.homedir())).replace(/[\\/]+$/, '');
  return IS_WIN ? r.toLowerCase() : r;
};
const homeOnly = (roots) => [].concat(roots).length === 1 && normDir([].concat(roots)[0]) === normDir(os.homedir());
if (config.roots == null || (!config.rootsChosen && config.roots !== 'all' && homeOnly(config.roots))) {
  if (config.roots != null) console.log('Folder picker: now opens the whole computer instead of only your user folder. Set "roots" in config.json (and "rootsChosen": true) to limit it.');
  config.roots = 'all';
  configDirty = true;
}
if (config.ollama == null) config.ollama = process.env.OLLAMA_HOST || 'http://127.0.0.1:11434';
if (config.lmstudio == null) config.lmstudio = 'http://127.0.0.1:1234';
if (config.harnesses == null) config.harnesses = [];
if (configDirty) saveJson(configPath, config, 0o600);
config.ollama = localUrl(config.ollama, 11434);
config.lmstudio = localUrl(config.lmstudio, 1234);

const port = Number(flag('--port') || config.port);
const host = String(flag('--host') || config.host);

// Detach by default when run from a terminal: spawn a background child that owns the server,
// confirm it bound, print the pairing code, and exit. Closing the terminal then cannot kill the
// bridge (it used to: a first-time user who closed the window was left with a dead bridge and no
// way to see why). --detached marks the child; --no-detach keeps the old foreground behavior.
// Top-level await, and every path exits: the parent must never fall through and start its own
// server on the same port, or it races the child and prints a second, dead pairing code.
if (!argv.includes('--detached') && !argv.includes('--no-detach')) {
  const already = await fetchJson(`http://127.0.0.1:${port}/health`).catch(() => null);
  if (already && already.name === 'harness-bridge') {
    console.error(`A Harness Bridge (${already.version || '?'}) is already running on port ${port}, so you don't need a second one.`);
    console.error('Use the window it is running in. For a new pairing code, stop that one with Ctrl+C and start it again.');
    process.exit(0);
  }
  const givenCode = flag('--pairing-code');
  const code = typeof givenCode === 'string' && /^\d{6}$/.test(givenCode) ? givenCode : String(crypto.randomInt(0, 1000000)).padStart(6, '0');
  const logDir = path.join(os.homedir(), '.harness-remote');
  fs.mkdirSync(logDir, { recursive: true });
  // Windows rejects redirected stdio on a detached spawn, so the child's console output is
  // dropped there (the parent prints everything the user needs); elsewhere it appends to logs.
  const out = IS_WIN ? 'ignore' : fs.createWriteStream(path.join(logDir, 'bridge.log'), { flags: 'a' });
  const err = IS_WIN ? 'ignore' : fs.createWriteStream(path.join(logDir, 'bridge.err'), { flags: 'a' });
  const childArgs = [];
  for (let i = 0; i < argv.length; i++) {
    if (argv[i] === '--detached') continue;
    if (argv[i] === '--pairing-code') { i++; continue; }
    childArgs.push(argv[i]);
  }
  childArgs.push('--detached', '--pairing-code', code);
  const child = spawn(process.execPath, [fileURLToPath(import.meta.url), ...childArgs], {
    detached: true, windowsHide: true, stdio: IS_WIN ? 'ignore' : ['ignore', out, err],
    cwd: path.dirname(fileURLToPath(import.meta.url)),
  });
  child.unref();
  const deadline = Date.now() + 8000;
  let up = null;
  while (Date.now() < deadline) {
    up = await fetchJson(`http://127.0.0.1:${port}/health`).catch(() => null);
    if (up && up.name === 'harness-bridge') break;
    await new Promise((r) => setTimeout(r, 250));
  }
  if (!up || up.name !== 'harness-bridge') {
    console.error(`The background bridge did not come up on port ${port}.`);
    process.exit(1);
  }
  console.log(`Harness Bridge ${VERSION} is running in the background (port ${port}). Safe to close this window.`);
  console.log(`\nPairing code: ${code}   (valid 10 minutes, one use)`);
  console.log('Open Harness Remote on your phone → Add computer → enter the address and this code.\n');
  process.exit(0);
}
const transcriptsDir = config.transcripts === false ? null : path.resolve(config.transcripts || path.join(path.dirname(configPath), 'transcripts'));

function localUrl(value, defaultPort) {
  try {
    const u = new URL(/^https?:\/\//.test(value) ? value : `http://${value}`);
    if (u.hostname === '0.0.0.0' || u.hostname === '[::]') u.hostname = '127.0.0.1';
    if (!u.port && u.protocol === 'http:' && !/:\d+/.test(value)) u.port = String(defaultPort);
    return u.origin;
  } catch {
    return `http://127.0.0.1:${defaultPort}`;
  }
}

// ---------------------------------------------------------------- harness presets

// Placeholders: {prompt} {model} {provider} {session} {cwd} {ollama} {lmstudio} {providerUrl} {providerRoot} {providerKey}
//   {provider} is the provider id the phone picked (lmstudio, ollama, or a key of "providers" in config.json).
//   {providerUrl} is its OpenAI-compatible base (ends in /v1), {providerRoot} the host root, {providerKey} its API key (a local dummy when the provider needs none).
// "{modelArgs}" as a whole arg is replaced by modelArgs when a model is chosen, removed otherwise; "{thinkingArgs}" expands the harness's thinkingArgs (default --thinking <level>).
// mode "turn": one process per message, stdin closed unless stdin: 'pipe'. mode "interactive": one long-lived process, messages go to stdin.
// mode "rpc": one long-lived process speaking pi's JSONL RPC records (see piRecordHandler). The built-in OpenCode
// preset also reports mode "rpc" (for the app's structured UI) but carries native: 'opencode' and is driven over
// OpenCode 2.x's HTTP + SSE API instead (see the native OpenCode section below); custom harnesses cannot set native.
// backends: per provider overrides (modelArgs, thinkingArgs, args, continueArgs, env, modelEnv, piProvider). The first one is the default.
// openaiCompat: a backend used for every provider the harness has no explicit backend for (LM Studio, Ollama and every "providers" entry); it is how a preset opts into OpenAI-compatible providers.
// output: optional structured-output adapter for mode "turn" (see turnAdapter / README): { format: "jsonl", fallback, rules: [{ match, path, emit }], endOn }.
// Any preset can be overridden, and new harnesses added, in <config dir>/harnesses.json or config.harnesses (see README).
const LMSTUDIO = 'lmstudio';
const OLLAMA = 'ollama';
const BUILTIN_PROVIDERS = [LMSTUDIO, OLLAMA];
// Effort levels the native OpenCode harness offers (they become model variants -> reasoning_effort on the provider request).
const OC_EFFORTS = ['low', 'medium', 'high'];

// Goose's OpenAI-compatible provider pointed at whichever provider the phone picked.
const GOOSE_OPENAI = {
  modelEnv: { GOOSE_PROVIDER: 'openai', GOOSE_MODEL: '{model}', OPENAI_HOST: '{providerRoot}', OPENAI_BASE_PATH: 'v1/chat/completions', OPENAI_API_KEY: '{providerKey}' },
};

const PRESETS = [
  {
    id: 'opencode',
    name: 'OpenCode',
    description: 'Native OpenCode (2.x): live thinking and text, tool cards with output and edited files, approval cards from OpenCode permissions and questions, stop, queue, in-place model and effort. The bridge runs OpenCode as a private local server (opencode serve) in an isolated data folder of its own; every provider is wired inline, no opencode.json needed.',
    // mode rpc = the app shows the full structured UI (approval cards, permissions, reviewer); native: opencode speaks OpenCode 2.x HTTP + SSE instead of pi RPC records.
    mode: 'rpc',
    native: 'opencode',
    command: 'opencode',
    effort: true,
    effortLevels: OC_EFFORTS,
    requiresModel: true,
    openaiCompat: {},
  },
  {
    id: 'crush',
    name: 'Crush',
    description: 'crush run per message (plain text; Crush has no JSON event stream). Auto-approves (-y; dangerous commands stay blocked). Continues the last Crush session in the folder. Providers must exist in your Crush config under the same ids shown here, model as provider/model.',
    mode: 'turn',
    command: 'crush',
    args: ['run', '--quiet', '--yolo', '{modelArgs}', '{thinkingArgs}', '{prompt}'],
    continueArgs: ['run', '--quiet', '--yolo', '--continue', '{modelArgs}', '{thinkingArgs}', '{prompt}'],
    modelArgs: ['--model', '{provider}/{model}'],
    thinkingArgs: ['--reasoning-effort', '{thinking}'],
    effort: true,
    effortLevels: ['low', 'medium', 'high'],
    openaiCompat: {},
  },
  {
    id: 'goose',
    name: 'Goose',
    description: 'goose run per message with a named session (--resume between turns), developer tools on (--with-builtin developer), plain text reply (--quiet). Providers are passed as env (GOOSE_PROVIDER/GOOSE_MODEL); Ollama uses its native provider, the rest the OpenAI-compatible one.',
    mode: 'turn',
    command: 'goose',
    args: ['run', '--quiet', '--name', 'harness-remote-{session}', '--with-builtin', 'developer', '--text', '{prompt}'],
    continueArgs: ['run', '--quiet', '--name', 'harness-remote-{session}', '--with-builtin', 'developer', '--resume', '--text', '{prompt}'],
    backends: {
      [LMSTUDIO]: GOOSE_OPENAI,
      [OLLAMA]: { modelEnv: { GOOSE_PROVIDER: 'ollama', GOOSE_MODEL: '{model}', OLLAMA_HOST: '{ollama}' } },
    },
    openaiCompat: GOOSE_OPENAI,
  },
  {
    id: 'aider',
    name: 'Aider',
    description: 'Aider pair programmer, one message per run (plain text), chat history restored between runs. lm_studio/ and ollama_chat/ model names are built in; every other provider goes through the openai/ model prefix with OPENAI_API_BASE.',
    mode: 'turn',
    command: 'aider',
    args: ['{modelArgs}', '--yes-always', '--no-pretty', '--no-fancy-input', '--no-check-update', '--no-show-release-notes', '--no-show-model-warnings', '--no-suggest-shell-commands', '--message', '{prompt}'],
    continueArgs: ['{modelArgs}', '--yes-always', '--no-pretty', '--no-fancy-input', '--no-check-update', '--no-show-release-notes', '--no-show-model-warnings', '--no-suggest-shell-commands', '--restore-chat-history', '--message', '{prompt}'],
    backends: {
      [LMSTUDIO]: { modelArgs: ['--model', 'lm_studio/{model}'], env: { LM_STUDIO_API_BASE: '{providerUrl}', LM_STUDIO_API_KEY: 'dummy-api-key' } },
      [OLLAMA]: { modelArgs: ['--model', 'ollama_chat/{model}'], env: { OLLAMA_API_BASE: '{ollama}' } },
    },
    openaiCompat: { modelArgs: ['--model', 'openai/{model}'], env: { OPENAI_API_BASE: '{providerUrl}', OPENAI_API_KEY: '{providerKey}' } },
  },
  {
    id: 'qwen',
    name: 'Qwen Code',
    description: 'Qwen Code headless (-p, --yolo), plain text reply; --continue resumes the last session in the folder. Providers are wired through OPENAI_BASE_URL / OPENAI_MODEL / OPENAI_API_KEY; if Qwen asks for auth on first run, pick its OpenAI-compatible option once.',
    mode: 'turn',
    command: 'qwen',
    args: ['-p', '{prompt}', '--yolo', '{modelArgs}'],
    continueArgs: ['-p', '{prompt}', '--yolo', '--continue', '{modelArgs}'],
    openaiCompat: { modelEnv: { OPENAI_BASE_URL: '{providerUrl}', OPENAI_MODEL: '{model}', OPENAI_API_KEY: '{providerKey}' } },
  },
  {
    id: 'cline',
    name: 'Cline CLI',
    description: 'Cline CLI headless run (auto-approve, plain text). Configure the local provider once with "cline local" or "cline auth" (provider ids lmstudio and ollama). Each turn starts a new Cline session; resuming by id is not wired yet.',
    mode: 'turn',
    command: 'cline',
    args: ['--auto-approve', 'true', '-P', '{provider}', '-m', '{model}', '{prompt}'],
    backends: { [LMSTUDIO]: {}, [OLLAMA]: {} },
    requiresModel: true,
  },
  {
    id: 'kilo',
    name: 'Kilo Code CLI',
    description: 'kilo run per message (plain text, --auto). Continues the last Kilo session in the folder. Model is provider/model as listed by "kilo models"; set providers up once with "kilo auth" or kilo.jsonc under the same ids shown here.',
    mode: 'turn',
    command: 'kilo',
    args: ['run', '--auto', '--model', '{provider}/{model}', '{prompt}'],
    continueArgs: ['run', '--auto', '--continue', '--model', '{provider}/{model}', '{prompt}'],
    openaiCompat: {},
  },
  {
    id: 'openhands',
    name: 'OpenHands CLI',
    description: 'OpenHands CLI headless mode (--headless, plain text; headless always auto-approves). Model goes through LLM_MODEL / LLM_BASE_URL / LLM_API_KEY with --override-with-envs. Each turn starts a new conversation; --resume by id is not wired. Its README says the project is no longer actively maintained.',
    mode: 'turn',
    command: 'openhands',
    args: ['--headless', '--override-with-envs', '-t', '{prompt}'],
    openaiCompat: { modelEnv: { LLM_MODEL: 'openai/{model}', LLM_BASE_URL: '{providerUrl}', LLM_API_KEY: '{providerKey}' } },
  },
  {
    id: 'pi',
    name: 'Pi',
    description: 'Live thinking, tool calls and permission prompts (pi RPC mode). The bridge adds the model you pick to ~/.pi/agent/models.json if it is missing (LM Studio, Ollama and any configured provider).',
    mode: 'rpc',
    command: 'pi',
    args: ['--mode', 'rpc', '--session-id', 'harness-remote-{session}', '{modelArgs}', '{thinkingArgs}', '-e', '{piPermissionExtension}'],
    effort: true,
    ignoreStderr: ["^Warning: No project session found with id 'harness-remote-"],
    backends: {
      [LMSTUDIO]: { modelArgs: ['--provider', 'lmstudio', '--model', '{model}'], piProvider: { key: 'lmstudio', baseUrl: '{lmstudio}/v1', apiKey: 'lm-studio' } },
      [OLLAMA]: { modelArgs: ['--provider', 'ollama', '--model', '{model}'], piProvider: { key: 'ollama', baseUrl: '{ollama}/v1', apiKey: 'ollama' } },
    },
    openaiCompat: { modelArgs: ['--provider', '{provider}', '--model', '{model}'], piProvider: { key: '{provider}', baseUrl: '{providerUrl}', apiKey: '{providerKey}' } },
    requiresModel: true,
  },
  {
    id: 'bionic',
    name: 'Bionic',
    description: 'Bionic desktop app: browse all chats, open any of them, new chats and new projects. Bionic must run with the debug port (see README).',
    mode: 'rpc',
    command: 'node',
    // bionic-driver.mjs speaks pi's RPC records, so the normal rpc path (asks, stop, streaming) applies.
    args: [path.join(path.dirname(fileURLToPath(import.meta.url)), 'bionic-driver.mjs'), '{cwd}'],
  },
];
const BIONIC_DRIVER = path.join(path.dirname(fileURLToPath(import.meta.url)), 'bionic-driver.mjs');
const BIONIC_PROJECTS_DIR = process.env.BIONIC_PROJECTS_DIR || path.join(os.homedir(), '.lmstudio', 'apps', 'bionic', 'projects');
// Effort levels this Bionic accepts for a new chat, read off its live schema by the driver on bionic-list.
// Empty until the first list; then also offered in hello (bionic harness, effortLevels).
let bionicEffortLevels = [];

// Extra OpenAI-compatible model servers from config.providers: { "id": { "label", "url", "apiKey" } }.
// LM Studio (config.lmstudio) and Ollama (config.ollama) are always providers too.
function customProviders() {
  const out = {};
  const raw = config.providers && typeof config.providers === 'object' ? config.providers : {};
  for (const [id, p] of Object.entries(raw)) {
    if (!/^[A-Za-z0-9][A-Za-z0-9_.-]{0,31}$/.test(id) || BUILTIN_PROVIDERS.includes(id)) continue;
    if (!p || typeof p !== 'object' || typeof p.url !== 'string' || !/^https?:\/\//i.test(p.url)) continue;
    const root = p.url.replace(/\/+$/, '').replace(/\/v1$/i, '');
    out[id] = { id, label: typeof p.label === 'string' && p.label ? p.label : id, v1: `${root}/v1`, root, apiKey: typeof p.apiKey === 'string' ? p.apiKey : '' };
  }
  return out;
}

function providerInfo(id) {
  if (id === LMSTUDIO) return { id, label: 'LM Studio', v1: `${config.lmstudio}/v1`, root: config.lmstudio, key: 'lm-studio' };
  if (id === OLLAMA) return { id, label: 'Ollama', v1: `${config.ollama}/v1`, root: config.ollama, key: 'ollama' };
  const p = customProviders()[id];
  // A keyless local server still needs some string as an API key for harnesses that refuse an empty one.
  return p ? { id, label: p.label, v1: p.v1, root: p.root, key: p.apiKey || 'local-key' } : null;
}

function allProviderIds() {
  return [...BUILTIN_PROVIDERS, ...Object.keys(customProviders())];
}

function providersOf(h) {
  const known = allProviderIds();
  const out = [];
  const add = (k) => { if (known.includes(k) && !out.includes(k)) out.push(k); };
  if (h.backends && typeof h.backends === 'object') for (const k of Object.keys(h.backends)) add(k);
  if (h.openaiCompat && typeof h.openaiCompat === 'object') for (const k of known) add(k);
  if (!out.length) {
    const m = Array.isArray(h.models) ? h.models : h.models ? [h.models] : [];
    for (const k of m) if (typeof k === 'string' && k && !out.includes(k)) out.push(k);
  }
  return out;
}

function withBackend(h, provider) {
  const explicit = h.backends && typeof h.backends === 'object' && Object.prototype.hasOwnProperty.call(h.backends, provider);
  const raw = explicit ? h.backends[provider] : (h.openaiCompat || {});
  const b = raw && typeof raw === 'object' ? raw : {};
  return { ...h, ...b, env: { ...(h.env || {}), ...(b.env || {}) }, modelEnv: { ...(h.modelEnv || {}), ...(b.modelEnv || {}) } };
}

// Custom harnesses: PRESETS, then <config dir>/harnesses.json (or config.harnessesFile), then config.harnesses.
// A definition with an existing id overrides that harness field by field; a new id adds a harness. The file is re-read whenever it changes.
let harnessFileCache = { file: '', mtimeMs: -1, size: -1, list: [] };
function harnessFileDefs() {
  const file = path.resolve(path.dirname(configPath), config.harnessesFile || 'harnesses.json');
  let st;
  try { st = fs.statSync(file); } catch { harnessFileCache = { file, mtimeMs: -1, size: -1, list: [] }; return []; }
  if (harnessFileCache.file === file && harnessFileCache.mtimeMs === st.mtimeMs && harnessFileCache.size === st.size) return harnessFileCache.list;
  let list = [];
  try {
    const raw = JSON.parse(fs.readFileSync(file, 'utf8'));
    const arr = Array.isArray(raw) ? raw : Array.isArray(raw && raw.harnesses) ? raw.harnesses : null;
    if (!arr) console.error(`Harness file ${file}: expected a JSON list of harness definitions or { "harnesses": [...] }`);
    else list = arr;
  } catch (e) {
    console.error(`Harness file ${file}: ${e.message}`);
  }
  harnessFileCache = { file, mtimeMs: st.mtimeMs, size: st.size, list };
  harnessLogged.clear(); // the file changed: report its problems afresh
  return list;
}
const harnessLogged = new Set();
function harnessLogOnce(msg) {
  if (harnessLogged.has(msg)) return;
  harnessLogged.add(msg);
  console.error(msg);
}

function harnessDefError(def) {
  if (!def || typeof def !== 'object' || Array.isArray(def)) return 'definition is not an object';
  if (typeof def.id !== 'string' || !/^[A-Za-z0-9][A-Za-z0-9_.-]{0,39}$/.test(def.id)) return 'id must be 1-40 letters, digits, "_", "-" or "."';
  if (typeof def.command !== 'string' || !def.command.trim()) return 'command must be a non-empty string';
  if (def.mode != null && !['turn', 'rpc', 'interactive'].includes(def.mode)) return 'mode must be "turn", "rpc" or "interactive"';
  for (const k of ['args', 'continueArgs', 'modelArgs', 'thinkingArgs']) {
    if (def[k] != null && (!Array.isArray(def[k]) || def[k].some((x) => typeof x !== 'string'))) return `${k} must be a list of strings`;
  }
  for (const k of ['env', 'modelEnv']) {
    if (def[k] != null && (typeof def[k] !== 'object' || Array.isArray(def[k]) || Object.values(def[k]).some((x) => typeof x !== 'string'))) return `${k} must be an object of strings`;
  }
  if (def.backends != null && (typeof def.backends !== 'object' || Array.isArray(def.backends))) return 'backends must be an object keyed by provider';
  if (def.openaiCompat != null && (typeof def.openaiCompat !== 'object' || Array.isArray(def.openaiCompat))) return 'openaiCompat must be an object';
  if (def.output != null) {
    if (typeof def.output !== 'object' || Array.isArray(def.output)) return 'output must be an object';
    if (!['jsonl', 'text'].includes(def.output.format || 'text')) return 'output.format must be "jsonl" or "text"';
    if (def.output.format === 'jsonl' && (!Array.isArray(def.output.rules) || !def.output.rules.length)) return 'output.rules must be a non-empty list for format "jsonl"';
    if (def.output.format === 'jsonl' && def.output.rules.some((r) => !r || typeof r !== 'object' || !r.emit)) return 'each output rule needs a match and an emit';
  }
  return null;
}

function harnessList() {
  const byId = new Map(PRESETS.map((h) => [h.id, { ...h, preset: true }]));
  const defs = [...harnessFileDefs(), ...(Array.isArray(config.harnesses) ? config.harnesses : [])];
  for (const def of defs) {
    if (!def || typeof def !== 'object' || Array.isArray(def)) { harnessLogOnce('Harness definition skipped: not an object'); continue; }
    const base = typeof def.id === 'string' ? byId.get(def.id) : null;
    const merged = { ...(base || {}), ...def };
    if (!base) delete merged.native; // only the built-in OpenCode preset may use the native HTTP/SSE adapter
    if (def.models && !def.backends && !(base && base.backends)) delete merged.backends;
    if (def.backends && !def.models && base && base.models) delete merged.models;
    const err = harnessDefError(merged);
    if (err) {
      harnessLogOnce(`Harness ${typeof def.id === 'string' ? def.id : '(no id)'}: ${err}`);
      if (base) continue; // a broken override never breaks a built-in harness
      if (typeof def.id === 'string' && /^[A-Za-z0-9][A-Za-z0-9_.-]{0,39}$/.test(def.id)) byId.set(def.id, { ...merged, id: def.id, name: (def && def.name) || def.id, defError: err, custom: true });
      continue;
    }
    byId.set(merged.id, base ? merged : { ...merged, custom: true });
  }
  // Display order: Bionic on top (it is the harness Kyle starts chats from), Pi right under it, the rest
  // in preset order. Array.sort is stable, so the tail keeps its preset order.
  const rank = (id) => (id === 'bionic' ? 0 : id === 'pi' ? 1 : 2);
  return [...byId.values()].filter((h) => (!h.disabled && h.command) || h.defError).sort((a, b) => rank(a.id) - rank(b.id));
}

const whichCache = new Map();
function which(cmd) {
  if (whichCache.has(cmd)) return whichCache.get(cmd);
  const pathext = (process.env.PATHEXT || '.COM;.EXE;.BAT;.CMD').toLowerCase().split(';').filter(Boolean);
  const exts = IS_WIN && !pathext.includes(path.extname(cmd).toLowerCase()) ? pathext : [''];
  const isFile = (p) => { try { fs.accessSync(p, fs.constants.X_OK); return fs.statSync(p).isFile(); } catch { return false; } };
  let found = null;
  if (cmd.includes('/') || (IS_WIN && cmd.includes('\\'))) {
    found = exts.map((e) => cmd + e).find(isFile) || null;
  } else {
    for (const dir of (process.env.PATH || '').split(path.delimiter)) {
      if (!dir) continue;
      found = exts.map((e) => path.join(dir, cmd + e)).find(isFile) || null;
      if (found) break;
    }
  }
  whichCache.set(cmd, found);
  return found;
}

// Windows: npm installs CLIs as .cmd shims. Running those needs cmd.exe, which can't safely carry
// arbitrary prompt text, so run the script the shim points at with node (or the .exe) directly.
function shimTarget(file) {
  let text;
  try { text = fs.readFileSync(file, 'utf8'); } catch { return null; }
  const m = [...text.matchAll(/"%~?dp0%?\\?([^"%]+)"\s+%\*/gi)].pop();
  if (!m) return null;
  const target = path.join(path.dirname(file), m[1]);
  return fs.existsSync(target) ? target : null;
}

function resolveLaunch(file, args) {
  if (!IS_WIN || !/\.(cmd|bat)$/i.test(file)) return [file, args];
  const target = shimTarget(file);
  if (!target) throw new Error(`${path.basename(file)} is a batch file the bridge can't run safely. Set "command" to the .exe or .js it launches.`);
  if (/\.exe$/i.test(target)) return [target, args];
  return [process.execPath, [target, ...args]];
}

// ---- OpenCode CLI discovery (native harness)
// The native OpenCode harness needs the 2.x CLI (package @opencode/cli, or the CLI bundled with the OpenCode
// desktop app). Older 1.x `opencode` builds speak a different API, so they are reported as too old, never used.
const ocVersionCache = new Map(); // resolved file -> { at, ok, version, reason }
function ocDesktopCliPaths() {
  const out = [];
  if (IS_WIN) {
    const local = process.env.LOCALAPPDATA || path.join(os.homedir(), 'AppData', 'Local');
    out.push(path.join(local, 'Programs', 'ai.opencode.desktop', 'opencode-cli.exe'));
  } else if (process.platform === 'darwin') {
    out.push('/Applications/OpenCode.app/Contents/MacOS/opencode-cli');
  }
  return out;
}
function ocCliInfo(file) {
  const hit = ocVersionCache.get(file);
  if (hit && Date.now() - hit.at < 300000) return hit;
  let info;
  try {
    const [bin, args] = resolveLaunch(file, ['--version']);
    const out = execFileSync(bin, args, { timeout: 8000, windowsHide: true, encoding: 'utf8', stdio: ['ignore', 'pipe', 'pipe'] });
    const line = String(out).trim().split(/\r?\n/)[0] || '';
    const m = /(\d+)\.(\d+)/.exec(line);
    const major = m ? Number(m[1]) : 0;
    info = major >= 2
      ? { at: Date.now(), ok: true, version: line.slice(0, 40) }
      : { at: Date.now(), ok: false, version: line.slice(0, 40), reason: `found OpenCode ${m ? `${m[1]}.${m[2]}` : '(unknown version)'} at ${file}; the native OpenCode harness needs OpenCode 2.x (npm i -g @opencode/cli, or the OpenCode desktop app)` };
  } catch (e) {
    info = { at: Date.now(), ok: false, reason: `${file} --version failed: ${String((e && (e.message || e.code)) || e).slice(0, 120)}` };
  }
  ocVersionCache.set(file, info);
  return info;
}
// First OpenCode 2.x CLI among `opencode` on PATH and the desktop app's bundled CLI; else the reason none is usable.
function ocResolveCli() {
  const cands = [];
  const onPath = which('opencode');
  if (onPath) cands.push(onPath);
  for (const p of ocDesktopCliPaths()) { try { if (fs.statSync(p).isFile() && !cands.includes(p)) cands.push(p); } catch {} }
  let firstReason = null;
  for (const file of cands) {
    const info = ocCliInfo(file);
    if (info.ok) return { file, version: info.version };
    if (!firstReason) firstReason = info.reason;
  }
  return { file: null, reason: firstReason || 'opencode was not found on PATH (install OpenCode 2.x: npm i -g @opencode/cli, or the OpenCode desktop app)' };
}

function unavailableReason(h) {
  if (h.defError) return `Harness definition is invalid: ${h.defError}`;
  if (h.native === 'opencode') {
    const cli = ocResolveCli();
    if (!cli.file) return cli.reason;
    return null;
  }
  const file = which(h.command);
  if (!file) return `${h.command} was not found on PATH`;
  if (h.pty && IS_WIN) return 'Needs a terminal (PTY), which the bridge does not support on Windows yet';
  try { resolveLaunch(file, []); } catch (e) { return e.message; }
  return null;
}

function publicHarness(h) {
  return {
    id: h.id,
    name: h.name || h.id,
    description: h.description || '',
    mode: h.mode === 'interactive' || h.mode === 'rpc' ? h.mode : 'turn',
    models: providersOf(h).length ? providersOf(h) : null,
    requiresModel: !!h.requiresModel,
    effort: !!h.effort,
    // Effort levels the target accepts (null = the app's own list): a preset's list, or Bionic's live one.
    effortLevels: h.id === 'bionic' ? (bionicEffortLevels.length ? [...bionicEffortLevels] : null)
      : Array.isArray(h.effortLevels) && h.effortLevels.length ? h.effortLevels.map(String) : null,
    images: h.mode === 'rpc' ? 'native' : 'files',
    available: !unavailableReason(h),
    reason: unavailableReason(h),
    command: h.command,
    custom: !!h.custom,
  };
}

if (argv.includes('--print-config')) {
  console.log(JSON.stringify({ configPath, roots: config.roots, harnesses: harnessList().map(publicHarness) }, null, 2));
  process.exit(0);
}

// ---------------------------------------------------------------- templating

function fill(str, vars) {
  return String(str).replace(/\{(\w+)\}/g, (m, k) => (k in vars ? vars[k] : m));
}

function buildArgs(template, h, vars) {
  const out = [];
  for (const a of template) {
    if (a === '{modelArgs}') {
      if (vars.model) for (const m of h.modelArgs || []) out.push(fill(m, vars));
    } else if (a === '{thinkingArgs}') {
      if (vars.thinking) for (const t of h.thinkingArgs || ['--thinking', '{thinking}']) out.push(fill(t, vars));
    } else {
      out.push(fill(a, vars));
    }
  }
  return out;
}

function buildEnv(h, vars) {
  const env = { ...process.env };
  for (const [k, v] of Object.entries(h.env || {})) env[k] = fill(v, vars);
  if (vars.model) for (const [k, v] of Object.entries(h.modelEnv || {})) env[k] = fill(v, vars);
  for (const [k, v] of Object.entries(env)) if (v === '') delete env[k];
  if (env.NO_COLOR == null) env.NO_COLOR = '1';
  // Commands the agent runs inherit this, so Python tools print as they go instead of when they exit.
  if (env.PYTHONUNBUFFERED == null) env.PYTHONUNBUFFERED = '1';
  env.FORCE_COLOR = '0';
  return env;
}

function shQuote(s) {
  return `'${String(s).replace(/'/g, `'\\''`)}'`;
}

function wrapPty(cmd, args) {
  const line = `stty cols 100 rows 40 2>/dev/null; exec ${[cmd, ...args].map(shQuote).join(' ')}`;
  if (process.platform === 'linux') return ['script', ['-qfec', line, '/dev/null']];
  if (process.platform === 'darwin') return ['script', ['-q', '/dev/null', '/bin/sh', '-c', line]];
  return [cmd, args];
}

// ---------------------------------------------------------------- paths

const realpath = (p) => (IS_WIN ? fs.realpathSync.native(p) : fs.realpathSync(p));
// view_images reports "path (WxH)." — the dimensions are an annotation, not part of the
// filename. Normalize before realpath-ing, or viewedPaths holds a nonexistent path and
// GET /file 403s on the real one (and 404s on the annotated one).
const stripDimensionSuffix = (p) => {
  const m = /^(.+\.(?:png|jpe?g|webp|gif|bmp|svg))\s*\(\d+[\u00D7x]\d+\)\.?$/i.exec(String(p));
  return m ? m[1] : p;
};
const samePath = (p) => (IS_WIN ? p.toLowerCase() : p);

function allRoots() {
  if (!IS_WIN) return ['/'];
  const drives = [];
  for (let c = 65; c <= 90; c++) {
    const d = `${String.fromCharCode(c)}:\\`;
    if (safeIsDir(d)) drives.push(d);
  }
  return drives;
}

function realRoots() {
  if (config.roots === 'all' || (Array.isArray(config.roots) && config.roots.includes('*'))) return allRoots();
  return (Array.isArray(config.roots) ? config.roots : [config.roots]).map((r) => { try { return realpath(r.replace(/^~(?=$|[\\/])/, os.homedir())); } catch { return null; } }).filter(Boolean);
}

function insideRoots(p) {
  let real;
  try { real = realpath(p); } catch { return null; }
  for (const root of realRoots()) {
    const r = samePath(root.endsWith(path.sep) ? root : root + path.sep);
    if (samePath(real) === samePath(root) || samePath(real).startsWith(r)) return real;
  }
  return null;
}

function listDir(p) {
  const want = String(p || '').trim().replace(/^"(.*)"$/, '$1').replace(/^~(?=$|[\\/])/, os.homedir());
  const target = want ? path.resolve(IS_WIN && /^[a-z]:$/i.test(want) ? `${want}\\` : want) : insideRoots(os.homedir()) || realRoots()[0] || os.homedir();
  if (!safeIsDir(target)) throw new Error(fs.existsSync(target) ? `${target} is not a folder` : `There is no folder ${target} on this computer`);
  const dir = insideRoots(target);
  if (!dir) throw new Error(`${target} is outside the folders this bridge allows ("roots" in ${configPath})`);
  let list;
  try {
    list = fs.readdirSync(dir, { withFileTypes: true });
  } catch (e) {
    if (e.code === 'EACCES' || e.code === 'EPERM') throw new Error(`${IS_WIN ? 'Windows' : 'The system'} won't let the bridge open ${dir} (access denied)`);
    throw e;
  }
  const clean = list
    .filter((e) => !e.name.startsWith('.') && !(IS_WIN && (e.name.startsWith('$') || e.name === 'System Volume Information')));
  const dirs = clean
    .filter((e) => e.isDirectory() || (e.isSymbolicLink() && safeIsDir(path.join(dir, e.name))))
    .map((e) => e.name)
    .sort((a, b) => a.localeCompare(b))
    .slice(0, 500);
  // Files, for the phone's download browser. Same root confinement as dirs: only names inside a
  // directory insideRoots() already accepted.
  const files = clean
    .filter((e) => e.isFile())
    .map((e) => { let size = 0; try { size = fs.statSync(path.join(dir, e.name)).size; } catch {} return { name: e.name, size }; })
    .sort((a, b) => a.name.localeCompare(b.name))
    .slice(0, 500);
  const isRoot = realRoots().some((r) => samePath(r) === samePath(dir));
  const roots = realRoots();
  return { path: dir, parent: isRoot ? null : path.dirname(dir), dirs, files, git: fs.existsSync(path.join(dir, '.git')), drives: roots.length > 1 ? roots : [] };
}

function safeIsDir(p) {
  try { return fs.statSync(p).isDirectory(); } catch { return false; }
}

// ---------------------------------------------------------------- models

async function fetchJson(url, ms = 1500, headers) {
  const ctl = new AbortController();
  const t = setTimeout(() => ctl.abort(), ms);
  try {
    const r = await fetch(url, { signal: ctl.signal, ...(headers ? { headers } : {}) });
    if (!r.ok) throw new Error(`HTTP ${r.status}`);
    return await r.json();
  } finally {
    clearTimeout(t);
  }
}

function lmsPath() {
  // Candidates in priority order. Bionic 1.1.9 shares the lms CLI installation with LM Studio,
  // so also accept Bionic's own extracted copy (where 1.1.8 puts it) as a last resort.
  const name = IS_WIN ? 'lms.exe' : 'lms';
  const bundled = path.join(os.homedir(), '.lmstudio', 'bin', name);
  const bionicBundled = path.join(os.homedir(), '.lmstudio', 'apps', 'bionic', 'bin', name);
  return which('lms') || (fs.existsSync(bundled) ? bundled : null) || (fs.existsSync(bionicBundled) ? bionicBundled : null);
}

const visionModels = new Set();

// Phonon (and any other TTS/embedding extension pack) is not a chat model: LM Studio lists
// it as a 'loaded' llm, but chat/completions 400s on it. Never offer it as an LLM.
const isExtensionPack = (m) => m.publisher === 'model-extension-pack';

async function lmStudioModels() {
  const isChat = (m) => !m.type || m.type === 'llm' || m.type === 'vlm';
  try {
    const j = await fetchJson(`${config.lmstudio}/api/v0/models`);
    for (const m of j.data || []) if (m.type === 'vlm') visionModels.add(`${LMSTUDIO}/${m.id}`);
    return (j.data || []).filter(isChat).filter((m) => !isExtensionPack(m)).map((m) => ({
      name: m.id, size: 0, family: m.arch || '', vision: m.type === 'vlm',
      params: [m.quantization, m.type === 'vlm' ? 'vision' : '', m.state === 'loaded' ? 'loaded' : ''].filter(Boolean).join(' · '),
    }));
  } catch {
    const j = await fetchJson(`${config.lmstudio}/v1/models`);
    // /v1/models carries no publisher: exclude by id as a belt-and-braces check.
    return (j.data || []).filter((m) => !/embed|phonon/i.test(m.id)).map((m) => ({ name: m.id, size: 0, family: '', params: '' }));
  }
}

// Bionic skills on disk: every SKILL.md under ~/.lmstudio/skills
// (the synced ones nest under synced/<uuid>/<name>/). The phone's composer autocomplete lists
// these so a typed /skill-name is a real Bionic skill, not an invented command. Name and
// description come from the SKILL.md frontmatter; the folder name wins when frontmatter is absent.
function skillFrontmatter(text) {
  const out = {};
  const m = String(text).match(/^---\r?\n([\s\S]*?)\r?\n---/);
  if (!m) return out;
  for (const line of m[1].split(/\r?\n/)) {
    const kv = line.match(/^([A-Za-z_-]+):\s*(.*)$/);
    if (kv && !(kv[1] in out)) out[kv[1]] = kv[2].trim().replace(/^['"]|['"]$/g, '');
  }
  return out;
}
function listSkills() {
  const found = new Map();
  const walk = (dir, depth) => {
    if (depth > 5) return;
    let entries;
    try { entries = fs.readdirSync(dir, { withFileTypes: true }); } catch { return; }
    for (const e of entries) {
      if (e.name.startsWith('.') || e.name === 'node_modules') continue;
      const p = path.join(dir, e.name);
      if (e.isDirectory()) walk(p, depth + 1);
      else if (e.name === 'SKILL.md') {
        try {
          const fm = skillFrontmatter(fs.readFileSync(p, 'utf8'));
          const name = fm.name || path.basename(path.dirname(p));
          if (!found.has(name)) found.set(name, { name, description: (fm.description || '').slice(0, 140), path: p });
        } catch { /* unreadable skill: skip it */ }
      }
    }
  };
  walk(path.join(os.homedir(), '.lmstudio', 'skills'), 0);
  walk(path.join(os.homedir(), '.lmstudio', 'apps', 'bionic', '.internal', 'skills'), 0);
  return [...found.values()].sort((a, b) => a.name.localeCompare(b.name));
}

// The skills Bionic itself lists for one chat (--session-resources): the exact skill set its composer
// offers, with the SKILL.md path as resourceId. Sending that path as a resource part is how Bionic's
// skills module knows which skill to load. Cached 60s per chat, like the built-ins above.
const bionicSkillsCache = new Map();
async function bionicSessionSkills(project, session) {
  const key = project + '\n' + session;
  const hit = bionicSkillsCache.get(key);
  if (hit && Date.now() - hit.at < 60000) return hit.skills;
  let skills = [];
  try {
    const r = await bionicOneShot(['--session-resources', project, session], 15000);
    if (!r.ok) throw new Error(r.error || 'no resources');
    const seen = new Set();
    for (const res of r.resources || []) {
      if (!res || res.moduleIdentifier !== 'lmstudio/skills-v1' || !res.resourceId) continue;
      let fm = {};
      try { fm = skillFrontmatter(fs.readFileSync(res.resourceId, 'utf8')); } catch { /* path gone: use resource name */ }
      const name = String(fm.name || res.name || '').trim().toLowerCase().replace(/\s+/g, '-');
      if (!name || seen.has(name)) continue;
      seen.add(name);
      const description = String(res.description || fm.description || '').replace(/\s+/g, ' ').trim().slice(0, 140);
      skills.push({ name, description, path: res.resourceId });
    }
    skills.sort((a, b) => a.name.localeCompare(b.name));
  } catch {
    skills = listSkills();
  }
  bionicSkillsCache.set(key, { at: Date.now(), skills });
  return skills;
}

// A skill resource part on a send needs Bionic's name and description besides the SKILL.md path.
// Prefer the entry from this chat's --session-resources list (already cached when the composer
// fetched its skills); fall back to the SKILL.md frontmatter when the chat was not listed.
function skillMetaForPath(p, s) {
  const key = `${(s && s.bionicProject) || ''}\n${(s && s.bionicSession) || ''}`;
  const cached = bionicSkillsCache.get(key);
  const hit = cached && cached.skills.find((x) => x.path === p);
  if (hit) return { path: p, name: hit.name, description: hit.description };
  let fm = {};
  try { fm = skillFrontmatter(fs.readFileSync(p, 'utf8')); } catch { /* unreadable: keep the folder name */ }
  const name = String(fm.name || path.basename(path.dirname(p)) || p).slice(0, 200);
  const description = String(fm.description || '').replace(/\s+/g, ' ').trim().slice(0, 400);
  return { path: p, name, description };
}

async function listModels() {
  const result = { ollama: [], lmstudio: [], errors: {}, lms: !!lmsPath() };
  const custom = Object.values(customProviders());
  for (const p of custom) result[p.id] = [];
  await Promise.all([
    fetchJson(`${config.ollama}/api/tags`).then((j) => {
      result.ollama = (j.models || []).map((m) => ({ name: m.name, size: m.size || 0, family: m.details?.family || '', params: m.details?.parameter_size || '' }));
    }).catch(() => { result.errors.ollama = `Ollama is not answering at ${config.ollama}.`; }),
    lmStudioModels().then((list) => { result.lmstudio = list; }).catch(() => {
      result.errors.lmstudio = `LM Studio's server is not running at ${config.lmstudio}. Start it in LM Studio (Developer → Start server) or with "lms server start".`;
    }),
    // Extra OpenAI-compatible providers from config.providers: GET <url>/models, the same list the harnesses are pointed at.
    ...custom.map((p) => fetchJson(`${p.v1}/models`, 2500, p.apiKey ? { authorization: `Bearer ${p.apiKey}` } : undefined).then((j) => {
      result[p.id] = (j.data || []).map((m) => {
        const mods = Array.isArray(m.architecture && m.architecture.input_modalities) ? m.architecture.input_modalities : [];
        const vision = mods.includes('image');
        const state = m.status && m.status.value;
        const params = [m.owned_by, state === 'loaded' ? 'loaded' : '', vision ? 'vision' : ''].filter(Boolean).join(' · ');
        return { name: m.id || m.name || '', size: 0, family: m.owned_by || '', ...(vision ? { vision: true } : {}), params };
      }).filter((m) => m.name);
    }).catch(() => { result.errors[p.id] = `${p.label} is not answering at ${p.v1}.`; })),
  ]);
  return result;
}

function startLmStudio() {
  const lms = lmsPath();
  if (!lms) return Promise.reject(new Error('The lms command was not found. Start the server from the LM Studio app instead.'));
  return new Promise((resolve, reject) => {
    let out = '';
    const child = spawn(lms, ['server', 'start'], { stdio: ['ignore', 'pipe', 'pipe'], windowsHide: true });
    const timer = setTimeout(() => { child.kill(); reject(new Error('lms server start timed out')); }, 60000);
    child.stdout.on('data', (d) => { out += d; });
    child.stderr.on('data', (d) => { out += d; });
    child.on('error', (e) => { clearTimeout(timer); reject(e); });
    child.on('close', (code) => {
      clearTimeout(timer);
      if (code === 0) resolve(stripAnsi(out).trim());
      else reject(new Error(stripAnsi(out).trim() || `lms exited with code ${code}`));
    });
  });
}

// Bionic only opens its debug port when launched with the flag, and while it runs a second launch
// just focuses the open window (single-instance lock), so the running copy must have the flag.
async function startBionic() {
  const port = Number((config.bionic && config.bionic.port) || process.env.BIONIC_CDP_PORT || 9222);
  const probe = () => fetchJson(`http://127.0.0.1:${port}/json/version`, 2000);
  try { await probe(); return `Bionic is already running with its debug port (${port}).`; } catch {}
  const exe = (config.bionic && config.bionic.path) || process.env.BIONIC_PATH ||
    (IS_WIN ? path.join(os.homedir(), 'AppData', 'Local', 'Programs', 'Bionic', 'Bionic.exe') : '');
  if (!exe || !fs.existsSync(exe)) throw new Error(`Bionic was not found${exe ? ` at ${exe}` : ''}. Set "bionic": { "path": "..." } in ${configPath}.`);
  if (/["\r\n]/.test(exe)) throw new Error('The Bionic path in the config contains a quote or line break');
  if (IS_WIN) {
    const running = await new Promise((resolve) => {
      let out = '';
      const t = spawn('tasklist', ['/FI', `IMAGENAME eq ${path.basename(exe)}`, '/NH'], { stdio: ['ignore', 'pipe', 'ignore'], windowsHide: true });
      t.stdout.on('data', (d) => { out += d; });
      t.on('error', () => resolve(false));
      t.on('close', () => resolve(out.toLowerCase().includes(path.basename(exe).toLowerCase())));
    });
    if (running) throw new Error(`Bionic is running without its debug port. Quit Bionic completely (including the tray icon), then try again.`);
    spawn('cmd.exe', ['/d', '/s', '/c', `start "" "${exe}" --remote-debugging-port=${port}`], { stdio: 'ignore', windowsHide: true, windowsVerbatimArguments: true, detached: true }).on('error', () => {}).unref();
  } else {
    spawn(exe, [`--remote-debugging-port=${port}`], { stdio: 'ignore', detached: true }).on('error', () => {}).unref();
  }
  await new Promise((r) => setTimeout(r, 10000));
  for (let i = 0; i < 10; i++) {
    try { await probe(); return `Bionic started with its debug port (${port}).`; } catch {}
    await new Promise((r) => setTimeout(r, 1000));
  }
  throw new Error(`Bionic was launched but its debug port ${port} is not answering. If it was already open, quit it completely and try again.`);
}

// pi only sees models listed in its models.json, so add the one the phone picked.
function ensurePiModel(spec, model, vars, vision) {
  const envDir = process.env.PI_CODING_AGENT_DIR;
  const dir = envDir ? path.resolve(envDir.replace(/^~(?=$|[\\/])/, os.homedir())) : path.join(os.homedir(), '.pi', 'agent');
  const file = path.join(dir, 'models.json');
  let data = {};
  if (fs.existsSync(file)) {
    try { data = JSON.parse(fs.readFileSync(file, 'utf8')); } catch (e) {
      throw new Error(`${file} is not plain JSON (${e.message}). Add a "${spec.key}" provider with model "${model}" by hand.`);
    }
  }
  if (!data.providers || typeof data.providers !== 'object') data.providers = {};
  let provider = data.providers[spec.key];
  let changed = false;
  if (!provider) {
    provider = data.providers[spec.key] = { baseUrl: fill(spec.baseUrl, vars), api: spec.api || 'openai-completions', apiKey: spec.apiKey, models: [] };
    changed = true;
  }
  if (!Array.isArray(provider.models)) provider.models = [];
  const entry = provider.models.find((m) => m && m.id === model);
  if (!entry) {
    provider.models.push(vision ? { id: model, reasoning: true, input: ['text', 'image'] } : { id: model, reasoning: true });
    changed = true;
  } else {
    // Entries the bridge wrote before 0.4 were bare { id }: let them think. Vision models also need image input.
    if (Object.keys(entry).length === 1) { entry.reasoning = true; changed = true; }
    if (vision && !entry.input) { entry.input = ['text', 'image']; changed = true; }
  }
  if (!changed) return null;
  fs.mkdirSync(dir, { recursive: true });
  saveJson(file, data);
  return file;
}

// ---------------------------------------------------------------- pi rpc

// ---- command guard (serialized into the pi extension below; only uses path and os)
// guard:start
function analyzeCommand(command, cwd, home, platform, env) {
  const win = platform === 'win32';
  const P = win ? path.win32 : path.posix;
  const fold = (p) => (win ? p.toLowerCase() : p);
  const clean = (p) => {
    const r = P.resolve(p);
    return r.length > P.parse(r).root.length ? r.replace(/[\\/]+$/, '') : r;
  };
  const same = (a, b) => fold(clean(a)) === fold(clean(b));
  const inside = (child, parent) => {
    const c = fold(clean(child));
    const q = fold(clean(parent));
    return c === q || c.startsWith(q.endsWith(P.sep) ? q : q + P.sep);
  };
  const known = {
    HOME: home, USERPROFILE: home, HOMEPATH: home, PWD: cwd,
    APPDATA: env.APPDATA, LOCALAPPDATA: env.LOCALAPPDATA, TEMP: env.TEMP || env.TMP, TMP: env.TMP || env.TEMP,
  };
  const assigned = {};
  const lookup = (name) => {
    for (const src of [assigned, known, env]) {
      const key = Object.keys(src).find((k) => (win ? k.toLowerCase() === name.toLowerCase() : k === name));
      if (key && src[key]) return src[key];
    }
    return undefined;
  };
  const protectedNames = ['desktop', 'documents', 'downloads', 'pictures', 'music', 'videos', 'movies', 'public', 'favorites',
    'contacts', 'links', 'saved games', 'searches', 'dropbox', 'google drive', 'icloud drive', 'iclouddrive', 'appdata',
    'library', '.ssh', '.gnupg', '.config', '.local'];
  const systemDirs = win
    ? [env.SystemRoot || 'C:\\Windows', env.ProgramFiles || 'C:\\Program Files', env['ProgramFiles(x86)'] || 'C:\\Program Files (x86)', env.ProgramData || 'C:\\ProgramData', 'C:\\Users']
    : ['/bin', '/boot', '/dev', '/etc', '/lib', '/lib64', '/opt', '/proc', '/root', '/sbin', '/srv', '/sys', '/usr', '/var', '/home', '/Users', '/System', '/Applications', '/Library'];

  const result = { destructive: false, block: null, targets: [], warn: '' };

  const expand = (raw) => {
    let unresolved = false;
    let t = raw;
    if (t === '~' || t.startsWith('~/') || t.startsWith('~\\')) t = home + t.slice(1);
    t = t.replace(/\$env:([A-Za-z_][\w()]*)|\$\{([A-Za-z_]\w*)\}|\$([A-Za-z_]\w*)|%([A-Za-z_][\w()]*)%/g, (m, a, b, c, d) => {
      const v = lookup(a || b || c || d);
      if (v === undefined) { unresolved = true; return ''; }
      return v;
    });
    if (win) t = t.replace(/^\/([a-zA-Z])(\/|$)/, (m, drive) => drive.toUpperCase() + ':\\');
    return { path: t.replace(/\u0001/g, ''), unresolved };
  };

  const judge = (target) => {
    if (same(target, P.parse(P.resolve(target)).root)) return 'it is a whole drive or the filesystem root';
    if (inside(home, target)) return 'it is your user folder (or contains it)';
    const parent = P.dirname(clean(target));
    const base = P.basename(clean(target)).toLowerCase();
    if (same(parent, home) && (protectedNames.includes(base) || base.startsWith('onedrive'))) return `it is your ${P.basename(clean(target))} folder`;
    if (same(parent, P.join(home, 'AppData')) || same(parent, P.join(home, '.local'))) return `it is ${clean(target)}, which many apps depend on`;
    if (inside(cwd, target)) return 'it is the project folder (or contains it)';
    for (const d of systemDirs) if (d && inside(d, target)) return 'it is a system folder (or contains one)';
    return null;
  };

  const tokenize = (seg) => {
    const out = [];
    const re = /"((?:\\.|[^"\\])*)"|'([^']*)'|(\S+)/g;
    let m;
    while ((m = re.exec(seg))) out.push(m[1] !== undefined ? m[1] : m[2] !== undefined ? m[2] : m[3]);
    return out;
  };

  const DELETE = new Set(['rm', 'rmdir', 'rd', 'del', 'erase', 'ri', 'remove-item', 'unlink', 'shred', 'rimraf', 'trash', 'rmtree']);
  // PowerShell built-ins that cannot be reassigned: "$home = ..." fails, the script carries on, and $home
  // still means the user folder. That exact bug deleted a user's home folder.
  const readOnlyPs = ['home', 'pid', 'pshome', 'host', 'true', 'false', 'null', 'shellid', 'executioncontext', 'psversiontable', 'iswindows', 'islinux', 'ismacos', 'iscoreclr'];
  // ${NAME} becomes $NAME plus a \u0001 terminator so splitting on PowerShell braces leaves it intact.
  const segments = command.replace(/\$\{([A-Za-z_]\w*)\}/g, (m, n) => '$' + n + '\u0001')
    .split(/\s*(?:&&|\|\||;|\||\r?\n|\{|\})\s*/).filter(Boolean);
  let here = cwd;
  segments.forEach((seg, i) => {
    const ps = seg.match(/^\$([A-Za-z_][\w]*)\s*=(?!=)\s*(.*)$/);
    const sh = seg.match(/^([A-Za-z_]\w*)=(.*)$/);
    if (ps || sh) {
      const name = (ps || sh)[1];
      const value = (ps || sh)[2].trim().replace(/^(['"])(.*)\1$/, '$2');
      if (ps && readOnlyPs.includes(name.toLowerCase())) {
        result.block = result.block || `it assigns $${name}, a built-in PowerShell variable that cannot be changed (the assignment fails and $${name} keeps its original value${name.toLowerCase() === 'home' ? ', your user folder' : ''}). Use a different variable name`;
        return;
      }
      const { path: v, unresolved } = expand(value);
      if (unresolved) delete assigned[name];
      else assigned[name] = v;
      return;
    }
    let tokens = tokenize(seg);
    while (tokens.length && /^(if|elseif|else|while|foreach|for|try|finally|then|do)$/i.test(tokens[0])) {
      tokens = tokens.slice(1);
      while (tokens.length && /^\(/.test(tokens[0])) {
        let depth = 0;
        let k = 0;
        for (; k < tokens.length; k++) {
          depth += (tokens[k].match(/\(/g) || []).length - (tokens[k].match(/\)/g) || []).length;
          if (depth <= 0) break;
        }
        tokens = tokens.slice(k + 1);
      }
    }
    while (tokens.length && /^(sudo|command|exec|nohup|time|xargs|&|\.)$/i.test(tokens[0])) tokens = tokens.slice(1);
    // Look through wrappers that run another program: env, npx, npm exec, timeout, start, ...
    for (let unwrapped = true; unwrapped && tokens.length;) {
      unwrapped = false;
      const h0 = tokens[0].toLowerCase().replace(/\.(exe|cmd|bat)$/, '').replace(/^.*[\\/]/, '');
      const sub = (tokens[1] || '').toLowerCase();
      let skip = 0;
      if (h0 === 'env') skip = 1;
      else if (['npx', 'bunx', 'pnpx', 'nice', 'stdbuf', 'ionice', 'call', 'start', 'doas', 'runas', 'sudo', 'xargs', 'nohup', 'time', 'timeout'].includes(h0)) skip = 1;
      else if (['npm', 'pnpm', 'yarn', 'bun'].includes(h0) && ['exec', 'dlx', 'x'].includes(sub)) skip = 2;
      if (!skip) break;
      tokens = tokens.slice(skip);
      while (tokens.length && (/^-/.test(tokens[0]) || /^[A-Za-z_]\w*=/.test(tokens[0]) || tokens[0] === '' ||
        (win && /^\/[a-zA-Z]+$/.test(tokens[0])) || (h0 === 'timeout' && /^\d/.test(tokens[0])))) tokens = tokens.slice(1);
      unwrapped = true;
    }
    if (!tokens.length) return;
    const head = tokens[0].toLowerCase().replace(/\.(exe|cmd|bat)$/, '').replace(/^.*[\\/]/, '');
    if (['cd', 'pushd', 'set-location', 'sl', 'chdir'].includes(head)) {
      const dest = tokens.slice(1).find((t) => !/^-/.test(t) && !/^\/d$/i.test(t));
      if (!dest) { here = home; return; }
      const { path: d, unresolved } = expand(dest);
      here = unresolved || here === null ? null : P.resolve(here, d);
      return;
    }
    if (['cmd', 'powershell', 'pwsh', 'bash', 'sh', 'zsh'].includes(head)) {
      const flag = tokens.findIndex((t, j) => j > 0 && /^([/-](c|command)|-encodedcommand)$/i.test(t));
      if (flag > 0) {
        const inner = analyzeCommand(tokens.slice(flag + 1).join(' '), cwd, home, platform, env);
        if (inner.block && !result.block) result.block = inner.block;
        if (inner.destructive) { result.destructive = true; result.targets.push(...inner.targets); result.warn = result.warn || inner.warn; }
      }
      return;
    }
    if (/^(format|diskpart|mkfs(\..+)?|fdisk|cipher)$/.test(head) || (head === 'dd' && tokens.some((t) => /^of=/.test(t)))) {
      result.block = result.block || `${head} can erase whole drives`;
      return;
    }
    const lower = seg.toLowerCase();
    if ((head === 'find' && /\s-(delete|exec\s+rm)\b/.test(lower)) || (head === 'git' && /\bclean\b/.test(lower) && /\s-[a-z]*f/.test(lower)) ||
        (head === 'git' && /\breset\b.*--hard/.test(lower)) || (head === 'robocopy' && /\/(mir|purge)\b/.test(lower)) ||
        /shutil\.rmtree|os\.(remove|unlink|rmdir)|rmsync|fs\.rm\(|fs\.promises\.rm|directory\]::delete|remove-item/.test(lower) && !DELETE.has(head)) {
      result.destructive = true;
      result.warn = result.warn || 'This command can permanently delete files';
      return;
    }
    if (!DELETE.has(head)) return;
    result.destructive = true;
    result.warn = 'This permanently deletes files (they do not go to the Recycle Bin)';
    const args = [];
    for (let j = 1; j < tokens.length; j++) {
      const t = tokens[j];
      if (/^-(filter|include|exclude|erroraction|ea)$/i.test(t)) { j++; continue; }
      if (/^-/.test(t) || /^\/[a-zA-Z]$/.test(t) || /^[<>]|^\d?>/.test(t)) continue;
      args.push(t);
    }
    if (!args.length && i > 0) {
      const prev = tokenize(segments[i - 1]);
      if (/^(get-childitem|gci|ls|dir|get-item|gi)$/i.test(prev[0] || '')) args.push(...prev.slice(1).filter((t) => !/^-/.test(t)));
    }
    for (const raw of args) {
      const { path: expanded, unresolved } = expand(raw);
      if (unresolved) { result.block = result.block || `it deletes "${raw.replace(/\u0001/g, '')}", which uses a variable that is not set (an empty variable can turn this into a delete of a much bigger folder)`; continue; }
      if (!expanded.trim()) { result.block = result.block || 'its target path is empty'; continue; }
      const wild = /[*?]/.test(expanded);
      let target = expanded;
      if (wild) {
        const parts = expanded.split(/[\\/]/);
        const k = parts.findIndex((x) => /[*?]/.test(x));
        target = parts.slice(0, k).join(P.sep) || (expanded.startsWith('/') ? '/' : '.');
      }
      if (/^[a-zA-Z]:$/.test(target)) target += P.sep;
      if (here === null && !P.isAbsolute(target)) { result.block = result.block || `it deletes "${raw}" after changing to a folder that could not be worked out`; continue; }
      const resolved = P.resolve(here || cwd, target);
      const why = judge(resolved);
      result.targets.push(wild ? `${resolved}${P.sep}${expanded.split(/[\\/]/).slice(-1)[0]}` : resolved);
      if (why) result.block = result.block || `it would delete ${wild ? 'the contents of ' : ''}${clean(resolved)}: ${why}`;
    }
  });
  return result;
}
// guard:end

// Returns the heads of the segments that are NOT read-only. Empty array => the whole command only
// reads (search, list, status), so it runs without asking. Only uses string ops (serialized into pi).
function writeCommandHeads(command) {
  const FAM = {
    git: new Set(['status', 'log', 'diff', 'show', 'branch', 'remote', 'config', 'ls-files', 'ls-remote', 'rev-parse', 'describe', 'blame', 'cat-file', 'for-each-ref', 'shortlog', 'reflog', 'name-rev', 'symbolic-ref', 'var', 'grep', 'whatchanged', 'count-objects']),
    npm: new Set(['ls', 'list', 'view', 'info', 'show', 'outdated', 'root', 'prefix', 'ping', 'doctor', 'why', 'search', 'help', 'explain', 'fund', 'audit']),
    pnpm: new Set(['ls', 'list', 'view', 'info', 'outdated', 'why', 'licenses', 'audit', 'root']),
    yarn: new Set(['list', 'why', 'info', 'versions']),
    pip: new Set(['show', 'list', 'freeze', 'check', 'config']),
    pip3: new Set(['show', 'list', 'freeze', 'check', 'config']),
    cargo: new Set(['tree', 'metadata', 'search', 'version']),
    go: new Set(['version', 'env', 'list', 'doc']),
    docker: new Set(['ps', 'images', 'version', 'info', 'logs', 'inspect', 'history', 'top', 'port', 'stats', 'diff']),
    dotnet: new Set(['--version', '--info', '--list-sdks', '--list-runtimes']),
    kubectl: new Set(['get', 'describe', 'logs', 'version', 'top', 'explain', 'api-resources', 'config', 'cluster-info']),
    brew: new Set(['list', 'info', 'search', '--version', 'config', 'doctor', 'outdated', 'deps']),
  };
  const READ = new Set(['find', 'ls', 'dir', 'gci', 'get-childitem', 'cat', 'type', 'gc', 'get-content', 'head', 'tail', 'more', 'less', 'grep', 'rg', 'egrep', 'fgrep', 'ag', 'ack', 'fd', 'pwd', 'echo', 'printf', 'wc', 'which', 'where', 'whereis', 'whatis', 'tree', 'stat', 'file', 'du', 'df', 'printenv', 'date', 'whoami', 'hostname', 'uname', 'id', 'groups', 'basename', 'dirname', 'realpath', 'readlink', 'test', '[', 'true', 'false', 'sleep', 'sort', 'uniq', 'cut', 'column', 'jq', 'yq', 'xxd', 'od', 'strings', 'diff', 'cmp', 'nl', 'tac', 'rev', 'seq', 'man', 'help', 'history', 'alias', 'command', 'hash', 'getconf', 'locale', 'tty', 'ps', 'pgrep', 'lsof', 'ss', 'netstat', 'ifconfig', 'ipconfig', 'ip', 'cd', 'pushd', 'popd', 'set-location', 'sl', 'gl', 'get-location', 'select-string', 'measure-object', 'get-command', 'gcm', 'get-help', 'get-process', 'gps', 'get-item', 'gi', 'resolve-path', 'split-path', 'join-path', 'test-path', 'get-date', 'format-list', 'fl', 'format-table', 'ft', 'select-object', 'select', 'sort-object', 'where-object', 'foreach-object', 'out-string', 'out-host', 'write-output', 'write-host', 'compare-object', 'md5sum', 'sha1sum', 'sha256sum', 'cksum', 'git-lfs']);
  const ASSIGN = /^([A-Za-z_]\w*)=/;
  const heads = [];
  const segments = command.replace(/\$\{([A-Za-z_]\w*)\}/g, '$1').split(/\s*(?:&&|\|\||;|\||\r?\n|\{|\})\s*/);
  for (let seg of segments) {
    seg = seg.trim();
    if (!seg) continue;
    const redir = seg.replace(/\d*>&\d*/g, '').replace(/&>>?/g, '');
    const writesFile = />>?\s*[^\s&|]/.test(redir) || /\|\s*(tee|out-file|set-content|add-content)\b/i.test(seg);
    let toks = seg.split(/\s+/).filter(Boolean);
    while (toks.length && (/^(sudo|command|exec|nohup|time|xargs|then|do|if|elseif|else|while|for|foreach|try|finally|begin|and|or|not|!|\(|&)$/i.test(toks[0]) || ASSIGN.test(toks[0]))) toks = toks.slice(1);
    if (!toks.length) continue;
    const head = toks[0].toLowerCase().replace(/\.(exe|cmd|bat|ps1)$/, '').replace(/^.*[\\/]/, '');
    if (writesFile) { heads.push(head); continue; }
    if (head === 'find' && toks.some((t) => /^-(exec|execdir|ok|okdir|delete|fprint|fprintf|fls)$/.test(t))) { heads.push(head); continue; }
    if (READ.has(head)) continue;
    const fam = FAM[head];
    if (fam) {
      const sub = (toks.slice(1).find((t) => !t.startsWith('-')) || '').toLowerCase();
      if (fam.has(sub) || (!sub && /^-/.test(toks[1] || ''))) continue;
      heads.push(head);
      continue;
    }
    if (/^(python|python3|node|ruby|perl|php|deno|bun|java|rustc|gcc|clang)$/.test(head) && toks.slice(1).every((t) => /^(-v|--version|-V|version)$/.test(t))) continue;
    heads.push(head);
  }
  return heads;
}

function describeToolCall(name, input) {
  const a = input || {};
  if (typeof a.command === 'string') return a.command;
  if (name === 'write' && typeof a.path === 'string') return a.path + ' (' + String(a.content || '').split('\n').length + ' lines)';
  if (typeof a.path === 'string') return a.path;
  const json = JSON.stringify(a);
  return json.length > 600 ? json.slice(0, 600) + '…' : json;
}

// Reviewer: a second model call that checks a tool call against what the user asked before it runs.
// It can only add caution: a concern forces an approval prompt; it never approves what the guard blocks.
function readReviewControl() {
  try { return JSON.parse(fs.readFileSync(process.env.HARNESS_REMOTE_CONTROL, 'utf8')); } catch { return null; }
}

function reviewContext(ctx) {
  const textOf = (m) => (typeof m.content === 'string' ? m.content : (m.content || []).filter((c) => c && c.type === 'text').map((c) => c.text).join('\n'));
  try {
    const msgs = ctx.sessionManager.getBranch().filter((e) => e && e.type === 'message' && e.message).map((e) => e.message);
    const lastUser = [...msgs].reverse().find((m) => m.role === 'user');
    const lastAssistant = [...msgs].reverse().find((m) => m.role === 'assistant' && textOf(m).trim());
    return { request: lastUser ? textOf(lastUser).slice(-2000) : '', intent: lastAssistant ? textOf(lastAssistant).slice(-800) : '' };
  } catch {
    return { request: '', intent: '' };
  }
}

async function reviewToolCall(control, ctx, toolName, callText) {
  const { request, intent } = reviewContext(ctx);
  const shell = process.platform === 'win32' ? (toolName === 'powershell' ? 'Windows PowerShell' : 'Git Bash on Windows') : 'bash';
  const system = 'You review tool calls from a coding agent BEFORE they run on the user\'s own computer. Look for real mistakes: ' +
    'paths that do not match what the user asked for; deleting, moving or overwriting more than intended; shell pitfalls ' +
    '(PowerShell automatic variables such as $home, $input, $args, $host, $error that cannot or should not be assigned; ' +
    'variables that may be empty; missing quotes around paths with spaces; scripts that keep going after an error before a destructive step); ' +
    'installing or uninstalling the wrong thing; changes outside the project folder that the user did not ask for. ' +
    'Ignore style. Reply with ONLY a JSON object: {"verdict":"ok"|"concern","reason":"one short sentence"}. ' +
    'Use "concern" only for problems that could cause damage or clearly do the wrong thing.';
  const user = `User's request:\n${request || '(unknown)'}\n\nWhat the agent said it is doing:\n${intent || '(nothing)'}\n\n` +
    `Working folder: ${ctx.cwd || process.cwd()}\nShell: ${shell}\nTool: ${toolName}\n\nTool call:\n${callText.slice(0, 6000)}`;
  const abort = new AbortController();
  const timer = setTimeout(() => abort.abort(), 120000);
  try {
    const res = await fetch(String(control.url).replace(/\/$/, '') + '/chat/completions', {
      method: 'POST',
      headers: { 'content-type': 'application/json', authorization: 'Bearer ' + (control.key || 'local') },
      body: JSON.stringify({ model: control.model, temperature: 0, max_tokens: 2000, stream: false, messages: [{ role: 'system', content: system }, { role: 'user', content: user }] }),
      signal: abort.signal,
    });
    if (!res.ok) return { verdict: 'error', reason: 'Reviewer request failed (HTTP ' + res.status + ')' };
    const j = await res.json();
    const text = String((j.choices && j.choices[0] && j.choices[0].message && j.choices[0].message.content) || '')
      .replace(/<think>[\s\S]*?<\/think>/gi, '').replace(/^[\s\S]*<\/think>/i, '');
    const m = text.match(/\{[^{}]*"verdict"[^{}]*\}/);
    if (!m) return { verdict: 'error', reason: 'Reviewer gave no verdict' };
    const v = JSON.parse(m[0]);
    return { verdict: v.verdict === 'concern' ? 'concern' : 'ok', reason: String(v.reason || '').trim().slice(0, 400) };
  } catch (e) {
    return { verdict: 'error', reason: 'Reviewer unavailable: ' + (e && e.name === 'AbortError' ? 'timed out' : (e && e.message) || e) };
  } finally {
    clearTimeout(timer);
  }
}

function piGuardMain(pi) {
  const READ_ONLY = new Set(['read', 'grep', 'find', 'ls']);
  const always = new Set();
  const allowedHeads = new Set();
  let allowAllWrites = false;
  pi.on('tool_call', async (event, ctx) => {
    const name = event.toolName;
    const input = event.input || {};
    const cwd = ctx.cwd || process.cwd();
    const asking = process.env.HARNESS_REMOTE_PERMISSIONS === 'ask';
    const shell = typeof input.command === 'string';

    let review = null;
    const runReview = async (callText) => {
      const control = readReviewControl();
      if (!control || !control.review || !control.url || !control.model) return null;
      ctx.ui.notify('[review:start] ' + name, 'info');
      const r = await reviewToolCall(control, ctx, name, callText);
      ctx.ui.notify('[review:' + r.verdict + '] ' + r.reason, r.verdict === 'concern' ? 'warning' : 'info');
      return r;
    };
    const reviewLine = () => (review && review.verdict !== 'error' ? '\n\nReviewer: ' + (review.verdict === 'concern' ? '⚠ ' : 'OK. ') + review.reason : '');
    const concernPrompt = async (what) => {
      const choice = await ctx.ui.select('⚠ The reviewer has a concern\n' + review.reason + '\n\n' + what, ['No', 'Yes, run it anyway']);
      if (choice === 'Yes, run it anyway') return undefined;
      return { block: true, reason: 'The user declined after the reviewer raised a concern: ' + review.reason };
    };

    if (shell) {
      const a = analyzeCommand(input.command, cwd, os.homedir(), process.platform, process.env);
      if (a.block) {
        ctx.ui.notify('Blocked a command: ' + a.block, 'warning');
        return { block: true, reason: 'Harness Remote blocked this command because ' + a.block + '. Do not retry or work around this. Tell the user exactly what you wanted to delete and why, and let them do it themselves.' };
      }
      const heads = writeCommandHeads(input.command);
      if (a.destructive || heads.length) review = await runReview(input.command);
      if (a.destructive) {
        const detail = (a.targets.length ? 'Deletes:\n' + a.targets.map((t) => '  ' + t).join('\n') + '\n\n' : '') + 'Command:\n' + input.command + reviewLine();
        const choice = await ctx.ui.select('⚠ ' + a.warn + '\n' + detail, ['No', 'Yes, run it']);
        if (choice === 'Yes, run it') return undefined;
        return { block: true, reason: 'The user declined this destructive command from their phone.' };
      }
      if (!heads.length) return undefined;                 // read-only: searching, listing, status, reading
      if (review && review.verdict === 'concern') return concernPrompt('Command:\n' + input.command);
      if (!asking) return undefined;                       // auto mode runs non-delete commands
      if (allowAllWrites || heads.every((h) => allowedHeads.has(h))) return undefined;
      const optHead = 'Allow ' + heads[0] + ' commands this session';
      const optAll = 'Allow all non-delete commands this session';
      const choice = await ctx.ui.select('Run this command?\n' + input.command + reviewLine(), ['Yes', optHead, optAll, 'No']);
      if (choice === optAll) { allowAllWrites = true; return undefined; }
      if (choice === optHead) { heads.forEach((h) => allowedHeads.add(h)); return undefined; }
      if (choice === 'Yes') return undefined;
      return { block: true, reason: 'The user declined this command from their phone.' };
    }
    if (READ_ONLY.has(name)) return undefined;
    const tool = pi.getAllTools().find((t) => t.name === name);
    if (tool && tool.annotations && tool.annotations.readOnlyHint === true) return undefined;
    const callText = (name === 'write' || name === 'edit') && typeof input.path === 'string'
      ? input.path + '\n' + String(input.content || input.newText || input.new_text || JSON.stringify(input)).slice(0, 4000)
      : describeToolCall(name, input);
    review = await runReview(callText);
    if ((name === 'write' || name === 'edit') && typeof input.path === 'string') {
      const target = path.resolve(cwd, input.path);
      const rel = path.relative(cwd, target);
      if (rel.startsWith('..') || path.isAbsolute(rel)) {
        const choice = await ctx.ui.select('⚠ Change a file outside the project folder?\n' + target + reviewLine(), ['No', 'Yes']);
        if (choice === 'Yes') return undefined;
        return { block: true, reason: 'The user declined a change outside the project folder.' };
      }
    }
    if (review && review.verdict === 'concern') return concernPrompt(describeToolCall(name, input));
    if (!asking || always.has(name)) return undefined;
    const yesAll = "Yes, and don't ask again for " + name + ' this session';
    const choice = await ctx.ui.select('Allow ' + name + '?\n' + describeToolCall(name, input) + reviewLine(), ['Yes', yesAll, 'No']);
    if (choice === yesAll) always.add(name);
    if (choice === 'Yes' || choice === yesAll) return undefined;
    return { block: true, reason: 'The user declined this ' + name + ' call from their phone.' };
  });
}

// Loaded into pi with -e: blocks commands that would wipe user data and asks the phone before the rest.
const PI_PERMISSION_EXTENSION = [
  '// Written by Harness Bridge. Guards destructive commands and asks the Harness Remote app before pi changes things.',
  "import path from 'node:path';",
  "import os from 'node:os';",
  "import fs from 'node:fs';",
  analyzeCommand.toString(),
  writeCommandHeads.toString(),
  describeToolCall.toString(),
  readReviewControl.toString(),
  reviewContext.toString(),
  reviewToolCall.toString(),
  'export default ' + piGuardMain.toString(),
  '',
].join('\n\n');

function piPermissionExtension() {
  const file = path.join(path.dirname(configPath), 'pi-permissions.ts');
  let current = null;
  try { current = fs.readFileSync(file, 'utf8'); } catch {}
  if (current !== PI_PERMISSION_EXTENSION) fs.writeFileSync(file, PI_PERMISSION_EXTENSION);
  return file;
}

function rpcWrite(p, obj, meta) {
  if (p.oc) { ocWrite(p, obj, meta); return; } // native OpenCode: the same controls go to the OpenCode server API
  try { p.child.stdin.write(JSON.stringify(obj) + '\n'); } catch {}
}

function toolSummary(args) {
  const a = args || {};
  const pick = [a.command, a.path, a.file_path, a.pattern, a.url, a.query].find((v) => typeof v === 'string');
  const text = pick !== undefined ? pick : JSON.stringify(a);
  // Level 1 in the app shows this whole string as "the command that ran" — 300 chars cut
  // most real commands in half (1.6.150).
  return text.length > 2000 ? `${text.slice(0, 2000)}…` : text;
}

// Rebuild a real line diff for an edit_file_tool / replace_file call from the call's own
// arguments plus the file on disk. The pre-edit file is reconstructed by reverting the
// edits in reverse order, then a Myers diff (common prefix/suffix trimmed first) between
// old and new lines gives true changed lines only. The old code counted every line of
// replace_from / replace_to as deleted/added, over-counting blocks that contained
// unchanged lines (mobile said +25/-7 where Bionic's diff said +20/-2) and dumping
// whole replaced blocks as red/green. Works for live calls and history replay alike:
// Bionic's tool result carries no diff (gap-bar test edit).
const EDIT_TOOLS = new Set(['edit_file_tool', 'replace_file']);
const EDIT_CTX = 3, EDIT_MAX_LINES = 240;

function cappedHunks(hunks) {
  let n = 0;
  for (const h of hunks) {
    if (n + h.lines.length > EDIT_MAX_LINES) { h.lines = h.lines.slice(0, Math.max(0, EDIT_MAX_LINES - n)); h.truncated = true; break; }
    n += h.lines.length;
  }
  return hunks;
}

// Exact minimal diff via Hirschberg's linear-space LCS divide-and-conquer. The
// function name is kept for callers; the algorithm is LCS-based, not Myers.
// Splitting a on its midpoint and finding the b-split that maximizes
// LCS(a[:mid], b[:k]) + LCS(a[mid:], b[k:]) yields a minimal edit script.
// O(N*M) time, O(M) memory; prefix/suffix trimming in diffLines keeps the
// middle small for typical edits, and wordHighlight only ever sees short lines.
// Returns [{t:'eq'|'del'|'add', text}].
function diffLinesMyers(a, b) {
  const ops = [];
  hirschberg(a, 0, a.length, b, 0, b.length, ops);
  return ops;
}

// LCS lengths between a[a0:a1] and b[b0:b1] against every prefix of b (forward)
// or every suffix of b (reverse). Result length is (b1-b0)+1.
function lcsRow(a, a0, a1, b, b0, b1, reverse) {
  const m = b1 - b0;
  let prev = new Int32Array(m + 1);
  let cur = new Int32Array(m + 1);
  for (let i = a0; i < a1; i++) {
    const ai = reverse ? a[a1 - 1 - (i - a0)] : a[i];
    cur[0] = 0;
    for (let j = 0; j < m; j++) {
      const bj = reverse ? b[b1 - 1 - j] : b[b0 + j];
      cur[j + 1] = ai === bj ? prev[j] + 1 : Math.max(prev[j + 1], cur[j]);
    }
    [prev, cur] = [cur, prev];
  }
  return prev;
}

function hirschberg(a, a0, a1, b, b0, b1, ops) {
  while (a0 < a1 && b0 < b1 && a[a0] === b[b0]) { ops.push({ t: 'eq', text: a[a0] }); a0++; b0++; }
  if (a0 >= a1) { while (b0 < b1) ops.push({ t: 'add', text: b[b0++] }); return; }
  if (b0 >= b1) { while (a0 < a1) ops.push({ t: 'del', text: a[a0++] }); return; }
  const suffix = [];
  while (a1 > a0 && b1 > b0 && a[a1 - 1] === b[b1 - 1]) { suffix.push({ t: 'eq', text: a[a1 - 1] }); a1--; b1--; }
  if (a0 >= a1) { while (b0 < b1) ops.push({ t: 'add', text: b[b0++] }); }
  else if (b0 >= b1) { while (a0 < a1) ops.push({ t: 'del', text: a[a0++] }); }
  else hirschbergInner(a, a0, a1, b, b0, b1, ops);
  for (let i = suffix.length - 1; i >= 0; i--) ops.push(suffix[i]);
}

function hirschbergInner(a, a0, a1, b, b0, b1, ops) {
  if (a1 - a0 === 1) {
    // Match the single a line with its first occurrence in b, if any.
    const idx = b.slice(b0, b1).indexOf(a[a0]);
    if (idx < 0) {
      ops.push({ t: 'del', text: a[a0] });
      for (let j = b0; j < b1; j++) ops.push({ t: 'add', text: b[j] });
    } else {
      for (let j = b0; j < b0 + idx; j++) ops.push({ t: 'add', text: b[j] });
      ops.push({ t: 'eq', text: a[a0] });
      for (let j = b0 + idx + 1; j < b1; j++) ops.push({ t: 'add', text: b[j] });
    }
    return;
  }
  const mid = (a0 + a1) >> 1;
  const fwd = lcsRow(a, a0, mid, b, b0, b1, false);
  const rev = lcsRow(a, mid, a1, b, b0, b1, true);
  let best = -1, bestK = 0;
  for (let k = 0; k <= b1 - b0; k++) {
    const score = fwd[k] + rev[b1 - b0 - k];
    if (score > best) { best = score; bestK = k; }
  }
  hirschberg(a, a0, mid, b, b0, b0 + bestK, ops);
  hirschberg(a, mid, a1, b, b0 + bestK, b1, ops);
}

// Full line diff with common prefix/suffix trimmed so the LCS search only runs
// on the changed middle. Returns ops or null (caller falls back to the naive block dump).
function diffLines(oldLines, newLines) {
  const N = oldLines.length, M = newLines.length;
  let p = 0;
  while (p < N && p < M && oldLines[p] === newLines[p]) p++;
  let s = 0;
  while (s < N - p && s < M - p && oldLines[N - 1 - s] === newLines[M - 1 - s]) s++;
  const midOld = oldLines.slice(p, N - s), midNew = newLines.slice(p, M - s);
  const midOps = diffLinesMyers(midOld, midNew);
  if (midOps == null) return null;
  return [...oldLines.slice(0, p).map((text) => ({ t: 'eq', text })), ...midOps, ...oldLines.slice(N - s).map((text) => ({ t: 'eq', text }))];
}

// Group diff ops into hunks: maximal runs of changes expanded by EDIT_CTX equal lines,
// merged when expansions touch. oldStart/newStart = line number (1-based) of the first
// changed op in each file, which is what the phone's renderer expects.
function hunksFromOps(ops) {
  const regions = [];
  ops.forEach((op, i) => {
    if (op.t === 'eq') return;
    const start = Math.max(0, i - EDIT_CTX), end = Math.min(ops.length - 1, i + EDIT_CTX);
    const last = regions[regions.length - 1];
    if (last && start <= last[1] + 1) last[1] = Math.max(last[1], end);
    else regions.push([start, end]);
  });
  if (!regions.length) return [];
  const oldIdx = new Array(ops.length), newIdx = new Array(ops.length);
  let oi = 0, ni = 0;
  ops.forEach((op, i) => { oldIdx[i] = oi; newIdx[i] = ni; if (op.t !== 'add') oi++; if (op.t !== 'del') ni++; });
  const hunks = regions.map(([start, end]) => {
    const ci = ops.slice(start, end + 1).findIndex((op) => op.t !== 'eq') + start;
    return {
      oldStart: oldIdx[ci] + 1,
      newStart: newIdx[ci] + 1,
      lines: ops.slice(start, end + 1).map((op) => ({ t: op.t, text: op.text })),
    };
  });
  // Intra-line word highlighting: pair del/add lines within each change run and mark the
  // tokens that actually differ, so a partially edited line highlights only the changed
  // words on top of the row tint (like Bionic's diff).
  for (const hunk of hunks) {
    let run = [];
    const flush = () => {
      const dels = run.filter((l) => l.t === 'del');
      const adds = run.filter((l) => l.t === 'add');
      // Pair del/add lines by position (zip), exactly like Bionic's diff: the i-th removed
      // line is word-diffed against the i-th added line. Leftover dels/adds (counts differ)
      // stay unpaired and get no word highlight. Best-overlap pairing was tried and rejected:
      // it re-pairs lines Bionic keeps apart (e.g. a dropped line vs the following return),
      // so the phone's highlights diverged from Bionic's.
      const pairs = Math.min(dels.length, adds.length);
      for (let i = 0; i < pairs; i++) {
        const hl = wordHighlight(dels[i].text, adds[i].text);
        if (hl) { if (hl.del.length) dels[i].hl = hl.del; if (hl.add.length) adds[i].hl = hl.add; }
      }
      run = [];
    };
    for (const line of hunk.lines) {
      if (line.t === 'eq' || line.t === 'ctx') flush();
      else run.push(line);
    }
    flush();
  }
  return hunks;
}

// Split a line into tokens (word runs, whitespace runs, single punctuation chars), each
// with its char offsets, for intra-line word highlighting.
function tokenizeLine(text) {
  const toks = [];
  const re = /[A-Za-z0-9_]+|\s+|./g;
  let m;
  while ((m = re.exec(text)) !== null) toks.push({ text: m[0], start: m.index, end: m.index + m[0].length });
  return toks;
}

// Char ranges [start,end) that differ between two paired del/add lines, via a token-level
// Myers diff. Returns {del: ranges, add: ranges} or null when highlighting doesn't apply.
function wordHighlight(oldText, newText) {
  const a = tokenizeLine(oldText), b = tokenizeLine(newText);
  if (!a.length || !b.length || a.length > 200 || b.length > 200) return null;
  const ops = diffLinesMyers(a.map((t) => t.text), b.map((t) => t.text));
  if (!ops) return null;
  const del = [], add = [];
  let ai = 0, bi = 0;
  for (const op of ops) {
    if (op.t === 'del') { del.push([a[ai].start, a[ai].end]); ai++; }
    else if (op.t === 'add') { add.push([b[bi].start, b[bi].end]); bi++; }
    else { ai++; bi++; }
  }
  return (del.length || add.length) ? { del, add } : null;
}

// Reconstruct the file as it was before `edits` by reverting them in reverse order.
// Validated by re-applying forward: the result must reproduce the file on disk exactly.
// Returns the old content, or null if any revert / validation fails. The fast path takes
// the first occurrence of each block; when a block's text appears more than once (common
// in generated boilerplate), that pick can be the wrong one and validation fails, so fall
// back to a backtracking search over occurrences instead of giving up (and dumping the
// whole block naively, which inflated +N/-N counts).
function reconstructBefore(current, edits) {
  const norm = (s) => s.replace(/\r\n?/g, '\n');
  const pairs = [];
  for (const e of edits) {
    if (!e || typeof e.replace_from !== 'string' || typeof e.replace_to !== 'string') return null;
    pairs.push([norm(e.replace_from), norm(e.replace_to)]);
  }
  const forwardOk = (old) => {
    let fwd = old;
    for (const [from, to] of pairs) {
      const idx = fwd.indexOf(from);
      if (idx < 0) return false;
      fwd = fwd.slice(0, idx) + to + fwd.slice(idx + from.length);
    }
    return fwd === current;
  };
  let old = current, ok = true;
  for (let i = pairs.length - 1; i >= 0; i--) {
    const idx = old.indexOf(pairs[i][1]);
    if (idx < 0) { ok = false; break; }
    old = old.slice(0, idx) + pairs[i][0] + old.slice(idx + pairs[i][1].length);
  }
  if (ok && forwardOk(old)) return old;
  // Backtrack over occurrences: revert pairs in reverse, trying every occurrence of
  // replace_to, then re-apply forward (also over occurrences) to confirm the candidate.
  let budget = 20000;
  const forwardSearch = (text, i) => {
    if (i >= pairs.length) return text === current;
    if (--budget < 0) return false;
    let start = 0;
    while (true) {
      const idx = text.indexOf(pairs[i][0], start);
      if (idx < 0) return false;
      if (forwardSearch(text.slice(0, idx) + pairs[i][1] + text.slice(idx + pairs[i][0].length), i + 1)) return true;
      start = idx + 1;
    }
  };
  const revertSearch = (i, text) => {
    if (i < 0) return forwardSearch(text, 0) ? text : null;
    if (--budget < 0) return null;
    let start = 0;
    while (true) {
      const idx = text.indexOf(pairs[i][1], start);
      if (idx < 0) return null;
      const r = revertSearch(i - 1, text.slice(0, idx) + pairs[i][0] + text.slice(idx + pairs[i][1].length));
      if (r != null) return r;
      start = idx + 1;
    }
  };
  return revertSearch(pairs.length - 1, current);
}

// Fallback when reconstruction / diff fails: the old naive block dump (every line of
// replace_from counts as deleted, every line of replace_to as added).
function buildEditedFilesNaive(args, usedPath, fileLines) {
  let additions = 0, deletions = 0;
  const hunks = [];
  for (const edit of args.edits) {
    if (!edit || typeof edit.replace_from !== 'string' || typeof edit.replace_to !== 'string') continue;
    const oldLines = edit.replace_from.split('\n'), newLines = edit.replace_to.split('\n');
    additions += newLines.length; deletions += oldLines.length;
    let newStart = 0, oldStart = 0, before = [], after = [];
    if (fileLines) {
      const idx = fileLines.findIndex((_, i) => fileLines.slice(i, i + newLines.length).join('\n') === edit.replace_to);
      if (idx >= 0) {
        newStart = idx + 1;
        oldStart = idx + 1;
        before = fileLines.slice(Math.max(0, idx - EDIT_CTX), idx).map((text) => ({ t: 'ctx', text }));
        after = fileLines.slice(idx + newLines.length, idx + newLines.length + EDIT_CTX).map((text) => ({ t: 'ctx', text }));
      }
    }
    hunks.push({
      oldStart, newStart,
      lines: [...before, ...oldLines.map((text) => ({ t: 'del', text })), ...newLines.map((text) => ({ t: 'add', text })), ...after],
    });
  }
  if (additions + deletions === 0) return [];
  return [{ path: usedPath, additions, deletions, hunks: cappedHunks(hunks) }];
}

function buildEditedFiles(args, baseDir) {
  if (!args || typeof args.path !== 'string' || !args.path) return [];
  let current = null, usedPath = args.path;
  // Relative paths are relative to the session's working directory, not the bridge's cwd.
  // Record the resolved path that actually read, so the phone can show the full directory
  // instead of a bare filename when the tool got a relative path.
  for (const p of [...(baseDir ? [path.resolve(baseDir, args.path)] : []), args.path, path.resolve(args.path)]) {
    try { current = fs.readFileSync(p, 'utf8'); usedPath = p; break; } catch {}
  }
  if (current != null) current = current.replace(/\r\n?/g, '\n'); // CRLF files would never match replace_to
  const fileLines = current == null ? null : current.split('\n');
  if (Array.isArray(args.edits) && args.edits.length) {
    const before = fileLines ? reconstructBefore(current, args.edits) : null;
    const ops = before ? diffLines(before.split('\n'), fileLines) : null;
    if (ops) {
      const additions = ops.filter((op) => op.t === 'add').length;
      const deletions = ops.filter((op) => op.t === 'del').length;
      if (additions + deletions === 0) return [];
      return [{ path: usedPath, additions, deletions, hunks: cappedHunks(hunksFromOps(ops)) }];
    }
    return buildEditedFilesNaive(args, usedPath, fileLines);
  }
  if (typeof args.new_content === 'string') {
    const lines = args.new_content.split('\n');
    return [{ path: usedPath, additions: lines.length, deletions: 0, hunks: cappedHunks([{ oldStart: 0, newStart: 1, lines: lines.map((text) => ({ t: 'add', text })) }]) }];
  }
  return [];
}

// End-of-turn Edited files summary: one diff per file from its state before the turn's
// first edit to its state on disk now, reconstructed by reverting ALL of the turn's edits
// for that file in reverse. Summing the per-edit cards double-counts when edits overlap
// (the same block rewritten twice), which is why the phone said +129/-104 where the
// turn-level diff is +67/-42. Paths that cannot be reconstructed exactly (external
// changes since, or a whole-file replace_file) are skipped rather than guessed.
function buildTurnSummary(turnEdits, baseDir) {
  const groups = new Map(); // resolved path -> { usedPath, edits: [] }
  for (const args of turnEdits) {
    if (!args || typeof args.path !== 'string' || !args.path || !Array.isArray(args.edits) || !args.edits.length) continue;
    let usedPath = args.path;
    for (const p of [...(baseDir ? [path.resolve(baseDir, args.path)] : []), args.path, path.resolve(args.path)]) {
      try { fs.accessSync(p); usedPath = p; break; } catch {}
    }
    const key = path.resolve(usedPath);
    const g = groups.get(key) ?? { usedPath, edits: [] };
    g.edits.push(...args.edits);
    groups.set(key, g);
  }
  const files = [];
  for (const { usedPath, edits } of groups.values()) {
    let current = null;
    for (const p of [usedPath, path.resolve(usedPath)]) {
      try { current = fs.readFileSync(p, 'utf8'); break; } catch {}
    }
    if (current == null) continue;
    current = current.replace(/\r\n?/g, '\n');
    const before = reconstructBefore(current, edits);
    if (!before) continue;
    const ops = diffLines(before.split('\n'), current.split('\n'));
    if (!ops) continue;
    const additions = ops.filter((op) => op.t === 'add').length;
    const deletions = ops.filter((op) => op.t === 'del').length;
    if (additions + deletions === 0) continue;
    files.push({ path: usedPath, additions, deletions, hunks: cappedHunks(hunksFromOps(ops)) });
  }
  return files;
}

function contentText(result) {
  return ((result && result.content) || []).filter((c) => c && c.type === 'text').map((c) => c.text).join('\n');
}

// Partial JSON of a tool call that is still being written: show the interesting field as text.
function previewToolArgs(args) {
  const field = (name) => {
    const m = args.match(new RegExp(`"${name}"\\s*:\\s*"((?:\\\\.|[^"\\\\])*)`));
    if (!m) return null;
    return m[1].replace(/\\(u[0-9a-fA-F]{4}|.)/g, (x, c) =>
      (c[0] === 'u' && c.length === 5 ? String.fromCharCode(parseInt(c.slice(1), 16)) : c === 'n' ? '\n' : c === 't' ? '\t' : c === 'r' ? '' : c));
  };
  const body = ['command', 'content', 'new_text', 'newText', 'text', 'code', 'script'].map(field).find((v) => v !== null);
  const where = ['path', 'file_path', 'url', 'query'].map(field).find((v) => v !== null);
  const text = body !== undefined ? (where ? `${where}\n${body}` : body) : where !== undefined ? where : args;
  return text.length > 3000 ? text.slice(-3000) : text;
}

function toolResultText(result) {
  const text = contentText(result);
  return text.length > 4000 ? `${text.slice(0, 4000)}\n… (${text.length - 4000} more characters)` : text;
}

// Tool-call args for the phone's Request tab. Kept valid JSON even for huge payloads:
// when the whole object exceeds 8000 chars, long strings are clipped inside the string
// (noting how much was cut) and re-serialized, stepping the cap down until it fits.
// The old raw slice at 8000 produced invalid JSON the phone could not pretty-print.
function clipArgsValue(v, cap, depth) {
  if (typeof v === 'string') return v.length > cap ? `${v.slice(0, cap)}… (+${v.length - cap} chars)` : v;
  if (Array.isArray(v)) {
    if (depth >= 6) return '[…]';
    const lim = 24;
    const arr = v.slice(0, lim).map((x) => clipArgsValue(x, cap, depth + 1));
    if (v.length > lim) arr.push(`… (+${v.length - lim} items)`);
    return arr;
  }
  if (v && typeof v === 'object') {
    if (depth >= 6) return '{…}';
    const out = {};
    for (const k of Object.keys(v)) out[k] = clipArgsValue(v[k], cap, depth + 1);
    return out;
  }
  return v;
}

function argsToJson(args) {
  const a = args ?? {};
  try {
    const full = JSON.stringify(a);
    if (full.length <= 8000) return full;
  } catch { return ''; }
  for (const cap of [4000, 1000, 250, 60]) {
    try {
      const j = JSON.stringify(clipArgsValue(a, cap, 0));
      if (j.length <= 8000) return j;
    } catch {}
  }
  return JSON.stringify({ truncated: true });
}

// Driver records that carry chat content (not lifecycle or errors).
const BIONIC_SYNC_RECORDS = new Set(['message_update', 'tool_execution_start', 'tool_execution_update', 'tool_execution_end', 'user_message', 'history_loaded', 'attachment']);

// Turns pi's RPC event stream into transcript events.
function piRecordHandler(s, p) {
  p.stream = { kind: null, text: '', ts: 0 };
  p.asks = new Map();
  p.progress = new Map();
  p.editArgs = new Map(); // toolCallId -> edit tool args, for the Edited files diff on end
  p.turnEdits = []; // edit args of the current turn, for the end-of-turn summary diff
  // Live tool output (cumulative, stdout and stderr) goes to viewers only; the final result is stored.
  const sendProgress = () => {
    p.progressTimer = null;
    for (const [toolId, text] of p.progress) broadcastProgress(s, toolId, text);
    p.progress.clear();
  };
  const streamFlush = () => {
    clearTimeout(p.streamTimer);
    p.streamTimer = null;
    if (p.stream.text) pushEvent(s, { kind: p.stream.kind, text: p.stream.text, ...(p.stream.ts ? { ts: p.stream.ts } : {}) });
    p.stream = { kind: null, text: '', ts: 0 };
  };
  const streamAppend = (kind, delta, ts) => {
    if (!delta) return;
    if (p.stream.kind !== kind) streamFlush();
    p.stream.kind = kind;
    p.stream.text += delta;
    // Last delta wins: one replayed block can merge several Bionic entries, and its stamp should be
    // the newest one's time (that is also the point a restarted driver resumes catch-up from).
    if (Number.isFinite(ts) && ts > 0) p.stream.ts = ts;
    if (!p.streamTimer) p.streamTimer = setTimeout(streamFlush, FLUSH_MS);
  };
  p.streamFlush = streamFlush;
  // A message undo (revert-message) that hits a live turn: the rollback cancels that turn, and
  // whatever it still emits (buffered deltas, tool ends, the cancelled model call's error) belongs
  // to messages that were just removed. Mute the driver's records until the run settles; a timer
  // unmutes too, so a driver that dies mid-revert cannot leave the session deaf.
  p.reverting = false;
  p.beginRevert = () => {
    p.reverting = true;
    clearTimeout(p.revertUnmuteTimer);
    p.revertUnmuteTimer = setTimeout(() => { p.reverting = false; }, 8000);
    clearTimeout(p.streamTimer);
    p.streamTimer = null;
    p.stream = { kind: null, text: '', ts: 0 };
    p.progress.clear();
    p.editArgs.clear();
    p.turnEdits = [];
  };

  // What pi is doing right now, so the phone never shows a bare "Working…": waiting on the model,
  // thinking, writing, preparing a tool call (arguments stream in), running a tool, retrying.
  const calls = new Map();
  let activityTimer = null;
  const setActivity = (phase, label) => {
    if (s.activity && s.activity.phase === phase && s.activity.label === label) return;
    s.activity = phase ? { phase, label, chars: 0, since: Date.now() } : null;
    clearTimeout(activityTimer);
    activityTimer = null;
    broadcastActivity(s);
  };
  const addChars = (n) => {
    if (!s.activity) return;
    s.activity.chars += n;
    if (!activityTimer) activityTimer = setTimeout(() => { activityTimer = null; broadcastActivity(s); }, 1000);
  };
  const waitingLabel = () => `Waiting for ${s.model || 'the model'}`;
  return (o) => {
    // A bionic undo that cancelled a live turn: drop the dead turn's leftovers (see beginRevert)
    // until its settle arrives, so they cannot land in the chat that was just truncated. A new
    // run starting (agent_start) or the driver answering (response) always goes through.
    if (p.reverting && o.type !== 'agent_settled' && o.type !== 'agent_start' && o.type !== 'response') return;
    // How far this Bionic chat is in the transcript: where a restarted driver catches up from.
    if (s.harness === 'bionic' && BIONIC_SYNC_RECORDS.has(o.type)) s.bionicSyncedAt = Date.now();
    switch (o.type) {
      case 'agent_start':
        // A fresh run means any pending revert's turn is already gone: never mute a live turn.
        p.reverting = false;
        clearTimeout(p.revertUnmuteTimer);
        p.turnEdits = [];
        // A new turn with no open question means any earlier question was settled elsewhere: stop "waiting".
        if (s.state !== 'waiting' || !p.asks.size) setState(s, 'running');
        setActivity('waiting', waitingLabel());
        return;
      case 'turn_start':
        setActivity('waiting', waitingLabel());
        return;
      // From bionic-driver: chat history being replayed, and messages typed in the Bionic app.
      case 'attachment':
        // A picture the model attached to this Bionic chat (bionic-driver saw its stateChange entry):
        // remember id -> file hash so GET /attached can find the bytes in Bionic's file store.
        if (typeof o.id === 'string' && o.id && typeof o.fileSha256Base64 === 'string' && o.fileSha256Base64) {
          (s.attachments ??= {})[o.id] = { fileName: String(o.fileName || ''), fileSha256Base64: o.fileSha256Base64, fileSizeBytes: Number(o.fileSizeBytes) || 0 };
        }
        return;
      case 'viewed_image': {
        // A file the Bionic agent just viewed with view_images: remember its real path so GET /file
        // can serve it to the phone for the lifted ![name](path) line. /file stays scope-limited for
        // everything else; only paths a driver reported for this session get through.
        if (typeof o.path === 'string' && o.path) {
          const resolved = path.resolve(stripDimensionSuffix(o.path));
          let real = resolved;
          try { real = realpath(resolved); } catch {}
          if (!(s.viewedPaths instanceof Set)) s.viewedPaths = new Set(); // a persisted [] must not survive as an Array
          s.viewedPaths.add(real);
        }
        return;
      }
      case 'side_chat': {
        // A side chat branched off an entry in this chat. Adopt it as a bridge session (attach
        // mode, like bionic-side-chat) and show a tappable card under the parent message.
        const sideChatId = String(o.sideChatId || '');
        if (!sideChatId) return;
        let ns = [...sessions.values()].find((x) => { const b = resolveBionicSession(x); return b && b.sessionId === sideChatId; });
        if (!ns) {
          try { ns = createBionicSession(null, { project: s.bionicProject, session: sideChatId, title: String(o.title || 'Side chat') }, 'attach'); }
          catch { return; }
        }
        // A restarted driver sweeps every forkPoint in the history; a card the transcript already
        // has (matched by the side chat's bridge session) must not be pushed a second time.
        if (s.events.some((ev) => ev.kind === 'sidechat' && ev.sideChat === ns.id)) return;
        pushEvent(s, { kind: 'sidechat', text: String(o.title || 'Side chat'), sideChat: ns.id, ...(o.entryId ? { entryId: String(o.entryId) } : {}), ts: o.ts });
        return;
      }
      case 'user_message': p.turnEdits = []; streamFlush(); pushEvent(s, { kind: 'user', text: String(o.text ?? ''), ...(o.entryId ? { entryId: String(o.entryId) } : {}), ts: o.ts }); return;
      case 'user_entry': {
        // A message the phone itself sent: the bridge already pushed it as a user event (sendToSession),
        // and the driver suppresses its echo. Pin the Bionic entry id onto the matching user event, so a
        // later revert can target it exactly. A message that was queued while the chat ran has now really
        // been delivered: clear its queued flag and push the updated event so the phone drops the
        // "queued · runs when the current turn finishes" note (it used to stay forever).
        const eid = String(o.entryId ?? '');
        if (!eid) return;
        const want = String(o.text ?? '').replace(/\s+/g, ' ').trim();
        let match = -1;
        if (want) {
          // Oldest matching unmatched event first: queued messages are delivered in FIFO order.
          for (let i = 0; i < s.events.length; i++) {
            const ev = s.events[i];
            if (ev.kind !== 'user' || ev.entryId) continue;
            const t = String(ev.text ?? '').replace(/\s+/g, ' ').trim();
            if (t === want || (t && want.startsWith(t))) { match = i; break; }
          }
        }
        if (match < 0) {
          for (let i = s.events.length - 1; i >= 0; i--) {
            const ev = s.events[i];
            if (ev.kind === 'user' && !ev.entryId) { match = i; break; }
          }
        }
        if (match < 0) return;
        const ev = s.events[match];
        ev.entryId = eid;
        if (ev.queued) ev.queued = false;
        broadcastEventUpdate(s, ev);
        scheduleSave();
        markTranscript(s);
        return;
      }
      case 'note': streamFlush(); pushEvent(s, { kind: 'status', text: String(o.text ?? '') }); return;
      case 'bionic_gone': {
        // The driver's Bionic chat was deleted in the app (it stops polling it and reports once). Drop
        // the dead binding here too, so nothing keeps resolving this session to the dead chat and a
        // respawned driver starts clean: the next message then creates a new Bionic chat instead of
        // re-attaching to the dead one (which used to loop "not found" forever). The phone transcript
        // stays; an attach session becomes create-in, since there is nothing left to attach to.
        const dead = String(o.sessionId || '');
        if (dead) dropBionicSessionInMap(s.id, dead);
        if (s.bionicMode === 'attach') { s.bionicMode = 'create-in'; s.bionicSession = ''; }
        broadcastSessions();
        scheduleSave();
        return;
      }
      case 'history_loaded': {
        // a restarted driver must not replay again. Flush the last replay batch first and tell the
        // phone the flag flipped: the Chats overview keeps its top loading bar up until this flag
        // says the Bionic history is really in the transcript, not just the attach note. Only an
        // attach session reports the flag to the phone (summary()), so only it needs the broadcast.
        streamFlush();
        const first = !s.bionicReplayed;
        s.bionicReplayed = true;
        if (first) broadcastSessions();
        scheduleSave(); maybeSummarize(s);
        return;
      }
      case 'session_name': { // Bionic's name for the chat (first name, or a rename in the Bionic app): every bridge session on that chat follows
        const name = String(o.name ?? '').trim().slice(0, 120);
        if (!name) return;
        if (s.harness !== 'bionic') return;
        // A newer driver names the chat; an older one does not, so look it up from this session.
        const b = typeof o.project === 'string' && o.project && typeof o.sessionId === 'string' && o.sessionId
          ? { project: o.project, sessionId: o.sessionId } : resolveBionicSession(s);
        if (b) applyBionicName(b.project, b.sessionId, name, [s]);
        else if (s.title !== name) { s.title = name; broadcastSessions(); scheduleSave(); markTranscript(s); }
        return;
      }
      case 'agent_settled': {
        // A settle after an undo's rollback: the bridge already showed "Message undone", the
        // cancelled turn's summary is dropped, and no "Interrupted" note is added on top.
        const reverted = p.reverting || o.reverted === true;
        p.reverting = false;
        clearTimeout(p.revertUnmuteTimer);
        setActivity(null);
        calls.clear();
        streamFlush();
        // End-of-turn Edited files summary: a single start-of-turn -> now diff per file,
        // so overlapping rewrites count once (see buildTurnSummary).
        if (p.turnEdits.length && !reverted) {
          const summaryFiles = buildTurnSummary(p.turnEdits, s.cwd);
          if (summaryFiles.length) pushEvent(s, { kind: 'turnsummary', files: summaryFiles, ts: o.ts });
        }
        p.turnEdits = [];
        if (o.aborted && !o.reverted && !reverted) pushEvent(s, { kind: 'status', text: 'Interrupted' });
        p.asks.clear();
        setState(s, 'idle');
        if (p.afterAbort) {
          const next = p.afterAbort;
          p.afterAbort = null;
          rpcWrite(p, { type: 'prompt', ...next });
          setState(s, 'running');
        } else if (p.restartWhenIdle) quietKill(p);
        maybeSummarize(s);
        return; }
      case 'message_update': {
        const e = o.assistantMessageEvent || {};
        if (e.type === 'text_delta') {
          setActivity('writing', 'Writing');
          addChars((e.delta || '').length);
          streamAppend('text', e.delta, o.ts);
        } else if (e.type === 'thinking_delta') {
          setActivity('thinking', 'Thinking');
          addChars((e.delta || '').length);
          streamAppend('think', e.delta, o.ts);
        } else if (e.type === 'toolcall_start') {
          streamFlush();
          calls.set(e.contentIndex, { id: e.id, name: e.toolName, args: '' });
          setActivity('calling', `Preparing ${e.toolName}`);
          pushEvent(s, { kind: 'tool', toolId: e.id, tool: e.toolName, text: '', preparing: true, ts: o.ts });
        } else if (e.type === 'toolcall_delta') {
          const call = calls.get(e.contentIndex);
          if (!call || !e.delta) return;
          call.args += e.delta;
          addChars(e.delta.length);
          p.progress.set(call.id, previewToolArgs(call.args));
          if (!p.progressTimer) p.progressTimer = setTimeout(sendProgress, 250);
        }
        return;
      }
      case 'message_end': {
        const m = o.message || {};
        if (m.role === 'assistant' && m.stopReason === 'error') {
          streamFlush();
          pushEvent(s, { kind: 'err', text: `Model error: ${m.errorMessage || 'unknown error'}\n` });
        }
        return;
      }
      case 'tool_execution_start':
        if (EDIT_TOOLS.has(o.toolName) && o.args) p.editArgs.set(o.toolCallId, o.args);
        if (!o.parentToolCallId) { p.lastTool = o.toolName; p.openTool = { id: o.toolCallId, name: o.toolName }; setActivity('running', `Running ${o.toolName}`); }
        streamFlush();
        // Full args as JSON for the phone's Request tab (shell commands); clipped as valid
        // JSON (argsToJson) so a huge script argument neither bloats replays nor breaks pretty-print.
        const argsJson = argsToJson(o.args);
        pushEvent(s, { kind: 'tool', toolId: o.toolCallId, tool: o.toolName, text: toolSummary(o.args), args: argsJson, parent: o.parentToolCallId || undefined, ts: o.ts });
        // The arguments preview streamed while the call was written is not output: clear it, so the card
        // says "Running… no output yet" until real output (tool_execution_update) arrives.
        p.progress.delete(o.toolCallId);
        broadcastProgress(s, o.toolCallId, '');
        return;
      case 'tool_execution_update': {
        const text = contentText(o.partialResult);
        p.progress.set(o.toolCallId, text.length > 3000 ? text.slice(-3000) : text);
        if (!p.progressTimer) p.progressTimer = setTimeout(sendProgress, 250);
        return;
      }
      case 'tool_execution_end':
        if (!o.parentToolCallId) setActivity('waiting', waitingLabel());
        if (p.openTool && p.openTool.id === o.toolCallId) p.openTool = null;
        p.progress.delete(o.toolCallId);
        streamFlush();
        pushEvent(s, { kind: 'toolres', toolId: o.toolCallId, tool: o.toolName, isError: !!o.isError, durationMs: o.durationMs || 0, text: toolResultText(o.result), ts: o.ts });
        const editArgs = p.editArgs.get(o.toolCallId);
        p.editArgs.delete(o.toolCallId);
        if (editArgs && !o.isError) {
          const files = buildEditedFiles(editArgs, s.cwd);
          if (files.length) pushEvent(s, { kind: 'edited', files, ts: o.ts });
          if (Array.isArray(editArgs.edits) && editArgs.edits.length) p.turnEdits.push(editArgs);
        }
        return;
      case 'auto_retry_start':
        setActivity('retry', `Retrying (${o.attempt}/${o.maxAttempts})`);
        pushEvent(s, { kind: 'status', text: `Retrying (${o.attempt}/${o.maxAttempts}): ${o.errorMessage || ''}` });
        return;
      case 'compaction_start':
        streamFlush();
        setActivity('compacting', 'Compacting the conversation');
        pushEvent(s, { kind: 'status', text: 'Compacting the conversation…' });
        return;
      case 'compaction_end':
        // Bionic's compaction finished (the redirect entry after the compaction sub-session):
        // say so, manual /compact and automatic alike. The run itself settles on its own.
        streamFlush();
        setActivity(null);
        pushEvent(s, { kind: 'status', text: 'Compacted — older context was summarized' });
        return;
      case 'extension_ui_request':
        if (['select', 'confirm', 'input', 'editor'].includes(o.method)) {
          streamFlush();
          p.asks.set(o.id, o.method);
          // A restarted driver re-emits a still-live elicitation with the same askId. The persisted
          // transcript already has it pending: re-register it above, but do not push a second ask
          // event (the phone would dock a duplicate panel that no answer event ever settles).
          const lastForAsk = [...s.events].reverse().find((e) => e.askId === o.id && (e.kind === 'ask' || e.kind === 'answer'));
          if (!lastForAsk || lastForAsk.kind !== 'ask') {
            pushEvent(s, {
              kind: 'ask', askId: o.id, method: o.method, text: o.title || '', message: o.message || '',
              options: Array.isArray(o.options) ? o.options : [], placeholder: o.placeholder || o.prefill || '',
              ...(Array.isArray(o.optionFreeForm) && o.optionFreeForm.some((x) => x) ? { optionFreeForm: o.optionFreeForm.map(String) } : {}),
            });
          }
          setState(s, 'waiting');
        } else if (o.method === 'notify' && o.message) {
          const rv = /^\[review:(start|ok|concern|error)\]\s*([\s\S]*)$/.exec(o.message);
          if (!rv) pushEvent(s, { kind: 'status', text: o.message });
          else if (rv[1] === 'start') setActivity('reviewing', `Reviewer checking ${rv[2]}`);
          else {
            pushEvent(s, { kind: 'review', verdict: rv[1], text: rv[2] });
            setActivity('running', `Running ${p.lastTool || 'tool'}`);
          }
        }
        return;
      case 'ask_resolved': { // bionic-driver: a question was answered outside the bridge (guard or Bionic app)
        p.asks.delete(o.askId);
        // Settle the transcript ask too: without an answer event it reads as still waiting, and the
        // phone keeps the approval panel docked above an already-answered question.
        const askIdx = [...s.events].reverse().findIndex((e) => e.kind === 'ask' && e.askId === o.askId);
        if (askIdx >= 0 && !s.events.slice(s.events.length - askIdx).some((e) => e.kind === 'answer' && e.askId === o.askId)) {
          pushEvent(s, { kind: 'answer', askId: o.askId, text: 'Answered in Bionic app' });
        }
        if (!p.asks.size && s.state === 'waiting') setState(s, 'running');
        return; }
      case 'extension_error':
        pushEvent(s, { kind: 'err', text: `${p.harness && p.harness.id === 'bionic' ? 'Bionic' : 'Extension error'} (${o.event}): ${o.error}\n` });
        // A model-call failure is terminal for the turn: Bionic may park the run in 'errored' without
        // ever sending agent_settled, leaving the phone spinning forever. The driver's errored-state
        // settle is the normal path; this ends the run locally if that state never arrives.
        if (o.event === 'model' && !p.asks.size && (s.state === 'running' || s.state === 'waiting')) {
          setActivity(null);
          setState(s, 'idle');
        }
        return;
      case 'response':
        // A revert the driver could not perform did not cancel the turn: unmute it right away.
        if (o.command === 'revert-message' && o.success === false && p.reverting) { p.reverting = false; clearTimeout(p.revertUnmuteTimer); }
        // bionic-driver errors already say what happened and what to do; the others are prefixed with the harness name.
        if (o.success === false) {
          const hname = p.harness ? (p.harness.name || p.harness.id) : 'pi';
          pushEvent(s, { kind: 'err', text: p.harness && p.harness.id === 'bionic' ? `${o.error || 'Bionic reported an unknown error'}\n` : `${hname} rejected ${o.command}: ${o.error || 'unknown error'}\n` });
        }
        return;
      default:
    }
  };
}

function answerAsk(s, askId, msg) {
  const p = procs.get(s.id);
  if (!p || !p.asks || !p.asks.has(askId)) {
    // The ask died (answered elsewhere, driver restarted): settle the transcript so phones drop
    // their panel instead of showing a dead question forever, then report it.
    const lastForAsk = [...s.events].reverse().find((e) => e.askId === askId && (e.kind === 'ask' || e.kind === 'answer'));
    if (lastForAsk && lastForAsk.kind === 'ask') pushEvent(s, { kind: 'answer', askId, text: 'No longer waiting for an answer' });
    throw new Error('That question is no longer waiting for an answer');
  }
  const method = p.asks.get(askId);
  p.asks.delete(askId);
  const resp = { type: 'extension_ui_response', id: askId };
  let shown;
  if (msg.cancelled) { resp.cancelled = true; shown = 'Cancelled'; }
  else if (method === 'confirm') { resp.confirmed = !!msg.confirmed; shown = msg.confirmed ? 'Yes' : 'No'; }
  else {
    resp.value = String(msg.value ?? '');
    // An option that takes free-form text (e.g. /code-review's branchVsBase base ref): the phone
    // sends the option as value and the typed text as freeForm; the driver turns it into the
    // module's doc answer (empty = the module's own default).
    if (msg.freeForm != null) resp.freeForm = String(msg.freeForm);
    shown = msg.freeForm != null && String(msg.freeForm) ? `${resp.value}: ${msg.freeForm}` : resp.value;
  }
  rpcWrite(p, resp);
  pushEvent(s, { kind: 'answer', askId, text: shown });
  if (!p.asks.size && s.state === 'waiting') setState(s, 'running');
}

// ---------------------------------------------------------------- native OpenCode (OpenCode 2.x server API)
//
// OpenCode 2.x (`opencode serve`, package @opencode/cli or the CLI bundled with the OpenCode desktop app) speaks
// an HTTP API plus an SSE event stream (/api/event). The bridge runs one private server per bridge session as a
// child process, with its own XDG data folder (<config dir>/opencode/sessions/<id>) and an inline config
// (OPENCODE_CONFIG_CONTENT): the provider picked on the phone as an OpenAI-compatible provider, the chosen
// model (with low/medium/high reasoning variants), and the permission rules for ask/auto. The result matches
// pi/bionic: live thinking and text, tool cards with output and edited files, approval cards
// (permission.asked), question cards (form.created), stop, queue, model/effort switching and undo. The server
// is stopped after a couple of idle minutes and restarted on the next message (same OpenCode session id; its
// history lives in that chat's data folder).

const OC_ROOT = path.join(path.dirname(configPath), 'opencode');
const OC_IDLE_KILL_MS = Math.max(30000, Number(config.opencodeIdleKillMs) || 120000);
const OC_START_TIMEOUT_MS = 25000;
const OC_REVIEW_TIMEOUT_MS = 45000;
const OC_READ_ONLY_TOOLS = new Set(['read', 'glob', 'grep', 'question', 'skill', 'todowrite']);
const OC_SIDECARS_FILE = path.join(OC_ROOT, 'sidecars.json');
const ocSidecarsRuntime = new Map(); // pid -> { pid, sessionId, at }

function ocSessionDir(id) { return path.join(OC_ROOT, 'sessions', String(id)); }

function ocCap(text, max) {
  const t = String(text ?? '');
  return t.length > max ? `${t.slice(0, max)}\n… (${t.length - max} more characters)` : t;
}

// OpenCode model reference for the session's chosen provider/model, plus the effort level as model variant.
function ocModelRef(s) {
  const variant = OC_EFFORTS.includes(s.thinking) ? s.thinking : '';
  return { id: s.model, providerID: s.provider, ...(variant ? { variant } : {}) };
}

// OPENCODE_CONFIG_CONTENT for the sidecar: the phone's provider declared as an OpenAI-compatible OpenCode
// provider with just the chosen model, and the permission rules that make ask mode ask the phone.
function ocConfig(s) {
  const prov = providerInfo(s.provider) || providerInfo(LMSTUDIO);
  const permissions = s.permissions === 'auto'
    ? [{ action: '*', resource: '*', effect: 'allow' }]
    : [
      ...['read', 'glob', 'grep', 'question', 'skill', 'todowrite'].map((action) => ({ action, resource: '*', effect: 'allow' })),
      ...['edit', 'shell', 'webfetch', 'websearch', 'subagent', 'external_directory'].map((action) => ({ action, resource: '*', effect: 'ask' })),
    ];
  return {
    providers: {
      [prov.id]: {
        name: prov.label,
        env: ['HARNESS_REMOTE_OC_KEY'],
        package: '@opencode/ai/providers/openai-compatible',
        settings: { baseURL: prov.v1, apiKey: prov.key },
        models: {
          [s.model]: {
            name: s.model,
            capabilities: { tools: true, input: ['text', 'image'], output: ['text'], reasoning: { supported: true, effort: [...OC_EFFORTS] } },
          },
        },
      },
    },
    permissions,
  };
}

function ocSaveSidecars() {
  try {
    fs.mkdirSync(OC_ROOT, { recursive: true });
    const data = {};
    for (const [pid, rec] of ocSidecarsRuntime) data[pid] = rec;
    saveJson(OC_SIDECARS_FILE, data);
  } catch {}
}

// Sidecar servers left behind by a previous bridge process (restart-bridge stops the bridge, not its children).
function ocPruneOrphans() {
  let data;
  try { data = JSON.parse(fs.readFileSync(OC_SIDECARS_FILE, 'utf8')); } catch { return; }
  const pids = Object.keys(data || {}).map(Number).filter((n) => Number.isFinite(n) && n > 0);
  if (!pids.length) return;
  let killed = 0;
  for (const pid of pids) {
    try {
      // Only kill it when the process is really an opencode server: a stale pid may belong to anything.
      let name = '';
      if (IS_WIN) {
        const out = execFileSync('tasklist', ['/FI', `PID eq ${pid}`, '/NH', '/FO', 'CSV'], { timeout: 8000, windowsHide: true, encoding: 'utf8' });
        const m = /^"([^"]+)"/.exec(String(out).trim());
        name = m ? m[1].toLowerCase() : '';
      } else {
        try { name = String(execFileSync('ps', ['-p', String(pid), '-o', 'comm='], { timeout: 5000, encoding: 'utf8' })).trim().toLowerCase(); } catch {}
      }
      if (!name.includes('opencode')) continue;
      if (IS_WIN) execFileSync('taskkill', ['/pid', String(pid), '/T', '/F'], { timeout: 8000, windowsHide: true, stdio: 'ignore' });
      else process.kill(pid, 'SIGTERM');
      killed++;
    } catch {}
  }
  try { fs.unlinkSync(OC_SIDECARS_FILE); } catch {}
  if (killed) console.log(`OpenCode: stopped ${killed} leftover server${killed === 1 ? '' : 's'} from the previous bridge run`);
}

async function ocFetch(p, method, apiPath, body, timeoutMs = 20000) {
  const oc = p.oc;
  const r = await fetch(oc.base + apiPath, {
    method,
    headers: { authorization: oc.auth, 'content-type': 'application/json', 'x-opencode-directory': oc.cwd },
    ...(body !== undefined ? { body: JSON.stringify(body) } : {}),
    signal: AbortSignal.timeout(timeoutMs),
  });
  const text = await r.text();
  let data = null;
  try { data = text ? JSON.parse(text) : null; } catch { data = text; }
  if (!r.ok) {
    const detail = data && typeof data === 'object' ? (data.message || data._tag || JSON.stringify(data)) : text;
    const err = new Error(String(detail || `HTTP ${r.status}`).slice(0, 400));
    err.status = r.status;
    throw err;
  }
  return data;
}

function ocError(p, e, prefix) {
  const s = p.oc && p.oc.sess;
  const msg = (e && e.message) || String(e);
  console.error(`${prefix}: ${(e && e.stack) || e}`);
  if (s && sessions.has(s.id)) pushEvent(s, { kind: 'err', text: `${prefix}: ${msg}\n` });
}

function ocSetActivity(s, phase, label) {
  if (s.activity && s.activity.phase === phase && s.activity.label === label) return;
  s.activity = phase ? { phase, label, chars: 0, since: Date.now() } : null;
  broadcastActivity(s);
}

function ocFlushStream(s, p) {
  const oc = p.oc;
  clearTimeout(oc.streamTimer);
  oc.streamTimer = null;
  const st = oc.stream;
  if (st && st.text && st.kind) pushEvent(s, { kind: st.kind, text: st.text });
  oc.stream = { kind: null, text: '', key: '' };
}

function ocAppendStream(s, p, kind, delta, msgId, ordinal) {
  if (!delta) return;
  const oc = p.oc;
  const key = `${kind}:${msgId}:${ordinal}`;
  if (oc.stream.kind !== kind || oc.stream.key !== key) ocFlushStream(s, p);
  oc.stream.kind = kind;
  oc.stream.key = key;
  oc.stream.text += delta;
  oc.acc.set(key, (oc.acc.get(key) || '') + delta);
  if (!oc.streamTimer) oc.streamTimer = setTimeout(() => { oc.streamTimer = null; ocFlushStream(s, p); }, FLUSH_MS);
}

// A block ended with its full text: emit whatever the deltas did not already cover (one clean copy only).
function ocEndedStream(s, p, kind, msgId, ordinal, full) {
  const oc = p.oc;
  const text = String(full ?? '');
  const key = `${kind}:${msgId}:${ordinal}`;
  const emitted = oc.acc.get(key) || '';
  if (text && !(emitted && text.startsWith(emitted))) {
    // No deltas for this block (a provider that does not stream): emit the full text once.
    if (!emitted) ocAppendStream(s, p, kind, text, msgId, ordinal);
  } else if (text && text.length > emitted.length) {
    ocAppendStream(s, p, kind, text.slice(emitted.length), msgId, ordinal);
  }
  if (oc.stream.kind === kind) ocFlushStream(s, p);
}

function ocToolText(d) {
  const parts = Array.isArray(d && d.content) ? d.content : [];
  const text = parts.map((c) => (c && typeof c.text === 'string' ? c.text : '')).filter(Boolean).join('\n');
  return ocCap(text, 4000);
}

// Turn OpenCode's edit metadata (unified diffs per file) into the phone's Edited files card data.
function ocEditedFiles(meta) {
  const files = Array.isArray(meta && meta.files) ? meta.files : [];
  const out = [];
  for (const f of files) {
    if (!f || typeof f !== 'object' || typeof f.patch !== 'string') continue;
    const hunks = [];
    let cur = null;
    for (const raw of f.patch.split(/\r?\n/)) {
      const h = /^@@ -(\d+)(?:,\d+)? \+(\d+)(?:,\d+)? @@/.exec(raw);
      if (h) { cur = { oldStart: Number(h[1]), newStart: Number(h[2]), lines: [] }; hunks.push(cur); continue; }
      if (!cur) continue; // file headers (Index:, ===, ---, +++) come before the first hunk
      if (raw.startsWith('+')) cur.lines.push({ t: 'add', text: raw.slice(1) });
      else if (raw.startsWith('-')) cur.lines.push({ t: 'del', text: raw.slice(1) });
      else if (raw.startsWith(' ')) cur.lines.push({ t: 'eq', text: raw.slice(1) });
    }
    const additions = Number.isFinite(Number(f.additions)) ? Number(f.additions) : hunks.reduce((n, h) => n + h.lines.filter((l) => l.t === 'add').length, 0);
    const deletions = Number.isFinite(Number(f.deletions)) ? Number(f.deletions) : hunks.reduce((n, h) => n + h.lines.filter((l) => l.t === 'del').length, 0);
    if (!hunks.length && !additions && !deletions) continue;
    out.push({ path: String(f.file || f.path || 'file'), additions, deletions, hunks });
  }
  return out;
}

// Reviewer for OpenCode tool calls: the same cautious second opinion pi gets, asked of the configured reviewer
// model before an approval card is shown. It can only add a warning to the card (OpenCode itself decides what
// needs a permission); a failed reviewer never blocks.
async function ocReview(s, p, toolName, input) {
  if (!s.review || OC_READ_ONLY_TOOLS.has(toolName)) return null;
  const info = providerInfo(s.reviewProvider || s.provider) || providerInfo(s.provider);
  const model = s.reviewModel || s.model;
  if (!info || !model) return null;
  const lastUser = [...s.events].reverse().find((e) => e.kind === 'user');
  const request = String((lastUser && lastUser.text) || '').slice(-2000);
  const shell = IS_WIN ? 'Git Bash on Windows' : 'bash';
  const system = 'You review tool calls from a coding agent BEFORE they run on the user\'s own computer. Look for real mistakes: ' +
    'paths that do not match what the user asked for; deleting, moving or overwriting more than intended; shell pitfalls ' +
    '(PowerShell automatic variables such as $home, $input, $args, $host, $error that cannot or should not be assigned; ' +
    'variables that may be empty; missing quotes around paths with spaces; scripts that keep going after an error before a destructive step); ' +
    'installing or uninstalling the wrong thing; changes outside the project folder that the user did not ask for. ' +
    'Ignore style. Reply with ONLY a JSON object: {"verdict":"ok"|"concern","reason":"one short sentence"}. ' +
    'Use "concern" only for problems that could cause damage or clearly do the wrong thing.';
  const callText = (toolName === 'write' || toolName === 'edit') && input && typeof input.path === 'string'
    ? input.path + '\n' + String(input.content ?? input.newString ?? JSON.stringify(input)).slice(0, 4000)
    : toolSummary(input);
  const user = `User's request:\n${request || '(unknown)'}\n\nWorking folder: ${s.cwd}\nShell: ${shell}\nTool: ${toolName}\n\nTool call:\n${String(callText).slice(0, 6000)}`;
  try {
    const res = await fetch(`${info.v1}/chat/completions`, {
      method: 'POST',
      headers: { 'content-type': 'application/json', authorization: 'Bearer ' + info.key },
      body: JSON.stringify({ model, temperature: 0, max_tokens: 2000, stream: false, messages: [{ role: 'system', content: system }, { role: 'user', content: user }] }),
      signal: AbortSignal.timeout(OC_REVIEW_TIMEOUT_MS),
    });
    if (!res.ok) return { verdict: 'error', reason: `Reviewer request failed (HTTP ${res.status})` };
    const j = await res.json();
    const text = String((j.choices && j.choices[0] && j.choices[0].message && j.choices[0].message.content) || '')
      .replace(/<think>[\s\S]*?<\/think>/gi, '').replace(/^[\s\S]*<\/think>/i, '');
    const m = text.match(/\{[^{}]*"verdict"[^{}]*\}/);
    if (!m) return { verdict: 'error', reason: 'Reviewer gave no verdict' };
    const v = JSON.parse(m[0]);
    return { verdict: v.verdict === 'concern' ? 'concern' : 'ok', reason: String(v.reason || '').trim().slice(0, 400) };
  } catch (e) {
    const timedOut = e && (e.name === 'TimeoutError' || e.name === 'AbortError');
    return { verdict: 'error', reason: 'Reviewer unavailable: ' + (timedOut ? 'timed out' : (e && e.message) || e) };
  }
}

function ocPermissionText(d) {
  const action = String(d.action || 'tool');
  const resources = Array.isArray(d.resources) ? d.resources.map(String) : [];
  const meta = d.metadata && typeof d.metadata === 'object' ? d.metadata : {};
  let heading;
  let detail = resources.join('\n');
  if (action === 'shell') { heading = 'Run this command?'; detail = resources.join('\n') || String(meta.command || ''); }
  else if (action === 'edit') { heading = 'Apply these file changes?'; detail = resources.join(', ') || (Array.isArray(meta.files) ? meta.files.map((f) => String((f && f.file) || '')).filter(Boolean).join(', ') : ''); }
  else if (action === 'external_directory') heading = '⚠ Access a folder outside the project?';
  else if (action === 'webfetch') heading = 'Open this URL?';
  else if (action === 'websearch') heading = 'Search the web?';
  else if (action === 'subagent') heading = 'Run a subagent?';
  else heading = `Allow OpenCode to ${action}?`;
  const extra = [];
  if (meta.command && !detail.includes(String(meta.command))) extra.push(String(meta.command));
  if (meta.filepath) extra.push(String(meta.filepath));
  if (Array.isArray(meta.files)) for (const f of meta.files) if (f && typeof f.patch === 'string' && f.patch) extra.push(ocCap(f.patch, 2500));
  if (d.message) extra.push(String(d.message));
  return { text: [heading, detail].filter(Boolean).join('\n'), message: extra.join('\n\n').slice(0, 6000) };
}

async function ocPermissionAsked(s, p, d) {
  const oc = p.oc;
  const askId = String(d.id || '');
  if (!askId || oc.closed) return;
  const gen = oc.gen;
  const callID = d.source && d.source.id ? String(d.source.id) : '';
  const rp = callID ? oc.reviews.get(callID) : null;
  let rv = null;
  if (rp) { try { rv = await rp; } catch { rv = null; } }
  if (oc.closed || gen !== oc.gen || p.ocAsks.has(askId) || procs.get(s.id) !== p) return;
  const { text, message } = ocPermissionText(d);
  const lines = [message];
  if (rv && rv.verdict === 'concern') lines.unshift(`⚠ Reviewer: ${rv.reason}`);
  else if (rv && rv.verdict === 'ok' && rv.reason) lines.push(`Reviewer: OK. ${rv.reason}`);
  p.asks.set(askId, 'select');
  p.ocAsks.set(askId, { kind: 'permission', id: askId, callID });
  pushEvent(s, { kind: 'ask', askId, method: 'select', text, message: lines.filter(Boolean).join('\n\n').slice(0, 6000), options: ['Allow once', 'Always allow', 'No'] });
  if (procs.get(s.id) === p) setState(s, 'waiting');
}

// One OpenCode form field -> the phone's ask card shape.
function ocFormFieldAsk(form, field, index, total) {
  const title = String(field.title || form.title || 'Question');
  const desc = String(field.description || '');
  const text = [title, desc].filter(Boolean).join('\n');
  const opts = Array.isArray(field.options) ? field.options.filter((o) => o && (o.label || o.value)) : [];
  const labels = opts.map((o) => String(o.label || o.value));
  const base = { text, placeholder: String(field.placeholder || (typeof field.default === 'string' || typeof field.default === 'number' ? field.default : '') || ''), options: [], optionFreeForm: [], message: '' };
  if (field.type === 'boolean') return { ...base, method: 'confirm' };
  if ((field.type === 'string' || field.type === undefined) && opts.length && !field.multiple) {
    const ff = opts.map(() => '');
    const options = [...labels];
    if (field.custom) { options.push('Other (type your own)'); ff.push(base.placeholder || 'Type your answer'); }
    return { ...base, method: 'select', options, optionFreeForm: ff, message: total > 1 ? `Question ${index + 1} of ${total}` : '' };
  }
  if (field.type === 'multiselect' || field.multiple) {
    return { ...base, method: 'input', message: [labels.length ? `One or more of: ${labels.join(', ')} (separate with commas)` : '', total > 1 ? `Question ${index + 1} of ${total}` : ''].filter(Boolean).join('\n'), placeholder: Array.isArray(field.default) ? field.default.join(', ') : base.placeholder };
  }
  return { ...base, method: 'input', message: [labels.length ? `Options: ${labels.join(', ')}` : '', total > 1 ? `Question ${index + 1} of ${total}` : ''].filter(Boolean).join('\n') };
}

function ocAskFormField(s, p, formId, index) {
  const rec = p.oc.forms.get(formId);
  if (!rec) return;
  const fields = rec.form.fields || [];
  const field = fields[index];
  if (!field) return;
  const askId = index === 0 ? formId : `${formId}#${index}`;
  const a = ocFormFieldAsk(rec.form, field, index, fields.length);
  p.asks.set(askId, a.method);
  p.ocAsks.set(askId, { kind: 'form', formId, index });
  pushEvent(s, {
    kind: 'ask', askId, method: a.method, text: a.text, message: a.message, options: a.options,
    ...(a.placeholder ? { placeholder: a.placeholder } : {}),
    ...(a.optionFreeForm.some((x) => x) ? { optionFreeForm: a.optionFreeForm } : {}),
  });
  setState(s, 'waiting');
}

// The phone's answer (as answerAsk builds it) -> one OpenCode form field value.
function ocFormValueFor(field, obj) {
  const opts = Array.isArray(field.options) ? field.options.filter((o) => o && (o.label || o.value)) : [];
  const mapLabel = (v) => { const o = opts.find((x) => String(x.label || x.value) === String(v)); return o ? (o.value !== undefined ? o.value : String(o.label)) : v; };
  const value = String(obj.value ?? '');
  if (field.type === 'boolean') return obj.confirmed === true;
  if ((field.type === 'string' || field.type === undefined) && opts.length && !field.multiple) {
    if (value === 'Other (type your own)') return String(obj.freeForm ?? '').trim() || value;
    return mapLabel(value);
  }
  const raw = (obj.freeForm != null && String(obj.freeForm).trim() && !value ? String(obj.freeForm) : value).trim();
  if (field.type === 'multiselect' || field.multiple) return raw.split(',').map((x) => x.trim()).filter(Boolean).map(mapLabel);
  if (field.type === 'number' || field.type === 'integer') {
    const n = Number(raw);
    return raw !== '' && Number.isFinite(n) ? n : raw;
  }
  return raw;
}

// Translate the bridge's rpcWrite controls for a native OpenCode process (same calls pi gets).
function ocWrite(p, obj, meta) {
  const oc = p.oc;
  if (!oc) return;
  ocTouch(p);
  if (obj.type === 'abort') oc.aborting = true;
  const run = async () => {
    await oc.ready;
    const s = oc.sess;
    if (!oc.readyOk || !sessions.has(s.id) || procs.get(s.id) !== p) return;
    ocTouch(p);
    if (obj.type === 'prompt') return ocSendPrompt(s, p, obj, meta);
    if (obj.type === 'abort') {
      try { await ocFetch(p, 'POST', `/api/session/${oc.sessionId}/interrupt`, {}, 15000); } catch (e) { if (e.status !== 404) ocError(p, e, 'OpenCode did not stop'); }
      return;
    }
    if (obj.type === 'extension_ui_response') return ocAnswer(s, p, obj);
    if (obj.type === 'set_thinking_level') return ocSwitchModel(s, p);
    if (obj.type === 'revert-message') return ocRevert(s, p, obj);
  };
  oc.chain = (oc.chain || Promise.resolve()).then(run).catch((e) => ocError(p, e, 'OpenCode request failed'));
}

async function ocSendPrompt(s, p, obj, meta) {
  const oc = p.oc;
  const seq = typeof meta === 'number' ? meta : (meta && meta.seq) || 0; // bridge user event seq (pins the OpenCode message id)
  const files = [];
  for (const [i, img] of (Array.isArray(obj.images) ? obj.images : []).entries()) {
    if (!img || typeof img.data !== 'string' || !/^image\/(jpeg|png|webp)$/.test(String(img.mimeType || ''))) continue;
    const ext = img.mimeType === 'image/png' ? 'png' : img.mimeType === 'image/webp' ? 'webp' : 'jpg';
    files.push({ uri: `data:${img.mimeType};base64,${img.data}`, name: `photo-${i + 1}.${ext}` });
  }
  const body = { text: String(obj.message ?? ''), ...(files.length ? { files } : {}), ...(obj.queued ? { delivery: 'queue' } : {}) };
  let res;
  try {
    res = await ocFetch(p, 'POST', `/api/session/${oc.sessionId}/prompt`, body, 30000);
  } catch (e) {
    ocError(p, e, 'OpenCode did not accept the message');
    if (!oc.running && s.state === 'running') setState(s, 'idle');
    return;
  }
  const msgId = res && res.data && res.data.id ? String(res.data.id) : '';
  if (!msgId) return;
  if (seq) {
    const ev = s.events.find((e) => e.seq === seq && e.kind === 'user');
    if (ev && !ev.entryId) { ev.entryId = msgId; broadcastEventUpdate(s, ev); scheduleSave(); markTranscript(s); }
    if (obj.queued) oc.queued.set(msgId, seq);
  }
}

async function ocSwitchModel(s, p) {
  const oc = p.oc;
  if (!oc.sessionId) return;
  const ref = ocModelRef(s);
  if (!ref.id || !ref.providerID) return;
  try { await ocFetch(p, 'POST', `/api/session/${oc.sessionId}/model`, { model: ref }); } catch (e) { ocError(p, e, 'OpenCode did not switch the model'); }
}

async function ocRevert(s, p, obj) {
  const oc = p.oc;
  const messageID = String(obj.entryId || '').trim();
  if (!messageID || !oc.sessionId) return;
  try {
    await ocFetch(p, 'POST', `/api/session/${oc.sessionId}/revert/stage`, { messageID });
    await ocFetch(p, 'POST', `/api/session/${oc.sessionId}/revert/commit`, {});
  } catch (e) {
    pushEvent(s, { kind: 'status', text: `OpenCode could not roll back its history: ${e.message}` });
  }
}

// The phone answered an OpenCode permission or form ask (answerAsk -> rpcWrite extension_ui_response).
function ocAnswer(s, p, obj) {
  const oc = p.oc;
  const info = p.ocAsks.get(obj.id);
  if (!info) return undefined;
  if (info.kind === 'permission') {
    const v = String(obj.value ?? '');
    const decision = obj.cancelled || obj.confirmed === false ? 'reject' : /always/i.test(v) ? 'always' : /^(no\b|deny|reject)/i.test(v) ? 'reject' : 'once';
    return ocFetch(p, 'POST', `/api/session/${oc.sessionId}/permission/${info.id}/reply`, { decision }).catch((e) => ocError(p, e, 'OpenCode did not accept the permission answer'));
  }
  if (info.kind === 'form') {
    const rec = oc.forms.get(info.formId);
    if (!rec) return undefined;
    if (obj.cancelled) {
      oc.forms.delete(info.formId);
      return ocFetch(p, 'DELETE', `/api/session/${oc.sessionId}/form/${info.formId}`).catch(() => {});
    }
    const fields = rec.form.fields || [];
    const field = fields[info.index];
    if (!field) return undefined;
    rec.answers[field.key || `f${info.index}`] = ocFormValueFor(field, obj);
    if (info.index + 1 < fields.length) { ocAskFormField(s, p, info.formId, info.index + 1); return undefined; }
    oc.forms.delete(info.formId);
    return ocFetch(p, 'POST', `/api/session/${oc.sessionId}/form/${info.formId}/reply`, { answer: rec.answers }).catch((e) => ocError(p, e, 'OpenCode did not accept the answer'));
  }
  return undefined;
}

function ocTouch(p) {
  const oc = p.oc;
  if (!oc) return;
  oc.lastActivity = Date.now();
  if (oc.idleTimer) { clearTimeout(oc.idleTimer); oc.idleTimer = null; }
}

function ocScheduleIdleKill(s, p) {
  clearTimeout(p.oc.idleTimer);
  p.oc.idleTimer = setTimeout(() => {
    p.oc.idleTimer = null;
    if (procs.get(s.id) !== p || p.oc.running || s.state === 'running' || s.state === 'waiting' || p.ocAsks.size || p.afterAbort) return;
    ocQuietKill(p);
  }, OC_IDLE_KILL_MS);
  if (p.oc.idleTimer.unref) p.oc.idleTimer.unref();
}

function ocQuietKill(p) {
  p.quiet = true;
  p.stopped = true;
  ocStopChild(p);
}

function ocStopChild(p) {
  const oc = p.oc;
  if (!oc) return;
  oc.closed = true;
  clearTimeout(oc.idleTimer); oc.idleTimer = null;
  clearTimeout(oc.streamTimer); oc.streamTimer = null;
  try { if (oc.sseCtl) oc.sseCtl.abort(); } catch {}
  const child = p.child;
  if (!child || !child.pid || child.exitCode !== null) return;
  try {
    if (IS_WIN) spawn('taskkill', ['/pid', String(child.pid), '/T', '/F'], { stdio: 'ignore', windowsHide: true }).on('error', () => { try { child.kill(); } catch {} });
    else child.kill('SIGTERM');
  } catch { try { child.kill(); } catch {} }
}

// The sidecar process closed: clean up, settle a turn that died with it unless it was a deliberate stop.
function ocClose(s, p, code, signal) {
  const oc = p.oc;
  if (!oc) return;
  const wasOpen = !oc.closed;
  oc.closed = true;
  clearTimeout(oc.idleTimer); oc.idleTimer = null;
  clearTimeout(oc.streamTimer); oc.streamTimer = null;
  try { if (oc.sseCtl) oc.sseCtl.abort(); } catch {}
  if (p.child && p.child.pid) { ocSidecarsRuntime.delete(p.child.pid); ocSaveSidecars(); }
  if (procs.get(s.id) === p) procs.delete(s.id);
  // A deleted chat's data folder is wiped once its server is gone (Windows keeps its files locked while it runs).
  const wipe = () => { if (!oc.wipeOnClose) return; try { fs.rmSync(ocSessionDir(s.id), { recursive: true, force: true }); } catch {} setTimeout(() => { try { fs.rmSync(ocSessionDir(s.id), { recursive: true, force: true }); } catch {} }, 800); };
  if (!wasOpen || !oc.readyOk) { wipe(); return; } // startup failure path reports itself
  const running = oc.running;
  oc.running = false;
  if (!sessions.has(s.id)) { wipe(); return; }
  ocFlushStream(s, p);
  ocSetActivity(s, null);
  for (const [askId] of [...p.ocAsks]) {
    p.ocAsks.delete(askId); p.asks.delete(askId);
    const last = [...s.events].reverse().find((e) => e.askId === askId && (e.kind === 'ask' || e.kind === 'answer'));
    if (last && last.kind === 'ask') pushEvent(s, { kind: 'answer', askId, text: 'No longer waiting for an answer' });
  }
  if (running && !p.quiet && !p.stopped) pushEvent(s, { kind: 'err', text: `OpenCode server exited (${code ?? signal ?? 'closed'})${oc.stderrTail ? `: ${oc.stderrTail.slice(-300)}` : ''}\n` });
  if (s.state === 'running' || s.state === 'waiting') setState(s, 'idle');
  if (running && !p.quiet && !p.stopped) maybeSummarize(s);
  wipe();
}

function ocSettle(s, p, outcome) {
  const oc = p.oc;
  if (!oc.running && !p.afterAbort) {
    if (s.state === 'running') setState(s, 'idle');
    return;
  }
  oc.running = false;
  oc.aborting = false;
  oc.gen++;
  ocFlushStream(s, p);
  ocSetActivity(s, null);
  for (const [id, t] of oc.openTools) pushEvent(s, { kind: 'toolres', toolId: id, tool: t.name, isError: false, text: 'Finished (no output recorded)' });
  oc.openTools.clear();
  oc.reviews.clear();
  oc.acc.clear();
  // Questions and permission cards of a finished run can no longer be answered.
  for (const [askId] of [...p.ocAsks]) {
    p.ocAsks.delete(askId); p.asks.delete(askId);
    const last = [...s.events].reverse().find((e) => e.askId === askId && (e.kind === 'ask' || e.kind === 'answer'));
    if (last && last.kind === 'ask') pushEvent(s, { kind: 'answer', askId, text: outcome === 'interrupted' ? 'Cancelled' : 'No longer waiting for an answer' });
  }
  if (outcome === 'interrupted') pushEvent(s, { kind: 'status', text: 'Interrupted' });
  setState(s, 'idle');
  if (p.restartWhenIdle) { p.restartWhenIdle = false; ocQuietKill(p); return; }
  if (p.afterAbort) {
    // The lightning send waited for the abort: run it now, through the same queue as other controls.
    const next = p.afterAbort;
    p.afterAbort = null;
    ocTouch(p);
    oc.chain = (oc.chain || Promise.resolve()).then(async () => {
      if (!oc.readyOk || procs.get(s.id) !== p) return;
      await ocSendPrompt(s, p, { type: 'prompt', ...next }, null);
    }).catch((e) => ocError(p, e, 'OpenCode request failed'));
    setState(s, 'running');
    return;
  }
  ocScheduleIdleKill(s, p);
  maybeSummarize(s);
}

// After an event-stream reconnect: if the run finished while we were disconnected, settle from the message log.
async function ocCheckSettled(s, p) {
  const oc = p.oc;
  if (!oc.running || !oc.sessionId || oc.closed) return;
  try {
    const res = await ocFetch(p, 'GET', `/api/session/${oc.sessionId}/message`, undefined, 8000);
    const list = Array.isArray(res && res.data) ? res.data : [];
    const newest = list[0];
    if (newest && newest.type === 'idle') ocSettle(s, p, newest.outcome === 'interrupted' ? 'interrupted' : 'succeeded');
    else if (newest && newest.type === 'model-switched') {
      const second = list[1];
      if (second && second.type === 'idle') ocSettle(s, p, second.outcome === 'interrupted' ? 'interrupted' : 'succeeded');
    }
  } catch {}
}

function ocStartEvents(s, p) {
  const oc = p.oc;
  const run = async () => {
    if (oc.closed) return;
    const ctl = new AbortController();
    oc.sseCtl = ctl;
    try {
      const r = await fetch(oc.base + '/api/event', { headers: { authorization: oc.auth, accept: 'text/event-stream', 'x-opencode-directory': oc.cwd }, signal: ctl.signal });
      if (!r.ok || !r.body) throw new Error(`HTTP ${r.status}`);
      const dec = new TextDecoder();
      let buf = '';
      for await (const chunk of r.body) {
        buf += dec.decode(chunk, { stream: true });
        let i;
        while ((i = buf.indexOf('\n\n')) >= 0) {
          const block = buf.slice(0, i);
          buf = buf.slice(i + 2);
          const data = block.split('\n').filter((l) => l.startsWith('data:')).map((l) => l.slice(5).trim()).join('\n');
          if (!data) continue;
          let ev;
          try { ev = JSON.parse(data); } catch { continue; }
          try { if (ev && ev.type) ocEvent(s, p, ev); } catch (e) { console.error('OpenCode event:', e); }
        }
      }
    } catch (e) {
      if (!ctl.signal.aborted && !oc.closed) console.error(`OpenCode event stream: ${e.message}`);
    }
    if (!oc.closed && procs.get(s.id) === p) {
      setTimeout(() => {
        if (oc.closed || procs.get(s.id) !== p) return;
        ocCheckSettled(s, p).finally(() => ocStartEvents(s, p));
      }, 1500);
    }
  };
  run();
}

function ocEvent(s, p, ev) {
  const oc = p.oc;
  const d = ev.data || {};
  if (d.sessionID && oc.sessionId && d.sessionID !== oc.sessionId) return;
  ocTouch(p);
  switch (ev.type) {
    case 'session.execution.started':
      oc.aborting = false;
      oc.running = true;
      oc.gen++;
      if (s.state !== 'running') setState(s, 'running');
      ocSetActivity(s, 'waiting', `Waiting for ${s.model || 'the model'}`);
      return;
    case 'session.step.started': {
      oc.running = true;
      const m = d.model || {};
      if (m.id && (m.id !== s.model || (m.providerID && m.providerID !== s.provider))) {
        s.model = String(m.id);
        if (m.providerID) s.provider = String(m.providerID);
        broadcastSessions();
        scheduleSave();
      }
      ocSetActivity(s, 'waiting', `Waiting for ${s.model || 'the model'}`);
      return;
    }
    case 'session.step.first-token':
      return;
    case 'session.reasoning.started':
      if (oc.stream.kind && oc.stream.kind !== 'think') ocFlushStream(s, p);
      ocSetActivity(s, 'thinking', 'Thinking');
      return;
    case 'session.reasoning.delta':
      ocSetActivity(s, 'thinking', 'Thinking');
      ocAppendStream(s, p, 'think', String(d.delta || ''), String(d.assistantMessageID || ''), Number(d.ordinal) || 0);
      return;
    case 'session.reasoning.ended':
      ocEndedStream(s, p, 'think', String(d.assistantMessageID || ''), Number(d.ordinal) || 0, d.text);
      return;
    case 'session.text.started':
      if (oc.stream.kind && oc.stream.kind !== 'text') ocFlushStream(s, p);
      ocSetActivity(s, 'writing', 'Writing');
      return;
    case 'session.text.delta':
      ocSetActivity(s, 'writing', 'Writing');
      ocAppendStream(s, p, 'text', String(d.delta || ''), String(d.assistantMessageID || ''), Number(d.ordinal) || 0);
      return;
    case 'session.text.ended':
      ocEndedStream(s, p, 'text', String(d.assistantMessageID || ''), Number(d.ordinal) || 0, d.text);
      return;
    case 'session.tool.input.started': {
      ocFlushStream(s, p);
      const id = String(d.id || '');
      if (!id) return;
      const name = String(d.name || 'tool');
      oc.toolNames.set(id, name);
      ocSetActivity(s, 'calling', `Preparing ${name}`);
      pushEvent(s, { kind: 'tool', toolId: id, tool: name, text: '', preparing: true });
      return;
    }
    case 'session.tool.input.ended':
      return;
    case 'session.tool.called': {
      const id = String(d.id || '');
      if (!id) return;
      const name = oc.toolNames.get(id) || 'tool';
      const input = d.input && typeof d.input === 'object' ? d.input : {};
      oc.openTools.set(id, { name, at: Date.now() });
      ocSetActivity(s, 'running', `Running ${name}`);
      broadcastProgress(s, id, '');
      pushEvent(s, { kind: 'tool', toolId: id, tool: name, text: toolSummary(input), args: argsToJson(input) });
      if (s.review && s.model && !OC_READ_ONLY_TOOLS.has(name)) {
        const promise = ocReview(s, p, name, input).then((r) => {
          if (r && sessions.has(s.id) && procs.get(s.id) === p) pushEvent(s, { kind: 'review', verdict: r.verdict, text: r.reason || '' });
          return r;
        }).catch(() => null);
        oc.reviews.set(id, promise);
      }
      return;
    }
    case 'session.tool.progress':
      return;
    case 'session.tool.success': {
      const id = String(d.id || '');
      const open = oc.openTools.get(id);
      oc.openTools.delete(id);
      const name = oc.toolNames.get(id) || (open && open.name) || 'tool';
      const at = open && open.at ? open.at : 0;
      ocSetActivity(s, 'waiting', `Waiting for ${s.model || 'the model'}`);
      pushEvent(s, { kind: 'toolres', toolId: id, tool: name, isError: false, ...(at ? { durationMs: Date.now() - at } : {}), text: ocToolText(d) });
      const edited = ocEditedFiles(d.metadata);
      if (edited.length) pushEvent(s, { kind: 'edited', files: edited });
      return;
    }
    case 'session.tool.failed': {
      const id = String(d.id || '');
      const open = oc.openTools.get(id);
      oc.openTools.delete(id);
      const name = oc.toolNames.get(id) || (open && open.name) || 'tool';
      const at = open && open.at ? open.at : 0;
      const err = d.error || {};
      const content = ocToolText(d);
      const msg = String(err.message || err.type || 'Tool failed');
      ocSetActivity(s, 'waiting', `Waiting for ${s.model || 'the model'}`);
      pushEvent(s, { kind: 'toolres', toolId: id, tool: name, isError: true, ...(at ? { durationMs: Date.now() - at } : {}), text: ocCap(content ? `${msg}\n${content}` : msg, 4000) });
      return;
    }
    case 'session.step.ended':
      if (d.finish === 'tool-calls') ocSetActivity(s, 'waiting', `Waiting for ${s.model || 'the model'}`);
      return;
    case 'session.step.failed': {
      const err = d.error || {};
      if (err.type === 'aborted' || oc.aborting) return; // the Interrupted note covers it
      pushEvent(s, { kind: 'err', text: `Model error: ${err.message || err.type || 'step failed'}\n` });
      return;
    }
    case 'session.execution.succeeded':
      ocSettle(s, p, 'succeeded');
      return;
    case 'session.execution.interrupted':
      ocSettle(s, p, 'interrupted');
      return;
    case 'session.execution.failed': {
      const err = d.error || {};
      pushEvent(s, { kind: 'err', text: `Model error: ${err.message || err.type || 'run failed'}\n` });
      ocSettle(s, p, 'failed');
      return;
    }
    case 'session.idle':
      ocSettle(s, p, 'idle');
      return;
    case 'session.renamed': {
      const title = String(d.title || '').trim().slice(0, 120);
      if (!title) return;
      const h = p.harness || {};
      const def = `${h.name || h.id || 'OpenCode'} · ${path.basename(s.cwd)}`;
      if (s.title === def) { s.title = title; broadcastSessions(); scheduleSave(); markTranscript(s); }
      return;
    }
    case 'session.model.selected': {
      const m = d.model || {};
      if (m.id && m.providerID && (m.id !== s.model || m.providerID !== s.provider)) {
        s.model = String(m.id);
        s.provider = String(m.providerID);
        broadcastSessions();
        scheduleSave();
      }
      return;
    }
    case 'session.inbox.delivered': {
      // A message queued while the previous turn ran is starting now: drop its "queued" label.
      const inboxID = String(d.inboxID || '');
      const seq = oc.queued.get(inboxID);
      if (seq == null) return;
      oc.queued.delete(inboxID);
      const ev = s.events.find((e) => e.seq === seq);
      if (ev && ev.queued) { ev.queued = false; broadcastEventUpdate(s, ev); scheduleSave(); markTranscript(s); }
      return;
    }
    case 'session.inbox.cancelled': {
      const inboxID = String(d.inboxID || '');
      const seq = oc.queued.get(inboxID);
      if (seq == null) return;
      oc.queued.delete(inboxID);
      const ev = s.events.find((e) => e.seq === seq);
      if (ev && ev.queued) { ev.queued = false; broadcastEventUpdate(s, ev); scheduleSave(); }
      return;
    }
    case 'permission.asked':
      ocPermissionAsked(s, p, d).catch((e) => console.error('OpenCode permission:', e));
      return;
    case 'permission.replied': {
      const requestID = String(d.requestID || d.id || '');
      if (!requestID) return;
      p.ocAsks.delete(requestID);
      p.asks.delete(requestID);
      const last = [...s.events].reverse().find((e) => e.askId === requestID && (e.kind === 'ask' || e.kind === 'answer'));
      if (last && last.kind === 'ask') pushEvent(s, { kind: 'answer', askId: requestID, text: `Answered in OpenCode (${String(d.reply || 'replied')})` });
      if (!p.asks.size && s.state === 'waiting' && oc.running) setState(s, 'running');
      return;
    }
    case 'form.created': {
      const form = d.form;
      if (!form || !form.id || !Array.isArray(form.fields) || !form.fields.length) return;
      oc.forms.set(String(form.id), { form, answers: {} });
      ocAskFormField(s, p, String(form.id), 0);
      return;
    }
    case 'form.replied': {
      const formId = String(d.id || '');
      if (!formId) return;
      oc.forms.delete(formId);
      for (const [askId, info] of [...p.ocAsks]) if (info.kind === 'form' && info.formId === formId) { p.ocAsks.delete(askId); p.asks.delete(askId); }
      const last = [...s.events].reverse().find((e) => e.askId === formId && (e.kind === 'ask' || e.kind === 'answer'));
      if (last && last.kind === 'ask') pushEvent(s, { kind: 'answer', askId: formId, text: 'Answered in OpenCode' });
      if (!p.asks.size && s.state === 'waiting' && oc.running) setState(s, 'running');
      return;
    }
    case 'form.cancelled': {
      const formId = String(d.id || '');
      if (!formId) return;
      oc.forms.delete(formId);
      for (const [askId, info] of [...p.ocAsks]) {
        if (info.kind !== 'form' || info.formId !== formId) continue;
        p.ocAsks.delete(askId); p.asks.delete(askId);
        const last = [...s.events].reverse().find((e) => e.askId === askId && (e.kind === 'ask' || e.kind === 'answer'));
        if (last && last.kind === 'ask') pushEvent(s, { kind: 'answer', askId, text: 'Cancelled' });
      }
      if (!p.asks.size && s.state === 'waiting' && oc.running) setState(s, 'running');
      return;
    }
    default:
  }
}

async function ocBoot(p) {
  const s = p.oc.sess;
  const oc = p.oc;
  if (oc.sessionId) {
    let exists = false;
    try { await ocFetch(p, 'GET', `/api/session/${oc.sessionId}`); exists = true; } catch {}
    if (exists) {
      // Resumed session: make sure it uses the model/effort this bridge session carries now.
      try { await ocFetch(p, 'POST', `/api/session/${oc.sessionId}/model`, { model: ocModelRef(s) }); } catch {}
    } else {
      oc.sessionId = '';
      s.ocSessionId = '';
      scheduleSave();
    }
  }
  if (!oc.sessionId) {
    let created;
    try {
      const res = await ocFetch(p, 'POST', '/api/session', { location: { directory: oc.cwd }, model: ocModelRef(s) });
      created = res && res.data;
    } catch (e) {
      ocError(p, e, 'OpenCode could not create a session');
      return false;
    }
    if (!created || !created.id) {
      pushEvent(s, { kind: 'err', text: 'OpenCode did not return a session id\n' });
      return false;
    }
    oc.sessionId = String(created.id);
    s.ocSessionId = oc.sessionId;
    scheduleSave();
  }
  ocStartEvents(s, p);
  return true;
}

// A native OpenCode "process" for procs: a private `opencode serve` sidecar plus its SSE event stream.
function ocStart(s, harness, prompt) {
  if (procs.has(s.id)) return procs.get(s.id);
  const h = withBackend(harness, s.provider);
  if (!s.model || !s.provider) {
    pushEvent(s, { kind: 'err', text: 'OpenCode needs a model: pick one in this chat\'s settings (Model) and send again.\n' });
    setState(s, 'idle');
    return null;
  }
  const cli = ocResolveCli();
  if (!cli.file) {
    pushEvent(s, { kind: 'err', text: `${cli.reason}\n` });
    setState(s, 'idle');
    return null;
  }
  let cmd, args;
  try {
    [cmd, args] = resolveLaunch(cli.file, ['serve', '--hostname', '127.0.0.1', '--port', '0']);
  } catch (e) {
    pushEvent(s, { kind: 'err', text: `Could not start OpenCode: ${e.message}\n` });
    setState(s, 'idle');
    return null;
  }
  const dir = ocSessionDir(s.id);
  const env = buildEnv(h, { model: s.model, provider: s.provider, providerUrl: (providerInfo(s.provider) || {}).v1 || '', providerKey: (providerInfo(s.provider) || {}).key || '', cwd: s.cwd });
  env.XDG_CONFIG_HOME = path.join(OC_ROOT, 'config');
  env.XDG_DATA_HOME = path.join(dir, 'data');
  env.XDG_STATE_HOME = path.join(dir, 'state');
  env.XDG_CACHE_HOME = path.join(OC_ROOT, 'cache');
  env.OPENCODE_DISABLE_AUTOUPDATE = 'true';
  env.HARNESS_REMOTE_OC_KEY = (providerInfo(s.provider) || {}).key || 'local-key';
  env.OPENCODE_CONFIG_CONTENT = JSON.stringify(ocConfig(s));
  try {
    for (const d of [path.join(OC_ROOT, 'config'), path.join(OC_ROOT, 'cache'), path.join(dir, 'data'), path.join(dir, 'state')]) fs.mkdirSync(d, { recursive: true });
  } catch {}
  let child;
  try {
    child = spawn(cmd, args, { cwd: s.cwd, env, stdio: ['ignore', 'pipe', 'pipe'], windowsHide: true });
  } catch (e) {
    pushEvent(s, { kind: 'err', text: `Failed to start OpenCode: ${e.message}\n` });
    setState(s, 'idle');
    return null;
  }
  const oc = {
    sess: s, cwd: s.cwd, base: '', auth: '', sessionId: s.ocSessionId || '', readyOk: false, closed: false, gen: 0,
    stream: { kind: null, text: '', key: '' }, streamTimer: null, acc: new Map(),
    toolNames: new Map(), openTools: new Map(), reviews: new Map(), forms: new Map(), queued: new Map(),
    sseCtl: null, aborting: false, running: false, idleTimer: null, lastActivity: Date.now(), stderrTail: '', chain: Promise.resolve(),
  };
  let resolveReady;
  oc.ready = new Promise((r) => { resolveReady = r; });
  const p = { child, harness: h, rpc: true, oc, asks: new Map(), ocAsks: new Map() };
  procs.set(s.id, p);
  if (child.pid) {
    ocSidecarsRuntime.set(child.pid, { pid: child.pid, sessionId: s.id, at: Date.now() });
    ocSaveSidecars();
  }
  let outBuf = '';
  let handshakeDone = false;
  let port = 0;
  let password = '';
  const fail = (msg) => {
    if (handshakeDone) return;
    handshakeDone = true;
    oc.failed = true;
    oc.readyOk = false;
    if (procs.get(s.id) === p) procs.delete(s.id);
    if (sessions.has(s.id)) {
      pushEvent(s, { kind: 'err', text: `${msg}\n` });
      if (s.state === 'running' || s.state === 'waiting') setState(s, 'idle');
    }
    resolveReady(false);
    ocStopChild(p);
  };
  const startTimer = setTimeout(() => fail(`OpenCode server did not start within ${Math.round(OC_START_TIMEOUT_MS / 1000)}s${oc.stderrTail ? ` (${oc.stderrTail.slice(-300)})` : ''}. The native OpenCode harness needs the OpenCode 2.x CLI (npm i -g @opencode/cli, or the desktop app).`), OC_START_TIMEOUT_MS);
  if (startTimer.unref) startTimer.unref();
  const maybeReady = () => {
    if (handshakeDone || !port || !password) return;
    handshakeDone = true;
    clearTimeout(startTimer);
    oc.base = `http://127.0.0.1:${port}`;
    oc.auth = 'Basic ' + Buffer.from('opencode:' + password).toString('base64');
    ocBoot(p).then((ok) => {
      if (!ok) { oc.readyOk = false; if (procs.get(s.id) === p) procs.delete(s.id); ocStopChild(p); }
      else oc.readyOk = true;
      resolveReady(oc.readyOk);
    }).catch((e) => { ocError(p, e, 'OpenCode start failed'); oc.readyOk = false; ocStopChild(p); resolveReady(false); });
  };
  child.stdout.on('data', (chunk) => {
    outBuf += chunk.toString('utf8');
    let i;
    while ((i = outBuf.indexOf('\n')) >= 0) {
      const line = outBuf.slice(0, i).trim();
      outBuf = outBuf.slice(i + 1);
      if (!line) continue;
      let m;
      if ((m = /^server listening on http:\/\/127\.0\.0\.1:(\d+)/.exec(line))) { port = Number(m[1]); maybeReady(); }
      else if ((m = /^server password (\S+)/.exec(line))) { password = m[1]; maybeReady(); }
      else if (/^opencode server listening/.test(line)) fail('OpenCode 1.x server detected; the native OpenCode harness needs OpenCode 2.x (npm i -g @opencode/cli, or the desktop app).');
    }
  });
  child.stderr.on('data', (chunk) => { oc.stderrTail = (oc.stderrTail + chunk.toString('utf8')).slice(-2000); });
  child.on('error', (e) => fail(`OpenCode failed to start: ${e.message}`));
  child.on('close', (code, signal) => {
    clearTimeout(startTimer);
    if (!handshakeDone) fail(`OpenCode server exited before it was ready (${code ?? signal ?? 'closed'})${oc.stderrTail ? `: ${oc.stderrTail.slice(-300)}` : ''}`);
    ocClose(s, p, code, signal);
  });
  return p;
}

setImmediate(() => { try { ocPruneOrphans(); } catch (e) { console.error(`OpenCode orphan cleanup: ${e.message}`); } });

// ---------------------------------------------------------------- sessions

const sessions = new Map();
for (const s of loadJson(sessionsPath, [])) {
  if (!s || !s.id) continue;
  s.wasBusy = s.state === 'running' || s.state === 'waiting'; // the previous bridge died mid-turn: keep its worker out of the orphan sweep
  s.state = s.state === 'running' || s.state === 'waiting' ? 'idle' : s.state || 'idle';
  if (!s.events) s.events = [];
  // The previous bridge is gone, so no ask can still be live: settle any unanswered ask in the
  // persisted transcript, or phones keep docking panels for questions dead for hours (an ask
  // answered on the PC before the restart never got its answer event).
  {
    const seen = new Set();
    let settleSeq = s.events.length ? s.events[s.events.length - 1].seq : 0;
    let settled = false;
    for (let i = s.events.length - 1; i >= 0; i--) {
      const e = s.events[i];
      if (e.kind === 'answer') seen.add(e.askId);
      else if (e.kind === 'ask' && !seen.has(e.askId)) {
        seen.add(e.askId); // only the latest occurrence needs settling
        s.events.push({ kind: 'answer', askId: e.askId, text: 'No longer waiting for an answer', seq: ++settleSeq, ts: Date.now() });
        settled = true;
      }
    }
    if (settled) s.seq = settleSeq;
  }
  if (s.provider == null) s.provider = OLLAMA;
  if (!s.seq) s.seq = s.events.length ? s.events[s.events.length - 1].seq : 0;
  // viewedPaths is in-memory only, so a driver restart with BIONIC_NO_REPLAY (history
  // already on the bridge) left it empty and every lifted ![name](path) 403'd. Persisted
  // below; legacy entries recorded before the dimension-suffix fix are normalized here.
  if (Array.isArray(s.viewedPaths) && s.viewedPaths.length) {
    const restored = new Set();
    for (const p of s.viewedPaths) {
      const resolved = path.resolve(stripDimensionSuffix(String(p)));
      let real = resolved;
      try { real = realpath(resolved); } catch {}
      restored.add(real);
    }
    s.viewedPaths = restored;
  }
  // Backfill from the stored transcript: lifted ![name](path) lines (and agent-written embeds)
  // name files the agent viewed before viewedPaths was persisted. Without this, every pre-fix
  // image 403s until the agent views it again live. Only real files land in the set.
  {
    const localMedia = /[A-Za-z]:[\\/][^\s]*?\.(?:png|jpe?g|webp|gif|bmp|svg|mp4|mov|webm|mkv)/gi;
    const found = new Set();
    for (const e of s.events) {
      if (typeof e.text !== 'string' || !e.text.includes('![')) continue;
      for (const m of e.text.matchAll(localMedia)) found.add(m[0]);
    }
    if (found.size) {
      if (!(s.viewedPaths instanceof Set)) s.viewedPaths = new Set();
      for (const p of found) {
        try { s.viewedPaths.add(realpath(path.resolve(stripDimensionSuffix(p)))); } catch {}
      }
    }
  }
  sessions.set(s.id, s);
}
const procs = new Map();

let saveTimer = null;
function writeSessions() {
    const data = [...sessions.values()].map((s) => {
      const { id, title, harness, cwd, model, provider, thinking, permissions, review, reviewModel, reviewProvider, createdAt, updatedAt, turns, state, seq, events, bionicMode, bionicProject, bionicSession, bionicReplayed, bionicSyncedAt, ocSessionId, summary, summaryAt, summaryTurns, archived } = s;
      return { id, title, harness, cwd, model, provider, thinking, permissions, review, reviewModel, reviewProvider, createdAt, updatedAt, turns, state, seq, events, bionicMode, bionicProject, bionicSession, bionicReplayed, bionicSyncedAt, ...(ocSessionId ? { ocSessionId } : {}), summary, summaryAt, summaryTurns, archived: !!archived, viewedPaths: [...(s.viewedPaths ?? [])] };
    });
  try { saveJson(sessionsPath, data, 0o600); } catch (e) { console.error('save failed:', e.message); }
}
function scheduleSave() {
  if (saveTimer) return;
  saveTimer = setTimeout(() => { saveTimer = null; writeSessions(); }, 200);
}
// Immediate write: a driver that dies right after a flush must not lose the last event to the
// debounce (subscribe then answers from a stale list, painting a Thought with no reply after it).
function saveNow() { if (saveTimer) { clearTimeout(saveTimer); saveTimer = null; } writeSessions(); }

// The newest message as a whole. Replies arrive as many small streamed pieces, so the pieces of
// the last reply (or output block) are joined back together; reasoning in <think> tags is dropped.
function lastMessage(s) {
  const ev = s.events;
  let i = ev.length - 1;
  while (i >= 0 && !['user', 'out', 'text', 'ask', 'tool'].includes(ev[i].kind)) i--;
  if (i < 0) return { kind: '', text: '' };
  const kind = ev[i].kind;
  let text = ev[i].text || '';
  if (kind === 'text' || kind === 'out') {
    for (let j = i - 1; j >= 0 && ev[j].kind !== 'user'; j--) {
      if (ev[j].kind === kind) text = (ev[j].text || '') + text;
      else if (!['think', 'err', 'status', 'review'].includes(ev[j].kind)) break;
    }
  }
  text = stripAnsi(text).replace(/^[\s\S]*<\/(think|thinking|reasoning)>/i, '').replace(/<(think|thinking|reasoning)>[\s\S]*?(<\/\1>|$)/gi, '').trim();
  return { kind, text };
}

function clipText(text, max, fromEnd) {
  const flat = text.replace(/\s+/g, ' ').trim();
  if (flat.length <= max) return flat;
  if (fromEnd) {
    const cut = flat.slice(-max);
    return `…${cut.slice(Math.max(0, cut.indexOf(' ') + 1))}`;
  }
  const cut = flat.slice(0, max);
  return `${cut.slice(0, cut.lastIndexOf(' ') > max * 0.6 ? cut.lastIndexOf(' ') : max)}…`;
}

function summary(s) {
  const last = lastMessage(s);
  const ask = s.state === 'waiting' ? [...s.events].reverse().find((e) => e.kind === 'ask') : null;
  // The phone de-duplicates its flat chat list against Bionic's own chat list with these two ids;
  // a create-in session only learns its chat id through the driver's mapping file.
  const b = resolveBionicSession(s);
  return {
    id: s.id, title: s.title, harness: s.harness, cwd: s.cwd, model: s.model || s.bionicModel || '', provider: s.provider || '', thinking: s.thinking || '', permissions: s.permissions || 'ask', review: !!s.review, reviewModel: s.reviewModel || '', runningSince: s.runningSince || 0,
    createdAt: s.createdAt, updatedAt: s.updatedAt, turns: s.turns, state: s.state, seq: s.seq,
    preview: clipText(last.text, 160, true),
    summary: s.summary || '',
    reply: last.kind === 'text' || last.kind === 'out' ? last.text.slice(0, 1500) : '',
    // The most recent of text/out/err decides whether the turn ended in an error, so the phone
    // can notify "hit an error" instead of "is done" when a model call fails (e.g. a 402).
    lastError: (() => { for (let i = s.events.length - 1; i >= 0; i--) { const e = s.events[i]; if (e.kind === 'err') return stripAnsi(e.text || '').trim().slice(0, 600); if (e.kind === 'text' || e.kind === 'out') return ''; } return ''; })(),
    ask: ask ? stripAnsi(ask.text || '').trim().slice(0, 600) : '',
    bionicProject: b?.project || '', bionicSession: b?.sessionId || '',
    // Bionic only: true once the driver's history replay is in the transcript (see history_loaded).
    // Only an attach session can still be replaying; a phone-created chat (or one that already
    // fell back to create-in) has its history in this transcript from the start.
    ...(s.harness === 'bionic' ? { bionicReplayed: s.bionicMode === 'attach' ? !!s.bionicReplayed : true } : {}),
  };
}

// ---------------------------------------------------------------- chat summaries
// One-line AI summaries for the phone's chat list: each card shows what the chat is about instead of
// a fragment of the last message (Kyle: the fragment was "scuffed af"). Generated when a session
// settles (and after a replay), refreshed every few turns, cached on the session and persisted.

const SUMMARY_MIN_TURNS = 3;
const SUMMARY_COOLDOWN_MS = 60_000;

function summaryDigest(s) {
  const parts = [];
  for (let i = s.events.length - 1; i >= 0 && parts.length < 30; i--) {
    const e = s.events[i];
    if (!['user', 'text', 'tool'].includes(e.kind)) continue;
    const text = stripAnsi(String(e.text ?? '')).replace(/\s+/g, ' ').trim();
    if (!text) continue;
    parts.push(`${e.kind === 'user' ? 'User' : e.kind === 'tool' ? 'Tool' : 'Agent'}: ${text.slice(0, 200)}`);
  }
  // Cap the whole digest: the always-loaded helper model carries only a 2048 context, so the
  // prompt (system + title + digest) has to fit inside it even when that is the fallback.
  return parts.reverse().join('\n').slice(0, 1600);
}

function summaryEligible(s) {
  if (s.summaryBusy) return false;
  if (s.state === 'running' || s.state === 'waiting') return false; // only once the chat is quiet
  if (s.summaryAt && Date.now() - s.summaryAt < SUMMARY_COOLDOWN_MS) return false;
  if (!s.events.some((e) => e.kind === 'user' && String(e.text || '').trim())) return false; // nothing to say yet
  if (s.summary && s.turns - (s.summaryTurns || 0) < SUMMARY_MIN_TURNS) return false;
  return true;
}

function maybeSummarize(s) {
  if (summaryEligible(s)) generateSummary(s);
}

async function generateSummary(s) {
  s.summaryBusy = true;
  try {
    // The AI around these chats is Basalt (resident, OpenAI-compatible at 8080). The summary rides the
    // SAME preset Kyle has selected in the app: the resident one. Not the first id in /v1/models - on
    // 2026-12-27 the first id (qwen4) was a different weight file than his pick (qwen4-unc), so every
    // summary swapped the GPU to qwen4 and every chat turn swapped it back, endlessly. Env pin wins;
    // else the resident preset; else an already-loaded LM Studio model; else give up (a summary is
    // never worth loading a second model into his VRAM).
    let base = (process.env.BIONIC_GUARD_REVIEW_URL || 'http://127.0.0.1:8080').replace(/\/+$/, '');
    let model = String(process.env.BIONIC_GUARD_REVIEW_MODEL || '');
    if (!model) {
      try {
        const rm = await fetchJson(`${base}/v1/models`, 4000);
        const resident = ((rm.data || []).find((m) => m.status && m.status.value === 'loaded') || {}).id;
        model = String(resident || '');
      } catch { /* Basalt not answering: LM Studio below */ }
    }
    if (!model && !process.env.BIONIC_GUARD_REVIEW_MODEL) {
      // LM Studio only ever gets an ALREADY loaded model: Kyle's VRAM holds Basalt plus his desktop
      // and a cold-load for a summary would be a second model in VRAM (his rule, 2026-12-27).
      base = config.lmstudio;
      const j = await fetchJson(`${config.lmstudio}/api/v0/models`, 5000);
      const chat = (j.data || []).filter((m) => m.state === 'loaded' && (!m.type || m.type === 'llm' || m.type === 'vlm') && !isExtensionPack(m));
      model = (chat.find((m) => (m.loaded_context_length || 0) >= 8192) || chat[0] || {}).id;
    }
    if (!model) throw new Error('no summary model: no resident Basalt preset and no loaded LM Studio model');
    const r = await fetch(`${base}/v1/chat/completions`, {
      method: 'POST',
      headers: { 'content-type': 'application/json' },
      body: JSON.stringify({
        model,
        stream: false,
        max_tokens: 80,
        messages: [
          { role: 'system', content: 'You write one-line summaries of chat sessions for a phone list. Reply with exactly one sentence of at most 90 characters saying what the chat is about. No quotes, no markdown, no preamble.' },
          { role: 'user', content: `Chat title: ${s.title}\n\nRecent conversation:\n${summaryDigest(s)}` },
        ],
      }),
      // 90s: the first call may pay for loading Kyle's Qwen into memory.
      signal: AbortSignal.timeout(90000),
    });
    if (!r.ok) throw new Error(`LM Studio answered ${r.status}`);
    const body = await r.json();
    const text = String(body.choices?.[0]?.message?.content ?? '').replace(/\s+/g, ' ').trim().slice(0, 200);
    if (!text) throw new Error('the model returned an empty summary');
    s.summary = text;
    s.summaryTurns = s.turns;
    console.log(`summary(${s.id}) [${model}]: ${text}`);
    broadcastSessions();
    scheduleSave();
  } catch (e) {
    // Cooldown either way: a dead LM Studio must not turn every settle into a retry storm.
    console.error(`summary(${s.id}): ${e.message}`);
  } finally {
    s.summaryAt = Date.now();
    s.summaryBusy = false;
  }
}

// A restart leaves every quiet chat eligible for a fresh summary: work through the 40 most recent
// one at a time (a single engine; parallel completions would thrash it) so the phone's list fills
// with AI summaries on its own instead of waiting for the next settle. Deferred past module
// evaluation (the consts near here are only initialized once it finishes) and wrapped, so a
// summary bug can never take the bridge down with it.
setImmediate(async () => {
  const recent = [...sessions.values()].sort((a, b) => b.updatedAt - a.updatedAt).slice(0, 40);
  for (const s of recent) {
    try { if (summaryEligible(s)) await generateSummary(s); } catch (e) { console.error('summary sweep:', e.message); }
  }
});

function stripAnsi(s) {
  return s.replace(/\x1b\[[0-?]*[ -/]*[@-~]|\x1b\][^\x07\x1b]*(\x07|\x1b\\)|\x1b[@-Z\\-_]/g, '');
}

function pushEvent(s, ev) {
  ev.seq = ++s.seq;
  // A driver event carrying the Bionic entry's own createdTimestamp keeps it: replayed history must
  // stamp messages with when they were really sent, not when the phone opened the chat.
  ev.ts = Number.isFinite(ev.ts) && ev.ts > 0 ? ev.ts : Date.now();
  s.events.push(ev);
  if (s.events.length > MAX_EVENTS) s.events.splice(0, s.events.length - MAX_EVENTS);
  s.updatedAt = ev.ts;
  broadcastEvent(s, ev);
  scheduleSave();
  markTranscript(s);
}

function setState(s, state) {
  if (s.state === state) return;
  if (state === 'running' && s.state !== 'waiting') s.runningSince = Date.now();
  if (state === 'idle' || state === 'exited') s.runningSince = 0;
  s.state = state;
  s.updatedAt = Date.now();
  broadcastSessions();
  scheduleSave();
}

function createSession({ harness, cwd, model, provider, title, permissions, review }) {
  const h = harnessList().find((x) => x.id === harness);
  if (!h) throw new Error(`Unknown harness: ${harness}`);
  const reason = unavailableReason(h);
  if (reason) throw new Error(`${h.name || h.id}: ${reason}`);
  if (h.requiresModel && !model) throw new Error(`${h.name || h.id} needs a model`);
  const providers = providersOf(h);
  const backend = providers.includes(provider) ? provider : providers[0] || '';
  const dir = insideRoots(cwd || realRoots()[0] || os.homedir());
  if (!dir || !safeIsDir(dir)) throw new Error(`${cwd} is missing or outside the folders this bridge allows ("roots" in ${configPath})`);
  const id = crypto.randomBytes(6).toString('hex');
  const now = Date.now();
  const s = {
    id, harness: h.id, cwd: dir, model: model || '', provider: backend, permissions: permissions === 'auto' ? 'auto' : 'ask', review: review !== false && h.mode === 'rpc', reviewModel: '', reviewProvider: '', turns: 0, state: 'idle', seq: 0, events: [],
    title: (title || '').trim() || `${h.name || h.id} · ${path.basename(dir)}`,
    createdAt: now, updatedAt: now,
  };
  sessions.set(id, s);
  const prov = providerInfo(backend);
  const via = prov ? ` (${prov.label})` : '';
  pushEvent(s, { kind: 'status', text: `Session created: ${h.name || h.id} in ${dir}${model ? ` with ${model}${via}` : ''}` });
  // interactive harnesses need their one long-lived process at once; a native OpenCode chat starts its private
  // server now too, so its first boot (about 5 s on a brand-new data folder) happens while the user types.
  if (h.mode === 'interactive' || h.native === 'opencode') startProcess(s, h, null);
  broadcastSessions();
  return s;
}

// ---------------------------------------------------------------- structured output for turn-mode harnesses

// A harness definition opts in with `output: { format: "jsonl", ... }` (see harnesses.example.json for a working shape).
// Each stdout line is JSON; output.rules map a record to transcript events with dot paths ("a.b.c", "a|b" tries alternatives):
//   { match: "text", path: "type", emit: { kind: "text", text: "part.text" } }
//   emit kinds: text, think, tool (toolId, tool, text, args), toolres (toolId, tool, text, isError), err, status, out.
//   isError accepts "truthy:<path>" / "nonzero:<path>". A record no rule matches goes to plain output when fallback is "out" (default).
//   endOn: { field, equals, afterMs } ends the turn (kills the lingering process) after a terminal record, for CLIs that print a final event and stay alive.
function pickPath(obj, spec) {
  if (typeof spec !== 'string') return undefined;
  for (const alt of spec.split('|')) {
    let cur = obj;
    for (const key of alt.split('.')) {
      if (cur == null) { cur = undefined; break; }
      cur = cur[key];
    }
    if (cur !== undefined && cur !== null && cur !== '') return cur;
  }
  return undefined;
}

function adapterText(v) {
  if (v == null) return '';
  if (typeof v === 'string') return v;
  try { return JSON.stringify(v); } catch { return String(v); }
}

function adapterBool(rec, spec) {
  if (!spec) return false;
  if (typeof spec === 'boolean') return spec;
  const m = /^(nonzero|truthy):(.*)$/.exec(String(spec));
  if (m) {
    const v = pickPath(rec, m[2]);
    return m[1] === 'nonzero' ? Number.isFinite(Number(v)) && Number(v) !== 0 : !!v;
  }
  return !!pickPath(rec, spec);
}

function adapterMatch(rule, rec) {
  const got = pickPath(rec, rule.path || 'type');
  if (rule.equals !== undefined) return Array.isArray(rule.equals) ? rule.equals.includes(got) : got === rule.equals;
  return Array.isArray(rule.match) ? rule.match.includes(got) : got === rule.match;
}

function turnAdapter(h) {
  const o = h && h.output;
  return o && o.format === 'jsonl' && Array.isArray(o.rules) && o.rules.length ? o : null;
}

function emitAdapter(s, p, rec, rule) {
  const emits = Array.isArray(rule.emit) ? rule.emit : [rule.emit];
  for (const e of emits) {
    if (!e || !e.kind) continue;
    const text = (spec) => adapterText(pickPath(rec, spec));
    if (e.kind === 'text' || e.kind === 'think') {
      const t = text(e.text);
      if (t) pushEvent(s, { kind: e.kind, text: t });
    } else if (e.kind === 'tool') {
      const id = text(e.toolId) || `t${++p.adapterToolSeq}`;
      const name = text(e.tool) || 'tool';
      const argsRaw = pickPath(rec, e.args);
      let args = '';
      if (argsRaw !== undefined && argsRaw !== null) { try { args = argsToJson(argsRaw); } catch { args = ''; } }
      p.openTool = { id, name };
      pushEvent(s, { kind: 'tool', toolId: id, tool: name, text: text(e.text), ...(args ? { args } : {}) });
    } else if (e.kind === 'toolres') {
      const id = text(e.toolId) || (p.openTool ? p.openTool.id : '');
      const name = text(e.tool) || (p.openTool ? p.openTool.name : 'tool');
      pushEvent(s, { kind: 'toolres', toolId: id, tool: name, isError: adapterBool(rec, e.isError), text: text(e.text) });
      if (p.openTool && p.openTool.id === id) p.openTool = null;
    } else if (e.kind === 'err') {
      const t = text(e.text);
      if (t) pushEvent(s, { kind: 'err', text: t + '\n' });
    } else if (e.kind === 'status') {
      const t = text(e.text);
      if (t) pushEvent(s, { kind: 'status', text: t });
    } else if (e.kind === 'out') {
      const t = text(e.text);
      if (t) pushEvent(s, { kind: 'out', text: t + '\n' });
    }
  }
}

function adapterLineHandler(s, p, h) {
  const o = h.output;
  const fallback = o.fallback === 'ignore' ? 'ignore' : 'out';
  const plain = (raw) => { if (fallback === 'out' && raw) pushEvent(s, { kind: 'out', text: raw + '\n' }); };
  let partial = '';
  const handleRecord = (rec, raw) => {
    const rule = o.rules.find((r) => adapterMatch(r, rec));
    if (rule) emitAdapter(s, p, rec, rule);
    else plain(raw);
    const end = o.endOn;
    if (end && !p.endTimer && pickPath(rec, end.field || 'type') === end.equals) {
      // Some CLIs print their final event and then linger; end the turn once the process has had time to exit on its own.
      p.endTimer = setTimeout(() => { if (procs.get(s.id) === p && p.child.exitCode === null) quietKill(p); }, Number(end.afterMs) || 4000);
      if (p.endTimer.unref) p.endTimer.unref();
    }
  };
  p.adapterFlush = () => {
    if (!partial.trim()) { partial = ''; return; }
    const raw = partial; partial = '';
    try { handleRecord(JSON.parse(raw), raw); } catch { plain(raw); }
  };
  return (chunk) => {
    const lines = (partial + chunk.toString('utf8')).split('\n');
    partial = lines.pop();
    for (const rawLine of lines) {
      const raw = rawLine.replace(/\r$/, '');
      if (!raw.trim()) continue;
      let rec;
      try { rec = JSON.parse(raw); } catch { plain(raw); continue; }
      if (rec && typeof rec === 'object') handleRecord(rec, raw);
      else plain(raw);
    }
  };
}

function startProcess(s, harness, prompt) {
  if (harness && harness.native === 'opencode') return ocStart(s, harness, prompt);
  const h = withBackend(harness, s.provider);
  const prov = providerInfo(s.provider) || { v1: '', root: '', key: '' };
  const vars = { prompt: prompt ?? '', model: s.model, provider: s.provider || '', providerUrl: prov.v1, providerRoot: prov.root, providerKey: prov.key, thinking: s.thinking || '', session: s.id, cwd: s.cwd, ollama: config.ollama, lmstudio: config.lmstudio };
  const rpc = h.mode === 'rpc';
  if ((h.args || []).includes('{piPermissionExtension}')) {
    try { vars.piPermissionExtension = piPermissionExtension(); } catch (e) {
      pushEvent(s, { kind: 'err', text: `Could not write the permission extension: ${e.message}\n` });
      return null;
    }
  }
  if (h.piProvider && s.model) {
    try {
      const spec = {
        key: fill(h.piProvider.key || '', vars),
        baseUrl: fill(h.piProvider.baseUrl || '', vars),
        apiKey: fill(h.piProvider.apiKey || '', vars),
        api: h.piProvider.api || 'openai-completions',
      };
      const file = ensurePiModel(spec, s.model, vars, visionModels.has(`${s.provider}/${s.model}`));
      if (file) pushEvent(s, { kind: 'status', text: `Added ${spec.key}/${s.model} to ${file}` });
    } catch (e) {
      pushEvent(s, { kind: 'err', text: `${e.message}\n` });
    }
  }
  const template = h.mode === 'turn' && s.turns > 0 && h.continueArgs ? h.continueArgs : h.args || [];
  let cmd = which(h.command) || h.command;
  let args = buildArgs(template, h, vars);
  // Bionic chats opened from the hub: the driver gets the Bionic ids instead of a folder.
  const bionicMode = h.id === 'bionic' && (s.bionicMode === 'attach' || s.bionicMode === 'create-in');
  if (bionicMode) {
    const driver = (h.args || []).find((a) => /bionic-driver\.mjs$/i.test(a)) || BIONIC_DRIVER;
    args = s.bionicMode === 'attach' ? [driver, '--attach', s.bionicProject, s.bionicSession] : [driver, '--create-in', s.bionicProject];
  }
  if (h.pty) [cmd, args] = wrapPty(cmd, args);
  try {
    [cmd, args] = resolveLaunch(cmd, args);
  } catch (e) {
    pushEvent(s, { kind: 'exit', code: -1, text: e.message });
    setState(s, h.mode === 'interactive' ? 'exited' : 'idle');
    return null;
  }
  const interactive = h.mode === 'interactive';
  const stdinMode = h.stdin || (interactive || rpc || h.pty ? 'pipe' : 'ignore');
  const env = buildEnv(h, vars);
  if (rpc) {
    env.HARNESS_REMOTE_PERMISSIONS = s.permissions === 'auto' ? 'auto' : 'ask';
    env.HARNESS_REMOTE_CONTROL = controlPath(s);
    writeControl(s);
  }
  if (bionicMode) {
    env.BIONIC_ATTACH_PROJECT = s.bionicProject;
    if (s.bionicSession) env.BIONIC_ATTACH_SESSION = s.bionicSession;
    if (s.bionicReplayed) env.BIONIC_NO_REPLAY = '1'; // the history is already in this transcript
    // A driver that continues a chat this transcript already has first sends what Bionic did after the last
    // chat content its previous driver delivered (it was dead meanwhile: bridge restart, crash), without
    // repeating the phone's own last messages. The driver ignores both when it replays or creates a chat.
    // The point is the newest of two clocks: the sync record's wall clock, and the last content event's ts.
    // Bionic stamps an entry's createdTimestamp when the turn finalizes, which can land a few ms after the
    // bridge received the entry's last delta: a driver restarting from syncedAt alone re-delivered that
    // boundary entry once ("Caught up on 1…" beside the reply it had just streamed, Game Inquiry 12/26).
    // The last content event's ts (flush/settle clock, at or after finalization) floors the point so the
    // boundary entry is never caught up a second time. Status notes are skipped: they say nothing about
    // which entries the transcript has.
    let lastContentTs = 0;
    for (let i = s.events.length - 1; i >= 0; i--) {
      const e = s.events[i];
      if (e.kind !== 'status' && e.ts > 0) { lastContentTs = e.ts; break; }
    }
    const since = Math.max(s.bionicSyncedAt || 0, lastContentTs);
    if (since) env.BIONIC_CATCH_UP_SINCE = String(since);
    const recent = s.events.filter((e) => e.kind === 'user' && typeof e.text === 'string' && e.text.trim()).slice(-3).map((e) => e.text.slice(0, 2000));
    if (recent.length) env.BIONIC_RECENT_USER = JSON.stringify(recent);
    if (s.bionicMode === 'create-in') { // a new chat can carry a model + effort; an existing chat changes them in place
      if (s.bionicModel) env.BIONIC_NEW_MODEL = s.bionicModel;
      if (s.bionicEffort) env.BIONIC_NEW_EFFORT = s.bionicEffort;
    }
  }
  if (h.pty) env.TERM = env.TERM && env.TERM !== 'dumb' ? env.TERM : 'xterm-256color';

  let child;
  try {
    child = spawn(cmd, args, { cwd: s.cwd, env, stdio: [stdinMode, 'pipe', 'pipe'], detached: !IS_WIN, windowsHide: true });
  } catch (e) {
    pushEvent(s, { kind: 'err', text: `Failed to start ${h.command}: ${e.message}\n` });
    setState(s, 'idle');
    return null;
  }

  const p = { child, harness: h, rpc, buf: { out: '', err: '' }, flushTimer: null, waitTimer: null, tail: '', adapterToolSeq: 0 };
  procs.set(s.id, p);
  if (!rpc) setState(s, 'running');
  const flush = () => {
    p.flushTimer = null;
    for (const kind of ['out', 'err']) {
      if (!p.buf[kind]) continue;
      const text = p.buf[kind];
      p.buf[kind] = '';
      pushEvent(s, { kind, text });
      p.tail = (p.tail + stripAnsi(text)).slice(-400);
    }
    if (rpc) return;
    if (s.state === 'waiting') setState(s, 'running');
    clearTimeout(p.waitTimer);
    p.waitTimer = setTimeout(() => {
      if (procs.get(s.id) === p && !child.killed && child.exitCode === null && WAITING_RE.test(p.tail.replace(/\s+$/, ' ').trimEnd())) {
        setState(s, 'waiting');
      }
    }, WAITING_MS);
  };
  const onData = (kind) => (chunk) => {
    p.buf[kind] += chunk.toString('utf8');
    if (!p.flushTimer) p.flushTimer = setTimeout(flush, FLUSH_MS);
  };
  // ignoreStderr: regexes for expected noise lines, matched per complete line.
  const ignore = (h.ignoreStderr || []).map((r) => new RegExp(r));
  const noise = (line) => ignore.some((r) => r.test(stripAnsi(line).replace(/\r$/, '')));
  p.errPartial = '';
  const onErr = (chunk) => {
    if (!ignore.length) return onData('err')(chunk);
    const lines = (p.errPartial + chunk.toString('utf8')).split('\n');
    p.errPartial = lines.pop();
    const kept = lines.filter((l) => !noise(l));
    if (kept.length) onData('err')(kept.join('\n') + '\n');
  };
  if (rpc) {
    const onRecord = piRecordHandler(s, p);
    let line = '';
    child.stdout.on('data', (chunk) => {
      const parts = (line + chunk.toString('utf8')).split('\n');
      line = parts.pop();
      for (const raw of parts) {
        const text = raw.replace(/\r$/, '');
        if (!text.trim()) continue;
        let o;
        try { o = JSON.parse(text); } catch { onData('out')(text + '\n'); continue; }
        try { onRecord(o); } catch (e) { pushEvent(s, { kind: 'err', text: `Could not handle a pi event: ${e.message}\n` }); }
      }
    });
  } else if (turnAdapter(h)) {
    // Structured turn output (e.g. opencode's JSONL): records become text/think/tool/toolres events instead of raw text.
    child.stdout.on('data', adapterLineHandler(s, p, h));
  } else {
    child.stdout.on('data', onData('out'));
  }
  child.stderr.on('data', onErr);
  child.stdin?.on('error', () => {});
  let done = false;
  const finish = (code, signal, failure) => {
    if (done) return;
    done = true;
    if (p.errPartial && !noise(p.errPartial)) p.buf.err += p.errPartial;
    p.errPartial = '';
    clearTimeout(p.flushTimer);
    flush();
    clearTimeout(p.waitTimer);
    clearTimeout(p.endTimer);
    if (p.adapterFlush) p.adapterFlush();
    if (p.streamFlush) p.streamFlush();
    if (s.activity) { s.activity = null; broadcastActivity(s); }
    if (procs.get(s.id) === p) procs.delete(s.id);
    const text = failure ? `Failed to start ${h.command}: ${failure}` : p.stopped || signal ? 'Stopped' : `Session ended (code ${code})`;
    // Close a top-level tool call that never got tool_execution_end (process exited mid-call),
    // so the app gets a terminal result instead of showing it as running forever.
    if (p.openTool) {
      pushEvent(s, { kind: 'toolres', toolId: p.openTool.id, tool: p.openTool.name, isError: false, text: 'Finished (no output recorded)' });
      p.openTool = null;
    }
    if (!p.quiet) pushEvent(s, { kind: 'exit', code: failure ? -1 : code ?? null, text });
    setState(s, interactive ? 'exited' : 'idle');
    saveNow(); // the flush above must survive this exit: subscribe answers from the persisted list
    if (p.restartWith != null && sessions.has(s.id)) {
      const next = p.restartWith;
      setImmediate(() => { if (!procs.get(s.id) && startProcess(s, harness, next)) s.turns++; });
    } else if (!interactive && !rpc && s.queue && s.queue.length && !p.stopped && sessions.has(s.id)) {
      const next = s.queue.shift();
      setImmediate(() => { if (!procs.get(s.id) && startProcess(s, harness, next)) s.turns++; });
    }
  };
  child.on('error', (e) => {
    if (child.pid === undefined) finish(null, null, e.message);
    else pushEvent(s, { kind: 'err', text: `Process error: ${e.message}\n` });
  });
  child.on('close', (code, signal) => finish(code, signal, null));
  return p;
}

// ---------------------------------------------------------------- Bionic hub (all projects and chats)

function bionicHarness() {
  const h = harnessList().find((x) => x.id === 'bionic');
  if (!h) throw new Error('The Bionic harness is not configured on this bridge');
  const reason = unavailableReason(h);
  if (reason) throw new Error(`Bionic: ${reason}`);
  return h;
}

// The drivers' bridge session -> Bionic chat map. Read often (the session list resolves every Bionic session),
// so it is cached until the file changes. An unreadable file keeps the last good copy.
let bionicMapCache = { key: '', at: 0, map: {} };
function readBionicMap() {
  const mapFile = path.join(path.dirname(configPath), 'bionic-sessions.json');
  try {
    const st = fs.statSync(mapFile);
    const key = `${st.mtimeMs}:${st.size}`;
    if (key !== bionicMapCache.key || Date.now() - bionicMapCache.at > 5000) {
      const map = JSON.parse(fs.readFileSync(mapFile, 'utf8'));
      bionicMapCache = { key, at: Date.now(), map: map && typeof map === 'object' ? map : {} };
    }
    return bionicMapCache.map;
  } catch (e) {
    if (e.code === 'ENOENT') { bionicMapCache = { key: '', at: 0, map: {} }; return {}; }
    return bionicMapCache.map;
  }
}

// A bionic-create session gets its Bionic chat id from the driver's map (keyed by the control file);
// a bionic-open (attach) session has it directly. Resolve either way.
function resolveBionicSession(s) {
  if (s.bionicSession) return { project: s.bionicProject, sessionId: s.bionicSession };
  const v = readBionicMap()[`control-${s.id}.json`];
  if (v && v.sessionId) return { project: v.project || s.bionicProject, sessionId: v.sessionId };
  return null;
}

// Every bridge session on one Bionic chat: opened from the hub (attach), created on the phone (create-in), or both.
function bionicSessionsOnChat(project, sessionId) {
  if (!project || !sessionId) return [];
  return [...sessions.values()].filter((x) => {
    if (x.harness !== 'bionic') return false;
    const b = resolveBionicSession(x);
    return !!b && b.project === project && b.sessionId === sessionId;
  });
}

// Gives every bridge session on a Bionic chat (plus `extra`) the chat's current name. Only sessions whose
// title differs are touched. Returns the sessions it changed. Legacy folder-mode sessions (no bionicMode, their
// Bionic chat carries a pinned "Harness Remote" name) keep their own title.
const bionicNamed = (x) => x.bionicMode === 'attach' || x.bionicMode === 'create-in';
function applyBionicName(project, sessionId, name, extra = []) {
  const title = String(name ?? '').trim().slice(0, 120);
  if (!title) return [];
  const onChat = bionicSessionsOnChat(project, sessionId).filter(bionicNamed);
  for (const x of extra) if (x && !onChat.includes(x)) onChat.push(x);
  const changed = onChat.filter((x) => x.title !== title);
  for (const x of changed) { x.title = title; markTranscript(x); }
  if (changed.length) { broadcastSessions(); scheduleSave(); }
  return changed;
}

// What a --list shows for a chat nobody named yet (or one an older driver pinned): not a real name.
const BIONIC_UNNAMED = new Set(['Untitled chat', 'New chat', 'Harness Remote chat']);

// Last model/effort seen for each Bionic chat (from --list and the status probes), keyed "project\nchat".
// A bridge session created for the chat (attach or create-in) is seeded from it, so a cold open shows the
// model and effort in the header on the first frame instead of just "Bionic" with no effort.
const bionicChatMeta = new Map();
const bionicMetaKey = (project, sessionId) => `${project}\n${sessionId}`;
function rememberBionicChatMeta(project, sessionId, model, effort) {
  if (!project || !sessionId) return;
  const key = bionicMetaKey(project, sessionId);
  const cur = bionicChatMeta.get(key) || {};
  const m = typeof model === 'string' && model ? model : (cur.model || '');
  const e = typeof effort === 'string' ? effort : (cur.effort || '');
  bionicChatMeta.set(key, { model: m, effort: e });
}
function recordBionicListMeta(sessionsByProject) {
  if (!sessionsByProject || typeof sessionsByProject !== 'object') return;
  for (const [project, chats] of Object.entries(sessionsByProject)) {
    if (!Array.isArray(chats)) continue;
    for (const ch of chats) {
      if (!ch || !ch.id) continue;
      rememberBionicChatMeta(project, String(ch.id), typeof ch.model === 'string' ? ch.model : '', typeof ch.effort === 'string' ? ch.effort : '');
    }
  }
}
// Bring every open Bionic bridge session's model and effort up to date with the list. Returns how many fields changed.
function applyBionicListMeta(sessionsByProject) {
  if (!sessionsByProject || typeof sessionsByProject !== 'object') return 0;
  let changed = 0;
  for (const x of [...sessions.values()]) {
    if (x.harness !== 'bionic') continue;
    const b = resolveBionicSession(x);
    if (!b || !b.project || !b.sessionId) continue;
    const chats = sessionsByProject[b.project];
    const chat = Array.isArray(chats) ? chats.find((ch) => ch && ch.id === b.sessionId) : null;
    if (!chat) continue;
    if (typeof chat.model === 'string' && chat.model && chat.model !== x.model) { x.model = chat.model; changed++; }
    if (typeof chat.effort === 'string' && chat.effort !== (x.thinking || '')) { x.thinking = chat.effort; changed++; }
  }
  return changed;
}

// A --list carries every chat's current name: bring each bridge session whose chat is listed up to date.
// This covers renames done in the Bionic app while no driver was attached to the chat.
function applyBionicListNames(sessionsByProject) {
  if (!sessionsByProject || typeof sessionsByProject !== 'object') return 0;
  let changed = 0;
  const seen = new Set();
  for (const x of [...sessions.values()]) {
    if (x.harness !== 'bionic' || !bionicNamed(x)) continue;
    const b = resolveBionicSession(x);
    if (!b || !b.project || !b.sessionId) continue;
    const key = `${b.project}\n${b.sessionId}`;
    if (seen.has(key)) continue;
    seen.add(key);
    const chats = sessionsByProject[b.project];
    const chat = Array.isArray(chats) ? chats.find((ch) => ch && ch.id === b.sessionId) : null;
    const name = chat ? String(chat.name ?? '').trim() : '';
    if (!name || BIONIC_UNNAMED.has(name)) continue;
    changed += applyBionicName(b.project, b.sessionId, name).length;
  }
  return changed;
}

// One --list at a time for name syncs (the main list asks whenever it opens). Each one starts a driver that reads
// every project's chats, so a recent sync is reused for a minute unless the user asked (`force`, Refresh).
let bionicNameSync = null, bionicNameSyncAt = 0;
function syncBionicNames(force = false) {
  if (bionicNameSync) return bionicNameSync;
  if (Date.now() - bionicNameSyncAt < (force ? 3000 : 60000)) return Promise.resolve(0);
  if (![...sessions.values()].some((x) => x.harness === 'bionic')) return Promise.resolve(0);
  bionicNameSync = (async () => {
    const r = await bionicOneShot(['--list']);
    if (!r.ok) throw new Error(r.error);
    if (Array.isArray(r.effortLevels) && r.effortLevels.length) bionicEffortLevels = r.effortLevels.map(String);
    bionicNameSyncAt = Date.now();
    recordBionicListMeta(r.sessionsByProject);
    if (applyBionicListMeta(r.sessionsByProject)) { broadcastSessions(); scheduleSave(); }
    return applyBionicListNames(r.sessionsByProject);
  })().finally(() => { bionicNameSync = null; });
  return bionicNameSync;
}

// Rename / move / side-chat work either from an open bridge session (msg.id) or straight from the
// Bionic hub, where the chat is not a bridge session yet (msg.project + msg.session).
function bionicTarget(msg, need) {
  if (msg.id) {
    const s = need(msg.id);
    if (s.harness !== 'bionic') throw new Error('This is not a Bionic chat');
    const b = resolveBionicSession(s);
    if (!b) throw new Error('The Bionic chat for this session has not been created yet');
    return { s, project: b.project, sessionId: b.sessionId };
  }
  const project = String(msg.project ?? '').trim();
  const sessionId = String(msg.session ?? '').trim();
  if (!project || !sessionId) throw new Error('Pick a Bionic chat first');
  return { s: null, project, sessionId };
}

// Point this bridge session's driver map at a Bionic chat (same file the driver writes on attach).
// Needed when Bionic changes the id behind our back (a cross-project move re-IDs the chat).
function setBionicSessionInMap(sessionId, project, bionicId) {
  try {
    const mapFile = path.join(path.dirname(configPath), 'bionic-sessions.json');
    let map = {};
    // A missing map just starts empty; an unreadable one is left alone (it holds other sessions' chats).
    try { map = JSON.parse(fs.readFileSync(mapFile, 'utf8')); } catch (e) { if (e.code !== 'ENOENT') throw e; }
    map[`control-${sessionId}.json`] = { project, sessionId: bionicId, at: Date.now() };
    const tmp = `${mapFile}.${process.pid}.tmp`;
    fs.writeFileSync(tmp, JSON.stringify(map, null, 2));
    fs.renameSync(tmp, mapFile);
    bionicMapCache = { key: '', at: 0, map: {} }; // re-read on the next lookup
  } catch (e) { console.error(`Bionic: could not update the session map: ${e.message}`); }
}

// Forget this bridge session's Bionic chat mapping. onlyIfId guards against dropping a newer binding
// when a late message about an older chat arrives.
function dropBionicSessionInMap(sessionId, onlyIfId) {
  try {
    const mapFile = path.join(path.dirname(configPath), 'bionic-sessions.json');
    let map;
    try { map = JSON.parse(fs.readFileSync(mapFile, 'utf8')); } catch (e) { if (e.code === 'ENOENT') return; throw e; }
    const key = `control-${sessionId}.json`;
    const cur = map[key];
    if (!cur || (onlyIfId && cur.sessionId !== onlyIfId)) return;
    delete map[key];
    const tmp = `${mapFile}.${process.pid}.tmp`;
    fs.writeFileSync(tmp, JSON.stringify(map, null, 2));
    fs.renameSync(tmp, mapFile);
    bionicMapCache = { key: '', at: 0, map: {} };
  } catch (e) { console.error(`Bionic: could not update the session map: ${e.message}`); }
}

// Mappings for bridge sessions that no longer exist are dead weight (the map had gathered ~60 of
// them): prune them when the bridge starts, before any driver reads the map.
function pruneBionicSessionMap() {
  try {
    const mapFile = path.join(path.dirname(configPath), 'bionic-sessions.json');
    const map = JSON.parse(fs.readFileSync(mapFile, 'utf8'));
    let dropped = 0;
    for (const k of Object.keys(map)) {
      const m = /^control-(.+)\.json$/.exec(k);
      if (m && !sessions.has(m[1])) { delete map[k]; dropped++; }
    }
    if (!dropped) return;
    const tmp = `${mapFile}.${process.pid}.tmp`;
    fs.writeFileSync(tmp, JSON.stringify(map, null, 2));
    fs.renameSync(tmp, mapFile);
    bionicMapCache = { key: '', at: 0, map: {} };
    console.log(`bionic map: pruned ${dropped} mapping${dropped === 1 ? '' : 's'} of deleted sessions`);
  } catch (e) { if (e.code !== 'ENOENT') console.error(`bionic map prune: ${e.message}`); }
}

// A Bionic chat on the phone is only live while its driver runs. Drivers stop with the bridge (restart,
// update) or on a crash, and used to come back only with the next message from the phone, so an open chat sat
// on "idle" while the conversation went on in Bionic. Opening the chat on the phone (subscribe, also sent
// again on every reconnect) restarts its driver, which catches up on what it missed and follows it live.
function reviveBionic(s) {
  if (s.harness !== 'bionic' || procs.get(s.id) || !sessions.has(s.id)) return false;
  if (s.bionicMode !== 'attach' && s.bionicMode !== 'create-in') return false; // folder-mode chats start on the next message
  const b = resolveBionicSession(s);
  // No Bionic chat yet, or one the driver would not take (it continues only a mapped chat of this project and
  // creates a new one otherwise): just looking must never create a chat.
  if (!b || (s.bionicMode === 'create-in' && b.project !== s.bionicProject)) return false;
  let h;
  try { h = bionicHarness(); } catch { return false; } // not configured or not available: the next message says why
  startProcess(s, h, null);
}

// Queued messages the phone sent while a chat ran live in the driver (and bionic-pending.json) until the
// run settles, or until a driver next attaches. A driver killed while the phone is offline (bridge
// restart, crash) leaves the item waiting for a reconnect: the turn finished in Bionic and nothing sent
// it (Kyle, 2026-12-31: queued a message, disconnected, it sat 20 min until the phone came back). Sweep
// the pending file and revive the session's driver so it delivers on its own, phone or no phone.
function pendingSessionIds() {
  let m;
  try { m = JSON.parse(fs.readFileSync(path.join(path.dirname(configPath), 'bionic-pending.json'), 'utf8')); } catch { return []; }
  const ids = [];
  for (const [key, v] of Object.entries(m || {})) {
    const match = /^control-(.+)\.json$/.exec(key);
    if (match && v && Array.isArray(v.items) && v.items.length) ids.push(match[1]);
  }
  return ids;
}
function drainPendingSessions(why) {
  for (const id of pendingSessionIds()) {
    const s = sessions.get(id);
    if (!s || s.harness !== 'bionic' || procs.get(id)) continue; // a live driver drains its own queue at settle
    try { if (reviveBionic(s)) console.log(`pending queue ${id} (${why}): revived its driver to deliver it`); } catch (e) { console.error(`pending queue ${id}: ${e.message}`); }
  }
}
setInterval(() => drainPendingSessions('periodic'), 20000).unref();
setTimeout(() => drainPendingSessions('startup'), 1500).unref();
// ---------------------------------------------------------------- bionic run-state watcher

// A Bionic chat is only live on the phone while its driver runs, and drivers die with the bridge
// (they come back only when the phone opens the chat). So after any bridge restart every chat
// reads idle until opened, and its updatedAt freezes: the list shows the wrong state and the
// wrong order. One long-lived watcher driver (--watch-states) covers all projects of the bridge's
// Bionic chats: it reports run-state changes and updatedAt polls, and this applies them to every
// Bionic session that has NO live driver (a session with one owns its own state through events).
const IDLE_RUN_RE = /^(idle|stopped|errored|error|finished|done|completed|interrupted)$/i;
const watcher = { child: null, key: '', timer: null, backoffUntil: 0, runState: new Map(), updated: new Map() };

function watcherProjects() {
  const set = new Set();
  for (const s of sessions.values()) {
    if (s.harness !== 'bionic' || (s.bionicMode !== 'attach' && s.bionicMode !== 'create-in')) continue;
    const b = resolveBionicSession(s);
    if (b && b.project) set.add(b.project);
  }
  return [...set].sort();
}

function watcherEnsure() {
  const projects = watcherProjects();
  const key = projects.join(',');
  if (watcher.child) {
    if (key === watcher.key) return; // same set: keep it
    try { watcher.child.kill(); } catch {}
    watcher.child = null;
  }
  if (!projects.length || Date.now() < watcher.backoffUntil) return;
  let h;
  try { h = bionicHarness(); } catch { return; } // bionic not configured: nothing to watch
  const driver = (h.args || []).find((a) => /bionic-driver\.mjs$/i.test(a)) || BIONIC_DRIVER;
  let child;
  try {
    child = spawn(process.execPath, [driver, '--watch-states', ...projects], { env: buildEnv(h, {}), stdio: ['ignore', 'pipe', 'pipe'], windowsHide: true });
  } catch {
    watcher.backoffUntil = Date.now() + 60000;
    return;
  }
  watcher.child = child;
  watcher.key = key;
  let buf = '';
  child.stdout.on('data', (d) => {
    buf += d;
    let i;
    while ((i = buf.indexOf('\n')) >= 0) {
      const line = buf.slice(0, i).trim();
      buf = buf.slice(i + 1);
      if (!line) continue;
      try { watcherLine(JSON.parse(line)); } catch {}
    }
  });
  child.stderr.on('data', () => {}); // watcher diagnostics, not for the phone
  child.on('exit', () => {
    if (watcher.child !== child) return;
    watcher.child = null;
    watcher.backoffUntil = Date.now() + (child.exitCode === 0 ? 5000 : 30000); // Bionic down: back off
  });
}

function watcherLine(o) {
  if (o.type === 'states') {
    for (const [sid, st] of o.runs || []) watcher.runState.set(sid, st);
  } else if (o.type === 'updates') {
    for (const c of o.chats || []) if (c && c.id && c.updatedAt) watcher.updated.set(c.id, c.updatedAt);
  } else return; // watch_error and anything else: ignore
  applyWatchStates();
}

function applyWatchStates() {
  let changed = false;
  for (const s of sessions.values()) {
    if (s.harness !== 'bionic' || procs.get(s.id)) continue; // a live driver owns this session's state
    const b = resolveBionicSession(s);
    if (!b) continue;
    const st = watcher.runState.get(b.sessionId);
    if (st !== undefined && (s.state === 'idle' || s.state === 'running')) {
      const want = IDLE_RUN_RE.test(st) ? 'idle' : 'running';
      if (s.state !== want) { setState(s, want); changed = true; }
    }
    const up = watcher.updated.get(b.sessionId);
    if (up && up > (s.updatedAt || 0)) { s.updatedAt = up; changed = true; }
  }
  if (changed) { broadcastSessions(); scheduleSave(); }
}

function watcherStop() {
  clearTimeout(watcher.timer);
  watcher.timer = null;
  if (watcher.child) { try { watcher.child.kill(); } catch {} watcher.child = null; }
  watcher.key = '';
}


// Runs the driver in a one-shot mode and returns its final {"type":"result"} record.
// Bionic built-in slash commands per chat, cached 60s: the driver one-shot is fast, but
// refetching on every chat open for a list that only changes when Bionic's modules do is waste.
const bionicBuiltinsCache = new Map();

function bionicOneShot(args, timeoutMs = 30000) {
  const h = bionicHarness();
  const driver = (h.args || []).find((a) => /bionic-driver\.mjs$/i.test(a)) || BIONIC_DRIVER;
  return new Promise((resolve) => {
    let out = '', err = '', done = false, timer = null;
    const finish = (r) => { if (!done) { done = true; clearTimeout(timer); resolve(r); } };
    const tail = () => { const t = stripAnsi(err).trim(); return t ? ` (${t.slice(-400)})` : ''; };
    let child;
    try {
      child = spawn(process.execPath, [driver, ...args], { env: buildEnv(h, {}), stdio: ['ignore', 'pipe', 'pipe'], windowsHide: true });
    } catch (e) {
      return finish({ ok: false, error: `Could not start the Bionic driver: ${e.message}` });
    }
    timer = setTimeout(() => { try { child.kill(); } catch {} finish({ ok: false, error: `Bionic did not answer within ${timeoutMs / 1000}s${tail()}` }); }, timeoutMs);
    child.stdout.on('data', (d) => { out += d; });
    child.stderr.on('data', (d) => { err += d; });
    child.on('error', (e) => finish({ ok: false, error: `Could not start the Bionic driver: ${e.message}` }));
    child.on('close', (code) => {
      const last = out.split('\n').map((l) => l.trim()).filter(Boolean).pop();
      let r = null;
      try { r = JSON.parse(last); } catch {}
      if (r && r.type === 'result') return finish(r);
      finish({ ok: false, error: `The Bionic driver exited with code ${code} without a result${tail()}` });
    });
  });
}

// Bionic's answer that a chat is gone for good, not that Bionic could not be reached: the same
// "Session '...' was not found." comes back from --entries and --delete-session once the chat was
// deleted (in the Bionic app, or a stale phone row opened seconds after a delete). That answer is
// definitive: the chat has no content to protect and nothing left to delete.
const BIONIC_CHAT_GONE_RE = /was not found|no such session|unknown session|does not exist/i;
function bionicChatGone(r) {
  return !!r && r.ok === false && BIONIC_CHAT_GONE_RE.test(String(r.error || ''));
}

// Does this Bionic chat still carry content? One --entries page answers it: any visible message on the
// newest page, or hasMoreBefore, means a real conversation. false also when Bionic says the chat does
// not exist any more (it cannot hold content). null = unknown (driver or Bionic did not answer).
// The delete guards below consult this, so a chat with content is never purged just because the phone's
// snapshot looked empty: that stale-empty dispose read is what wiped the "Harness Remote App Image Display
// Update" chat (f6fee2e8) on 2026-12-26 while its replay was still in flight. A chat that no longer
// exists in Bionic is the other side of that guard: treating its "was not found" as unknown kept the
// bridge session on it forever (the zombie "Untitled chat" a819cfb904c1, 2026-12-30).
async function bionicChatHasContent(project, sessionId) {
  try {
    const r = await bionicOneShot(['--entries', project, sessionId, '1'], 45000);
    if (bionicChatGone(r)) return false;
    if (!r.ok) return null;
    const n = Array.isArray(r.entries) ? r.entries.length : 0;
    return n > 0 || !!r.hasMoreBefore;
  } catch { return null; }
}

// Is this Bionic chat still in Bionic? true = it answered; false = Bionic says it does not exist;
// null = could not tell (Bionic or the driver did not answer). Sizes a bionic-open request.
async function bionicChatExists(project, sessionId) {
  try {
    const r = await bionicOneShot(['--entries', project, sessionId, '1'], 45000);
    if (r.ok) return true;
    return bionicChatGone(r) ? false : null;
  } catch { return null; }
}

// The bridge session already open on this Bionic chat: opened from the hub (attach) or created on the
// phone (create-in, found through the driver's map). A create-in session only counts while its own
// project matches: its driver creates a new chat otherwise.
function openBionicSessionFor(project, sessionId) {
  return bestBionicSession(bionicSessionsOnChat(project, sessionId)
    .filter((x) => x.bionicMode === 'attach' || (x.bionicMode === 'create-in' && x.bionicProject === project)), `${project}\n${sessionId}`);
}

// A bridge session whose process is the driver attached to (or creating) a Bionic chat.
function createBionicSession(c, msg, mode) {
  const h = bionicHarness();
  const project = msg.project;
  if (typeof project !== 'string' || !project.trim()) throw new Error('Missing Bionic project id');
  if (mode === 'attach' && (typeof msg.session !== 'string' || !msg.session.trim())) throw new Error('Missing Bionic chat id');
  // Seed model/effort from what the phone sent (its catalog row) or the last --list/status probe for this chat.
  if (mode === 'attach' && (msg.model || msg.effort)) {
    rememberBionicChatMeta(project, msg.session, typeof msg.model === 'string' ? msg.model.trim() : undefined, typeof msg.effort === 'string' ? msg.effort.trim() : undefined);
  }
  const meta = mode === 'attach' ? (bionicChatMeta.get(bionicMetaKey(project, msg.session)) || {}) : {};
  const seedModel = (typeof msg.model === 'string' && msg.model.trim()) || meta.model || '';
  const seedEffort = (typeof msg.effort === 'string' && msg.effort.trim()) || meta.effort || '';
  if (mode === 'attach') {
    // Already open on the bridge: reuse that session instead of a second copy with its own replay. That includes
    // a chat created on the phone (create-in, found through the driver's map), not only one opened from the hub.
    const open = openBionicSessionFor(project, msg.session);
    if (open) {
      c?.subs.add(open.id);
      const title = String(msg.title || '').trim();
      if (title && !BIONIC_UNNAMED.has(title)) applyBionicName(project, msg.session, title, [open]); // the hub's name is fresh
      // A session restored from disk without model/effort (or one opened before the list landed): fill the
      // blanks from the seed so the header is right at once; the driver's status probe refines it after.
      let filled = false;
      if (!open.model && seedModel) { open.model = seedModel; filled = true; }
      if (!open.thinking && seedEffort) { open.thinking = seedEffort; filled = true; }
      if (filled) { broadcastSessions(); scheduleSave(); }
      if (!procs.get(open.id)) startProcess(open, h, null);
      return open;
    }
  }
  // Bookkeeping only (the driver gets the ids): the project's folder in Bionic's store.
  const cwd = [path.join(BIONIC_PROJECTS_DIR, project, 'workspace'), path.join(BIONIC_PROJECTS_DIR, project)].find(safeIsDir) || os.homedir();
  const id = crypto.randomBytes(6).toString('hex');
  const now = Date.now();
  const createModel = mode === 'create-in' && typeof msg.model === 'string' ? msg.model.trim() : '';
  const createEffort = mode === 'create-in' && typeof msg.effort === 'string' ? msg.effort.trim() : '';
  const s = {
    id, harness: h.id, cwd, model: mode === 'attach' ? seedModel : '', provider: '', thinking: mode === 'attach' ? seedEffort : createEffort,
    permissions: msg.permissions === 'auto' ? 'auto' : 'ask', review: false, reviewModel: '', reviewProvider: '',
    // An attached chat that the run-state watcher already knows is running opens as Running: the driver
    // takes a moment to attach and report, and starting idle made the phone header flash "Idle" for a
    // split second when a running chat was opened (Kyle, 20:06).
    turns: 0, state: mode === 'attach' && watcher.runState.get(String(msg.session || '')) !== undefined && !IDLE_RUN_RE.test(String(watcher.runState.get(String(msg.session || '')))) ? 'running' : 'idle', seq: 0, events: [],
    title: String(msg.title || '').trim().slice(0, 120) || (mode === 'attach' ? 'Bionic chat' : 'New Bionic chat'),
    createdAt: now, updatedAt: now,
    bionicMode: mode, bionicProject: project, bionicSession: mode === 'attach' ? msg.session : undefined,
    // A phone-created chat has its whole history in this transcript from the start; an attached
    // chat is still replaying until the driver sends history_loaded.
    bionicReplayed: mode !== 'attach',
    bionicModel: createModel,
    bionicEffort: createEffort,
  };
  sessions.set(id, s);
  pushEvent(s, { kind: 'status', text: mode === 'attach' ? 'Attached to a Bionic chat' : 'New Bionic chat' });
  c?.subs.add(id);
  startProcess(s, h, null); // started now: the history (or the new chat) comes from the driver
  broadcastSessions();
  return s;
}

// Harnesses without native image input get the photos as files, referenced by path in the prompt.
function saveUploads(s, images) {
  const dir = path.join(os.tmpdir(), 'harness-remote-uploads', s.id);
  fs.mkdirSync(dir, { recursive: true });
  return images.map((img, i) => {
    const ext = img.mimeType === 'image/png' ? 'png' : img.mimeType === 'image/webp' ? 'webp' : 'jpg';
    const file = path.join(dir, `${Date.now()}-${i + 1}.${ext}`);
    fs.writeFileSync(file, Buffer.from(img.data, 'base64'));
    return file;
  });
}

function humanSize(n) {
  if (n < 1024) return `${n} B`;
  const units = ['KB', 'MB', 'GB'];
  let v = n / 1024;
  let i = 0;
  while (v >= 1024 && i < units.length - 1) { v /= 1024; i++; }
  return `${v < 10 ? v.toFixed(1) : Math.round(v)} ${units[i]}`;
}

// The name the user sees (chips, the prompt line): the original name without folders or control characters.
function displayFileName(name) {
  return String(name ?? '').split(/[\\/]/).pop().replace(/[\x00-\x1f\x7f]/g, '').trim().slice(0, 200);
}

// The name on disk: a safe basename ('' if nothing usable is left). No folders, no characters Windows
// refuses, no trailing dots/spaces, no reserved device names.
function safeFileName(name) {
  let base = displayFileName(name).replace(/[<>:"|?*]/g, '_').replace(/[. ]+$/, '');
  if (!base.replace(/\./g, '')) return '';
  if (/^(con|prn|aux|nul|com[0-9]|lpt[0-9])(\.|$)/i.test(base)) base = `_${base}`;
  if (base.length > 150) {
    const ext = path.extname(base).slice(0, 20);
    base = base.slice(0, 150 - ext.length) + ext;
  }
  return base;
}

function normMime(value) {
  const m = typeof value === 'string' ? value.trim().toLowerCase() : '';
  return m.length <= 100 && /^[\w.+-]+\/[\w.+-]+$/.test(m) ? m : 'application/octet-stream';
}

// Validates msg.files of a send. Two kinds of entry:
//   {name, mimeType, data (base64)} -> {name, diskName, mimeType, bytes, size}            (small files, saved by saveFiles)
//   {name, mimeType, uploadId}      -> {name, mimeType, size, path, uploaded, uploadId}   (already on disk via POST /upload)
function parseFiles(list, sessionId) {
  if (list == null) return [];
  if (!Array.isArray(list)) throw new Error('files must be a list');
  if (list.length > MAX_FILES) throw new Error(`Too many files: ${MAX_FILES} per message at most`);
  return list.map((f, i) => {
    if (!f || typeof f !== 'object') throw new Error(`File ${i + 1} is not valid`);
    if (f.uploadId != null && f.data == null) {
      const uploadId = String(f.uploadId);
      const up = UPLOAD_ID_RE.test(uploadId) ? finishedUploads.get(uploadId) : null;
      let there = false;
      try { there = !!up && fs.statSync(up.path).isFile(); } catch {}
      if (!up || up.session !== String(sessionId ?? '') || !there) {
        throw new Error(`The uploaded file is no longer available on this computer; send it again (${displayFileName(f.name) || 'file ' + (i + 1)})`);
      }
      up.lastActivity = Date.now();
      const mimeType = f.mimeType != null ? normMime(f.mimeType) : up.mimeType;
      return { name: displayFileName(f.name) || up.name, mimeType, size: up.size, path: up.path, uploaded: true, uploadId };
    }
    const name = displayFileName(f.name);
    const diskName = safeFileName(f.name);
    if (!name || !diskName) throw new Error(`File ${i + 1} has no usable file name`);
    const data = f.data;
    if (typeof data !== 'string' || data.length % 4 !== 0 || !/^[A-Za-z0-9+/]*={0,2}$/.test(data)) throw new Error(`${name}: the file data is not valid base64`);
    const size = (data.length / 4) * 3 - (data.endsWith('==') ? 2 : data.endsWith('=') ? 1 : 0);
    if (size > MAX_FILE_BYTES) throw new Error(`${name} is too big (${size} bytes): a file can be at most ${humanSize(MAX_FILE_BYTES)}`);
    const bytes = Buffer.from(data, 'base64');
    return { name, diskName, mimeType: normMime(f.mimeType), bytes, size: bytes.length };
  });
}

// Files go next to the photos, under their own name so the agent sees a recognisable path.
// Never overwrites: a name that is taken becomes "name (2).ext", "name (3).ext", ...
function saveFiles(s, files) {
  const dir = path.join(UPLOADS_ROOT, s.id);
  fs.mkdirSync(dir, { recursive: true });
  return files.map((f) => {
    const file = claimFileName(dir, f.diskName, f.name, (p) => fs.writeFileSync(p, f.bytes, { flag: 'wx' }));
    return { name: f.name, mimeType: f.mimeType, size: f.size, path: file };
  });
}

// Creates a file in dir under diskName, or "stem (2).ext", "stem (3).ext", ... when the name is taken.
// create(path) must fail with EEXIST when the file exists (flag 'wx'). Returns the path it created.
function claimFileName(dir, diskName, label, create) {
  const ext = path.extname(diskName);
  const stem = ext ? diskName.slice(0, -ext.length) : diskName;
  for (let n = 1; n <= 1000; n++) {
    const file = path.join(dir, n === 1 ? diskName : `${stem} (${n})${ext}`);
    if (path.dirname(file) !== dir) throw new Error(`Could not save ${label}: bad file name`);
    try {
      create(file);
      return file;
    } catch (e) {
      if (e.code !== 'EEXIST') throw new Error(`Could not save ${label}: ${e.message}`);
    }
  }
  throw new Error(`Could not save ${label}: too many files with that name`);
}

// ---------------------------------------------------------------- chunked uploads (POST /upload)
// Big files from the phone arrive in chunks (1 MiB from the app) that are appended straight to a temp file,
// so memory stays flat whatever the size. The last chunk moves the file into the session's uploads folder,
// and the send that follows names it by upload id instead of carrying the bytes.

const UPLOADS_ROOT = path.join(os.tmpdir(), 'harness-remote-uploads');
// upload id -> {id, session, name, diskName, mime, size, received, tmpPath, finalized, file, startedAt, lastActivity, busy}
const uploads = new Map();
// upload id -> {id, name, size, path, session, mimeType, sent, lastActivity}
const finishedUploads = new Map();

function dropUpload(rec) {
  uploads.delete(rec.id);
  try { fs.rmSync(rec.tmpPath, { force: true }); } catch {}
}

function pruneUploads() {
  const cutoff = Date.now() - UPLOAD_IDLE_MS;
  for (const rec of [...uploads.values()]) if (!rec.busy && rec.lastActivity < cutoff) dropUpload(rec);
  for (const [id, f] of [...finishedUploads]) {
    if (f.lastActivity >= cutoff) continue;
    finishedUploads.delete(id);
    // A file that went out with a message stays: the agent may still read it. One never sent is removed.
    if (!f.sent) { try { fs.rmSync(f.path, { force: true }); } catch {} }
  }
}

// Leftovers from an earlier run (the bridge stopped mid-upload): incoming temp files idle past the limit.
function pruneStaleIncoming() {
  const cutoff = Date.now() - UPLOAD_IDLE_MS;
  let dirs = [];
  try { dirs = fs.readdirSync(UPLOADS_ROOT); } catch { return; }
  for (const d of dirs) {
    if (!UPLOAD_ID_RE.test(d)) continue;
    const inc = path.join(UPLOADS_ROOT, d, 'incoming');
    let names = [];
    try { names = fs.readdirSync(inc); } catch { continue; }
    for (const n of names) {
      if (!UPLOAD_ID_RE.test(n) || uploads.has(n)) continue;
      const p = path.join(inc, n);
      try { if (fs.statSync(p).mtimeMs < cutoff) fs.rmSync(p, { force: true }); } catch {}
    }
  }
}

setInterval(() => { try { pruneUploads(); pruneStaleIncoming(); } catch {} }, 60 * 1000).unref();
try { pruneStaleIncoming(); } catch {}

async function handleUpload(req, res, url) {
  const refuse = (status, error) => {
    req.resume(); // drain whatever body is left so the reply gets through
    return json(res, status, { error });
  };
  const auth = req.headers.authorization || '';
  const token = auth.startsWith('Bearer ') ? auth.slice(7) : url.searchParams.get('token');
  if (!tokenOk(token)) return refuse(401, 'Missing or wrong token');
  const header = (k) => String(req.headers[k] ?? '').trim();
  const id = header('x-hr-upload');
  const session = header('x-hr-session');
  if (!UPLOAD_ID_RE.test(id)) return refuse(400, 'x-hr-upload must be 1-64 letters, digits, - or _');
  if (!UPLOAD_ID_RE.test(session)) return refuse(400, 'x-hr-session must be 1-64 letters, digits, - or _');
  // The app percent-encodes the name (header values are Latin-1); a plain name passes through unchanged.
  let rawName = header('x-hr-name');
  try { rawName = decodeURIComponent(rawName); } catch {}
  const name = displayFileName(rawName);
  const diskName = safeFileName(rawName);
  if (!name || !diskName) return refuse(400, 'x-hr-name has no usable file name');
  const sizeText = header('x-hr-size');
  const size = sizeText === '' ? null : Number(sizeText);
  if (size != null && (!Number.isSafeInteger(size) || size < 0)) return refuse(400, 'x-hr-size must be a whole number of bytes');
  if (size != null && size > MAX_FILE_BYTES) return refuse(413, `${name} is too big (${humanSize(size)}): a file can be at most ${humanSize(MAX_FILE_BYTES)}`);
  const final = header('x-hr-final') === '1';
  const lengthText = req.headers['content-length'];
  if (lengthText != null && !(Number(lengthText) <= UPLOAD_CHUNK_MAX)) return refuse(413, `A chunk can be at most ${humanSize(UPLOAD_CHUNK_MAX)}`);
  if (finishedUploads.has(id)) return refuse(409, 'That upload is already complete');

  let rec = uploads.get(id);
  if (rec && rec.session !== session) return refuse(409, 'That upload id belongs to another session');
  if (rec && rec.busy) return refuse(409, 'The previous chunk of this upload is still arriving');
  const now = Date.now();
  if (!rec) {
    const dir = path.join(UPLOADS_ROOT, session, 'incoming');
    fs.mkdirSync(dir, { recursive: true });
    rec = { id, session, name, diskName, mime: normMime(header('x-hr-mime')), size, received: 0, tmpPath: path.join(dir, id), finalized: false, file: null, startedAt: now, lastActivity: now, busy: false };
    try { fs.rmSync(rec.tmpPath, { force: true }); } catch {} // never append to a leftover from an earlier run
    uploads.set(id, rec);
  }
  rec.busy = true;
  rec.lastActivity = now;

  // Stream the body to disk, counting as it goes (a chunked body has no content-length to check up front).
  let got = 0;
  const count = new Transform({
    transform(chunk, _enc, cb) {
      got += chunk.length;
      if (got > UPLOAD_CHUNK_MAX) return cb(Object.assign(new Error(`A chunk can be at most ${humanSize(UPLOAD_CHUNK_MAX)}`), { status: 413 }));
      if (rec.received + got > MAX_FILE_BYTES) return cb(Object.assign(new Error(`${name} is too big: a file can be at most ${humanSize(MAX_FILE_BYTES)}`), { status: 413 }));
      cb(null, chunk);
    },
  });
  try {
    await pipeline(req, count, fs.createWriteStream(rec.tmpPath, { flags: 'a' }));
  } catch (e) {
    rec.busy = false;
    dropUpload(rec);
    if (!res.headersSent && !res.destroyed && !req.socket.destroyed) json(res, e.status || 400, { error: e.status ? e.message : `The upload broke off: ${e.message}` });
    return;
  }
  rec.busy = false;
  rec.received += got;
  rec.lastActivity = Date.now();
  if (rec.size != null && rec.received > rec.size) {
    dropUpload(rec);
    return json(res, 400, { error: `${name}: more bytes arrived (${rec.received}) than x-hr-size said (${rec.size}); send it again` });
  }
  if (!final) return json(res, 200, { ok: true, received: rec.received });

  if (rec.size != null && rec.received !== rec.size) {
    dropUpload(rec);
    return json(res, 400, { error: `${name} arrived incomplete (${rec.received} of ${rec.size} bytes); send it again` });
  }
  const dir = path.join(UPLOADS_ROOT, session);
  let file;
  try {
    fs.closeSync(fs.openSync(rec.tmpPath, 'a')); // an empty file never opened a write stream
    // Reserve the name with an empty file ('wx'), then move the upload over it.
    file = claimFileName(dir, rec.diskName, name, (p) => fs.closeSync(fs.openSync(p, 'wx')));
    try {
      fs.renameSync(rec.tmpPath, file);
    } catch (e) {
      try { fs.rmSync(file, { force: true }); } catch {}
      throw e;
    }
  } catch (e) {
    dropUpload(rec);
    return json(res, 500, { error: `Could not store ${name}: ${e.message}` });
  }
  rec.finalized = true;
  rec.file = file;
  uploads.delete(id);
  finishedUploads.set(id, { id, name, size: rec.received, path: file, session, mimeType: rec.mime, sent: false, lastActivity: Date.now() });
  console.log(`Received ${name} (${humanSize(rec.received)}) for session ${session}`);
  return json(res, 200, { ok: true, finalized: true, file: { id, name, size: rec.received } });
}

function sendToSession(s, text, images = [], thumbs = [], interrupt = false, files = [], cid = '', skills = []) {
  const h = harnessList().find((x) => x.id === s.harness);
  if (!h) throw new Error(`Harness ${s.harness} is no longer configured`);
  const running = procs.get(s.id);
  const typed = text;
  // Every harness gets attached files as paths on disk. Saved first, so a failed save sends nothing.
  // Files that came over POST /upload are already on disk; only the small base64 ones are written here.
  const small = files.filter((f) => !f.uploaded);
  const written = small.length ? saveFiles(s, small) : [];
  let k = 0;
  const saved = files.map((f) => (f.uploaded ? { name: f.name, mimeType: f.mimeType, size: f.size, path: f.path } : written[k++]));
  for (const f of files) {
    const up = f.uploaded && finishedUploads.get(f.uploadId);
    if (up) { up.sent = true; up.lastActivity = Date.now(); }
  }
  const fileInfo = saved.length ? { files: saved.slice(0, MAX_FILES).map((f) => f.name), fileSizes: saved.slice(0, MAX_FILES).map((f) => f.size) } : {};
  if (saved.length) text = `${text}${text ? '\n\n' : ''}${saved.map((f) => `Attached file: ${f.path} (${f.name}, ${humanSize(f.size)}, ${f.mimeType})`).join('\n')}`;
  // The full photos are kept on disk (the event only carries 200 px thumbs), so the app can fetch one over
  // GET /photo when it is zoomed in the chat. Harnesses without native image input also read them from there.
  let photoFiles = [];
  if (images.length) {
    try { photoFiles = saveUploads(s, images); } catch (e) {
      if (h.mode !== 'rpc') throw e; // those harnesses need the files; rpc ones get the bytes directly
      console.error(`Could not keep the photos sent to ${s.id}: ${e.message}`);
    }
  }
  const photoInfo = photoFiles.length ? { photos: photoFiles.map((p) => path.basename(p)) } : {};
  // The cid lets the phone drop its dimmed "sending..." bubble the moment this event arrives, instead of
  // waiting for the send ack: this event is broadcast before the ack, so without it both bubbles can paint.
  const userEvent = (extra) => ({ kind: 'user', text: typed, ...(thumbs.length ? { thumbs } : {}), ...photoInfo, ...fileInfo, ...(cid ? { cid } : {}), ...extra });
  if (h.mode === 'rpc') {
    const p = running || startProcess(s, h, null);
    if (!p) return;
    const busy = s.state === 'running' || s.state === 'waiting';
    const message = text || (images.length ? 'See the attached image.' : '');
    const imgs = images.length ? { images: images.map((i) => ({ type: 'image', data: i.data, mimeType: i.mimeType })) } : {};
    const sk = skills.length ? { skills: skills.map((p) => skillMetaForPath(p, s)) } : {};
    if (interrupt && busy && running) {
      // Stop the current step now (open questions are cancelled so the guard returns) and send right after.
      pushEvent(s, userEvent({ interrupt: true }));
      for (const askId of (p.asks ? [...p.asks.keys()] : [])) rpcWrite(p, { type: 'extension_ui_response', id: askId, cancelled: true });
      if (p.asks) p.asks.clear();
      p.afterAbort = { message, ...imgs, ...sk };
      rpcWrite(p, { type: 'abort' });
      s.turns++;
      return;
    }
    // A send while the chat runs queues: the driver holds it and sends it when the current turn
    // finishes (the phone labels it "queued"). Only the interrupt flag (the phone's lightning button)
    // stops the run; the driver's guard no longer overrides every queued turn into an interrupt.
    const ev = userEvent(busy ? { queued: true } : {});
    pushEvent(s, ev);
    // The driver stores the queued item under this event's seq: queue ops match by id, not text,
    // because an image-only send shows "" here but "See the attached image." in the driver.
    rpcWrite(p, busy ? { type: 'prompt', message, queued: true, qid: ev.seq, ...imgs, ...sk } : { type: 'prompt', message, ...imgs, ...sk }, ev.seq);
    if (!busy) setState(s, 'running');
    s.turns++;
    return;
  }
  if (photoFiles.length) {
    text = `${text}${text ? '\n\n' : ''}${photoFiles.map((f) => `Attached image: ${f}`).join('\n')}`;
  }
  if (h.mode === 'interactive') {
    pushEvent(s, userEvent(interrupt && running ? { interrupt: true } : {}));
    let p = running;
    if (!p) p = startProcess(s, h, null);
    if (!p) return;
    if (interrupt && running && h.pty) p.child.stdin.write('\u0003');
    p.child.stdin.write(text + (h.pty ? '\r' : '\n'));
    s.turns++;
    return;
  }
  if (running && interrupt) {
    pushEvent(s, userEvent({ interrupt: true }));
    running.restartWith = text;
    running.stopped = true;
    try {
      if (IS_WIN) spawn('taskkill', ['/pid', String(running.child.pid), '/T', '/F'], { stdio: 'ignore', windowsHide: true }).on('error', () => running.child.kill());
      else process.kill(-running.child.pid, 'SIGINT');
    } catch { try { running.child.kill(); } catch {} }
    return;
  }
  if (running) {
    if (running.child.stdin) {
      pushEvent(s, userEvent({ stdin: true }));
      running.child.stdin.write(text + '\n');
      return;
    }
    // One process per message: hold it and start it when this turn ends.
    if (!s.queue) s.queue = [];
    s.queue.push(text);
    pushEvent(s, userEvent({ queued: true }));
    return;
  }
  pushEvent(s, userEvent({}));
  if (startProcess(s, h, text)) s.turns++;
}

function controlPath(s) {
  return path.join(path.dirname(configPath), `control-${s.id}.json`);
}

// The pi extension re-reads this before every review, so toggling the reviewer applies immediately.
function writeControl(s) {
  const provider = s.reviewProvider || s.provider;
  const info = providerInfo(provider) || providerInfo(LMSTUDIO);
  const data = { review: !!s.review, url: info.v1, model: s.reviewModel || s.model, key: info.key };
  try { saveJson(controlPath(s), data, 0o600); } catch (e) { console.error('control file:', e.message); }
}

function setReview(s, enabled, model, provider) {
  s.review = !!enabled;
  if (model !== undefined) {
    s.reviewModel = model ? String(model) : '';
    s.reviewProvider = model ? String(provider || s.provider || '') : '';
  }
  writeControl(s);
  pushEvent(s, { kind: 'status', text: s.review ? `Reviewer on (${s.reviewModel || s.model || 'session model'})` : 'Reviewer off' });
  broadcastSessions();
}

function quietKill(p) {
  p.quiet = true;
  p.stopped = true;
  try {
    if (IS_WIN) spawn('taskkill', ['/pid', String(p.child.pid), '/T', '/F'], { stdio: 'ignore', windowsHide: true }).on('error', () => p.child.kill());
    else process.kill(-p.child.pid, 'SIGTERM');
  } catch { try { p.child.kill(); } catch {} }
}

function setModel(s, model, provider) {
  const h = harnessList().find((x) => x.id === s.harness);
  if (!h) throw new Error(`Harness ${s.harness} is no longer configured`);
  const providers = providersOf(h);
  if (!model) throw new Error('Pick a model');
  s.model = String(model);
  s.provider = providers.includes(provider) ? provider : s.provider || providers[0] || '';
  const info = providerInfo(s.provider);
  const via = info ? ` (${info.label})` : '';
  // A running pi only knows the models it loaded at startup, so restart it; the session id keeps the history.
  const p = procs.get(s.id);
  if (p && h.mode === 'rpc') {
    if (s.state === 'running' || s.state === 'waiting') p.restartWhenIdle = true;
    else quietKill(p);
  }
  pushEvent(s, { kind: 'status', text: `Model: ${s.model}${via}` });
  writeControl(s);
  broadcastSessions();
}

function setEffort(s, level) {
  const h = harnessList().find((x) => x.id === s.harness);
  if (!h || !h.effort) throw new Error('This harness has no effort setting');
  if (Array.isArray(h.effortLevels) && h.effortLevels.length && !h.effortLevels.map(String).includes(level)) throw new Error(`${h.name || h.id} accepts these effort levels: ${h.effortLevels.join(', ')}`);
  if (!EFFORTS.includes(level)) throw new Error(`Unknown effort level: ${level}`);
  s.thinking = level;
  const p = procs.get(s.id);
  if (p && p.rpc) rpcWrite(p, { type: 'set_thinking_level', level });
  pushEvent(s, { kind: 'status', text: `Effort: ${level}` });
  broadcastSessions();
}

function writeRaw(s, data) {
  const p = procs.get(s.id);
  if (!p || !p.child.stdin) throw new Error('Nothing is waiting for input');
  p.child.stdin.write(data);
}

function stopSession(s, signal = 'SIGINT') {
  if (s.queue && s.queue.length) {
    pushEvent(s, { kind: 'status', text: `Cleared ${s.queue.length} queued message${s.queue.length === 1 ? '' : 's'}` });
    s.queue = [];
  }
  const p = procs.get(s.id);
  if (!p) return;
  if (p.rpc && signal === 'SIGINT') {
    // An open approval card holds the agent until it is answered, so cancel it or the abort never lands.
    for (const askId of (p.asks ? [...p.asks.keys()] : [])) {
      rpcWrite(p, { type: 'extension_ui_response', id: askId, cancelled: true });
      pushEvent(s, { kind: 'answer', askId, text: 'Cancelled' });
    }
    if (p.asks) p.asks.clear();
    rpcWrite(p, { type: 'abort' });
    return;
  }
  p.stopped = true;
  const kill = (sig) => {
    if (IS_WIN) {
      spawn('taskkill', ['/pid', String(p.child.pid), '/T', '/F'], { stdio: 'ignore', windowsHide: true }).on('error', () => p.child.kill());
      return;
    }
    try { process.kill(-p.child.pid, sig); } catch { try { p.child.kill(sig); } catch {} }
  };
  kill(signal);
  setTimeout(() => { if (procs.get(s.id) === p) kill('SIGTERM'); }, 3000);
  setTimeout(() => { if (procs.get(s.id) === p) kill('SIGKILL'); }, 6000);
}

function deleteSession(s) {
  // The isolated OpenCode data folder goes with the chat; while its server is still alive the wipe waits for the process to exit (Windows locks its files).
  const ocProc = procs.get(s.id);
  if (ocProc && ocProc.oc) ocProc.oc.wipeOnClose = true;
  else { try { fs.rmSync(ocSessionDir(s.id), { recursive: true, force: true }); } catch {} }
  stopSession(s, 'SIGTERM');
  try { fs.unlinkSync(controlPath(s)); } catch {}
  dropBionicSessionInMap(s.id);
  removeTranscript(s);
  // Photos and files sent in this session (kept for GET /photo and for the agent to read).
  if (UPLOAD_ID_RE.test(s.id)) { try { fs.rmSync(path.join(UPLOADS_ROOT, s.id), { recursive: true, force: true }); } catch {} }
  sessions.delete(s.id);
  broadcastSessions();
  scheduleSave();
}

// ---------------------------------------------------------------- transcripts

// A readable copy of every chat, kept next to the config so it can be opened on the computer.
const transcriptDirty = new Set();
let transcriptTimer = null;

function markTranscript(s) {
  if (!transcriptsDir) return;
  transcriptDirty.add(s.id);
  if (!transcriptTimer) transcriptTimer = setTimeout(flushTranscripts, 2000);
}

function transcriptName(s) {
  const slug = s.title.replace(/[<>:"/\\|?*\x00-\x1f]+/g, ' ').replace(/\s+/g, ' ').trim().slice(0, 60).replace(/[. ]+$/, '') || 'session';
  return `${slug} (${s.id}).md`;
}

function removeTranscript(s) {
  transcriptDirty.delete(s.id);
  if (!transcriptsDir) return;
  for (const name of [s.transcriptFile, transcriptName(s)]) if (name) try { fs.unlinkSync(path.join(transcriptsDir, name)); } catch {}
}

function flushTranscripts() {
  transcriptTimer = null;
  const ids = [...transcriptDirty];
  transcriptDirty.clear();
  try { fs.mkdirSync(transcriptsDir, { recursive: true, mode: 0o700 }); } catch (e) { console.error(`Transcripts: ${e.message}`); return; }
  for (const id of ids) {
    const s = sessions.get(id);
    if (!s) continue;
    const name = transcriptName(s);
    try {
      const file = path.join(transcriptsDir, name);
      const tmp = `${file}.${process.pid}.tmp`;
      fs.writeFileSync(tmp, transcriptMarkdown(s), { mode: 0o600 });
      fs.renameSync(tmp, file);
      if (s.transcriptFile && s.transcriptFile !== name) try { fs.unlinkSync(path.join(transcriptsDir, s.transcriptFile)); } catch {}
      s.transcriptFile = name;
    } catch (e) {
      console.error(`Transcript for "${s.title}": ${e.message}`);
    }
  }
}

function fenced(text, lang = '') {
  const longest = Math.max(2, ...(String(text).match(/`+/g) || []).map((m) => m.length));
  const fence = '`'.repeat(longest + 1);
  return `${fence}${lang}\n${text}\n${fence}`;
}

function clip(text, maxLines) {
  const lines = String(text).replace(/\n+$/, '').split('\n');
  return lines.length > maxLines ? `${lines.slice(0, maxLines).join('\n')}\n… (${lines.length - maxLines} more lines)` : lines.join('\n');
}

function transcriptMarkdown(s) {
  const h = harnessList().find((x) => x.id === s.harness);
  const when = (ts) => new Date(ts).toLocaleString();
  const out = [
    `# ${s.title}`, '',
    `- **Harness:** ${h?.name || s.harness}${s.model ? ` · ${s.model}` : ''}`,
    `- **Folder:** \`${s.cwd}\``,
    `- **Started:** ${when(s.createdAt)} · **Last activity:** ${when(s.updatedAt)}`,
    `- **Continue here:** ${tls ? 'https' : 'http'}://localhost:${port}/#s=${s.id} (while the bridge is running)`,
    '',
  ];
  const tools = new Map();
  let buf = '';
  let kind = '';
  const flush = () => {
    if (!buf.trim()) { buf = ''; kind = ''; return; }
    if (kind === 'text') out.push(buf.trim(), '');
    else if (kind === 'think') out.push('<details><summary>Thinking</summary>', '', buf.trim(), '', '</details>', '');
    else out.push(fenced(clip(stripAnsi(buf), 60)), '');
    buf = '';
    kind = '';
  };
  const toolBlock = (t) => {
    const head = `⏺ ${t.name.charAt(0).toUpperCase()}${t.name.slice(1)}(${t.summary.split('\n')[0].slice(0, 300)})`;
    const res = t.result == null ? '⎿ (no result yet)' : `⎿ ${clip(t.result || '(no output)', 12).replace(/\n/g, '\n  ')}`;
    return fenced(`${head}\n${res}${t.isError ? '  [error]' : ''}`);
  };
  for (const e of s.events) {
    if (['text', 'think', 'out', 'err'].includes(e.kind)) {
      if (buf && kind !== e.kind) flush();
      kind = e.kind;
      buf += e.text || '';
      continue;
    }
    flush();
    if (e.kind === 'user') {
      const note = e.interrupt ? ' (sent with ⚡, interrupting the agent)' : e.steer ? ' (steering)' : e.queued ? ' (queued)' : '';
      out.push('---', '', `**You** · ${when(e.ts)}${note}`, '', ...String(e.text || '').split('\n').map((l) => `> ${l}`), '');
      if (e.thumbs?.length) out.push(`_${e.thumbs.length} photo${e.thumbs.length > 1 ? 's' : ''} attached_`, '');
      if (e.files?.length) out.push(`_Attached file${e.files.length > 1 ? 's' : ''}:_ ${e.files.map((n, i) => `\`${String(n).replace(/\x60/g, "'")}\`${Number.isFinite(e.fileSizes?.[i]) ? ` (${humanSize(e.fileSizes[i])})` : ''}`).join(', ')}`, '');
    } else if (e.kind === 'tool') {
      const t = tools.get(e.toolId);
      if (t) { if (e.text) t.summary = e.text; } else {
        const nt = { name: e.tool || 'tool', summary: e.text || '', result: null, at: out.length };
        tools.set(e.toolId, nt);
        out.push(null, '');
      }
    } else if (e.kind === 'toolres') {
      const t = tools.get(e.toolId);
      if (t) { t.result = e.text || ''; t.isError = e.isError; } else out.push(toolBlock({ name: e.tool || 'tool', summary: '', result: e.text || '', isError: e.isError }), '');
    } else if (e.kind === 'review') {
      out.push(`_Reviewer ${e.verdict === 'ok' ? '✓' : e.verdict === 'concern' ? '⚠' : '–'} ${e.text}_`, '');
    } else if (e.kind === 'ask') {
      out.push(`> **Asked:** ${String(e.text || '').split('\n')[0]}`, '');
    } else if (e.kind === 'answer') {
      out.push(`> **Answer:** ${e.text}`, '');
    } else if (e.kind === 'exit') {
      if (e.code) out.push(`_${e.code === -1 ? e.text : `Session ended (code ${e.code})`}_`, '');
    } else if (e.text) {
      out.push(`_${e.text.trim()}_`, '');
    }
  }
  flush();
  for (const t of tools.values()) out[t.at] = toolBlock(t);
  return out.join('\n');
}

// ---------------------------------------------------------------- websocket (RFC 6455, server side)

class WsConn {
  constructor(socket) {
    this.socket = socket;
    this.buf = Buffer.alloc(0);
    this.fragments = [];
    this.closed = false;
    this.subs = new Set();
    this.onmessage = () => {};
    this.onclose = () => {};
    socket.setNoDelay(true);
    socket.setKeepAlive(true, 30000);
    socket.on('data', (d) => this.#receive(d));
    socket.on('close', () => this.#closed());
    socket.on('error', () => this.#closed());
    this.alive = true;
    this.pinger = setInterval(() => {
      if (!this.alive) return this.socket.destroy();
      this.alive = false;
      this.#frame(0x9, Buffer.alloc(0));
    }, 25000);
  }

  send(obj) {
    if (!this.closed) this.#frame(0x1, Buffer.from(JSON.stringify(obj)));
  }

  close(code = 1000) {
    if (this.closed) return;
    const b = Buffer.alloc(2);
    b.writeUInt16BE(code);
    this.#frame(0x8, b);
    this.socket.end();
  }

  #frame(opcode, payload) {
    const len = payload.length;
    let head;
    if (len < 126) head = Buffer.from([0x80 | opcode, len]);
    else if (len < 65536) { head = Buffer.alloc(4); head[0] = 0x80 | opcode; head[1] = 126; head.writeUInt16BE(len, 2); }
    else { head = Buffer.alloc(10); head[0] = 0x80 | opcode; head[1] = 127; head.writeBigUInt64BE(BigInt(len), 2); }
    try { this.socket.write(Buffer.concat([head, payload])); } catch {}
  }

  #receive(data) {
    this.alive = true;
    this.buf = this.buf.length ? Buffer.concat([this.buf, data]) : data;
    while (this.buf.length >= 2) {
      const b0 = this.buf[0], b1 = this.buf[1];
      const fin = (b0 & 0x80) !== 0;
      const opcode = b0 & 0x0f;
      const masked = (b1 & 0x80) !== 0;
      let len = b1 & 0x7f;
      let off = 2;
      if (len === 126) { if (this.buf.length < 4) return; len = this.buf.readUInt16BE(2); off = 4; }
      else if (len === 127) {
        if (this.buf.length < 10) return;
        const big = this.buf.readBigUInt64BE(2);
        if (big > BigInt(MAX_MESSAGE)) return this.close(1009);
        len = Number(big); off = 10;
      }
      if (!masked) return this.close(1002);
      if (len > MAX_MESSAGE) return this.close(1009);
      if (this.buf.length < off + 4 + len) return;
      const mask = this.buf.subarray(off, off + 4);
      const payload = Buffer.from(this.buf.subarray(off + 4, off + 4 + len));
      for (let i = 0; i < payload.length; i++) payload[i] ^= mask[i & 3];
      this.buf = this.buf.subarray(off + 4 + len);

      if (opcode === 0x8) return this.close();
      if (opcode === 0x9) { this.#frame(0xa, payload); continue; }
      if (opcode === 0xa) continue;
      if (opcode === 0x1 || opcode === 0x2 || opcode === 0x0) {
        this.fragments.push(payload);
        if (this.fragments.reduce((n, f) => n + f.length, 0) > MAX_MESSAGE) return this.close(1009);
        if (!fin) continue;
        const msg = Buffer.concat(this.fragments).toString('utf8');
        this.fragments = [];
        this.onmessage(msg);
        continue;
      }
      return this.close(1002);
    }
  }

  #closed() {
    if (this.closed) return;
    this.closed = true;
    clearInterval(this.pinger);
    this.onclose();
  }
}

// ---------------------------------------------------------------- clients and protocol

const clients = new Set();

function broadcastEvent(s, ev) {
  for (const c of clients) if (c.subs.has(s.id)) c.send({ t: 'event', id: s.id, ev });
}

// An existing event changed in place (entryId pinned, queued cleared): clients replace the copy with this seq.
function broadcastEventUpdate(s, ev) {
  for (const c of clients) if (c.subs.has(s.id)) c.send({ t: 'event_update', id: s.id, ev });
}

function broadcastEventRemoved(s, seq) {
  for (const c of clients) if (c.subs.has(s.id)) c.send({ t: 'event_removed', id: s.id, seq });
}

// Queue-file edit for when the chat has no driver process: bionic-pending.json is keyed by the
// driver's control file name (control-<bridge session id>.json), same key the driver writes.
function pendingFileEdit(s, text, qid = null) {
  const key = `control-${s.id}.json`;
  try {
    const f = path.join(dataDir, 'bionic-pending.json');
    const m = JSON.parse(fs.readFileSync(f, 'utf8'));
    const v = m[key];
    if (!v || !Array.isArray(v.items)) return false;
    const n = (t) => String(t || '').trim().replace(/\s+/g, ' ');
    let i = -1;
    if (qid != null) for (let k = v.items.length - 1; k >= 0; k--) if (v.items[k].qid === qid) { i = k; break; }
    if (i < 0) for (let k = v.items.length - 1; k >= 0; k--) if (n(v.items[k].message) === n(text)) { i = k; break; }
    if (i < 0) return false;
    v.items.splice(i, 1);
    if (v.items.length) m[key] = v; else delete m[key];
    fs.writeFileSync(f, JSON.stringify(m, null, 2));
    return true;
  } catch { return false; }
}

function broadcastActivity(s) {
  const a = s.activity;
  for (const c of clients) if (c.subs.has(s.id)) c.send({ t: 'activity', id: s.id, activity: a || null });
}

function broadcastProgress(s, toolId, text) {
  for (const c of clients) if (c.subs.has(s.id)) c.send({ t: 'progress', id: s.id, toolId, text });
}

let sessionsTimer = null;
function broadcastSessions() {
  if (sessionsTimer) return;
  sessionsTimer = setTimeout(() => {
    sessionsTimer = null;
    const list = sortedSummaries();
    for (const c of clients) c.send({ t: 'sessions', sessions: list });
  }, 50);
}

// Of several bridge sessions on one Bionic chat, the one to show: a busy one first, else the most recent.
// Their drivers watch the same chat, so they change state and updatedAt together: once one is shown it stays
// shown until another wins on state (busy over idle). Otherwise the entry would flip between ids, and the phone
// (which notifies on a state change of the same id) would miss "done" and "needs you".
const bionicLive = (x) => x.state === 'running' || x.state === 'waiting';
const bionicShown = new Map(); // chat key -> id of the session last shown for it
function bestBionicSession(list, key) {
  let best = null;
  for (const x of list) if (!best || (bionicLive(x) && !bionicLive(best)) || (bionicLive(x) === bionicLive(best) && x.updatedAt > best.updatedAt)) best = x;
  if (key && best) {
    const prev = list.find((x) => x.id === bionicShown.get(key));
    if (prev && bionicLive(prev) === bionicLive(best)) best = prev;
    bionicShown.set(key, best.id);
  }
  return best;
}

// One entry per Bionic chat: when several bridge sessions sit on the same chat (opened from the hub and created
// on the phone), clients get only the best one, which names the others in `aliases`. All stay in the store,
// so a client holding another one's id keeps working. Non-Bionic sessions always pass through.
function sortedSummaries() {
  // Chats archived in Bionic never show up on the phone, even if a bridge session is still bound to one.
  const all = [...sessions.values()].filter((x) => !x.archived).sort((a, b) => b.updatedAt - a.updatedAt);
  const chatOf = new Map();
  const onChat = new Map();
  for (const x of all) {
    if (x.harness !== 'bionic') continue;
    const b = resolveBionicSession(x);
    if (!b || !b.project || !b.sessionId) continue;
    const key = `${b.project}\n${b.sessionId}`;
    chatOf.set(x, key);
    if (!onChat.has(key)) onChat.set(key, []);
    onChat.get(key).push(x);
  }
  const best = new Map([...onChat].map(([key, list]) => [key, bestBionicSession(list, key)]));
  for (const key of [...bionicShown.keys()]) if (!onChat.has(key)) bionicShown.delete(key);
  const out = [];
  for (const x of all) {
    const key = chatOf.get(x);
    if (!key) { out.push(summary(x)); continue; }
    if (best.get(key) !== x) continue;
    const others = onChat.get(key).filter((y) => y !== x).map((y) => y.id);
    out.push(others.length ? { ...summary(x), aliases: others } : summary(x));
  }
  return out;
}

function hello() {
  return {
    t: 'hello', protocol: PROTOCOL, version: VERSION, host: os.hostname(), platform: process.platform, now: Date.now(),
    roots: realRoots(), harnesses: harnessList().map(publicHarness), sessions: sortedSummaries(),
    files: { max: MAX_FILES, maxBytes: MAX_FILE_BYTES },
  };
}

async function handle(c, raw) {
  let msg;
  try { msg = JSON.parse(raw); } catch { return c.send({ t: 'error', error: 'Bad JSON' }); }
  const reply = (obj) => c.send({ ...obj, rid: msg.rid });
  const need = (id) => {
    const s = sessions.get(id);
    if (!s) throw new Error('No such session');
    return s;
  };
  try {
    switch (msg.t) {
      case 'hello': return reply(hello());
      case 'list': return reply({ t: 'sessions', sessions: sortedSummaries() });
      case 'models': return reply({ t: 'models', ...(await listModels()) });
      case 'skills': {
        // Bionic chats list the skills Bionic itself offers for that session, each carrying the
        // SKILL.md path as `path` so a picked skill is sent back as a real Bionic resource part.
        const project = String(msg.project || ''), session = String(msg.session || '');
        if (!project || !session) return reply({ t: 'skills', skills: listSkills() });
        return reply({ t: 'skills', skills: await bionicSessionSkills(project, session) });
      }
      case 'bionic-builtins': {
        // Bionic's real built-in slash commands for this chat: the slashCommands on its
        // ngModuleDiagnostics (context-compaction-v1 -> /compact, code-review-v1 -> /code-review).
        // The phone's composer offers these live instead of a hand-written list, so a Bionic
        // update adding or removing one shows up here without an app change.
        const project = String(msg.project || ''), session = String(msg.session || '');
        if (!project || !session) return reply({ t: 'bionic-builtins', builtins: [] });
        const key = project + '\n' + session;
        const hit = bionicBuiltinsCache.get(key);
        if (hit && Date.now() - hit.at < 60000) return reply({ t: 'bionic-builtins', builtins: hit.builtins });
        let builtins = [];
        try {
          const r = await bionicOneShot(['--session-details', project, session], 15000);
          const seen = new Set();
          for (const m of (r.details && r.details.ngModuleDiagnostics) || []) {
            for (const c of m.slashCommands || []) {
              if (!c.keyword || seen.has(c.keyword)) continue;
              seen.add(c.keyword);
              builtins.push({ keyword: c.keyword, label: c.label || c.keyword, description: c.description || '', moduleIdentifier: m.identifier || '', resolvedSlashCommandId: c.resolvedSlashCommandId || '' });
            }
          }
        } catch { /* Bionic down: the composer falls back to skills + app commands */ }
        bionicBuiltinsCache.set(key, { at: Date.now(), builtins });
        return reply({ t: 'bionic-builtins', builtins });
      }
      case 'bionic-slash-command': {
        // A Bionic built-in (/compact, /code-review) goes to the driver as a module slash
        // command, not as chat text: the driver submits runModuleSlashCommand so the owning
        // module compacts/reviews for real instead of the model improvising a reply.
        const s = need(msg.id);
        if (s.harness !== 'bionic') throw new Error('This is not a Bionic chat');
        const resolvedSlashCommandId = String(msg.resolvedSlashCommandId || '');
        if (!resolvedSlashCommandId) throw new Error('Missing slash command');
        const h = harnessList().find((x) => x.id === s.harness);
        if (!h) throw new Error(`Harness ${s.harness} is no longer configured`);
        const p = procs.get(s.id) || startProcess(s, h, null);
        if (!p) throw new Error('Could not start the Bionic driver');
        const keyword = String(msg.keyword || '').replace(/^\//, '');
        pushEvent(s, { kind: 'user', text: keyword ? `/${keyword}` : '/command' });
        rpcWrite(p, { type: 'slash-command', resolvedSlashCommandId });
        if (s.state !== 'running' && s.state !== 'waiting') setState(s, 'running');
        s.turns++;
        return reply({ t: 'ok' });
      }
      case 'bionic-archive': {
        // Archive in Bionic only: the chat and its history stay, just out of the active lists.
        // The phone leaves the chat; reopening it later finds the same Bionic session again.
        const t = bionicTarget(msg, need);
        const r = await bionicOneShot(['--set-archived', t.project, t.sessionId, 'true']);
        if (!r.ok) throw new Error(r.error);
        // Hide every bridge session bound to the chat right away (no waiting for the next list).
        let changed = false;
        for (const x of bionicSessionsOnChat(t.project, t.sessionId)) {
          if (!x.archived) { x.archived = true; changed = true; }
        }
        if (changed) { broadcastSessions(); scheduleSave(); }
        return reply({ t: 'ok' });
      }
      case 'lms-start': {
        const output = await startLmStudio();
        return reply({ t: 'models', output, ...(await listModels()) });
      }
      case 'bionic-start': return reply({ t: 'ok', output: await startBionic() });
      case 'bionic-list': {
        const r = await bionicOneShot(['--list']);
        if (!r.ok) throw new Error(r.error);
        if (Array.isArray(r.effortLevels) && r.effortLevels.length) bionicEffortLevels = r.effortLevels.map(String);
        const externalModels = Array.isArray(r.externalModels) ? r.externalModels.map(String).filter(Boolean) : [];
        // Per-model reasoning tiers (name -> levels), so the phone can offer the selected model's own
        // effort levels instead of Bionic's global enum.
        const modelReasoning = r.modelReasoning && typeof r.modelReasoning === 'object' ? r.modelReasoning : {};
        applyBionicListNames(r.sessionsByProject); // the list has every chat's current name
        recordBionicListMeta(r.sessionsByProject); // and its current model/effort, for cold-open seeds
        bionicNameSyncAt = Date.now();
        // Keep the bridge's view of each chat's model and effort true to Bionic (the header and the
        // settings dialog read them).
        const modelChanged = applyBionicListMeta(r.sessionsByProject);
        // Archived chats come back on every --list (the driver splits them out of sessionsByProject):
        // any bridge session bound to one stays hidden on the phone until Bionic unarchives it.
        let archivedChanged = false;
        if (Array.isArray(r.archivedSessions)) {
          const arch = new Set(r.archivedSessions.map((a) => `${a.project}\n${a.id}`));
          for (const x of [...sessions.values()]) {
            if (x.harness !== 'bionic') continue;
            const b = resolveBionicSession(x);
            const now = !!(b && arch.has(`${b.project}\n${b.sessionId}`));
            if (!!x.archived !== now) { x.archived = now; archivedChanged = true; }
          }
        }
        if (modelChanged || archivedChanged) broadcastSessions();
        if (modelChanged || archivedChanged) scheduleSave();
        return reply({ t: 'bionic-list', projects: r.projects, sessionsByProject: r.sessionsByProject, effortLevels: bionicEffortLevels, externalModels, modelReasoning });
      }
      // Brings the titles of the bridge's Bionic sessions up to date with Bionic (the main list asks on connect).
      case 'bionic-sync-names': return reply({ t: 'ok', changed: await syncBionicNames(!!msg.force) });
      case 'bionic-open': {
        // A row left over from a stale list (the chat was deleted in Bionic a moment ago) must not
        // become a bridge session whose driver retries a dead chat forever. Confirm the chat is still
        // in Bionic before opening a new bridge session on it: a chat already open on the bridge skips
        // the check, and only a definitive "not found" refuses the open (if Bionic cannot answer, the
        // driver tries as before).
        const project = String(msg.project ?? '').trim();
        const chatId = String(msg.session ?? '').trim();
        if (project && chatId && !openBionicSessionFor(project, chatId) && (await bionicChatExists(project, chatId)) === false) {
          throw new Error('That Bionic chat was deleted in Bionic. The list will refresh.');
        }
        return reply({ t: 'created', session: summary(createBionicSession(c, msg, 'attach')) });
      }
      case 'bionic-create': return reply({ t: 'created', session: summary(createBionicSession(c, msg, 'create-in')) });
      case 'bionic-new-project': {
        const name = String(msg.name ?? '').trim();
        if (!name) throw new Error('The project needs a name');
        if (/[\x00-\x1f]/.test(name) || String(msg.folder ?? '').includes('\0')) throw new Error('The project name or folder contains control characters');
        if (name.length > 80) throw new Error('The project name is too long (80 characters max)');
        const want = String(msg.folder ?? '').trim().replace(/^"(.*)"$/, '$1');
        if (!want) throw new Error('Pick a working folder for the project');
        const folder = path.resolve(want);
        if (!safeIsDir(folder)) throw new Error(`There is no folder ${folder} on this computer`);
        const dir = insideRoots(folder);
        if (!dir) throw new Error(`${folder} is outside the folders this bridge allows ("roots" in ${configPath})`);
        bionicHarness();
        const r = await bionicOneShot(['--create-project', name, dir]);
        if (!r.ok) throw new Error(r.error);
        return reply({ t: 'bionic-project', project: r.project });
      }
      case 'bionic-rename': {
        const t = bionicTarget(msg, need);
        const name = String(msg.name ?? '').trim();
        if (!name) throw new Error('The chat needs a name');
        if (/[\x00-\x1f]/.test(name) || name.length > 120) throw new Error('The name is invalid or too long (120 characters max)');
        const r = await bionicOneShot(['--rename', t.project, t.sessionId, name]);
        if (!r.ok) throw new Error(r.error);
        // Every bridge session on this chat takes the new name, not only the one the rename came from.
        applyBionicName(t.project, t.sessionId, name, t.s ? [t.s] : []);
        if (t.s) {
          t.s.bionicSession = t.sessionId;
          pushEvent(t.s, { kind: 'status', text: `Renamed to "${name}" in Bionic` });
          broadcastSessions();
          scheduleSave();
          return reply({ t: 'ok', session: summary(t.s) });
        }
        return reply({ t: 'ok' });
      }
      case 'bionic-move': {
        const t = bionicTarget(msg, need);
        // Open-session callers pass the destination as `project` (legacy); hub callers pass `toProject`
        // because `project` names the chat's current project there.
        const dest = t.s ? String(msg.project ?? '').trim() : String(msg.toProject ?? '').trim();
        if (!dest) throw new Error('Pick a destination project');
        if (dest === t.project) throw new Error('That chat is already in that project');
        const r = await bionicOneShot(['--move', t.project, t.sessionId, dest]);
        if (!r.ok) throw new Error(r.error);
        // Bionic re-IDs the chat on a cross-project move; the old id is dead. Re-adopt the new one
        // everywhere, then restart the attached driver (it still holds the old id in memory).
        const newId = (r.session && r.session.id) || t.sessionId;
        // Every bridge session on the old chat moves with it: the one this came from (msg.id) and any opened
        // from the hub or created on the phone (matched through resolveBionicSession). A session left on the
        // old id would watch a dead chat, and its restarted driver would make a new empty chat in the old project.
        const onChat = [...sessions.values()].filter((x) => {
          if (x.harness !== 'bionic') return false;
          const b = resolveBionicSession(x);
          return !!b && b.project === t.project && b.sessionId === t.sessionId;
        });
        if (t.s && !onChat.includes(t.s)) onChat.push(t.s);
        const bh = harnessList().find((x) => x.id === 'bionic');
        for (const x of onChat) {
          x.bionicProject = dest;
          x.bionicSession = newId;
          x.bionicMode = 'attach'; // respawn attaches to the chat by id instead of creating
          x.bionicReplayed = true; // the transcript already has the history; do not replay it again
          setBionicSessionInMap(x.id, dest, newId);
          // The new driver's catch-up point is now: the moved chat is not news.
          x.bionicSyncedAt = Date.now();
          pushEvent(x, { kind: 'status', text: 'Moved to another Bionic project' });
          const p = procs.get(x.id);
          if (p) { quietKill(p); startProcess(x, bh, null); } // the live driver still holds the old id
        }
        if (onChat.length) broadcastSessions();
        if (t.s) return reply({ t: 'ok', session: summary(t.s), bionicSession: newId });
        return reply({ t: 'ok', bionicSession: newId });
      }
      case 'bionic-delete-chat': {
        const t = bionicTarget(msg, need);
        // Guard: without the force flag (the phone's Delete chat sets it), a chat that still has entries
        // is kept in Bionic; an unknown count (driver/Bionic unreachable) keeps it too. Only a
        // purged chat closes its bridge sessions (see below).
        const forced = msg.force === true;
        let purged = forced;
        if (!forced) {
          const has = await bionicChatHasContent(t.project, t.sessionId);
          purged = has === false;
          if (!purged) console.log(`bionic-delete-chat: kept Bionic chat ${t.sessionId} (entries: ${has === null ? 'unknown' : 'yes'}, no force)`);
        }
        if (purged) {
          const r = await bionicOneShot(['--delete-session', t.project, t.sessionId]);
          // A chat already gone from Bionic is deleted: the purge still closes the bridge sessions
          // left on it (a stale row, a chat removed in the Bionic app, the zombie from 2026-12-30).
          if (!r.ok && !bionicChatGone(r)) throw new Error(r.error);
        }
        // A purged chat takes its bridge sessions with it (every driver attached to it would otherwise
        // watch a dead chat, or recreate an empty one on restart). A KEPT chat keeps them: the phone's
        // dispose-time cleanup asks with no force when it leaves a chat whose replay has not landed
        // yet, and closing the sessions there gave every reopen a brand-new session id with no
        // transcript and no phone disk seed: a black transcript for the length of a full replay
        // (12 session ids on chat f8aade64, 2026-12-27 22:19-22:47 UTC). A kept session is found
        // again by chat id (createBionicSession) and its history returns at once on subscribe.
        if (!purged) return reply({ t: 'ok', removed: [], purged: false });
        const onChat = [...sessions.values()].filter((x) => {
          if (x.harness !== 'bionic') return false;
          const b = resolveBionicSession(x);
          return !!b && b.project === t.project && b.sessionId === t.sessionId;
        });
        if (t.s && !onChat.includes(t.s)) onChat.push(t.s);
        for (const x of onChat) deleteSession(x);
        return reply({ t: 'ok', removed: onChat.map((x) => x.id), purged: true });
      }
      // Queue controls under a queued message on the phone: take it back into the editor, or send
      // it now. The driver owns the queue while attached; without a driver process the persisted
      // queue file is edited directly (remove only; force needs a driver to actually send).
      case 'bionic-queue-remove':
      case 'bionic-queue-force': {
        const force = msg.t === 'bionic-queue-force';
        const s = sessions.get(String(msg.id || ''));
        if (!s) throw new Error('No such session');
        const seq = Number(msg.seq || 0);
        const idx = s.events.findIndex((e) => e.kind === 'user' && e.queued && e.seq === seq);
        if (idx < 0) throw new Error('That queued message is no longer in this chat');
        const old = s.events[idx];
        const text = String(old.text || '');
        const p = procs.get(s.id);
        if (force && !p) throw new Error('This chat has no driver attached right now; open it and force again');
        if (p) rpcWrite(p, { type: 'queue-op', op: force ? 'force' : 'remove', text, qid: seq });
        else pendingFileEdit(s, text, seq);
        s.events.splice(idx, 1);
        broadcastEventRemoved(s, seq);
        if (force) pushEvent(s, { kind: 'user', text, ts: Date.now(), interrupt: true, queued: false, steer: false, thumbs: old.thumbs || [], files: old.files || [], fileSizes: old.fileSizes || [], photos: old.photos || [] });
        scheduleSave();
        markTranscript(s);
        return reply({ t: 'ok' });
      }
      case 'bionic-fork-chat': {
        const t = bionicTarget(msg, need);
        const r = await bionicOneShot(['--fork', t.project, t.sessionId, String(msg.entryId || '').trim(), String(msg.text || '').trim()], 60000);
        if (!r.ok) throw new Error(r.error);
        const newId = String(r.sessionId || '');
        if (!newId) throw new Error('Bionic did not fork the chat');
        const s = createBionicSession(c, { ...msg, project: t.project, session: newId, title: '' }, 'attach');
        return reply({ t: 'created', session: summary(s), forkedFrom: t.sessionId });
      }
      case 'bionic-delete-project': {
        const project = String(msg.project ?? '').trim();
        if (!project) throw new Error('Which project?');
        // Same ids the driver hides: Bionic refuses to trash its built-in projects, so fail
        // here with a plain sentence instead of letting the RPC die on Bionic's assert.
        const BUILTIN = new Set(['default-project-identifier', 'd49037d8-47f4-5808-9028-c707de117f8f', '635e2fda-18a1-5f72-b988-792a1a749cac']);
        if (BUILTIN.has(project)) throw new Error('Bionic does not allow deleting its built-in projects ("No Project" and "Orchestration"). Delete the individual chats inside them instead.');
        // Bionic asks on the desktop before trashing a project; trash-clicker.ps1 clicks that
        // confirm while the driver waits, so the whole delete happens from the phone.
        try {
          // Do NOT add detached:true here: a detached child with ignored stdio never runs at
          // all (the clicker silently died and every delete timed out at 30s).
          const clicker = spawn('powershell.exe', ['-NoProfile', '-ExecutionPolicy', 'Bypass', '-File', path.join(path.dirname(fileURLToPath(import.meta.url)), 'trash-clicker.ps1'), '50'], { windowsHide: true, stdio: 'ignore' });
          clicker.on('error', () => {});
        } catch {}
        const r = await bionicOneShot(['--delete-project', project], 75000);
        if (!r.ok) throw new Error(r.error);
        // Every chat in the project is gone; close and remove the bridge sessions that were on them.
        const onProject = [...sessions.values()].filter((x) => {
          if (x.harness !== 'bionic') return false;
          const b = resolveBionicSession(x);
          return !!b && b.project === project;
        });
        for (const x of onProject) deleteSession(x);
        return reply({ t: 'ok', removed: onProject.map((x) => x.id), deletedSessions: r.deletedSessions });
      }
      case 'bionic-side-chat': {
        const t = bionicTarget(msg, need);
        const entry = String(msg.entry ?? '').trim();
        const r = await bionicOneShot(['--side-chat', t.project, t.sessionId, ...(entry ? [entry] : [])]);
        if (!r.ok) throw new Error(r.error);
        const side = r.sideChat;
        if (!side || !side.id) throw new Error('Bionic did not create the side chat');
        // Adopt the new Bionic chat as its own bridge session (attach mode), then the normal screen takes over.
        const ns = createBionicSession(c, { project: t.project, session: side.id, title: 'Side chat' }, 'attach');
        return reply({ t: 'created', session: summary(ns) });
      }
      case 'bionic-set-model': {
        const t = bionicTarget(msg, need);
        const model = String(msg.model ?? '').trim();
        if (!model) throw new Error('Pick a model');
        if (/[\x00-\x1f]/.test(model) || model.length > 200) throw new Error('The model id is invalid or too long');
        // In place, like the PC's model dropdown: bridge -> driver -> Bionic setSessionModel. The chat keeps
        // its history, so the new model answers the next message with the conversation carried over.
        const r = await bionicOneShot(['--set-model', t.project, t.sessionId, model]);
        if (!r.ok) throw new Error(r.error);
        const s = need(msg.id);
        s.model = model;
        rememberBionicChatMeta(t.project, t.sessionId, model, undefined);
        pushEvent(s, { kind: 'status', text: `Model: ${model} - the next message uses it (a cold model loads first)` });
        broadcastSessions();
        scheduleSave();
        return reply({ t: 'ok', model: String(r.modelSet ?? model) });
      }
      case 'bionic-set-effort': {
        const t = bionicTarget(msg, need);
        const level = String(msg.level ?? '').trim();
        if (!level) throw new Error('Pick an effort level');
        const r = await bionicOneShot(['--set-effort', t.project, t.sessionId, level]);
        if (!r.ok) throw new Error(r.error);
        const effortSet = String(r.effortSet ?? level);
        rememberBionicChatMeta(t.project, t.sessionId, undefined, effortSet);
        const s = t.s || (msg.id ? need(msg.id) : null);
        if (s && (s.thinking || '') !== effortSet) { s.thinking = effortSet; broadcastSessions(); scheduleSave(); }
        return reply({ t: 'ok', effort: String(r.effortSet ?? '') });
      }
      case 'bionic-set-shell-mode': {
        const s = need(msg.id);
        if (s.harness !== 'bionic') throw new Error('This is not a Bionic chat open on the bridge');
        const t = bionicTarget(msg, need);
        const mode = String(msg.mode ?? '').trim();
        if (!['off', 'manualReview', 'autoReview', 'allowAll'].includes(mode)) throw new Error(`Unknown approval method: ${mode || '(empty)'}`);
        const r = await bionicOneShot(['--set-shell-mode', t.project, t.sessionId, mode]);
        if (!r.ok) throw new Error(r.error);
        return reply({ t: 'ok', shellMode: r.shellMode });
      }
      case 'bionic-get-chat-status': {
        const t = bionicTarget(msg, need);
        const r = await bionicOneShot(['--chat-status', t.project, t.sessionId]);
        if (!r.ok) throw new Error(r.error);
        const model = String(r.model ?? '');
        const effort = String(r.effort ?? '');
        rememberBionicChatMeta(t.project, t.sessionId, model, effort);
        const s = t.s;
        if (s) {
          let changed = false;
          if (model && s.model !== model) { s.model = model; changed = true; }
          if (effort !== (s.thinking || '')) { s.thinking = effort; changed = true; }
          if (changed) { broadcastSessions(); scheduleSave(); }
        }
        return reply({ t: 'ok', shellMode: String(r.shellMode ?? ''), effort, model });
      }
      case 'bionic-context-usage': {
        // Bionic's own token estimate for this chat (the context-usage bar by its composer) and the
        // context window of the chat's model, for the phone's "125.0k / 229.4k" readout.
        const t = bionicTarget(msg, need);
        const r = await bionicOneShot(['--context-usage', t.project, t.sessionId], 30000);
        if (!r.ok) throw new Error(r.error);
        const u = r.usage || {};
        return reply({ t: 'ok', used: Number(u.total) || 0, before: Number(u.before) || 0, self: Number(u.self) || 0, max: Number(r.maxContext) || 0, model: String(r.model || '') });
      }
      case 'bionic-forkable': {
        // Assistant replies in this chat that have an assistantTurnEnd fork point after them. The phone
        // only draws its fork icon on these, so a reply that cannot be forked (interrupted or still
        // running) never offers the action.
        const t = bionicTarget(msg, need);
        const r = await bionicOneShot(['--forkable', t.project, t.sessionId], 30000);
        if (!r.ok) throw new Error(r.error);
        return reply({ t: 'ok', prefixes: Array.isArray(r.prefixes) ? r.prefixes : [] });
      }
      case 'ls': return reply({ t: 'ls', ...listDir(msg.path) });
      case 'create': {
        const s = createSession(msg);
        c.subs.add(s.id);
        return reply({ t: 'created', session: summary(s) });
      }
      case 'subscribe': {
        const s = need(msg.id);
        c.subs.add(s.id);
        reviveBionic(s);
        const after = Number(msg.after) || 0;
        return reply({ t: 'history', id: s.id, session: summary(s), events: s.events.filter((e) => e.seq > after), activity: s.activity || null });
      }
      case 'unsubscribe': c.subs.delete(msg.id); return reply({ t: 'ok' });
      case 'send': {
        const text = String(msg.text ?? '');
        const images = (Array.isArray(msg.images) ? msg.images : []).slice(0, MAX_IMAGES)
          .filter((i) => i && typeof i.data === 'string' && /^image\/(jpeg|png|webp)$/.test(i.mimeType));
        const thumbs = (Array.isArray(msg.thumbs) ? msg.thumbs : []).slice(0, MAX_IMAGES).filter((t) => typeof t === 'string' && t.length < 40000);
        const files = parseFiles(msg.files, msg.id);
        // Bionic skills picked in the composer: SKILL.md paths the driver turns into resource parts.
        const skills = (Array.isArray(msg.skills) ? msg.skills : []).slice(0, 8)
          .filter((x) => typeof x === 'string' && x.trim()).map((x) => x.trim());
        if (!text.trim() && !images.length && !files.length && !skills.length) throw new Error('Empty message');
        if (Buffer.byteLength(text) > MAX_PROMPT) throw new Error('Message is too long (100 KB max)');
        const s = need(msg.id);
        const cid = typeof msg.cid === 'string' ? msg.cid.slice(0, 64) : '';
        // A phone that lost the connection mid-send retries with the same cid; don't run the message twice.
        if (cid && s.recentCids?.includes(cid)) return reply({ t: 'ok', duplicate: true });
        sendToSession(s, text, images, thumbs, msg.interrupt === true, files, cid, skills);
        if (cid) s.recentCids = [...(s.recentCids || []).slice(-49), cid];
        return reply({ t: 'ok' });
      }
      case 'revert-message': {
        // The phone sent a message's text back to its composer (the swirl on a user bubble). Drop that
        // message and everything after it from this transcript, tell the phone so it rebuilds the chat from
        // the shorter list, and have the driver roll Bionic's own copy back in parallel. The driver's queue
        // keeps the rollback ahead of a resend that follows right away.
        const s = need(msg.id);
        const seq = Number(msg.seq) || 0;
        const text = String(msg.text ?? '');
        const entryId = typeof msg.entryId === 'string' ? msg.entryId : '';
        let target = seq ? s.events.find((e) => e.kind === 'user' && e.seq === seq) : null;
        if (!target) {
          const want = text.replace(/\s+/g, ' ').trim();
          target = [...s.events].reverse().find((e) => e.kind === 'user' && (!want || e.text.replace(/\s+/g, ' ').trim() === want));
        }
        if (!target) throw new Error('That message is no longer in this chat');
        const fromSeq = target.seq;
        const h = harnessList().find((x) => x.id === s.harness);
        const p = procs.get(s.id) || (h && h.mode === 'rpc' ? startProcess(s, h, null) : null);
        // A turn was live in this chat: the rollback below cancels it. Mute its leftover records
        // and drop what is still buffered for it before truncating (a pending stream flush would
        // otherwise land after the undo note; the cancelled call's error used to land in the chat).
        if (h && h.id === 'bionic' && p && p.beginRevert && (s.state === 'running' || s.state === 'waiting')) p.beginRevert();
        s.events = s.events.filter((e) => e.seq < fromSeq);
        // The entries this removed are gone from the transcript: a driver that respawns later must catch
        // up from here, not re-deliver what the revert just dropped.
        s.bionicSyncedAt = Date.now();
        markTranscript(s);
        scheduleSave();
        for (const c of clients) if (c.subs.has(s.id)) c.send({ t: 'truncated', id: s.id, fromSeq });
        // The undo gets a calm status line in the chat (like Interrupted), never silence or an error.
        pushEvent(s, { kind: 'status', text: 'Message undone' });
        if (h && h.mode === 'rpc' && p) {
          rpcWrite(p, { type: 'revert-message', entryId: entryId || target.entryId || '', text: target.text });
        }
        return reply({ t: 'ok' });
      }
      case 'set-model': setModel(need(msg.id), msg.model, msg.provider); return reply({ t: 'ok' });
      case 'set-review': setReview(need(msg.id), msg.enabled !== false, msg.model, msg.provider); return reply({ t: 'ok' });
      case 'set-effort': setEffort(need(msg.id), String(msg.level)); return reply({ t: 'ok' });
      case 'stdin': writeRaw(need(msg.id), String(msg.data ?? '')); return reply({ t: 'ok' });
      case 'answer': answerAsk(need(msg.id), String(msg.askId), msg); return reply({ t: 'ok' });
      case 'stop': stopSession(need(msg.id), msg.signal === 'SIGTERM' ? 'SIGTERM' : 'SIGINT'); return reply({ t: 'ok' });
      case 'restart': {
        const s = need(msg.id);
        const h = harnessList().find((x) => x.id === s.harness);
        if (!h || h.mode !== 'interactive') throw new Error('Only interactive sessions can be restarted');
        if (!procs.get(s.id)) startProcess(s, h, null);
        return reply({ t: 'ok' });
      }
      case 'rename': {
        const s = need(msg.id);
        const title = String(msg.title || s.title).slice(0, 120);
        if (title !== s.title) { s.title = title; broadcastSessions(); scheduleSave(); markTranscript(s); } // a driver re-sends the name it already gave
        return reply({ t: 'ok' });
      }
      case 'files': return reply({ t: 'files', ...listSessionFiles(need(msg.id)) });
      case 'delete': {
        const s = need(msg.id);
        // Aborted-empty-chat cleanup asks for the Bionic chat to go too: the phone's session snapshot can
        // miss the chat id at dispose time (a create-in session learns it from the driver's mapping file),
        // so resolve the target from the bridge's own record here. Side-panel closes do not set the flag,
        // so those chats stay in Bionic on purpose.
        if (msg.dropBionic && s.harness === 'bionic') {
          const b = resolveBionicSession(s);
          if (b && b.sessionId) {
            // Guard: only a forced delete (the phone's Delete chat) purges a chat that still has entries.
            // The dispose cleanup (dropBionic, no force) closes the bridge session but leaves a chat with
            // content alive in Bionic, even when the phone's snapshot looked empty. Unknown counts keep too.
            const keep = msg.force !== true && (await bionicChatHasContent(b.project, b.sessionId)) !== false;
            if (!keep) {
              try {
                const r = await bionicOneShot(['--delete-session', b.project, b.sessionId]);
                if (!r.ok && !bionicChatGone(r)) console.error(`bionic cleanup for ${s.id} failed: ${r.error || 'no result'}`);
              } catch (e) { console.error(`bionic cleanup for ${s.id} failed: ${e.message || e}`); }
            } else {
              // The chat is still in Bionic with content, so its bridge session stays too: closing it
              // would cost the next open its id (and with it this transcript and the phone's disk
              // seed) and replay the whole chat again behind a black screen (2026-12-27).
              console.log(`delete: kept Bionic chat ${b.sessionId} (has entries, no force); bridge session ${s.id} stays`);
              return reply({ t: 'ok', kept: true });
            }
          }
        }
        deleteSession(s);
        return reply({ t: 'ok' });
      }
      case 'ping': return reply({ t: 'pong' });
      default: throw new Error(`Unknown message type: ${msg.t}`);
    }
  } catch (e) {
    reply({ t: 'error', error: String(e.message || e) });
  }
}

// ---------------------------------------------------------------- pairing

const givenPairingCode = flag('--pairing-code');
const pairing = {
  code: typeof givenPairingCode === 'string' && /^\d{6}$/.test(givenPairingCode) ? givenPairingCode : String(crypto.randomInt(0, 1000000)).padStart(6, '0'),
  expires: Date.now() + 10 * 60 * 1000,
  failures: 0,
};

function tokenOk(given) {
  if (typeof given !== 'string') return false;
  const a = crypto.createHash('sha256').update(given).digest();
  const b = crypto.createHash('sha256').update(config.token).digest();
  return crypto.timingSafeEqual(a, b);
}

function readBody(req, limit = 4096) {
  return new Promise((resolve, reject) => {
    let size = 0;
    const chunks = [];
    req.on('data', (d) => { size += d.length; if (size > limit) { reject(new Error('too large')); req.destroy(); } else chunks.push(d); });
    req.on('end', () => resolve(Buffer.concat(chunks).toString('utf8')));
    req.on('error', reject);
  });
}

function json(res, status, obj) {
  res.writeHead(status, { 'content-type': 'application/json', 'cache-control': 'no-store' });
  res.end(JSON.stringify(obj));
}

// ---------------------------------------------------------------- http server

// Every HTTP request goes through here: an unexpected exception answers 500 instead of becoming an
// unhandled rejection, which would take the whole bridge (and every running session) down.
async function onRequest(req, res) {
  try {
    await routeRequest(req, res);
  } catch (e) {
    let where = '';
    try { where = new URL(req.url, 'http://x').pathname; } catch {} // never log the query (it can hold a token)
    console.error(`HTTP ${req.method} ${where || '(bad URL)'} failed: ${(e && e.stack) || e}`);
    try {
      if (!res.headersSent) json(res, 500, { error: `The bridge hit an unexpected error: ${(e && e.message) || e}` });
      else res.destroy();
    } catch {}
  }
}

// GET /file serves only Bionic's projects store (it holds each project's workspace, the folder Bionic's
// agent works in) and the folders of sessions open on this bridge; never the bridge's own config folder.
// Not the bridge roots: those default to the whole computer, which would expose ~/.ssh and API keys.
const isUnder = (child, dir) => samePath(child).startsWith(samePath(dir.endsWith(path.sep) ? dir : dir + path.sep));

function fileScopeDirs() {
  const dirs = [];
  const add = (p) => { try { const r = realpath(p); if (safeIsDir(r)) dirs.push(r); } catch {} };
  add(BIONIC_PROJECTS_DIR);
  // Each project's workspace by its real path too, in case it is a link to a folder elsewhere.
  try { for (const id of fs.readdirSync(BIONIC_PROJECTS_DIR)) add(path.join(BIONIC_PROJECTS_DIR, id, 'workspace')); } catch {}
  // Extra folders the owner explicitly allows (config.json: extraFileScopeDirs), e.g. the
  // media-generation folders whose videos the model posts by local path.
  for (const p of Array.isArray(config.extraFileScopeDirs) ? config.extraFileScopeDirs : []) add(p);
  let home = '';
  try { home = realpath(os.homedir()); } catch {}
  for (const s of sessions.values()) {
    let r;
    try { r = realpath(s.cwd); } catch { continue; }
    // A session in a drive root or the user folder (a Bionic chat whose project folder is missing falls
    // back to home) must not open the whole drive or ~/.ssh.
    if (samePath(r) === samePath(path.parse(r).root)) continue;
    if (home && (samePath(r) === samePath(home) || isUnder(home, r))) continue;
    if (safeIsDir(r)) dirs.push(r);
  }
  return dirs;
}

// WS 'files': the files in a session's folder, for the phone's Artifacts panel. A Bionic chat lists its
// project workspace (the folder Bionic's agent works in); any other session lists its own folder. Newest
// first, capped in count and depth so a big tree stays cheap. Same limits as GET /file: never a drive root
// or the user folder (a Bionic chat whose project folder is missing falls back to home).
const FILES_SKIP_DIRS = new Set(['.git', '.gradle', '.kotlin', '.idea', 'node_modules', '__pycache__', '.venv', 'venv']);
const FILES_WALK_MAX = 100000; // safety net while collecting, so a pathological tree cannot exhaust memory; no display cap: every file the walk finds is returned
const FILES_DEPTH = 6;
const FILE_DOWNLOAD_MAX = 10 * 1024 * 1024 * 1024; // keep in step with the GET /file cap (and DOWNLOAD_MAX_BYTES in the app)
function listSessionFiles(s) {
  let root = null;
  if (s.harness === 'bionic' && s.bionicProject) {
    try { const r = realpath(path.join(BIONIC_PROJECTS_DIR, String(s.bionicProject), 'workspace')); if (safeIsDir(r)) root = r; } catch {}
  }
  if (!root) {
    try { root = realpath(s.cwd); } catch {}
  }
  if (!root || !safeIsDir(root)) throw new Error('This chat has no folder on the computer');
  let home = '';
  try { home = realpath(os.homedir()); } catch {}
  if (samePath(root) === samePath(path.parse(root).root) || (home && (samePath(root) === samePath(home) || isUnder(home, root)))) {
    throw new Error('This chat works in a drive root or your user folder, so its files are not listed');
  }
  const files = [];
  const walk = (dir, depth) => {
    let entries;
    try { entries = fs.readdirSync(dir, { withFileTypes: true }); } catch { return; }
    for (const e of entries) {
      if (files.length >= FILES_WALK_MAX) return;
      if (e.name.startsWith('.')) continue; // also covers .git, .gradle, .kotlin, .idea, .venv
      const full = path.join(dir, e.name);
      if (e.isDirectory()) {
        if (depth < FILES_DEPTH && !FILES_SKIP_DIRS.has(e.name)) walk(full, depth + 1);
        continue;
      }
      if (!e.isFile()) continue; // links are skipped: no loops, no escapes
      let st;
      try { st = fs.statSync(full); } catch { continue; }
      files.push({ name: e.name, path: full, rel: path.relative(root, full).split(path.sep).join('/'), size: st.size, mtime: Math.round(st.mtimeMs), over: st.size > FILE_DOWNLOAD_MAX });
    }
  };
  walk(root, 1);
  files.sort((a, b) => b.mtime - a.mtime);
  return { root, files };
}

// Bionic's file store: .internal/files/<first 2 chars of key>/<key>, the key looked up in the project's
// ng-sessions.sqlite by content hash. Node's built-in sqlite (Node 22.5+); cached by hash, re-checked
// against the file's mtime so a replaced file is never served stale.
let sqlitePromise = null;
const attachedFileCache = new Map(); // fileSha256Base64 -> { file, mtimeMs }
// The driver tells the bridge each attachment as it streams by, but only while it is running; a chat
// opened on a fresh bridge has old attachments it never saw. Fall back to Bionic's own record: the
// stateChange entry keyed ngGlobal:attachments:<id> carries the content hash.
async function attachedHashFor(project, id) {
  try {
    sqlitePromise ??= import('node:sqlite');
    const { DatabaseSync } = await sqlitePromise;
    const db = new DatabaseSync(path.join(os.homedir(), '.lmstudio', 'apps', 'bionic', 'projects', project, '.internal', 'ng-sessions.sqlite'), { readOnly: true });
    let hash = null;
    try {
      const row = db.prepare("SELECT entry_json FROM chat_entries WHERE entry_json LIKE ? LIMIT 1").get('%ngGlobal:attachments:' + id + '%');
      if (row) {
        for (const ch of JSON.parse(row.entry_json).stateChanges || []) {
          if (ch.key === `ngGlobal:attachments:${id}` && ch.value?.fileSha256Base64) { hash = ch.value.fileSha256Base64; break; }
        }
      }
    } finally { db.close(); }
    return hash;
  } catch (e) {
    return null;
  }
}

async function attachedFileFor(project, fileSha256Base64) {
  if (!/^[A-Za-z0-9+/=]{20,}$/.test(fileSha256Base64)) return null;
  const cached = attachedFileCache.get(fileSha256Base64);
  if (cached) {
    try { if (fs.statSync(cached.file).mtimeMs === cached.mtimeMs) return cached.file; } catch {}
    attachedFileCache.delete(fileSha256Base64);
  }
  try {
    sqlitePromise ??= import('node:sqlite');
    const { DatabaseSync } = await sqlitePromise;
    const db = new DatabaseSync(path.join(os.homedir(), '.lmstudio', 'apps', 'bionic', 'projects', project, '.internal', 'ng-sessions.sqlite'), { readOnly: true });
    let key = null;
    try { key = db.prepare('SELECT file_store_key FROM file_references WHERE file_sha256_base64 = ? LIMIT 1').get(fileSha256Base64)?.file_store_key; } finally { db.close(); }
    if (!key || !/^[A-Za-z0-9_-]{20,}$/.test(key)) return null;
    // The store puts the key's first 2 chars in the folder and the rest as the filename.
    const file = path.join(os.homedir(), '.lmstudio', 'apps', 'bionic', 'projects', project, '.internal', 'files', key.slice(0, 2), key.slice(2));
    const st = fs.statSync(file);
    if (!st.isFile()) return null;
    attachedFileCache.set(fileSha256Base64, { file, mtimeMs: st.mtimeMs });
    if (attachedFileCache.size > 200) attachedFileCache.delete(attachedFileCache.keys().next().value);
    return file;
  } catch (e) {
    return null;
  }
}

async function routeRequest(req, res) {
  const url = new URL(req.url, 'http://x');
  if (req.method === 'GET' && (url.pathname === '/' || url.pathname === '/index.html')) {
    res.writeHead(200, {
      'content-type': 'text/html; charset=utf-8',
      'cache-control': 'no-store',
      'x-frame-options': 'DENY',
      'referrer-policy': 'no-referrer',
      'content-security-policy': "default-src 'none'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; img-src data:; connect-src 'self'; frame-ancestors 'none'; base-uri 'none'; form-action 'none'",
    });
    return res.end(WEB_PAGE);
  }
  if (req.method === 'GET' && url.pathname === '/local-token') {
    // Lets the page open without a token when it is loaded on this computer itself. The Host check stops
    // DNS-rebinding pages, and other sites can't read the reply because it carries no CORS headers.
    const fromHere = /^(127\.|::1$|::ffff:127\.)/.test(req.socket.remoteAddress || '');
    const hostName = (req.headers.host || '').replace(/:\d+$/, '').replace(/^\[|\]$/g, '').toLowerCase();
    const site = req.headers['sec-fetch-site'];
    if (fromHere && ['localhost', '127.0.0.1', '::1'].includes(hostName) && (!site || site === 'same-origin')) {
      return json(res, 200, { token: config.token });
    }
    return json(res, 403, { error: 'Only available on the computer running the bridge' });
  }
  if (req.method === 'GET' && url.pathname === '/health') {
    return json(res, 200, { ok: true, name: 'harness-bridge', version: VERSION, protocol: PROTOCOL, host: os.hostname() });
  }
  if (req.method === 'POST' && url.pathname === '/pair') {
    let body = {};
    try { body = JSON.parse(await readBody(req)); } catch {}
    if (pairing.failures >= 10 || Date.now() > pairing.expires) {
      return json(res, 410, { error: 'Pairing code expired. Restart the bridge to get a new one.' });
    }
    const given = String(body.code || '').replace(/\D/g, '');
    if (given.length === 6 && crypto.timingSafeEqual(Buffer.from(given), Buffer.from(pairing.code))) {
      pairing.expires = 0;
      console.log(`Paired a device (${body.device || 'unknown'}) from ${req.socket.remoteAddress}`);
      return json(res, 200, { token: config.token, host: os.hostname() });
    }
    pairing.failures++;
    await new Promise((r) => setTimeout(r, 750));
    return json(res, 401, { error: 'Wrong pairing code' });
  }
  if (url.pathname === '/upload') {
    // Big files from the phone, in chunks streamed to disk (see handleUpload). Token-checked like /file.
    if (req.method !== 'POST') { req.resume(); return json(res, 405, { error: 'Use POST' }); }
    return handleUpload(req, res, url);
  }
  if (req.method === 'GET' && url.pathname === '/photo') {
    // The full-resolution photo sent with a chat message (user events name them under "photos"; the event itself
    // only carries 200 px thumbs). Token-checked like /file; only names saveUploads() makes, in that session's folder.
    const token = (req.headers.authorization || '').startsWith('Bearer ') ? req.headers.authorization.slice(7) : url.searchParams.get('token');
    if (!tokenOk(token)) return json(res, 401, { error: 'Missing or wrong token' });
    const sid = String(url.searchParams.get('session') || '');
    const name = String(url.searchParams.get('name') || '');
    const m = /^\d{1,16}-\d{1,2}\.(jpg|png|webp)$/.exec(name);
    if (!UPLOAD_ID_RE.test(sid) || !sessions.has(sid) || !m) return json(res, 400, { error: 'Unknown session or bad photo name' });
    const file = path.join(UPLOADS_ROOT, sid, name);
    let st;
    try { st = fs.statSync(file); } catch { return json(res, 404, { error: 'That photo is no longer on the computer' }); }
    if (!st.isFile()) return json(res, 404, { error: 'That photo is no longer on the computer' });
    res.writeHead(200, {
      'content-type': m[1] === 'png' ? 'image/png' : m[1] === 'webp' ? 'image/webp' : 'image/jpeg',
      'content-length': st.size,
      'cache-control': 'no-store',
    });
    const stream = fs.createReadStream(file);
    stream.on('error', () => { try { res.destroy(); } catch {} });
    return stream.pipe(res);
  }
  if (req.method === 'GET' && url.pathname === '/attached') {
    // A picture the model attached in a Bionic chat (the ![alt](bionic-attached://<id>.<ext>) in its
    // text): the driver recorded id -> content hash, and the bytes live in Bionic's file store. The
    // phone caches the file, so expanding it in the chat never re-downloads or saves it to the phone.
    const token = (req.headers.authorization || '').startsWith('Bearer ') ? req.headers.authorization.slice(7) : url.searchParams.get('token');
    if (!tokenOk(token)) return json(res, 401, { error: 'Missing or wrong token' });
    const sid = String(url.searchParams.get('session') || '');
    const id = String(url.searchParams.get('id') || '');
    const s = sessions.get(sid);
    const b = s && s.harness === 'bionic' ? resolveBionicSession(s) : null;
    let att = b && /^[A-Za-z0-9_-]{1,32}$/.test(id) ? s.attachments?.[id] : null;
    if (!att && b) {
      const hash = await attachedHashFor(b.project, id);
      if (hash) att = (s.attachments ??= {})[id] = { fileName: '', fileSha256Base64: hash, fileSizeBytes: 0 };
    }
    if (!att) return json(res, 404, { error: 'That picture is not known to this chat yet' });
    const file = await attachedFileFor(b.project, att.fileSha256Base64);
    if (!file) return json(res, 404, { error: 'That picture is no longer on the computer' });
    let st;
    try { st = fs.statSync(file); } catch { return json(res, 404, { error: 'That picture is no longer on the computer' }); }
    // The store's filename carries no extension, so sniff the magic bytes (the phone decodes by content,
    // but a correct type keeps any other viewer happy).
    const head = Buffer.alloc(8);
    const fd = fs.openSync(file, 'r'); fs.readSync(fd, head, 0, 8, 0); fs.closeSync(fd);
    const isFtyp = head[4] === 0x66 && head[5] === 0x74 && head[6] === 0x79 && head[7] === 0x70; // mp4/mov container
    const mime = head[0] === 0x89 && head[1] === 0x50 ? 'image/png' : head[0] === 0xff && head[1] === 0xd8 ? 'image/jpeg'
      : head[0] === 0x47 && head[1] === 0x49 ? 'image/gif' : head[0] === 0x52 && head[3] === 0x46 ? 'image/webp'
      : head[0] === 0x1a && head[1] === 0x45 && head[2] === 0xdf && head[3] === 0xa3 ? 'video/webm'
      : isFtyp ? (head[8] === 0x71 && head[9] === 0x74 ? 'video/quicktime' : 'video/mp4') : 'image/jpeg';
    // Same keyframe-dense treatment as /file for videos the model attached.
    let serveFile = file;
    let serveSt = st;
    let serveMime = mime;
    if (mime === 'video/mp4' || mime === 'video/quicktime' || mime === 'video/webm') {
      const variant = await kfVariantFor(file, st);
      if (variant) {
        try { serveSt = fs.statSync(variant); serveFile = variant; serveMime = 'video/mp4'; } catch {}
      }
    }
    res.writeHead(200, { 'content-type': serveMime, 'content-length': serveSt.size, 'cache-control': 'private, max-age=86400' });
    const stream = fs.createReadStream(serveFile);
    stream.on('error', () => { try { res.destroy(); } catch {} });
    return stream.pipe(res);
  }
  if (req.method === 'GET' && url.pathname === '/file') {
    // Streams a single file from the computer to the phone. Token-checked (Bearer or ?token=) and
    // limited to fileScopeDirs(): Bionic project files and the folders of open sessions, never the
    // bridge config folder. The path is checked after realpath, so ".." and symlinks can't escape.
    const token = (req.headers.authorization || '').startsWith('Bearer ') ? req.headers.authorization.slice(7) : url.searchParams.get('token');
    if (!tokenOk(token)) return json(res, 401, { error: 'Missing or wrong token' });
    const want = String(url.searchParams.get('path') || '').trim().replace(/^"(.*)"$/, '$1').replace(/^~(?=$|[\\/])/, os.homedir());
    if (!want) return json(res, 400, { error: 'Missing ?path=' });
    const sid = String(url.searchParams.get('session') || '');
    const viewedPaths = sid && sessions.get(sid)?.viewedPaths instanceof Set ? sessions.get(sid).viewedPaths : undefined;
    const resolved = path.resolve(want);
    let real = null;
    try { real = realpath(resolved); } catch {}
    const target = real || resolved; // a missing file is judged by where it would be (404 inside the scope, 403 outside)
    let cfgDir = path.dirname(configPath);
    try { cfgDir = realpath(cfgDir); } catch {}
    // In scope, or a file this session's driver reported as viewed with view_images (the phone
    // shows it via the lifted ![name](path) line). The config folder stays blocked either way.
    if (isUnder(target, cfgDir) || isUnder(resolved, path.dirname(configPath)) ||
        (!fileScopeDirs().some((d) => isUnder(target, d)) && !(viewedPaths && viewedPaths.has(target)))) {
      return json(res, 403, { error: 'Only files in Bionic projects, in the folder of a session open on this bridge, or viewed by the agent in this session can be downloaded' });
    }
    if (!real) return json(res, 404, { error: 'No such file' });
    let st;
    try { st = fs.statSync(real); } catch { return json(res, 404, { error: 'No such file' }); }
    if (st.isDirectory()) return json(res, 400, { error: 'That is a folder, not a file' });
    if (st.size > FILE_DOWNLOAD_MAX) return json(res, 413, { error: `That file is over ${humanSize(FILE_DOWNLOAD_MAX)}; open it on the computer` });
    const ext = path.extname(real).toLowerCase();
    const MIME = { '.png': 'image/png', '.jpg': 'image/jpeg', '.jpeg': 'image/jpeg', '.webp': 'image/webp', '.gif': 'image/gif', '.mp4': 'video/mp4', '.mov': 'video/quicktime', '.webm': 'video/webm', '.mkv': 'video/x-matroska', '.pdf': 'application/pdf', '.txt': 'text/plain; charset=utf-8', '.md': 'text/markdown; charset=utf-8', '.json': 'application/json', '.csv': 'text/csv; charset=utf-8', '.html': 'text/html; charset=utf-8', '.xml': 'application/xml', '.zip': 'application/zip', '.apk': 'application/vnd.android.package-archive' };
    // Videos are served as a keyframe-dense re-encode when one is cached or can be made
    // (kfVariantFor): the phone's scrubber then seeks without decoding from t=0 every time.
    // The filename in the headers stays the source's; only the bytes change.
    let serveFile = real;
    let serveSt = st;
    let serveMime = MIME[ext] || 'application/octet-stream';
    if (KF_VIDEO_EXTS.has(ext)) {
      const variant = await kfVariantFor(real, st);
      if (variant) {
        try { serveSt = fs.statSync(variant); serveFile = variant; serveMime = 'video/mp4'; } catch {}
      }
    }
    // Header values must be Latin-1 (Node throws ERR_INVALID_CHAR otherwise), so filename= is plain ASCII
    // and filename* (RFC 6266 / 5987) carries the real UTF-8 name for clients that read it.
    const name = path.basename(real);
    const asciiName = name.replace(/[^\x20-\x7e]/g, '_').replace(/["\\]/g, '_').trim() || 'download';
    const utf8Name = encodeURIComponent(name).replace(/['()*]/g, (c) => `%${c.charCodeAt(0).toString(16).toUpperCase()}`);
    const total = serveSt.size;
    const lastModified = serveSt.mtime.toUTCString();
    const headers = {
      'content-type': serveMime,
      'content-disposition': `attachment; filename="${asciiName}"; filename*=UTF-8''${utf8Name}`,
      'cache-control': 'no-store',
      'accept-ranges': 'bytes',
      'last-modified': lastModified,
    };
    // Range (one range only): "bytes=N-", "bytes=N-M" or the suffix form "bytes=-N"; lets the phone pause and
    // resume a big download. Malformed, multi-range or unsatisfiable (start past the end) answers 416. With an
    // If-Range that is not this file's Last-Modified (it changed since the pause) the Range is ignored: full 200.
    let start = 0;
    let end = total - 1;
    const ifRange = req.headers['if-range'];
    const range = ifRange !== undefined && ifRange !== lastModified ? undefined : req.headers.range;
    if (range !== undefined) {
      const m = /^bytes=(\d*)-(\d*)$/.exec(String(range).trim());
      let ok = false;
      if (m && (m[1] !== '' || m[2] !== '')) {
        if (m[1] === '') {
          const n = Number(m[2]);
          if (Number.isSafeInteger(n) && n > 0) { start = Math.max(0, total - n); end = total - 1; ok = true; }
        } else {
          start = Number(m[1]);
          end = m[2] === '' ? total - 1 : Math.min(Number(m[2]), total - 1);
          ok = Number.isSafeInteger(start) && Number.isSafeInteger(end) && end >= start;
        }
      }
      if (!ok || start >= total) {
        res.writeHead(416, { 'content-range': `bytes */${total}`, 'accept-ranges': 'bytes', 'cache-control': 'no-store' });
        return res.end();
      }
      res.writeHead(206, { ...headers, 'content-range': `bytes ${start}-${end}/${total}`, 'content-length': end - start + 1 });
    } else {
      res.writeHead(200, { ...headers, 'content-length': total });
    }
    const stream = range !== undefined ? fs.createReadStream(serveFile, { start, end }) : fs.createReadStream(serveFile);
    stream.on('error', () => { try { res.destroy(); } catch {} });
    return stream.pipe(res);
  }
  json(res, 404, { error: 'Not found' });
}

function onUpgrade(req, socket) {
  // A rejected upgrade (bad token, wrong path, foreign origin) ends the socket; the peer can reset it
  // before reading the reply, and an unhandled socket 'error' here killed the whole bridge
  // (ECONNRESET, 2026-12-31). WsConn adds its own handler once the connection is accepted.
  socket.on('error', () => { try { socket.destroy(); } catch {} });
  const url = new URL(req.url, 'http://x');
  const auth = req.headers.authorization || '';
  const token = auth.startsWith('Bearer ') ? auth.slice(7) : url.searchParams.get('token');
  const key = req.headers['sec-websocket-key'];
  if (url.pathname !== '/ws' || !key || (req.headers.upgrade || '').toLowerCase() !== 'websocket') {
    socket.end('HTTP/1.1 400 Bad Request\r\n\r\n');
    return;
  }
  const origin = req.headers.origin;
  if (origin) {
    let same = false;
    try { same = new URL(origin).host === req.headers.host; } catch {}
    if (!same) {
      socket.end('HTTP/1.1 403 Forbidden\r\n\r\n');
      return;
    }
  }
  if (!tokenOk(token)) {
    socket.end('HTTP/1.1 401 Unauthorized\r\n\r\n');
    return;
  }
  const accept = crypto.createHash('sha1').update(key + WS_GUID).digest('base64');
  socket.write(`HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: ${accept}\r\n\r\n`);
  const c = new WsConn(socket);
  clients.add(c);
  c.onmessage = (m) => { handle(c, m); };
  c.onclose = () => clients.delete(c);
  c.send(hello());
}

const tls = config.tls && config.tls.cert && config.tls.key
  ? { cert: fs.readFileSync(config.tls.cert), key: fs.readFileSync(config.tls.key) }
  : null;
const server = tls ? https.createServer(tls, onRequest) : http.createServer(onRequest);
server.on('upgrade', onUpgrade);

server.listen(port, host, () => {
  const scheme = tls ? 'https' : 'http';
  const addrs = [];
  for (const [name, list] of Object.entries(os.networkInterfaces())) {
    for (const a of list || []) {
      if (a.internal || a.family !== 'IPv4') continue;
      addrs.push({ name, address: a.address, tailscale: a.address.startsWith('100.') || /tailscale|utun/i.test(name) });
    }
  }
  const harnesses = harnessList().map(publicHarness);
  console.log(`\nHarness Bridge ${VERSION} listening on ${scheme}://${host}:${port}`);
  console.log(`Config: ${configPath}`);
  console.log(`Folders the phone can pick: ${config.roots === 'all' ? `anywhere (${realRoots().join(' ')})` : realRoots().join(', ')}`);
  console.log('Harnesses:');
  for (const h of harnesses) console.log(`  ${h.available ? '✓' : '✗'} ${h.name}${h.available ? '' : `  (${h.reason})`}`);
  if (!harnesses.some((h) => h.available)) console.log('  None of the harnesses are usable yet. Install one (e.g. `pip install aider-chat` or `npm i -g opencode-ai`) and restart.');
  if (host === '0.0.0.0' || host === '::') {
    console.log('\nReachable at:');
    for (const a of addrs) console.log(`  ${scheme}://${a.address}:${port}  (${a.name}${a.tailscale ? ', Tailscale' : ''})`);
  }
  console.log(`\nOn this computer: open ${scheme}://localhost:${port} in a browser to see the same sessions and carry on typing there.`);
  if (transcriptsDir) console.log(`Chats are also saved as Markdown in ${transcriptsDir}`);
  console.log(`\nPairing code: ${pairing.code}   (valid 10 minutes, one use)`);
  console.log('Open Harness Remote on your phone → Add computer → enter the address and this code.\n');
  if (!tls) console.log('Traffic is not encrypted. Use Tailscale/WireGuard or set "tls" in the config when off your home network.\n');
  if (IS_WIN) console.log('Windows: if the phone cannot connect, allow Node.js through Windows Defender Firewall for Private networks and make sure your Wi-Fi is set to Private.\n');
  if (argv.includes('--detached')) console.log('Running detached in the background. Logs: ~/.harness-remote/bridge.log\n');
  else console.log('Leave this window open while you use the app. Press Ctrl+C to stop.\n');
  for (const x of sessions.values()) markTranscript(x);
});

server.on('error', async (e) => {
  if (e.code === 'EADDRINUSE') {
    const other = await fetchJson(`http://127.0.0.1:${port}/health`).catch(() => null);
    if (other && other.name === 'harness-bridge') {
      console.error(`A Harness Bridge (${other.version}) is already running on port ${port}, so you don't need a second one.`);
      console.error('Use the window it is running in. For a new pairing code, stop that one with Ctrl+C and start it again.');
      if (other.version !== VERSION) console.error(`Note: that one is version ${other.version}; this file is ${VERSION}. Restart it to pick up the update.`);
    } else {
      console.error(`Port ${port} is already used by another program${port === 8787 ? ' (Cloudflare\'s "wrangler dev" uses 8787 by default)' : ''}.`);
      console.error(IS_WIN
        ? `  See which program:  Get-Process -Id (Get-NetTCPConnection -LocalPort ${port} -State Listen).OwningProcess`
        : `  See which program:  lsof -iTCP:${port} -sTCP:LISTEN`);
      console.error(`  Or use another port:  node harness-bridge.mjs --port ${port + 1}   and put :${port + 1} after the address on your phone.`);
      console.error(`  To keep that port, set "port": ${port + 1} in ${configPath}`);
    }
  } else if (e.code === 'EACCES') console.error(`Not allowed to listen on port ${port}. Try --port 8787 or higher.`);
  else console.error(`Server error: ${e.message}`);
  process.exit(1);
});

function shutdown() {
  watcherStop();
  for (const s of sessions.values()) stopSession(s, 'SIGTERM');
  clearTimeout(saveTimer);
  saveTimer = null;
  const data = [...sessions.values()].map(({ id, title, harness, cwd, model, provider, thinking, permissions, review, reviewModel, reviewProvider, createdAt, updatedAt, turns, state, seq, events, bionicMode, bionicProject, bionicSession, bionicReplayed, bionicSyncedAt }) => ({ id, title, harness, cwd, model, provider, thinking, permissions, review, reviewModel, reviewProvider, createdAt, updatedAt, turns, state: state === 'running' || state === 'waiting' ? 'idle' : state, seq, events, bionicMode, bionicProject, bionicSession, bionicReplayed, bionicSyncedAt }));
  try { saveJson(sessionsPath, data, 0o600); } catch {}
  if (transcriptDirty.size) flushTranscripts();
  process.exit(0);
}
process.on('SIGINT', shutdown);
process.on('SIGTERM', shutdown);

// ---------------------------------------------------------------- worker lifecycle

// A finished worker is dead weight: the whole session is saved to disk, and the next message
// respawns it in seconds. So an idle RPC worker is reaped after a while instead of piling up as
// stray python.exe / pi processes. Busy workers are never touched.
const WORKER_IDLE_MS = 15 * 60 * 1000;
function reapIdleWorkers() {
  const now = Date.now();
  for (const s of sessions.values()) {
    if (s.harness === 'bionic') continue; // its driver is a long-lived watcher; its own spawn path owns it
    const p = procs.get(s.id);
    if (!p || !p.rpc) continue;
    if (s.state === 'running' || s.state === 'waiting') continue;
    if (now - (s.updatedAt || 0) < WORKER_IDLE_MS) continue;
    console.log(`worker reaper: session ${s.id} idle ${Math.round((now - s.updatedAt) / 60000)} min, stopping its worker`);
    stopSession(s, 'SIGTERM');
  }
}
setInterval(reapIdleWorkers, 60 * 1000);

// Keep the run-state watcher alive: pick up new projects (a chat opened on the PC), retry after Bionic was down.
watcherEnsure();
setInterval(watcherEnsure, 30 * 1000).unref();

// If the bridge died hard (crash, kill, reboot) its workers survive on Windows. Sweep them at
// startup: anything whose session finished (or was deleted) is an orphan; a session that was busy
// when the old bridge died is left alone, since its worker may still be doing real work.
function sweepOrphanWorkers() {
  const busy = new Set();
  for (const s of sessions.values()) {
    if (s.harness === 'bionic') continue;
    if (s.wasBusy || s.state === 'running' || s.state === 'waiting') busy.add(s.id);
  }
  const script = 'Get-CimInstance Win32_Process | Where-Object { $_.CommandLine -like \'*--session-id harness-remote-*\' } | ForEach-Object { $m = [regex]::Match($_.CommandLine, \'--session-id harness-remote-([0-9a-f]+)\'); if ($m.Success) { $_.ProcessId.ToString() + \'|\' + $m.Groups[1].Value } }';
  const child = spawn('powershell', ['-NoProfile', '-ExecutionPolicy', 'Bypass', '-Command', script], { stdio: ['ignore', 'pipe', 'ignore'], windowsHide: true });
  let out = '';
  child.stdout.on('data', (d) => { out += d; });
  child.on('error', () => {});
  child.on('exit', () => {
    for (const line of out.split(/\r?\n/)) {
      const i = line.indexOf('|');
      if (i < 0) continue;
      const pid = Number(line.slice(0, i).trim());
      const id = line.slice(i + 1).trim();
      if (!pid || !id || busy.has(id)) continue;
      console.log(`orphan sweep: killing stale worker ${pid} (session ${id})`);
      spawn('taskkill', ['/pid', String(pid), '/T', '/F'], { stdio: 'ignore', windowsHide: true }).on('error', () => {});
    }
  });
}
if (IS_WIN) sweepOrphanWorkers();
pruneBionicSessionMap();

// ---------------------------------------------------------------- web page

// The same chats in a browser on the computer (or anywhere on your tailnet). Served at /.
const WEB_PAGE = String.raw`<!doctype html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>Harness Remote</title>
<style>
:root{--bg:#0a0a0a;--surface:#141414;--high:#222;--text:#ece8e4;--gray:#8a8580;--red:#e5383b;--green:#3ddc84;--amber:#f5a524;--mono:ui-monospace,SFMono-Regular,Consolas,"Cascadia Mono",Menlo,monospace}
*{box-sizing:border-box}
html,body{margin:0;height:100%;background:var(--bg);color:var(--text);font:15px/1.45 system-ui,-apple-system,"Segoe UI",Roboto,sans-serif}
button{font:inherit;color:inherit;background:var(--high);border:1px solid #333;border-radius:8px;padding:6px 12px;cursor:pointer}
button:hover{border-color:#555}
button.primary{background:var(--red);border-color:var(--red);color:#fff}
button.ghost{background:none;border-color:transparent;color:var(--gray)}
button:disabled{opacity:.45;cursor:default}
input,select,textarea{font:inherit;color:var(--text);background:var(--bg);border:1px solid #333;border-radius:8px;padding:8px 10px}
input:focus,select:focus,textarea:focus{outline:none;border-color:var(--red)}
#app{display:flex;height:100%}
#side{width:300px;flex:none;border-right:1px solid var(--high);display:flex;flex-direction:column;background:var(--surface)}
#side header{padding:14px 14px 8px;display:flex;align-items:center;gap:8px}
#side h1{font-size:16px;margin:0;flex:1}
#conn{font-size:12px;padding:0 14px 10px;color:var(--gray)}
#list{overflow-y:auto;flex:1;padding:0 8px 8px}
.srow{padding:10px;border-radius:8px;cursor:pointer;margin-bottom:2px}
.srow:hover{background:var(--high)}
.srow.on{background:#2a1416}
.srow .t{display:flex;align-items:center;gap:8px;font-weight:600;white-space:nowrap;overflow:hidden;text-overflow:ellipsis}
.srow .m,.srow .p{font-size:12px;color:var(--gray);white-space:nowrap;overflow:hidden;text-overflow:ellipsis}
.dot{width:8px;height:8px;border-radius:50%;flex:none;background:var(--gray)}
.dot.running{background:var(--green)}.dot.waiting{background:var(--amber)}.dot.idle{background:var(--gray)}.dot.exited{background:var(--gray)}
#main{flex:1;display:flex;flex-direction:column;min-width:0}
#top{padding:12px 18px;border-bottom:1px solid var(--high);display:flex;align-items:center;gap:12px;min-height:58px}
#top .ti{flex:1;min-width:0}
#top .ti b{display:block;white-space:nowrap;overflow:hidden;text-overflow:ellipsis}
#top .ti span{font-size:12px;color:var(--gray)}
#log{flex:1;overflow-y:auto;padding:16px 18px 8px}
#log>*{max-width:900px;margin-left:auto;margin-right:auto}
.user{display:flex;flex-direction:column;align-items:flex-end;margin:10px auto}
.user .b{background:#2c1416;border-radius:14px;padding:8px 14px;max-width:80%;white-space:pre-wrap;word-wrap:break-word}
.user .n{font-size:12px;color:var(--amber);margin-top:3px}
.user img{width:72px;height:72px;object-fit:cover;border-radius:8px;margin-left:6px}
.user .file{display:inline-block;background:#1c1c1c;border:1px solid #3a3a3a;border-radius:8px;padding:3px 9px;margin:4px 0 0 6px;font-size:12px;color:var(--gray);white-space:nowrap;max-width:260px;overflow:hidden;text-overflow:ellipsis;vertical-align:middle}
.say{margin:10px auto;word-wrap:break-word}
.say p{margin:0 0 8px}.say h1,.say h2,.say h3{font-size:1.05em;margin:10px 0 6px}
.say pre,.out{background:#161616;border-radius:6px;padding:10px;overflow-x:auto;font:12.5px/1.4 var(--mono);white-space:pre}
.out.err{color:#ff9a9a}
code{font-family:var(--mono);background:#222;padding:1px 4px;border-radius:4px;font-size:.9em}
pre code{background:none;padding:0}
details{margin:8px auto}
summary{cursor:pointer;color:var(--gray);list-style:none}
summary::-webkit-details-marker{display:none}
summary::after{content:" ›"}
details[open]>summary::after{content:" ⌄"}
.think .body{color:var(--gray);font-style:italic;white-space:pre-wrap;border-left:2px solid #333;padding-left:10px;margin-top:6px}
.tool{margin:8px auto;font-family:var(--mono);font-size:13px}
.tool .h{display:flex;gap:8px;align-items:baseline}
.tool .h i{width:8px;height:8px;border-radius:50%;background:var(--green);flex:none;transform:translateY(-1px)}
.tool .h i.err{background:var(--red)}.tool .h i.run{background:var(--amber);animation:blink 1s infinite}
.tool .h b{font-weight:600;white-space:pre-wrap;word-break:break-all}
.tool .res{margin-left:16px;color:var(--gray);white-space:pre-wrap;word-break:break-all}
.tool .res.err{color:#ff8080}
.tool details{margin:0 0 0 16px}
.rev{margin-left:16px;font-family:system-ui,sans-serif;font-size:13px}
.rev.ok b{color:var(--green)}.rev.concern b{color:var(--red)}.rev.error b{color:var(--gray)}
.rev span{color:var(--gray)}
.note{color:var(--gray);font-size:13px;margin:6px auto}
.note.bad{color:var(--red)}
.ask{border:1px solid var(--red);border-radius:10px;padding:12px;margin:10px auto;background:#1a0d0e}
.ask .q{white-space:pre-wrap;font-family:var(--mono);font-size:13px;margin-bottom:10px}
.ask .opts{display:flex;flex-wrap:wrap;gap:8px}
.ask.done{border-color:#333;background:none;padding:6px 12px}
.ask.done .q{margin:0;color:var(--gray)}
#act{max-width:900px;margin:0 auto;padding:4px 18px;color:var(--red);font-size:13px;min-height:24px}
#act .g{color:var(--gray)}
#compose{border-top:1px solid var(--high);padding:12px 18px;display:flex;gap:8px;align-items:flex-end;background:var(--surface)}
#compose textarea{flex:1;resize:none;min-height:42px;max-height:220px}
#empty{margin:auto;color:var(--gray);text-align:center;padding:30px}
dialog{background:var(--surface);color:var(--text);border:1px solid #333;border-radius:12px;padding:20px;width:min(520px,94vw)}
dialog::backdrop{background:rgba(0,0,0,.6)}
dialog label{display:block;font-size:12px;color:var(--red);font-weight:700;margin:12px 0 4px;letter-spacing:.04em}
dialog input[type=text],dialog select{width:100%}
dialog .chk{display:flex;gap:8px;align-items:center;color:var(--text);font-weight:400;font-size:14px;letter-spacing:0}
dialog .row{display:flex;justify-content:flex-end;gap:8px;margin-top:18px}
.hint{font-size:12px;color:var(--gray)}
@keyframes blink{50%{opacity:.3}}
@media (max-width:700px){#side{display:none}#app.list #side{display:flex;width:100%}#app.list #main{display:none}#back{display:inline-block!important}}
</style>
</head>
<body>
<div id="app" class="list">
  <aside id="side">
    <header><h1>Harness Remote</h1><button class="primary" id="newBtn">+ New</button></header>
    <div id="conn">Connecting…</div>
    <div id="list"></div>
  </aside>
  <main id="main">
    <div id="top"><button class="ghost" id="back" style="display:none">‹</button><div class="ti"><b id="title">No session open</b><span id="sub"></span></div><button id="stopBtn" style="display:none">Stop</button></div>
    <div id="log"><div id="empty">Pick a session on the left, or start a new one.<br>Sessions you start on your phone show up here too, and stay in sync.</div></div>
    <div id="act"></div>
    <div id="compose" style="display:none">
      <textarea id="input" rows="1" placeholder="Message"></textarea>
      <button id="nowBtn" title="Stop the current step and send this now" style="display:none">⚡ Send now</button>
      <button class="primary" id="sendBtn">Send</button>
    </div>
  </main>
</div>

<dialog id="tokenDlg">
  <h3 style="margin-top:0">Connect to this bridge</h3>
  <p class="hint">On the computer running the bridge this page connects by itself. From another device, paste the bridge token. It is the <code>"token"</code> value in <code>~/.harness-remote/config.json</code> on that computer (on Windows: <code>C:\Users\&lt;you&gt;\.harness-remote\config.json</code>).</p>
  <input type="text" id="tokenIn" placeholder="Token" style="width:100%" autocomplete="off">
  <div class="row"><button class="primary" id="tokenOk">Connect</button></div>
</dialog>

<dialog id="newDlg">
  <h3 style="margin-top:0">New session</h3>
  <label>HARNESS</label><select id="nHarness"></select>
  <label>FOLDER</label><input type="text" id="nCwd" list="nCwdList"><datalist id="nCwdList"></datalist>
  <div id="nModelBox"><label>MODEL</label><select id="nModel"></select><div class="hint" id="nModelHint"></div></div>
  <div id="nPermBox">
    <label>SAFETY</label>
    <div class="chk"><input type="checkbox" id="nPerm" checked> Ask before commands and edits</div>
    <div class="chk"><input type="checkbox" id="nReview" checked> Reviewer checks each command first</div>
  </div>
  <div class="hint" id="nErr" style="color:var(--red);margin-top:10px"></div>
  <div class="row"><button class="ghost" id="nCancel">Cancel</button><button class="primary" id="nCreate">Start</button></div>
</dialog>

<script>
(function () {
  'use strict';
  var $ = function (id) { return document.getElementById(id); };
  var store = {
    get: function (k) { try { return localStorage.getItem(k); } catch (e) { return null; } },
    set: function (k, v) { try { if (v == null) localStorage.removeItem(k); else localStorage.setItem(k, v); } catch (e) {} }
  };
  var token = null, ws = null, rid = 0, pending = {}, attempt = 0, retryTimer = null;
  var hello = null, sessions = [], current = null, events = {}, synced = {}, activity = {}, progress = {}, clockOffset = 0;
  var answered = {};

  function el(tag, cls, text) { var e = document.createElement(tag); if (cls) e.className = cls; if (text != null) e.textContent = text; return e; }
  function esc(s) { return String(s).replace(/[&<>"']/g, function (c) { return { '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]; }); }

  function inline(s) {
    return s.replace(/\x60([^\x60\n]+)\x60/g, '<code>$1</code>')
      .replace(/\*\*([^*\n]+)\*\*/g, '<b>$1</b>')
      .replace(/(^|[^\w*])\*([^*\s][^*\n]*?)\*(?!\w)/g, '$1<i>$2</i>');
  }
  function markdown(src) {
    var out = [], lines = esc(src).replace(/\r\n/g, '\n').split('\n'), para = [];
    function endPara() { if (para.length) out.push('<p>' + inline(para.join('<br>')) + '</p>'); para = []; }
    for (var i = 0; i < lines.length; i++) {
      var l = lines[i], m;
      if (/^\s*\x60\x60\x60/.test(l)) {
        endPara(); var code = []; i++;
        while (i < lines.length && !/^\s*\x60\x60\x60/.test(lines[i])) code.push(lines[i++]);
        out.push('<pre><code>' + code.join('\n') + '</code></pre>');
      } else if (!l.trim()) endPara();
      else if ((m = /^(#{1,6})\s+(.*)$/.exec(l))) { endPara(); out.push('<h3>' + inline(m[2]) + '</h3>'); }
      else if ((m = /^(\s*)([-*+]|\d+[.)])\s+(.*)$/.exec(l))) { endPara(); out.push('<p style="margin:0 0 4px ' + (m[1].length * 7 + 4) + 'px">' + (/\d/.test(m[2]) ? m[2] : '•') + ' ' + inline(m[3]) + '</p>'); }
      else para.push(l);
    }
    endPara();
    return out.join('');
  }

  // ------------------------------------------------------------ connection

  function setConn(text, color) { var c = $('conn'); c.textContent = text; c.style.color = color || 'var(--gray)'; }

  function start() {
    var m = /[#&]token=([^&]+)/.exec(location.hash);
    if (m) { store.set('hr-token', decodeURIComponent(m[1])); history.replaceState(null, '', location.pathname + location.search); }
    token = store.get('hr-token');
    if (token) return open();
    fetch('/local-token', { cache: 'no-store' }).then(function (r) { return r.ok ? r.json() : null; }).then(function (j) {
      if (j && j.token) { token = j.token; store.set('hr-token', token); open(); } else askToken();
    }).catch(askToken);
  }
  function askToken() { setConn('Not connected'); $('tokenDlg').showModal(); }
  $('tokenOk').onclick = function () { var t = $('tokenIn').value.trim(); if (!t) return; token = t; store.set('hr-token', t); $('tokenDlg').close(); open(); };

  function open() {
    clearTimeout(retryTimer);
    setConn('Connecting…', 'var(--amber)');
    var sock = new WebSocket((location.protocol === 'https:' ? 'wss://' : 'ws://') + location.host + '/ws?token=' + encodeURIComponent(token));
    ws = sock;
    var opened = false;
    sock.onopen = function () { opened = true; attempt = 0; };
    sock.onmessage = function (m) { if (sock === ws) { try { handle(JSON.parse(m.data)); } catch (e) { console.error(e); } } };
    sock.onclose = function () {
      if (sock !== ws) return;
      ws = null;
      for (var k in pending) pending[k].reject(new Error('Disconnected'));
      pending = {};
      if (!opened && attempt === 0 && !hello) { store.set('hr-token', null); token = null; return start(); }
      var wait = Math.min(30, Math.pow(2, Math.min(attempt, 5))); attempt++;
      setConn('Reconnecting in ' + wait + 's…', 'var(--amber)');
      retryTimer = setTimeout(open, wait * 1000);
    };
  }
  window.addEventListener('online', function () { if (!ws) open(); });
  document.addEventListener('visibilitychange', function () { if (!document.hidden && !ws && token) open(); });

  function request(type, body) {
    return new Promise(function (resolve, reject) {
      if (!ws || ws.readyState !== 1) return reject(new Error('Not connected to the bridge'));
      var id = ++rid, msg = Object.assign({ t: type, rid: id }, body || {});
      pending[id] = { resolve: resolve, reject: reject };
      ws.send(JSON.stringify(msg));
      setTimeout(function () { if (pending[id]) { delete pending[id]; reject(new Error('The bridge did not answer')); } }, 20000);
    }).then(function (r) { if (r.t === 'error') throw new Error(r.error); return r; });
  }

  function handle(o) {
    if (o.rid != null && pending[o.rid]) { var p = pending[o.rid]; delete pending[o.rid]; p.resolve(o); if (o.t !== 'hello') return; }
    if (o.t === 'hello') {
      hello = o; clockOffset = Date.now() - (o.now || Date.now());
      setConn('Connected · ' + o.host + ' · bridge ' + o.version, 'var(--green)');
      setSessions(o.sessions);
      if (current) subscribe(current);
      else { var want = decodeURIComponent((/[#&]s=([^&]+)/.exec(location.hash) || [])[1] || '') || store.get('hr-last'); if (want && sessionOf(want)) select(want); }
    } else if (o.t === 'sessions') setSessions(o.sessions);
    else if (o.t === 'event') {
      var list = events[o.id]; if (!list) return;
      if (!list.length || o.ev.seq > list[list.length - 1].seq) list.push(o.ev);
      if (o.ev.kind === 'toolres' && progress[o.id]) delete progress[o.id][o.ev.toolId];
      if (o.id === current) scheduleRender();
    } else if (o.t === 'activity') { activity[o.id] = o.activity; if (o.id === current) renderActivity(); }
    else if (o.t === 'progress') { (progress[o.id] = progress[o.id] || {})[o.toolId] = o.text; if (o.id === current) scheduleRender(); }
  }

  function setSessions(list) {
    var before = sessionOf(current);
    sessions = list || [];
    renderList();
    if (!current) return;
    renderTop();
    var after = sessionOf(current);
    if ((before && before.state) !== (after && after.state)) scheduleRender();
  }

  function subscribe(id) {
    var list = events[id] || (events[id] = []);
    var after = synced[id] && list.length ? list[list.length - 1].seq : 0;
    return request('subscribe', { id: id, after: after }).then(function (r) {
      var seen = {}; list.forEach(function (e) { seen[e.seq] = 1; });
      r.events.forEach(function (e) { if (!seen[e.seq]) list.push(e); });
      list.sort(function (a, b) { return a.seq - b.seq; });
      synced[id] = true; activity[id] = r.activity;
      if (id === current) { render(true); renderActivity(); }
    }).catch(function (e) { if (id === current) showNote(e.message); });
  }

  // ------------------------------------------------------------ sessions list

  // The bridge lists one session per Bionic chat; another one on the same chat follows the listed one (aliases).
  function sessionOf(id) {
    for (var i = 0; i < sessions.length; i++) if (sessions[i].id === id) return sessions[i];
    for (var j = 0; j < sessions.length; j++) if ((sessions[j].aliases || []).indexOf(id) >= 0) return sessions[j];
    return null;
  }
  function harnessOf(s) { if (!hello || !s) return null; for (var i = 0; i < hello.harnesses.length; i++) if (hello.harnesses[i].id === s.harness) return hello.harnesses[i]; return null; }
  function base(p) { return String(p || '').split(/[\\/]/).filter(Boolean).pop() || p; }
  function busy(s) { return s && (s.state === 'running' || s.state === 'waiting'); }
  function hsize(n) { if (n < 1024) return n + ' B'; var u = ['KB', 'MB', 'GB'], v = n / 1024, i = 0; while (v >= 1024 && i < 2) { v /= 1024; i++; } return (v < 10 ? v.toFixed(1) : Math.round(v)) + ' ' + u[i]; }

  function renderList() {
    var box = $('list'); box.textContent = '';
    if (!sessions.length) box.appendChild(el('div', 'note', 'No sessions yet.'));
    sessions.forEach(function (s) {
      var r = el('div', 'srow' + (s.id === current ? ' on' : ''));
      var t = el('div', 't'); t.appendChild(el('span', 'dot ' + s.state)); t.appendChild(el('span', null, s.title)); r.appendChild(t);
      var h = harnessOf(s);
      r.appendChild(el('div', 'm', (h ? h.name : s.harness) + ' · ' + base(s.cwd) + (s.model ? ' · ' + s.model : '')));
      if (s.preview) r.appendChild(el('div', 'p', s.preview));
      r.onclick = function () { select(s.id); };
      box.appendChild(r);
    });
  }

  function select(id) {
    current = id; store.set('hr-last', id);
    $('app').classList.remove('list');
    $('compose').style.display = 'flex';
    renderList(); renderTop();
    events[id] = events[id] || [];
    render(true);
    subscribe(id);
    restoreDraft();
    $('input').focus();
  }
  $('back').onclick = function () { $('app').classList.add('list'); };

  function renderTop() {
    var s = sessionOf(current), h = harnessOf(s);
    $('title').textContent = s ? s.title : 'Session deleted';
    $('sub').textContent = s ? [s.state, h ? h.name : s.harness, s.model, s.thinking ? 'effort ' + s.thinking : '', s.review ? 'reviewer' : '', s.cwd].filter(Boolean).join(' · ') : '';
    $('stopBtn').style.display = busy(s) ? '' : 'none';
    var interactive = h && h.mode === 'interactive';
    $('nowBtn').style.display = busy(s) && !interactive ? '' : 'none';
    $('input').placeholder = !s ? '' : s.state === 'waiting' ? 'Answer the card above, or type a message' :
      busy(s) && h && h.mode === 'rpc' ? 'Message: read after this step (Enter) · ⚡ sends now' :
      busy(s) && !interactive ? 'Queue a message for after this turn' : 'Message ' + (h ? h.name : 'the harness') + '  (Enter to send, Shift+Enter for a new line)';
    renderActivity();
  }
  $('stopBtn').onclick = function () { request('stop', { id: current }).catch(function (e) { showNote(e.message); }); };

  // ------------------------------------------------------------ transcript

  var renderPending = false;
  function scheduleRender() { if (renderPending) return; renderPending = true; requestAnimationFrame(function () { renderPending = false; render(false); }); }

  function build(list) {
    var out = [], buf = '', kind = '', tools = {}, asks = {};
    function flush() {
      if (!buf) return;
      if (kind === 'text') splitThink(buf.trim()).forEach(function (x) { out.push(x); });
      else if (kind === 'think') { if (buf.trim()) out.push({ type: 'think', text: buf.trim() }); }
      else { var t = buf.replace(/\x1b\[[0-?]*[ -\/]*[@-~]/g, '').replace(/\r(?!\n)/g, '\n').replace(/\n+$/, ''); if (t.trim()) out.push({ type: 'out', text: t, err: kind === 'err' }); }
      buf = ''; kind = '';
    }
    list.forEach(function (e) {
      switch (e.kind) {
        case 'out': case 'err': case 'text': case 'think':
          if (buf && e.kind !== kind) flush();
          kind = e.kind; buf += e.text || ''; break;
        case 'user': flush(); out.push({ type: 'user', e: e }); break;
        case 'tool': flush();
          if (tools[e.toolId] != null) { var t = out[tools[e.toolId]]; if (e.text) t.summary = e.text; t.preparing = e.preparing; }
          else { tools[e.toolId] = out.length; out.push({ type: 'tool', id: e.toolId, name: e.tool || 'tool', summary: e.text || '', preparing: e.preparing, child: !!e.parent }); }
          break;
        case 'toolres': flush();
          if (tools[e.toolId] != null) { var r = out[tools[e.toolId]]; r.result = e.text || ''; r.isError = e.isError; }
          else out.push({ type: 'tool', id: e.toolId, name: e.tool || 'tool', summary: '', result: e.text || '', isError: e.isError });
          break;
        case 'review': flush();
          var rv = { verdict: e.verdict, text: e.text };
          for (var i = out.length - 1; i >= 0; i--) if (out[i].type === 'tool') { if (!out[i].review) { out[i].review = rv; rv = null; } break; }
          if (rv) out.push({ type: 'review', review: rv });
          break;
        case 'ask': flush(); asks[e.askId] = out.length; out.push({ type: 'ask', e: e, answer: null }); break;
        case 'answer': if (asks[e.askId] != null) out[asks[e.askId]].answer = e.text; break;
        case 'exit': flush();
          if (/^Stopped/.test(e.text || '')) out.push({ type: 'note', text: 'Interrupted' });
          else if (e.code === -1) out.push({ type: 'note', text: e.text, bad: true });
          else if (e.code != null && e.code !== 0) out.push({ type: 'note', text: 'Session ended (code ' + e.code + ')' });
          break;
        default: flush(); if (e.text) out.push({ type: 'note', text: e.text });
      }
    });
    flush();
    return out;
  }

  function splitThink(text) {
    if (!text) return [];
    var close = /<\/(think|thinking|reasoning)>/i, open = /<(think|thinking|reasoning)>/i, out = [], m;
    var c = close.exec(text), o = open.exec(text);
    if (c && (!o || c.index < o.index)) { var th = text.slice(0, c.index).trim(); if (th) out.push({ type: 'think', text: th }); text = text.slice(c.index + c[0].length); }
    while ((m = open.exec(text))) {
      var before = text.slice(0, m.index).trim(); if (before) out.push({ type: 'say', text: before });
      text = text.slice(m.index + m[0].length);
      var cc = close.exec(text);
      if (!cc) { if (text.trim()) out.push({ type: 'think', text: text.trim(), live: true }); return out; }
      if (text.slice(0, cc.index).trim()) out.push({ type: 'think', text: text.slice(0, cc.index).trim() });
      text = text.slice(cc.index + cc[0].length);
    }
    if (text.trim()) out.push({ type: 'say', text: text.trim() });
    return out;
  }

  var openDetails = {};
  function details(key, label, body, cls) {
    var d = el('details', cls); d.open = !!openDetails[key];
    d.ontoggle = function () { openDetails[key] = d.open; };
    d.appendChild(el('summary', null, label)); d.appendChild(body); return d;
  }

  function render(jump) {
    var log = $('log'), s = sessionOf(current), list = events[current] || [];
    var atBottom = log.scrollHeight - log.scrollTop - log.clientHeight < 80;
    var items = build(list), frag = document.createDocumentFragment();
    var waiting = s && s.state === 'waiting', lastAsk = -1;
    items.forEach(function (it, i) { if (it.type === 'ask' && !it.answer) lastAsk = i; });
    items.forEach(function (it, i) {
      var key = it.type + i;
      if (it.type === 'user') {
        var u = el('div', 'user'), b = el('div', 'b', it.e.text || '');
        (it.e.thumbs || []).forEach(function (t) { if (/^[A-Za-z0-9+\/=]+$/.test(t)) { var im = el('img'); im.src = 'data:image/jpeg;base64,' + t; b.appendChild(im); } });
        (it.e.files || []).forEach(function (n, j) { var sz = (it.e.fileSizes || [])[j]; var f = el('span', 'file', '\ud83d\udcce ' + n + (typeof sz === 'number' ? ' \u00b7 ' + hsize(sz) : '')); f.title = String(n); b.appendChild(f); });
        u.appendChild(b);
        if (it.e.interrupt) u.appendChild(el('div', 'n', 'interrupted the agent to send this now'));
        else if (it.e.steer) u.appendChild(el('div', 'n', 'steering: read after the current step'));
        else if (it.e.queued) u.appendChild(el('div', 'n', 'queued for after this turn'));
        frag.appendChild(u);
      } else if (it.type === 'say') {
        var sy = el('div', 'say'); sy.innerHTML = markdown(it.text); frag.appendChild(sy);
      } else if (it.type === 'think') {
        frag.appendChild(details(key, it.live ? 'Thinking…' : 'Thought', el('div', 'body', it.text), 'think'));
      } else if (it.type === 'out') {
        frag.appendChild(el('div', 'out' + (it.err ? ' err' : ''), it.text));
      } else if (it.type === 'tool') {
        var t = el('div', 'tool'), h = el('div', 'h');
        var running = it.result == null;
        h.appendChild(el('i', running ? 'run' : it.isError ? 'err' : ''));
        var nm = it.name.charAt(0).toUpperCase() + it.name.slice(1);
        h.appendChild(el('b', null, nm + (it.summary ? '(' + it.summary.split('\n')[0].slice(0, 300) + ')' : '') + (it.preparing ? ' …' : '')));
        t.appendChild(h);
        if (it.summary && it.summary.indexOf('\n') > 0) t.appendChild(details(key + 'a', 'full input', el('div', 'res', it.summary)));
        if (it.review) { var rv = el('div', 'rev ' + it.review.verdict); rv.appendChild(el('b', null, 'Reviewer ' + (it.review.verdict === 'ok' ? '✓ ' : it.review.verdict === 'concern' ? '⚠ ' : '– '))); rv.appendChild(el('span', null, it.review.text)); t.appendChild(rv); }
        var live = progress[current] && progress[current][it.id];
        if (running && live) t.appendChild(el('div', 'res', '⎿ ' + live.split('\n').slice(-8).join('\n')));
        if (!running) {
          var res = (it.result || '').replace(/\n+$/, ''), first = res.split('\n').slice(0, 3).join('\n');
          var lines = res.split('\n').length;
          if (!res) t.appendChild(el('div', 'res', '⎿ (no output)'));
          else if (lines <= 3 && res.length < 400) t.appendChild(el('div', 'res' + (it.isError ? ' err' : ''), '⎿ ' + res));
          else t.appendChild(details(key + 'r', '⎿ ' + first.slice(0, 300) + '  (' + lines + ' lines)', el('div', 'res' + (it.isError ? ' err' : ''), res)));
        }
        frag.appendChild(t);
      } else if (it.type === 'review') {
        var r2 = el('div', 'rev ' + it.review.verdict); r2.appendChild(el('b', null, 'Reviewer ' + (it.review.verdict === 'ok' ? '✓ ' : '⚠ '))); r2.appendChild(el('span', null, it.review.text)); frag.appendChild(r2);
      } else if (it.type === 'ask') {
        frag.appendChild(askCard(it, waiting && i === lastAsk && !answered[it.e.askId]));
      } else if (it.type === 'note') {
        frag.appendChild(el('div', 'note' + (it.bad ? ' bad' : ''), it.text));
      }
    });
    if (!list.length && s) frag.appendChild(el('div', 'note', 'Loading…'));
    log.textContent = ''; log.appendChild(frag);
    if (jump || atBottom) log.scrollTop = log.scrollHeight;
  }

  function askCard(it, live) {
    var e = it.e, c = el('div', 'ask' + (live ? '' : ' done'));
    var first = (e.text || '').split('\n')[0];
    if (!live) {
      var ans = it.answer || answered[e.askId];
      c.appendChild(el('div', 'q', (ans ? (/^(no|cancelled)$/i.test(ans) ? '✗ ' : '✓ ') : '· ') + first + (ans ? '  →  ' + ans : '  (no longer waiting)')));
      return c;
    }
    c.appendChild(el('div', 'q', e.text || ''));
    var opts = el('div', 'opts');
    function send(body, shown) {
      answered[e.askId] = shown;
      request('answer', Object.assign({ id: current, askId: e.askId }, body)).catch(function (err) { delete answered[e.askId]; showNote(err.message); render(false); });
      render(false);
    }
    if (e.method === 'select' && e.options && e.options.length) {
      e.options.forEach(function (o) {
        var b = el('button', /^(no|cancel)/i.test(o) ? '' : /^yes/i.test(o) && /^⚠/.test(e.text || '') ? '' : /^yes|^allow/i.test(o) ? 'primary' : '', o);
        b.onclick = function () { send({ value: o }, o); }; opts.appendChild(b);
      });
    } else if (e.method === 'confirm') {
      var no = el('button', null, 'No'), yes = el('button', 'primary', 'Yes');
      no.onclick = function () { send({ confirmed: false }, 'No'); }; yes.onclick = function () { send({ confirmed: true }, 'Yes'); };
      opts.appendChild(no); opts.appendChild(yes);
    } else {
      var inp = el('input'); inp.type = 'text'; inp.placeholder = e.placeholder || ''; inp.style.flex = '1';
      var ok = el('button', 'primary', 'Answer'); ok.onclick = function () { send({ value: inp.value }, inp.value); };
      opts.appendChild(inp); opts.appendChild(ok);
    }
    var cancel = el('button', 'ghost', 'Dismiss'); cancel.onclick = function () { send({ cancelled: true }, 'Cancelled'); }; opts.appendChild(cancel);
    c.appendChild(opts);
    return c;
  }

  function renderActivity() {
    var box = $('act'), s = sessionOf(current), a = activity[current];
    box.textContent = '';
    if (!busy(s)) return;
    var label = s.state === 'waiting' ? 'Waiting for your answer' : a && a.label ? a.label : 'Working';
    box.appendChild(document.createTextNode('✻ ' + label + '… '));
    var since = (a && a.since) || s.runningSince;
    var extra = [];
    if (since) extra.push(Math.max(0, Math.round((Date.now() - clockOffset - since) / 1000)) + 's');
    if (a && a.chars) extra.push('~' + Math.round(a.chars / 4) + ' tokens');
    if (extra.length) box.appendChild(el('span', 'g', '(' + extra.join(' · ') + ')'));
  }
  setInterval(renderActivity, 1000);

  function showNote(text) { var n = el('div', 'note bad', text); $('log').appendChild(n); $('log').scrollTop = $('log').scrollHeight; }

  // ------------------------------------------------------------ composer

  var input = $('input');
  function draftKey() { return 'hr-draft-' + current; }
  function restoreDraft() { input.value = store.get(draftKey()) || ''; grow(); }
  function grow() { input.style.height = 'auto'; input.style.height = Math.min(220, input.scrollHeight + 2) + 'px'; }
  input.addEventListener('input', function () { grow(); store.set(draftKey(), input.value || null); });
  input.addEventListener('keydown', function (e) {
    if (e.key === 'Enter' && !e.shiftKey && !e.isComposing) { e.preventDefault(); send(false); }
  });
  $('sendBtn').onclick = function () { send(false); };
  $('nowBtn').onclick = function () { send(true); };

  function send(interrupt) {
    var text = input.value;
    if (!text.trim() || !current) return;
    var cid = Date.now().toString(36) + Math.random().toString(36).slice(2, 8);
    input.value = ''; grow(); store.set(draftKey(), null);
    request('send', { id: current, text: text, interrupt: interrupt || undefined, cid: cid }).catch(function (e) {
      if (!input.value) { input.value = text; grow(); store.set(draftKey(), text); }
      showNote('Not sent: ' + e.message);
    });
  }

  // ------------------------------------------------------------ new session

  var models = null;
  $('newBtn').onclick = function () {
    if (!hello) return;
    var sel = $('nHarness'); sel.textContent = '';
    hello.harnesses.forEach(function (h) { var o = el('option', null, h.name + (h.available ? '' : ' (unavailable)')); o.value = h.id; o.disabled = !h.available; sel.appendChild(o); });
    var lastH = store.get('hr-harness'); if (lastH && hello.harnesses.some(function (h) { return h.id === lastH && h.available; })) sel.value = lastH;
    else { var firstOk = hello.harnesses.filter(function (h) { return h.available; })[0]; if (firstOk) sel.value = firstOk.id; }
    var dl = $('nCwdList'); dl.textContent = '';
    var recent = []; try { recent = JSON.parse(store.get('hr-recent') || '[]'); } catch (e) {}
    var cur = sessionOf(current);
    recent.concat(cur ? [cur.cwd] : []).concat(hello.roots).forEach(function (p) { var o = el('option'); o.value = p; dl.appendChild(o); });
    $('nCwd').value = recent[0] || (cur && cur.cwd) || hello.roots[0] || '';
    $('nErr').textContent = '';
    $('newDlg').showModal();
    onHarness();
    request('models').then(function (m) { models = m; onHarness(); }).catch(function (e) { $('nModelHint').textContent = e.message; });
  };
  $('nHarness').onchange = onHarness;
  function onHarness() {
    var h = hello.harnesses.filter(function (x) { return x.id === $('nHarness').value; })[0];
    var provs = (h && h.models) || [];
    $('nModelBox').style.display = provs.length ? '' : 'none';
    $('nPermBox').style.display = h && h.mode === 'rpc' ? '' : 'none';
    var sel = $('nModel'); sel.textContent = '';
    if (!models) { $('nModelHint').textContent = 'Loading models…'; return; }
    var names = { lmstudio: 'LM Studio', ollama: 'Ollama' }, hint = [];
    provs.forEach(function (p) {
      var g = el('optgroup'); g.label = names[p] || p;
      (models[p] || []).forEach(function (m) { var name = m.name || m.id || m; var o = el('option', null, name + (m.vision ? ' · vision' : '')); o.value = p + '\n' + name; g.appendChild(o); });
      if (g.children.length) sel.appendChild(g);
      if (models.errors && models.errors[p]) hint.push((names[p] || p) + ': ' + models.errors[p]);
    });
    var last = store.get('hr-model'); if (last) for (var i = 0; i < sel.options.length; i++) if (sel.options[i].value === last) sel.value = last;
    $('nModelHint').textContent = hint.join(' · ');
  }
  $('nCancel').onclick = function () { $('newDlg').close(); };
  $('nCreate').onclick = function () {
    var h = $('nHarness').value, cwd = $('nCwd').value.trim(), mv = ($('nModel').value || '').split('\n');
    var body = { harness: h, cwd: cwd, permissions: $('nPerm').checked ? 'ask' : 'auto', review: $('nReview').checked };
    if ($('nModelBox').style.display !== 'none' && mv.length === 2) { body.provider = mv[0]; body.model = mv[1]; }
    $('nCreate').disabled = true;
    request('create', body).then(function (r) {
      store.set('hr-harness', h); if (body.model) store.set('hr-model', body.provider + '\n' + body.model);
      var recent = []; try { recent = JSON.parse(store.get('hr-recent') || '[]'); } catch (e) {}
      store.set('hr-recent', JSON.stringify([cwd].concat(recent.filter(function (p) { return p !== cwd; })).slice(0, 6)));
      $('newDlg').close();
      sessions = [r.session].concat(sessions.filter(function (s) { return s.id !== r.session.id; }));
      select(r.session.id);
    }).catch(function (e) { $('nErr').textContent = e.message; }).then(function () { $('nCreate').disabled = false; });
  };

  start();
})();
</script>
</body>
</html>`;
