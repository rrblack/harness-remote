#!/usr/bin/env node
"use strict";
/**
 * Add/replace the OpenRouter DeepSeek V4.1 Flash 1214 entry in Bionic's
 * external-api-models.json, and remove the Kimi OpenRouter entry if a
 * previous version of this patch added it. Backs up first, writes
 * atomically, idempotent.
 *
 * Usage:
 *   node patch-external-api-models.cjs [--dry-run] [--token=...] [--proxy-url=http://127.0.0.1:8791/v1]
 *
 * PROXY_TOKEN is read from --token, process env, or ./.env next to this script.
 * The chip talks to the local OpenRouter proxy (port 8791), which holds the
 * OpenRouter key and forwards the model Bionic sends. Backup only: the
 * uncensored DeepSeek 1214 build stays on the NanoGPT proxy (8789) --
 * OpenRouter has no abliterated models, and this 1214 build is the
 * official censored one (Dec 14 update: parallel tool calls, faster
 * multi-step coding/terminal tasks).
 */
const fs = require("node:fs");
const path = require("node:path");
const os = require("node:os");

const args = Object.fromEntries(process.argv.slice(2).map((a) => {
  const m = a.match(/^--([^=]+)(?:=(.*))?$/);
  return m ? [m[1], m[2] ?? true] : [a, true];
}));
const dryRun = Boolean(args["dry-run"]);
const target = args.target ||
  path.join(os.homedir(), ".lmstudio", "apps", "bionic", "external-api-models.json");
const proxyUrl = args["proxy-url"] || "http://127.0.0.1:8791/v1";

// Entries added by earlier versions of this patch that are now unwanted.
const REMOVE = ["Kimi K3.1 Pro via OpenRouter", "DeepSeek V4.1 Flash via OpenRouter"];

function tokenFromEnvFile() {
  try {
    for (const line of fs.readFileSync(path.join(__dirname, ".env"), "utf8").split(/\r?\n/)) {
      const m = line.match(/^\s*PROXY_TOKEN\s*=\s*(.+?)\s*$/);
      if (m) return m[1].replace(/^['"]|['"]$/g, "");
    }
  } catch { /* no .env */ }
  return undefined;
}
const token = args.token || process.env.PROXY_TOKEN || tokenFromEnvFile() ||
  "CHANGE_ME_PROXY_TOKEN";

const entry = {
  enabled: true,
  comments: "Cloud API (NOT Basalt): backup provider, official CENSORED DeepSeek V4.1 Flash 1214 (Dec 14 update, parallel tool calls) via OpenRouter local proxy 127.0.0.1:8791; listed $0.015 in / $0.06 out / $0.0003 cache-read per 1M; use the NanoGPT Sable chip for the uncensored build; 229376 context matches Basalt compaction-safe cap",
  apiStyle: "chatCompletions",
  baseUrl: proxyUrl,
  apiKey: token,
  model: "deepseek/deepseek-v4.1-flash-1214",
  maxContextLength: 229376,
  maxOutputTokens: 32768,
  vision: true,
  reasoningLevels: ["off", "low", "medium", "high", "xhigh"],
};
const name = args.name || "DeepSeek V4.1 Flash 1214 via OpenRouter";

// Bionic's schema silently rejects the whole file on any other reasoningLevel value.
const ALLOWED = new Set(["off", "low", "medium", "high", "xhigh"]);
if (!entry.reasoningLevels.every((l) => ALLOWED.has(l))) {
  throw new Error("reasoningLevels must be a subset of off|low|medium|high|xhigh");
}

const raw = fs.readFileSync(target, "utf8");
const data = JSON.parse(raw);
if (!data.models || typeof data.models !== "object") {
  throw new Error("external-api-models.json has no .models object");
}
const removed = REMOVE.filter((n) => n !== name && Boolean(data.models[n]));
for (const n of removed) delete data.models[n];
const existed = Boolean(data.models[name]);
data.models[name] = entry;

if (dryRun) {
  console.log(`DRY RUN -- no write. Target: ${target}`);
  console.log(`Entry ${existed ? "replaces existing" : "is new"}: ${name}`);
  console.log(`Removes: ${removed.length ? removed.join(", ") : "(none present)"}`);
  console.log(JSON.stringify({ [name]: entry }, null, 2));
  process.exit(0);
}

const stamp = new Date().toISOString().replace(/[-:]/g, "").replace("T", "-").slice(0, 15);
const backup = `${target}.bak-${stamp}-openrouter`;
fs.copyFileSync(target, backup);
const tmp = `${target}.tmp-${process.pid}`;
fs.writeFileSync(tmp, JSON.stringify(data, null, 2) + "\n", "utf8");
fs.renameSync(tmp, target);
console.log(`Patched ${target} (${existed ? "replaced" : "added"} "${name}")`);
if (removed.length) console.log(`Removed: ${removed.join(", ")}`);
console.log(`Backup: ${backup}`);
if (token === "CHANGE_ME_PROXY_TOKEN") {
  console.log("WARNING: apiKey is CHANGE_ME_PROXY_TOKEN -- set PROXY_TOKEN in .env and re-run.");
}
