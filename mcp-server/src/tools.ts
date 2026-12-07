import { McpServer } from "@modelcontextprotocol/sdk/server/mcp.js";
import { z } from "zod";
import { BackendError, PromptLabClient } from "./client.js";

const SCOPES = ["USER", "PROJECT", "WORKSPACE", "THREAD"] as const;
const CATEGORIES = ["PREFERENCE", "PROJECT_FACT", "DECISION", "CONSTRAINT", "OPEN_TASK", "REFERENCE", "NOTE"] as const;

const id = z.number().int().positive();

type ToolResult = { content: { type: "text"; text: string }[]; isError?: boolean };

function ok(data: unknown): ToolResult {
  return { content: [{ type: "text", text: JSON.stringify(data, null, 2) }] };
}

function fail(e: unknown): ToolResult {
  if (e instanceof BackendError) {
    const hint =
      e.status === 404 ? " (it does not exist, or this PromptLab user is not allowed to see it)"
        : e.status === 403 ? " (this PromptLab user lacks permission)"
        : "";
    const details = e.details.length ? `\nDetails: ${e.details.join("; ")}` : "";
    return { isError: true, content: [{ type: "text", text: `PromptLab error ${e.code}: ${e.message}${hint}${details}` }] };
  }
  return { isError: true, content: [{ type: "text", text: `Unexpected error: ${(e as Error).message}` }] };
}

async function run(fn: () => Promise<unknown>): Promise<ToolResult> {
  try {
    return ok(await fn());
  } catch (e) {
    return fail(e);
  }
}

/** Shapes a memory for tool output: no internal-only fields. */
function slimMemory(m: any) {
  return {
    id: m.id, scope: m.scope, category: m.category, content: m.content, pinned: m.pinned, active: m.active,
    projectId: m.projectId, projectName: m.projectName, threadId: m.threadId, owner: m.ownerName, updatedAt: m.updatedAt,
  };
}

/**
 * Registers the PromptLab context tools. Every tool calls the authenticated backend; access rules
 * (user / thread / project / workspace) are enforced there, so this server cannot widen access.
 */
export function registerTools(server: McpServer, client: PromptLabClient): void {
  server.registerTool(
    "search_memories",
    {
      title: "Search durable memories",
      description:
        "Full-text search over PromptLab durable memories (decisions, constraints, project facts, preferences) that the configured user may read.",
      inputSchema: {
        query: z.string().max(500).optional().describe("Keywords; omit to list recent/pinned memories"),
        scope: z.enum(SCOPES).optional(),
        category: z.enum(CATEGORIES).optional(),
        projectId: id.optional(),
        limit: z.number().int().min(1).max(50).default(10),
      },
    },
    async (a) =>
      run(async () => {
        const page: any = await client.get("/api/memories", {
          q: a.query, scope: a.scope, category: a.category, projectId: a.projectId, size: a.limit,
        });
        return { total: page.total, memories: page.items.map(slimMemory) };
      }),
  );

  server.registerTool(
    "list_threads",
    {
      title: "List conversation threads",
      description: "List the configured user's PromptLab conversation threads (most recently active first).",
      inputSchema: {
        query: z.string().max(200).optional(),
        projectId: id.optional(),
        limit: z.number().int().min(1).max(50).default(20),
      },
    },
    async (a) =>
      run(async () => {
        const page: any = await client.get("/api/threads", { q: a.query, projectId: a.projectId, size: a.limit });
        return {
          total: page.total,
          threads: page.items.map((t: any) => ({
            id: t.id, title: t.title, projectId: t.projectId, projectName: t.projectName, messageCount: t.messageCount,
            lastModel: t.lastModel, updatedAt: t.updatedAt, hasSummary: !!t.summary,
          })),
        };
      }),
  );

  server.registerTool(
    "read_thread",
    {
      title: "Read a conversation thread",
      description: "Read a thread's summary and its most recent messages, including which model produced each assistant reply.",
      inputSchema: { threadId: id, maxMessages: z.number().int().min(1).max(200).default(30) },
    },
    async (a) =>
      run(async () => {
        const t: any = await client.get(`/api/threads/${a.threadId}`, { limit: a.maxMessages });
        return {
          thread: { id: t.thread.id, title: t.thread.title, summary: t.thread.summary, projectId: t.thread.projectId },
          messages: t.messages.map((m: any) => ({
            id: m.id, role: m.role, status: m.status, content: m.content, model: m.modelIdentifier, provider: m.providerCode,
            source: m.source, externalClient: m.externalClient, createdAt: m.createdAt,
          })),
        };
      }),
  );

  server.registerTool(
    "create_thread",
    {
      title: "Create a conversation thread",
      description: "Create a new provider-neutral PromptLab thread, optionally linked to a project.",
      inputSchema: { title: z.string().min(1).max(200), projectId: id.optional() },
    },
    async (a) => run(() => client.post("/api/threads", { title: a.title, projectId: a.projectId })),
  );

  server.registerTool(
    "get_relevant_context",
    {
      title: "Get relevant context for a task",
      description:
        "Return the bounded context PromptLab would use for a new task: relevant memories, and (with threadId) the thread summary, recent messages and keyword-matched older messages. No model is called.",
      inputSchema: {
        task: z.string().min(1).max(10000).describe("What you are about to do"),
        threadId: id.optional(),
        projectId: id.optional(),
        maxMemories: z.number().int().min(1).max(20).default(5),
      },
    },
    async (a) =>
      run(() => client.post("/api/context/relevant", {
        task: a.task, threadId: a.threadId, projectId: a.projectId, maxMemories: a.maxMemories,
      })),
  );

  server.registerTool(
    "append_message",
    {
      title: "Append an external message to a thread",
      description:
        "Record a user or assistant message produced outside PromptLab (e.g. in Antigravity) so later turns with any model can use it.",
      inputSchema: {
        threadId: id,
        role: z.enum(["USER", "ASSISTANT"]),
        content: z.string().min(1).max(50000),
        clientName: z.string().max(80).default("mcp-client"),
        modelLabel: z.string().max(120).optional().describe("Model that produced an ASSISTANT message, if known"),
      },
    },
    async (a) =>
      run(() => client.post(`/api/threads/${a.threadId}/messages/external`, {
        role: a.role, content: a.content, clientName: a.clientName, modelLabel: a.modelLabel,
      })),
  );

  server.registerTool(
    "save_memory",
    {
      title: "Save a durable memory",
      description:
        "Save an explicit, durable fact (decision, constraint, project fact...). Only call this when the user asks to remember something.",
      inputSchema: {
        content: z.string().min(1).max(4000),
        scope: z.enum(SCOPES),
        category: z.enum(CATEGORIES),
        projectId: id.optional().describe("Required for PROJECT scope"),
        threadId: id.optional().describe("Required for THREAD scope"),
        pinned: z.boolean().default(false),
      },
    },
    async (a) => {
      if (a.scope === "PROJECT" && !a.projectId) return fail(new Error("projectId is required for PROJECT scope"));
      if (a.scope === "THREAD" && !a.threadId) return fail(new Error("threadId is required for THREAD scope"));
      return run(async () => slimMemory(await client.post("/api/memories", { ...a, source: "MCP" })));
    },
  );

  server.registerTool(
    "update_thread_summary",
    {
      title: "Update a thread summary",
      description: "Replace the user-maintained summary of a thread (sent to every model as context).",
      inputSchema: { threadId: id, summary: z.string().max(4000) },
    },
    async (a) => run(() => client.put(`/api/threads/${a.threadId}/summary`, { summary: a.summary })),
  );
}
