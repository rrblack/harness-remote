#!/usr/bin/env node
"use strict";
/** Smoke test: initialize, tools/list, bionic_list. Needs Bionic running with --remote-debugging-port. */
const { spawn } = require("node:child_process");
const path = require("node:path");
const fail = (msg) => { console.error("FAIL:", msg); process.exit(1); };

async function main() {
  const child = spawn(process.execPath, [path.join(__dirname, "server.mjs")], {
    env: { ...process.env, BIONIC_DRIVER: process.env.BIONIC_DRIVER || "C:\\Users\\Kyle\\Documents\\AI Projects\\Remote Access App\\bionic-driver.mjs" },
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
  const call = (method, params) => new Promise((resolve) => {
    const id = call._n = (call._n || 0) + 1;
    const timer = setTimeout(() => fail(`timeout waiting for ${method}`), 60_000);
    pending.set(id, (j) => { clearTimeout(timer); resolve(j); });
    child.stdin.write(JSON.stringify({ jsonrpc: "2.0", id, method, params }) + "\n");
  });

  const init = await call("initialize", { protocolVersion: "2024-11-05", capabilities: {}, clientInfo: { name: "test", version: "1" } });
  console.log("initialize:", init.result?.serverInfo);
  if (!init.result) fail("no initialize result");

  const list = await call("tools/list", {});
  const names = list.result?.tools?.map((t) => t.name) ?? [];
  console.log("tools:", names);
  for (const want of ["bionic_list", "bionic_start_worker", "bionic_send_and_wait"]) {
    if (!names.includes(want)) fail(`missing tool ${want}`);
  }

  const res = await call("tools/call", { name: "bionic_list", arguments: {} });
  if (res.result?.isError) fail(`bionic_list error: ${res.result.content[0].text}`);
  const data = JSON.parse(res.result.content[0].text);
  console.log("projects:", data.projects?.map((p) => `${p.name} (${p.id})`).join(", ") || "(none)");
  console.log("externalModels:", data.externalModels);
  console.log("PASS");
  child.kill();
  process.exit(0);
}

main().catch((e) => fail(e.message));
