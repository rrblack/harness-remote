#!/usr/bin/env node
// bionic-e2e.mjs — end-to-end test of Bionic mode against a RUNNING Bionic (debug port open).
//
//   node bridge/bionic-e2e.mjs [--quick] [--no-bridge] [project-workspace-folder]
//
// Stage 1 (driver): spawns bionic-driver.mjs exactly like the bridge does, attaches, resolves the
//   project, creates a fresh Bionic session named "Harness Remote E2E test", sends a harmless
//   prompt, checks the streamed records and that the run settles. Then checks stop: a longer prompt
//   is interrupted with "abort" and must settle with aborted:true (skipped with --quick).
// Stage 2 (bridge): starts harness-bridge.mjs on a free localhost port with a throwaway config,
//   checks the "bionic" harness is listed and available, creates a bionic session through the
//   bridge's normal create/send path and waits for the reply and the idle state; also checks the
//   bionic-start message answers "already running" (it never launches a second Bionic) (skip: --no-bridge).
// Cleanup (always, also on failure or timeout): deletes ONLY the Bionic chats this run created, as the
//   driver recorded them in this run's own temp maps (<TMP>/bionic-sessions.json for stage 1,
//   <TMP>/bridge/bionic-sessions.json for stage 2). No chat is ever picked by name, nothing that existed
//   before the run and nothing in the production bridge's map is deleted (see e2e-cleanup.mjs).
//   Then checks the "No Project" chat set: every chat there before the run is still there, and none of
//   this run's chats is left (chats the user adds from the phone meanwhile don't matter).
//
// Prints "E2E PASS" or "E2E FAIL: <reason>". Exit code 0 / 1.

import { spawn } from 'node:child_process';
import crypto from 'node:crypto';
import fs from 'node:fs';
import net from 'node:net';
import os from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { allChatIds, checkNoProjectSets, cleanupTrackedChats, dropMapEntry, listBionic, noProjectIds, readMapEntry } from './e2e-cleanup.mjs';

const HERE = path.dirname(fileURLToPath(import.meta.url));
const DRIVER = path.join(HERE, 'bionic-driver.mjs');
const BRIDGE = path.join(HERE, 'harness-bridge.mjs');
const args = process.argv.slice(2);
const QUICK = args.includes('--quick');
const NO_BRIDGE = args.includes('--no-bridge');
const CWD = args.find((a) => !a.startsWith('--')) ||
  path.join(os.homedir(), '.lmstudio', 'apps', 'bionic', 'projects', 'd49037d8-47f4-5808-9028-c707de117f8f', 'workspace');
const PROMPT = 'Reply with exactly this line and nothing else: BRIDGE TEST OK. Do not use any tools.';
const LONG_PROMPT = 'Write the numbers from 1 to 300 in words, one per line. Do not use any tools.';
const TMP = path.join(os.tmpdir(), 'harness-remote-bionic-e2e');
fs.mkdirSync(TMP, { recursive: true });

const log = (m) => console.log(m);
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
class Fail extends Error {}
const check = (cond, reason) => { if (!cond) throw new Fail(reason); };

// Bionic chats this run creates, as {label, mapFile, key} into the driver's bionic-sessions.json
// (resolved at cleanup time, so a chat created just before a failure is still found).
const tracked = [];
const children = new Set(); // driver / bridge processes, killed before cleanup on a timeout
const STAGE1_MAP = path.join(TMP, 'bionic-sessions.json');
const STAGE1_KEY = 'control-e2e.json';

// ---------------------------------------------------------------- stage 1: driver over stdio

function startDriver() {
  // Same shape as the bridge: node <driver> <cwd>, cwd set, HARNESS_REMOTE_* env. The control path
  // only keys the Bionic-session map; main() clears our entry first, so every run makes a fresh chat.
  const child = spawn(process.execPath, [DRIVER, CWD, 'Harness Remote E2E test'], {
    cwd: CWD, stdio: ['pipe', 'pipe', 'pipe'], windowsHide: true,
    env: { ...process.env, HARNESS_REMOTE_PERMISSIONS: 'ask', HARNESS_REMOTE_CONTROL: path.join(TMP, 'control-e2e.json') },
  });
  children.add(child);
  child.on('close', () => children.delete(child));
  tracked.push({ label: 'stage 1 (driver)', mapFile: STAGE1_MAP, key: STAGE1_KEY });
  const d = { child, records: [], raw: [], stderr: '', waiters: [] };
  let buf = '';
  child.stdout.on('data', (c) => {
    const lines = (buf + c.toString('utf8')).split('\n');
    buf = lines.pop();
    for (const line of lines.map((l) => l.replace(/\r$/, '')).filter((l) => l.trim())) {
      let o;
      try { o = JSON.parse(line); } catch { d.raw.push(line); continue; }
      d.records.push(o);
      if (process.env.E2E_VERBOSE) log(`  < ${line.slice(0, 200)}`);
      for (const w of [...d.waiters]) if (w.test(o)) { d.waiters.splice(d.waiters.indexOf(w), 1); w.resolve(o); }
    }
  });
  child.stderr.on('data', (c) => { d.stderr += c.toString('utf8'); });
  d.send = (o) => child.stdin.write(JSON.stringify(o) + '\n');
  d.wait = (test, ms, what) => new Promise((resolve, reject) => {
    const w = { test, resolve: (o) => { clearTimeout(t); resolve(o); } };
    const t = setTimeout(() => { d.waiters.splice(d.waiters.indexOf(w), 1); reject(new Fail(`timed out after ${ms / 1000}s waiting for ${what}${problems(d)}`)); }, ms);
    d.waiters.push(w);
  });
  return d;
}

// Errors the driver reported, to make a failure message useful.
function problems(d, from = 0) {
  const errs = d.records.slice(from).filter((r) => r.type === 'extension_error' || (r.type === 'response' && r.success === false))
    .map((r) => r.error);
  const extra = [...errs, ...(d.stderr.trim() ? [`stderr: ${d.stderr.trim().slice(-400)}`] : [])];
  return extra.length ? ` (driver said: ${extra.join(' | ')})` : '';
}

const textOf = (recs, kind) => recs.filter((r) => r.type === 'message_update' && r.assistantMessageEvent?.type === kind)
  .map((r) => r.assistantMessageEvent.delta).join('');

async function driverStage() {
  log(`Stage 1: driver (${CWD})`);
  check(fs.existsSync(CWD), `test folder ${CWD} does not exist`);
  const d = startDriver();
  try {
    // A prompt straight away: the driver must queue it behind its own attach.
    const from = d.records.length;
    d.send({ type: 'prompt', message: PROMPT });
    await d.wait((r) => r.type === 'agent_start', 60000, 'agent_start (attach + session creation)');
    log('  attached, session ready, run started');
    const settled = await d.wait((r) => r.type === 'agent_settled', 240000, 'the run to settle');
    const recs = d.records.slice(from);
    const text = textOf(recs, 'text_delta');
    const deltas = recs.filter((r) => r.assistantMessageEvent?.type === 'text_delta').length;
    log(`  settled; ${deltas} text deltas, ${textOf(recs, 'thinking_delta').length} thinking chars, reply: ${JSON.stringify(text.trim().slice(0, 120))}`);
    check(!settled.aborted, 'the run settled as aborted');
    check(recs.some((r) => r.type === 'turn_start'), 'no turn_start record');
    check(deltas > 0, `no text_delta records were streamed${problems(d, from)}`);
    check(/BRIDGE TEST OK/.test(text), `reply did not contain "BRIDGE TEST OK": ${JSON.stringify(text.slice(0, 200))}${problems(d, from)}`);
    check(recs.filter((r) => r.type === 'agent_settled').length === 1, 'more than one agent_settled for one run');
    const errs = problems(d, from);
    check(!errs, `driver reported errors${errs}`);

    if (!QUICK) {
      const from2 = d.records.length;
      d.send({ type: 'prompt', message: LONG_PROMPT });
      await d.wait((r) => r.type === 'agent_start', 30000, 'agent_start for the stop test');
      await d.wait((r) => r.type === 'message_update', 120000, 'streaming to begin for the stop test');
      d.send({ type: 'abort' });
      const s2 = await d.wait((r) => r.type === 'agent_settled', 30000, 'the interrupted run to settle');
      log(`  stop: settled ${s2.aborted ? 'with aborted:true' : 'WITHOUT aborted'}`);
      check(s2.aborted === true, `interrupted run settled without aborted:true${problems(d, from2)}`);
      check(d.records.slice(from2).filter((r) => r.type === 'agent_settled').length === 1, 'more than one agent_settled for the interrupted run');
      await sleep(1500);
      check(d.records.slice(from2).filter((r) => r.type === 'agent_start').length === 1, 'Bionic kept running after the stop');
    }
    check(d.raw.length === 0, `driver wrote non-JSON to stdout: ${JSON.stringify(d.raw.slice(0, 3))}`);
    check(!d.stderr.trim(), `driver wrote to stderr: ${d.stderr.trim().slice(0, 400)}`);

    // Closing stdin must end the driver promptly and cleanly.
    const exited = new Promise((r) => d.child.on('close', r));
    d.child.stdin.end();
    const code = await Promise.race([exited, sleep(8000).then(() => 'timeout')]);
    check(code === 0, `driver did not exit cleanly after stdin closed (${code})`);
    log('  driver exited cleanly');
    const made = readMapEntry(STAGE1_MAP, STAGE1_KEY);
    log(`  stage 1 Bionic chat: ${made ? `${made.sessionId} (project ${made.project})` : 'not recorded'}`);
  } finally {
    if (d.child.exitCode === null) d.child.kill();
  }
}

// ---------------------------------------------------------------- stage 2: the real bridge

const freePort = () => new Promise((resolve, reject) => {
  const s = net.createServer();
  s.listen(0, '127.0.0.1', () => { const { port } = s.address(); s.close(() => resolve(port)); });
  s.on('error', reject);
});

async function bridgeStage() {
  log('Stage 2: bridge create/send path');
  const dir = path.join(TMP, 'bridge');
  fs.mkdirSync(dir, { recursive: true });
  const configFile = path.join(dir, 'config.json');
  const token = crypto.randomBytes(18).toString('base64url');
  const port = await freePort();
  let cfg = {};
  try { cfg = JSON.parse(fs.readFileSync(configFile, 'utf8')); } catch {}
  fs.writeFileSync(configFile, JSON.stringify({ ...cfg, token, port, host: '127.0.0.1', roots: 'all', rootsChosen: true, transcripts: false, harnesses: [] }, null, 2));
  const child = spawn(process.execPath, [BRIDGE, '--config', configFile, '--port', String(port), '--host', '127.0.0.1'], { stdio: ['ignore', 'pipe', 'pipe'], windowsHide: true });
  children.add(child);
  child.on('close', () => children.delete(child));
  let bout = '';
  child.stdout.on('data', (c) => { bout += c; });
  child.stderr.on('data', (c) => { bout += c; });
  let ws;
  try {
    for (let i = 0; i < 50 && !/listening on/.test(bout); i++) await sleep(200);
    check(/listening on/.test(bout), `bridge did not start: ${bout.slice(-500)}`);
    ws = new WebSocket(`ws://127.0.0.1:${port}/ws?token=${token}`);
    const msgs = [];
    const waiters = [];
    ws.onmessage = (m) => {
      const o = JSON.parse(String(m.data));
      msgs.push(o);
      for (const w of [...waiters]) if (w.test(o)) { waiters.splice(waiters.indexOf(w), 1); w.resolve(o); }
    };
    const wait = (test, ms, what) => new Promise((resolve, reject) => {
      const w = { test, resolve: (o) => { clearTimeout(t); resolve(o); } };
      const t = setTimeout(() => { waiters.splice(waiters.indexOf(w), 1); reject(new Fail(`bridge: timed out waiting for ${what}`)); }, ms);
      waiters.push(w);
    });
    let rid = 0;
    const request = async (t, body) => {
      const id = `r${++rid}`;
      ws.send(JSON.stringify({ t, rid: id, ...body }));
      const r = await wait((o) => o.rid === id, 30000, `reply to ${t}`);
      if (r.t === 'error') throw new Fail(`bridge rejected ${t}: ${r.error}`);
      return r;
    };
    const hello = await wait((o) => o.t === 'hello', 10000, 'hello');
    const h = hello.harnesses.find((x) => x.id === 'bionic');
    check(h, 'bridge does not list a "bionic" harness');
    check(h.available, `bionic harness is unavailable: ${h.reason}`);
    check(h.mode === 'rpc' && !h.requiresModel, 'bionic harness should be rpc mode without requiresModel');
    log('  bridge lists bionic (rpc, available)');
    // Bionic is already up with its port, so this must answer without launching anything.
    const started = await request('bionic-start', {});
    check(/already running/.test(started.output || ''), `bionic-start: unexpected answer ${JSON.stringify(started)}`);
    log(`  bionic-start: ${started.output}`);

    const created = await request('create', { harness: 'bionic', cwd: CWD, permissions: 'ask', review: false });
    const sid = created.session.id;
    const MAP2 = path.join(dir, 'bionic-sessions.json'); // this bridge's config dir
    tracked.push({ label: 'stage 2 (bridge session)', mapFile: MAP2, key: `control-${sid}.json` });
    await request('send', { id: sid, text: PROMPT });
    const evs = () => msgs.filter((o) => o.t === 'event' && o.id === sid).map((o) => o.ev);
    const idle = () => msgs.some((o) => o.t === 'sessions' && o.sessions.some((s) => s.id === sid && s.state === 'idle')) && evs().some((e) => e.kind === 'text');
    for (let i = 0; i < 1200 && !idle(); i++) await sleep(200);
    const text = evs().filter((e) => e.kind === 'text').map((e) => e.text).join('');
    const errs = evs().filter((e) => e.kind === 'err').map((e) => e.text.trim());
    log(`  bridge events: ${evs().map((e) => e.kind).join(',')}`);
    check(idle(), `bridge session never returned to idle with a reply${errs.length ? ` (errors: ${errs.join(' | ')})` : ''}`);
    check(/BRIDGE TEST OK/.test(text), `bridge transcript did not contain the reply: ${JSON.stringify(text.slice(0, 200))}`);
    check(!errs.length, `bridge transcript has errors: ${errs.join(' | ')}`);
    log(`  reply through the bridge: ${JSON.stringify(text.trim())}`);
    await request('delete', { id: sid }); // stops the driver; the Bionic chat itself stays: cleanup deletes it
    const made = readMapEntry(MAP2, `control-${sid}.json`);
    log(`  stage 2 Bionic chat: ${made ? `${made.sessionId} (project ${made.project})` : 'not recorded'}`);
  } finally {
    try { ws && ws.close(); } catch {}
    child.kill();
  }
}

// ---------------------------------------------------------------- main

let cleanupRun = null;
let beforeIds = null;          // "No Project" chat ids at the start
let preexisting = new Set();   // every chat id (all projects) at the start: never deleted
function cleanup() {
  if (!cleanupRun) cleanupRun = (async () => {
    for (const c of children) { try { c.kill(); } catch {} }
    log('Cleanup: this run\'s Bionic chats');
    const r = await cleanupTrackedChats({ tracked, preexisting, log });
    log(`  this run created ${r.trackedIds.size} chat(s): ${[...r.trackedIds].join(', ') || 'none'}; deleted ${r.deleted.length}`);
    log(`No Project chats: ${beforeIds ? beforeIds.size : '?'} before, ${r.afterIds ? r.afterIds.size : '?'} after`);
    return r;
  })();
  return cleanupRun;
}

const watchdog = setTimeout(async () => {
  console.log('E2E FAIL: overall timeout (10 minutes)');
  try { await Promise.race([cleanup(), sleep(90000)]); } catch {}
  process.exit(1);
}, 600000);

let failure = null;
const startList = await listBionic((m) => log(`  WARNING: ${m}`));
if (!startList) {
  // Nothing was created yet, so there is nothing to clean up.
  clearTimeout(watchdog);
  console.log('E2E FAIL: could not list the Bionic chats at the start (is Bionic running with its debug port?)');
  process.exit(1);
}
beforeIds = noProjectIds(startList);
preexisting = allChatIds(startList);
log(`No Project chats at start: ${beforeIds.size}`);
// Stage 1's control file is reused across runs; forget any chat an earlier run left in the map so the
// driver creates a new one (an old chat is not this run's to delete).
const stale = readMapEntry(STAGE1_MAP, STAGE1_KEY);
if (stale) { log(`  WARNING: an earlier run left chat ${stale.sessionId} in the stage 1 map; not reusing (or deleting) it`); dropMapEntry(STAGE1_MAP, STAGE1_KEY); }
try {
  await driverStage();
  if (!NO_BRIDGE) await bridgeStage();
} catch (e) {
  failure = e;
} finally {
  const r = await cleanup();
  const problems = [
    ...checkNoProjectSets(beforeIds, r.afterIds, r.trackedIds),
    ...(r.remaining.length ? [`${r.remaining.length} chat(s) this run created are still listed: ${r.remaining.join(', ')}`] : []),
    ...r.skipped.map((x) => `tracked chat ${x.id} was not deleted (${x.why})`),
  ];
  for (const p of problems) log(`  WARNING (check): ${p}`);
  if (!failure && problems.length) failure = new Fail(problems.join('; '));
  if (!problems.length) log('  set check: every pre-existing "No Project" chat is still there; none of this run\'s chats is left');
}
clearTimeout(watchdog);
if (failure) {
  console.log(`E2E FAIL: ${failure instanceof Fail ? failure.message : (failure && failure.stack) || failure}`);
  process.exit(1);
}
console.log('E2E PASS');
process.exit(0);
