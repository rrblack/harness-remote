# Task: Bionic harness mode for Harness Remote

You are adding a new harness mode to this bridge so the Android app can drive the
Bionic desktop app (an Electron app) as if it were another agent harness. Bionic
runs the user's local models and has its own agent; this mode lets the phone
create Bionic sessions, send messages, watch live output, answer the agent's
questions, and stop runs.

## Definition of done

1. `bridge/bionic-driver.mjs` exists and works against a live Bionic (one is
   running right now on this machine with its debug port open, see "Live test
   environment").
2. `bridge/bionic-e2e.mjs` is a standalone test that passes end to end:
   attach, resolve project, create a Bionic session, send a harmless prompt,
   receive streamed transcript events, see the run settle. It prints
   `E2E PASS` or `E2E FAIL: <reason>`.
3. The bridge lists a `bionic` harness (check `node bridge/harness-bridge.mjs
   --print-config`), and creating a bionic session through the bridge's normal
   code path (same `createSession`/`sendToSession`/`stopSession` used for pi)
   works without touching the pi/turn/interactive paths.
4. README.md has a "Bionic" section: what it is, how to start Bionic with the
   debug port, that it needs the port, and the update-fragility caveat.
5. Nothing else breaks: `node bridge/harness-bridge.mjs --print-config` still
   shows all existing presets, and the existing test files still pass if
   present.

## Architecture (follow this exactly)

The bridge models every harness as a child process. RPC-mode harnesses (pi)
speak line-delimited JSON over stdin/stdout. Do NOT invent a new bridge
protocol. Write `bionic-driver.mjs` to speak pi's RPC wire protocol (the subset
below), and add a preset with `mode: 'rpc'` so the bridge's existing
`piRecordHandler`, `answerAsk`, `stopSession`, and streaming logic all work
unchanged. The driver is a LONG-LIVED process (one per session, like pi): the
bridge spawns it, sends prompts on stdin over time, and never expects it to
exit after a turn.

### Wire protocol: bridge -> driver (stdin, one JSON object per line)

```
{"type":"prompt","message":"<text>","streamingBehavior":"steer"?}
{"type":"abort"}
{"type":"extension_ui_response","id":"<askId>","confirmed":true|false}
{"type":"extension_ui_response","id":"<askId>","value":"<text>"}
{"type":"extension_ui_response","id":"<askId>","cancelled":true}
{"type":"set_thinking_level","level":"<x>"}   // safe to ignore in phase 1
```

`streamingBehavior: "steer"` means: interrupt the current run, then send this
message right after (the bridge sets `afterAbort` and sends `abort` on the same
line stream; your driver should treat `abort` then `prompt` as stop-then-send).

### Wire protocol: driver -> bridge (stdout, one JSON object per line)

Emit ONLY these records (plus nothing else on stdout; use stderr for your own
logs). Non-JSON stdout lines are shown to the user as raw output, so keep
stdout pure.

```
{"type":"agent_start"}
{"type":"turn_start"}
{"type":"agent_settled"}                     // add "aborted":true when it ended via interrupt
{"type":"message_update","assistantMessageEvent":{"type":"text_delta","delta":"<chunk>"}}
{"type":"message_update","assistantMessageEvent":{"type":"thinking_delta","delta":"<chunk>"}}
{"type":"message_update","assistantMessageEvent":{"type":"toolcall_start","id":"<t1>","contentIndex":0,"toolName":"<name>"}}
{"type":"message_update","assistantMessageEvent":{"type":"toolcall_delta","contentIndex":0,"delta":"<partial json args>"}}
{"type":"tool_execution_start","toolCallId":"<t1>","toolName":"<name>","args":{...}}
{"type":"tool_execution_update","toolCallId":"<t1>","partialResult":{"content":[{"type":"text","text":"<live output>"}]}}
{"type":"tool_execution_end","toolCallId":"<t1>","toolName":"<name>","isError":false,"durationMs":123,"result":{"content":[{"type":"text","text":"<final output>"}]}}
{"type":"extension_ui_request","id":"<askId>","method":"confirm|select|input","title":"<short>","message":"<question>","options":["A","B"],"placeholder":""}
{"type":"extension_error","event":"<name>","error":"<message>"}
{"type":"response","success":false,"command":"<cmd>","error":"<message>"}
```

Semantics the bridge expects (from `piRecordHandler` in harness-bridge.mjs):
- `agent_start` -> state running. `agent_settled` -> state idle, clears open
  asks. Send `agent_settled` exactly once per finished run (including when the
  run is interrupted, with `aborted:true`).
- `text_delta`/`thinking_delta` are streamed and flushed after ~80ms; send
  them as you receive transcript chunks.
- `extension_ui_request` -> state waiting; the phone shows quick replies; the
  answer arrives as `extension_ui_response` on stdin. Use `method:"confirm"`
  for yes/no questions (answer has `confirmed`), `method:"select"` when there
  are options (answer has `value`), `method:"input"` for free text.
- When you cannot do something (bad request, Bionic rejected it), emit
  `extension_error` or `response` so the user sees a real message instead of
  silence.

### Bridge-side changes (keep minimal)

1. Add a preset to the PRESETS array in harness-bridge.mjs:
   - id `bionic`, name `Bionic`, `mode: 'rpc'`, `command: 'node'`,
     args: the absolute path to `bridge/bionic-driver.mjs` (derive it from the
     bridge's own file location; ESM, so use `import.meta.url`) plus
     `'{cwd}'` so the driver receives the session folder.
   - Do NOT set `requiresModel` (Bionic uses its own model config; the phone
     creates the session without a model).
   - Description: one line, e.g. "Drives the Bionic desktop app over its debug
     port. Start Bionic with the debug port first (see README)."
2. Optional but wanted: a `bionic-start` protocol message (mirror the existing
   `lms-start` handler): launches Bionic with
   `--remote-debugging-port=9222` (Windows: `cmd /c start "" "<Bionic.exe>"
   --remote-debugging-port=9222`), waits ~10s, then probes
   `http://127.0.0.1:9222/json/version` and replies ok/error. Bionic.exe path
   on this machine: `C:\Users\Kyle\AppData\Local\Programs\Bionic\Bionic.exe`;
   make it overridable via config (`config.bionic`) or env, with that default.
3. Driver environment: the bridge already sets `HARNESS_REMOTE_PERMISSIONS`
   ('auto'|'ask') for rpc sessions. Map 'auto' to auto-accepting Bionic's
   permission-style elicitations where the mapping is unambiguous; otherwise
   always ask the user (safe default).

### Update-resilience requirement (important)

Bionic updates can renumber webpack modules and rename internals. The driver
must therefore DISCOVER what it needs by export name, not by hard-coded module
IDs. Approach (proven to work on Bionic 1.1.8+10):

- Get `__webpack_require__` via:
  `window.webpackChunklm_studio.push([['__dr'], {}, (r) => { req = r; }])`
  (single array argument, 3 elements; use a UNIQUE chunk id per driver
  lifetime, e.g. include a timestamp, because the runtime marks chunk ids
  resolved after first use and a reused id silently skips your callback).
- `req.m` is the module factory map (~3159 entries). Scan
  `req.m[<id>].toString()` for the export-name strings to find candidate ids,
  then `req(id)` and verify the export exists:
  - `createMultiplexedNGSessionsBackendInterface` (the full session API)
  - `ClientPort` and `GenericClientTransport` (same module)
  - `BufferedEvent`
  - `localDeviceLocation` (a value: `{"type":"local"}`)
- If discovery fails (Bionic changed its build), emit a clear
  `extension_error` explaining the integration needs re-verification for this
  Bionic version, and stay alive retrying discovery on a timer.

## Bionic CDP facts (all verified live 2026-10-17 against 1.1.8+10)

- Bionic is Electron. Started with `--remote-debugging-port=9222`, it serves:
  - `GET http://127.0.0.1:9222/json/version`
  - `GET http://127.0.0.1:9222/json/list` -> page targets; use the target
    whose url contains `renderer/index.html`; connect to its
    `webSocketDebuggerUrl` with Chrome DevTools Protocol.
  - Use `Runtime.evaluate` with `returnByValue:true, awaitPromise:true`.
- Single-instance lock: while Bionic runs, a second launch just focuses the
  first and exits; it cannot open the debug port. The running instance itself
  must have been started with the flag.
- The renderer exposes `window.lmsHostedEnv` with one method
  `getApiIpcTunnel`. Proven working call:
  ```js
  const [r1, i1] = BufferedEvent.create();
  const [r2, i2] = BufferedEvent.create();
  const chan = window.lmsHostedEnv.getApiIpcTunnel('multiplexedNGSessions',
    { authVersion: 1, clientIdentifier: 'LM Studio', clientPasskey: 'LM Studio' }, i1, i2);
  const transport = GenericClientTransport.createFactory(r1, r2, chan);
  const iface = createMultiplexedNGSessionsBackendInterface();
  const client = new ClientPort(iface, transport, {});
  ```
  The passkey is the literal string "LM Studio" (it is in the bundle; not a
  secret). The NAMESPACE is `multiplexedNGSessions` (not `ngSessions` - that
  one hosts only local helper endpoints and answers "Unknown RPC endpoint").
- Scope object for ALL endpoints:
  `{ device: {"type":"local"}, projectIdentifier: "<project-uuid>" }`
  (projectIdentifier must be a real project UUID string; '' is rejected).
- Projects live in `C:\Users\Kyle\.lmstudio\apps\bionic\projects\<uuid>`; the
  session working directory inside a project is
  `.../projects/<uuid>/workspace`. To map a session cwd to a project, scan
  that projects dir and match `workspace` (or the project root) against the
  cwd. If the cwd is not inside any Bionic project, emit a clear
  extension_error telling the user to open that folder in Bionic first.
  (This project's uuid, for your tests: d49037d8-47f4-5808-9028-c707de117f8f)
- Client API: `client.createSignal(name, scope)` -> `.subscribe(fn)` /
  `.get()`; `client.callRpc(name, params)` -> Promise;
  `client.createChannel(name, ...)` for bidirectional streams.
- Endpoint surface (76 total; the ones you need):
  - RPC: `createSession`, `appendUserMessageAndRunUntilWaiting`,
    `interruptSession`, `submitElicitationResponse`, `findSessions`,
    `readSessionTranscript`, `getChatEntriesPage`, `retrySessionNow`,
    `importImageFromBase64` (later phase), `deleteSession`
  - SIGNALS: `sessionsList`, `sessionDetails`, `sessionRunState`,
    `sessionRunStates`, `sessionLiveState`, `activeElicitation`,
    `queuedUserTurns`, `contextEstimation`
  - CHANNELS: `watchSessionObservationOutbox`, `watchSession`,
    `followSessionTranscript`, `downloadFileReference`
- IMPORTANT: before calling any RPC, read its parameter schema from the
  interface object (e.g. `iface.rpcEndpoints.get('appendUserMessageAndRunUntilWaiting').parameter`)
  and introspect the zod schema (it has `_zod.def`, `.shape`, `.safeParse`).
  Build the request to satisfy it, and use `.safeParse` to validate before
  calling. This keeps you working across Bionic updates even when field names
  shift. Do the same for signal creationParameter and channel parameters.
- Verified working (the reference script `bridge/bionic-reference.mjs` in this
  folder does exactly this and prints the live session list - run it to see a
  successful attach):
  `createSignal('sessionsList', scope).subscribe(fn)` fires within ~1s with
  `{orderedSessionIds, itemsBySessionId}` containing real session objects.

## Bionic -> pi-records mapping (your core job)

| Bionic side | Emit as |
|---|---|
| Run starts (after createSession/append...Run) | `agent_start`, then `turn_start` |
| Assistant text chunks (followSessionTranscript or sessionLiveState deltas) | `message_update` text_delta |
| Reasoning/thinking chunks (if present in transcript entries) | `message_update` thinking_delta |
| Tool call begins (observation outbox / live state) | `toolcall_start` then `tool_execution_start` with args |
| Tool live output | `tool_execution_update` |
| Tool finishes | `tool_execution_end` (isError, durationMs, result text) |
| Agent asks a question (activeElicitation signal becomes non-empty) | `extension_ui_request` (confirm for yes/no, select with options, input for text) |
| Bridge answers (extension_ui_response on stdin) | call `submitElicitationResponse` with the mapped answer |
| Run finished (sessionRunState -> waiting/idle) | flush pending deltas, `agent_settled` |
| Interrupted (your interruptSession took effect) | `agent_settled` with `aborted:true` |
| stdin `abort` | `callRpc('interruptSession', ...)` (validate params against schema) |
| stdin `prompt` while running | send it queued/steered: use `enqueueUserTurn` or `appendUserDraftAndRunUntilWaiting` if the schema fits, else interrupt-then-send like the bridge's steer path |
| Bionic errors / RPC rejections | `extension_error` or `response` with a clear message |

Introspect the actual payload shapes (observation outbox packet schema,
elicitation schema, transcript entry shapes) at runtime from the schemas in
the interface (module exporting `ngSessionObservationOutboxPacketSchema`,
`ngSessionTranscript...Schema` etc. - discover by name the same way). Do not
guess field names; read them off the live schemas.

## Live test environment (right now, this machine)

- Bionic is RUNNING with the debug port open (127.0.0.1:9222). Do not kill it.
  Do not launch another Bionic instance (it will just focus the existing one).
- Node v24 is on PATH (global WebSocket available). The bridge is
  dependency-free Node 18+ ESM (.mjs) - keep it that way, no npm packages.
- Windows machine; the bridge already handles Windows paths/shims.
- Test project: cwd `C:\Users\Kyle\.lmstudio\apps\bionic\projects\d49037d8-47f4-5808-9028-c707de117f8f\workspace`
  (uuid d49037d8-47f4-5808-9028-c707de117f8f).
- Test prompt (harmless, no tools expected):
  "Reply with exactly this line and nothing else: BRIDGE TEST OK. Do not use any tools."
- Bionic sessions are visible in the app and on disk; creating one test
  session is fine. Prefer giving it a recognizable name if the createSession
  schema allows a title (e.g. "Harness Remote E2E test").
- Keep Bionic's own console output out of your stdout; your driver's stderr is
  where your diagnostics go.

## Code style

Match the existing bridge: plain functions, no classes, no dependencies,
`const`/arrow style, terse comments explaining non-obvious protocol bits,
Windows-safe. The driver should be readable in one sitting (~400-800 lines).
Fail loud and early with specific messages (the user is non-technical about
internals; tell them what to do, e.g. "start Bionic with the debug port").

## Out of scope (phase 2)

Images to Bionic, model picker integration, project auto-creation, file
downloads, side chats, multi-project. Do not build these; leave clean seams
(functions that take the client + scope) so they can be added later.

## Before you finish

- Run `node bridge/bionic-e2e.mjs` until it prints E2E PASS.
- Run `node bridge/harness-bridge.mjs --print-config` and confirm bionic is
  listed and nothing else changed.
- Re-read your driver once for: leaked awaits, unhandled promise rejections,
  timers left running after abort, stdout pollution (no console.log of
  non-JSON), and Windows path issues.
