# Task: Phase 2 — the 5 Bionic limitations + the vibe (Claude API) harness

Two approved pieces of work. Build each, verify each on the real machine, keep
the existing presets and both E2Es passing.

## Ground truth (verified live 2026-10-18, Bionic 1.1.8+10, port 9222 open)

- Node v24 (global WebSocket). Python 3.14 via `py` ONLY (bare `python` is a
  broken pyenv shim on this machine). Windows. Bridge stays dependency-free.
- `node bridge/bionic-driver.mjs --list` works right now: the driver attaches,
  and the session RPCs it depends on (createSession, append...Run,
  interruptSession, submitElicitationResponse, enqueueUserTurn,
  getChatEntriesPage, deleteSession) all exist.
- Endpoint shapes read off the live zod schemas (bridge/.probe15.mjs,
  bridge/.probe16.mjs; extracted in bridge/_probe_extract.txt):
  - importImageFromBase64: {device, projectIdentifier, base64, fileName?}
  - importImageFromPath:  {device, projectIdentifier, absoluteFilePath}
  - importFileAttachmentFromBase64: {device, projectIdentifier, base64, fileName?}
  - renameSession:        {device, projectIdentifier, sessionId, sessionName}
  - moveSessionToProject: {device, projectIdentifier, sessionId, destinationProjectIdentifier}
  - copySessionToProject: same as move
  - createSideChat:       {device, projectIdentifier, sessionId, chatEntryId, draft?, isTemporary?}
  - promoteTemporarySession: {device, projectIdentifier, sessionId}
  - forkSession: {device, projectIdentifier, sessionId, chatEntryId?, messageIdentifier?, inferenceConfig?, isTransient?, readOnly?, sessionName?}
  - createSession request also carries modelSpecifier + inferenceConfig.
  - message parts union (appendUserMessageAndRunUntilWaiting) includes
    {type:"image", fileName, mimeType, fileSha256Base64, widthPx, heightPx,
    blurhash, originalFileSha256Base64?} and {type:"fileAttachment", fileName,
    fileSizeBytes, fileSha256Base64}.
  - model selection lives in createBionicSettingsBackendInterface:
    beginModelSelectionPreferenceUpdate (no params) -> {selectionId?, windowKey?}
    (READ THE RETURN SHAPE LIVE before using it);
    completeModelSelectionPreferenceUpdate {modelSpecifier:{type:"indexed",
    indexedModelIdentifier}|{type:"cloudInference",model}, selectionId, windowKey};
    recordModelSelectionPreference {modelSpecifier, windowKey}.
  - createUserModelDefaultConfigBackendInterface.createVirtualModelFromIndexedModel
    {indexedModelIdentifier, publisher?, name?}.

## Part A — vibe harness (the Claude API caller) as a bridge harness

`C:\Users\Kyle\Documents\Claude Projects\Coding Harness\claude_cli.py` is
Kyle's stdlib-only agentic harness (tools, subagents, prompt caching, effort).
Make the phone able to talk to it, i.e. to the Claude API directly.

1. Add a `--rpc` mode to claude_cli.py that speaks the pi RPC wire protocol
   (see bridge/bionic-task-spec.md "Wire protocol" — same records). Rules:
   - LONG-LIVED process: the bridge spawns it once per session and sends
     prompts over stdin over time. It must NOT exit after a turn.
   - stdin: prompt (message, images:[{data,mimeType}]), abort,
     extension_ui_response (id, confirmed|value|cancelled), set_thinking_level.
   - stdout: ONLY JSON records (agent_start, turn_start, message_update
     text_delta/thinking_delta/toolcall_start/toolcall_delta,
     tool_execution_start/update/end, agent_settled, extension_ui_request,
     response, note). Everything else to stderr.
   - Multi-turn: keep the conversation in process memory. Persist per
     --session-id so a bridge restart continues the same chat (like pi's
     session id). Default effort high, model opus (Kyle: "use opus 5.5 on
     high when needed"); overridable via flags/records.
   - Images: the Claude API takes base64 image blocks natively; send them in
     the user message (type image, source base64).
   - Confirmations: when a tool would confirm (run_shell, write_file,
     non-GET http_request) and it is not yolo, emit extension_ui_request
     (select: "Yes, run it" / "Yes, and allow all this session" / "No") and
     wait for extension_ui_response. cancelled == No.
   - Abort: stop the current run, emit agent_settled {aborted:true}. The
     bridge then sends the next prompt itself (afterAbort path) — do not
     invent a second mechanism.
   - Effort: set_thinking_level maps off->none, minimal/low->low,
     medium->medium, high/xhigh/max->high.
   - Thread so aborts and answers are read while the model streams.
2. Add a preset to harness-bridge.mjs PRESETS:
   - id `vibe`, name `Vibe (Claude API)`, mode `rpc`, command `py`,
     args: [absolute path to claude_cli.py, `--rpc`, `-d`, `{cwd}`,
     `--session-id`, `harness-remote-{session}`, `-m`, `opus`, `-e`, `high`,
     `-t`, `65536`, `{thinkingArgs}`-equivalent NOT needed (bridge sends
     set_thinking_level live)].
   - Do NOT set requiresModel (it is a Claude API model, not a local one; the
     app hides the local-model picker). Set `effort: true` so the app's
     effort picker works (bridge already routes set-effort -> set_thinking_level).
   - `unavailableReason` must find `py` on PATH (it does).
   - Description: "Kyle's Claude API harness (claude_cli.py): opus 5.5, high
     effort, tools and subagents, prompt caching. Uses your Anthropic key."
3. Verify:
   - `node bridge/harness-bridge.mjs --print-config` lists `vibe` available.
   - A real end-to-end: create a vibe session through the bridge code path
     (or drive the driver directly with stdin records), send a harmless
     prompt, see streamed text + agent_settled, then a tool prompt that
     triggers a confirm card and answer it, then abort.
   - Existing presets unchanged; both existing E2Es still pass.

## Part B — the 5 Bionic limitations

All in bridge/bionic-driver.mjs (new one-shot + attach modes and/or driver
RPCs) + small bridge messages in harness-bridge.mjs + app wiring.

1. Photos: driver accepts images in the prompt (bridge already forwards
   {images:[{data,mimeType}]} for rpc sessions). For each: call
   importImageFromBase64 (validate against schema), read the returned image
   fields, and append an image part to the message. Stop failing with
   "Images are not supported in Bionic mode yet".
2. Rename: driver one-shot `--rename <projectId> <sessionId> <name>` calling
   renameSession; bridge message `bionic-rename`.
3. Move: driver one-shot `--move <projectId> <sessionId> <destProjectId>`
   (moveSessionToProject); bridge message `bionic-move`. The app needs the
   destination project list (bionic-list already has it).
4. Side chat: driver one-shot `--side-chat <projectId> <sessionId>
   <chatEntryId> [draft]` calling createSideChat; bridge message
   `bionic-side-chat`. The app needs the chatEntryId of the message to branch
   from — get it from the entry data when available; if the app cannot
   identify one, branch from the latest user entry.
5. Model + effort picker: probe the live
   begin/completeModelSelectionPreferenceUpdate flow first (it may require a
   windowKey or a UI surface; if it cannot be driven headlessly, fall back to
   "new session with the chosen model" via createSession
   request.modelSpecifier, and say so in the README). Effort maps to
   inferenceConfig.reasoningLevel where the schema allows it. Bridge messages
   `bionic-set-model` / `bionic-set-effort` (or one combined message).
6. File downloads: the bridge already serves the web page over HTTP. Add a
   token-authenticated GET endpoint (e.g. /file?path=<url-encoded>, roots
   checked with the same insideRoots()) that streams a file from a Bionic
   project workspace so the phone can save attachments/outputs. App: a
   download action on file parts. (If the app cannot identify file parts
   cleanly, at minimum serve the endpoint and document it; keep it safe.)

## App (android/) — no new dependencies

- Show the 5 features in the Bionic session UI (send photos; rename; move;
  side chat; model/effort picker) and the `vibe` harness in the session list
  (it is just a harness, so the existing picker already lists it).
- Keep the existing pairing, outbox, and reconnect behavior intact.

## Definition of done

- `node bridge/harness-bridge.mjs --print-config` lists bionic AND vibe, both
  available.
- `node bridge/bionic-e2e.mjs` and `node bridge/bionic-app-e2e.mjs` still
  print PASS.
- A new `bridge/phase2-e2e.mjs` passes: rename a throwaway chat, create a
  side chat, import a tiny image and confirm it is attached, move the chat to
  another project, and a vibe session answers a prompt.
- `cd android && gradlew assembleDebug` (JDK 17/21, ANDROID_HOME set) builds.
- README: remove the implemented items from "Not supported yet"; document
  vibe (where the key comes from, that it spends Claude credits) and any
  limitation that remains.
- No em dashes in user-facing strings. Nothing on driver stdout but JSON.

## Live test environment

- Bionic running, port 9222. Do not kill it or launch a second instance.
- Throwaway project for tests: "Harness Remote E2E" (92e1c081-21ac-4a5c-
  8cc8-21660c684e19). Create new chats there; do not touch Kyle's real chats.
- Claude key: C:\Users\Kyle\Documents\Claude Projects\Coding
  Harness\anthropic_key.txt (still needs rotation — remind Kyle).

## Code style

Match the existing bridge/driver: plain functions, no dependencies, terse
comments on protocol bits, Windows-safe, fail loud with "what to do"
messages. Claude CLI stays stdlib-only Python.
