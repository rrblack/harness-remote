# HANDOFF: Harness Remote Guard (Bionic permission system)

Read this first. The previous opus session (a90e19445342) is bloated (340+ messages) and drops turns mid-work. Do NOT reuse it. Start fresh, work in small steps, always end a turn with a short text summary.

## Kyle's standing rules
- Never em dashes in any writing/code/comments. Terse, blunt.
- He is not on call 24/7: no prompts for routine work. Agent reviewer decides sensitive stuff.
- Implementation work goes to opus 5.5 (high effort) via delegate.mjs. Do NOT over-specify architecture; give requirements, let opus compare options.
- Versioning: bridge-only change -> bump VERSION one step (currently 1.5.3) in harness-bridge.mjs (prod + repo bridge/), commit, tag, push, GitHub release (APK unchanged), restart bridge. Rebuild APK ONLY when android/ code changes.
- Clean up ALL test debris (%TEMP% scripts, junk files) when done.
- Never commit secrets. Keystore + anthropic_key.txt stay out of git.
- Do NOT kill Bionic. Bridge/guard restarts OK.
- Push to rrblack/harness-remote (origin, main) and rrblack/vibe (upstream).

## Current state (verified, shipped as v1.5.3)
- PRODUCTION (CRLF, not a repo): C:\Users\Kyle\Documents\AI Projects\Remote Access App\
  - bionic-driver.mjs (guard + phone driver, ~161 KB), harness-bridge.mjs (bridge, VERSION const line 17), delegate.mjs, DELEGATE.md, scripts/start-bridge-hidden.ps1, scripts/start-bionic-hidden.ps1 (also starts guard)
- REPO (LF): C:\Users\Kyle\Downloads\harness-remote (bridge/ mirror, android/ app v1.5.0 build versionCode 23). HEAD 422db64 = tag v1.5.3.
- RUNTIME: %USERPROFILE%\.harness-remote\ (config.json port 8787 + token, sessions.json, bionic-guard.log, approvals.json, transcripts/). Bridge on 8787 (hidden), guard = single node --guard instance with PID lock, Bionic CDP on 9222, LM Studio API on 1234 (qwen/qwen3.8-27b loaded), Bionic API 54056.
- Delegation: cd to prod folder; node delegate.mjs start --cwd <dir> --prompt-file <f> --model opus --effort high --title <t>; wait <id> (0 done|3 running|4 killed|5 waiting|1 error); result <id>; send <id> --prompt-file <f>. Live pane: http://127.0.0.1:8787 (open in Bionic in-app browser). GitHub token: printf "protocol=https\nhost=github.com\n\n" | git credential fill, grep password. NEVER echo it.

## Guard decision matrix (as shipped)
- Read-only/normal (cd, ls, grep, cat, git, builds) -> run instantly
- Destructive in SAFE ZONES (C:\Users\Kyle\.lmstudio\scratchpads\*, %TEMP%, .lmstudio\apps\bionic\projects\*, C:\Users\Kyle\Documents\Claude Projects\*, C:\Users\Kyle\Documents\AI Projects\*, C:\Users\Kyle\Downloads\harness-remote) -> instant allow. Pattern globs (*.log, hr_*.mjs) count as files inside; bare rm -rf * still reviews.
- OWN-REPO SHIPPING (github.com/rrblack: push incl force, tags, releases, assets) -> normal
- VERIFIED BRIDGE RESTART (kill of port 8787 owner / harness-bridge cmdline / live listener PID + relaunch via scripts/start-bridge-hidden.ps1/scripts/start-bridge.cmd/scripts/run-hidden.vbs) -> normal
- CATASTROPHIC (disk wipe tools, protected roots) -> instant deny
- Whole-repo delete (gh repo delete, DELETE /repos/o/r, any owner) -> reviewer
- RISKY + SENSITIVE DESTRUCTIVE (.lmstudio internals, system dirs, unresolved/wrapped targets) -> REVIEWER
- Reviewer: local LM Studio qwen/qwen3.8-27b, reasoning_effort "none", 20 s hard cap incl retry, timeout = deny "reviewer timeout". Reviews take 0.6-0.9 s when LM Studio idle; up to 20 s while Bionic generates in a chat (single model contention).
- Driver (phone, no guard): same matrix, fallback = ask phone with Allow always. Guard up: driver defers, fresh probe at question time (4 tries over ~3 s).
- Chat notes: short human lines. Instant allow posts nothing. "Reviewing: <essence>". "Allowed/Blocked: <essence> (<reason cut to 90 chars>)". Paths collapse to folder labels. Full detail in bionic-guard.log.

## NEW TASK (from Kyle, 2026-10-20) - the current priority
Kyle saw: "Allowed: download and run a script from api.github.com (The command publishes a new release and uploads a build artifact to GitHub, which is a...)"
Two problems:
1. NOTE TRUNCATION: the reason is cut at 90 chars and the chat shows no way to expand or read the full text. Fix: full reason must be readable in the chat (app + desktop). Either include the full reason (UI already has tap-to-expand for long messages; check how Bionic renders the elicitation answer freeFormDocument) or make the note expandable. Also fix misleading labels: that command was a release POST, not "download and run a script" (the curl|node pipe tripped the download-run pattern). Label should name what it actually does with the exact target.
2. FUZZY APPROVAL RISK (Kyle's words: "fact a typo was approved was scary. What if you had a typo to push to a completely different repo? And it got approved."): the reviewer ALLOWED a GitHub write on a fuzzy "looks like publishing" judgment, mislabeled. Requirement: exact-target determinism.
   - Only exact github.com/rrblack targets are ever approvable for shipping (verify the existing rule truly requires owner rrblack AND repo exists under it).
   - ANY GitHub/network write to a target that is NOT exactly rrblack (typo'd owner, different repo owner, different host, uploads.github.com with non-rrblack path) must be DENIED BY RULE before the model sees it. No reviewer "allow" may ever reach a non-allowlisted target.
   - Reviewer prompt hardening: it must verify the exact target, not vibe-check. Its allow verdict should be scoped to allowlisted targets only.
   - Test matrix must include: push to rrblackk (typo), push to otherowner/repo, release POST to otherowner, uploads URL with non-rrblack path -> all deterministic DENY; rrblack variants -> allow.
Deliverables: requirements above, prod + repo mirror, restart guard, tests, report exact note strings for each case (allowed full reason, denied, timeout, non-allowlisted target). Keep thinking short, end every turn with a summary.

## Shell environment (IMPORTANT)
- VIBE/OPUS SESSIONS run CMD.EXE (Windows command shell), NOT bash. Valid: dir, where, cd /d, &&, & (runs both, ignores first result), %VAR%, findstr, type, del, copy. Paths: Windows backslashes or forward slashes. Verify with 'echo %PATH%'.
- BIONIC CHAT shell (Bionic's own run_shell) is Git Bash. Valid: ls, cat, grep -n, sed, rm, mv, node, git -C <path> <cmd>. cmd-isms (dir, findstr, cd /d) do NOT work there.
- Two different shells, two different syntaxes. Do not mix.
- PowerShell: write a .ps1 file, then powershell -NoProfile -ExecutionPolicy Bypass -File <file> (inline -Command mangles $vars in Bionic chat).
- A command with exit 1 + empty output = wrong form or environment issue. Do not repeat it. Simplify and read the real error.
- GIT IS KILLED in vibe session process trees by AppControl (C:\Program Files\AppControl, kernel driver + service; whoami too). It works in the Bionic chat shell. Rule: VIBE SESSIONS NEVER RUN GIT. Editing + node tests are enough; Bionic handles commit/tag/push/release. Do not try to bypass AppControl.
- One opus session per task. Never nest delegate sessions that edit the same files.

## Gotchas
- Bionic shell mangles inline PowerShell $vars -> write .ps1 files, run with -File (scratchpad OK)
- Git Bash mangles /PID-style flags -> PowerShell or cmd //c
- Reviewer contention: while Bionic generates in a chat, LM Studio is busy; reviews can hit the 20 s cap
- "Bionic did not take the answer (answered elsewhere?)" log lines are a harmless guard/Bionic race
- Scratchpad (safe zone): C:\Users\Kyle\.lmstudio\scratchpads\0o
- Bionic DOM is unknown/changes with updates: any CDP injection must no-op gracefully, never break Bionic
- App approve-card history: old phone driver processes (pre-07:46 code) were the source; clean since bridge restart
- APK: android/app/build/outputs/apk/release/app-release.apk (v1.5.0 build, reused in releases v1.5.0-v1.5.3). Release asset name: HarnessRemote-<ver>-release.apk. Releases via GitHub API (no gh CLI).
