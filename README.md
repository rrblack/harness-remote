# Harness Remote

> **Local location (2026-12-13):** this folder lives at `C:\Users\Kyle\Documents\AI Projects\Remote Access App`. See [SCRIPTS.md](SCRIPTS.md) for exactly which scripts exist and what they do.

Control your agent harnesses (OpenCode, Crush, Goose, Aider, Qwen Code, Cline, Kilo, OpenHands, Pi, or any CLI harness you define) from an Android phone, running against **your own local and open-weight models** in LM Studio, Ollama, Basalt or any OpenAI-compatible server, or your own Bionic desktop app. No cloud relay, no account: your phone talks straight to your computer over your LAN or Tailscale.

```
 Android phone                          Your computer
┌──────────────────┐   WebSocket      ┌───────────────────────────────┐
│ Harness Remote   │◄────────────────►│ harness-bridge.mjs (Node)     │
│  • sessions      │  token auth      │   spawns harness CLIs ──────► │ pi / opencode / crush / goose
│  • live output   │  LAN/Tailscale   │   streams stdout/stderr       │ aider / qwen / cline / kilo / …
│  • approvals     │                  │   drives LM Studio Bionic     │        │
└──────────────────┘                  └───────────────────────────────┘        ▼
                                                                          Ollama :11434 / LM Studio :1234
```

## Why this exists

As of October 2026, the closest existing options each miss one or more of *Android*, *any harness*, *local models* or *no third-party relay*:

| App | Harnesses | Android | Relay | Notes |
|---|---|---|---|---|
| OpenCode Android clients | OpenCode only | yes | direct to `opencode serve` | Good if you only use OpenCode |
| PhoneCMD | many CLIs | yes | direct | closed source |
| AgentsRoom / CodeAgent Mobile | many CLIs | yes | vendor relay | commercial |
| LM Studio Bionic | its own agent | no (desktop only) | n/a | Harness Remote drives it from the phone |

Harness Remote is a small open option: one dependency-free Node script on the computer and a native Kotlin/Compose app on the phone.

## Quick start

### 1. Computer (Windows, macOS or Linux)

Requires Node.js 18+ and at least one harness on your `PATH`.

- **Windows:** double-click `scripts/start-bridge.cmd`, or run `node harness-bridge.mjs` in the folder that contains it.
- **macOS / Linux:** `node harness-bridge.mjs`

Leave the window open while you use the app. It prints the pairing code:

```
Harness Bridge 1.2.0 listening on http://0.0.0.0:8787
Harnesses:
  ✓ Pi
  ✗ OpenCode  (opencode was not found on PATH)
Reachable at:
  http://192.168.1.20:8787  (wlan0)
  http://100.88.12.4:8787   (tailscale0, Tailscale)

Pairing code: 482913   (valid 10 minutes, one use)
```

### 2. Phone

Install the APK (from the GitHub **Releases** page, or build it, see below). Then:

1. Tap **Add computer**, enter the computer's address and the 6-digit code.
2. **New session** opens on the Bionic harness by default: pick a project, then optionally a model and effort. Other harnesses pick a model (live lists from LM Studio, Ollama and every OpenAI-compatible server in `providers`) and a project folder; if LM Studio's server is off, the app offers to start it.
3. Type a message. Output streams in. When the harness asks something, the session shows **Needs input** with quick-reply keys.

Leaving the app keeps the connection in a foreground service; you get notified when a turn finishes or a harness waits for you.

## Building the APK

```bash
cd android
./gradlew assembleDebug          # JDK 21 + Android SDK (ANDROID_HOME or local.properties)
adb install app/build/outputs/apk/debug/app-debug.apk
```

Or open the `android` folder in Android Studio and press Run.

Release build (minified, signed with the real release key):

```bash
cd android
JAVA_HOME=<a JDK 21> ./gradlew assembleRelease
adb install app/build/outputs/apk/release/app-release.apk
```

Use JDK 21: Android Studio's bundled JBR is now Java 25 and breaks the Kotlin compiler.

Release signing is configured in `android/app/build.gradle.kts` from `android/local.properties` (git-ignored), which points at the release keystore. **Back up that keystore and the password together**: every future update must be signed with the same key, or the app can only be updated after uninstalling.

Every released version is published as a GitHub release with its APK attached (`HarnessRemote-<version>.apk`).

## How sessions work

Each harness has a **mode**:

- **turn** (Aider, OpenCode, Goose, Codex): every message runs the harness once in the session's folder, using its own continue/resume flag so the conversation carries on.
- **interactive** (Ollama chat, Shell): one long-lived PTY process; messages and keys go to it as keystrokes.

Transcripts are kept by the bridge in `~/.harness-remote/sessions.json`, so you can close the app and pick up where you left off.

### Built-in presets

| id | Runs | LM Studio | Ollama |
|---|---|---|---|
| `pi` | RPC mode, one long-lived process per session | `--provider lmstudio --model <id>` | `--provider ollama --model <tag>` |
| `aider` | `aider --message …` (+ `--restore-chat-history`) | `--model lm_studio/<id>` | `--model ollama_chat/<tag>` |
| `opencode` | `opencode run …` (+ `--continue`) | `--model lmstudio/<id>` | `--model ollama/<tag>` |
| `codex` | `codex exec --oss --sandbox workspace-write …` | `-m <id>` | `-m <tag>` |
| `goose` | `goose run …` (+ `--resume`) | n/a | `GOOSE_PROVIDER=ollama GOOSE_MODEL=<tag>` |
| `ollama-chat` | `ollama run <tag>` in a PTY | n/a | positional |
| `shell` | your login shell in a PTY | n/a. **Disabled by default** |
| `bionic` | drives the Bionic desktop app over its debug port ([Bionic](#bionic)) | Bionic's own model | n/a |

Presets whose command isn't installed show up greyed out, with the reason.

### Pi notes

- RPC mode means the app shows everything live: streamed thinking, each tool call with output streaming underneath, the reply as it's written, and a live status line (waiting / thinking / running a tool / retrying).
- Sending a message while pi works **steers** it; **⚡ Send now** stops the current step and delivers your message straight away.
- **Reviewer:** a second look at every command and file change by a model on your server; a concern always stops and asks you, even if approvals are off. Read-only commands aren't reviewed.
- **Approvals** appear in a panel fixed above the message box, with per-tool and per-session allowances. Read, grep, find and ls never ask.
- **Pi models:** pi only uses models in `~/.pi/agent/models.json`; the bridge adds the model you picked under an `lmstudio`/`ollama` provider if missing. Each phone session maps to its own pi session.
- Local models usually need a bigger context window than the default for agent work.

### In a chat

- Replies render as markdown (headings, tables, code, quotes, links).
- Tap the model line under the title to switch model or effort (applies right away for pi).
- Photo icon attaches up to 4 photos (resized on the phone, sent as image input to vision models; other harnesses get saved paths). Clip icon attaches files of any type (max 1 GB each, 8 per message; big files stream to the bridge in chunks first).
- Photos and attached files can be enlarged; pinch to zoom.
- New session remembers your recent folders and offers folder-name completion as you type.

### Staying connected

Sessions run on the computer, not the phone. Locking the phone or losing Wi-Fi doesn't stop the agent.

- The app reconnects on network changes, on resume, or on a retry timer, then fetches everything you missed.
- You can type and send while reconnecting; unsent messages go out in order.
- Half-typed messages are kept per chat, even across app restarts.
- Notifications tell you when a session needs an answer or finishes.

If the computer sleeps, the bridge sleeps with it. Keep it awake for long jobs.

### On your computer

Open **http://localhost:8787** in a browser on the computer running the bridge: same sessions, live, send messages, answer cards, start sessions. From another device on the tailnet, open `http://<computer>:8787` and paste the token from `config.json`.

Every chat is also saved as Markdown in `~/.harness-remote/transcripts`. Set `"transcripts"` in the config to move it or turn it off.

### Bionic

The `bionic` harness drives the [LM Studio Bionic](https://lmstudio.ai/docs/bionic) desktop app from the phone. A Harness Remote session creates a real Bionic chat (visible in the desktop sidebar), and from the phone you can send messages, watch thinking/replies/tool calls stream in, answer Bionic's questions, and stop or ⚡ interrupt runs.

**Bionic must be running with its debug port open.** Bionic has no API or CLI, so the driver connects to the Bionic window through Electron's debug port on `127.0.0.1` (default 9222).

1. Quit Bionic completely (including the tray icon).
2. Start it with `--remote-debugging-port=<port>`, or add that flag to the shortcut's Target. The port is `"bionic": { "path": ..., "port": 9223 }` in `~/.harness-remote/config.json` (or `BIONIC_PATH` / `BIONIC_CDP_PORT`); the bridge, drivers, warmer and injector all read it, and the launch scripts pass it to Bionic. The fleet default is **9223** since 2026-12-26: a dead Bionic process kept 9222 bound (zombie socket, EADDRINUSE), so nothing hardcodes the port anymore.

The home screen then gives you two tabs:

- **Chats:** every chat newest first, phone sessions and desktop Bionic chats alike. Desktop-only chats (never opened through the app) show their project, model and effort and open with one tap.
- **Projects:** the hub view, Bionic's projects and their chats grouped like the desktop sidebar. *No Project* sorts last.

From the hub you can open any chat (full history, then live both ways), start a new chat in any project, create a new project (name plus working folder, created in Bionic itself), rename, move, side-chat or delete chats. Deleting on the phone only closes the chat; the chat stays in Bionic on the PC.

Notes:

- **Models and effort:** a new chat can pick a model up front. Chips include the models your chats already use plus Bionic's enabled **external API models** (e.g. a local Basalt engine), or type any `publisher/name`. Bionic can't change an existing chat's model in place, so picking one there starts a new chat in the same project. Effort changes in place, no new chat.
- **Questions** arrive as approval cards with Bionic's own choices. Shell mode (off / manual review / auto review / allow all) is per chat, set from the chat's settings.
- **Messages sent while Bionic works** go in immediately: the guard interrupts the run and re-delivers your message as its own turn (the interrupt settles in ~20 ms; Bionic's own queue would sit on it ~35 s). A tool that ignores two interrupts gets its shell tree killed so the run can settle. ⚡ does the same from the phone's send button.
- **Photos / files:** same as other harnesses; Bionic's agent sees photo paths and attached files in the message.
- **File downloads:** the chat settings list files in the project workspace (max 256 MB, only inside Bionic workspaces or open-session folders; the bridge config folder is refused). Tapping a file downloads it to the phone; saved files keep a **Saved** badge.
- **Bionic renames a chat after its first message;** the phone keeps the title it had when you opened it. Rename on either side.
- The driver needs Node.js 22+ (built-in WebSocket); the bridge still runs on Node 18.
- A restarted bridge reconnects each phone session to the same Bionic chat (`~/.harness-remote/bionic-sessions.json`).
- **Bionic updates can break this.** The integration uses Bionic internals, not a public API. Verify a new version read-only with `node bionic-compat-check.mjs` (prints `COMPATIBLE`, `COMPATIBLE-WITH-CHANGES` or `INCOMPATIBLE` and diffs against the saved snapshot). Full working checks: `bionic-e2e.mjs`, `bionic-app-e2e.mjs`, `phase2-e2e.mjs`. The driver also has manual modes: `--list`, `--surface`, `--attach`, `--create-in`, `--create-project`, `--delete-session`.
- Known gotcha: the auto-updater restarts Bionic *without* the debug-port flag, so after an update relaunch it via `scripts\launch-bionic-hidden.vbs` (or the `bionic-show.exe` launcher), then re-run the compat check.
- The debug port only listens on `127.0.0.1`; don't forward it.

Bionic's models run on the LM Studio runtime, so any model its server lists also shows up in the app's LM Studio list.

## Configuration

`~/.harness-remote/config.json` is created on first run:

```jsonc
{
  "port": 8787,
  "host": "0.0.0.0",                 // restrict with "127.0.0.1" + Tailscale serve
  "token": "…",                      // generated; rotate with --rotate-token
  "roots": "all",                    // or a list like ["C:/Users/you/Projects", "D:/"]
  "ollama": "http://127.0.0.1:11434",
  "lmstudio": "http://127.0.0.1:1234",
  "transcripts": "D:/Chats",         // optional; false to turn off
  "providers": {                     // optional: more OpenAI-compatible model servers
    "basalt": { "label": "Basalt (local)", "url": "http://127.0.0.1:8080/v1" },
    "nanogpt": { "label": "NanoGPT proxy", "url": "http://127.0.0.1:8789/v1", "apiKey": "…" }
  },
  "harnessesFile": "harnesses.json", // optional; default is harnesses.json next to config.json
  "harnesses": []                    // overrides of presets and custom harnesses (see below)
}
```

`providers` entries are keyed by the id the phone shows. `url` is the OpenAI-compatible base (a trailing `/v1` is optional), `apiKey` is sent as `Authorization: Bearer …` and is usually omitted for a local server. Each provider's models come from `GET <url>/models`, show up in the phone's model picker for every harness that supports OpenAI-compatible providers, and are passed to the harness as `{providerUrl}`, `{providerRoot}` and `{providerKey}`.

### Harnesses

Built-in presets (interfaces checked 2026-12-31 against each tool's current docs; only Pi and Bionic are installed on this PC, the rest are wired from their docs and honestly show as "was not found on PATH" until installed):

| id | Mode | How it runs | Providers | Continuation |
|---|---|---|---|---|
| `bionic` | rpc | Bionic desktop app through `bionic-driver.mjs` | Bionic's own | per Bionic chat |
| `pi` | rpc | `pi --mode rpc` (live thinking, tool calls, approval cards, reviewer) | LM Studio, Ollama, any `providers` entry (added to `~/.pi/agent/models.json`) | `--session-id` |
| `opencode` | turn + JSONL adapter | `opencode run --auto --format json` | all: declared inline through `OPENCODE_CONFIG_CONTENT` | `--continue` |
| `crush` | turn | `crush run --quiet --yolo` (plain text) | all as `provider/model`; define the providers once in your Crush config under the same ids | `--continue` |
| `goose` | turn | `goose run --quiet --name harness-remote-<id> --with-builtin developer --text` | Ollama native; LM Studio and every `providers` entry via `GOOSE_PROVIDER=openai` + `OPENAI_HOST` | `--resume` |
| `aider` | turn | `aider --message … --yes-always` | `lm_studio/…`, `ollama_chat/…`, others as `openai/…` + `OPENAI_API_BASE` | `--restore-chat-history` |
| `qwen` | turn | `qwen -p … --yolo` (plain text) | all through `OPENAI_BASE_URL` / `OPENAI_MODEL` / `OPENAI_API_KEY`; pick Qwen's OpenAI-compatible auth once if it asks | `--continue` |
| `cline` | turn | `cline --auto-approve true -P <provider> -m <model>` (plain text) | LM Studio, Ollama (run `cline local` or `cline auth` once) | not wired (new session per turn) |
| `kilo` | turn | `kilo run --auto --model provider/model` (plain text) | all as `provider/model`; providers set up once with `kilo auth` / `kilo.jsonc` under the same ids | `--continue` |
| `openhands` | turn | `openhands --headless --override-with-envs -t` (plain text) | all through `LLM_MODEL=openai/<model>` + `LLM_BASE_URL` + `LLM_API_KEY` | not wired (its README says the project is no longer actively maintained) |

The old `codex`, `ollama-chat` and `shell` presets were removed (not installed, not used, and Codex is proprietary-first). They can come back as custom harnesses if needed.

### Custom harnesses (no code changes)

Add a `harnesses.json` next to `config.json` (or set `"harnessesFile"`), or put the same objects in `config.harnesses`. The file is re-read when it changes and the phone gets the list from the bridge's `hello`, so no app rebuild is needed. A definition whose `id` matches a preset overrides that preset field by field; a new `id` adds a harness. A custom harness with a bad definition is listed as unavailable with the reason; a bad override of a built-in is ignored so it cannot break a working preset. Check the result with `node harness-bridge.mjs --print-config --no-detach`.

```jsonc
{
  "harnesses": [
    {
      "id": "my-agent",
      "name": "My Agent",
      "description": "What the phone shows under the name",
      "mode": "turn",                       // turn | rpc | interactive (default turn)
      "command": "my-agent",                // looked up on PATH
      "args": ["run", "{modelArgs}", "--yes", "--prompt", "{prompt}"],
      "continueArgs": ["run", "{modelArgs}", "--continue", "--prompt", "{prompt}"],  // used from the 2nd message on
      "modelArgs": ["--model", "openai/{model}"],
      "thinkingArgs": ["--reasoning-effort", "{thinking}"],   // expanded where {thinkingArgs} is used
      "effort": true, "effortLevels": ["low", "medium", "high"],
      "requiresModel": true,
      "env": { "MY_AGENT_HOME": "{cwd}" },
      "modelEnv": { "OPENAI_API_BASE": "{providerUrl}", "OPENAI_API_KEY": "{providerKey}" },
      "openaiCompat": { "modelArgs": ["--model", "openai/{model}"], "env": { "OPENAI_API_BASE": "{providerUrl}" } },
      "backends": { "ollama": { "modelArgs": ["--model", "ollama/{model}"] } },
      "stdin": "ignore",                    // or "pipe"
      "output": {                           // optional structured output (turn mode, JSONL); omit for plain text
        "format": "jsonl",
        "fallback": "out",                  // "out" prints unmapped/non-JSON lines as plain output; "ignore" drops them
        "rules": [
          { "match": "message", "emit": { "kind": "text", "text": "text" } },
          { "match": "thinking", "emit": { "kind": "think", "text": "text" } },
          { "match": "tool_start", "emit": [
              { "kind": "tool", "toolId": "id", "tool": "name", "text": "title", "args": "input" },
              { "kind": "toolres", "toolId": "id", "tool": "name", "text": "output", "isError": "nonzero:exit" }
          ] }
        ],
        "endOn": { "field": "type", "equals": "done", "afterMs": 4000 }
      }
    }
  ]
}
```

Placeholders: `{prompt}` `{model}` `{provider}` `{session}` `{cwd}` `{ollama}` `{lmstudio}` `{providerUrl}` (provider base ending in `/v1`) `{providerRoot}` (host root) `{providerKey}` (provider API key, or a dummy for keyless local servers). `{modelArgs}` expands to the backend's `modelArgs` when a model is chosen; `{thinkingArgs}` expands to `thinkingArgs` when an effort level is set. Arguments go straight to the process with no shell in between. `backends` are per-provider overrides; `openaiCompat` is used for every provider without an explicit backend (LM Studio, Ollama and all `providers` entries), which is how a harness opts into OpenAI-compatible providers. A plain `"models": ["lmstudio"]` also works for a harness that needs no per-provider flags. `env` is always applied; `modelEnv` only when a model is chosen.

`mode: "rpc"` expects the JSONL records Pi uses (`agent_start`, `message_update` text/thinking/toolcall deltas, `tool_execution_start/update/end`, `agent_settled`, `extension_ui_request`); only Pi and the Bionic driver speak that today. That is the only mode with live token streaming, tool call cards and approval questions. `turn` harnesses stream their stdout (plain text, or the mapped events of an `output` adapter) and then end their turn; `interactive` is one long-lived process fed on stdin.

Output adapter paths are dot paths into each JSON line (`"part.state.output"`); `a|b` tries alternatives; `emit` may be one object or a list. Kinds: `text`, `think`, `tool` (`toolId`, `tool`, `text` summary, `args` as JSON), `toolres` (`toolId`, `tool`, `text`, `isError` as a boolean, `"truthy:<path>"` or `"nonzero:<path>"`), `err`, `status`, `out`. `match` is compared with `rule.path` (default `"type"`); `equals` (a value or a list) compares a nested path instead. `endOn` ends the turn if the process is still alive `afterMs` after a terminal record, for CLIs that print a final event and then linger (OpenCode does). See `harnesses.example.json` for a runnable-shaped example.

## Security

The bridge runs programs on your computer for whoever holds the token, so treat the token like an SSH key.

**The agent runs with your account's full permissions.** The folder you pick is only where it starts. For real isolation, run the bridge under a separate user account, in WSL, or in a VM.

**Delete guard (always on, even when approvals are off):** recursive deletes whose target is a drive root, your user folder or above, Desktop/Documents/Downloads/etc, the project folder or above, or system folders are blocked outright with no approve button; also `format`, `diskpart`, `mkfs`, `dd of=`. Every other delete, plus `git clean -f`, `git reset --hard`, `find -delete`, `robocopy /mir` and script-based deletes, is always asked with No first. Writes outside the project folder are always asked. The guard looks through wrappers (`env`, `npx`, `cmd /c`, …) but cannot see inside scripts the agent writes to a file first.

- **Pairing:** 6-digit one-use code, 10 minutes, locks after 10 wrong attempts.
- **Transport:** plain `ws://` on a trusted LAN; use Tailscale or `tls` elsewhere.
- The config and transcripts are written with mode `0600`.
- The browser page at `/` has a strict CSP; `/local-token` only answers the computer itself.

## Protocol

JSON over a WebSocket at `/ws` (`Authorization: Bearer <token>`). Requests carry a `rid` that the reply echoes.

| Client → bridge | Reply |
|---|---|
| `hello` | `{t:"hello", host, version, roots, harnesses[], sessions[]}` |
| `models` / `lms-start` | one array per provider id: `lmstudio`, `ollama`, then every `providers` entry |
| `bionic-start` | launches Bionic with the debug port if needed |
| `bionic-list` | `{projects[], sessionsByProject{[{id, name, model, effort, updatedAt}]}, effortLevels[], externalModels[]}` |
| `bionic-create {project, model?, effort?, title?}` | new chat in a project: `{t:"created", session}` |
| `bionic-open {project, session, title?}` | opens an existing chat as a session |
| `bionic-new-project {name, folder}` · `bionic-rename` · `bionic-move` · `bionic-side-chat` | hub actions |
| `bionic-set-effort {id, level}` | changes effort in place |
| `bionic-set-model {id, model, effort?}` | starts a new chat with the model (Bionic can't change it in place) |
| `ls {path}` · `create {...}` · `subscribe {id, after}` · `send {id, text, images?, files?, interrupt?, cid?}` · `set-model` · `set-effort` · `set-review` · `stdin` · `stop` · `restart` · `rename` · `delete` · `answer {id, askId, value}` | as per app behavior |

Event kinds: `user`, `out`, `err`, `status`, `exit`, and for RPC harnesses (plus turn harnesses with an `output` adapter) `think`, `text`, `tool`, `toolres`; `ask`, `answer`, `review` come from RPC harnesses. The bridge pushes `{t:"sessions"}` on every state change. HTTP: `GET /` (browser page), `/health`, `/file?path=`, `/photo`, `POST /upload` (chunked), `POST /pair {code}`.

## Limitations

- Output is cleaned text, not a full terminal emulator.
- "Connect to any harness" means any CLI that can run one prompt non-interactively: turn-mode harnesses get their stdout shown (plain text, or structured events when an `output` adapter is configured). Only RPC harnesses (Pi, Bionic) stream tokens, show tool cards and ask approval questions. Turn-mode harnesses therefore run with their own auto-approve flags (e.g. `--yolo`, `--auto`, `--yes-always`), outside the bridge's approval cards.
- "Needs input" is a heuristic (quiet 1.5 s + prompt-looking line).
- Turn-mode harnesses with folder-scoped resume (`opencode`, `crush`, `qwen`, `kilo`) share history between two sessions on the same folder.
- Session continuation for `cline` and `openhands` is not wired (their CLIs need a captured session id).
- The companion APK 1.6.218+ shows model chips for extra `providers`; older APKs can still pick those providers and type the model name by hand.
- Interactive PTY presets are not shipped; a custom `interactive` harness needs a Unix PTY (not available on Windows).

## Troubleshooting

| You see | Fix |
|---|---|
| `'node' is not recognized` | Install Node.js LTS, open a new terminal. |
| `Port 8787 is already in use` | Another bridge is running, or use `--port 8788`. |
| Every harness shows ✗ | Nothing installed or on `PATH`. |
| Phone can't connect | Same Wi-Fi or Tailscale; allow Node through Windows Defender Firewall (Private). |
| "Pairing code expired" | Restart the bridge for a new code. |
| LM Studio / Ollama lists empty | Start the server, or fix `lmstudio`/`ollama` in the config. |
| Bionic session says start it with the debug port | Quit Bionic fully, relaunch with `--remote-debugging-port=9223` (or the port in `bionic.port` in the config). |
