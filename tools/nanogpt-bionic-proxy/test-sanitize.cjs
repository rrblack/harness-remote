#!/usr/bin/env node
"use strict";
const assert = require("node:assert");
const { sanitizeMessages } = require("./sanitize-messages.cjs");

const user = { role: "user", content: "hi" };
const good = { role: "assistant", content: "hello" };

// 1. Empty assistant shells dropped, good messages kept
let r = sanitizeMessages([user, { role: "assistant", content: "" }, good, { role: "assistant", content: null }, user]);
assert.deepStrictEqual(r.messages, [user, good, user], "empty/null assistants dropped");
assert.strictEqual(r.dropped, 2);

// 2. Whitespace-only and empty-array content dropped
r = sanitizeMessages([user, { role: "assistant", content: "   " }, { role: "assistant", content: [] }, { role: "assistant", content: [{ type: "text", text: "" }] }, good]);
assert.deepStrictEqual(r.messages, [user, good]);
assert.strictEqual(r.dropped, 3);

// 3. tool_calls-only assistant kept, its tool result kept
const withTools = [
  user,
  { role: "assistant", content: "", tool_calls: [{ id: "1", type: "function", function: { name: "x", arguments: "{}" } }] },
  { role: "tool", tool_call_id: "1", content: "result" },
  good,
];
r = sanitizeMessages(withTools);
assert.deepStrictEqual(r.messages, withTools, "tool-call assistant + tool result preserved");

// 4. Dropped assistant's orphaned tool messages dropped with it
r = sanitizeMessages([user, { role: "assistant", content: "" }, { role: "tool", tool_call_id: "ghost", content: "orphan" }, good]);
assert.deepStrictEqual(r.messages, [user, good]);
assert.strictEqual(r.dropped, 2);

// 5. reasoning-only assistant kept; string reasoning normalized to reasoning_content
r = sanitizeMessages([user, { role: "assistant", content: "", reasoning: "thought hard" }, good]);
assert.strictEqual(r.messages[1].reasoning_content, "thought hard");
assert.strictEqual(r.dropped, 0);

// 8. Live bug (messages[63]): {role, reasoning_content} with NO content field.
// Upstream rejected it -- must gain content:"" and a `reasoning` alias.
r = sanitizeMessages([user, { role: "assistant", reasoning_content: "x".repeat(1543) }, good]);
assert.strictEqual(r.dropped, 0);
assert.strictEqual(r.messages[1].content, "");
assert.strictEqual(r.messages[1].reasoning, "x".repeat(1543));
assert.strictEqual(r.messages[1].reasoning_content.length, 1543);

// 6. reasoning_content already present kept as-is; image-part assistant kept
r = sanitizeMessages([
  user,
  { role: "assistant", content: "", reasoning_content: "deep thought" },
  { role: "assistant", content: [{ type: "image_url", image_url: { url: "data:image/png;base64,xx" } }] },
]);
assert.strictEqual(r.messages.length, 3);
assert.strictEqual(r.dropped, 0);

// 7. User messages untouched, even empty-ish ones (video turn is a user message)
r = sanitizeMessages([user, { role: "user", content: [{ type: "image_url", image_url: { url: "x" } }] }]);
assert.strictEqual(r.messages.length, 2);

console.log("sanitize tests PASS");
