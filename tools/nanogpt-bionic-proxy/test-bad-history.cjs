#!/usr/bin/env node
"use strict";
/** Live test: a history with empty assistant shells must NOT come back as
 *  invalid_assistant_message. 402 (empty balance) or 200 both prove the
 *  sanitizer dropped the bad entries before forwarding. */
const fs = require("node:fs");
const path = require("node:path");
try {
  for (const line of fs.readFileSync(path.join(__dirname, ".env"), "utf8").split(/\r?\n/)) {
    const m = line.match(/^\s*([A-Z_][A-Z0-9_]*)\s*=\s*(.+?)\s*$/);
    if (m && !(m[1] in process.env)) process.env[m[1]] = m[2].replace(/^['"]|['"]$/g, "");
  }
} catch { /* env only */ }
const BASE = process.env.BASE_URL || "http://127.0.0.1:8789";
const TOKEN = process.env.PROXY_TOKEN || "";
if (!TOKEN) { console.error("FAIL: PROXY_TOKEN not set"); process.exit(1); }

async function main() {
const res = await fetch(`${BASE}/v1/chat/completions`, {
  method: "POST",
  headers: { Authorization: `Bearer ${TOKEN}`, "Content-Type": "application/json" },
  body: JSON.stringify({
    stream: false,
    reasoning_effort: "low",
    max_tokens: 32,
    messages: [
      { role: "user", content: "First question" },
      { role: "assistant", content: "" },                                   // the messages[63] pattern
      { role: "assistant", content: null },                                 // another empty shell
      { role: "tool", tool_call_id: "ghost", content: "orphaned result" },  // orphan of a dropped assistant
      { role: "assistant", content: "Recovered answer" },
      { role: "user", content: "Reply with exactly: sanitized-ok" },
    ],
  }),
});
const text = await res.text();
console.log("status:", res.status);
console.log("body:", text.slice(0, 600));
if (text.includes("invalid_assistant_message")) {
  console.error("FAIL: empty assistant shells still reached upstream");
  process.exit(1);
}
if (res.status === 402 || res.status === 200) {
  console.log("PASS: bad history was sanitized (upstream accepted the shape)");
} else {
  console.error(`FAIL: unexpected status ${res.status}`);
  process.exit(1);
}
}
main().catch((e) => { console.error("FAIL:", e.message); process.exit(1); });
