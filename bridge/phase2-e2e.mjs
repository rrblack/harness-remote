#!/usr/bin/env node
// phase2-e2e.mjs — end-to-end test of the 5 Bionic limitations + the vibe harness, against a RUNNING Bionic.
//
//   node bridge/phase2-e2e.mjs
//
// Starts its own bridge on a free port with a throwaway config (never touches the bridge on 8787),
// then over the WebSocket protocol, in throwaway Bionic projects:
//   1. rename a throwaway chat (bionic-rename)
//   2. import a tiny image in a prompt and confirm it is attached + the run answers (photos)
//   3. create a side chat from the completed turn (bionic-side-chat)
//   4. move the chat to another project (bionic-move)
//   5. start a new chat with an effort level (bionic-set-effort, the model/effort fallback)
//   6. a vibe (Claude API) session answers a prompt
//   6b. a vibe session switches model + effort in place (set-model / set-effort; no prompt, no credits)
//   6c. the vibe live view: one haiku/low turn with a forced run_shell call streams a tool card, its result,
//       the "Running run_shell" status line and the reply, live (thinking is logged, not required)
//   7. the /file endpoint streams a file from the throwaway project's workspace (token + download scope
//      checked: Bionic projects and open-session folders only, never the bridge config; non-ASCII names)
// Cleanup deletes the test bridge sessions and Bionic chats. Prints "E2E PASS" or "E2E FAIL: <step> — <detail>".
// Exit code 0 / 1.

import { spawn } from 'node:child_process';
import crypto from 'node:crypto';
import fs from 'node:fs';
import net from 'node:net';
import os from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const HERE = path.dirname(fileURLToPath(import.meta.url));
const BRIDGE = path.join(HERE, 'harness-bridge.mjs');
const DRIVER = path.join(HERE, 'bionic-driver.mjs');
const PROMPT = 'Reply with exactly this line and nothing else: BRIDGE TEST OK. Do not use any tools.';
const VIBE_PROMPT = 'Reply with exactly this line and nothing else: VIBE OK. Do not use any tools.';
const VIBE_TOOL_PROMPT = 'Use the run_shell tool to run exactly this command: echo TOOL CALL WORKED. Then reply with exactly this one line and nothing else: VIBE TOOLS OK.';
const SRC_NAME = 'Harness Remote E2E';
const SRC_DIR = 'C:\\Users\\Kyle\\Documents\\Claude Projects\\HR-E2E-workdir';
const DST_NAME = 'Harness Remote E2E Move';
const DST_DIR = 'C:\\Users\\Kyle\\Documents\\Claude Projects\\HR-E2E-move';
const PNG_1PX = 'iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg==';
const TMP = path.join(os.tmpdir(), 'harness-remote-phase2-e2e');
const BIONIC_PROJECTS = process.env.BIONIC_PROJECTS_DIR || path.join(os.homedir(), '.lmstudio', 'apps', 'bionic', 'projects');

const log = (m) => console.log(m);
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
class Fail extends Error {}
let step = 'setup';
const check = (cond, detail) => { if (!cond) throw new Fail(detail); };
const finish = async (ok, detail) => {
  await cleanup();
  console.log(ok ? 'E2E PASS' : `E2E FAIL: ${step} — ${detail}`);
  process.exit(ok ? 0 : 1);
};
const watchdog = setTimeout(() => finish(false, 'overall timeout (9 minutes)'), 540000);

let bridge = null;
let ws = null;
const bridgeSid = [];   // bridge session ids to delete
const bionicChats = []; // [project, session] pairs to delete in Bionic
const tempFiles = [];   // files written into the throwaway project's workspace
// Delete the throwaway Bionic chats BEFORE the process exits: fire-and-forget children die with
// the shell's process tree on Windows, so a leftover chat would survive every failed run.
async function cleanup() {
  try { ws && ws.close(); } catch {}
  for (const f of tempFiles) { try { fs.unlinkSync(f); } catch {} }
  try { bridge && bridge.exitCode === null && bridge.kill(); } catch {}
  for (const [proj, sid] of bionicChats) {
    try { await driverOneShot(['--delete-session', proj, sid], 15000); } catch {}
  }
}
async function bionicUp() {
  try { const r = await fetch('http://127.0.0.1:9222/json/version', { signal: AbortSignal.timeout(3000) }); return r.ok; } catch { return false; }
}

// ---------------------------------------------------------------- bridge + WebSocket

const freePort = () => new Promise((resolve, reject) => {
  const s = net.createServer();
  s.listen(0, '127.0.0.1', () => { const { port } = s.address(); s.close(() => resolve(port)); });
  s.on('error', reject);
});

async function startBridge(port) {
  fs.rmSync(TMP, { recursive: true, force: true });
  const cfgDir = path.join(TMP, 'bridge');
  fs.mkdirSync(cfgDir, { recursive: true });
  const configFile = path.join(cfgDir, 'config.json');
  const token = crypto.randomBytes(18).toString('base64url');
  // roots: TMP so the /file endpoint's out-of-roots refusal (403) is actually testable.
  fs.writeFileSync(configFile, JSON.stringify({ roots: TMP, port, token, host: '127.0.0.1' }, null, 2));
  bridge = spawn(process.execPath, [BRIDGE, '--config', configFile, '--port', String(port), '--host', '127.0.0.1'], { stdio: ['ignore', 'pipe', 'pipe'], windowsHide: true });
  let out = '';
  bridge.stdout.on('data', (c) => { out += c; });
  bridge.stderr.on('data', (c) => { out += c; });
  for (let i = 0; i < 90 && !/listening on/.test(out); i++) await sleep(200);
  check(/listening on/.test(out), `bridge did not start: ${out.slice(-500)}`);
  return { configFile, token, cfgDir };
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
async function connectWs(token) {
  ws = new WebSocket(`ws://127.0.0.1:${wsPort}/ws`, { headers: { authorization: `Bearer ${token}` } });
  ws.onmessage = (m) => {
    const o = JSON.parse(String(m.data));
    o._rx = Date.now(); // when this client saw it: proves events stream live instead of arriving in one burst
    msgs.push(o);
    for (const w of [...waiters]) if (w.test(o)) { waiters.splice(waiters.indexOf(w), 1); w.resolve(o); }
  };
  await new Promise((resolve, reject) => { ws.onopen = resolve; ws.onerror = () => reject(new Fail('could not open the bridge WebSocket')); });
  return wait((o) => o.t === 'hello', 10000, 'hello');
}
let wsPort = 0;
let rid = 0;
async function request(t, body = {}, ms = 60000) {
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
const errorsOf = (sid) => events(sid).filter((e) => e.kind === 'err' || e.kind === 'exit' || e.kind === 'status').map((e) => String(e.text || '').trim()).filter(Boolean);
const textOf = (sid) => events(sid).filter((e) => e.kind === 'text' || e.kind === 'out').map((e) => e.text).join('');

// Reads the Bionic session id the driver recorded for a bridge session.
function bionicSessionFor(sid, cfgDir) {
  try {
    const map = JSON.parse(fs.readFileSync(path.join(cfgDir, 'bionic-sessions.json'), 'utf8'));
    const v = map[`control-${sid}.json`];
    return v && v.sessionId ? v.sessionId : null;
  } catch { return null; }
}
async function driverOneShot(args, ms = 40000) {
  return new Promise((resolve) => {
    let out = '';
    const c = spawn(process.execPath, [DRIVER, ...args], { stdio: ['ignore', 'pipe', 'pipe'], windowsHide: true });
    const t = setTimeout(() => { try { c.kill(); } catch {} }, ms);
    c.stdout.on('data', (d) => { out += d; });
    c.on('close', () => {
      clearTimeout(t);
      let r = null;
      try { r = JSON.parse(out.trim().split('\n').pop()); } catch {}
      resolve({ r, out });
    });
    c.on('error', () => { clearTimeout(t); resolve({ r: null, out }); });
  });
}
// The bridge debounces its 'sessions' broadcast (~50 ms), so right after a send the last known
// state is often still the stale 'idle' from the create reply. Settle means: an error/exit event,
// or new text, or the state went busy and then idle. Only events after `sinceSeq` count, so text
// from an earlier turn in the same session does not end the wait. Waiting for a bare 'idle' races
// the debounce.
const lastSeq = (sid) => events(sid).reduce((m, e) => Math.max(m, e.seq || 0), 0);
async function waitForSettle(sid, ms = 180000, sinceSeq = 0) {
  const t0 = Date.now();
  let sawBusy = false;
  while (Date.now() - t0 < ms) {
    const evs = events(sid).filter((e) => (e.seq || 0) > sinceSeq);
    if (evs.some((e) => e.kind === 'err' || e.kind === 'exit')) return 'error';
    if (evs.some((e) => (e.kind === 'text' || e.kind === 'out') && e.text)) return 'text';
    const st = stateOf(sid);
    if (st === 'running' || st === 'waiting') sawBusy = true;
    if (sawBusy && (st === 'idle' || st === 'exited')) return st;
    await sleep(200);
  }
  return stateOf(sid) || 'timeout';
}

// ---------------------------------------------------------------- ensure both projects

async function ensureProject(hello, name, dir) {
  const catalog = parseCatalog(await request('bionic-list', {}, 60000));
  let p = catalog.projects.find((x) => x.name === name);
  if (p) return p;
  fs.mkdirSync(dir, { recursive: true });
  const r = await request('bionic-new-project', { name, folder: dir }, 60000);
  check(r.t === 'bionic-project' && r.project && r.project.id, `unexpected bionic-new-project reply ${JSON.stringify(r).slice(0, 200)}`);
  return r.project;
}
function parseCatalog(o) {
  const projects = (o.projects || []).map((p) => ({ id: p.id, name: p.name }));
  const byProject = {};
  for (const p of projects) byProject[p.id] = (o.sessionsByProject?.[p.id] || []).map((s) => ({ id: s.id, name: s.name, model: s.model || '' }));
  return { projects, byProject };
}

// ---------------------------------------------------------------- main

async function main() {
  check(await bionicUp(), 'Bionic debug port closed');
  const port = await freePort();
  wsPort = port;
  const { cfgDir, token } = await startBridge(port);

  const hello = await connectWs(token);
  const hb = hello.harnesses.find((x) => x.id === 'bionic');
  const hv = hello.harnesses.find((x) => x.id === 'vibe');
  check(hb && hb.available, `the bridge does not list a usable bionic harness${hb ? ` (${hb.reason})` : ''}`);
  check(hv && hv.available, `the bridge does not list a usable vibe harness${hv ? ` (${hv.reason})` : ''}`);
  log('  bridge lists bionic + vibe (both available)');

  step = 'ensure projects';
  const src = await ensureProject(hello, SRC_NAME, SRC_DIR);
  const dst = await ensureProject(hello, DST_NAME, DST_DIR);
  log(`  source project "${src.name}" (${src.id}); destination "${dst.name}" (${dst.id})`);

  step = 'create throwaway chat';
  const created = await request('bionic-create', { project: src.id });
  check(created.t === 'created' && created.session, `unexpected bionic-create reply ${JSON.stringify(created).slice(0, 200)}`);
  const sid = created.session.id;
  bridgeSid.push(sid);
  await request('subscribe', { id: sid, after: 0 });
  let bsid = bionicSessionFor(sid, cfgDir);
  if (!bsid) {
    for (let i = 0; i < 40 && !bsid; i++) { await sleep(250); bsid = bionicSessionFor(sid, cfgDir); }
  }
  check(bsid, 'could not find the Bionic chat id of the new chat');
  bionicChats.push([src.id, bsid]);
  log(`  new chat ${bsid}`);

  step = 'step 1 (rename)';
  const rname = 'Phase2 E2E renamed';
  const renamed = await request('bionic-rename', { id: sid, name: rname });
  check(renamed.t === 'ok', `bionic-rename: unexpected reply ${JSON.stringify(renamed).slice(0, 200)}`);
  check(renamed.session && renamed.session.title === rname, `bridge session title did not update (${renamed.session && renamed.session.title})`);
  const afterRename = parseCatalog(await request('bionic-list', {}, 60000));
  check(afterRename.byProject[src.id].some((s) => s.id === bsid && s.name === rname), 'the rename did not stick in Bionic');
  log(`  renamed to "${rname}"`);

  step = 'step 2 (photo)';
  await request('send', { id: sid, text: PROMPT, images: [{ data: PNG_1PX, mimeType: 'image/png' }] });
  const st2 = await waitForSettle(sid);
  check(/BRIDGE TEST OK/.test(textOf(sid)), `photo turn did not answer (settled as "${st2}"): ${JSON.stringify(textOf(sid).slice(0, 200))} | errors: ${errorsOf(sid).join(' | ')} | recent events: ${JSON.stringify(events(sid).slice(-18).map((e) => ({ k: e.kind, t: String(e.text || '').slice(0, 90), steer: e.steer, queued: e.queued })))}`);
  check(!errorsOf(sid).some((e) => /image|photo|not supported/i.test(e)), `an image error was reported: ${errorsOf(sid).join(' | ')}`);
  // Confirm Bionic actually stored an image part on the user message.
  const parts = await driverOneShot(['--parts', src.id, bsid]);
  const hasImage = !!(parts.r && parts.r.ok && (parts.r.messages || []).some((m) => m.role === 'user' && (m.parts || []).includes('image')));
  check(hasImage, `no image part found on the user messages: ${JSON.stringify((parts.r && parts.r.messages) || parts.out.trim().slice(0, 200))}`);
  log('  photo attached and the run answered');

  step = 'step 3 (side chat)';
  const sc = await request('bionic-side-chat', { id: sid });
  check(sc.t === 'created' && sc.session, `bionic-side-chat: unexpected reply ${JSON.stringify(sc).slice(0, 200)}`);
  const sideSid = sc.session.id;
  bridgeSid.push(sideSid);
  const sideBsid = bionicSessionFor(sideSid, cfgDir);
  if (sideBsid) bionicChats.push([src.id, sideBsid]);
  log(`  side chat created (bridge ${sideSid}${sideBsid ? `, bionic ${sideBsid}` : ''})`);

  step = 'step 4 (move)';
  const moved = await request('bionic-move', { id: sid, project: dst.id });
  check(moved.t === 'ok', `bionic-move: unexpected reply ${JSON.stringify(moved).slice(0, 200)}`);
  // A cross-project move re-IDs the Bionic chat; the reply carries the new id.
  const newBsid = moved.bionicSession || bsid;
  const afterMove = parseCatalog(await request('bionic-list', {}, 60000));
  check(afterMove.byProject[dst.id].some((s) => s.id === newBsid), 'the chat is not in the destination project after the move');
  check(!afterMove.byProject[src.id].some((s) => s.id === newBsid), 'the chat is still listed in the source project after the move');
  bionicChats[bionicChats.findIndex((c) => c[1] === bsid)] = [dst.id, newBsid];
  log(`  moved to "${dst.name}" (Bionic re-id: ${bsid} -> ${newBsid})`);
  // The restarted driver must be able to send into the moved chat with the new id.
  const moveSeq = lastSeq(sid);
  await request('send', { id: sid, text: 'Reply with exactly this line and nothing else: MOVED OK. Do not use any tools.' });
  const stMove = await waitForSettle(sid, 180000, moveSeq);
  const tail = events(sid).filter((e) => (e.seq || 0) > moveSeq && (e.kind === 'text' || e.kind === 'out')).map((e) => e.text).join('');
  check(/MOVED OK/.test(tail), `the moved chat did not answer (settled as "${stMove}"): ${JSON.stringify(tail.slice(0, 200))} | errors: ${errorsOf(sid).join(' | ')} | recent events: ${JSON.stringify(events(sid).slice(-12).map((e) => ({ k: e.kind, t: String(e.text || '').slice(0, 80) })))}`);
  log('  the moved chat still answers through the bridge');

  step = 'step 5 (model/effort new chat)';
  const se = await request('bionic-set-effort', { id: sid, level: 'high' });
  check(se.t === 'created' && se.session, `bionic-set-effort: unexpected reply ${JSON.stringify(se).slice(0, 200)}`);
  bridgeSid.push(se.session.id);
  let seBsid = null;
  for (let i = 0; i < 40 && !seBsid; i++) { seBsid = bionicSessionFor(se.session.id, cfgDir); if (!seBsid) await sleep(250); }
  if (seBsid) bionicChats.push([dst.id, seBsid]);
  log(`  new chat started with high effort (bridge ${se.session.id}${seBsid ? `, bionic ${seBsid}` : ''})`);

  step = 'step 6 (vibe)';
  const vcwd = path.join(TMP, 'vibe-workdir');
  fs.mkdirSync(vcwd, { recursive: true });
  const vcreated = await request('create', { harness: 'vibe', cwd: vcwd, permissions: 'ask', review: false, title: 'Phase2 vibe' });
  check(vcreated.t === 'created' && vcreated.session, `vibe create: unexpected reply ${JSON.stringify(vcreated).slice(0, 200)}`);
  const vsid = vcreated.session.id;
  bridgeSid.push(vsid);
  await request('subscribe', { id: vsid, after: 0 });
  const vSeq = lastSeq(vsid);
  await request('send', { id: vsid, text: VIBE_PROMPT });
  const vst = await waitForSettle(vsid, 240000, vSeq);
  check(/VIBE OK/.test(textOf(vsid)), `vibe reply did not contain "VIBE OK" (settled as "${vst}"): ${JSON.stringify(textOf(vsid).slice(0, 200))} (${errorsOf(vsid).join(' | ')})`);
  log(`  vibe answered: ${JSON.stringify(textOf(vsid).trim().slice(0, 80))}`);

  step = 'step 6b (vibe model/effort switch)';
  check(Array.isArray(hv.apiModels) && hv.apiModels.includes('haiku') && hv.defaultModel === 'opus', `hello does not carry vibe's apiModels/defaultModel: ${JSON.stringify({ apiModels: hv.apiModels, defaultModel: hv.defaultModel })}`);
  const swcwd = path.join(TMP, 'vibe-switch-workdir');
  fs.mkdirSync(swcwd, { recursive: true });
  const swc = await request('create', { harness: 'vibe', cwd: swcwd, permissions: 'ask', review: false, title: 'Phase2 vibe switch' });
  check(swc.t === 'created' && swc.session, `vibe create: unexpected reply ${JSON.stringify(swc).slice(0, 200)}`);
  const swid = swc.session.id;
  bridgeSid.push(swid);
  const sm = await request('set-model', { id: swid, model: 'haiku', provider: '' });
  check(sm.t === 'ok', `set-model haiku: unexpected reply ${JSON.stringify(sm).slice(0, 200)}`);
  await wait((o) => o.t === 'event' && o.id === swid && o.ev.kind === 'status' && /haiku/.test(o.ev.text || ''), 10000, 'a status event naming haiku');
  const bad = await request('set-model', { id: swid, model: 'qwen3:8b', provider: '' }).then(() => null, (e) => e);
  check(bad && /Pick one of/.test(bad.message), `set-model with a non-API model should be refused (${bad ? bad.message : 'it was accepted'})`);
  const sef = await request('set-effort', { id: swid, level: 'low' });
  check(sef.t === 'ok', `set-effort low: unexpected reply ${JSON.stringify(sef).slice(0, 200)}`);
  const swsum = (await request('list')).sessions.find((x) => x.id === swid);
  check(swsum && swsum.model === 'haiku' && swsum.thinking === 'low', `session summary did not keep the choice: ${JSON.stringify(swsum && { model: swsum.model, thinking: swsum.thinking })}`);
  await request('delete', { id: swid }, 15000);
  bridgeSid.splice(bridgeSid.indexOf(swid), 1);
  log('  vibe switched to haiku + low effort in place (no restart, no prompt sent)');

  step = 'step 6c (vibe live tool view)';
  // What the phone and the PC page render while Claude works: the tool card with its command, the result,
  // the status line and the reply. One cheap haiku/low turn; auto permissions, so no approval card.
  const tcwd = path.join(TMP, 'vibe-tool-workdir');
  fs.mkdirSync(tcwd, { recursive: true });
  const tc = await request('create', { harness: 'vibe', cwd: tcwd, permissions: 'auto', review: false, title: 'Phase2 vibe tools' });
  check(tc.t === 'created' && tc.session, `vibe create: unexpected reply ${JSON.stringify(tc).slice(0, 200)}`);
  const tid = tc.session.id;
  bridgeSid.push(tid);
  await request('subscribe', { id: tid, after: 0 });
  check((await request('set-model', { id: tid, model: 'haiku', provider: '' })).t === 'ok', 'set-model haiku was refused');
  check((await request('set-effort', { id: tid, level: 'low' })).t === 'ok', 'set-effort low was refused');
  const tSeq = lastSeq(tid);
  await request('send', { id: tid, text: VIBE_TOOL_PROMPT });
  const turn = () => msgs.filter((o) => o.t === 'event' && o.id === tid && (o.ev.seq || 0) > tSeq);
  const replyOf = (list) => list.filter((o) => o.ev.kind === 'text').map((o) => o.ev.text).join('');
  let outcome = 'timeout';
  for (const t0 = Date.now(); Date.now() - t0 < 240000; await sleep(200)) {
    const list = turn();
    if (list.some((o) => o.ev.kind === 'err' || o.ev.kind === 'exit')) { outcome = 'error'; break; }
    if (/VIBE TOOLS OK/.test(replyOf(list))) { outcome = 'done'; break; }
  }
  const tev = turn();
  const trace = () => JSON.stringify(tev.map((o) => ({ k: o.ev.kind, tool: o.ev.tool, t: String(o.ev.text || '').slice(0, 60), isError: o.ev.isError })).slice(-20));
  check(outcome === 'done', `the vibe tool turn did not finish (${outcome}): ${errorsOf(tid).join(' | ')} | ${trace()}`);
  const toolEv = tev.find((o) => o.ev.kind === 'tool' && o.ev.tool === 'run_shell' && String(o.ev.text || '').trim());
  check(toolEv, `no 'tool' event for run_shell carrying its command: ${trace()}`);
  const resEv = tev.find((o) => o.ev.kind === 'toolres' && o.ev.isError === false && /TOOL CALL WORKED/.test(o.ev.text || ''));
  check(resEv, `no successful 'toolres' with "TOOL CALL WORKED": ${trace()}`);
  check(/VIBE TOOLS OK/.test(replyOf(tev)), `final text has no "VIBE TOOLS OK": ${JSON.stringify(replyOf(tev).slice(0, 200))}`);
  // Live, not one burst at the end: the tool card reaches the client well before the reply written after it.
  const replyEv = tev.find((o) => o.ev.kind === 'text' && o.ev.seq > resEv.ev.seq);
  check(replyEv && toolEv.ev.seq < resEv.ev.seq, `tool card, result and reply are out of order: ${trace()}`);
  const gap = replyEv._rx - toolEv._rx;
  check(gap >= 150, `the tool card and the reply reached the client ${gap} ms apart: events are not streaming live`);
  const act = msgs.find((o) => o.t === 'activity' && o.id === tid && o.activity && o.activity.phase === 'running' && /run_shell/.test(o.activity.label || ''));
  check(act, 'no "Running run_shell" activity was broadcast (the status line under the chat)');
  log(`  vibe live view: tool card run_shell("${toolEv.ev.text}"), result "TOOL CALL WORKED", reply "VIBE TOOLS OK"; card arrived ${gap} ms before the reply; status "${act.activity.label}"`);
  // Soft check: adaptive thinking means the model decides whether to think, so no think event is not a failure.
  const thinks = tev.filter((o) => o.ev.kind === 'think');
  log(`  thinking (soft): ${thinks.length ? `${thinks.length} think event(s), ${thinks.reduce((n, o) => n + String(o.ev.text || '').length, 0)} chars` : 'none this turn (adaptive thinking: the model chose not to think)'}`);
  await request('delete', { id: tid }, 15000);
  bridgeSid.splice(bridgeSid.indexOf(tid), 1);

  step = 'step 7 (/file endpoint)';
  // /file serves Bionic project files and open-session folders only, so the test file lives in the
  // throwaway project's workspace (the folder Bionic's agent works in).
  const fdir = path.join(BIONIC_PROJECTS, src.id, 'workspace');
  fs.mkdirSync(fdir, { recursive: true });
  const fpath = path.join(fdir, 'hr-e2e-download-me.txt');
  tempFiles.push(fpath);
  fs.writeFileSync(fpath, 'phase2 file download test');
  const fileRes = await fetch(`http://127.0.0.1:${port}/file?path=${encodeURIComponent(fpath)}`, { headers: { authorization: `Bearer ${token}` } });
  check(fileRes.status === 200, `GET /file answered ${fileRes.status}`);
  check((fileRes.headers.get('content-disposition') || '').includes('download-me.txt'), `missing attachment filename (${fileRes.headers.get('content-disposition')})`);
  const body = await fileRes.text();
  check(body === 'phase2 file download test', `file body mismatch: ${JSON.stringify(body.slice(0, 80))}`);
  const noTok = await fetch(`http://127.0.0.1:${port}/file?path=${encodeURIComponent(fpath)}`);
  check(noTok.status === 401, `GET /file without a token should be 401 (got ${noTok.status})`);
  const outside = await fetch(`http://127.0.0.1:${port}/file?path=${encodeURIComponent('C:\\Windows\\System32\\drivers\\etc\\hosts')}`, { headers: { authorization: `Bearer ${token}` } });
  check(outside.status === 403 || outside.status === 404, `a file outside roots should be refused (got ${outside.status})`);
  const fileGet = (p) => fetch(`http://127.0.0.1:${port}/file?path=${encodeURIComponent(p)}`, { headers: { authorization: `Bearer ${token}` } });
  // A name outside Latin-1 used to crash the whole bridge (ERR_INVALID_CHAR in the header).
  const uname = 'hr-e2e r\u00e9sum\u00e9 \u2013 \u5831\u544a \u2713.txt';
  const upath = path.join(fdir, uname);
  tempFiles.push(upath);
  fs.writeFileSync(upath, 'unicode name');
  const uRes = await fileGet(upath);
  check(uRes.status === 200, `GET /file for a non-ASCII name answered ${uRes.status}`);
  const ucd = uRes.headers.get('content-disposition') || '';
  const ustar = /filename\*=UTF-8''([^;\s]+)/.exec(ucd);
  check(ustar && decodeURIComponent(ustar[1]) === uname, `filename* does not carry the real name (${ucd})`);
  check(/filename="[\x20-\x7e]+"/.test(ucd), `filename= is not plain ASCII (${ucd})`);
  check((await uRes.text()) === 'unicode name', 'non-ASCII file body mismatch');
  const health = await fetch(`http://127.0.0.1:${port}/health`).then((r) => r.status, () => 0);
  check(health === 200, 'the bridge is not answering after the non-ASCII download');
  // A file in the folder of an open session (the vibe session above) is allowed.
  const vfile = path.join(vcwd, 'session-file.txt');
  fs.writeFileSync(vfile, 'session folder file');
  const vRes = await fileGet(vfile);
  check(vRes.status === 200 && (await vRes.text()) === 'session folder file', `a file in an open session's folder should download (got ${vRes.status})`);
  // Outside the scope: a plain temp folder no session uses, and the bridge's own config.
  const loose = path.join(TMP, 'download-me.txt');
  fs.writeFileSync(loose, 'not for the phone');
  const looseRes = await fileGet(loose);
  check(looseRes.status === 403, `a file outside Bionic projects and session folders should be 403 (got ${looseRes.status})`);
  const cfgRes = await fileGet(path.join(cfgDir, 'config.json'));
  check(cfgRes.status === 403, `the bridge config should be 403 (got ${cfgRes.status})`);
  log('  /file streams the file (also with a non-ASCII name), and refuses no-token / out-of-scope / config requests');

  step = 'cleanup';
  for (const id of [...bridgeSid]) { try { await request('delete', { id }, 15000); } catch (e) { log(`  delete ${id}: ${e.message}`); } }
  log('  bridge sessions closed');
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
