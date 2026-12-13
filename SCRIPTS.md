# Harness Remote: scripts you can run

Folder moved 2026-12-13: this project now lives at `C:\Users\Kyle\Documents\AI Projects\Remote Access App` (was `Documents\Claude Projects\Remote Access App`). The Coding Harness / vibe delegate project moved next to it: `Documents\AI Projects\Coding Harness`. Shortcuts (Startup: "Harness Bridge", "Bionic (harness port)"; Desktop: "Bionic", "Bionic Quit") all point at the new location.

Everything below runs from this folder. Daemons are normally left alone; the rest are safe to run by hand.

## Daily drivers (usually already running)

| What | How | Notes |
|---|---|---|
| Bridge (the server the phone talks to, port 8787) | `restart-bridge.ps1` | Stops bridge + drivers, starts fresh hidden, restarts the guard, waits for 8787, logs to `~\.harness-remote\startup.log`. Refuses while a live vibe (claude_cli.py) session runs. Always use this instead of killing node by hand. |
| Bridge, visible console | `start-bridge.cmd` | Foreground window, Ctrl+C to stop. `start-bridge-hidden.cmd` / `start-bridge-hidden.ps1` = same without a window. |
| Bionic with the debug port (hidden) | `start-bionic-hidden.ps1` | Quits nothing; starts Bionic hidden with `--remote-debugging-port=9222`, plus guard, window watcher, renderer warmer. This is what the Startup shortcut runs. |
| Bring the Bionic window up | Desktop "Bionic" icon (`bionic-show.exe`, source `bionic-show.ps1`/`.cs`) | Un-hides the window the hidden launcher started. |
| Quit Bionic cleanly | Desktop "Bionic Quit" icon (`bionic-quit.exe`) | Graceful quit the restart scripts use. |
| Guard up-check | `start-guard-if-down.ps1` | Idempotent: starts `bionic-driver.mjs --guard` and `hide-confirm-card.mjs` only if not already running. Called by the bridge start scripts. |

## Support daemons (started automatically, listed so you recognize them)

- `bionic-driver.mjs` — the CDP driver. Modes: attach (live chat), one-shots (`--list`, `--delete-project`, `--rename`, `--move`, `--side-chat`, `--set-effort`, `--set-shell-mode`, probes...), `--guard`, `--watch-states`. Do not run by hand unless debugging.
- `bionic-watch.exe` — window watcher (keeps the hidden Bionic window hidden unless asked).
- `bionic-warm.mjs` — renderer warmer (keeps Bionic's renderer hot).
- `hide-confirm-card.mjs` — hides Bionic's per-command confirm card.
- `trash-clicker.ps1` — clicks Bionic's native "Move to Trash?" confirm dialog during phone-initiated project deletes. Started by the bridge, not by hand.

## Vibe / Claude delegation

- `delegate.mjs` — the vibe session CLI (`node delegate.mjs start|wait|result ...`). Details in `DELEGATE.md`. The python side lives in `Documents\AI Projects\Coding Harness` (`claude_cli.py`, wrapper `vibe.cmd`).
- `verify-delegate.cmd` — checks the delegate wiring end to end.

## One-offs / dev tools

- `install-hidden-startup.cmd` / `.ps1` — recreates the two Startup shortcuts (hidden launchers) and removes stray Bionic startup entries. Backs up old shortcuts into `_archive`.
- `_shortcuts.ps1`, `_quit_shortcut.ps1`, `_fix_icons.ps1` — shortcut/tray icon fixups.
- `state-check.ps1` — dumps bridge/guard/Bionic state for debugging.
- `close-behavior.ps1` — window close-behavior probe.
- `restore-window.ps1` — restores a Bionic window that went missing.
- `bionic-compat-check.mjs` — checks this Bionic build against the driver's expectations.
- `bionic-cdp-test.cmd`, `bionic-app-e2e.mjs`, `bionic-e2e.mjs`, `phase2-e2e.mjs`, `e2e-cleanup.mjs` — E2E test harnesses (use the throwaway "Harness Remote E2E" project).
- `attach-apk-to-release.cmd` — attaches a built APK to the GitHub release (no gh CLI; token via git credential fill).
- `harness-release.keystore` — the app's signing key. Never move or delete.

## Docs and data

- `README.md` — the public project README.
- `HANDOFF.md` — agent handoff notes (guard decision matrix, conventions).
- `DELEGATE.md` — how vibe delegation works.
- `bionic-api-surface-1.2.6+2.json` — captured RPC surface of the current Bionic build.
- `bionic-*-spec.md`, `bionic-task-spec.md`, `bionic-cdp-driver-spec.md` — design specs.
- `demo/`, `demo-brief.txt` — demo material.
- `_archive/` — old backups, `.bak` files, probe tools, profiling leftovers. Nothing there is needed to run anything.

## Runtime state (outside this folder)

`C:\Users\Kyle\.harness-remote\` holds config, tokens, logs (startup.log, bridge.log, bionic-guard.log), approvals, transcripts. Moving this folder does not affect it.