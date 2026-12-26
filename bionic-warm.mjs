// bionic-warm.mjs: keeps Bionic's renderer warm while its window is hidden.
//
// Why: Bionic starts with a hidden window (SW_HIDE) at boot and never paints its
// first frame. The first time the user opens the window, the full first paint
// happens live, which takes several seconds. Fix: force the first paint via CDP
// (the debug port) shortly after boot, while the window is still hidden, and re-warm
// periodically so a long-hidden window never goes cold.
//
// Display sleep fix (2026-10-25): Page.captureScreenshot on a hidden window makes
// Chromium take a brief "keep display on" wake lock. Re-warming every 2 minutes
// reset Windows' screen-off timer forever, so the monitor never slept (and the lock
// is too short to show in `powercfg /requests`). Now the warmer only captures while
// the user is actually active (input within ACTIVE_IDLE_S); once the user goes idle
// it stays quiet so the display can turn off, and resumes when they come back.
//
// Self-wake fix (2026-11-08): the capture itself shows up in GetLastInputInfo as
// "input", with a delay of up to ~2.5 min. So the warmer saw its own screenshots
// as the user being active and kept capturing all night (idle readings at night
// were exactly 120 s, the re-warm interval), and the monitor never turned off.
// Now input only counts as the user if it happened more than SELF_ECHO_MS after
// the last capture. Anything earlier could be our own echo and is ignored.
//
// Started hidden by start-bionic-hidden.ps1. Safe to run: single-instance via a
// named-pipe lock, read-only CDP calls (Page.enable, Runtime.evaluate, Page.captureScreenshot).
//
// Log:  ~/.harness-remote/bionic-warm.log

import http from 'http';
import fs from 'fs';
import os from 'os';
import path from 'path';
import net from 'net';
import { spawn } from 'child_process';

// Debug port: env > bionic.port in ~/.harness-remote/config.json > 9222 (same resolution as the driver).
function configBionicPort() {
  try {
    const c = JSON.parse(fs.readFileSync(path.join(os.homedir(), '.harness-remote', 'config.json'), 'utf8'));
    const p = c && c.bionic && c.bionic.port;
    return p ? Number(p) : null;
  } catch { return null; }
}
const PORT = Number(process.env.BIONIC_CDP_PORT) || configBionicPort() || 9222;
const REWARM_MS = 120 * 1000;      // keep-alive interval after first warm
const RETRY_MS = 2000;             // retry interval until Bionic/CDP is up
const MIN_CONTENT_BYTES = 30000;   // below this, the page hasn't painted real content
const CHECK_MS = 15 * 1000;        // how often to check whether a (re-)warm is due and allowed
const ACTIVE_IDLE_S = 30;          // only capture if mouse/keyboard input happened within this many seconds
const SELF_ECHO_MS = 240 * 1000;   // input this soon after our own capture may be the capture's echo, not the user

const stateDir = path.join(os.homedir(), '.harness-remote');
const logPath = path.join(stateDir, 'bionic-warm.log');
const pidFile = path.join(stateDir, 'bionic-warm.pid');

const log = (m) => {
  try { fs.mkdirSync(stateDir, { recursive: true }); fs.appendFileSync(logPath, new Date().toISOString() + ' ' + m + '\n'); } catch { }
};

// --- single instance ---
// A named pipe is the lock: Windows frees it the moment this process dies, however
// it dies. (The old pid-file check broke after a reboot or a hard kill: the stale
// pid could belong to some unrelated process, so the warmer exited thinking another
// copy was running and Bionic never got warmed.) The pid file is kept for info only.
const LOCK_PIPE = '\\\\.\\pipe\\harness-bionic-warm';
const lockServer = net.createServer();
const gotLock = await new Promise((res) => {
  lockServer.once('error', () => res(false));
  lockServer.listen(LOCK_PIPE, () => res(true));
});
if (!gotLock) { log('another warmer is running (pipe lock held), exiting'); process.exit(0); }
lockServer.unref();
try { fs.mkdirSync(stateDir, { recursive: true }); fs.writeFileSync(pidFile, String(process.pid)); } catch { }
process.on('exit', () => {
  try {
    if (fs.existsSync(pidFile) && fs.readFileSync(pidFile, 'utf8').trim() === String(process.pid)) fs.unlinkSync(pidFile);
  } catch { }
});

// --- user idle probe ---
// One long-lived hidden PowerShell that answers "seconds since last input"
// (GetLastInputInfo) each time we write a newline to it.
const PROBE_PS = `
Add-Type -TypeDefinition @'
using System; using System.Runtime.InteropServices;
public static class HrIdle {
  [StructLayout(LayoutKind.Sequential)] struct LII { public uint cbSize; public uint dwTime; }
  [DllImport("user32.dll")] static extern bool GetLastInputInfo(ref LII p);
  public static uint Sec() { var l = new LII(); l.cbSize = (uint)Marshal.SizeOf(l); if (!GetLastInputInfo(ref l)) return uint.MaxValue; return ((uint)Environment.TickCount - l.dwTime) / 1000; }
}
'@
while ($null -ne ($line = [Console]::In.ReadLine())) { [Console]::Out.WriteLine([HrIdle]::Sec()); [Console]::Out.Flush() }
`;

let probe = null;
let probeBuf = '';
let probeWaiter = null;

function stopProbe() {
  const p = probe; probe = null; probeBuf = '';
  if (p) { try { p.kill(); } catch { } }
  const w = probeWaiter; probeWaiter = null;
  if (w) w('');
}

function startProbe() {
  try {
    const enc = Buffer.from(PROBE_PS, 'utf16le').toString('base64');
    const p = spawn('powershell.exe', ['-NoProfile', '-NonInteractive', '-ExecutionPolicy', 'Bypass', '-EncodedCommand', enc],
      { windowsHide: true, stdio: ['pipe', 'pipe', 'ignore'] });
    p.stdout.setEncoding('utf8');
    p.stdout.on('data', (d) => {
      probeBuf += d;
      let i;
      while ((i = probeBuf.indexOf('\n')) >= 0) {
        const line = probeBuf.slice(0, i).trim();
        probeBuf = probeBuf.slice(i + 1);
        const w = probeWaiter; probeWaiter = null;
        if (w) w(line);
      }
    });
    p.stdin.on('error', () => { });
    const dead = () => { if (probe === p) stopProbe(); };
    p.on('exit', dead);
    p.on('error', dead);
    probe = p;
    log('idle probe started (pid ' + p.pid + ')');
  } catch (e) {
    log('idle probe failed to start: ' + (e && e.message));
    probe = null;
  }
}

// Seconds since the user last touched mouse/keyboard. Infinity if unknown
// (unknown counts as idle, so a broken probe can never keep the display awake).
function userIdleSeconds() {
  return new Promise((resolve) => {
    if (!probe) startProbe();
    if (!probe) { resolve(Infinity); return; }
    let done = false;
    const t = setTimeout(() => {
      if (done) return;
      done = true;
      log('idle probe timed out; restarting it');
      probeWaiter = null;
      stopProbe();
      resolve(Infinity);
    }, 10000);   // first answer includes the Add-Type compile (~1-2 s)
    probeWaiter = (line) => {
      if (done) return;
      done = true; clearTimeout(t);
      const n = parseInt(line, 10);
      resolve(Number.isFinite(n) ? n : Infinity);
    };
    try { probe.stdin.write('\n'); } catch { /* exit handler resolves */ }
  });
}
process.on('exit', () => { try { if (probe) probe.kill(); } catch { } });

const getJson = (p) => new Promise((res, rej) => {
  const req = http.get({ host: '127.0.0.1', port: PORT, path: p, timeout: 3000 }, (r) => {
    let d = '';
    r.on('data', (c) => d += c);
    r.on('end', () => { try { res(JSON.parse(d)); } catch (e) { rej(e); } });
  });
  req.on('timeout', () => req.destroy(new Error('timeout')));
  req.on('error', rej);
});

// Attach to the Bionic page target, force a paint, return the screenshot size.
function warmOnce() {
  return new Promise((resolve) => {
    let settled = false;
    const finish = (bytes, ok) => { if (!settled) { settled = true; resolve({ ok, bytes }); } };
    (async () => {
      let ws = null;
      try {
        const targets = await getJson('/json/list');
        const page = targets.find((t) => t.type === 'page');
        if (!page) { finish(0, false); return; }
        ws = new WebSocket(page.webSocketDebuggerUrl);
        let id = 0; const pending = {};
        const send = (method, params) => new Promise((res, rej) => {
          const mid = ++id;
          pending[mid] = { res, rej };
          ws.send(JSON.stringify({ id: mid, method, params: params || {} }));
          setTimeout(() => { if (pending[mid]) { delete pending[mid]; rej(new Error('cdp timeout: ' + method)); } }, 10000);
        });
        ws.addEventListener('message', (ev) => {
          try {
            const msg = JSON.parse(ev.data);
            if (msg.id && pending[msg.id]) {
              const p = pending[msg.id]; delete pending[msg.id];
              msg.error ? p.rej(new Error(JSON.stringify(msg.error))) : p.res(msg.result);
            }
          } catch { }
        });
        ws.addEventListener('error', () => finish(0, false));
        ws.addEventListener('open', async () => {
          try {
            await send('Page.enable');
            await send('Runtime.evaluate', { expression: '1', returnByValue: true });
            const shot = await send('Page.captureScreenshot', { format: 'png' });
            const bytes = Buffer.from(shot.data || '', 'base64').length;
            finish(bytes, true);
          } catch { finish(0, false); }
          finally { try { ws.close(); } catch { } }
        });
        setTimeout(() => finish(0, false), 15000);
      } catch { finish(0, false); }
    })();
  });
}

log('bionic-warm starting (pid ' + process.pid + ')');
const sleep = (ms) => new Promise((res) => setTimeout(res, ms));
let everWarmed = false;
let nextWarmAt = 0;
let paused = false;
let lastCaptureAt = 0;             // when we last asked Chromium for a screenshot
while (true) {
  if (Date.now() >= nextWarmAt) {
    const idle = await userIdleSeconds();
    // When the last "input" happened. If that is within SELF_ECHO_MS of our own last
    // capture it may be the capture's echo, so it does not prove the user is here.
    const lastInputAt = idle === Infinity ? 0 : Date.now() - idle * 1000;
    const echo = lastCaptureAt > 0 && lastInputAt <= lastCaptureAt + SELF_ECHO_MS;
    if (idle >= ACTIVE_IDLE_S || echo) {
      // User is away (or we cannot tell them apart from our own echo): capturing now
      // would reset the screen-off timer. Stay quiet.
      if (!paused) {
        log('user idle (' + (idle === Infinity ? 'unknown' : idle + ' s') + (echo && idle < ACTIVE_IDLE_S ? ', input is within ' + (SELF_ECHO_MS / 1000) + ' s of our last capture' : '') + ') -> pausing warm so the display can sleep');
        paused = true;
      }
    } else {
      if (paused) { log('user active again -> resuming warm'); paused = false; }
      const r = await warmOnce();
      if (r.ok) lastCaptureAt = Date.now(); // a screenshot was taken: its echo may follow
      if (r.ok && r.bytes >= MIN_CONTENT_BYTES) {
        log('warmed: ' + r.bytes + ' bytes' + (everWarmed ? '' : '  (FIRST PAINT)'));
        everWarmed = true;
        nextWarmAt = Date.now() + REWARM_MS;
      } else {
        if (everWarmed) log('re-warm weak (' + r.bytes + ' bytes), retrying in 30s');
        nextWarmAt = Date.now() + (everWarmed ? 30000 : RETRY_MS);
      }
    }
  }
  await sleep(everWarmed ? CHECK_MS : RETRY_MS);
}
