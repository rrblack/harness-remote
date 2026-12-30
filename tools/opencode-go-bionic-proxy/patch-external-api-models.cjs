#!/usr/bin/env node
"use strict";
/**
 * Add/replace the OpenCode Go DeepSeek V4.1 Flash 1214 entry in Bionic's
 * external-api-models.json. Backs up first, writes atomically, idempotent.
 *
 * Usage:
 *   node patch-external-api-models.cjs [--dry-run] [--token=...] [--proxy-url=http://127.0.0.1:8792/v1]
 *
 * PROXY_TOKEN is read from --token, process env, or ./.env next to this script.
 * The chip talks to the local OpenCode Go proxy (port 8792), which holds the
 * Go API key, injects the required x-opencode-session header, and maps
 * Bionic reasoningLevels onto Go's low|high|max effort tiers. The model is
 * the OFFICIAL censored DeepSeek V4.1 Flash 1214 -- for the uncensored build
 * use the NanoGPT chip (8789).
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
const proxyUrl = args["proxy-url"] || "http://127.0.0.1:8792/v1";
const name = args.name || "DeepSeek V4.1 Flash 1214 via OpenCode Go";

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
  comments: "Cloud API (NOT Basalt): OpenCode Go subscription ($10/mo for $100 usage), OFFICIAL CENSORED DeepSeek V4.1 Flash 1214 via local proxy 127.0.0.1:8792; $0.15 in / $0.60 out / $0.003 cache-read per 1M off-peak (double at peak Mon-Fri 01:00-04:00 and 06:00-10:00 UTC); Go caps: $20/5h, $50/week, $100/month shared across Go models; proxy injects required x-opencode-session header and folds Bionic off|low|medium|high|xhigh onto Go low|high|max; 229376 context matches Basalt compaction-safe cap",
  apiStyle: "chatCompletions",
  baseUrl: proxyUrl,
  apiKey: token,
  model: "deepseek-v4.1-flash",
  maxContextLength: 229376,
  maxOutputTokens: 32768,
  vision: true,
  reasoningLevels: ["off", "low", "medium", "high", "xhigh"],
};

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
const existed = Boolean(data.models[name]);
data.models[name] = entry;

if (dryRun) {
  console.log(`DRY RUN -- no write. Target: ${target}`);
  console.log(`Entry ${existed ? "replaces existing" : "is new"}: ${name}`);
  console.log(JSON.stringify({ [name]: entry }, null, 2));
  process.exit(0);
}

const stamp = new Date().toISOString().replace(/[-:]/g, "").replace("T", "-").slice(0, 15);
const backup = `${target}.bak-${stamp}-opencode-go`;
fs.copyFileSync(target, backup);
const tmp = `${target}.tmp-${process.pid}`;
fs.writeFileSync(tmp, JSON.stringify(data, null, 2) + "\n", "utf8");
fs.renameSync(tmp, target);
console.log(`Patched ${target} (${existed ? "replaced" : "added"} "${name}")`);
console.log(`Backup: ${backup}`);
if (token === "CHANGE_ME_PROXY_TOKEN") {
  console.log("WARNING: apiKey is CHANGE_ME_PROXY_TOKEN -- set PROXY_TOKEN in .env and re-run.");
}
