#!/usr/bin/env node
// bionic-reference.mjs — proven attach to a RUNNING Bionic over its CDP debug
// port, plus a live sessionsList read. Standalone: Node 18+, no npm packages.
//
// Usage:
//   node bridge/bionic-reference.mjs [project-uuid | workspace-path]
//   BIONIC_CDP_PORT=<port> node bridge/bionic-reference.mjs
//
// Prints: Bionic version, discovered webpack module ids (found by export name,
// not hard-coded id), the live findSessions parameter schema, and the current
// session list. Exits 0 on a successful attach+read, 1 otherwise.
//
// Bionic must already be running with --remote-debugging-port=<port>. A second
// launch while it runs just focuses the existing window and cannot open the
// port (single-instance lock).

import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';

const CDP_HOST = '127.0.0.1';
// Debug port: env > bionic.port in ~/.harness-remote/config.json > 9222 (same resolution as the driver).
function configBionicPort() {
  try {
    const c = JSON.parse(fs.readFileSync(path.join(os.homedir(), '.harness-remote', 'config.json'), 'utf8'));
    const p = c && c.bionic && c.bionic.port;
    return p ? String(p) : null;
  } catch { return null; }
}
const CDP_PORT = process.env.BIONIC_CDP_PORT || configBionicPort() || '9222';
const PROJECTS_DIR = 'C:/Users/Kyle/.lmstudio/apps/bionic/projects';
const DEFAULT_PROJECT = 'd49037d8-47f4-5808-9028-c707de117f8f';
const UUID_RE = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

const log = (m) => process.stderr.write(m + '\n');

async function resolveProject(arg) {
  if (!arg) return DEFAULT_PROJECT;
  if (UUID_RE.test(arg)) return arg;
  // Treat as a path: find the project whose root or workspace contains it.
  let entries = [];
  try {
    const { readdirSync } = await import('node:fs');
    entries = readdirSync(PROJECTS_DIR, { withFileTypes: true })
      .filter((d) => d.isDirectory()).map((d) => d.name);
  } catch (e) {
    throw new Error('cannot read ' + PROJECTS_DIR + ': ' + e.message);
  }
  const norm = arg.toLowerCase().replace(/\\/g, '/');
  for (const id of entries) {
    const root = PROJECTS_DIR + '/' + id;
    if (norm === root.toLowerCase() || norm.startsWith(root.toLowerCase() + '/') ||
        root.toLowerCase().startsWith(norm)) {
      return id;
    }
  }
  throw new Error('cwd not inside any Bionic project. Open that folder in Bionic first. Projects: ' + entries.join(', '));
}

async function main() {
  const project = await resolveProject(process.argv[2]);
  const ver = await (await fetch(`http://${CDP_HOST}:${CDP_PORT}/json/version`)).json();
  log(`Bionic: ${ver.Browser} (${ver['User-Agent'] ? '' : ''}debug port ${CDP_PORT})`);
  const list = await (await fetch(`http://${CDP_HOST}:${CDP_PORT}/json/list`)).json();
  const page = list.find((t) => t.type === 'page' && t.url.includes('index.html')) ||
               list.find((t) => t.type === 'page');
  if (!page) throw new Error('no page target on debug port');
  log(`target: ${page.url}`);

  const EXPR = `(async () => {
  const out = { found: {} };
  try {
    // Unique chunk id: the webpack runtime marks a chunk id resolved after first
    // use; reusing one silently skips the callback.
    let req = null;
    window.webpackChunklm_studio.push([['__ref_' + Date.now().toString(36)], {}, (r) => { req = r; }]);
    if (!req) return JSON.stringify({ err: 'no webpack require' });

    const idsOf = (needle) => {
      const hits = [];
      for (const id of Object.keys(req.m)) {
        try { if (String(req.m[id]).includes(needle)) hits.push(id); } catch (e) {}
      }
      return hits;
    };
    const pick = (needle, check, label) => {
      for (const id of idsOf(needle)) {
        try {
          const mod = req(id);
          if (mod && check(mod)) { out.found[label] = id; return mod; }
        } catch (e) {}
      }
      out.missing = out.missing || [];
      out.missing.push(label);
      return null;
    };

    const sessionsMod = pick('createMultiplexedNGSessionsBackendInterface',
      (m) => typeof m.createMultiplexedNGSessionsBackendInterface === 'function', 'sessions');
    const transportMod = pick('GenericClientTransport',
      (m) => m.ClientPort && m.GenericClientTransport, 'transport');
    const bufferedMod = pick('BufferedEvent',
      (m) => m.BufferedEvent && typeof m.BufferedEvent.create === 'function', 'buffered');
    const locMod = pick('localDeviceLocation',
      (m) => m.localDeviceLocation && m.localDeviceLocation.type === 'local', 'location');
    if (!sessionsMod || !transportMod || !bufferedMod || !locMod) return JSON.stringify(out);

    const scope = { device: locMod.localDeviceLocation, projectIdentifier: ${JSON.stringify(project)} };
    const [r1, i1] = bufferedMod.BufferedEvent.create();
    const [r2, i2] = bufferedMod.BufferedEvent.create();
    const chan = window.lmsHostedEnv.getApiIpcTunnel('multiplexedNGSessions',
      { authVersion: 1, clientIdentifier: 'LM Studio', clientPasskey: 'LM Studio' }, i1, i2);
    const transport = transportMod.GenericClientTransport.createFactory(r1, r2, chan);
    const iface = sessionsMod.createMultiplexedNGSessionsBackendInterface();
    const client = new transportMod.ClientPort(iface, transport, {});

    // Prove the schema-driven approach: read findSessions' parameter shape live.
    try {
      const ep = iface.rpcEndpoints.get('findSessions');
      const p = ep && ep.parameter;
      out.findSessionsSchema = p
        ? { keys: Object.keys(p.shape || {}), hasSafeParse: typeof p.safeParse === 'function' }
        : null;
    } catch (e) { out.findSessionsSchema = 'ERR ' + String(e).slice(0, 200); }

    const sig = client.createSignal('sessionsList', scope);
    const events = [];
    const sub = sig.subscribe((p) => { events.push(p); });
    await new Promise((r) => setTimeout(r, 2500));
    if (sub && sub.unsubscribe) { try { sub.unsubscribe(); } catch (e) {} }
    out.eventCount = events.length;
    const last = events[events.length - 1];
    if (last && last.itemsBySessionId) {
      out.sessionCount = Object.keys(last.itemsBySessionId).length;
      out.sessions = Object.values(last.itemsBySessionId).slice(0, 8).map((s) => ({
        id: s.sessionId || s.id || null,
        name: s.name || s.title || null,
        model: (s.model && (s.model.name || s.model.identifier)) || null,
        runState: s.runState || s.state || null,
      }));
    }
    out.ok = events.length > 0;
  } catch (e) {
    out.error = String((e && e.stack) || e).slice(0, 1500);
  }
  return JSON.stringify(out);
})()`;

  const ws = new WebSocket(page.webSocketDebuggerUrl);
  let mid = 0;
  const pending = new Map();
  const send = (method, params) => new Promise((res, rej) => {
    const id = ++mid;
    pending.set(id, { res, rej });
    ws.send(JSON.stringify({ id, method, params }));
  });
  ws.onmessage = (m) => {
    const d = JSON.parse(m.data.toString());
    if (d.id && pending.has(d.id)) {
      const { res, rej } = pending.get(d.id);
      pending.delete(d.id);
      d.error ? rej(new Error(d.error.message)) : res(d.result);
    }
  };
  const timer = setTimeout(() => { console.error('TIMEOUT'); process.exit(2); }, 30000);
  ws.onerror = () => { console.error('WS_ERROR'); process.exit(1); };
  ws.onopen = async () => {
    try {
      await send('Runtime.enable', {});
      const r = await send('Runtime.evaluate',
        { expression: EXPR, returnByValue: true, awaitPromise: true });
      if (r.exceptionDetails) {
        console.error('EXC', JSON.stringify(r.exceptionDetails).slice(0, 3000));
        process.exitCode = 1;
      } else {
        console.log(r.result.value);
      }
      ws.close();
      clearTimeout(timer);
      process.exit(process.exitCode || 0);
    } catch (e) {
      console.error('ERR', e.message);
      process.exit(1);
    }
  };
}

main().catch((e) => {
  console.error('FAIL:', e.message);
  process.exit(1);
});
