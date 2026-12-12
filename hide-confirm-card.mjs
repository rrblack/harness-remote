// hide-confirm-card.mjs - suppress Bionic's per-command "Confirm shell command" card, visually only.
//
// Why: in manualReview shell mode Bionic raises an elicitation for every command and renders a confirm
// card above the composer. It lives ~20-35 ms (the guard answers faster than a click) but it still flashes,
// and mounting it expands the composer container by ~245 px, which is what makes the bottom of the window
// bounce while commands run. Gating itself happens at the RPC layer (guard/driver answer the elicitation),
// so hiding the card changes nothing about who decides; commands stay gated exactly as before.
//
// How: attach to Bionic's CDP endpoint, register an observer that runs in every new document
// (Page.addScriptToEvaluateOnNewDocument, so it survives renderer reloads) and hide, by content, any added
// node whose h2 reads "Confirm shell command": walk up to the nearest .z-50 wrapper and set display:none.
// Content-based on purpose: the same wrapper class is used by popper menus, so a blanket CSS rule would
// hide dropdowns; matching on the card's own title text keeps menus untouched.
//
// Fails open: if this script dies or CDP goes away, the card shows again (the old behavior). Kill switch:
//   powershell -NoProfile -Command "Get-CimInstance Win32_Process -Filter \"Name='node.exe'\" | Where-Object { $_.CommandLine -match 'hide-confirm-card' } | ForEach-Object { taskkill /PID $_.ProcessId /T /F }"
import fs from 'node:fs';
import path from 'node:path';

const CDP = process.env.BIONIC_CDP_URL || 'http://127.0.0.1:9222';
const LOG = path.join(process.env.USERPROFILE || '.', '.harness-remote', 'hide-confirm-card.log');
function log(m) { try { fs.appendFileSync(LOG, `${new Date().toISOString()} ${m}\n`); } catch {} }

// Runs inside Bionic's renderer. Idempotent per document via a window flag.
const OBSERVER_SRC = `(() => {
  if (window.__kyleHideConfirmCard) return;
  window.__kyleHideConfirmCard = true;
  const NEEDLE = 'Confirm shell command';
  const mo = new MutationObserver((muts) => {
    for (const m of muts) for (const n of m.addedNodes) {
      try {
        if (n.nodeType !== 1 || !n.querySelector) continue;
        const h = n.querySelector('h2');
        if (!h || !(h.textContent || '').includes(NEEDLE)) continue;
        let el = n;
        while (el && el.parentElement) {
          if (el.classList && el.classList.contains('z-50')) { el.style.display = 'none'; break; }
          el = el.parentElement;
        }
      } catch (e) {}
    }
  });
  mo.observe(document.documentElement, { childList: true, subtree: true });
})();`;

async function json(url) {
  const res = await fetch(url);
  return res.json();
}

function connect(wsUrl) {
  return new Promise((resolve, reject) => {
    const ws = new WebSocket(wsUrl);
    let id = 0;
    const pending = new Map();
    const send = (method, params) => new Promise((res2, rej) => {
      const mid = ++id;
      pending.set(mid, { res: res2, rej });
      ws.send(JSON.stringify({ id: mid, method, params: params || {} }));
    });
    ws.onmessage = (ev) => {
      let msg;
      try { msg = JSON.parse(ev.data); } catch { return; }
      if (msg.id && pending.has(msg.id)) {
        const p = pending.get(msg.id);
        pending.delete(msg.id);
        if (msg.error) p.rej(new Error(JSON.stringify(msg.error))); else p.res(msg.result);
      }
    };
    ws.onerror = () => reject(new Error('ws error'));
    ws.onclose = () => { for (const [, p] of pending) p.rej(new Error('ws closed')); pending.clear(); };
    ws.onopen = async () => {
      try {
        await send('Page.addScriptToEvaluateOnNewDocument', { source: OBSERVER_SRC });
        await send('Runtime.enable');
        await send('Runtime.evaluate', { expression: OBSERVER_SRC, returnByValue: true });
        resolve({ ws, send });
      } catch (e) { reject(e); }
    };
  });
}

let backoff = 1000;
for (;;) {
  try {
    const targets = await json(`${CDP}/json`);
    const pages = (targets || []).filter((t) => t.type === 'page');
    if (!pages.length) throw new Error('no page target');
    const page = pages.find((t) => (t.url || '').includes('index.html')) || pages[0];
    const conn = await connect(page.webSocketDebuggerUrl);
    backoff = 1000;
    log(`attached to ${page.webSocketDebuggerUrl}`);
    // Hold the connection open; if it drops (Bionic restart, renderer reload), loop and re-register.
    await new Promise((resolve) => {
      conn.ws.onclose = resolve;
      conn.ws.onerror = resolve;
    });
    log('connection lost, retrying');
  } catch (e) {
    log(`retry in ${backoff}ms: ${String(e.message || e).slice(0, 120)}`);
  }
  await new Promise((r) => setTimeout(r, backoff));
  backoff = Math.min(backoff * 2, 15000);
}
