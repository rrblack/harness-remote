# DeepSeek V4.1 Flash 1214 via Bionic + OpenCode Go

Cloud API, **not Basalt**. No weights or VRAM on this machine. Backup /
secondary provider: the official censored DeepSeek on a $10/month Go
subscription ($100 usage allowance). The uncensored build stays on the
NanoGPT chip (8789).

```
Bionic  ->  http://127.0.0.1:8792/v1  (this proxy)  ->  opencode.ai/inference/go
```

Why the proxy exists: Bionic's `external-api-models.json` cannot send
custom headers, but Go **requires** a stable `x-opencode-session` header
on every request (routing + prompt caching; missing it is a 400). The
proxy holds the Go API key, derives a stable session id from the
request's opening messages, sanitizes Bionic's message history (same
`sanitize-messages.cjs` as the other proxies), and folds Bionic
reasoning levels onto Go's effort tiers. It binds `127.0.0.1` only. Do
not expose it publicly.

## Go pricing / caps (DeepSeek V4.1 Flash 1214)

- $0.15 in / $0.60 out / $0.003 cache-read per 1M, **doubled at peak**
  (Mon–Fri 01:00–04:00 and 06:00–10:00 UTC = 10:00–13:00 and
  15:00–19:00 JST)
- Go allowance: **$20 / 5 hours, $50 / week, $100 / month**, shared
  across all Go models (Go Plus $40: $200/month)
- Effort tiers: `low | high | max` only. Bionic `off`/`low` -> `low`,
  `medium`/`high` -> `high`, `xhigh` -> `max`.

## Setup

1. Create a Go API key (OpenCode Console > API keys, workspace with a
   Go subscription).
2. `copy .env.example .env`, fill `OPENCODE_API_KEY` and a random
   `PROXY_TOKEN`.
3. Start the proxy: `start-proxy.bat` (or `node proxy.cjs`). Keep it
   running whenever you want this chip.
4. Patch Bionic's config (backs up first, idempotent):

   ```powershell
   node patch-external-api-models.cjs --dry-run   # preview
   node patch-external-api-models.cjs             # apply
   ```

   This adds `DeepSeek V4.1 Flash 1214 via OpenCode Go`
   (`chatCompletions`, `maxContextLength 229376`, `maxOutputTokens 32768`,
   `vision: true`, `reasoningLevels: off|low|medium|high|xhigh`).
   Bionic picks up `external-api-models.json` without a restart.
5. Smoke test: `node test-proxy.cjs` (health, models, 401 check, real
   cheap chat call).

## Autostart / watchdog (built, not installed)

`start-proxy-if-down.ps1` + `start-proxy-if-down-hidden.vbs` mirror the
other proxies: idempotent and hidden, with the "already running" check
pinned to this folder's `proxy.cjs`. Install with:

```powershell
powershell -ExecutionPolicy Bypass -File install-proxy-watchdog.ps1
```

## Notes

- Context capped at 229,376 like the Basalt entries so Bionic compacts
  with headroom instead of hitting the native 1M wall.
- No request/response content is logged by the proxy.
- Live proxies run from the workspace copies; this repo copy is the
  tracked source. Do not commit `.env`.
