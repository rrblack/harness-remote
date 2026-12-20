// e2e-cleanup.mjs — shared cleanup for the Bionic E2E suites (bionic-e2e.mjs, bionic-app-e2e.mjs).
//
// The suites create Bionic chats (mostly in the built-in "No Project" project). Every run deletes
// exactly the chats THAT RUN created, on success AND on failure, using the driver's one-shots:
//   node bionic-driver.mjs --list                                    -> {ok, projects, sessionsByProject}
//   node bionic-driver.mjs --delete-session <projectId> <sessionId>  -> {ok:true}
//
// SAFETY RULES (the user's phone may be creating chats through the production bridge mid-run, with the
// same names the tests use, so a chat's NAME proves nothing):
//   1. Only "tracked" chats are deleted: the {project, sessionId} the driver recorded in the run's OWN
//      temp config dir (bionic-sessions.json, keyed by the run's control file). There is no name sweep.
//   2. A chat that already existed when the run started (any project) is never deleted.
//   3. A chat recorded in the production bridge's map (~/.harness-remote/bionic-sessions.json, read
//      only) is never deleted.
// Problems are logged as warnings and returned; cleanup never throws.

import { spawn } from 'node:child_process';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const DRIVER = path.join(path.dirname(fileURLToPath(import.meta.url)), 'bionic-driver.mjs');
export const NO_PROJECT = 'd49037d8-47f4-5808-9028-c707de117f8f';
const PRODUCTION_MAP = path.join(os.homedir(), '.harness-remote', 'bionic-sessions.json');

// Bionic chat ids the production bridge (the phone) created or opened: never ours to delete.
// A missing or unreadable file means no entries.
export function productionChatIds() {
  try {
    return new Set(Object.values(JSON.parse(fs.readFileSync(PRODUCTION_MAP, 'utf8'))).map((v) => v && v.sessionId).filter(Boolean));
  } catch { return new Set(); }
}

// Runs a driver one-shot; resolves {code, r (last stdout line as JSON or null), out}. Never rejects.
export function driverOneShot(args, timeoutMs = 60000) {
  return new Promise((resolve) => {
    let out = '';
    let err = '';
    let c;
    try {
      c = spawn(process.execPath, [DRIVER, ...args], { stdio: ['ignore', 'pipe', 'pipe'], windowsHide: true });
    } catch (e) { resolve({ code: -1, r: null, out: String((e && e.message) || e) }); return; }
    const t = setTimeout(() => { err += `\n(timed out after ${timeoutMs / 1000}s)`; try { c.kill(); } catch {} }, timeoutMs);
    c.stdout.on('data', (d) => { out += d; });
    c.stderr.on('data', (d) => { err += d; });
    c.on('error', (e) => { err += `\n${e.message}`; });
    c.on('close', (code) => {
      clearTimeout(t);
      let r = null;
      try { r = JSON.parse(out.trim().split('\n').pop()); } catch {}
      resolve({ code, r, out: `${out}${err}`.trim() });
    });
  });
}

const why = (res) => (res.r && res.r.error) || res.out.slice(-300) || `exit code ${res.code}`;

// The full --list result, or null (with a warning) if Bionic can't be reached.
export async function listBionic(warn = () => {}) {
  const res = await driverOneShot(['--list']);
  if (res.code === 0 && res.r && res.r.ok !== false && res.r.sessionsByProject) return res.r;
  warn(`bionic-driver --list failed: ${why(res)}`);
  return null;
}
// The set of chat ids listed in "No Project" (null if the list failed).
export const noProjectIds = (list) => (list ? new Set((list.sessionsByProject[NO_PROJECT] || []).map((s) => s.id)) : null);
// The set of chat ids listed in any project (null if the list failed).
export const allChatIds = (list) => (list ? new Set(Object.values(list.sessionsByProject).flat().map((s) => s.id)) : null);
// One --list, reduced to the "No Project" id set (null + warning if Bionic can't be reached).
export async function listNoProjectIds(warn = () => {}) { return noProjectIds(await listBionic(warn)); }

// The {project, sessionId} the driver recorded for one control file (bionic-sessions.json), or null.
export function readMapEntry(mapFile, key) {
  try {
    const v = JSON.parse(fs.readFileSync(mapFile, 'utf8'))[key];
    return v && v.sessionId ? { project: v.project, sessionId: v.sessionId } : null;
  } catch { return null; }
}
// Remove one entry from a run's OWN map (never the production one), so a later driver with the same
// control file starts a fresh chat instead of restoring a deleted (or someone else's) one.
export function dropMapEntry(mapFile, key) {
  if (path.resolve(mapFile) === path.resolve(PRODUCTION_MAP)) return;
  try {
    const m = JSON.parse(fs.readFileSync(mapFile, 'utf8'));
    if (!(key in m)) return;
    delete m[key];
    const tmp = `${mapFile}.${process.pid}.tmp`;
    fs.writeFileSync(tmp, JSON.stringify(m, null, 2));
    fs.renameSync(tmp, mapFile);
  } catch {}
}

async function deleteChat(project, sessionId, warn) {
  const res = await driverOneShot(['--delete-session', project, sessionId]);
  if (res.code === 0 && res.r && res.r.ok === true) return true;
  warn(`could not delete Bionic chat ${sessionId} (project ${project}): ${why(res)}`);
  return false;
}

// Deletes this run's tracked chats, then lists again and verifies each one is gone.
//   tracked:     [{label, mapFile, key, expectGone?}]: entries in the run's own temp map. expectGone
//                marks a chat the test already deleted itself (only verified, not deleted again).
//   preexisting: Set of every chat id (all projects) listed when the run started; never deleted.
// Returns {trackedIds (Set of chat ids this run created), deleted [ids], skipped [{id, why}],
//          remaining [ids of tracked chats still listed], afterIds (No Project id set or null)}.
export async function cleanupTrackedChats({ tracked = [], preexisting = new Set(), log = console.log } = {}) {
  const warn = (m) => log(`  WARNING (cleanup): ${m}`);
  const trackedIds = new Set();
  const deleted = [];
  const skipped = [];
  let remaining = [];
  let afterIds = null;
  try {
    const prod = productionChatIds();
    const list = await listBionic(warn);
    const listedNow = allChatIds(list);
    const refs = [];
    for (const t of tracked) {
      const ref = readMapEntry(t.mapFile, t.key);
      if (!ref || !ref.project) { log(`  cleanup: ${t.label}: no Bionic chat was recorded`); continue; }
      if (refs.some((r) => r.ref.sessionId === ref.sessionId)) continue;
      if (prod.has(ref.sessionId)) { skipped.push({ id: ref.sessionId, why: 'in the production bridge map' }); warn(`${t.label}: chat ${ref.sessionId} is in the production bridge map; left alone`); continue; }
      if (preexisting.has(ref.sessionId)) { skipped.push({ id: ref.sessionId, why: 'existed before this run' }); warn(`${t.label}: chat ${ref.sessionId} existed before this run; left alone`); continue; }
      trackedIds.add(ref.sessionId);
      refs.push({ t, ref });
    }
    for (const { t, ref } of refs) {
      if (t.expectGone) { log(`  cleanup: ${t.label} chat ${ref.sessionId} was already deleted by the test`); dropMapEntry(t.mapFile, t.key); continue; }
      if (listedNow && !listedNow.has(ref.sessionId)) { warn(`${t.label}: chat ${ref.sessionId} is already gone`); dropMapEntry(t.mapFile, t.key); continue; }
      if (await deleteChat(ref.project, ref.sessionId, warn)) {
        deleted.push(ref.sessionId);
        dropMapEntry(t.mapFile, t.key);
        log(`  cleanup: deleted ${t.label} chat ${ref.sessionId} (project ${ref.project})`);
      }
    }
    const after = await listBionic(warn);
    afterIds = noProjectIds(after);
    const all = allChatIds(after);
    if (all) {
      remaining = [...trackedIds].filter((id) => all.has(id));
      for (const id of remaining) warn(`tracked chat ${id} is still listed in Bionic`);
    } else warn('could not list Bionic to verify the tracked chats are gone');
  } catch (e) {
    warn(`unexpected error: ${(e && e.stack) || e}`);
  }
  return { trackedIds, deleted, skipped, remaining, afterIds };
}

// The exact "No Project" set check: nothing that was there before (and is not ours) may be lost, and
// nothing this run created may be left. Chats the user adds mid-run (the phone) are fine.
// Returns a list of problems (empty = OK).
export function checkNoProjectSets(beforeIds, afterIds, trackedIds) {
  if (!beforeIds || !afterIds) return ['could not list "No Project" to compare the chat sets'];
  const problems = [];
  const lost = [...beforeIds].filter((id) => !trackedIds.has(id) && !afterIds.has(id));
  const left = [...trackedIds].filter((id) => afterIds.has(id));
  if (lost.length) problems.push(`${lost.length} pre-existing "No Project" chat(s) disappeared: ${lost.join(', ')}`);
  if (left.length) problems.push(`${left.length} chat(s) this run created are still in "No Project": ${left.join(', ')}`);
  return problems;
}
