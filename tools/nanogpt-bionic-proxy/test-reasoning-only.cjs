#!/usr/bin/env node
"use strict";
/** Live test for the messages[63] shape: {role:"assistant", reasoning_content}
 *  with NO content field. Must reach upstream as a 200, not a 400. */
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
        { role: "assistant", reasoning_content: "The user asked a question. I should think about it briefly and then answer in the next turn." },
        { role: "user", content: "Reply with exactly: reasoning-ok" },
      ],
    }),
  });
  const text = await res.text();
  console.log("status:", res.status);
  console.log("body:", text.slice(0, 600));
  if (res.status === 200 && text.includes("reasoning-ok")) console.log("PASS: reasoning-only assistant accepted");
  else { console.error("FAIL"); process.exit(1); }
}
main().catch((e) => { console.error("FAIL:", e.message); process.exit(1); });
