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
// v5: the grab now covers the transcript pane and its tool chips. Bionic auto-focuses
// [Run ..]/[Called ..]/[Worked for ..]/[Reasoning] chips and the message list mid-run and
// holds focus for seconds, which steals typing; those are grabbed back too (the person's
// own clicks and text selections are still never fought). Also restores the composer when
// focus falls to body because the focused node was removed mid-run (no focusin fires then).
// v6: rAF sweep backstop. The observer only sees childList mutations, so a React re-render that
// patches the wrapper's style attribute (re-showing a hidden wrapper, or remounting the card into
// a container without z-50) left the card visible for the life of a slow or denied review: that
// dark panel over the composer is the grey box-dim and the brief flash. The sweep hides any
// visibly pending needle card before paint, whichever wrapper it lives in.
// v7: also hides the inline elicitation preview Bionic pins into the transcript row below the
// user bubble while an elicitation is pending (no h2, no z-50 wrapper; sticks for the whole
// pending window). Keyed on the card's Yes button: transcript messages that merely quote the
// card phrase never contain one, so quoted text is never touched.
// Content-based on purpose: the same wrapper class is used by popper menus, so a blanket CSS rule would
// hide dropdowns; matching on the card's own title text keeps menus untouched.
//
// Fails open: if this script dies or CDP goes away, the card shows again (the old behavior). Kill switch:
//   powershell -NoProfile -Command "Get-CimInstance Win32_Process -Filter \"Name='node.exe'\" | Where-Object { $_.CommandLine -match 'hide-confirm-card' } | ForEach-Object { taskkill /PID $_.ProcessId /T /F }"
import fs from 'node:fs';
import path from 'node:path';

// Debug port: env > bionic.port in ~/.harness-remote/config.json > 9222 (same resolution as the driver).
function configBionicPort() {
  try {
    const c = JSON.parse(fs.readFileSync(path.join(process.env.USERPROFILE || '.', '.harness-remote', 'config.json'), 'utf8'));
    const p = c && c.bionic && c.bionic.port;
    return p ? Number(p) : null;
  } catch { return null; }
}
const CDP = process.env.BIONIC_CDP_URL || `http://127.0.0.1:${configBionicPort() || 9222}`;
const LOG = path.join(process.env.USERPROFILE || '.', '.harness-remote', 'hide-confirm-card.log');
function log(m) { try { fs.appendFileSync(LOG, `${new Date().toISOString()} ${m}\n`); } catch {} }

// Runs inside Bionic's renderer. Idempotent per document via a window flag.
const OBSERVER_SRC = `(() => {
  if (window.__kyleHideConfirmCard8) return;
  window.__kyleHideConfirmCard8 = true;
  const NEEDLE = 'Confirm shell command';
  const NEEDLE_RE = /confirm (potentially destructive )?shell command/i;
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
        const h = n.querySelector('h2') || (n.tagName === 'H2' ? n : null);
        if (!h || !NEEDLE_RE.test(h.textContent || '')) continue;
        let el = n;
        while (el && el.parentElement) {
          if (el.classList && el.classList.contains('z-50')) {
            const ae = document.activeElement;
            hideScrims(el);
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
  // v6 sweep: see header. Runs every frame before paint; the needle text is the safety gate,
  // popper menus and dropdowns never contain it.
  const panelFor = (h) => {
    let el = h;
    for (let i = 0; i < 6 && el && el.parentElement; i++) {
      const cls = typeof el.className === 'string' ? el.className : '';
      const role = el.getAttribute ? el.getAttribute('role') : null;
      let pos = '';
      try { pos = getComputedStyle(el).position; } catch (e) {}
      if (cls.includes('z-50') || role === 'dialog' || role === 'alertdialog') return el;
      if (i < 3 && (pos === 'fixed' || pos === 'absolute')) return el;
      el = el.parentElement;
    }
    return null;
  };
  // Bionic mounts a separate, pointer-events:none full-window scrim for the
  // elicitation. Hiding only the card leaves that scrim dimming the composer.
  // Remove only viewport-sized visual overlays while the exact confirm needle
  // is present, so unrelated menus and app surfaces are unaffected.
  const hideScrims = (card) => {
    const vw = innerWidth, vh = innerHeight;
    const cardZ = parseInt(getComputedStyle(card).zIndex, 10) || 0;
    for (const el of document.querySelectorAll('body *')) {
      if (el === card || el.contains(card) || card.contains(el)) continue;
      const cs = getComputedStyle(el);
      if ((cs.position !== 'fixed' && cs.position !== 'absolute') || cs.pointerEvents !== 'none') continue;
      const r = el.getBoundingClientRect();
      if (r.width < vw * 0.8 || r.height < vh * 0.8) continue;
      const z = parseInt(cs.zIndex, 10) || 0;
      if (z && cardZ && z < cardZ) continue;
      const visual = (cs.backgroundColor !== 'rgba(0, 0, 0, 0)' && cs.backgroundColor !== 'transparent') ||
        (cs.backdropFilter && cs.backdropFilter !== 'none') || (cs.filter && cs.filter !== 'none') || cs.opacity !== '1';
      if (visual) el.style.display = 'none';
    }
  };
  const hideYesCards = () => {
    try {
      for (const b of document.querySelectorAll('button')) {
        if (!/^(yes|approve|allow)/i.test((b.textContent || '').trim())) continue;
        let a = b.parentElement, found = null;
        for (let i = 0; i < 12 && a && a !== document.body; i++) {
          if (NEEDLE_RE.test(a.textContent || '')) { found = a; break; }
          a = a.parentElement;
        }
        if (!found) continue;
        if ((found.textContent || '').length > 3000) continue;
        const r = found.getBoundingClientRect();
        if (r.height <= 0 || r.width <= 0 || found.style.display === 'none') continue;
        hideScrims(found);
        found.style.display = 'none';
        lastHideAt = Date.now();
      }
    } catch (e) {}
  };
  const sweep = () => {
    try {
      for (const h of document.querySelectorAll('h2')) {
        if (!NEEDLE_RE.test(h.textContent || '')) continue;
        const z = panelFor(h);
        if (!z) continue;
        if (z.getBoundingClientRect().height > 0) {
          const ae = document.activeElement;
          hideScrims(z);
          z.style.display = 'none';
          lastHideAt = Date.now();
          if (ae === document.body || z.contains(ae)) { focusComposer(); requestAnimationFrame(maybeReturn); }
        }
      }
      hideYesCards();
    } catch (e) {}
    requestAnimationFrame(sweep);
  };
  requestAnimationFrame(sweep);
  // v5 grab: hand focus back when it lands somewhere the person did not point at.
  // Covers body, plain containers, and the transcript pane with its tool chips. Real
  // controls outside the transcript and the person's own clicks/selections are never
  // fought. Rate-limited loop breaker.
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
  const isChip = (el) => {
    if (!el || el.tagName !== 'BUTTON') return false;
    if (typeof el.className === 'string' && el.className.includes('overflow-visible')) return true;
    return /^(Run |Called |Worked for|Reasoning|Expand Reasoning|Collapse Reasoning)/.test((el.textContent || '').trim());
  };
  document.addEventListener('focusin', (e) => {
    try {
      const now = Date.now();
      if (now < grabCooldownUntil) return;
      const t = e.target;
      let grab = false;
      if (!t || t === document.body) grab = true;
      else if (t.closest && t.closest('[aria-label="Session messages"]')) {
        const interactive = t.closest('a, input, textarea, select, [contenteditable="true"], [role="menu"], [role="dialog"], [role="listbox"]');
        if (!interactive && (t.tagName === 'DIV' || t.tagName === 'SPAN' || isChip(t))) grab = true;
      }
      else if (t.tagName === 'DIV' || t.tagName === 'SPAN') {
        if (!t.closest('button, a, input, textarea, select, [contenteditable], [role="menu"], [role="dialog"], [role="listbox"], .z-50, [tabindex]:not([tabindex="-1"])')) grab = true;
      }
      if (!grab) return;
      if (t && now - lastPointerAt <= 500) {
        if (t === lastPointerEl || (t.contains && lastPointerEl && (t.contains(lastPointerEl) || lastPointerEl.contains(t)))) return;
      }
      if (t && t.closest && t.closest('[aria-label="Session messages"]')) {
        const sel = window.getSelection();
        if (sel && !sel.isCollapsed && sel.anchorNode && t.contains(sel.anchorNode)) return;
      }
      grabTimes = grabTimes.filter((x) => now - x < 2000);
      if (grabTimes.length >= 8) { grabCooldownUntil = now + 3000; grabTimes = []; grabLog('ratelimit'); return; }
      grabTimes.push(now);
      grabLog(t ? String(t.tagName + '.' + (typeof t.className === 'string' ? t.className.slice(0, 30) : '')).slice(0, 40) : 'body');
      focusComposer();
    } catch (e) {}
  }, true);
  // v5: focus falls to body when the focused node is removed mid-run (no focusin fires,
  // so the grab above never sees it). Restore the composer unless the person just clicked
  // away, the window is not focused, or an elicitation card is visibly pending.
  document.addEventListener('focusout', (e) => {
    try {
      if (e.relatedTarget !== null && e.relatedTarget !== document.body) return;
      if (Date.now() - lastPointerAt <= 500) return;
      if (!document.hasFocus()) return;
      const restore = () => {
        if (document.activeElement !== document.body) return;
        for (const h of document.querySelectorAll('h2')) {
          if (NEEDLE_RE.test(h.textContent || '')) {
            const z = h.closest('.z-50');
            if (z && z.style.display !== 'none') return;
          }
        }
        focusComposer();
      };
      requestAnimationFrame(restore);
      setTimeout(restore, 60);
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
