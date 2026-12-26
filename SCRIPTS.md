# Harness Remote: scripts you can run

**Every script you might run by hand lives in `scripts/`.** The RAA root holds the daemons, binaries, docs and data; you normally never run those directly.

Folder moved 2026-12-13: this project lives at `C:\Users\Kyle\Documents\AI Projects\Remote Access App` (was `Documents\Claude Projects\Remote Access App`). The Coding Harness / vibe delegate project sits next to it at `Documents\AI Projects\Coding Harness`.

## scripts/ (the runnable stuff)

### Daily drivers (usually already running; safe to run by hand)

| What | Script | Notes |
|---|---|---|
| Restart the bridge (server the phone talks to, port 8787) + guard + injector | `restart-bridge.ps1` | Scoped kill, starts fresh hidden, waits for 8787, logs to `~\.harness-remote\startup.log`. Refuses while a live vibe (claude_cli.py) session runs. Always use this instead of killing node by hand. |
| Same, hidden + logged | `restart-bridge.cmd` | Wraps `restart-bridge-logged.ps1` with no window. |
| Start the bridge with a visible console | `start-bridge.cmd` | Foreground, Ctrl+C to stop. |
| Start the bridge hidden | `start-bridge-hidden.cmd` | What the Startup shortcut runs (via `run-hidden.vbs`). |
| Start Bionic hidden with the debug port (config `bionic.port`, default 9223) | `start-bionic-hidden.ps1` | Also starts guard, window watcher, renderer warmer. Startup shortcut "Bionic (harness port)" runs this. |
| Bring the hidden Bionic window up | `bionic-show.ps1` | Desktop "Bionic" icon runs the compiled `bionic-show.exe` instead. |
| Guard/injector up-check | `start-guard-if-down.ps1` | Idempotent; called by the bridge start scripts. |

### One-offs and fixups

- `install-hidden-startup.cmd` / `.ps1` — recreates the two Startup shortcuts and removes stray Bionic startup entries (backs up old ones to `_archive`).
- `_shortcuts.ps1`, `_quit_shortcut.ps1`, `_fix_icons.ps1` — shortcut / tray icon fixups.
- `state-check.ps1` — dumps bridge/guard/Bionic state for debugging.
- `close-behavior.ps1`, `restore-window.ps1` — window behavior probes / recovery.
- `bionic-cdp-test.cmd` — quick CDP connectivity test against Bionic.
- `verify-delegate.cmd` — vibe delegate smoke test.
- `attach-apk-to-release.cmd` — attaches a built APK to the GitHub release (no gh CLI; token via git credential fill).
- `run-hidden.vbs`, `launch-bionic-hidden.vbs` — windowless launchers used by the shortcuts; not meant to be run directly.

## RAA root (do not run by hand unless debugging)

- `harness-bridge.mjs` — the bridge daemon. `bionic-driver.mjs` — the CDP driver (attach / one-shots / `--guard` / `--watch-states`). `bionic-warm.mjs` — renderer warmer. `hide-confirm-card.mjs` — hides Bionic's per-command confirm card. `trash-clicker.ps1` — clicks Bionic's native trash-confirm dialog during phone deletes (spawned by the bridge).
- Binaries: `bionic-show.exe`, `bionic-quit.exe`, `bionic-watch.exe` (desktop icons point at the first two). `harness-release.keystore` — app signing key; never move or delete.
- `delegate.mjs` — vibe session CLI (`node delegate.mjs start|wait|result ...`), details in `DELEGATE.md`. Python side: `Documents\AI Projects\Coding Harness` (`claude_cli.py`, `vibe.cmd`).
- Docs: `README.md` (public), `HANDOFF.md` (agent notes), `DELEGATE.md`, specs (`bionic-*-spec.md`, `bionic-task-spec.md`, `phase2-task-spec.md`, `bionic-app-task-spec.md`), `bionic-api-surface-1.2.6+2.json`, `demo/`.
- E2E tools (run with node from the root): `bionic-app-e2e.mjs`, `bionic-e2e.mjs`, `phase2-e2e.mjs`, `e2e-cleanup.mjs`, `bionic-compat-check.mjs`. Use the throwaway "Harness Remote E2E" project.
- `_archive/` — old backups, `.bak` files, probe tools, profiling leftovers. Nothing there is needed.

## Runtime state (outside this folder)

`C:\Users\Kyle\.harness-remote\` holds config, tokens, logs (startup.log, bridge.log, bionic-guard.log), approvals, transcripts. Moving the RAA folder does not affect it.