# DeepSeek V4.1 Flash 1214 Uncensored Thinking via Bionic + NanoGPT

Cloud API, **not Basalt**. No weights or VRAM on this machine.

```
Bionic  ->  http://127.0.0.1:8789/v1  (this proxy)  ->  api.nano-gpt.com  ->  Sable
```

Why the proxy exists: Bionic's `external-api-models.json` has no header /
provider field, so it can't pin NanoGPT to Sable. The proxy does the pin
(`provider.only: ["sable"], allow_fallbacks: false`, retrying with
`X-Provider: sable` if a subscription key rejects the object form), holds
your NanoGPT key, and translates Bionic `reasoningLevels` `off` -> upstream
`none`. It binds `127.0.0.1` only. Do not expose it publicly.

## Live provider data (discovery, 2026-12-28)

| Provider | Quant | Price in/out/cache-read | TTFT | Throughput | Uptime | Max out |
|---|---|---|---|---|---|---|
| **Sable** | native | $0.165 / $0.66 / $0.011 | 3,027 ms | 151.7 tok/s | 99.98% | 256K |
| Heabsy | FP8 | $0.315 / $1.04 / $0.0095 | 4,772 ms | 150.9 tok/s | 97.65% | 65K |

Sable claims ZDR (no log/store/train, US servers, shared prompt cache
discarded within hours to a day). That is Sable's claim, not independently
attested, and it is not Bionic's ZDR policy.

## Setup

1. Get a NanoGPT API key at nano-gpt.com.
2. `copy .env.example .env`, fill `NANOGPT_API_KEY` and a random `PROXY_TOKEN`.
3. Start the proxy: `start-proxy.bat` (or `node proxy.cjs`). Keep it running
   whenever you want the Bionic chip. For autostart, add a Task Scheduler
   logon task running `start-proxy.bat` in this folder.
4. Patch Bionic's config (backs up first, idempotent):

   ```powershell
   node patch-external-api-models.cjs --dry-run   # preview
   node patch-external-api-models.cjs             # apply
   ```

   This adds `DeepSeek V4.1 Flash 1214 Uncensored Thinking via NanoGPT`
   (`chatCompletions`, `maxContextLength 229376`, `maxOutputTokens 32768`,
   `vision: true`, `reasoningLevels: off|low|medium|high|xhigh`).
   Bionic picks up `external-api-models.json` without a restart; the new
   chip appears in New Session.
5. Smoke test: `node test-proxy.cjs` (health, models, 401 check, real chat).

## Autostart / watchdog (built, not installed)

`start-proxy-if-down.ps1` + `start-proxy-if-down-hidden.vbs` mirror the
`guard/start-guard-if-down.*` pattern: idempotent (exits if a `node.exe`
running `proxy.cjs` already exists), hidden, logs to `autostart.log`.
Proven 2026-12-28: no-op when up; kill -> VBS -> resurrected (pid 54332).

Install the scheduled task (logon + every 5 min, like
HarnessGuardWatchdog):

```powershell
powershell -ExecutionPolicy Bypass -File install-proxy-watchdog.ps1
```

## GitHub

Not committed yet, deliberately. The right home would be
`rrblack/harness-remote` (Remote Access App), not `rrblack/vibe`
(Coding Harness = Claude delegate). The Documents clone of harness-remote
is behind origin and has uncommitted work from other sessions, so pushing
from it would risk clobbering that. When the tree settles: fresh clone /
worktree at origin/main, add this folder as `tools/nanogpt-bionic-proxy/`
with a `.gitignore` excluding `.env`, `*.log`, `*.pid`, commit only that.

## Notes

- Reasoning on by default upstream. In Bionic pick `off` for fast chat
  (maps to `none`) or `low` for light thinking; `high`/`xhigh` will burn
  output tokens and latency fast.
- Context is capped at 229,376 like the Basalt entries so Bionic compacts
  with headroom instead of hitting the native 1,048,576 wall.
- Basalt local models are untouched and still the right default for
  everyday work. This chip is for when you want the 552B uncensored model.
- Empty-assistant sanitizer (`sanitize-messages.cjs`): Bionic emits
  thinking-only / tool-only turns as assistant shells with no content,
  no `tool_calls`, and no reasoning. Strict APIs reject the whole history
  with `invalid_assistant_message` (HTTP 400, `retryable: false`) -- and
  forks inherit the bad entries. The proxy drops those shells (plus
  orphaned tool results) and normalizes string `reasoning` to
  `reasoning_content` before forwarding. Unit tests:
  `node test-sanitize.cjs`; live bad-history test: `node test-bad-history.cjs`.
  Verified 2026-12-27: bad history returned 200 `sanitized-ok`, 3 messages dropped.
- The Android app does **not** use Bionic or this localhost proxy. It
  needs its own server-side backend (age gate + hard-category filter +
  per-user auth). See the setup notes from the sex-app discussion.
- No request/response content is logged by the proxy.
