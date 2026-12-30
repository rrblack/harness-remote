# Bionic MCP — OpenCode (DeepSeek planner) -> Bionic local workers

An MCP server that lets OpenCode delegate coding work to Bionic sessions
running local Basalt models. The planner stays in OpenCode (DeepSeek via
OpenCode Go); workers run here, in Bionic, on the PC.

```
OpenCode (DeepSeek planner/reviewer)
   -> MCP (this) -> bionic-driver.mjs -> Bionic (CDP) -> Basalt (local)
```

Go never touches Bionic: it only pays for the planner. The MCP talks to
Bionic locally over `bionic-driver.mjs`'s stdin/stdout RPC, so no
`x-opencode-session` header is needed (that requirement is only for
calling Go models directly from a harness).

## Tools

| Tool | Purpose |
|---|---|
| `bionic_list` | Projects, chats (id/name/model/running), enabled external model chip names |
| `bionic_start_worker` | New chat (`--create-in`) or attach to an existing one; pins `model`/`effort` via `BIONIC_NEW_MODEL`/`BIONIC_NEW_EFFORT`; optional initial prompt |
| `bionic_send` | Fire-and-forget prompt |
| `bionic_send_and_wait` | Send + block until `agent_settled`; returns final text + condensed tool log (name, isError, durationMs) |
| `bionic_status` | State, session id, current-turn tail |
| `bionic_abort` | Stop the current run (session stays open) |
| `bionic_close` | Kill the driver child (the Bionic chat stays in the app) |

## Rules baked in

- **Max 4 workers**, all on the **same model** (Basalt serves 4 workers
  sharing one loaded model). Starting a worker with a different model
  while workers are active is refused — wait for them to finish or
  close them first. Override with `BIONIC_MCP_MAX_WORKERS`.
- Workers run under the same Bionic shell-mode/guard plumbing as
  bridge sessions. The MCP deliberately has no `allowAll` shortcut.
- Prerequisite: Bionic running with `--remote-debugging-port`
  (`bionic.port` in `~/.harness-remote/config.json`, default 9223).
  If CDP is down, tools fail cleanly instead of hanging.

## Config (OpenCode)

```jsonc
// opencode.jsonc
{
  "$schema": "https://opencode.ai/config.json",
  "mcp": {
    "bionic": {
      "type": "local",
      "command": ["node", "C:\\Users\\Kyle\\Documents\\AI Projects\\Remote Access App\\tools\\bionic-mcp\\server.mjs"]
    }
  }
}
```

## Env

- `BIONIC_DRIVER` — path to `bionic-driver.mjs` (default: `../bionic-driver.mjs`
  relative to this file, which works from `tools/bionic-mcp/`)
- `BIONIC_CDP_PORT` — override the debug port from `~/.harness-remote/config.json`
- `BIONIC_MCP_MAX_WORKERS` — default 4

## Test

```powershell
node test-mcp.cjs
```

Needs Bionic running with its debug port. Checks initialize, `tools/list`,
and a live `bionic_list`.
