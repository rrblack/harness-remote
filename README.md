# Harness Remote

Control your agent harnesses (Pi, Aider, OpenCode, Codex, Goose, Claude Code, or any CLI) from an Android phone, running against **your own local models** in LM Studio or Ollama. There's no cloud relay and no account. Your phone talks straight to your computer over your LAN or Tailscale.

```
 Android phone                          Your computer
┌──────────────────┐   WebSocket      ┌───────────────────────────────┐
│ Harness Remote   │◄────────────────►│ harness-bridge.mjs (Node)     │
│  • sessions      │  token auth      │   spawns harness CLIs ──────► │ pi / aider / opencode / codex
│  • live output   │  LAN/Tailscale   │   streams stdout/stderr       │ --oss / goose / claude / …
│  • y/n/Enter     │                  │   lists Ollama + LM Studio    │        │
│  • notifications │                  │   models                      │        ▼
└──────────────────┘                  └───────────────────────────────┘   Ollama :11434
                                                                          LM Studio :1234
```

## Why this exists

As of October 2026, the closest existing options each miss one or more of *Android*, *any harness*, *local models* or *no third-party relay*:

| App | Harnesses | Android | Relay | Notes |
|---|---|---|---|---|
| Claude Code Remote Control | Claude Code only | yes | Anthropic relay | Claude models only |
| Happy (slopus/happy) | Claude Code, Codex, a few others | yes | Happy server (self-hostable) | MIT, no local-model docs |
| OpenCode Android clients (OpenCode Mobile, P4OC, AndCode…) | OpenCode only | yes | direct to `opencode serve` | Good choice if you only use OpenCode |
| PhoneCMD | many CLIs | yes | direct | closed source |
| AgentsRoom / CodeAgent Mobile | many CLIs | yes | vendor relay | commercial |
| Ciao, Grass, Cursor Mobile | varies | no (iOS) | varies | |
| LM Studio Bionic | its own agent | no (desktop only) | n/a | No remote control; Harness Remote uses the same LM Studio models through pi and the other harnesses instead |

Harness Remote is a small open option: one dependency-free Node script on the computer and a native Kotlin/Compose app on the phone.

## Quick start

### 1. Computer (Windows, macOS or Linux)

Requires Node.js 18+ ([nodejs.org](https://nodejs.org), LTS) and at least one harness on your `PATH`.

- **Windows:** double-click `bridge/start-bridge.cmd`, or open a terminal in the folder that contains `harness-bridge.mjs` and run `node harness-bridge.mjs`.
- **macOS / Linux:** `node bridge/harness-bridge.mjs` (from the repository folder)

Leave the window open while you use the app. The bridge is a server: after the startup text it just waits for your phone.

It prints something like:

```
Harness Bridge 1.2.0 listening on http://0.0.0.0:8787
Harnesses:
  ✓ Pi
  ✓ Aider
  ✗ OpenCode  (opencode was not found on PATH)
Reachable at:
  http://192.168.1.20:8787  (wlan0)
  http://100.88.12.4:8787   (tailscale0, Tailscale)

Pairing code: 482913   (valid 10 minutes, one use)
```

### 2. Phone

Install the APK (`android/app/build/outputs/apk/debug/app-debug.apk` after building, see below). Then:

1. Tap **Add computer**, enter `192.168.1.20` (or the Tailscale `100.x` address) and the 6-digit code.
2. Tap **New session**, pick a harness, a local model (listed live from LM Studio and Ollama) and a project folder. If LM Studio's server is off, the app offers a **Start LM Studio server** button, which runs `lms server start` on the computer.
3. Type a message. Output streams in. When the harness asks something (`[y/n]`, `?`, a prompt), the session shows **Needs input** and quick-reply keys appear.

Leave the app and it keeps the connection in a foreground service. It notifies you when a turn finishes or a harness is waiting for you. Tap the notification to jump back into that session.

## Building the APK

```bash
cd android
./gradlew assembleDebug          # needs JDK 17+ and the Android SDK (ANDROID_HOME or local.properties)
adb install app/build/outputs/apk/debug/app-debug.apk
```

Or open the `android` folder in Android Studio and press Run.

Release build (minified, signed with the real release key):

```bash
cd android
./gradlew assembleRelease
adb install app/build/outputs/apk/release/app-release.apk
```

Release signing is configured in `android/app/build.gradle.kts` from `android/local.properties` (git-ignored), which points at `C:\Users\Kyle\Documents\Claude Projects\Remote Access App\harness-release.keystore`. **Back up that keystore and the `local.properties` password together**: every future update of the app must be signed with this same key, and if it is lost the app can only be updated after uninstalling.

## How sessions work

Each harness has a **mode**:

- **turn** (Aider, OpenCode, Goose, Codex, Claude Code). Every message runs the harness once, non-interactively, in the session's folder. Later messages use the harness's own *continue/resume* flag, so the conversation carries on. stdin is closed by default, because several of these CLIs read stdin to EOF and would hang on an open pipe.
- **interactive** (Ollama chat, Shell). One long-lived process runs inside a pseudo-terminal (via `script`). Messages and keys (Enter, Esc, Tab, arrows, Ctrl-C, Ctrl-D) go to it as keystrokes.

Transcripts are kept by the bridge in `~/.harness-remote/sessions.json`, so you can close the app, reconnect from anywhere and pick up where you left off.

### Built-in presets

Most presets can run on either model server. You pick a model from the LM Studio or Ollama list in the app, and the bridge passes it the way that harness expects.

| id | Runs | LM Studio | Ollama |
|---|---|---|---|
| `pi` | `pi --mode rpc --session-id harness-remote-<id> -e pi-permissions.ts`, one long-lived process per session | `--provider lmstudio --model <id>` | `--provider ollama --model <tag>` |
| `aider` | `aider --message …` (+ `--restore-chat-history`) | `--model lm_studio/<id>`, `LM_STUDIO_API_BASE` | `--model ollama_chat/<tag>`, `OLLAMA_API_BASE` |
| `opencode` | `opencode run …` (+ `--continue`) | `--model lmstudio/<id>` | `--model ollama/<tag>` |
| `codex` | `codex exec --oss --local-provider <server> --sandbox workspace-write …` (+ `resume --last`) | `-m <id>` | `-m <tag>` |
| `goose` | `goose run --name harness-remote-<id> --text …` (+ `--resume`) | n/a | `GOOSE_PROVIDER=ollama GOOSE_MODEL=<tag>` |
| `claude-ollama` | `claude -p --permission-mode acceptEdits …` (+ `--continue`) | n/a | `--model <tag>`, `ANTHROPIC_BASE_URL=<ollama>` (Ollama's Anthropic-compatible API) |
| `ollama-chat` | `ollama run <tag>` in a PTY | n/a | positional |
| `shell` | your login shell in a PTY | n/a | n/a. **Disabled by default** |
| `bionic` | `node bridge/bionic-driver.mjs <folder>`, one long-lived process per session that drives the Bionic app over its debug port ([Bionic](#bionic)) | Bionic's own model | n/a |
| `vibe` | `py claude_cli.py --rpc …`, one long-lived process per session ([Vibe](#vibe-claude-api)) | n/a | n/a (Claude API) |

Presets whose command isn't installed show up greyed out in the app, with the reason.

- **Pi** runs in RPC mode, so the app shows everything as it happens, the way Claude Code does:
  - streamed thinking (tap to expand)
  - each tool call (`⏺ Bash(npm test)`), with its output streaming live underneath while it runs (stdout and stderr, last 8 lines), then a short result preview (`⎿ …`, tap to expand). This includes trace output from commands that print their progress to stderr, such as a Claude delegation script run with `-T`
  - the reply as it's written
  - a live "✻ Running Bash… (12s)" line

  Sending a message while pi works **steers** it: pi reads it after the current step. Stop aborts cleanly.
- **⚡ Send now:** while an agent is working, the ⚡ button next to Send stops the current step and delivers your message straight away, instead of waiting for the step to finish. Use it to steer the agent before it goes further down the wrong path. Pi aborts the step, then receives your message as the next prompt, with the conversation kept. Turn-mode harnesses are stopped and rerun with the new message. In a terminal session, Ctrl-C is sent before the text. Any open approval card is cancelled.
- **Reviewer (pi):** a second look at every command and file change before it runs. The bridge sends the proposed tool call to a model on your LM Studio or Ollama server, together with your last message and what the agent said it was about to do. The reviewer answers *ok* or *concern* with a one-line reason.
  - The verdict shows under the tool row in the chat: ✓ green for ok, ⚠ red for a concern.
  - A concern always stops and asks you (**No / Yes, run it anyway**), even if you chose "Allow all" for the session or turned asking off.
  - The reviewer can only add caution. An *ok* never skips a card you would otherwise get, and the delete guard still applies.
  - If the reviewer can't be reached or doesn't answer in 120 s, the call goes through the normal rules and the chat notes that the review failed.
  - It's on by default for new pi sessions. Turn it off, or pick a different reviewer model (a smaller, faster one works well), under session settings → Reviewer. Changes apply to the next tool call without restarting pi.
  - Read-only commands aren't reviewed.
- **The status line always says what pi is doing:** waiting for the model (with a hint after 20 s that LM Studio may still be loading or reading the prompt), thinking, writing, *preparing a tool call*, running a tool, retrying or compacting. It shows a rough token count and the elapsed time. While the model writes a tool call, its arguments (the command or file contents) stream in under the tool row.
- **Approvals appear in a panel fixed above the message box,** not inside the scrolling chat. Its buttons ignore taps until the panel has been visible for about half a second, and again while the chat is scrolling, so a scroll can't turn into an accidental Yes or No. In the transcript each question is one line: pending, ✓ allowed, ✗ declined or expired.
- **In a chat:** replies render as markdown. Tap the model line under the title to switch **model** (the conversation carries over: the bridge restarts pi on the new model if pi didn't load it at startup) or **effort** (pi's thinking level, applied right away). **The picture icon** attaches up to 4 photos (the clip is for files). They're resized on the phone and sent as image input to pi. Tap a photo, in the message box or in the chat, to enlarge it; pinch to zoom. Pick a model LM Studio marks as *vision*; the bridge sets `"input": ["text","image"]` for it in pi's `models.json`. Other harnesses get photos saved to a temp folder, with the paths added to the prompt. The clip icon attaches files of any type (max 1 GB each, 8 per message); the bridge saves them next to the photos and adds an `Attached file: <path> (<name>, <size>, <mime>)` line to the prompt. Files over 1 MB stream to the bridge in 1 MB chunks over `POST /upload` before the message goes out, so memory stays flat on both ends and a 250 MB APK works; the message then only names the upload. Smaller files travel inside the message as before.
- **New session** opens in the folder you used last and offers your recent folders as chips. Tap any part of the path to jump up, tap a drive chip (C:, D:…) to switch drives, or start typing a folder name or path (`Docu`, `C:\Prog`) and pick from the matching folders that appear as you type. By default you can pick any folder on the computer; set `roots` in the config to limit that.
- **Permissions (pi):** the bridge installs a small pi extension (`~/.harness-remote/pi-permissions.ts`). Before pi runs any tool that isn't read-only (bash, edit, write, MCP tools without a read-only hint), you get a card on the phone, plus a notification if the app is in the background, with **Yes / Yes, and don't ask again for this tool this session / No**. "No" blocks the call, and pi is told you declined. Turn it off per session with "Ask before commands and edits" when creating the session. Read, grep, find and ls never ask. Other harnesses run with their own auto-approve flags (`--yes-always`, `--sandbox workspace-write`, `--permission-mode acceptEdits`), so they never stop to ask.
- **Pi models:** pi only uses models listed in `~/.pi/agent/models.json` (or `$PI_CODING_AGENT_DIR`). When you start a pi session, the bridge adds the model you picked under an `lmstudio` or `ollama` provider if it isn't there yet, with `"reasoning": true` so effort levels apply, and image input for vision models. It never removes or rewrites anything else, and leaves a file that isn't plain JSON untouched. Each phone session maps to its own pi session (`--session-id`), so two sessions in one folder don't share history.
- **OpenCode** needs an `lmstudio` / `ollama` provider block in `opencode.json` ([docs](https://opencode.ai/docs/providers/)).
- Local models usually need a bigger context window than the default for agent work. In LM Studio, raise the context length when loading the model. For Ollama, set `OLLAMA_CONTEXT_LENGTH` (for example 32768).

### Staying connected

Sessions run on the computer, not the phone. Locking the phone, switching apps, losing Wi-Fi, turning Tailscale off, or swiping the app away doesn't stop the agent. It keeps working, and approval cards wait for you with no time limit.

- **Reconnecting:** the app reconnects by itself:
  - as soon as the phone's network changes, including Tailscale coming back on
  - when you return to the app (it pings the bridge, and if the old connection died silently it opens a new one within about 4 seconds)
  - otherwise on a retry timer of up to 30 s

  It then fetches everything you missed. Tap the "Reconnecting…" line under the chat title to retry right away.
- **Offline messages:** while the app is reconnecting you can still type and send. The message shows as *not sent yet* and goes out, in order, once the connection is back. Tap it to cancel. Each message carries an id, so one whose reply got lost isn't run twice.
- **Drafts:** half-typed messages are kept per chat, even if Android closes the app.
- **Reopening:** if Android closes the app in the background, opening it again connects to the same computer and goes back to the chat you had open. A notification keeps the connection alive while the app is in the background.
- **Notifications:** while the app is in the background you still get notified when a session needs an answer or finishes. Tap Disconnect on the notification to stop.

If the computer sleeps, the bridge sleeps with it. Set Windows to stay awake while plugged in (Settings → System → Power) for long jobs.

### On your computer

Open **http://localhost:8787** in a browser on the computer running the bridge. You get the same sessions as on the phone, live, and you can carry on any chat there: send messages, answer approval cards, use ⚡ send now, stop a run, or start a new session. The phone and the browser stay in sync, so you can start a task on the phone and finish it at your desk. On that computer the page connects without a token. From another device, for example a laptop on your tailnet, open `http://<computer address>:8787` and paste the token from `config.json`.

Every chat is also saved as a readable Markdown file in `~/.harness-remote/transcripts` (`C:\Users\<you>\.harness-remote\transcripts` on Windows). Each file holds your messages, the agent's replies, every command with its result and the reviewer's verdict, and is updated while the session runs. Deleting a session in the app deletes its file. Set `"transcripts"` in the config to save them somewhere else, or to `false` to turn them off.

### Bionic

The `bionic` harness drives the [LM Studio Bionic](https://lmstudio.ai/docs/bionic) desktop app from the phone, the same way the pi preset drives pi. A Harness Remote session creates a Bionic session (it shows up in the Bionic app's sidebar, so you can carry on at the desk), and from the phone you can send messages, watch Bionic's thinking, replies and tool calls stream in, answer the questions Bionic's agent asks (such as *Confirm shell command*), and stop or ⚡ interrupt a run. Bionic uses its own model and agent settings, so you don't pick a model when you create the session.

**The Bionic hub: every Bionic chat on the phone, no folder picking.** When the bridge has a usable `bionic` harness, the top of the session list shows **Bionic · desktop app chats**. It opens a list of all your Bionic projects (including Bionic's built-in *No Project*) with their chats, newest first, the same list Bionic shows on the PC. From there you can:

- **Open any chat.** Its full history (your messages, replies, thinking and tool calls) loads into a normal chat screen, then it follows live in both directions: a message typed in Bionic on the PC and its reply appear on the phone, and a message sent from the phone appears in Bionic. Very long chats show the most recent 600 entries.
- **Start a new chat** in any project (*New chat* next to the project's name).
- **Create a new project** (*New project*: a name plus a working folder, picked with the same folder browser as New session). The project is created in Bionic itself and **appears in Bionic's own project list on the PC** right away. Bionic's rules apply: the folder must exist and can't be inside LM Studio's own folder (`~/.lmstudio`); Bionic's error is shown as is.

Deleting a hub chat on the phone only closes it on the phone: the chat itself stays in Bionic on your PC.

**Bionic must be running with its debug port open.** Bionic has no API or CLI. The bridge's driver (`bridge/bionic-driver.mjs`) connects to the Bionic window through Electron's debug port on `127.0.0.1:9222` and uses the same internal session connection as Bionic's own UI. Without the port, the session tells you to start Bionic with it.

1. Quit Bionic completely, including the tray icon. While Bionic runs, starting it again only brings the open window forward and can't add the port.
2. Start it with the flag. On Windows:

   ```bat
   "%LOCALAPPDATA%\Programs\Bionic\Bionic.exe" --remote-debugging-port=9222
   ```

   To always start it this way, add ` --remote-debugging-port=9222` to the end of the *Target* field of your Bionic shortcut. The `bionic-start` protocol message does the same from a client: it launches Bionic with the flag (only if it isn't already running) and checks the port. Set `"bionic": { "path": "...", "port": 9222 }` in the config, or `BIONIC_PATH` / `BIONIC_CDP_PORT`, if Bionic is installed somewhere else.
3. On the phone, open the Bionic hub at the top of the session list (above). The classic way still works too: create a session with the **Bionic** harness, using the project's `workspace` folder as the folder: `C:\Users\<you>\.lmstudio\apps\bionic\projects\<project id>\workspace`. Sessions must be inside a Bionic project. Open the folder in Bionic first if it isn't one yet.

Notes:

- **Questions:** Bionic's questions arrive as approval cards with Bionic's own choices. If you turned off "Ask before commands and edits" for the session, Bionic's permission requests are allowed once automatically. Everything else, including shell-command confirmations, still asks. Change Bionic's shell mode in the Bionic app if you want fewer prompts.
- **Messages sent while Bionic works** go into Bionic's queue as steering messages. ⚡ Send now stops the current run first.
- **Working on a Bionic chat from the phone:**
  - **Claude work log:** when Bionic runs the vibe harness (a Claude call through `claude_cli.py -T`), the driver tails the run's live work log and streams it under the running tool card (`[run]`, `[tool]`, `[thinking]` lines, ending with *Claude finished.*), so a long Claude call shows progress instead of sitting silent. A stop in Bionic shows *Stopped on the PC* and the next message is delivered (one automatic retry if the run never started), not a fake rejection.
  - **Photos:** attach up to 4 in any chat; Bionic's agent sees them (it runs on a model through LM Studio, so pick a vision-capable model for the chat if the photos matter). Tap a photo to enlarge it; pinch to zoom. (Sent photos are stored as 200px thumbnails, so in-chat zoom is limited by that resolution; attached previews zoom at full resolution.)
  - **Files:** attach any file up to 1 GB (8 per message); Bionic's agent gets the saved path in the message and can read it with its file tools. Files over 1 MB stream to the bridge in 1 MB chunks over `/upload` (constant memory, so 250 MB APKs work); the chat shows upload progress until the message goes out.
  - **Rename, move, side chat, delete:** the ⋮ menu on a chat card in the Bionic hub. Rename changes the title in Bionic itself. Move picks the destination project (Bionic re-IDs the chat on a cross-project move; the bridge follows the new id and the chat keeps working, but the phone's session is now the new chat id). Side chat starts a new Bionic chat that branches from the current point and opens it as its own session. Delete asks for confirmation, then removes the chat from Bionic on the PC; any bridge session open on that chat is closed too.
  - **Model and effort:** in a Bionic chat, tap the status line under the title to open the Bionic section of the settings dialog. Pick a model (the models already in use in your Bionic chats are offered as chips, or type any `publisher/name`) and/or an effort level. **This starts a new chat with that model and effort** in the same project, because Bionic can't change an existing chat's model in place. The app moves you into the new chat.
  - **File downloads:** the same settings section has a folder path and a file list (browse with the folder browser, same rules as New session). Tap a file to download it to the phone (max 256 MB, only files inside Bionic project workspaces or folders of currently open sessions are served; the bridge's own config folder is always refused), then the phone offers an app to open it with.
- **Projects can't be deleted from the phone.** Bionic only deletes projects from its own window (its delete action needs the window that asked for it), so remove a project in the Bionic app on the PC.
- **Chat titles:** Bionic renames a chat after its first message. The phone keeps the title it had when you opened or started the chat (*New Bionic chat* for new ones); rename it on the phone if you like. The hub list always shows Bionic's current names.
- The driver needs Node.js 22 or newer (it uses the built-in WebSocket). The bridge itself still runs on Node 18.
- A restarted bridge reconnects each phone session to the same Bionic session (the mapping is kept in `~/.harness-remote/bionic-sessions.json`).
- **Bionic updates can break this.** The integration relies on Bionic internals, not a public API. The driver finds what it needs by name rather than by position, and checks every request against Bionic's own schemas, so many updates keep working. If an update changes the internals too much, the session says the integration needs to be re-verified for that Bionic version, and retries every 30 s.

  **Checking a new Bionic version (one command, read-only):** with Bionic running and its debug port open,

  ```bat
  node bridge\bionic-compat-check.mjs
  ```

  It attaches without creating or sending anything, verifies that every endpoint the driver uses still exists (a failure here names the exact endpoint or field that is gone), and diffs Bionic's live API surface against the saved snapshot (`bridge/bionic-api-surface.json`, currently Bionic 1.1.8) so you can see what else changed: removed, added, or field-level. It prints `COMPATIBLE`, `COMPATIBLE-WITH-CHANGES` (works, but lists what is new) or `INCOMPATIBLE`. After a verified update, save the new baseline with `node bridge\bionic-compat-check.mjs --save bridge\bionic-api-surface-<version>.json` and use it as the snapshot: `node bridge\bionic-compat-check.mjs bridge\bionic-api-surface-<version>.json`.

  For a full working check of a new version, also run `node bridge/bionic-e2e.mjs` (folder sessions), `node bridge/bionic-app-e2e.mjs` (the hub: list, open with history, new project, new chat) and `node bridge/phase2-e2e.mjs` (rename, photos, side chat, move, new chat with a model/effort, vibe, and the file endpoint) with Bionic open (debug port on). Each prints `E2E PASS` or the reason for the failure. The hub tests keep a project named *Harness Remote E2E* in Bionic for their runs and delete the test chats they create.
- The driver also has command-line modes, handy for checking things by hand: `node bridge/bionic-driver.mjs --list`, `--surface` (the live API surface as JSON), `--attach <projectId> <chatId>`, `--create-in <projectId>`, `--create-project <name> <folder>` and `--delete-session <projectId> <chatId>`.
- Anything that can reach port 9222 on the computer can control Bionic. The debug port only listens on `127.0.0.1`, so don't forward it or expose it on the network.

Bionic's models run on the LM Studio runtime, so you can also use them with every other harness. Any model LM Studio's server lists (Developer → Start server, or `lms server start`) shows up in the app's **LM Studio** list. If a model you downloaded in Bionic doesn't appear there, open it in LM Studio, or point LM Studio's models folder at the same location.

## Vibe (Claude API)

The `vibe` harness runs a real Claude agent from the phone: it starts the [vibe](https://github.com/rrblack/vibe) harness (`claude_cli.py`, a single stdlib-only file; default location `C:\Users\Kyle\Documents\Claude Projects\Coding Harness\claude_cli.py`, override with `VIBE_SCRIPT` in the bridge environment or a config harness entry) in `--rpc` mode, so the phone sees it work exactly like pi: each tool call with its output, the reply as it's written, thinking when the model streams it (adaptive: the model decides whether to think), and permission cards for anything that isn't read-only (Yes / allow this session / No).

- **Model and effort:** by default it runs **opus 5.5 at high effort**, and the session row says so (Claude <model> · effort <level> · spends credits). From the app you can switch the model (haiku, sonnet, opus, fable, fast, smart) and the effort (low / medium / high) in place, mid-session, with no restart; the choice applies to the next turn and survives a bridge restart. To change the baked-in defaults, edit the preset's `args` (`-m opus`, `-e high`) in `~/.harness-remote/config.json` or in the bridge's `PRESETS`.
- **Spends Claude credits.** It calls the Anthropic API with the key from `anthropic_key.txt` next to the script (or `ANTHROPIC_API_KEY` in the bridge's environment). Every turn costs credits, so this is the one preset that talks to the cloud. The key is read by the script on the computer, not sent to the phone.
- **Photos:** attached photos go to Claude as image input.
- **Files:** attached files (up to 1 GB each, 8 per message) are saved to a temp folder and their paths are added to the prompt (Claude reads them with its file tools); images also arrive as native image input. Files over 1 MB stream in 1 MB chunks over `/upload` first, so big files such as 250 MB APKs work with constant memory.
- **Subagents and tools:** the harness gives Claude its file and shell tools plus a `spawn_subagent` tool, so it can farm work out to smaller models while the main thread keeps thinking.
- **Prompt caching:** the harness sends `cache_control` breakpoints with every request, so a long conversation mostly pays cache-read rates instead of full input rates after the first turn. The session is one long-lived process with its own conversation, so the cached prefix keeps growing and hitting.
- **Big outputs:** it runs with a 64k output-token cap and writes big files in sections, so a long report doesn't die mid-write.
- No local model is needed for vibe; the app hides the local model picker for it.

### Delegating to Claude from Bionic

The Bionic agent can delegate work to a Claude agent and watch it happen: `bridge/delegate.mjs` runs a vibe session through this bridge, so the run shows live in the app (and the bridge page) like any other session, and each `wait` prints Claude's new thinking, tool calls and replies back into the Bionic chat. Built-in watchdog: no activity for 5 minutes stops the run; there is no total time cap. `bridge/DELEGATE.md` documents the protocol. This is the way to delegate from Bionic; launching the harness detached with a log file is retired.

## Configuration

`~/.harness-remote/config.json` is created on first run:

```jsonc
{
  "port": 8787,
  "host": "0.0.0.0",                 // "127.0.0.1" + Tailscale serve, or a Tailscale IP, to restrict
  "token": "…",                      // generated; rotate with --rotate-token (unpairs all phones)
  "roots": "all",                    // folders the phone can pick: "all" (every drive), or a list like ["C:/Users/you/Projects", "D:/"]
  "rootsChosen": true,               // set with a list, so an upgrade never widens it
  "ollama": "http://127.0.0.1:11434",
  "lmstudio": "http://127.0.0.1:1234",
  "tls": { "cert": "/path/cert.pem", "key": "/path/key.pem" },   // optional, e.g. from `tailscale cert`
  "transcripts": "D:/Chats",         // optional: where Markdown copies of chats go (default ~/.harness-remote/transcripts), false to turn off
  "harnesses": [
    // override a preset…
    { "id": "aider", "args": ["{modelArgs}", "--yes-always", "--no-pretty", "--no-auto-commits", "--message", "{prompt}"] },
    // …enable a disabled one…
    { "id": "shell", "disabled": false },
    // …or add any CLI
    {
      "id": "my-agent",
      "name": "My agent",
      "mode": "turn",
      "command": "my-agent",
      "args": ["--model", "{model}", "--prompt", "{prompt}"],
      "continueArgs": ["--resume", "--model", "{model}", "--prompt", "{prompt}"],
      "env": { "OPENAI_BASE_URL": "{lmstudio}/v1" },
      "models": ["lmstudio"]
    },
    // a harness that works with both servers
    {
      "id": "my-agent-2",
      "command": "my-agent",
      "args": ["{modelArgs}", "--prompt", "{prompt}"],
      "backends": {
        "lmstudio": { "modelArgs": ["--base-url", "{lmstudio}/v1", "--model", "{model}"] },
        "ollama": { "modelArgs": ["--base-url", "{ollama}/v1", "--model", "{model}"] }
      }
    }
  ]
}
```

Placeholders: `{prompt}` `{model}` `{provider}` (`lmstudio` or `ollama`) `{session}` `{cwd}` `{ollama}` `{lmstudio}`. An argument that is exactly `{modelArgs}` expands to the harness's `modelArgs` when a model is picked, and to nothing otherwise. `modelEnv` is applied only when a model is picked. Arguments go straight to the process with no shell in between, so nothing you type on the phone is shell-interpreted. Other fields: `pty: true`, `stdin: "pipe"`, `requiresModel: true`.

Check what the bridge will offer with `node harness-bridge.mjs --print-config`.

## Security

The bridge runs programs on your computer for whoever holds the token, so treat the token like an SSH key.

**The agent runs with your Windows/macOS/Linux account's full permissions.** The folder you pick is only where it starts. It does not stop the model from touching anything else your account can reach. Local models in particular can produce wrong or dangerous commands. The bridge adds guard rails, described below, but they are a safety net, not a sandbox. For real isolation, run the bridge under a separate user account, in WSL, or in a VM. Keep OneDrive or File History backups switched on.

**Delete guard (pi, always on, including when "Ask before commands and edits" is off):**
- **Blocked outright, with no approve button:** recursive deletes (`rm -rf`, `Remove-Item -Recurse`, `rd /s`, `del /s`, `rimraf`, also inside `cmd /c`, `powershell -c` or `bash -c`, and after `cd`) whose target is any of these:
  - a drive or filesystem root
  - your user folder or anything above it
  - Desktop, Documents, Downloads, Pictures, Music, Videos, OneDrive, AppData, `.ssh`, `.config` and similar
  - the project folder or anything above it
  - system folders
  - a path built from a variable that isn't set

  Also blocked: `format`, `diskpart`, `mkfs`, and `dd of=`. The model is told not to work around a block.
- **Always asked, with No as the first option:** every other delete, plus `git clean -f`, `git reset --hard`, `find -delete`, `robocopy /mir`, and scripts that call `rmtree`, `rmSync` or `Remove-Item`. The card lists the resolved paths.
- **Always asked:** writes and edits to files outside the project folder.
- **Commands (with "Ask before commands and edits" on):**
  - Read-only commands run without asking: `ls`, `cat`, `grep`, `find` (without `-exec` or `-delete`), `git status`, `git log`, `git diff`, `npm ls`, and similar.
  - Anything else shows **Yes / Allow `<program>` commands this session / Allow all non-delete commands this session / No**.
  - A command that chains several programs is only auto-approved if every program in it is allowed.
  - Deletes are never covered by these allowances. They always get the red card, and the blocks above always apply.
  - The guard looks through wrappers such as `env`, `npx`, `npm exec`, `timeout`, `start`, `cmd /c` and `bash -c`, so a delete hidden behind an allowed program is still caught.

The guard reads the command text. It cannot see inside scripts the agent writes to a file and then runs. That is why every command asks by default.

**Other harnesses:**
- Aider runs with `--no-suggest-shell-commands`, so it edits files but never runs shell commands.
- Codex runs in its `workspace-write` sandbox. Check whether your Codex version supports that sandbox on Windows.
- Claude Code runs with `acceptEdits`, which doesn't approve shell commands in `-p` mode.

- **Pairing**: a 6-digit, one-use code, valid for 10 minutes after the bridge starts. Pairing locks after 10 wrong attempts. The phone receives the 32-character random token, and every WebSocket connection is checked against it in constant time.
- **Which programs the phone can start**: only harnesses listed in your config, starting in folders under `roots` (every drive by default; bridges before 0.9.1 defaulted to your user folder and are upgraded unless you set `"rootsChosen": true`). The phone can't run a command itself, but the agent it drives can run any command your account can (see above). The `shell` preset is off unless you enable it.
- **Transport**: plain `ws://` by default. That's fine on a trusted LAN. Anywhere else, use **Tailscale** (WireGuard-encrypted), or set `tls` and the phone uses `https://`/`wss://` (enter the address with `https://`).
- The config and transcripts are written with mode `0600`.
- **Browser page:** served at `/` with a strict Content-Security-Policy and no framing. `GET /local-token`, which lets the page skip the token prompt, only answers requests from the computer itself, addressed to `localhost`, and not cross-site. Other websites can't read it, and DNS-rebinding pages are refused. WebSocket connections that carry a browser `Origin` must come from the bridge's own address.

## Protocol

JSON over a WebSocket at `/ws` (`Authorization: Bearer <token>`). Requests carry a `rid` that the reply echoes.

| Client → bridge | Reply |
|---|---|
| `hello` | `{t:"hello", host, version, roots, harnesses[], sessions[]}` (also sent on connect) |
| `models` | `{t:"models", lmstudio[], ollama[], errors{}, lms}` |
| `lms-start` | runs `lms server start`, then replies like `models` |
| `bionic-start` | launches Bionic with `--remote-debugging-port=9222` if needed and checks the port: `{t:"ok", output}` or `{t:"error", error}` |
| `bionic-list` | `{t:"bionic-list", projects[{id, name}], sessionsByProject{<projectId>: [{id, name, model, updatedAt}]}}` |
| `bionic-open {project, session, title?}` | opens an existing Bionic chat as a session (history, then live): `{t:"created", session}` |
| `bionic-create {project}` | starts a new chat in a Bionic project: `{t:"created", session}` |
| `bionic-new-project {name, folder}` | creates a Bionic project: `{t:"bionic-project", project{id, name}}` |
| `bionic-rename {id \| project, session, name}` | renames a Bionic chat (an open session by `id`, or a hub chat by its raw Bionic ids): `{t:"ok", session?}` |
| `bionic-move {id \| project, session, toProject}` | moves a Bionic chat to another project (Bionic re-IDs the chat): `{t:"ok", bionicSession}` |
| `bionic-side-chat {id \| project, session, entry?}` | creates a side chat branching from the current point: `{t:"created", session}` |
| `bionic-set-model {id, model, effort?}` · `bionic-set-effort {id, level}` | Bionic can't change an open chat's model or effort in place, so each starts a **new** chat with it: `{t:"created", session}` |
| `ls {path}` | `{t:"ls", path, parent, dirs[], files[{name, size}], git}` |
| `create {harness, cwd, model, provider, title, permissions: "ask"\|"auto", review}` | `{t:"created", session}` |
| `subscribe {id, after}` | `{t:"history", events[]}`, then live `{t:"event", id, ev}` |
| `send {id, text, images?, files?, interrupt?, cid?}` (a repeated `cid` is acknowledged and not run again; each `files` entry is `{name, mimeType, data}` with base64 data, or `{name, mimeType, uploadId}` for a file already sent over `POST /upload`) · `set-model {id, model, provider}` · `set-effort {id, level}` · `set-review {id, enabled, model?, provider?}` · `stdin {id, data}` · `stop {id}` · `restart {id}` · `rename {id, title}` · `delete {id}` | `{t:"ok"}` or `{t:"error", error}` |
| `answer {id, askId, value \| confirmed \| cancelled}` | answers a permission or question card (`ask` event) |

Event kinds: `user`, `out`, `err`, `status`, `exit`, plus, for RPC harnesses, `think`, `text`, `tool {toolId, tool}`, `toolres {toolId, isError, durationMs}`, `ask {askId, method, options}`, `answer {askId}` and `review {verdict: "ok"|"concern"|"error"}`. A `user` event sent with ⚡ has `interrupt: true`. `{t:"activity", id, activity}` reports what the agent is doing right now.

The bridge also pushes `{t:"sessions", sessions[]}` whenever any session changes state (`idle` / `running` / `waiting` / `exited`). `ping` replies `pong`. HTTP: `GET /` (browser page), `GET /local-token`, `GET /health`, `GET /file?path=` (a single file to the phone: token-checked, scoped to Bionic project workspaces and open-session folders, the bridge config dir always refused, 256 MB max), `GET /photo?session=&name=` (the full-resolution photo sent with a chat message, for zooming in the chat: user events name the saved photos under `photos`, same order as the 200 px `thumbs`; token-checked like `/file`, only names the bridge made, in that session's folder; the folder is removed when the session is deleted), `POST /upload` (a file from the phone in chunks of at most 4 MB, streamed to disk: token-checked like `/file`; headers `x-hr-upload` (upload id), `x-hr-name` (percent-encoded), `x-hr-mime`, `x-hr-session`, `x-hr-size`, `x-hr-final: 1` on the last chunk; the last reply is `{ok, finalized, file:{id, name, size}}`; uploads idle for 10 minutes are removed), `POST /pair {code}`.

## Limitations

- Output is shown as cleaned text (ANSI stripped, `\r` progress lines collapsed), not as a full terminal emulator. Full-screen TUIs in interactive mode are usable but not pretty. The per-message presets are the intended way to work.
- "Needs input" is a heuristic: output went quiet for 1.5 s and the last line looks like a prompt.
- OpenCode's `--continue` and Codex's `resume --last` pick the most recent session *in that folder*. Two phone sessions on the same folder with the same harness will share history.
- On Windows, the PTY-based presets (`ollama-chat`, `shell`) are unavailable. Per-message harnesses work. npm-installed CLIs (`.cmd` shims) are started through the script they wrap, so prompt text never passes through `cmd.exe`. Other `.bat`/`.cmd` files are refused: point `command` at the real `.exe` or `.js` instead.

## Troubleshooting

| You see | Fix |
|---|---|
| `'node' is not recognized` / `command not found: node` | Install Node.js LTS from nodejs.org, then open a **new** terminal. |
| `Cannot find module …harness-bridge.mjs` | You're in the wrong folder. `cd` to where the file is (e.g. `cd Downloads`) or pass the full path. |
| `SyntaxError` right at startup, or "needs Node.js 18" | Your Node is too old. Install the current LTS. |
| `Port 8787 is already in use` | A bridge is already running (check other windows), or start with `--port 8788` and use that port on the phone. |
| Every harness shows ✗ | None are installed or on `PATH` in that terminal. Install one, open a new terminal, and run the bridge again. |
| Bridge runs but the phone can't connect | Phone and computer must be on the same Wi-Fi (or both on Tailscale). Use an address from the "Reachable at" list, not `0.0.0.0`. On Windows, allow Node.js through Windows Defender Firewall for **Private** networks and set the Wi-Fi network to Private. |
| "Pairing code expired" | Codes last 10 minutes and work once. Restart the bridge for a new one. |
| LM Studio models list is empty | Start LM Studio's server (Developer → Start server, the app's button, or `lms server start`). The bridge expects it on `127.0.0.1:1234`. Change `"lmstudio"` in the config if you moved it. |
| Ollama models list is empty | Ollama isn't running, or isn't on `127.0.0.1:11434`. Set `"ollama"` in the config. `OLLAMA_HOST=0.0.0.0` is handled. |
| Pi says the model isn't found | Check `~/.pi/agent/models.json`. The bridge adds the model under `lmstudio`/`ollama`, but if you already had that provider pointing elsewhere, it keeps your `baseUrl`. |
