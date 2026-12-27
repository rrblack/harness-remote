"use strict";
/**
 * Drop assistant messages that NanoGPT/Sable reject with
 *   HTTP 400 invalid_assistant_message:
 *   "assistant message must include content, tool_calls, or reasoning"
 *
 * Bionic serializes some turns (thinking-only, tool-call-only, interrupted)
 * as empty assistant shells: no text, no tool_calls, no reasoning field.
 * Local Basalt tolerates them; strict APIs reject the whole history.
 * Forking does not help -- the fork inherits the same entries.
 *
 * Rules:
 *  - assistant with no usable content, no tool_calls, no reasoning => drop
 *  - tool messages immediately after a dropped assistant are dropped too
 *    (their parent is gone; keeping them would orphan them)
 *  - assistant with reasoning but only in `reasoning` (string) gets a
 *    `reasoning_content` copy, which is what DeepSeek-style APIs expect
 *  - everything else passes through untouched
 */
// Bionic sometimes stores a turn as only "<think>...</think>" with no
// answer text. Strip think blocks before judging emptiness.
function stripThink(text) {
  return String(text)
    .replace(/<think>[\s\S]*?<\/think>/gi, "")
    .replace(/^[\s\S]*<\/think>/i, "")
    .trim();
}
function hasUsableContent(msg) {
  const c = msg.content;
  if (typeof c === "string") return stripThink(c).length > 0;
  if (Array.isArray(c)) {
    return c.some((part) => {
      if (!part || typeof part !== "object") return false;
      if (part.type === "text" || part.type === "input_text") {
        return typeof part.text === "string" && stripThink(part.text).length > 0;
      }
      // image_url / input_image / file parts count as content
      return ["image_url", "input_image", "file", "input_file"].includes(part.type);
    });
  }
  return false;
}
function hasReasoning(msg) {
  if (typeof msg.reasoning_content === "string" && msg.reasoning_content.trim()) return true;
  if (typeof msg.reasoning === "string" && msg.reasoning.trim()) return true;
  if (msg.reasoning && typeof msg.reasoning === "object") {
    const r = msg.reasoning;
    return [r.content, r.text, r.summary].some((v) => typeof v === "string" && v.trim());
  }
  return false;
}

function sanitizeMessages(messages) {
  const out = [];
  let dropped = 0;
  let dropFollowingTools = false;
  for (const msg of messages) {
    if (!msg || typeof msg !== "object") continue;
    if (msg.role === "tool") {
      if (dropFollowingTools) { dropped++; continue; }
      dropFollowingTools = false;
      out.push(msg);
      continue;
    }
    dropFollowingTools = false;
    if (msg.role !== "assistant") {
      out.push(msg);
      continue;
    }
    const hasToolCalls = Array.isArray(msg.tool_calls) && msg.tool_calls.length > 0;
    if (!hasUsableContent(msg) && !hasToolCalls && !hasReasoning(msg)) {
      dropped++;
      dropFollowingTools = true;
      continue;
    }
    if (!hasUsableContent(msg) && !hasToolCalls && hasReasoning(msg)) {
      // Reasoning-only turn: upstream rejects {role, reasoning_content} with
      // no content field (invalid_assistant_message). Give it an empty
      // content plus both reasoning field spellings.
      const text = typeof msg.reasoning_content === "string" ? msg.reasoning_content
        : typeof msg.reasoning === "string" ? msg.reasoning
        : (msg.reasoning?.content || msg.reasoning?.text || "");
      out.push({ ...msg, content: "", reasoning_content: text, reasoning: text });
    } else if (hasReasoning(msg) && !msg.reasoning_content && typeof msg.reasoning === "string") {
      out.push({ ...msg, reasoning_content: msg.reasoning });
    } else {
      out.push(msg);
    }
  }
  return { messages: out, dropped };
}

module.exports = { sanitizeMessages, hasUsableContent, hasReasoning };
