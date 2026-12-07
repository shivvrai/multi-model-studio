#!/usr/bin/env node
import { McpServer } from "@modelcontextprotocol/sdk/server/mcp.js";
import { StdioServerTransport } from "@modelcontextprotocol/sdk/server/stdio.js";
import { configFromEnv, PromptLabClient } from "./client.js";
import { log } from "./log.js";
import { registerTools } from "./tools.js";

async function main() {
  const cfg = configFromEnv();
  const client = new PromptLabClient(cfg);
  const server = new McpServer({ name: "promptlab-context", version: "0.1.0" });
  registerTools(server, client);
  await server.connect(new StdioServerTransport());
  log("info", "PromptLab MCP server ready", { backend: cfg.baseUrl, user: cfg.username });
}

main().catch((e) => {
  log("error", "fatal: " + (e as Error).message);
  process.exit(1);
});
