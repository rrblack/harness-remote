#!/usr/bin/env node
"use strict";
/** Smoke test: /health, /v1/models, unauth 401, then a real cheap chat call. */
const fs = require("node:fs");
const path = require("node:path");
try {
  for (const line of fs.readFileSync(path.join(__dirname, ".env"), "utf8").split(/\r?\n/)) {
    const m = line.match(/^\s*([A-Z_][A-Z0-9_]*)\s*=\s*(.+?)\s*$/);
    if (m && !(m[1] in process.env)) process.env[m[1]] = m[2].replace(/^['"]|['"]$/g, "");
  }
} catch { /* env only */ }

const BASE = process.env.BASE_URL || "http://127.0.0.1:8792";
const TOKEN = process.env.PROXY_TOKEN || "";
const fail = (msg) => { console.error("FAIL:", msg); process.exit(1); };

async function main() {
  const health = await fetch(`${BASE}/health`).then((r) => r.json()).catch((e) => fail(`/health unreachable: ${e.message}`));
  console.log("health:", health);
  if (!health.ok) fail("health.ok is false");

  const models = await fetch(`${BASE}/v1/models`).then((r) => r.json()).catch((e) => fail(`/v1/models unreachable: ${e.message}`));
  console.log("models:", models.data?.map((m) => m.id));
  if (!models.data?.some((m) => m.id === "deepseek-v4.1-flash")) fail("deepseek-v4.1-flash not listed");

  const unauth = await fetch(`${BASE}/v1/chat/completions`, {
    method: "POST", headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ messages: [{ role: "user", content: "hi" }] }),
  });
  console.log("unauth status:", unauth.status, "(expect 401)");
  if (unauth.status !== 401) fail("expected 401 without token");

  if (!TOKEN) fail("PROXY_TOKEN not set -- fill .env first");
  if (!health.upstreamConfigured || String(process.env.OPENCODE_API_KEY || "").startsWith("PASTE_")) {
    console.warn("WARN: OPENCODE_API_KEY not set on proxy -- chat call will 502. Paste the key into .env and restart the proxy.");
    process.exit(2);
  }

  const t0 = Date.now();
  const res = await fetch(`${BASE}/v1/chat/completions`, {
    method: "POST",
    headers: { Authorization: `Bearer ${TOKEN}`, "Content-Type": "application/json" },
    body: JSON.stringify({
      stream: false,
      model: "deepseek-v4.1-flash",
      messages: [{ role: "user", content: "Reply with exactly: proxy-ok" }],
      reasoning_effort: "low",
      max_tokens: 32,
    }),
  });
  const elapsed = Date.now() - t0;
  const text = await res.text();
  console.log(`chat status: ${res.status} in ${elapsed}ms`);
  if (!res.ok) fail(`chat failed: ${text.slice(0, 500)}`);
  const json = JSON.parse(text);
  console.log("content:", String(json.choices?.[0]?.message?.content ?? "").slice(0, 200));
  console.log("usage:", json.usage ?? "(none)");
  console.log("PASS");
}

main().catch((e) => fail(e.message));
