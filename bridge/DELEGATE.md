# Delegating to Claude from Bionic (visible in the app and in the Bionic chat)

Use `delegate.mjs` (this folder). It runs Claude as a normal **vibe session through the Harness Bridge**,
so the run shows live in the phone app / bridge page, and every `wait` prints Claude's new thinking,
tool calls and replies into the Bionic chat. Do NOT launch `claude_cli.py` detached with a watchdog
script any more: those runs only write log files and are invisible.
The harness now blocks `--json` itself (it refuses with a pointer here; `VIBE_ALLOW_JSON=1` overrides
for debugging only), so the invisible path is closed at the harness level too.

```
cd "C:\Users\Kyle\Documents\Claude Projects\Remote Access App"
node delegate.mjs start --cwd "<folder Claude works in>" --prompt-file "<prompt.txt>" --model opus --effort high --title "<short title>"
   -> SESSION <id>
node delegate.mjs wait <id>          # blocks up to 100 s, prints what is new
   exit 0 for DONE / RUNNING / WAITING / KILLED (act on the printed state line: RUNNING = call wait again) | 1 = hard error
node delegate.mjs result <id>        # final reply of the last turn
node delegate.mjs send <id> --prompt "<follow-up>"   # next turn, same session (keeps context)
node delegate.mjs stop <id>
```

- Watchdog policy is built in: no activity for 300 s (`--idle`) -> stop. A tool call still running counts as
  activity. There is NO total time cap; keep calling `wait` until the state line says DONE, WAITING or KILLED.
- Permissions are auto (same as the old `-y`). Effort low|medium|high; models haiku|sonnet|opus|fable.
- Thinking is visible because claude_cli.py now requests `thinking.display = "summarized"` (the 5.5 API
  default is "omitted", which streamed empty thinking).
- Output per wait is capped (`--think-cap 2000`, `--text-cap 6000` chars) to protect Bionic's context; the
  app always has the full stream.
- Needs the bridge running on this PC (port and token from ~\.harness-remote\config.json).

## Watch it live on the PC (no polling needed)

The bridge serves a live web UI at `http://127.0.0.1:8787`. Every session (vibe, pi, bionic) shows there with
the full thinking, tool calls and replies, updating as they happen.

- In Bionic desktop, open it in the in-app browser (`open_url_in_app_browser` with
  `http://127.0.0.1:8787/#s=<SESSION ID>`). It appears as a tab next to the chat, so Kyle can watch Claude work directly
  instead of waiting for relayed summaries.
- `wait` then has ONE job: detect when the turn ends. Each `wait` blocks up to 100 s, so call it a few times
  at most per turn, not in a tight loop. Do not spam waits to "watch" the run; the pane is the live view.
- On the phone, the app already shows the same live stream.
