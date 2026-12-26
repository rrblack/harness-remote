#!/usr/bin/env node
// bionic-app-e2e.mjs — end-to-end test of the Bionic hub (phase 2) against a RUNNING Bionic.
//
//   node bridge/bionic-app-e2e.mjs
//
// Starts its own bridge on port 8791 with a throwaway config (never touches the bridge on 8787),
// then over the WebSocket protocol:
//   1. bionic-list: projects and chats, the built-in "No Project" project is listed
//   2. fixture: create a bionic session on the "No Project" workspace folder, send a harmless prompt,
//      expect "BRIDGE TEST OK"; then bionic-open THAT chat: the replayed history has user + assistant text
//   3. bionic-new-project "Harness Remote E2E" (reused if it already exists)
//   4. bionic-create a chat in it, send a harmless prompt, expect "BRIDGE TEST OK"
//   5. cleanup: delete the bridge session, delete the test chat in Bionic (driver --delete-session)
//   6. bionic-list again: the project is still there, the test chat is gone
// Chat ids come ONLY from the driver's map in this run's temp config dir (<TMP>/bionic-sessions.json),
// never from a chat's name: the production bridge (the phone) creates chats with the same names.
// Cleanup (always, also on failure or timeout): bridge-deletes the fixture session, then deletes ONLY
// the Bionic chats this run created (nothing that existed before the run, nothing in the production
// bridge's map; see e2e-cleanup.mjs). Then checks the "No Project" chat set: every chat there before
// the run is still there, and none of this run's chats is left (chats the phone adds meanwhile are fine).
// Prints "E2E PASS" or "E2E FAIL: <step> — <detail>". Exit code 0 / 1.

import { spawn } from 'node:child_process';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { allChatIds, checkNoProjectSets, cleanupTrackedChats, listBionic, noProjectIds, productionChatIds, readMapEntry } from './e2e-cleanup.mjs';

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
const MAP_FILE = path.join(TMP, 'bionic-sessions.json'); // the driver's bridge-session -> Bionic-chat map
// The "No Project" workspace folder: a bionic session started there makes a chat in "No Project".
const WORKSPACE = path.join(os.homedir(), '.lmstudio', 'apps', 'bionic', 'projects', NO_PROJECT, 'workspace');

const log = (m) => console.log(m);
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
class Fail extends Error {}
let step = 'setup';
const check = (cond, detail) => { if (!cond) throw new Fail(detail); };

let bridge = null;
let ws = null;
const tracked = [];          // Bionic chats this run creates: {label, mapFile, key} into this run's own map
let fixtureSid = null;       // the step 2 fixture's bridge session, until it is deleted
let beforeIds = null;        // "No Project" chat ids at the start
let preexisting = new Set(); // every chat id (all projects) at the start: never deleted
// A chat id from our own map may be deleted only if it is new in this run and not the phone's.
const mayDelete = (id) => !!id && !preexisting.has(id) && !productionChatIds().has(id);
const cleanup = () => {
  try { ws && ws.close(); } catch {}
  try { bridge && bridge.exitCode === null && bridge.kill(); } catch {}
};
let finishing = false;
const finish = async (ok, detail) => {
  if (finishing) return;
  finishing = true;
  clearTimeout(watchdog);
  const failStep = step;
  // The fixture's bridge session goes first, while the bridge is still up (stops its driver).
  if (fixtureSid) {
    try { await request('delete', { id: fixtureSid }, 10000); } catch (e) { log(`  WARNING (cleanup): could not delete the fixture bridge session: ${e.message || e}`); }
    fixtureSid = null;
  }
  cleanup();
  if (beforeIds) { // nothing can have been created before the start list
    log('Cleanup: this run\'s Bionic chats');
    const timedOut = { trackedIds: new Set(), deleted: [], skipped: [], remaining: [], afterIds: null };
    const r = await Promise.race([cleanupTrackedChats({ tracked, preexisting, log }), sleep(120000).then(() => timedOut)]);
    log(`  this run created ${r.trackedIds.size} chat(s): ${[...r.trackedIds].join(', ') || 'none'}; deleted by cleanup: ${r.deleted.length}`);
    log(`No Project chats: ${beforeIds.size} before, ${r.afterIds ? r.afterIds.size : '?'} after`);
    const problems = [
      ...(r === timedOut ? ['the cleanup timed out'] : []),
      ...checkNoProjectSets(beforeIds, r.afterIds, r.trackedIds),
      ...(r.remaining.length ? [`${r.remaining.length} chat(s) this run created are still listed: ${r.remaining.join(', ')}`] : []),
      ...r.skipped.map((x) => `tracked chat ${x.id} was not deleted (${x.why})`),
    ];
    for (const p of problems) log(`  WARNING (check): ${p}`);
    if (!problems.length) log('  set check: every pre-existing "No Project" chat is still there; none of this run\'s chats is left');
    if (ok && problems.length) { ok = false; step = 'cleanup'; detail = problems.join('; '); }
  }
  if (!ok && step !== 'cleanup') step = failStep;
  console.log(ok ? 'E2E PASS' : `E2E FAIL: ${step} — ${detail}`);
  process.exit(ok ? 0 : 1);
};
const watchdog = setTimeout(() => finish(false, 'overall timeout (8 minutes)'), 480000);

async function bionicUp() {
  try { const r = await fetch('http://127.0.0.1:9223/json/version', { signal: AbortSignal.timeout(3000) }); return r.ok; } catch { return false; }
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
  const startList = await listBionic((m) => log(`  WARNING: ${m}`));
  check(startList, 'could not list the Bionic chats at the start');
  beforeIds = noProjectIds(startList);
  preexisting = allChatIds(startList);
  log(`No Project chats at start: ${beforeIds.size}`);
  await startBridge();
  const hello = await connectWs();
  const h = hello.harnesses.find((x) => x.id === 'bionic');
  check(h && h.available, `the bridge does not list a usable bionic harness${h ? ` (${h.reason})` : ''}`);

  step = 'step 1 (bionic-list)';
  const list1 = await request('bionic-list');
  check(Array.isArray(list1.projects) && list1.projects.length > 0, 'no projects listed');
  const np = (list1.sessionsByProject || {})[NO_PROJECT] || [];
  check(list1.projects.some((p) => p.id === NO_PROJECT), `project ${NO_PROJECT} ("No Project") is missing`);
  log(`  ${list1.projects.length} projects; "No Project" has ${np.length} chats`);

  step = 'step 2 (fixture chat in "No Project")';
  // Never opens a pre-existing chat: make one through the bridge's normal create/send path.
  check(fs.existsSync(WORKSPACE), `the "No Project" workspace folder ${WORKSPACE} does not exist`);
  const fixture = await request('create', { harness: 'bionic', cwd: WORKSPACE, permissions: 'ask', review: false });
  check(fixture.t === 'created' && fixture.session, `unexpected reply ${JSON.stringify(fixture).slice(0, 200)}`);
  fixtureSid = fixture.session.id;
  const fixtureKey = `control-${fixtureSid}.json`;
  tracked.push({ label: 'step 2 fixture', mapFile: MAP_FILE, key: fixtureKey });
  await request('subscribe', { id: fixtureSid, after: 0 });
  await request('send', { id: fixtureSid, text: PROMPT });
  const fixtureText = () => events(fixtureSid).filter((e) => e.kind === 'text').map((e) => e.text).join('');
  for (let i = 0; i < 600 && !(/BRIDGE TEST OK/.test(fixtureText()) && stateOf(fixtureSid) === 'idle'); i++) await sleep(200);
  const fst = stateOf(fixtureSid);
  log(`  fixture: state ${fst}; reply ${JSON.stringify(fixtureText().trim().slice(0, 120))}`);
  check(fst === 'idle', `the fixture session did not return to idle within 120s (state ${fst})${errorsOf(fixtureSid).length ? ` (errors: ${errorsOf(fixtureSid).join(' | ')})` : ''}`);
  check(/BRIDGE TEST OK/.test(fixtureText()), `fixture reply did not contain "BRIDGE TEST OK": ${JSON.stringify(fixtureText().slice(0, 200))}${errorsOf(fixtureSid).length ? ` (errors: ${errorsOf(fixtureSid).join(' | ')})` : ''}`);
  // Its Bionic chat id: only the driver's map in our own temp dir (like step 4), never a name lookup.
  const fixtureChat = readMapEntry(MAP_FILE, fixtureKey);
  check(fixtureChat, `the driver did not record the fixture's Bionic chat in ${MAP_FILE}`);
  check(mayDelete(fixtureChat.sessionId), `the fixture's chat ${fixtureChat.sessionId} is not new in this run`);
  check(fixtureChat.project === NO_PROJECT, `the fixture chat was made in project ${fixtureChat.project}, not "No Project"`);
  log(`  fixture Bionic chat ${fixtureChat.sessionId} in "No Project"`);
  // Stop the fixture's driver before attaching to the same chat.
  await request('delete', { id: fixtureSid });
  fixtureSid = null;

  step = 'step 2 (bionic-open + history)';
  log(`  opening the fixture chat (${fixtureChat.sessionId})`);
  const opened = await request('bionic-open', { project: NO_PROJECT, session: fixtureChat.sessionId, title: 'HR E2E attach test' });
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
  const step4Chat = { label: 'step 4', mapFile: MAP_FILE, key: `control-${sid2}.json` };
  tracked.push(step4Chat);
  await request('subscribe', { id: sid2, after: 0 });
  await request('send', { id: sid2, text: PROMPT });
  const textOf = () => events(sid2).filter((e) => e.kind === 'text').map((e) => e.text).join('');
  for (let i = 0; i < 600 && !(/BRIDGE TEST OK/.test(textOf()) && stateOf(sid2) === 'idle'); i++) await sleep(200);
  const st = stateOf(sid2);
  log(`  state ${st}; reply ${JSON.stringify(textOf().trim().slice(0, 120))}`);
  check(st !== 'running' && st !== 'waiting', `the session did not settle within 120s${errorsOf(sid2).length ? ` (errors: ${errorsOf(sid2).join(' | ')})` : ''}`);
  check(/BRIDGE TEST OK/.test(textOf()), `reply did not contain "BRIDGE TEST OK": ${JSON.stringify(textOf().slice(0, 200))}${errorsOf(sid2).length ? ` (errors: ${errorsOf(sid2).join(' | ')})` : ''}`);
  // The driver records which Bionic chat it created, keyed by the session's control file.
  // Only from our own map, never by name: the phone's chats can have the same name.
  const bionicSid = (readMapEntry(MAP_FILE, `control-${sid2}.json`) || {}).sessionId;
  const mid = (await request('bionic-list')).sessionsByProject[project.id] || [];
  check(bionicSid, `the driver did not record the new chat's Bionic id in ${MAP_FILE}`);
  check(mayDelete(bionicSid), `the chat ${bionicSid} is not new in this run; not deleting it`);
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
  step4Chat.expectGone = true; // deleted here; the final cleanup only verifies it is gone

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
  await finish(true);
} catch (e) {
  let detail = e instanceof Fail ? e.message : (e && e.stack) || String(e);
  if (!(await bionicUp())) detail = `Bionic debug port closed (${detail})`;
  await finish(false, detail);
}
