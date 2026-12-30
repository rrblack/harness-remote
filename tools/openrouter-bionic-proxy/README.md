# DeepSeek V4.1 Flash 1214 via Bionic + OpenRouter

Cloud API, **not Basalt**. No weights or VRAM on this machine. Backup /
secondary provider only — the uncensored DeepSeek (NanoGPT/Sable, 8789)
remains the primary cloud chip for guard-free work.

```
Bionic  ->  http://127.0.0.1:8791/v1  (this proxy)  ->  openrouter.ai
```

Why the proxy exists: Bionic's `external-api-models.json` has no clean
way to hold an upstream key, so this local forwarder holds the
OpenRouter key, sanitizes Bionic's message history (same
`sanitize-messages.cjs` as the NanoGPT proxies — empty assistant shells
get `invalid_assistant_message` HTTP 400 upstream), and passes through
whatever `model` Bionic sends. It
binds `127.0.0.1` only. Do not expose it publicly.

OpenRouter has **no abliterated/uncensored models** — this is the
official censored build. The 1214 build (Dec 14 update: parallel tool
calls, faster multi-step coding/terminal tasks) is listed at $0.015 in
/ $0.06 out / $0.0003 cache-read per 1M vs NanoGPT uncensored Sable's
$0.165 / $0.66 / $0.011 — roughly 11x cheaper on input/output. The
Kimi OpenRouter chip was tried and removed (its output rate, $4.01/1M,
was pricier than NanoGPT's abliterated build). This setup is for when
NanoGPT is down, or for a cheap censored fallback.

## Setup

1. Get an OpenRouter API key at openrouter.ai.
2. `copy .env.example .env`, fill `OPENROUTER_API_KEY` and a random
   `PROXY_TOKEN`.
3. Start the proxy: `start-proxy.bat` (or `node proxy.cjs`). Keep it
   running whenever you want these chips. For autostart, see below.
4. Patch Bionic's config (backs up first, idempotent):

   ```powershell
   node patch-external-api-models.cjs --dry-run   # preview
   node patch-external-api-models.cjs             # apply
   ```

   This adds `DeepSeek V4.1 Flash 1214 via OpenRouter` (`chatCompletions`,
   `maxContextLength 229376`, `maxOutputTokens 32768`,
   `vision: true`, `reasoningLevels: off|low|medium|high|xhigh`) and
   removes any leftover OpenRouter Kimi / generic-Flash entries.
   Bionic picks up `external-api-models.json` without a restart; the new
   chip appears in New Session. No phone APK or bridge restart needed.
5. Smoke test: `node test-proxy.cjs` (health, models, 401 check, real
   cheap chat call).

## Autostart / watchdog (built, not installed)

`start-proxy-if-down.ps1` + `start-proxy-if-down-hidden.vbs` mirror the
`nanogpt-bionic-proxy` pattern: idempotent and hidden, but the
"already running" check is pinned to this folder's `proxy.cjs` so the
8789/8790 proxies never false-positive. Logs to `autostart.log`.

Install the scheduled task (logon + every 5 min):

```powershell
powershell -ExecutionPolicy Bypass -File install-proxy-watchdog.ps1
```

## Notes

- `maxOutputTokens` 32768 caps the worst-case reservation OpenRouter
  holds before running, so a big `xhigh` turn can't 402 on a small
  balance (same lesson as the NanoGPT 402s).
- Context is capped at 229,376 like the Basalt entries so Bionic
  compacts with headroom instead of hitting the native 1M wall.
- Reasoning levels map `off` -> upstream `none`; `low` is the default
  when Bionic sends none. `high`/`xhigh` burn output tokens fast.
- No request/response content is logged by the proxy.
- Live proxies run from the workspace copies
  (`workspace/openrouter-bionic-proxy/`); this repo copy is the tracked
  source. Do not commit `.env`.
