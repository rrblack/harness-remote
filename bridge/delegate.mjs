#!/usr/bin/env node
// delegate.mjs: run a Claude (vibe) delegation THROUGH the Harness Bridge, so it is a normal
// vibe session: visible live in the phone app and the bridge web page, and each `wait` prints
// Claude's new thinking/output into whatever ran it (the Bionic chat).
//
//   node delegate.mjs start --cwd <dir> (--prompt-file <f> | --prompt "<text>")
//                           [--model opus] [--effort high] [--title "<t>"]
//        -> prints "SESSION <id>" once the turn is running, then exits.
//   node delegate.mjs wait <id> [--secs 100] [--idle 300] [--think-cap 2000] [--text-cap 6000]
//        -> prints everything new since the last wait, returns when the turn ends or after --secs.
//           exits 0 for every normal state; the printed line's first word is the state:
//           DONE | RUNNING (call wait again) | WAITING (answer in app) | KILLED (idle stop); 1 = hard error
//   node delegate.mjs result <id>        -> the final reply of the last turn
//   node delegate.mjs send <id> --prompt "<text>" | --prompt-file <f>   -> follow-up turn
//   node delegate.mjs stop <id>
//
// Watchdog policy (Kyle): no activity for --idle seconds (default 300) -> stop. NO total time cap.
// Activity = any new event, tool progress or activity change; a tool call still running counts as active.
// Bridge address/token come from ~/.harness-remote/config.json (HARNESS_BRIDGE_URL overrides the URL).
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';

const HOME = path.join(os.homedir(), '.harness-remote');
const STATE_DIR = path.join(HOME, 'delegations');

function die(msg, code = 1) { console.log(`ERROR ${msg}`); process.exit(code); }
if (typeof WebSocket === 'undefined') die('this Node has no global WebSocket (need Node 22+)');

const argv = process.argv.slice(2);
const cmd = argv[0];
const pos = [];
const opt = {};
for (let i = 1; i < argv.length; i++) {
  const a = argv[i];
  if (a.startsWith('--')) { opt[a.slice(2)] = argv[i + 1]; i++; } else pos.push(a);
}

let config;
try { config = JSON.parse(fs.readFileSync(path.join(HOME, 'config.json'), 'utf8')); } catch (e) { die(`cannot read ${path.join(HOME, 'config.json')}: ${e.message}`); }
const base = process.env.HARNESS_BRIDGE_URL || `ws://127.0.0.1:${config.port || 8787}`;
const url = `${base.replace(/\/$/, '')}/ws?token=${encodeURIComponent(config.token)}`;

const statePath = (id) => path.join(STATE_DIR, `${id}.json`);
const loadState = (id) => { try { return JSON.parse(fs.readFileSync(statePath(id), 'utf8')); } catch { return { lastSeq: 0 }; } };
const saveState = (id, st) => { fs.mkdirSync(STATE_DIR, { recursive: true }); fs.writeFileSync(statePath(id), JSON.stringify(st)); };

function readPrompt() {
  if (opt['prompt-file']) return fs.readFileSync(opt['prompt-file'], 'utf8');
  if (opt.prompt) return opt.prompt;
  die('give --prompt-file <file> or --prompt "<text>"');
}

// Minimal request/response client over the bridge WebSocket.
function connect() {
  return new Promise((resolve, reject) => {
    const ws = new WebSocket(url);
    const pending = new Map();
    const listeners = [];
    let rid = 0;
    const api = {
      req(msg) {
        const id = `d${++rid}`;
        ws.send(JSON.stringify({ ...msg, rid: id }));
        return new Promise((res, rej) => pending.set(id, { res, rej }));
      },
      on(fn) { listeners.push(fn); },
      close() { try { ws.close(); } catch {} },
    };
    const timer = setTimeout(() => reject(new Error(`no hello from the bridge at ${base} (is it running?)`)), 10000);
    ws.onmessage = (m) => {
      let o; try { o = JSON.parse(String(m.data)); } catch { return; }
      if (o.t === 'hello' && !o.rid) { clearTimeout(timer); resolve(api); return; }
      if (o.rid && pending.has(o.rid)) {
        const p = pending.get(o.rid); pending.delete(o.rid);
        if (o.t === 'error') p.rej(new Error(o.error || 'bridge error')); else p.res(o);
        return;
      }
      for (const fn of listeners) fn(o);
    };
    ws.onerror = () => { clearTimeout(timer); reject(new Error(`cannot connect to the bridge at ${base}`)); };
    ws.onclose = () => { for (const p of pending.values()) p.rej(new Error('bridge connection closed')); pending.clear(); };
  });
}

// Wait until the session state satisfies pred (from history + live 'sessions' broadcasts).
function waitState(c, id, pred, ms) {
  return new Promise((resolve) => {
    const t = setTimeout(() => resolve(null), ms);
    c.on((o) => {
      if (o.t !== 'sessions') return;
      const s = o.sessions.find((x) => x.id === id);
      if (s && pred(s)) { clearTimeout(t); resolve(s); }
    });
  });
}

const clip = (s, n) => (s.length > n ? s.slice(0, n) + `... [${s.length - n} more chars]` : s);
const tail = (s, n) => (s.length > n ? `[... ${s.length - n} earlier chars, full text in the app]\n` + s.slice(-n) : s);

// Turn a list of bridge events into readable lines; consecutive think/text deltas are merged.
function render(events, thinkCap, textCap) {
  const out = [];
  let run = null;
  const flush = () => {
    if (!run) return;
    const body = run.kind === 'think' ? tail(run.text.trim(), thinkCap) : clip(run.text.trim(), textCap);
    if (body) out.push(run.kind === 'think' ? `[thinking]\n${body}` : `[claude]\n${body}`);
    run = null;
  };
  for (const e of events) {
    if (e.kind === 'think' || e.kind === 'text') {
      if (run && run.kind !== e.kind) flush();
      if (!run) run = { kind: e.kind, text: '' };
      run.text += e.text || '';
      continue;
    }
    flush();
    const t = String(e.text || '').trim();
    if (e.kind === 'tool') { if (!e.parent) out.push(`[tool] ${e.tool}: ${clip(t.replace(/\s+/g, ' '), 300)}`); }
    else if (e.kind === 'toolres') { if (!e.parent) out.push(`[result${e.isError ? ' ERROR' : ''}] ${clip(t, 600)}`); }
    else if (e.kind === 'err') out.push(`[error] ${clip(t, 1500)}`);
    else if (e.kind === 'status') out.push(`[status] ${clip(t, 300)}`);
    else if (e.kind === 'ask') out.push(`[question ${e.askId}] ${clip(t, 1500)}`);
    else if (e.kind === 'answer') out.push(`[answered] ${clip(t, 300)}`);
    else if (e.kind === 'exit') out.push(`[process exited] ${t}`);
    else if (e.kind === 'user') out.push(`[prompt sent] ${clip(t.replace(/\s+/g, ' '), 200)}`);
  }
  flush();
  return out.join('\n');
}

// A top-level tool call without its result yet = still working (a long build, a test run).
function openTool(events) {
  const open = new Set();
  for (const e of events) {
    if (e.parent) continue;
    if (e.kind === 'tool') open.add(e.toolId);
    else if (e.kind === 'toolres') open.delete(e.toolId);
  }
  return open.size > 0;
}

async function cmdStart() {
  const cwd = opt.cwd || die('give --cwd <dir>');
  const prompt = readPrompt();
  const c = await connect();
  const title = opt.title || `Delegated: ${prompt.replace(/\s+/g, ' ').trim().slice(0, 60)}`;
  const created = await c.req({ t: 'create', harness: 'vibe', cwd, title, permissions: 'auto', review: false });
  const id = created.session.id;
  if (opt.model) await c.req({ t: 'set-model', id, model: opt.model });
  await c.req({ t: 'set-effort', id, level: opt.effort || 'high' });
  const hist = await c.req({ t: 'subscribe', id, after: 0 });
  const running = waitState(c, id, (s) => s.state === 'running' || s.state === 'waiting' || s.state === 'exited', 20000);
  await c.req({ t: 'send', id, text: prompt });
  const s = await running;
  saveState(id, { lastSeq: hist.session.seq, lastActivity: Date.now(), cwd });
  c.close();
  if (!s) die(`session ${id} was created but never started running (check it in the app)`);
  console.log(`SESSION ${id}`);
  console.log(`Running as a vibe session in the app ("${title}"). Next: node delegate.mjs wait ${id}`);
  process.exit(0);
}

async function cmdWait() {
  const id = pos[0] || die('give the session id');
  const secs = Number(opt.secs || 100);
  const idle = Number(opt.idle || 300);
  const thinkCap = Number(opt['think-cap'] || 2000);
  const textCap = Number(opt['text-cap'] || 6000);
  const st = loadState(id);
  const c = await connect();
  const events = [];
  let summary = null;
  let lastActivity = st.lastActivity || Date.now();
  c.on((o) => {
    if (o.id !== id && o.t !== 'sessions') return;
    if (o.t === 'event') { events.push(o.ev); lastActivity = Date.now(); }
    else if (o.t === 'progress' || o.t === 'activity') lastActivity = Date.now();
    else if (o.t === 'sessions') { const s = o.sessions.find((x) => x.id === id); if (s) summary = s; }
  });
  // Full buffer (max 4000 events): needed to see a tool call that started before the last wait.
  const hist = await c.req({ t: 'subscribe', id, after: 0 });
  summary = hist.session;
  for (const e of hist.events) events.push(e);
  const newHist = hist.events.filter((e) => e.seq > (st.lastSeq || 0));
  if (newHist.length) lastActivity = Math.max(lastActivity, newHist[newHist.length - 1].ts || 0);
  if (st.lastSeq && hist.events.length && hist.events[0].seq > st.lastSeq + 1) {
    console.log(`[note] ${hist.events[0].seq - st.lastSeq - 1} events were evicted from the bridge buffer before this wait; the app shows what remains`);
  }

  const t0 = Date.now();
  let outcome = 'RUNNING';
  while (true) {
    const state = summary?.state;
    if (state === 'idle' || state === 'exited') { outcome = 'DONE'; break; }
    if (state === 'waiting') { outcome = 'WAITING'; break; }
    const active = openTool(events);
    if (!active && Date.now() - lastActivity > idle * 1000) {
      await c.req({ t: 'stop', id }).catch(() => {});
      const s = await waitState(c, id, (x) => x.state !== 'running', 10000);
      if (!s) await c.req({ t: 'stop', id, signal: 'SIGTERM' }).catch(() => {});
      outcome = 'KILLED';
      break;
    }
    if (Date.now() - t0 > secs * 1000) break;
    await new Promise((r) => setTimeout(r, 1000));
  }
  await new Promise((r) => setTimeout(r, 300)); // let the last flushed deltas arrive
  const seen = new Set();
  const fresh = events.filter((e) => (seen.has(e.seq) ? false : (seen.add(e.seq), e.seq > (st.lastSeq || 0)))).sort((a, b) => a.seq - b.seq);
  const lastSeq = fresh.length ? fresh[fresh.length - 1].seq : st.lastSeq || 0;
  saveState(id, { ...st, lastSeq, lastActivity });
  c.close();
  const text = render(fresh, thinkCap, textCap);
  if (text) console.log(text);
  const quiet = Math.round((Date.now() - lastActivity) / 1000);
  if (outcome === 'DONE') { console.log(`DONE session ${id} (turn finished). Final reply: node delegate.mjs result ${id}`); process.exit(0); }
  if (outcome === 'WAITING') { console.log(`WAITING session ${id} is asking a question (answer it in the app)`); process.exit(0); }
  if (outcome === 'KILLED') { console.log(`KILLED session ${id}: no activity for ${idle}s, stopped`); process.exit(0); }
  console.log(`RUNNING session ${id} (quiet ${quiet}s). Call wait again.`);
  process.exit(0);
}

async function cmdResult() {
  const id = pos[0] || die('give the session id');
  const c = await connect();
  const hist = await c.req({ t: 'subscribe', id, after: 0 });
  c.close();
  const ev = hist.events;
  let i = ev.length - 1;
  while (i >= 0 && ev[i].kind !== 'user') i--;
  const reply = ev.slice(i + 1).filter((e) => e.kind === 'text').map((e) => e.text).join('').trim();
  console.log(reply || '(no reply text in the last turn)');
  console.log(`STATE ${hist.session.state}`);
  process.exit(0);
}

async function cmdSend() {
  const id = pos[0] || die('give the session id');
  const prompt = readPrompt();
  const c = await connect();
  const hist = await c.req({ t: 'subscribe', id, after: 1e15 });
  await c.req({ t: 'send', id, text: prompt });
  saveState(id, { ...loadState(id), lastSeq: hist.session.seq, lastActivity: Date.now() });
  c.close();
  console.log(`SENT to ${id}. Next: node delegate.mjs wait ${id}`);
  process.exit(0);
}

async function cmdStop() {
  const id = pos[0] || die('give the session id');
  const c = await connect();
  await c.req({ t: 'stop', id });
  c.close();
  console.log(`STOPPED ${id}`);
  process.exit(0);
}

const cmds = { start: cmdStart, wait: cmdWait, result: cmdResult, send: cmdSend, stop: cmdStop };
if (!cmds[cmd]) die('usage: node delegate.mjs start|wait|result|send|stop ... (see the top of this file)');
cmds[cmd]().catch((e) => die(e.message));
