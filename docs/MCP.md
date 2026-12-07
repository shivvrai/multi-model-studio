# PromptLab MCP server

`mcp-server/` is a stdio MCP server built on the official TypeScript SDK (`@modelcontextprotocol/sdk`). It calls the PromptLab REST API as one configured user (`PROMPTLAB_USERNAME`/`PROMPTLAB_PASSWORD`, sent with HTTP Basic). Every role and visibility rule is therefore enforced by the backend, exactly as it is for the UI.

| Tool | Backend call | Purpose |
|---|---|---|
| `search_memories` | `GET /api/memories?q=…` | Full-text search of the memories this user can see (scope/category filters) |
| `list_threads` | `GET /api/threads` | The user's threads, most recent first |
| `read_thread` | `GET /api/threads/{id}` | Summary plus recent messages, with the model of each reply |
| `create_thread` | `POST /api/threads` | New provider-neutral thread (optional project) |
| `get_relevant_context` | `POST /api/context/relevant` | Ranked memories and older messages for a query, optionally in a thread |
| `append_message` | `POST /api/threads/{id}/messages/external` | Store an exchange from another app (`source = MCP`, `external_client`) so later turns in any model can use it |
| `save_memory` | `POST /api/memories` | Save a durable memory (`source = MCP`) |
| `update_thread_summary` | `PUT /api/threads/{id}/summary` | Replace the user-written summary |

Arguments are validated with zod before any request is made. Backend errors are returned as tool errors with a readable message (for example, "PromptLab rejected the MCP server's credentials").

**Logging:** stderr only, because stdout is reserved for JSON-RPC. Each line contains the method, path, status and duration. Request bodies, message content and credentials are never logged. Set `PROMPTLAB_MCP_QUIET=1` to silence logging.

**Setup:** see README section 4 for the Antigravity `mcp_config.json` example. Any MCP client that can launch a stdio server works the same way: `command: node`, `args: [absolute path to dist/index.js]`, plus the three env vars.

**Limits, stated honestly:**
- This server does not read or sync the built-in memory of ChatGPT, Claude.ai, Antigravity or any other app. Context is shared only when the client calls these tools.
- Everything goes over local HTTP Basic auth to `localhost`. It is not hardened for remote exposure.
