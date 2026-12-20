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
// node whose h2 reads "Confirm shell command": walk up to the nearest .z-50 wrapper and set display:none,
// then hand focus back to the composer (Bionic focuses the card button on mount; hiding it would
// otherwise blur to body and interrupt typing).
// v4: also grabs focus back when it lands somewhere harmless without user input
// (body, the transcript pane): Kyle typing is the priority, his own clicks are never fought.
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
  if (window.__kyleHideConfirmCard4) return;
  window.__kyleHideConfirmCard4 = true;
  const NEEDLE = 'Confirm shell command';
  let lastHideAt = 0;
  let lastComposer = null;
  const usable = (el) => {
    if (!el || !document.contains(el)) return false;
    const cs = getComputedStyle(el);
    return cs.visibility !== 'hidden' && cs.display !== 'none' && !el.closest('[inert]');
  };
  // The visible-looking first match is not enough: stacked/inactive panes keep offsetParent.
  // Prefer the composer the person was last in; else the largest genuinely usable one.
  const composer = () => {
    if (usable(lastComposer)) return lastComposer;
    let best = null, bestArea = 0;
    for (const el of document.querySelectorAll('div.ProseMirror[contenteditable="true"]')) {
      const cs = getComputedStyle(el);
      if (cs.visibility === 'hidden' || cs.display === 'none' || el.closest('[inert]')) continue;
      const r = el.getBoundingClientRect();
      if (r.width < 40 || r.height < 20) continue;
      const a = r.width * r.height;
      if (a > bestArea) { best = el; bestArea = a; }
    }
    if (best) lastComposer = best;
    return best;
  };
  const focusComposer = () => { const c = composer(); if (c) { try { c.focus({ preventScroll: true }); } catch (e) {} } };
  const inDyingCard = (el) => { const z = el && el.closest ? el.closest('.z-50') : null; return !!(z && z.style.display === 'none'); };
  const needsReturn = () => { const ae = document.activeElement; return ae === document.body || inDyingCard(ae); };
  const maybeReturn = () => { if (Date.now() - lastHideAt <= 250 && needsReturn()) focusComposer(); };
  document.addEventListener('focusin', (e) => {
    const t = e.target;
    if (t && t.classList && t.classList.contains('ProseMirror')) lastComposer = t;
  }, true);
  document.addEventListener('focusout', (e) => {
    const t = e.target;
    const wasComposer = !!(t && t.classList && t.classList.contains('ProseMirror'));
    if (wasComposer || inDyingCard(t) || inDyingCard(e.relatedTarget) || e.relatedTarget === null) {
      requestAnimationFrame(maybeReturn);
      setTimeout(maybeReturn, 60);
    }
  }, true);
  const mo = new MutationObserver((muts) => {
    for (const m of muts) for (const n of m.addedNodes) {
      try {
        if (n.nodeType !== 1 || !n.querySelector) continue;
        const h = n.querySelector('h2');
        if (!h || !(h.textContent || '').includes(NEEDLE)) continue;
        let el = n;
        while (el && el.parentElement) {
          if (el.classList && el.classList.contains('z-50')) {
            const ae = document.activeElement;
            el.style.display = 'none';
            lastHideAt = Date.now();
            if (ae === document.body || el.contains(ae)) { focusComposer(); requestAnimationFrame(maybeReturn); }
            break;
          }
          el = el.parentElement;
        }
      } catch (e) {}
    }
  });
  mo.observe(document.documentElement, { childList: true, subtree: true });
  // v4 grab: hand focus back when it lands somewhere harmless without user input.
  // Harmless = body or a plain container (the transcript pane). Real controls
  // (buttons, inputs, links, menus, dialogs, cards) are left alone. Clicks set
  // lastPointerAt/lastPointerEl and are never fought. Rate-limited loop breaker.
  let lastPointerAt = 0;
  let lastPointerEl = null;
  let grabTimes = [];
  let grabCooldownUntil = 0;
  document.addEventListener('pointerdown', (e) => { lastPointerAt = Date.now(); lastPointerEl = e.target; }, true);
  const grabLog = (from) => {
    try {
      if (!window.__kyleFocusRec || !window.__kyleFocusRec.events) return;
      const x = new Date();
      const p = (n, w) => String(n).padStart(w || 2, '0');
      window.__kyleFocusRec.events.push({ t: p(x.getHours()) + ':' + p(x.getMinutes()) + ':' + p(x.getSeconds()) + '.' + p(x.getMilliseconds(), 3), dir: 'grab', from: from });
    } catch (e2) {}
  };
  document.addEventListener('focusin', (e) => {
    try {
      const now = Date.now();
      if (now < grabCooldownUntil) return;
      const t = e.target;
      let harmless = false;
      if (!t || t === document.body) harmless = true;
      else if (t.tagName === 'DIV' || t.tagName === 'SPAN') {
        if (!t.closest('button, a, input, textarea, select, [contenteditable], [role="menu"], [role="dialog"], [role="listbox"], .z-50, [tabindex]:not([tabindex="-1"])')) harmless = true;
      }
      if (!harmless) return;
      if (t && now - lastPointerAt <= 500) {
        if (t === lastPointerEl || (t.contains && lastPointerEl && (t.contains(lastPointerEl) || lastPointerEl.contains(t)))) return;
      }
      grabTimes = grabTimes.filter((x) => now - x < 2000);
      if (grabTimes.length >= 6) { grabCooldownUntil = now + 3000; grabTimes = []; grabLog('ratelimit'); return; }
      grabTimes.push(now);
      grabLog(t ? String(t.tagName + '.' + (typeof t.className === 'string' ? t.className.slice(0, 30) : '')).slice(0, 40) : 'body');
      focusComposer();
    } catch (e) {}
  }, true);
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
