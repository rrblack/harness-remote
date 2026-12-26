# Bionic CDP Driver Spec (proven working, 2026-10-17)

Driving Bionic's own agent from outside, via its Electron debug port. Verified live against
Bionic 1.1.8+10 (Electron 43.1.0, Chrome 150). All facts below were confirmed by real calls,
not guesses.

## Preconditions

Bionic must be launched with `--remote-debugging-port=<port>` (see bionic-cdp-test.cmd in this
folder). The port is `bionic.port` in `~/.harness-remote/config.json`; the fleet default is 9223
since 2026-12-26 (a dead Bionic process kept 9222 bound, zombie socket). A second instance cannot
open the port while one is running (single-instance lock), so the running instance itself must be
started with the flag.

- `http://127.0.0.1:<port>/json/version` - browser info + ws debugger URL
- `http://127.0.0.1:<port>/json/list` - page targets; the agent window is
  `file:///.../renderer/index.html#/agent`, connect to its `webSocketDebuggerUrl`
- Use Chrome DevTools Protocol `Runtime.evaluate` with `returnByValue: true, awaitPromise: true`

## The bridge (renderer -> main IPC)

- Exposed on window as `window.lmsHostedEnv` with one method: `getApiIpcTunnel`
- Call shape (copied from Bionic's own renderer code):
  `lmsHostedEnv.getApiIpcTunnel(namespace, {authVersion:1, clientIdentifier:"LM Studio", clientPasskey:"LM Studio"}, writer1, writer2)`
- `clientPasskey` is the literal string "LM Studio" (appears 2x in the bundle). Not a secret.
- Returns a channel object; wrap with `GenericClientTransport.createFactory(reader1, reader2, channel)`

## Namespaces (two different things, same name family)

- `ngSessions` = local client helpers only (revokeSessionPermissions, importImageFromPath,
  connectElicitation, transmute, replay, navigate, close, launchApp, openInVSCode, ...).
  Built from webpack module 94093.
- `multiplexedNGSessions` = the FULL session management API (createSession, findSessions,
  appendUserMessageAndRunUntilWaiting, sessionsList, followSessionTranscript, ...).
  Built from webpack module 10102 (`createMultiplexedNGSessionsBackendInterface`, self-contained).
  This is the one to use. Calling its endpoints against `ngSessions` returns
  "Unknown RPC endpoint".

## Webpack module IDs (Bionic 1.1.8+10; these WILL change on updates)

| ID    | Exports |
|-------|---------|
| 10102 | createMultiplexedNGSessionsBackendInterface |
| 94093 | createNGSessionsBackendInterface (local helpers) |
| 35258 | createSharedNGSessionsBackendInterface(param), createRemoteSafeNGSessionsBackendInterface(param), all zod schemas |
| 80070 | ClientPort, GenericClientTransport, AuthenticatedWsClientTransport, WsClientTransport |
| 93544 | BufferedEvent |
| 61829 | localDeviceLocation ({type:"local"}), deviceLocationSchema, projectLocationSchema |

## Reaching the webpack runtime from the page

`window.webpackChunklm_studio` is the chunk array. Push ONE argument, a 3-element array
`[chunkIds, modules, executeFn]`. The executeFn receives `__webpack_require__`:

```js
let req;
window.webpackChunklm_studio.push([['__unique'], {}, (r) => { req = r; }]);
req(10102).createMultiplexedNGSessionsBackendInterface
```

Gotcha: each chunk id is single-use. The runtime marks it resolved after the first push,
so reusing an id silently skips your callback. Use a fresh id per evaluate call.

## Client construction (proven)

```js
const dev = req(61829);
const scope = { device: dev.localDeviceLocation, projectIdentifier: '<project-uuid>' };
// projectIdentifier must be a real project UUID string; '' is rejected
// ("Invalid project identifier: "). Projects live under
// C:\Users\Kyle\.lmstudio\apps\bionic\projects\<uuid>
const iface = req(10102).createMultiplexedNGSessionsBackendInterface();
const { ClientPort, GenericClientTransport } = req(80070);
const { BufferedEvent } = req(93544);
const [r1, i1] = BufferedEvent.create();
const [r2, i2] = BufferedEvent.create();
const chan = window.lmsHostedEnv.getApiIpcTunnel('multiplexedNGSessions',
  { authVersion: 1, clientIdentifier: 'LM Studio', clientPasskey: 'LM Studio' }, i1, i2);
const transport = GenericClientTransport.createFactory(r1, r2, chan);
const client = new ClientPort(iface, transport, {});
```

## Client API

- Signals: `client.createSignal(name, scope)` -> `.subscribe(fn)`, `.get()`
- RPC: `client.callRpc(name, params)` -> Promise
- Channels: `client.createChannel(name, ...)` (bidirectional streams)

## multiplexedNGSessions endpoint surface (76 endpoints)

RPC (50): createSession, findSessions, readSessionTranscript, readMessage,
getChatEntriesPage, appendUserMessageAndRunUntilWaiting, appendUserDraftAndRunUntilWaiting,
sendUserDraft, enqueueUserTurn, scheduleUserTurn, ensureRunningUntilWaiting,
interruptSession, retrySessionNow, rollbackSession, forkSession, createSideChat,
deleteSession, renameSession, setSessionPinned, markSessionRead, setSessionArchived,
copySessionToProject, moveSessionToProject, getCurrentHeadEntryId,
getSessionQueuedInputSnapshots, getAttachmentImageDataUrl, getImageDataUrl,
importImageFromBase64, importFileAttachmentFromBase64,
setBionicComposerDraftDocument, setBionicComposerDraftDocumentIfEmpty,
submitElicitationResponse, enqueueModuleSlashCommand, runModuleSlashCommand,
submitModuleSlashCommandInitialElicitationResponse, updateModuleSlashCommandInitialElicitationDraft,
reopenModuleSlashCommandInitialElicitation, cancelModuleSlashCommandInitialElicitationEdit,
removeQueuedUserTurn, setQueuedUserTurnSteering, markQueuedUserTurnBeingEdited,
unmarkQueuedUserTurnBeingEdited, saveQueuedUserTurnEditDraft,
setSessionPresentationStyle, addRoomParticipantSubscription,
removeRoomParticipantSubscription, promoteTemporarySession

SIGNALS (15): sessionsList, sessionDetails, sessionRunState, sessionRunStates,
sessionLiveState, activeElicitation, queuedUserTurns, contextEstimation, sessionResources,
registeredModules, createSessionProgramResolution, composerSearch, querySessions, imageDataUrl

CHANNELS (4): watchSessionObservationOutbox, watchSession, followSessionTranscript,
downloadFileReference

Writable signals (7) exist too; introspect via `iface.writableSignalEndpoints`.

## Scope shape

All endpoints take `{ device, projectIdentifier }`:
- `device`: `{ type: "local" }` (from module 61829 `localDeviceLocation`)
- `projectIdentifier`: real project UUID (string, min 1). This project:
  d49037d8-47f4-5808-9028-c707de117f8f

## Verified working (driver15)

`createSignal('sessionsList', scope).subscribe(fn)` fired within ~1s and delivered the full
live state: `orderedSessionIds` (35+ sessions) + `itemsBySessionId` with per-session
{sessionId, sessionName, modelSpecifier, inferenceConfig, workingDirectory,
runState, contextEstimation, queuedInputCount}.

## Mapping to Harness Remote bridge protocol

| Bridge concept | Bionic endpoint |
|---|---|
| list sessions | `sessionsList` signal |
| create session | `createSession` RPC (param schema: bionicCreateSessionRequestSchema in 35258) |
| send message + run | `appendUserMessageAndRunUntilWaiting` RPC |
| live output | `followSessionTranscript` channel + `sessionLiveState`/`sessionRunState` signals |
| needs input (y/n) | `activeElicitation` signal + `submitElicitationResponse` RPC |
| stop | `interruptSession` RPC |
| history | `readSessionTranscript`, `readMessage`, `getChatEntriesPage` |
| file output | `downloadFileReference` channel |

## Build plan for the bridge preset

1. `bionic-driver.mjs` (long-lived Node process, like the pi RPC mode):
   - attach CDP, build the client once, keep it alive
   - speak the bridge's existing JSON protocol over stdin/stdout or ws
   - map the table above
2. Config entry in `~/.harness-remote/config.json`:
   `{ "id": "bionic", "name": "Bionic", "mode": "rpc", "command": "node",
      "args": ["<this-folder>/bionic-driver.mjs", "{cwd}", "{project}"] }`
3. Bionic must stay launched with the debug flag. Options: a `start-bionic-debug.cmd`
   Kyle double-clicks, or the bridge launches Bionic itself when a bionic session is created.

## Fragility (the maintenance cost)

- Webpack module IDs (10102, 80070, 93544, 61829, 94093) are build-specific; a Bionic update
  can change them. Mitigation: the driver should DISCOVER them by scanning `req.m` factories
  for the export names (createMultiplexedNGSessionsBackendInterface, ClientPort,
  BufferedEvent, localDeviceLocation) instead of hard-coding IDs.
- The lmsHostedEnv key, passkey string, and endpoint names are also app-internal; any of
  them can move.
- Endpoint count/names should be re-verified after each Bionic update.
