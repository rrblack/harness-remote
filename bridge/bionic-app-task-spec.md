# Task: Bionic app-level parity for Harness Remote (phase 2)

Goal: the phone drives Bionic exactly like the Bionic app does on the PC.
From the phone, with **no folder picking**:

1. See **all Bionic projects and all their chats** instantly (same list as the PC).
2. Open **any existing chat**: full history (user, assistant, thinking, tools) rendered
   like any other Harness Remote session, plus **live follow** in both directions
   (chat typed on the PC appears on the phone; chat typed on the phone appears on the PC).
3. Start a **new chat** in any project.
4. Create a **new project** (name + working folder), which must appear in Bionic's own UI.

Phase 1 (already merged, do NOT redo): `bionic-driver.mjs` drives one Bionic session per
bridge session over CDP with name-based discovery + live zod validation; `bionic-e2e.mjs`
passes; the bridge has the `bionic` rpc preset; README has a Bionic section.

## Definition of done

1. `bridge/bionic-driver.mjs` supports these modes (argv, parsed before the existing
   `<session-folder>` mode; old mode must keep working byte-for-byte in behavior):
   - `--attach <projectId> <sessionId>` — attach to an existing Bionic session, replay
     its full transcript as history records (see "History replay"), then settle and
     live-follow. Long-lived (spawns as a normal bridge session).
   - `--create-in <projectId>` — immediately create a new session in that project,
     attach to it, then behave like the old mode (prompt/abort/answers). Long-lived.
   - `--list` — one-shot: print projects + their sessions as one final JSON record
     `{"type":"result","ok":true,"projects":[...],"sessionsByProject":{...}}`, exit 0.
   - `--create-project <name> <folderPath>` — one-shot: create a Bionic project,
     final record `{"type":"result","ok":true,"project":{"id":"...","name":"..."}}`, exit 0.
   - `--delete-session <projectId> <sessionId>` — one-shot: delete the session,
     final record `{"type":"result","ok":true}`, exit 0.
   Every one-shot failure: `{"type":"result","ok":false,"error":"<clear text>"}`, exit 1.
   stdout stays pure JSON lines in ALL modes.
2. `bridge/harness-bridge.mjs` handles four new protocol messages (additive; every
   existing message keeps working):
   - `{t:'bionic-list'}` → `{t:'bionic-list', projects:[{id,name}], sessionsByProject:{<projectId>:[{id,name,model,updatedAt}]}}`
   - `{t:'bionic-open', project, session, title?}` → `{t:'created', session:<summary>}`
   - `{t:'bionic-create', project}` → `{t:'created', session:<summary>}`
   - `{t:'bionic-new-project', name, folder}` → `{t:'bionic-project', project:{id,name}}`
   All four require the `bionic` harness to be available, else a clear error reply.
   `bionic-open`/`bionic-create` create a normal bridge session (harness `bionic`,
   state `idle`) whose process is the driver in the matching mode. `bionic-list` and
   `bionic-new-project` run one-shot driver instances and relay the result.
3. `bridge/bionic-app-e2e.mjs` (new file; leave `bionic-e2e.mjs` untouched) passes
   end to end and prints `E2E PASS` or `E2E FAIL: <reason>` (see "E2E").
4. Android app (folder `android/`):
   - The sessions screen shows a Bionic entry (visible when the hello lists a usable
     `bionic` harness) that opens a **Bionic hub screen**: projects as sections, each
     listing its chats (name, model, updated time), newest first.
   - Tapping a chat opens it via `bionic-open` into the EXISTING `SessionScreen`
     (history + live, no new renderer).
   - Each project section has a "New chat" action → `bionic-create`.
   - The hub has a "New project" action: name + folder (reuse the existing `ls`-based
     folder browsing) → `bionic-new-project`, then the list refreshes and shows it.
   - In `SessionScreen`, when the harness is `bionic`, the delete dialog must say the
     chat stays in Bionic on the PC (deleting only closes it from the phone).
   - The project builds: `ANDROID_HOME=C:\Users\Kyle\AppData\Local\Android\Sdk`
     `gradlew assembleDebug` (run from `android/`), APK at
     `android/app/build/outputs/apk/debug/app-debug.apk`.
5. README.md Bionic section updated: the new flows, how to start Bionic with the debug
   port (unchanged requirement), the "new project appears in Bionic's UI" note, and the
   two honest limitations (no headless project delete; session titles after the first
   message are Bionic's, the phone keeps its own title).
6. Nothing else breaks: `node bridge/harness-bridge.mjs --print-config` shows all
   presets; `node bridge/bionic-e2e.mjs` (phase 1) still passes.

## Verified facts (live-verified 2026-10-18 against Bionic 1.1.8+10; USE these, do not re-discover)

Bionic is Electron, started with `--remote-debugging-port=9222`. Attach exactly like
the existing driver (CDP → renderer page with `renderer/index.html` in its url →
`Runtime.evaluate`). Inside the renderer, get `__webpack_require__` via
`window.webpackChunklm_studio.push([['__unique_'+id], {}, (r) => { req = r; }])` (unique
chunk id per call; a reused id silently skips the callback). Find modules by scanning
`req.m[id].toString()` for the export name, then confirm the export exists. All clients
use the same credentials as the Bionic UI:

```js
const [r1, i1] = BufferedEvent.create(); const [r2, i2] = BufferedEvent.create();
const chan = window.lmsHostedEnv.getApiIpcTunnel(NAMESPACE,
  { authVersion: 1, clientIdentifier: 'LM Studio', clientPasskey: 'LM Studio' }, i1, i2);
const client = new ClientPort(iface, GenericClientTransport.createFactory(r1, r2, chan), {});
```

Three namespaces (interfaces discovered by these export names):

### `multiplexedNGSessions` (export `createMultiplexedNGSessionsBackendInterface`)
Scope for every call: `{ device: localDeviceLocation /* {"type":"local"} */, projectIdentifier: "<uuid>" }`.
- RPC `createSession` — param fields `device, projectIdentifier, request,
  initialBionicComposerDraftDocument`; `request: { sessionName: "<name>" }` works
  (verified); returns `{ sessionId, sessionName, shortIdentifier, resolvedProgramId }`.
- RPC `deleteSession` — `device, projectIdentifier, sessionId` (verified, returns void).
- RPC `renameSession` — `device, projectIdentifier, sessionId` + more fields (introspect
  the live schema if you need it; not required for this task).
- RPC `getChatEntriesPage` — `device, projectIdentifier, sessionId, entryId?, limit, ...`.
  `limit` is an OBJECT (not a number): `{ type: 'limitEntry', entryCount: N }`, N = 1..200.
  Returns `{ entries: [...], hasMoreBefore: bool }`. The page is the NEWEST N entries;
  `hasMoreBefore` means older entries exist — paginate backwards by passing
  `entryId: <oldest entry id of the page>` until `hasMoreBefore` is false.
  Entry shape (verified): `{ id, previousId, source, type, message?, createdTimestamp,
  sideChatSessionIds }`. `type` values seen: `message`, `subSessionReference`,
  `companionSessionSyncPoint`, `subSessionReferenceCutoff` (treat unknown types as
  skippable). `message: { role: 'user'|'assistant'|'tool', parts: [...] }`; parts seen:
  `{type:'text',text}`, `{type:'reasoning',...}`, tool-call parts (name + args), tool
  result parts (result content). Introspect part shapes at runtime; map defensively.
  Entry order in the page array is NOT guaranteed oldest-first: SORT by
  `createdTimestamp` ascending before replaying.
- RPC `readSessionTranscript` — returns a formatted TEXT string (not structured);
  requires `queuedMessageToolName` (one of `'read_session_queued_message'`).
  Only use it as a fallback if `getChatEntriesPage` changes.
- Signal `sessionsList` — creationParameter `{ device, projectIdentifier }`. Emits
  `{ orderedSessionIds: string[], itemsBySessionId: Map }` — **itemsBySessionId is a
  JS Map**, not a plain object (use `[...map.entries()]`). Session object shape
  (verified): `{ sessionId, sessionName, parentSessionId, companionSessionAs,
  subSessionType, userSessionName, suggestedSessionName, updatedTimestamp /* ms */,
  modelSpecifier: { type, indexedModelIdentifier }, inferenceConfig: { reasoningLevel },
  presentationStyle, workingDirectory, isTransient, readOnly, hasUnread,
  committedHeadEntryId }`.
  **List filter** (what the PC shows): keep sessions where `subSessionType` is falsy,
  `isTransient` is falsy, and `readOnly` is falsy. (Reviewer sub-sessions and transient
  helpers have those set; regular chats do not.)
  Model string for display: `modelSpecifier.indexedModelIdentifier` (e.g.
  `qwen/qwen3.8-27b`).
- Everything else phase 1 already uses (`appendUserMessageAndRunUntilWaiting`,
  `interruptSession`, `enqueueUserTurn`, `submitElicitationResponse`,
  `activeElicitation` signal, `watchSession` channel) is unchanged.
- The special project `d49037d8-47f4-5808-9028-c707de117f8f` is Bionic's built-in
  "No Project" chat (a bundle constant `PROJECTLESS_PROJECT_IDENTIFIER`); it is a real
  project for our purposes and must be listed like the others.

### `projectLauncher` (export `createProjectLauncherBackendInterface`)
- Signal `allProjects` — creationParameter is **`void`**: call
  `client.createSignal('allProjects', undefined)` (passing `{}` is REJECTED). Emits an
  array of `{ projectIdentifier, projectName, lastChangedAtMs, lastOpenedAtMs,
  createdAtMs }`. This is the project list for `--list`.
- Signal `recentProjects` — also `void` param (not needed).
- RPC `createNewProject` — param `{ sourceWindowKey }` only. This is a **UI trigger**
  (opens Bionic's create dialog on the PC). Do NOT use it for headless creation.
- RPC `moveProjectToTrash` — hangs without a valid `sourceWindowKey` (the value is not
  exposed to us). **Headless project deletion is impossible; do not build it.**

### `projects` (export `createProjectsBackendInterface`)
- RPC `createProject` — param `{ name: string, projectWorkingDirectoryPath: string }`,
  returns `{ projectIdentifier, projectName, shortIdentifier }`. **Verified working
  headlessly**: the project immediately appears in `allProjects` and in Bionic's UI,
  and sessions can be created in it. This is the "new project from the phone" path.
  Constraints (verified, surface Bionic's own error text verbatim): the folder must
  exist; it must NOT be inside `C:\Users\Kyle\.lmstudio` ("Working directory cannot be
  inside LM Studio home"); paths must use normal single backslashes (or forward
  slashes) — do not send double-escaped backslashes.

## Driver changes (follow this architecture)

1. **One renderer agent, three clients.** Extend `attach()` to also discover
   `createProjectsBackendInterface` and `createProjectLauncherBackendInterface` and to
   create clients for all three namespaces (same tunnel credentials). Expose:
   `a.rpc(name, params)` (sessions, as today), `a.projectRpc(name, params)`,
   `a.launcherRpc(name, params)`, `a.launcherSignal(name)` (returns the first emission
   with a timeout). Keep the live-schema validation (`safeParse`) for every call.
   Discovery must still fail loud: if any of the three interface exports is missing,
   report which one (the integration needs re-verification for this Bionic version).
2. **Modes.** Parse argv at startup:
   - `--attach <project> <session>`: `project`/`session` are explicit — do NOT call
     `resolveProject(cwd)` and do NOT `createSession`. Attach, then **history replay**,
     then `watch()` the session (phase 1 live-follow), then idle. The bridge session
     map (`bionic-sessions.json`) should record this pair so a driver restart re-attaches.
   - `--create-in <project>`: attach, `createSession` in that project immediately
     (name: `request: { sessionName: 'Harness Remote chat' }` — if the live schema
     rejects, omit sessionName), save the mapping, `watch()`, then idle and wait for
     prompts (phase 1 prompt path unchanged).
   - `--list`: attach, read `allProjects` (launcher, `undefined` param) and for each
     project read `sessionsList` (apply the filter above), emit the `result` record,
     dispose, exit 0. Time-box: if Bionic is unreachable, `result` with the clear
     startup error, exit 1.
   - `--create-project <name> <folder>`: attach, `projectRpc('createProject', ...)`,
     emit `result`, dispose, exit.
   - `--delete-session <project> <session>`: attach, `rpc('deleteSession', ...)`,
     emit `result`, dispose, exit.
   One-shots must dispose their renderer agent (unwatch + delete `window.__hrBionic[ID]`)
   and close the CDP socket before exiting.
3. **History replay** (the core new behavior, `--attach` mode):
   - Emit `agent_start` + `turn_start` (bridge state → running; the phone shows
     "Working…" while history loads, which is fine).
   - Load entries: `getChatEntriesPage` newest page first (`entryCount: 200`),
     paginate backwards with `entryId` until `hasMoreBefore` is false **or** 600
     entries are collected (cap; when the cap is hit, first emit a `note` record:
     "Older history not loaded (most recent 600 entries shown)").
   - Sort all collected entries by `createdTimestamp` ascending.
   - For each entry (skip types other than `message`):
     - `role: 'user'` → emit `{"type":"user_message","text":"<text>"}` (text =
       concatenation of the user's text parts; if the message has no readable text,
       skip it).
     - `role: 'assistant'` → for each part in order: text part →
       `message_update text_delta`; reasoning part → `message_update thinking_delta`
       (use `text` or join `summary`); tool-call part → `toolcall_start`
       (`id: <uniqueToolCallId>`, `toolName`, `contentIndex: <n>`) then
       `tool_execution_start` with the args object.
     - `role: 'tool'` → for each tool-result part: `tool_execution_end`
       (`toolCallId: <uniqueToolCallId>`, `isError` from details, result text from
       the part's content; if no matching start was seen, the bridge still renders
       the result fine).
     - Emit `turn_start` between assistant messages is NOT needed; one turn is fine.
   - Emit `agent_settled` (state → idle). Exactly once.
   - Then live-follow continues as in phase 1: a run started on the PC must stream in
     (phase 1's `onRunState`/`onPacket` already handles "run started elsewhere").
   - If the session id is unknown to Bionic (deleted on PC), emit
     `{"type":"response","success":false,"command":"attach","error":"<Bionic's
     message>"}` and `agent_settled`, then keep retrying attach on the normal timer
     (the user may re-open the chat after fixing it).
4. **Bridge changes** (`harness-bridge.mjs`):
   - In `piRecordHandler`'s switch, add two cases:
     - `case 'user_message': streamFlush(); pushEvent(s, { kind: 'user', text: String(o.text ?? '') }); return;`
     - `case 'note': streamFlush(); pushEvent(s, { kind: 'status', text: String(o.text ?? '') }); return;`
     (Both are additive; do not change existing cases.)
   - New helper `bionicOneShot(args, timeoutMs=30000)`: spawn the driver with the args,
     wait for exit, read the LAST JSON line of stdout; return its `result` payload.
     On timeout/exit≠0 with no result line: return a clear error (include the tail of
     stderr, trimmed, so the phone sees WHY).
   - New handler cases in `handle()`:
     - `bionic-list`: `const r = await bionicOneShot(['--list'])`; if `!r.ok` throw
       `new Error(r.error)`; reply `{t:'bionic-list', projects: r.projects,
       sessionsByProject: r.sessionsByProject}`.
     - `bionic-open`: require `msg.project` + `msg.session` (string). Create a bridge
       session like `createSession` does (harness `bionic`, `title = msg.title ||
       'Bionic chat'`, `cwd = <projectsDir>/<project>/workspace` if that dir exists
       else `<projectsDir>/<project>` — bookkeeping only, the driver gets the ids),
       state idle, add a `status` event "Attached to a Bionic chat", `c.subs.add(id)`,
       reply `{t:'created', session: summary(s)}`. The process is started lazily by
       the existing `sendToSession`/`subscribe` path ONLY IF the driver must be alive
       for history: it must. So start it immediately after creating the session, with
       env `BIONIC_ATTACH_PROJECT=<project>`, `BIONIC_ATTACH_SESSION=<session>` (set
       them in the bionic preset's env via `buildEnv`/`startProcess` when present on
       the session object; store them on the session as `s.bionicProject`,
       `s.bionicSession` and have `startProcess` add the env + pass
       `['--attach', project, session]` instead of `['{cwd}', name]` for this mode).
       Keep it simple: extend the preset `args` with a `{mode}` token that
       `buildArgs` resolves from `s.bionicMode` ('attach'|'create-in') — or just
       branch in `startProcess` for `h.id === 'bionic' && s.bionicMode`. Either way,
       the OLD bionic mode (cwd-based) must keep working when `s.bionicMode` is unset.
     - `bionic-create`: like `bionic-open` but no session id; set
       `s.bionicMode='create-in'`, `s.bionicProject=msg.project`, start the process,
       reply created.
     - `bionic-new-project`: require `name` (non-blank, ≤80 chars) and `folder`
       (existing directory). `const r = await bionicOneShot(['--create-project', name,
       folder])`; `!r.ok` → throw `new Error(r.error)`; reply
       `{t:'bionic-project', project: r.project}`.
   - The bionic preset description should now say: "Bionic desktop app: browse all
     chats, open any of them, new chats and new projects. Bionic must run with the
     debug port (see README)."
   - Bionic session `delete` (existing `delete` message) keeps its behavior (kills the
     driver, removes the bridge session; the Bionic chat itself is untouched). The
     Android dialog text handles the wording.
5. **Android app changes** (Kotlin, Compose; match the existing code style):
   - `net/BridgeClient.kt`: add
     - `suspend fun bionicList(): JSONObject = request("bionic-list")`
     - `suspend fun bionicOpen(project: String, session: String, title: String): SessionSummary` → `request("bionic-open"){ put("project",project); put("session",session); put("title",title) }`, parse `session` like `create` does (subscribe to it, return summary).
     - `suspend fun bionicCreate(project: String): SessionSummary` → same pattern, `t:'bionic-create'`.
     - `suspend fun bionicNewProject(name: String, folder: String): JSONObject` → `t:'bionic-new-project'`.
   - `HarnessApp.kt`: add `data object Bionic` to `Route`; nothing else in Hub needed.
   - `MainActivity.kt`: route `Bionic` → `BionicScreen(hub, client)`.
   - New `ui/BionicScreen.kt`:
     - On entry (and on pull-to-refresh): `client.bionicList()` into state
       `{ projects: List<BionicProject>, sessionsByProject: Map<String, List<BionicChat>> }`.
       Define small data classes locally (or in Protocol.kt):
       `BionicProject(id, name)`, `BionicChat(id, name, model, updatedAt)`.
     - Layout: `TopAppBar` (back to Sessions, title "Bionic", refresh action);
       `LazyColumn` with a section per project: project name header + "New chat"
       text button on the right; under it the chats (name, model · updated time);
       tap chat → `busy` state → `client.bionicOpen(project.id, chat.id, chat.name)`
       → `hub.route.value = Route.Session(s.id)`; errors shown inline.
     - Top action "New project": dialog with a name field + a folder field with
       browse (use `client.listDir` like NewSessionScreen does: start at the user's
       home or a sensible default, show subfolders as a simple list to step into,
       allow typing a path) → `client.bionicNewProject(name, folder)` → refresh the
       list (the new project must appear).
     - Empty state: "No Bionic projects yet — create one or open Bionic on your PC."
   - `ui/SessionsScreen.kt`: when `hello?.harnesses` contains an available harness with
     `id == "bionic"`, render a distinct card at the TOP of the sessions list:
     "Bionic · desktop app chats" with subtitle "All projects and chats on this PC",
     tap → `Route.Bionic`. Keep the existing "New session" FAB (it still offers Bionic
     as a harness for the classic flow — that keeps working).
   - `ui/SessionScreen.kt`: in the delete `AlertDialog`, when
     `harness?.id == "bionic"`, change the text to "Close this chat from the phone?
     The chat itself stays in Bionic on your PC." (buttons unchanged).
   - `build.gradle.kts` / manifest: no new dependencies needed (org.json, coroutines,
     okhttp, compose are all already used). Do NOT add libraries.
6. **APK build**: from `android/`, with `ANDROID_HOME=C:\Users\Kyle\AppData\Local\Android\Sdk`
   on the environment (or a `local.properties` `sdk.dir`), run `gradlew.bat
   assembleDebug --console=plain`. Fix compile errors until it succeeds; report the
   APK path. Do not touch signing (debug APK is fine).

## E2E (bridge/bionic-app-e2e.mjs)

Self-contained Node script, dependency-free, prints `E2E PASS` / `E2E FAIL: <reason>`.
It must NOT disturb the running bridge on port 8787: start its own bridge with
`node bridge/harness-bridge.mjs --config <tmp>/config.json --port 8791` where the temp
config is `{"roots":"all","port":8791,"token":"e2e"}` (the bridge generates tokens if
absent — set one explicitly and use it as the WS Bearer token). Kill that bridge at
the end (even on failure). Steps:

1. `bionic-list` over WS: expect ok; expect at least one project; expect the project
   `d49037d8-47f4-5808-9028-c707de117f8f` present with at least one session.
2. `bionic-open` that project with one of its sessions (pick the most recent by
   `updatedAt` that is not transient — the list already filters) with title "HR E2E
   attach test". Expect `{t:'created'}`. `subscribe` (after=0) and read events for up
   to ~60s: expect at least one `kind:'user'` event and at least one `kind:'text'`
   event (this chat is long, so history replay must produce both). Then `delete` the
   bridge session (cleanup).
3. `bionic-new-project` name `"Harness Remote E2E"` folder
   `C:\Users\Kyle\Documents\Claude Projects\HR-E2E-workdir` (create the folder first if
   missing). If a project with that name already exists in the `bionic-list` result,
   reuse its id instead (do not create a duplicate).
4. `bionic-create` in that project. Send the harmless prompt "Reply with exactly this
   line and nothing else: BRIDGE TEST OK. Do not use any tools." Wait for the session
   to settle (state no longer running/waiting) within ~120s; expect an assistant text
   event containing "BRIDGE TEST OK".
5. Cleanup: `delete` the bridge session; then run the driver one-shot
   `--delete-session <project> <bionicSessionId>` to remove the test chat from Bionic
   (the project "Harness Remote E2E" stays; that is the standing test project).
6. `bionic-list` again: the "Harness Remote E2E" project is still there, its session
   count went back down.
Print `E2E PASS` only if every step passed; otherwise `E2E FAIL: <step> — <detail>`.
Timeout the whole script at ~6 minutes (process.exit 1 on timeout).

## Environment (right now, this machine)

- Bionic 1.1.8+10 is RUNNING with the debug port open (127.0.0.1:9222). Do not launch
  another instance (single-instance lock would just focus this one). If the port stops
  answering, fail the E2E with "Bionic debug port closed" — do NOT try to restart
  Bionic yourself.
- Node v24 on PATH (global WebSocket). `py` = Python 3.14. Git Bash shell.
- Android SDK at `C:\Users\Kyle\AppData\Local\Android\Sdk` (set ANDROID_HOME for gradle).
- The running bridge (port 8787) and its sessions must be left alone; the E2E uses its
  own bridge instance on port 8791.
- Test project for step 2: `d49037d8-47f4-5808-9028-c707de117f8f` (has many real
  sessions; read-only access is fine).
- A leftover project named "HR E2E probe" may still be registered in Bionic's store
  (a verification artifact from earlier today whose folder was deleted; headless
  deletion is impossible). Ignore it; it does not affect this task.

## Code style

Match the existing code: plain functions, no classes, no new dependencies (bridge/driver
are dependency-free Node ESM; Android uses only what the app already imports), `const`/
arrow style, terse comments on non-obvious protocol bits, Windows-safe paths, fail loud
with messages a non-technical user can act on. Keep the driver readable (~1000 lines max).
No non-JSON on driver stdout in any mode.

## Out of scope (do not build)

Images/attachments to Bionic; deleting or renaming projects from the phone (headless
delete is impossible — see Verified facts); syncing Bionic's auto-generated session
names back to the phone after the first message; side chats; model/reasoning selection
from the phone for Bionic sessions; multi-project moves (`moveSessionToProject`).

## Before you finish

- `node bridge/bionic-app-e2e.mjs` → `E2E PASS`.
- `node bridge/bionic-e2e.mjs` (phase 1) → still `E2E PASS`.
- `node bridge/harness-bridge.mjs --print-config` → all presets intact, bionic present.
- `gradlew.bat assembleDebug` succeeds; APK path reported.
- Re-read the changed files for: leaked timers/promises in one-shot modes, stdout
  pollution, Map-vs-object mistakes (`itemsBySessionId` is a Map), `allProjects`
  called with `undefined` (not `{}`), double-escaped Windows paths, and regressions in
  the old bionic mode or non-bionic harnesses.
