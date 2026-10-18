#!/usr/bin/env node
// bionic-app-e2e.mjs — end-to-end test of the Bionic hub (phase 2) against a RUNNING Bionic.
//
//   node bridge/bionic-app-e2e.mjs
//
// Starts its own bridge on port 8791 with a throwaway config (never touches the bridge on 8787),
// then over the WebSocket protocol:
//   1. bionic-list: projects and chats, the built-in "No Project" project has chats
//   2. bionic-open the most recent "No Project" chat: the replayed history has user + assistant text
//   3. bionic-new-project "Harness Remote E2E" (reused if it already exists)
//   4. bionic-create a chat in it, send a harmless prompt, expect "BRIDGE TEST OK"
//   5. cleanup: delete the bridge session, delete the test chat in Bionic (driver --delete-session)
//   6. bionic-list again: the project is still there, the test chat is gone
// Prints "E2E PASS" or "E2E FAIL: <step> — <detail>". Exit code 0 / 1.

import { spawn } from 'node:child_process';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const HERE = path.dirname(fileURLToPath(import.meta.url));
const BRIDGE = path.join(HERE, 'harness-bridge.mjs');
const DRIVER = path.join(HERE, 'bionic-driver.mjs');
const PORT = 8791;
const TOKEN = 'e2e';
const NO_PROJECT = 'd49037d8-47f4-5808-9028-c707de117f8f';
const PROJECT_NAME = 'Harness Remote E2E';
const PROJECT_DIR = 'C:\\Users\\Kyle\\Documents\\Claude Projects\\HR-E2E-workdir';
const PROMPT = 'Reply with exactly this line and nothing else: BRIDGE TEST OK. Do not use any tools.';
const TMP = path.join(os.tmpdir(), 'harness-remote-bionic-app-e2e');

const log = (m) => console.log(m);
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
class Fail extends Error {}
let step = 'setup';
const check = (cond, detail) => { if (!cond) throw new Fail(detail); };

let bridge = null;
let ws = null;
const cleanup = () => {
  try { ws && ws.close(); } catch {}
  try { bridge && bridge.exitCode === null && bridge.kill(); } catch {}
};
const finish = (ok, detail) => {
  cleanup();
  console.log(ok ? 'E2E PASS' : `E2E FAIL: ${step} — ${detail}`);
  process.exit(ok ? 0 : 1);
};
const watchdog = setTimeout(() => finish(false, 'overall timeout (6 minutes)'), 360000);

async function bionicUp() {
  try { const r = await fetch('http://127.0.0.1:9222/json/version', { signal: AbortSignal.timeout(3000) }); return r.ok; } catch { return false; }
}

// ---------------------------------------------------------------- bridge + WebSocket

async function startBridge() {
  fs.rmSync(TMP, { recursive: true, force: true });
  fs.mkdirSync(TMP, { recursive: true });
  const configFile = path.join(TMP, 'config.json');
  fs.writeFileSync(configFile, JSON.stringify({ roots: 'all', port: PORT, token: TOKEN }, null, 2));
  bridge = spawn(process.execPath, [BRIDGE, '--config', configFile, '--port', String(PORT), '--host', '127.0.0.1'], { stdio: ['ignore', 'pipe', 'pipe'], windowsHide: true });
  let out = '';
  bridge.stdout.on('data', (c) => { out += c; });
  bridge.stderr.on('data', (c) => { out += c; });
  for (let i = 0; i < 75 && !/listening on/.test(out); i++) await sleep(200);
  check(/listening on/.test(out), `bridge did not start: ${out.slice(-500)}`);
}

const msgs = [];
const waiters = [];
function wait(test, ms, what) {
  const hit = msgs.find(test);
  if (hit) return Promise.resolve(hit);
  return new Promise((resolve, reject) => {
    const w = { test, resolve: (o) => { clearTimeout(t); resolve(o); } };
    const t = setTimeout(() => { waiters.splice(waiters.indexOf(w), 1); reject(new Fail(`timed out after ${ms / 1000}s waiting for ${what}`)); }, ms);
    waiters.push(w);
  });
}
async function connectWs() {
  ws = new WebSocket(`ws://127.0.0.1:${PORT}/ws`, { headers: { authorization: `Bearer ${TOKEN}` } });
  ws.onmessage = (m) => {
    const o = JSON.parse(String(m.data));
    msgs.push(o);
    for (const w of [...waiters]) if (w.test(o)) { waiters.splice(waiters.indexOf(w), 1); w.resolve(o); }
  };
  await new Promise((resolve, reject) => { ws.onopen = resolve; ws.onerror = () => reject(new Fail('could not open the bridge WebSocket')); });
  return wait((o) => o.t === 'hello', 10000, 'hello');
}
let rid = 0;
async function request(t, body = {}, ms = 45000) {
  const id = `r${++rid}`;
  ws.send(JSON.stringify({ t, rid: id, ...body }));
  const r = await wait((o) => o.rid === id, ms, `the reply to ${t}`);
  if (r.t === 'error') throw new Fail(`bridge rejected ${t}: ${r.error}`);
  return r;
}
const events = (sid) => msgs.filter((o) => o.t === 'event' && o.id === sid).map((o) => o.ev);
const stateOf = (sid) => {
  for (let i = msgs.length - 1; i >= 0; i--) {
    const o = msgs[i];
    const s = o.t === 'sessions' ? o.sessions.find((x) => x.id === sid) : (o.t === 'history' || o.t === 'created') && o.session && o.session.id === sid ? o.session : null;
    if (s) return s.state;
  }
  return '';
};
const errorsOf = (sid) => events(sid).filter((e) => e.kind === 'err' || e.kind === 'exit').map((e) => String(e.text || '').trim()).filter(Boolean);

// ---------------------------------------------------------------- steps

async function main() {
  step = 'setup';
  check(await bionicUp(), 'Bionic debug port closed');
  await startBridge();
  const hello = await connectWs();
  const h = hello.harnesses.find((x) => x.id === 'bionic');
  check(h && h.available, `the bridge does not list a usable bionic harness${h ? ` (${h.reason})` : ''}`);

  step = 'step 1 (bionic-list)';
  const list1 = await request('bionic-list');
  check(Array.isArray(list1.projects) && list1.projects.length > 0, 'no projects listed');
  const np = (list1.sessionsByProject || {})[NO_PROJECT] || [];
  check(list1.projects.some((p) => p.id === NO_PROJECT), `project ${NO_PROJECT} ("No Project") is missing`);
  check(np.length > 0, '"No Project" has no chats');
  log(`  ${list1.projects.length} projects; "No Project" has ${np.length} chats`);

  step = 'step 2 (bionic-open + history)';
  const recent = [...np].sort((a, b) => b.updatedAt - a.updatedAt)[0];
  log(`  opening "${recent.name}" (${recent.id})`);
  const opened = await request('bionic-open', { project: NO_PROJECT, session: recent.id, title: 'HR E2E attach test' });
  check(opened.t === 'created' && opened.session && opened.session.harness === 'bionic', `unexpected reply ${JSON.stringify(opened).slice(0, 200)}`);
  const sid1 = opened.session.id;
  const hist = await request('subscribe', { id: sid1, after: 0 });
  check(hist.t === 'history', 'subscribe did not answer with history');
  const has = (kind) => [...hist.events, ...events(sid1)].some((e) => e.kind === kind);
  for (let i = 0; i < 300 && !(has('user') && has('text') && stateOf(sid1) === 'idle' && events(sid1).length); i++) await sleep(200);
  const all1 = [...hist.events, ...events(sid1)];
  const kinds = {};
  for (const e of all1) kinds[e.kind] = (kinds[e.kind] || 0) + 1;
  log(`  history events: ${JSON.stringify(kinds)}`);
  check(has('user'), `no user message in the replayed history${errorsOf(sid1).length ? ` (errors: ${errorsOf(sid1).join(' | ')})` : ''}`);
  check(has('text'), `no assistant text in the replayed history${errorsOf(sid1).length ? ` (errors: ${errorsOf(sid1).join(' | ')})` : ''}`);
  await request('delete', { id: sid1 });

  step = 'step 3 (bionic-new-project)';
  fs.mkdirSync(PROJECT_DIR, { recursive: true });
  let project = list1.projects.find((p) => p.name === PROJECT_NAME);
  if (project) log(`  reusing project "${PROJECT_NAME}" (${project.id})`);
  else {
    const r = await request('bionic-new-project', { name: PROJECT_NAME, folder: PROJECT_DIR });
    check(r.t === 'bionic-project' && r.project && r.project.id, `unexpected reply ${JSON.stringify(r).slice(0, 200)}`);
    project = r.project;
    log(`  created project "${project.name}" (${project.id})`);
  }
  const countBefore = ((await request('bionic-list')).sessionsByProject[project.id] || []).length;

  step = 'step 4 (bionic-create + prompt)';
  const created = await request('bionic-create', { project: project.id });
  check(created.t === 'created' && created.session, `unexpected reply ${JSON.stringify(created).slice(0, 200)}`);
  const sid2 = created.session.id;
  await request('subscribe', { id: sid2, after: 0 });
  await request('send', { id: sid2, text: PROMPT });
  const textOf = () => events(sid2).filter((e) => e.kind === 'text').map((e) => e.text).join('');
  for (let i = 0; i < 600 && !(/BRIDGE TEST OK/.test(textOf()) && stateOf(sid2) === 'idle'); i++) await sleep(200);
  const st = stateOf(sid2);
  log(`  state ${st}; reply ${JSON.stringify(textOf().trim().slice(0, 120))}`);
  check(st !== 'running' && st !== 'waiting', `the session did not settle within 120s${errorsOf(sid2).length ? ` (errors: ${errorsOf(sid2).join(' | ')})` : ''}`);
  check(/BRIDGE TEST OK/.test(textOf()), `reply did not contain "BRIDGE TEST OK": ${JSON.stringify(textOf().slice(0, 200))}${errorsOf(sid2).length ? ` (errors: ${errorsOf(sid2).join(' | ')})` : ''}`);
  // The driver records which Bionic chat it created, keyed by the session's control file.
  let bionicSid = null;
  try { bionicSid = JSON.parse(fs.readFileSync(path.join(TMP, 'bionic-sessions.json'), 'utf8'))[`control-${sid2}.json`].sessionId; } catch {}
  const mid = (await request('bionic-list')).sessionsByProject[project.id] || [];
  if (!bionicSid) bionicSid = (mid.find((s) => /Harness Remote chat/.test(s.name)) || {}).id;
  check(bionicSid, 'could not find the Bionic chat id of the new chat');
  check(mid.some((s) => s.id === bionicSid), `the new chat ${bionicSid} is not listed in the project`);
  log(`  Bionic chat ${bionicSid}; project now has ${mid.length} chats (was ${countBefore})`);

  step = 'step 5 (cleanup)';
  await request('delete', { id: sid2 });
  const del = await new Promise((resolve) => {
    let out = '';
    const c = spawn(process.execPath, [DRIVER, '--delete-session', project.id, bionicSid], { stdio: ['ignore', 'pipe', 'pipe'], windowsHide: true });
    c.stdout.on('data', (d) => { out += d; });
    c.on('close', (code) => { let r = null; try { r = JSON.parse(out.trim().split('\n').pop()); } catch {} resolve({ code, r, out }); });
  });
  check(del.code === 0 && del.r && del.r.ok === true, `--delete-session failed: ${del.out.trim().slice(0, 300)}`);
  log('  test chat deleted in Bionic');

  step = 'step 6 (bionic-list again)';
  const list3 = await request('bionic-list');
  check(list3.projects.some((p) => p.id === project.id), `project "${PROJECT_NAME}" is gone`);
  const after = list3.sessionsByProject[project.id] || [];
  check(!after.some((s) => s.id === bionicSid), 'the deleted chat is still listed');
  check(after.length < mid.length, `chat count did not go down (${mid.length} -> ${after.length})`);
  log(`  project still there; chats ${mid.length} -> ${after.length}`);
}

try {
  await main();
  clearTimeout(watchdog);
  finish(true);
} catch (e) {
  clearTimeout(watchdog);
  let detail = e instanceof Fail ? e.message : (e && e.stack) || String(e);
  if (!(await bionicUp())) detail = `Bionic debug port closed (${detail})`;
  finish(false, detail);
}
