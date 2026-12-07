import { test, before, after } from "node:test";
import assert from "node:assert/strict";
import http from "node:http";
import type { AddressInfo } from "node:net";
import { McpServer } from "@modelcontextprotocol/sdk/server/mcp.js";
import { Client } from "@modelcontextprotocol/sdk/client/index.js";
import { InMemoryTransport } from "@modelcontextprotocol/sdk/inMemory.js";
import { PromptLabClient } from "../src/client.js";
import { registerTools } from "../src/tools.js";

/** A fake PromptLab backend recording every request, so the MCP layer is tested without Java or PostgreSQL. */
type Seen = { method: string; url: string; auth?: string; body?: any };
const seen: Seen[] = [];
let server: http.Server;
let baseUrl = "";

before(async () => {
  server = http.createServer((req, res) => {
    let raw = "";
    req.on("data", (c) => (raw += c));
    req.on("end", () => {
      const body = raw ? JSON.parse(raw) : undefined;
      seen.push({ method: req.method!, url: req.url!, auth: req.headers.authorization, body });
      const send = (status: number, payload: unknown) => {
        res.writeHead(status, { "Content-Type": "application/json" });
        res.end(JSON.stringify(payload));
      };
      if (req.headers.authorization !== "Basic " + Buffer.from("creator:demo1234").toString("base64"))
        return send(401, { code: "UNAUTHENTICATED", message: "bad creds" });
      if (req.url!.startsWith("/api/memories?")) {
        return send(200, { total: 1, items: [{ id: 7, scope: "PROJECT", category: "DECISION", content: "amounts in paise", pinned: false,
          active: true, projectId: 1, projectName: "Payroll", threadId: null, ownerName: "C", updatedAt: "now", internal: "x" }] });
      }
      if (req.url!.startsWith("/api/threads/999")) return send(404, { code: "NOT_FOUND", message: "Thread not found" });
      if (req.url === "/api/memories" && req.method === "POST") return send(201, { id: 8, ...body });
      if (req.url === "/api/threads/5/messages/external") return send(201, { id: 55, role: body.role });
      if (req.url === "/api/context/relevant") return send(200, { memories: [{ id: 7 }], recentMessages: [] });
      if (req.url === "/api/threads/5/summary") return send(200, { id: 5, summary: body.summary });
      if (req.url === "/api/threads" && req.method === "POST") return send(201, { id: 5, title: body.title });
      return send(500, { code: "UNEXPECTED", message: req.url });
    });
  });
  await new Promise<void>((r) => server.listen(0, "127.0.0.1", r));
  baseUrl = `http://127.0.0.1:${(server.address() as AddressInfo).port}`;
});

after(() => server.close());

async function connect(password = "demo1234") {
  const mcp = new McpServer({ name: "test", version: "0" });
  registerTools(mcp, new PromptLabClient({ baseUrl, username: "creator", password }));
  const [a, b] = InMemoryTransport.createLinkedPair();
  await mcp.connect(a);
  const client = new Client({ name: "test-client", version: "0" });
  await client.connect(b);
  return client;
}

function text(r: any): string {
  return r.content[0].text;
}

test("exposes the eight context tools", async () => {
  const c = await connect();
  const names = (await c.listTools()).tools.map((t) => t.name).sort();
  assert.deepEqual(names, ["append_message", "create_thread", "get_relevant_context", "list_threads", "read_thread",
    "save_memory", "search_memories", "update_thread_summary"]);
});

test("search_memories calls the backend with Basic auth and strips internal fields", async () => {
  const c = await connect();
  const r: any = await c.callTool({ name: "search_memories", arguments: { query: "paise", scope: "PROJECT" } });
  assert.equal(r.isError, undefined);
  const out = JSON.parse(text(r));
  assert.equal(out.memories[0].content, "amounts in paise");
  assert.equal(out.memories[0].internal, undefined);
  const call = seen.findLast((s) => s.url.startsWith("/api/memories?"))!;
  assert.match(call.url, /q=paise/);
  assert.match(call.url, /scope=PROJECT/);
});

test("invalid arguments are rejected before reaching the backend", async () => {
  const c = await connect();
  const before = seen.length;
  const r: any = await c.callTool({ name: "save_memory", arguments: { content: "x", scope: "GALAXY", category: "NOTE" } });
  assert.equal(r.isError, true);
  const r2: any = await c.callTool({ name: "save_memory", arguments: { content: "x", scope: "PROJECT", category: "DECISION" } });
  assert.equal(r2.isError, true);
  assert.match(text(r2), /projectId is required/);
  const r3: any = await c.callTool({ name: "read_thread", arguments: { threadId: -3 } });
  assert.equal(r3.isError, true);
  assert.equal(seen.length, before);
});

test("backend errors become useful tool errors", async () => {
  const c = await connect();
  const r: any = await c.callTool({ name: "read_thread", arguments: { threadId: 999 } });
  assert.equal(r.isError, true);
  assert.match(text(r), /NOT_FOUND/);
  assert.match(text(r), /not allowed to see it/);
  const bad = await connect("wrong");
  const r2: any = await bad.callTool({ name: "list_threads", arguments: {} });
  assert.equal(r2.isError, true);
  assert.match(text(r2), /credentials/);
});

test("write tools hit the shared Context API", async () => {
  const c = await connect();
  await c.callTool({ name: "create_thread", arguments: { title: "From Antigravity" } });
  await c.callTool({ name: "append_message", arguments: { threadId: 5, role: "ASSISTANT", content: "hi", clientName: "antigravity", modelLabel: "m" } });
  await c.callTool({ name: "save_memory", arguments: { content: "Use paise", scope: "PROJECT", category: "DECISION", projectId: 1 } });
  await c.callTool({ name: "update_thread_summary", arguments: { threadId: 5, summary: "S" } });
  const ctx: any = await c.callTool({ name: "get_relevant_context", arguments: { task: "store salary", threadId: 5 } });
  assert.equal(JSON.parse(text(ctx)).memories[0].id, 7);
  assert.deepEqual(seen.find((s) => s.url === "/api/threads/5/messages/external")!.body,
    { role: "ASSISTANT", content: "hi", clientName: "antigravity", modelLabel: "m" });
  assert.equal(seen.find((s) => s.url === "/api/memories" && s.method === "POST")!.body.source, "MCP");
});

test("stdio server: stdout carries only JSON-RPC, logs go to stderr without secrets", async () => {
  const { spawn } = await import("node:child_process");
  const path = await import("node:path");
  const url = await import("node:url");
  const entry = path.join(path.dirname(url.fileURLToPath(import.meta.url)), "..", "src", "index.js");
  const child = spawn(process.execPath, [entry], {
    env: { ...process.env, PROMPTLAB_API_URL: baseUrl, PROMPTLAB_USERNAME: "creator", PROMPTLAB_PASSWORD: "demo1234", PROMPTLAB_MCP_QUIET: "0" },
    stdio: ["pipe", "pipe", "pipe"],
  });
  let out = "", err = "";
  child.stdout.on("data", (d) => (out += d));
  child.stderr.on("data", (d) => (err += d));
  const send = (m: unknown) => child.stdin.write(JSON.stringify(m) + "\n");
  send({ jsonrpc: "2.0", id: 1, method: "initialize", params: { protocolVersion: "2025-06-18", capabilities: {}, clientInfo: { name: "t", version: "0" } } });
  send({ jsonrpc: "2.0", method: "notifications/initialized" });
  send({ jsonrpc: "2.0", id: 2, method: "tools/call", params: { name: "search_memories", arguments: { query: "paise" } } });
  const deadline = Date.now() + 5000;
  while (!out.includes('"id":2') && Date.now() < deadline) await new Promise((r) => setTimeout(r, 50));
  child.kill();
  const lines = out.trim().split("\n");
  for (const l of lines) assert.equal(JSON.parse(l).jsonrpc, "2.0");
  assert.match(out, /amounts in paise/);
  assert.match(err, /backend call/);
  assert.equal(err.includes("demo1234"), false);
  assert.equal(err.includes("amounts in paise"), false);
});
