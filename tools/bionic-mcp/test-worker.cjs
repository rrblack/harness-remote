#!/usr/bin/env node
"use strict";
/** Live end-to-end: start a Basalt worker, send_and_wait, close, delete the test chat. */
const { spawn } = require("node:child_process");
const path = require("node:path");
const fail = (msg) => { console.error("FAIL:", msg); process.exit(1); };
const DRIVER = process.env.BIONIC_DRIVER || "C:\\Users\\Kyle\\Documents\\AI Projects\\Remote Access App\\bionic-driver.mjs";
const PROJECT = "d49037d8-47f4-5808-9028-c707de117f8f"; // No Project (this workspace's project)
const MODEL = "Qwen4-35B-A3B Uncensored via Basalt";

async function main() {
  const child = spawn(process.execPath, [path.join(__dirname, "server.mjs")], {
    env: { ...process.env, BIONIC_DRIVER: DRIVER },
    stdio: ["pipe", "pipe", "inherit"],
  });
  const pending = new Map();
  let buf = "";
  child.stdout.setEncoding("utf8");
  child.stdout.on("data", (d) => {
    buf += d;
    let i;
    while ((i = buf.indexOf("\n")) >= 0) {
      const line = buf.slice(0, i).trim();
      buf = buf.slice(i + 1);
      if (!line) continue;
      try {
        const j = JSON.parse(line);
        if (j.id && pending.has(j.id)) { pending.get(j.id)(j); pending.delete(j.id); }
      } catch { /* ignore */ }
    }
  });
  const call = (method, params, ms = 600_000) => new Promise((resolve, reject) => {
    const id = call._n = (call._n || 0) + 1;
    const timer = setTimeout(() => reject(new Error(`timeout waiting for ${method}`)), ms);
    pending.set(id, (j) => { clearTimeout(timer); resolve(j); });
    child.stdin.write(JSON.stringify({ jsonrpc: "2.0", id, method, params }) + "\n");
  });
  const tool = async (name, args, ms) => {
    const r = await call("tools/call", { name, arguments: args }, ms);
    if (r.result?.isError) fail(`${name} error: ${r.result.content[0].text}`);
    return JSON.parse(r.result.content[0].text);
  };

  await call("initialize", { protocolVersion: "2024-11-05", capabilities: {}, clientInfo: { name: "test", version: "1" } }, 10_000);

  const t0 = Date.now();
  const started = await tool("bionic_start_worker", { projectId: PROJECT, model: MODEL, effort: "low" }, 60_000);
  console.log("started:", started);
  if (!started.handle) fail("no handle returned");

  const res = await tool("bionic_send_and_wait", {
    handle: started.handle, text: "Reply with exactly: worker-ok", timeoutMs: 300_000,
  });
  console.log(`settled in ${Date.now() - t0}ms:`, JSON.stringify(res, null, 2));
  if (!String(res.text || "").includes("worker-ok")) fail(`expected worker-ok, got: ${JSON.stringify(res.text).slice(0, 200)}`);

  await tool("bionic_close", { handle: started.handle }, 10_000);
  child.kill();

  if (res.sessionId) {
    await new Promise((resolve) => {
      const del = spawn(process.execPath, [DRIVER, "--delete-session", PROJECT, res.sessionId], { stdio: ["ignore", "pipe", "inherit"] });
      del.stdout.on("data", (d) => process.stdout.write(`delete: ${d}`));
      del.on("exit", () => resolve());
      setTimeout(() => { del.kill(); resolve(); }, 30_000);
    });
    console.log("test chat deleted:", res.sessionId);
  }
  console.log("PASS");
  process.exit(0);
}

main().catch((e) => fail(e.message));
