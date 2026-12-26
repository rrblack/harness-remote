#!/usr/bin/env node
// bionic-compat-check.mjs — verify a RUNNING Bionic against the Harness Remote driver.
//
//   node bionic-compat-check.mjs                    check + diff against the saved snapshot
//   node bionic-compat-check.mjs <snapshot.json>    check + diff against another snapshot
//   node bionic-compat-check.mjs --save <file.json> dump the live surface (and stop)
//
// What it does:
//   1. Attaches READ-ONLY over the debug port (bionic-driver.mjs --surface). If the attach
//      itself fails, the driver's error names the exact endpoint or field that is gone.
//   2. Checks every endpoint the driver actually uses (createSession, appendUserMessage...,
//      sessionsList, watchSession, rename, move, side-chat, ...) still exists.
//   3. Diffs the live API surface against a saved snapshot (default: bionic-api-surface.json,
//      dumped from Bionic 1.1.8) and reports removed endpoints, added endpoints, and field changes.
//
// Verdicts: COMPATIBLE / COMPATIBLE-WITH-CHANGES / INCOMPATIBLE. Exit 0 = driver works on this
// version. Read-only: creates no chats, sends no messages. Bionic must be running with its
// debug port (the normal Harness Remote setup).
//
// After a Bionic update: run this first. If it says COMPATIBLE (or -WITH-CHANGES with nothing
// the driver uses), run `node bionic-compat-check.mjs --save bionic-api-surface-<version>.json`
// to keep a snapshot of the new version.

import { spawn } from 'node:child_process';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const HERE = path.dirname(fileURLToPath(import.meta.url));
// Debug port: env > bionic.port in ~/.harness-remote/config.json > 9222 (same resolution as the driver).
function configBionicPort() {
  try {
    const c = JSON.parse(fs.readFileSync(path.join(os.homedir(), '.harness-remote', 'config.json'), 'utf8'));
    const p = c && c.bionic && c.bionic.port;
    return p ? String(p) : null;
  } catch { return null; }
}
const CDP_PORT = process.env.BIONIC_CDP_PORT || configBionicPort() || '9222';
const DRIVER = path.join(HERE, 'bionic-driver.mjs');
const DEFAULT_SNAPSHOT = path.join(HERE, 'bionic-api-surface.json');

// The endpoints the driver needs to work at all (mirrors its attach-time NEED check plus the
// one-shot actions: rename, move, side-chat, project creation).
const REQUIRED = {
  multiplexedNGSessions: {
    rpc: ['createSession', 'appendUserMessageAndRunUntilWaiting', 'interruptSession', 'submitElicitationResponse',
      'enqueueUserTurn', 'getChatEntriesPage', 'deleteSession', 'renameSession', 'moveSessionToProject', 'createSideChat'],
    signals: ['activeElicitation', 'sessionsList'],
    channels: ['watchSession'],
  },
  projects: { rpc: ['createProject'], signals: [], channels: [] },
  projectLauncher: { rpc: [], signals: ['allProjects'], channels: [] },
};

const args = process.argv.slice(2);
let saveTo = null;
let snapshotPath = DEFAULT_SNAPSHOT;
for (let i = 0; i < args.length; i++) {
  if (args[i] === '--save') saveTo = args[++i];
  else snapshotPath = args[i];
}

async function fetchJson(url, ms) {
  const ctl = new AbortController();
  const t = setTimeout(() => ctl.abort(), ms);
  try {
    const r = await fetch(url, { signal: ctl.signal });
    if (!r.ok) throw new Error(`HTTP ${r.status}`);
    return await r.json();
  } finally {
    clearTimeout(t);
  }
}

function bionicVersion(ua) {
  const m = String(ua || '').match(/Bionic\/(\d+\.\d+\.\d+(?:\+\d+)?)/);
  return m ? m[1] : 'unknown';
}

function liveSurface() {
  return new Promise((resolve) => {
    const c = spawn(process.execPath, [DRIVER, '--surface'], { stdio: ['ignore', 'pipe', 'pipe'] });
    let out = '', err = '';
    const t = setTimeout(() => { try { c.kill(); } catch {} resolve({ error: 'the surface check timed out (40s). Is Bionic busy or showing a dialog on the PC?' }); }, 40000);
    c.stdout.on('data', (d) => { out += d; });
    c.stderr.on('data', (d) => { err += d; });
    c.on('close', (code) => {
      clearTimeout(t);
      const lines = out.trim().split('\n');
      for (let i = lines.length - 1; i >= 0; i--) {
        let r = null;
        try { r = JSON.parse(lines[i]); } catch { continue; }
        if (r && r.type === 'result') return resolve(r.ok ? { surface: r.surface } : { error: r.error || 'driver failed' });
      }
      resolve({ error: (err.trim() || out.trim() || `driver exited ${code}`).slice(-400) });
    });
  });
}

const same = (a, b) => JSON.stringify(a) === JSON.stringify(b);

function diffSurfaces(old, live) {
  const removed = [], added = [], changed = [];
  const namespaces = [...new Set([...Object.keys(old || {}), ...Object.keys(live || {})].filter((k) => k !== '_note' && k !== '_namespaces'))];
  for (const ns of namespaces) {
    if (!live[ns]) { removed.push(ns + ' (whole namespace is gone)'); continue; }
    if (!old[ns]) { added.push(ns + ' (whole namespace; not in the snapshot)'); continue; } // don't list every endpoint of a new namespace
    for (const kind of ['rpc', 'signals', 'channels']) {
      const o = old[ns][kind] || {};
      const l = live[ns][kind] || {};
      for (const name of Object.keys(o)) {
        if (!(name in l)) { removed.push(`${ns}.${name}`); continue; }
        const so = [...(o[name] || [])].sort();
        const sl = [...(l[name] || [])].sort(); // order-insensitive: schema order is meaningless
        if (!same(so, sl)) {
          const missing = so.filter((f) => !sl.includes(f));
          const extra = sl.filter((f) => !so.includes(f));
          changed.push(`${ns}.${name}${missing.length ? ' (lost fields: ' + missing.join(', ') + ')' : ''}${extra.length ? ' (new fields: ' + extra.join(', ') + ')' : ''}`);
        }
      }
      for (const name of Object.keys(l)) if (!(name in o)) added.push(`${ns}.${name}`);
    }
  }
  return { removed, added, changed };
}

async function main() {
  let ver = 'unreachable';
  try { ver = bionicVersion((await fetchJson(`http://127.0.0.1:${CDP_PORT}/json/version`, 3000))['User-Agent']); } catch {}
  if (ver === 'unreachable') {
    console.log('Bionic is not reachable on its debug port ' + CDP_PORT + '. Start it the usual way (with the debug port) and run this again.');
    process.exit(2);
  }
  console.log('Bionic ' + ver + ' on debug port ' + CDP_PORT);

  const res = await liveSurface();
  if (res.error) {
    console.log('\nINCOMPATIBLE (or unreachable):\n  ' + res.error);
    if (/not compatible with the Harness Remote integration/.test(res.error)) {
      console.log('\nThe driver could not attach to this Bionic version. The line above names what changed.');
    }
    process.exit(1);
  }
  const live = res.surface;

  if (saveTo) {
    const doc = { _note: 'Live API surface of Bionic ' + ver + ' (' + new Date().toISOString().slice(0, 10) + '), dumped read-only over CDP by bionic-compat-check.mjs. rpc/signals/channels = top-level field names (sorted) of each endpoint parameter.', ...live };
    fs.writeFileSync(saveTo, JSON.stringify(doc, null, 2) + '\n');
    console.log('Saved live surface to ' + saveTo);
    process.exit(0);
  }

  // 1) Does the driver still have everything it needs?
  const missing = [];
  for (const [ns, kinds] of Object.entries(REQUIRED)) {
    for (const [kind, names] of Object.entries(kinds)) {
      for (const name of names) {
        const row = (live[ns] && live[ns][kind]);
        if (!row || !(name in row)) missing.push(`${ns} ${kind} "${name}"`);
      }
    }
  }
  if (missing.length) {
    console.log('\nINCOMPATIBLE. The driver no longer finds:');
    for (const m of missing) console.log('  - ' + m);
    process.exit(1);
  }
  console.log('Driver endpoints: all present. The integration works on this version.');

  // 2) What else changed since the snapshot?
  if (!fs.existsSync(snapshotPath)) {
    console.log('\nNo snapshot at ' + snapshotPath + ' to diff against (save one with --save).');
    process.exit(0);
  }
  const old = JSON.parse(fs.readFileSync(snapshotPath, 'utf8'));
  const base = (old._note || 'the saved snapshot').replace(/\s*\(.*\)\s*$/, '').replace('Live API surface of Bionic ', 'Bionic ');
  const d = diffSurfaces(old, live);
  console.log('\nDiff vs ' + base + ':');
  if (!d.removed.length && !d.added.length && !d.changed.length) console.log('  no endpoint changes.');
  for (const r of d.removed) console.log('  - removed: ' + r);
  for (const c of d.changed) console.log('  ~ changed: ' + c);
  for (const a of d.added) console.log('  + added:   ' + a);

  if (d.removed.length) {
    console.log('\nCOMPATIBLE-WITH-CHANGES: the driver works, but the removed/changed endpoints above are new. If anything misbehaves, start with those.');
  } else {
    console.log('\nCOMPATIBLE: safe to use. Consider saving this version: node bionic-compat-check.mjs --save bionic-api-surface-' + ver + '.json');
  }
  process.exit(0);
}

main().catch((e) => { console.log('check failed: ' + (e && e.message || e)); process.exit(1); });
