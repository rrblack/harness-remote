#!/usr/bin/env node
"use strict";
/**
 * OpenCode Go proxy for Bionic.
 *
 * Bionic's external-api-models.json entries cannot send custom headers, but
 * OpenCode Go REQUIRES a stable x-opencode-session header on every request
 * (routing + prompt caching; missing it is a 400). This local forwarder
 * holds the Go API key, derives a stable session id from the request's
 * opening messages, sanitizes Bionic's message history (empty assistant
 * shells -> invalid_assistant_message), and maps Bionic reasoning levels
 * onto Go's effort tiers.
 *
 *   Bionic -> http://127.0.0.1:8792/v1 (this proxy) -> opencode.ai/inference/go
 *
 * Cloud API only. Binds 127.0.0.1 only -- do NOT expose publicly.
 */
const http = require("node:http");
const fs = require("node:fs");
const path = require("node:path");
const crypto = require("node:crypto");
const { sanitizeMessages } = require("./sanitize-messages.cjs");

loadEnv(path.join(__dirname, ".env"));

function loadEnv(file) {
  try {
    for (const raw of fs.readFileSync(file, "utf8").split(/\r?\n/)) {
      const line = raw.trim();
      if (!line || line.startsWith("#")) continue;
      const i = line.indexOf("=");
      if (i < 0) continue;
      const key = line.slice(0, i).trim();
      let value = line.slice(i + 1).trim();
      if ((value.startsWith('"') && value.endsWith('"')) ||
          (value.startsWith("'") && value.endsWith("'"))) value = value.slice(1, -1);
      if (!(key in process.env)) process.env[key] = value;
    }
  } catch { /* no .env; rely on process env */ }
}

const HOST = "127.0.0.1";
const PORT = Number(process.env.PORT || 8792);
const UPSTREAM = process.env.OPENCODE_GO_UPSTREAM_URL ||
  "https://opencode.ai/inference/go/openai/v1/chat/completions";
const DEFAULT_MODEL = process.env.OPENCODE_GO_DEFAULT_MODEL || "deepseek-v4.1-flash";
const MODELS = (process.env.OPENCODE_GO_MODELS || "deepseek-v4.1-flash").split(",").map((s) => s.trim()).filter(Boolean);
const DEFAULT_EFFORT = process.env.DEFAULT_REASONING_EFFORT || "low";
const MAX_OUTPUT = clampInt(process.env.MAX_OUTPUT_TOKENS, 32768, 1, 262144);
const TIMEOUT_MS = Number(process.env.UPSTREAM_TIMEOUT_MS || 180000);

function clampInt(v, def, min, max) {
  const n = Number(v);
  if (!Number.isFinite(n)) return def;
  return Math.min(max, Math.max(min, Math.floor(n)));
}
function clampNum(v, def, min, max) {
  const n = Number(v);
  if (!Number.isFinite(n)) return def;
  return Math.min(max, Math.max(min, n));
}
// Go's DeepSeek V4.1 Flash exposes effort low|high|max only. Bionic's
// off|low|medium|high|xhigh fold onto those; "off" cannot disable
// reasoning, so it lands on low (the cheapest tier).
function mapEffort(v) {
  if (v === "off" || v === "low" || v === "minimal") return "low";
  if (v === "medium" || v === "high") return "high";
  if (v === "xhigh" || v === "max") return "max";
  return undefined;
}
function authorized(req) {
  const token = process.env.PROXY_TOKEN;
  if (!token) return false;
  const h = req.headers.authorization || "";
  const given = h.startsWith("Bearer ") ? h.slice(7) : "";
  if (!given || given.length !== token.length) return false;
  return crypto.timingSafeEqual(Buffer.from(given), Buffer.from(token));
}
function sendJson(res, status, obj) {
  res.writeHead(status, { "Content-Type": "application/json" });
  res.end(JSON.stringify(obj));
}
async function readBody(req, limit = 32 * 1024 * 1024) {
  const chunks = [];
  let total = 0;
  for await (const chunk of req) {
    total += chunk.length;
    if (total > limit) throw new Error("body_too_large");
    chunks.push(chunk);
  }
  return Buffer.concat(chunks).toString("utf8");
}
// Stable per conversation: hash the opening messages (system prompt +
// first user turn), which do not change across a chat's turns. After a
// compaction the prefix changes and the id rotates -- cache resets, but
// correctness is unaffected.
function sessionIdFor(messages) {
  const prefix = messages.slice(0, 2).map((m) => `${m.role}:${JSON.stringify(m.content ?? "")}`).join("\n");
  return `ses_${crypto.createHash("sha256").update(prefix).digest("hex").slice(0, 32)}`;
}
async function callUpstream(body, accept, sessionId) {
  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort(), TIMEOUT_MS);
  timer.unref?.();
  try {
    return await fetch(UPSTREAM, {
      method: "POST",
      headers: {
        Authorization: `Bearer ${process.env.OPENCODE_API_KEY}`,
        "Content-Type": "application/json",
        Accept: accept || "application/json",
        "User-Agent": "bionic-opencode-go-proxy/1.0",
        "x-opencode-session": sessionId,
      },
      body: JSON.stringify(body),
      signal: controller.signal,
    });
  } finally {
    clearTimeout(timer);
  }
}

async function handleChat(req, res, started) {
  if (!process.env.PROXY_TOKEN) {
    return sendJson(res, 503, { error: { message: "PROXY_TOKEN not configured on proxy", type: "proxy_configuration" } });
  }
  if (!authorized(req)) {
    return sendJson(res, 401, { error: { message: "unauthorized", type: "invalid_request_error" } });
  }
  let raw;
  try { raw = await readBody(req); }
  catch (err) {
    const status = err?.message === "body_too_large" ? 413 : 400;
    console.log(new Date().toISOString(), "chat", status, err?.message || "read error");
    return sendJson(res, status, { error: { message: status === 413 ? "request body too large" : "invalid JSON body", type: "invalid_request_error" } });
  }
  let parsed;
  try { parsed = JSON.parse(raw); }
  catch { console.log(new Date().toISOString(), "chat", 400, `invalid JSON body (${raw.length} bytes)`); return sendJson(res, 400, { error: { message: "invalid JSON body", type: "invalid_request_error" } }); }
  if (!Array.isArray(parsed.messages) || parsed.messages.length === 0) {
    return sendJson(res, 400, { error: { message: "messages array is required", type: "invalid_request_error" } });
  }
  const sanitized = sanitizeMessages(parsed.messages);
  if (sanitized.dropped > 0) {
    console.log(new Date().toISOString(), "sanitize", `dropped ${sanitized.dropped} empty assistant/tool message(s)`);
  }
  if (sanitized.messages.length === 0) {
    return sendJson(res, 400, { error: { message: "messages array is empty after sanitizing", type: "invalid_request_error" } });
  }
  parsed = { ...parsed, messages: sanitized.messages };
  if (!process.env.OPENCODE_API_KEY) {
    return sendJson(res, 502, { error: { message: "OPENCODE_API_KEY not configured on proxy", type: "proxy_configuration" } });
  }

  const body = { ...parsed, model: typeof parsed.model === "string" && parsed.model ? parsed.model : DEFAULT_MODEL };
  body.stream = parsed.stream ?? true;
  body.temperature = clampNum(parsed.temperature, 1.0, 0, 2);
  body.top_p = clampNum(parsed.top_p, 1.0, 0, 1);
  body.max_tokens = clampInt(parsed.max_tokens ?? parsed.max_completion_tokens, MAX_OUTPUT, 1, MAX_OUTPUT);
  delete body.max_completion_tokens;
  const effort = mapEffort(parsed.reasoning_effort ?? DEFAULT_EFFORT);
  if (effort) body.reasoning_effort = effort; else delete body.reasoning_effort;
  if (parsed.reasoning && typeof parsed.reasoning === "object") {
    const mapped = mapEffort(parsed.reasoning.effort);
    if (mapped) body.reasoning = { ...parsed.reasoning, effort: mapped };
  }

  let upstream;
  try {
    upstream = await callUpstream(body, req.headers.accept, sessionIdFor(body.messages));
  } catch (err) {
    const status = err?.name === "AbortError" ? 504 : 502;
    console.log(new Date().toISOString(), "chat", status, "upstream_error", `${Date.now() - started}ms`);
    return sendJson(res, status, { error: { message: status === 504 ? "upstream timeout" : "upstream unreachable", type: "proxy_error" } });
  }

  if (upstream.status >= 400) {
    const text = await upstream.text();
    console.log(new Date().toISOString(), "chat", upstream.status, "upstream_error", `${Date.now() - started}ms`);
    res.writeHead(upstream.status, { "Content-Type": "application/json" });
    res.end(text);
    return;
  }

  const contentType = upstream.headers.get("content-type") || "";
  if (contentType.includes("text/event-stream") && upstream.body) {
    res.writeHead(upstream.status, {
      "Content-Type": "text/event-stream",
      "Cache-Control": "no-cache",
      Connection: "keep-alive",
    });
    const reader = upstream.body.getReader();
    try {
      for (;;) {
        const { done, value } = await reader.read();
        if (done) break;
        res.write(value);
      }
    } catch (err) {
      console.log(new Date().toISOString(), "chat", "stream_error", err?.message || "error", `${Date.now() - started}ms`);
    }
    res.end();
    console.log(new Date().toISOString(), "chat", upstream.status, "stream", `${Date.now() - started}ms`);
    return;
  }
  const text = await upstream.text();
  res.writeHead(upstream.status, { "Content-Type": "application/json" });
  res.end(text);
  console.log(new Date().toISOString(), "chat", upstream.status, "json", `${Date.now() - started}ms`);
}

const server = http.createServer(async (req, res) => {
  const started = Date.now();
  const url = new URL(req.url || "/", `http://${HOST}:${PORT}`);
  try {
    if (req.method === "GET" && (url.pathname === "/health" || url.pathname === "/v1/health")) {
      return sendJson(res, 200, {
        ok: true, models: MODELS, defaultModel: DEFAULT_MODEL,
        upstreamConfigured: Boolean(process.env.OPENCODE_API_KEY),
        proxyAuthConfigured: Boolean(process.env.PROXY_TOKEN),
        maxOutputTokens: MAX_OUTPUT,
      });
    }
    if (req.method === "GET" && url.pathname === "/v1/models") {
      return sendJson(res, 200, { object: "list", data: MODELS.map((id) => ({ id, object: "model", owned_by: "opencode-go" })) });
    }
    if (req.method === "POST" && url.pathname === "/v1/chat/completions") {
      return await handleChat(req, res, started);
    }
    return sendJson(res, 404, { error: { message: "not found", type: "invalid_request_error" } });
  } catch (err) {
    console.log(new Date().toISOString(), req.method, url.pathname, 500, err?.message || "error");
    if (!res.headersSent) sendJson(res, 500, { error: { message: "proxy error", type: "proxy_error" } });
    else res.end();
  }
});

server.listen(PORT, HOST, () => {
  console.log(`OpenCode Go proxy listening on http://${HOST}:${PORT}/v1 (models: ${MODELS.join(", ")})`);
});
