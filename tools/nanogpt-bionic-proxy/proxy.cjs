#!/usr/bin/env node
"use strict";
/**
 * NanoGPT -> Sable proxy for Bionic.
 *
 * Bionic cannot send NanoGPT's X-Provider / provider.only pin, so this
 * local forwarder does it: Bionic -> http://127.0.0.1:8789/v1 ->
 * https://api.nano-gpt.com/api/v1 -> Sable (native weights).
 *
 * Cloud API only. No weights, no VRAM, no Basalt involvement.
 * Binds 127.0.0.1 only -- do NOT expose this publicly.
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
          (value.startsWith("'") && value.endsWith("'"))) {
        value = value.slice(1, -1);
      }
      if (!(key in process.env)) process.env[key] = value;
    }
  } catch { /* no .env: fall back to process env */ }
}

const PORT = Number(process.env.PORT || 8789);
const HOST = "127.0.0.1";
const UPSTREAM = process.env.NANOGPT_UPSTREAM_URL ||
  "https://api.nano-gpt.com/api/v1/chat/completions";
const MODEL = process.env.NANOGPT_MODEL ||
  "deepseek/deepseek-v4.1-flash-1214-uncensored:thinking";
const PROVIDER = (process.env.NANOGPT_PROVIDER || "sable").toLowerCase();
const HARD_PIN = String(process.env.HARD_PIN ?? "true").toLowerCase() !== "false";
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
// NanoGPT returns no provider attribution (no field, no header) — only usage.cost /
// x_nanogpt_pricing.cost. Fingerprint the serving provider by matching that cost against
// each provider's rate card (USD per 1M tokens, from nano-gpt.com/providers). Cached prompt
// tokens bill at the cache rate instead of the input rate. Returns the provider name, or
// "unknown" when the cost matches no card (rates changed, or no cost reported).
const RATE_CARDS = {
  sable: { in: 0.165, out: 0.66, cache: 0.011 },
  heabsy: { in: 0.315, out: 1.04, cache: 0.00945 },
};
function providerHintFromPricing(usage, pricing) {
  const cost = Number(pricing?.cost ?? usage?.cost);
  const prompt = Number(usage?.prompt_tokens ?? usage?.input_tokens);
  const completion = Number(usage?.completion_tokens ?? usage?.output_tokens);
  if (!Number.isFinite(cost) || !Number.isFinite(prompt) || !Number.isFinite(completion)) return "unknown";
  const cached = Number(usage?.cache_read_input_tokens ?? usage?.prompt_tokens_details?.cached_tokens ?? 0) || 0;
  for (const [name, card] of Object.entries(RATE_CARDS)) {
    const expected = ((prompt - cached) * card.in + cached * card.cache + completion * card.out) / 1e6;
    if (expected > 0 && Math.abs(cost - expected) <= Math.max(1e-9, expected * 0.005)) return name;
  }
  return "unknown";
}
// Bionic reasoningLevels are off|low|medium|high|xhigh; NanoGPT wants none|minimal|low|...
function mapEffort(v) {
  if (v === "off") return "none";
  if (["none", "minimal", "low", "medium", "high", "xhigh", "max"].includes(v)) return v;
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
  const body = JSON.stringify(obj);
  res.writeHead(status, { "Content-Type": "application/json" });
  res.end(body);
}
async function readBody(req, limit = 4 * 1024 * 1024) {
  const chunks = [];
  let total = 0;
  for await (const chunk of req) {
    total += chunk.length;
    if (total > limit) throw new Error("body_too_large");
    chunks.push(chunk);
  }
  return Buffer.concat(chunks).toString("utf8");
}
async function callUpstream(body, { useHeaderPin, accept }) {
  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort(), TIMEOUT_MS);
  timer.unref?.();
  try {
    const headers = {
      Authorization: `Bearer ${process.env.NANOGPT_API_KEY}`,
      "Content-Type": "application/json",
      Accept: accept || "application/json",
    };
    if (useHeaderPin) headers["X-Provider"] = PROVIDER;
    return await fetch(UPSTREAM, {
      method: "POST", headers, body: JSON.stringify(body), signal: controller.signal,
    });
  } finally {
    clearTimeout(timer);
  }
}

// Structure-only diagnostics for upstream rejections: keys, lengths and
// part types of assistant messages. Never logs message text.
function assistantShape(msg, i) {
  const c = msg.content;
  return {
    i, keys: Object.keys(msg).sort(),
    contentKind: Array.isArray(c) ? `array[${c.length}]` : typeof c,
    contentLen: typeof c === "string" ? c.length : Array.isArray(c)
      ? c.reduce((n, p) => n + (typeof p?.text === "string" ? p.text.length : 0), 0) : 0,
    partTypes: Array.isArray(c) ? c.map((p) => p?.type || typeof p) : undefined,
    toolCalls: Array.isArray(msg.tool_calls) ? msg.tool_calls.length : undefined,
    reasoning: typeof msg.reasoning_content === "string" ? `string:${msg.reasoning_content.length}`
      : typeof msg.reasoning === "string" ? `string:${msg.reasoning.length}`
      : msg.reasoning && typeof msg.reasoning === "object" ? `object:${Object.keys(msg.reasoning).sort().join(",")}` : undefined,
  };
}
function logUpstreamError(text, messages, status, mode, started) {
  let parsed;
  try { parsed = JSON.parse(text); } catch { /* raw */ }
  const code = parsed?.error?.code || parsed?.code;
  const param = parsed?.error?.param || parsed?.param;
  const m = typeof param === "string" ? param.match(/^messages\[(\d+)\]/) : null;
  const shapes = messages.map((msg, i) => (msg.role === "assistant" ? assistantShape(msg, i) : null)).filter(Boolean);
  console.log(new Date().toISOString(), "upstream_error", status, mode, `code=${code}`, `param=${param}`, `assistants=${shapes.length}`, `ms=${Date.now() - started}`);
  if (m) console.log("  offending:", JSON.stringify(shapes.find((s) => s.i === Number(m[1])) ?? `index ${m[1]} is not an assistant message`));
  else if (status === 400) console.log("  assistant shapes:", JSON.stringify(shapes.slice(0, 40)));
}

async function handleChat(req, res, started) {
  if (!process.env.PROXY_TOKEN) {
    return sendJson(res, 503, { error: { message: "PROXY_TOKEN not configured on proxy", type: "proxy_configuration" } });
  }
  if (!authorized(req)) {
    return sendJson(res, 401, { error: { message: "unauthorized", type: "invalid_request_error" } });
  }
  let parsed;
  try { parsed = JSON.parse(await readBody(req)); }
  catch { return sendJson(res, 400, { error: { message: "invalid JSON body", type: "invalid_request_error" } }); }
  if (!Array.isArray(parsed.messages) || parsed.messages.length === 0) {
    return sendJson(res, 400, { error: { message: "messages array is required", type: "invalid_request_error" } });
  }
  // Bionic emits empty assistant shells (thinking-only / tool-only turns) that
  // strict APIs reject with invalid_assistant_message. Drop them here so a
  // bad history entry can't brick the whole chat (forks inherit the entry).
  const sanitized = sanitizeMessages(parsed.messages);
  if (sanitized.dropped > 0) {
    console.log(new Date().toISOString(), "sanitize", `dropped ${sanitized.dropped} empty assistant/tool message(s)`);
  }
  if (sanitized.messages.length === 0) {
    return sendJson(res, 400, { error: { message: "messages array is empty after sanitizing", type: "invalid_request_error" } });
  }
  parsed = { ...parsed, messages: sanitized.messages };
  if (!process.env.NANOGPT_API_KEY) {
    return sendJson(res, 502, { error: { message: "NANOGPT_API_KEY not configured on proxy", type: "proxy_configuration" } });
  }

  const body = { ...parsed, model: MODEL };
  delete body.provider;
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

  const pinBody = HARD_PIN
    ? { ...body, provider: { only: [PROVIDER], allow_fallbacks: false, sort: "throughput" } }
    : body;
  let upstream;
  let mode = HARD_PIN ? "hard-pin" : "header-pin";
  try {
    upstream = await callUpstream(pinBody, { useHeaderPin: !HARD_PIN, accept: req.headers.accept });
  } catch (err) {
    const status = err?.name === "AbortError" ? 504 : 502;
    console.log(new Date().toISOString(), "chat", status, "upstream_error", `${Date.now() - started}ms`);
    return sendJson(res, status, { error: { message: status === 504 ? "upstream timeout" : "upstream unreachable", type: "proxy_error" } });
  }

  // Subscription keys reject provider objects (400) / header picks (403).
  // Fall back once to the header-only pick for those specific codes.
  if (HARD_PIN && (upstream.status === 400 || upstream.status === 403)) {
    const text = await upstream.text();
    let code;
    try { code = JSON.parse(text)?.error?.code; } catch { /* keep raw */ }
    if (["provider_selection_not_available", "provider_unknown_provider", "provider_selected"].includes(code)) {
      try {
        upstream = await callUpstream(body, { useHeaderPin: true, accept: req.headers.accept });
        mode = "header-pin-retry";
      } catch {
        console.log(new Date().toISOString(), "chat", 502, "header_retry_error", `${Date.now() - started}ms`);
        return sendJson(res, 502, { error: { message: "upstream unreachable on retry", type: "proxy_error" } });
      }
    } else {
      logUpstreamError(text, body.messages, upstream.status, mode, started);
      res.writeHead(upstream.status, { "Content-Type": "application/json" });
      res.end(text);
      return;
    }
  }

  if (upstream.status >= 400) {
    const text = await upstream.text();
    logUpstreamError(text, body.messages, upstream.status, mode, started);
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
    // Tee the stream through a line scanner for the final usage chunk (only present when the
    // client asked for stream usage); the bytes forwarded to the client are untouched.
    const decoder = new TextDecoder();
    let sseBuf = "";
    let lastUsage = null, lastPricing = null;
    try {
      for (;;) {
        const { done, value } = await reader.read();
        if (done) break;
        res.write(value);
        sseBuf += decoder.decode(value, { stream: true });
        let nl;
        while ((nl = sseBuf.indexOf("\n")) >= 0) {
          const line = sseBuf.slice(0, nl).trim();
          sseBuf = sseBuf.slice(nl + 1);
          if (line.startsWith("data:")) {
            const payload = line.slice(5).trim();
            if (payload && payload !== "[DONE]") {
              try { const j = JSON.parse(payload); if (j.usage) lastUsage = j.usage; if (j.x_nanogpt_pricing) lastPricing = j.x_nanogpt_pricing; } catch { /* partial chunk */ }
            }
          }
        }
      }
      res.end();
    } catch {
      res.end();
    }
    console.log(new Date().toISOString(), "chat", upstream.status, mode, "stream", `provider_hint=${providerHintFromPricing(lastUsage, lastPricing)}`, `${Date.now() - started}ms`);
    return;
  }
  const text = await upstream.text();
  res.writeHead(upstream.status, { "Content-Type": "application/json" });
  res.end(text);
  let hint = "unknown", cost = "";
  try {
    const j = JSON.parse(text);
    hint = providerHintFromPricing(j.usage, j.x_nanogpt_pricing);
    const c = Number(j.x_nanogpt_pricing?.cost ?? j.usage?.cost);
    if (Number.isFinite(c)) cost = `cost=${c.toFixed(8)}`;
  } catch { /* non-JSON body */ }
  console.log(new Date().toISOString(), "chat", upstream.status, mode, `provider_hint=${hint}`, cost, `${Date.now() - started}ms`);
}

const server = http.createServer(async (req, res) => {
  const started = Date.now();
  const url = new URL(req.url || "/", `http://${HOST}:${PORT}`);
  try {
    if (req.method === "GET" && (url.pathname === "/health" || url.pathname === "/v1/health")) {
      return sendJson(res, 200, {
        ok: true, model: MODEL, provider: PROVIDER, hardPin: HARD_PIN,
        upstreamConfigured: Boolean(process.env.NANOGPT_API_KEY),
        proxyAuthConfigured: Boolean(process.env.PROXY_TOKEN),
        maxOutputTokens: MAX_OUTPUT,
      });
    }
    if (req.method === "GET" && url.pathname === "/v1/models") {
      return sendJson(res, 200, { object: "list", data: [{ id: MODEL, object: "model", owned_by: "nano-gpt" }] });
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
  console.log(`nano-gpt proxy listening on http://${HOST}:${PORT}/v1`);
  console.log(`model=${MODEL} provider=${PROVIDER} hardPin=${HARD_PIN} upstreamConfigured=${Boolean(process.env.NANOGPT_API_KEY)}`);
});
