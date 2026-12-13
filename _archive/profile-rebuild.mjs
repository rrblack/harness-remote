// profile-rebuild.mjs: records what Bionic's main process is doing while it rebuilds its
// window after X (the 9-28 s stall), then prints where the time went.
//
//   node profile-rebuild.mjs
//
// 1. Turns on Node's inspector inside the RUNNING Bionic main process (no restart, no
//    file changes) via process._debugProcess, or uses one already listening on 9229.
// 2. CPU-profiles it while measure-rebuild.ps1 closes and rebuilds the window.
// 3. Prints a per-second "how busy was Bionic" timeline plus the hottest functions,
//    saves the full profile (open it in Chrome DevTools > Performance), and
// 4. Turns the inspector back OFF, so Bionic is left exactly as it was.
import http from 'http';
import fs from 'fs';
import path from 'path';
import { spawn, execFileSync } from 'child_process';
import { fileURLToPath } from 'url';

const DIR = path.dirname(fileURLToPath(import.meta.url));
const PORT = 9229;
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

const getJson = (p) => new Promise((res, rej) => {
  const req = http.get({ host: '127.0.0.1', port: PORT, path: p, timeout: 1500 }, (r) => {
    let d = ''; r.on('data', (c) => d += c);
    r.on('end', () => { try { res(JSON.parse(d)); } catch (e) { rej(e); } });
  });
  req.on('timeout', () => req.destroy(new Error('timeout')));
  req.on('error', rej);
});
async function inspectorTarget() {
  try { const t = await getJson('/json/list'); return t && t[0] ? t[0] : null; } catch { return null; }
}

function bionicMainPid() {
  const ps = "Get-CimInstance Win32_Process -Filter \"Name='Bionic.exe'\" | Where-Object { $_.CommandLine -notmatch '--type=' } | Select-Object -First 1 -ExpandProperty ProcessId";
  const out = execFileSync('pwsh.exe', ['-NoProfile', '-Command', ps], { encoding: 'utf8', windowsHide: true }).trim();
  return parseInt(out, 10) || 0;
}

// --- 1. inspector on ---
let target = await inspectorTarget();
let weEnabled = false;
if (!target) {
  const pid = bionicMainPid();
  if (!pid) { console.log('Bionic is not running. Start it, then run this again.'); process.exit(1); }
  console.log('Turning on the inspector in Bionic main process (pid ' + pid + ')...');
  try { process._debugProcess(pid); weEnabled = true; } catch (e) { console.log('  could not signal it: ' + e.message); }
  for (let i = 0; i < 30 && !target; i++) { await sleep(200); target = await inspectorTarget(); }
  if (!target) {
    console.log('\nBionic did not open an inspector. Its build probably blocks it (Electron "fuse").');
    console.log('Next step would be launching Bionic with --inspect=9229 instead.');
    process.exit(2);
  }
}
console.log('Inspector: ' + (target.title || target.url || 'ok'));

// --- CDP plumbing ---
const ws = new WebSocket(target.webSocketDebuggerUrl);
await new Promise((res, rej) => { ws.addEventListener('open', res); ws.addEventListener('error', () => rej(new Error('inspector websocket failed'))); });
let nextId = 0; const pending = new Map();
ws.addEventListener('message', (ev) => {
  const m = JSON.parse(ev.data);
  if (m.id && pending.has(m.id)) { const p = pending.get(m.id); pending.delete(m.id); m.error ? p.rej(new Error(JSON.stringify(m.error))) : p.res(m.result); }
});
const send = (method, params = {}) => new Promise((res, rej) => {
  const id = ++nextId; pending.set(id, { res, rej });
  ws.send(JSON.stringify({ id, method, params }));
  setTimeout(() => { if (pending.has(id)) { pending.delete(id); rej(new Error('timeout: ' + method)); } }, 60000);
});
const evalMain = async (expr) => {
  try { const r = await send('Runtime.evaluate', { expression: expr, includeCommandLineAPI: true, returnByValue: true }); return r.result && r.result.value; }
  catch { return undefined; }
};

async function turnInspectorOff() {
  if (!weEnabled) { console.log('\n(Inspector was already on before this script; leaving it as it was.)'); return; }
  // Closing it from inside drops our own connection, so do not wait for a reply.
  try { ws.send(JSON.stringify({ id: ++nextId, method: 'Runtime.evaluate', params: { expression: "require('inspector').close()", includeCommandLineAPI: true } })); } catch { }
  await sleep(1500);
  try { ws.close(); } catch { }
  const still = await inspectorTarget();
  console.log(still ? '\nWARNING: the inspector is still on (it goes away when Bionic restarts).' : '\nInspector turned back off; Bionic is unchanged.');
}

try {
  const before = await evalMain('JSON.stringify({uptimeMin: Math.round(process.uptime()/60), rssMB: Math.round(process.memoryUsage().rss/1048576), heapMB: Math.round(process.memoryUsage().heapUsed/1048576), handles: (process._getActiveHandles?process._getActiveHandles().length:-1), requests: (process._getActiveRequests?process._getActiveRequests().length:-1)})');
  if (before) console.log('Bionic main process: ' + before);

  // --- 2. profile while measure-rebuild runs ---
  await send('Profiler.enable');
  await send('Profiler.setSamplingInterval', { interval: 1000 });   // microseconds
  await send('Profiler.start');
  const profStart = Date.now();
  let nudgeAt = 0;

  const child = spawn('pwsh.exe', ['-NoProfile', '-File', path.join(DIR, 'measure-rebuild.ps1')], { stdio: ['ignore', 'pipe', 'inherit'], windowsHide: true });
  child.stdout.setEncoding('utf8');
  child.stdout.on('data', (d) => {
    if (!nudgeAt && d.includes('Timeline')) nudgeAt = Date.now();
    process.stdout.write(d);
  });
  await new Promise((res) => child.on('exit', res));

  const { profile } = await send('Profiler.stop');
  await send('Profiler.disable');
  const file = path.join(DIR, 'bionic-rebuild-' + new Date().toISOString().replace(/[:.]/g, '-') + '.cpuprofile');
  fs.writeFileSync(file, JSON.stringify(profile));

  // --- 3. summarize ---
  const nodes = new Map(profile.nodes.map((n) => [n.id, n]));
  const kind = (n) => {
    const f = n.callFrame; const fn = f.functionName || '(anonymous)';
    if (fn === '(idle)' || fn === '(program)' || fn === '(garbage collector)' || fn === '(root)') return fn;
    const url = (f.url || '').split(/[\\/]/).slice(-2).join('/');
    return fn + (url ? '  ' + url + ':' + (f.lineNumber + 1) : '');
  };
  const self = new Map();
  const perSec = new Map();   // second (relative to nudge) -> { busy, total, top: Map }
  const zero = (nudgeAt || profStart) * 1000;   // us epoch
  let t = profile.startTime;                    // us, profiler clock
  const clockOffset = profStart * 1000 - profile.startTime;   // approx profiler->epoch
  for (let i = 0; i < profile.samples.length; i++) {
    t += profile.timeDeltas[i];
    const n = nodes.get(profile.samples[i]); if (!n) continue;
    const k = kind(n); const dt = profile.timeDeltas[i] / 1000; // ms
    self.set(k, (self.get(k) || 0) + dt);
    const sec = Math.floor((t + clockOffset - zero) / 1e6);
    if (!perSec.has(sec)) perSec.set(sec, { busy: 0, total: 0, top: new Map() });
    const b = perSec.get(sec); b.total += dt;
    if (k !== '(idle)') { b.busy += dt; b.top.set(k, (b.top.get(k) || 0) + dt); }
  }

  console.log('\nHow busy Bionic main process was, second by second (0 = rebuild requested):');
  for (const sec of [...perSec.keys()].sort((a, b) => a - b)) {
    if (sec < -2) continue;
    const b = perSec.get(sec); const pct = b.total ? Math.round(100 * b.busy / b.total) : 0;
    const top = [...b.top.entries()].sort((x, y) => y[1] - x[1])[0];
    console.log(String(sec).padStart(4) + 's  ' + (String(pct).padStart(3) + '% busy').padEnd(10) + ' ' + '#'.repeat(Math.round(pct / 5)).padEnd(20) + '  ' + (top && pct >= 5 ? top[0] : ''));
  }
  console.log('\nTop functions by time (whole recording):');
  for (const [k, ms] of [...self.entries()].sort((a, b) => b[1] - a[1]).slice(0, 25)) {
    console.log(String(Math.round(ms)).padStart(8) + ' ms  ' + k);
  }
  console.log('\nFull profile saved: ' + file);
} finally {
  // --- 4. inspector off ---
  await turnInspectorOff();
  process.exit(0);
}
