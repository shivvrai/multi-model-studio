#!/usr/bin/env node
/**
 * End-to-end check: the MCP server and the PromptLab UI/API see the SAME memories and threads.
 * Needs a running backend (demo mode is fine) and `npm run build` first.
 *   PROMPTLAB_API_URL=http://localhost:8080 node scripts/e2e.mjs
 * Uses the seeded demo users creator / consumer (password PROMPTLAB_DEMO_PASSWORD, default demo1234).
 */
import { Client } from "@modelcontextprotocol/sdk/client/index.js";
import { StdioClientTransport } from "@modelcontextprotocol/sdk/client/stdio.js";
import path from "node:path";
import { fileURLToPath } from "node:url";

const api = (process.env.PROMPTLAB_API_URL ?? "http://localhost:8080").replace(/\/+$/, "");
const pw = process.env.PROMPTLAB_DEMO_PASSWORD ?? "demo1234";
const entry = path.join(path.dirname(fileURLToPath(import.meta.url)), "..", "dist", "index.js");
let failures = 0;

function check(cond, msg) {
  console.log(`${cond ? "PASS" : "FAIL"}  ${msg}`);
  if (!cond) failures++;
}

async function rest(user, method, p, body) {
  const res = await fetch(api + p, {
    method,
    headers: { Authorization: "Basic " + Buffer.from(`${user}:${pw}`).toString("base64"), "Content-Type": "application/json" },
    body: body ? JSON.stringify(body) : undefined,
  });
  const text = await res.text();
  if (!res.ok) throw new Error(`${method} ${p} -> ${res.status} ${text}`);
  return text ? JSON.parse(text) : undefined;
}

async function mcpAs(user) {
  const transport = new StdioClientTransport({
    command: process.execPath,
    args: [entry],
    env: { ...process.env, PROMPTLAB_API_URL: api, PROMPTLAB_USERNAME: user, PROMPTLAB_PASSWORD: pw, PROMPTLAB_MCP_QUIET: "1" },
    stderr: "pipe",
  });
  const client = new Client({ name: "promptlab-e2e", version: "0" });
  await client.connect(transport);
  const call = async (name, args) => {
    const r = await client.callTool({ name, arguments: args });
    return { error: !!r.isError, text: r.content[0].text, json: r.isError ? null : JSON.parse(r.content[0].text) };
  };
  return { client, call };
}

const stamp = Date.now();
const projects = await rest("creator", "GET", "/api/projects");
const projectId = projects[0].id;
// models come from the API keys in .env; nothing is assumed
const models = (await rest("creator", "GET", "/api/models")).filter((m) => m.usable);
if (models.length === 0) {
  console.error("No usable models: put OPENAI_API_KEY and/or ANTHROPIC_API_KEY in .env, restart the backend, then run this again.");
  process.exit(1);
}
const first = models[0];
const second = models.find((m) => m.providerCode !== first.providerCode) ?? models[1] ?? first;

// 1. The UI path: a chat turn with an explicit "Decision:" command creates a PROJECT memory
const thread = await rest("creator", "POST", "/api/threads", { title: `E2E ${stamp}`, projectId });
const turn = await rest("creator", "POST", `/api/threads/${thread.id}/messages`, {
  content: `Decision: e2e-${stamp} payslip amounts are stored as integer paise`, modelId: first.id,
});
const memoryId = turn.command?.memory?.id;
check(!!memoryId, "UI turn saved the decision as a durable memory");

// 2. An MCP client sees the very same memory
const creator = await mcpAs("creator");
const found = await creator.call("search_memories", { query: `e2e-${stamp}` });
check(found.json?.memories?.some((m) => m.id === memoryId), "MCP search_memories returns the same memory id the UI created");

// 3. MCP appends an external exchange; relevant context then includes it and the memory
await creator.call("append_message", { threadId: thread.id, role: "USER", content: `Antigravity asks: how are amounts stored? (${stamp})`, clientName: "antigravity" });
await creator.call("append_message", { threadId: thread.id, role: "ASSISTANT", content: "As integer paise, per the project decision.", clientName: "antigravity", modelLabel: "external-agent" });
const ctx = await creator.call("get_relevant_context", { task: "How are payslip amounts stored? paise", threadId: thread.id });
check(ctx.json?.recentMessages?.some((m) => m.content.includes(`Antigravity asks`)), "relevant context includes the externally appended message");
check(ctx.json?.memories?.some((m) => m.id === memoryId), "relevant context includes the saved decision");

// 4. The next PromptLab turn (another provider when both keys are set) sees the external messages
const preview = await rest("creator", "POST", `/api/threads/${thread.id}/context-preview`, { message: "Summarise our storage decision" });
check(preview.history.some((m) => m.content.includes("Antigravity asks")), "UI context preview includes the MCP-appended message");
await rest("creator", "POST", `/api/threads/${thread.id}/messages`, { content: "Summarise our storage decision", modelId: second.id });

// 5. MCP writes are visible to the UI
const saved = await creator.call("save_memory", { content: `e2e-${stamp} constraint: synthetic data only`, scope: "PROJECT", category: "CONSTRAINT", projectId });
const viaRest = await rest("creator", "GET", `/api/memories/${saved.json.id}`);
check(viaRest.source === "MCP" && viaRest.scope === "PROJECT", "memory saved over MCP is readable through the REST API");
await creator.call("update_thread_summary", { threadId: thread.id, summary: `E2E summary ${stamp}` });
check((await rest("creator", "GET", `/api/threads/${thread.id}`)).thread.summary === `E2E summary ${stamp}`, "MCP summary edit is visible in the UI API");
const read = await creator.call("read_thread", { threadId: thread.id });
check(read.json?.messages?.some((m) => m.provider === first.providerCode) && read.json?.messages?.some((m) => m.provider === second.providerCode),
  "read_thread shows which provider produced each reply");

// 6. Access rules hold over MCP
const consumer = await mcpAs("consumer");
const otherThread = await consumer.call("read_thread", { threadId: thread.id });
check(otherThread.error && /NOT_FOUND/.test(otherThread.text), "another user cannot read the creator's private thread over MCP");
const projectView = await consumer.call("search_memories", { query: `e2e-${stamp}`, scope: "PROJECT" });
check(projectView.json?.memories?.some((m) => m.id === memoryId), "a project member can read the PROJECT memory over MCP");

await creator.client.close();
await consumer.client.close();
console.log(failures === 0 ? "\nAll MCP end-to-end checks passed." : `\n${failures} check(s) failed.`);
process.exit(failures === 0 ? 0 : 1);
