# PromptLab architecture

```
React UI (Vite :5173) ──/api proxy──┐
                                    ├──► Spring Boot API (:8080) ──► PostgreSQL 16 (Flyway V1, V2)
MCP client ─stdio─► mcp-server ─────┘          │
   (Antigravity, etc.)  (HTTP Basic)           └──► ProviderGateway ──► DemoAdapter | OpenAiAdapter | AnthropicAdapter
```

- **One source of truth.** PostgreSQL holds the prompts, experiments, runs, threads, messages, memories, usage and cost. The UI and the MCP server are both clients of the same authenticated REST API. Neither one talks to the database directly.
- **Provider-neutral storage.** Messages are stored as plain `USER`/`ASSISTANT` turns, each with the model that produced it. Each provider adapter converts these turns into its own request format, merging consecutive same-role turns and making sure the conversation starts and ends with a user turn. This lets any model continue any thread.
- **Execution.**
  - `POST /api/experiments` stores the experiment and one `PENDING` run per model in a single transaction, then dispatches each run to a virtual-thread executor. The response is `202`; `?wait=true` blocks until the runs finish.
  - Each run has its own timeout (`Future.get`) and its own error capture, so one failure, slow response or rate limit never affects the other runs.
  - A retry creates a new run (`attempt + 1`, `retry_of_run_id`) and marks the old one `superseded`. History is kept.
- **Demo mode.** `DemoAdapter` produces deterministic output that is clearly labelled as simulated. JSON output is built from the schema, with values pulled from the prompt's `Field Name: value` lines. It reports `usage_source = DEMO` and `cost_basis = DEMO`.
  - Markers for testing failure handling:
    - `[[demo:fail]]` or `[[demo:fail:openai]]`: the run fails.
    - `[[demo:flaky:anthropic]]`: fails on attempt 1 only.
    - `[[demo:timeout]]`: the run times out.
- **Structured output.** Each run records how JSON was requested:
  - `NATIVE_SCHEMA`: OpenAI `response_format: json_schema`, or Anthropic `output_config.format`.
  - `JSON_MODE`
  - `PROMPT_ONLY`
  - `NONE`

  Validation happens in two separate steps:
  1. Strict JSON parsing. A single code fence is unwrapped and flagged. Prose around the JSON is a syntax error.
  2. JSON Schema 2020-12 validation (networknt).

## Shared context assembly (`ContextAssembler`)

Each chat turn is built in this order:
1. System instructions (workspace setting).
2. The thread summary, written by the user. No AI call is made to produce it.
3. Up to **5** memories, ordered pinned first, then thread scope, then full-text rank against the new message.
4. Up to **3** relevant older messages that fall outside the recent window, found by `websearch_to_tsquery`/OR keyword `tsquery` against `conversation_messages.search_vector`.
5. The **20** most recent messages.
6. The new message.

`FAILED` assistant replies are stored and shown in the UI, but they are never used as context. Duplicates are removed: a memory that repeats a message, or a relevant message that is already in the recent window, is included only once.

The default budget is 32,000 characters. When a package is over budget, it is trimmed in this order:
1. Relevant older messages.
2. Unpinned memories.
3. The oldest recent messages, keeping at least 2.
4. The summary is truncated.
5. Long messages are truncated.

Each assistant message stores a `context_summary` (counts, approximate characters and tokens, whether trimming happened). `POST /api/threads/{id}/context-preview` returns the exact package without calling a model.

Explicit commands in a user message save a memory before the model is called:

| Command | Scope | Category |
|---|---|---|
| `Remember:` | USER | NOTE |
| `Decision:` | PROJECT if the thread is linked to a project, otherwise USER | DECISION |
| `Constraint:` | PROJECT if the thread is linked to a project, otherwise USER | CONSTRAINT |
| `Project memory:` | PROJECT (the thread must be linked to a project and the user must be a member) | PROJECT_FACT |

## Memory visibility

| Scope | Visible to |
|---|---|
| USER | the owner only (not even admins) |
| THREAD | the thread owner only |
| PROJECT | members of that project |
| WORKSPACE | everyone in the workspace (only admins and creators can write) |

## Tables (Flyway `V1__core_schema.sql`)

| Table | Purpose / key relationships |
|---|---|
| `workspaces`, `users`, `roles`, `user_roles` | Tenancy and RBAC (5 roles). Passwords are bcrypt hashes. |
| `projects`, `project_members` | Project-scoped memory visibility. |
| `workspace_settings` | Context budget, limits, execution mode. |
| `providers` | `api_key_env_var` holds the *name* of the env var, never a secret. |
| `models` → `providers` | Registry: identifier, capabilities (JSON schema, JSON mode, effort), limits, `enabled` (admin switch), `available` (offered by the current key), `source` (DISCOVERED from the key's model list, CONFIGURED via `OPENAI_MODELS`/`ANTHROPIC_MODELS`, or MANUAL), last sync time. No rows are seeded: `ModelDiscoveryService` fills them from the API keys on start and on demand. |
| `model_pricing` → `models` | Versioned, immutable prices (input/output/cached/long-context), source URL, verified date. Partial unique index allows one active version per model. |
| `prompts` → current `prompt_versions` (deferrable FK) | `prompt_versions` are append-only. (V3 dropped the old per-prompt editor grants: writers edit any existing prompt, as in the brief.) |
| `experiments` → `prompts`/`prompt_versions` | Snapshots of the system text, template, resolved prompt, variables and schema at run time. |
| `execution_runs` → `experiments`, `models` | Status, attempt and retry chain, response, error type, latency, JSON parse/schema results, provider metadata, demo flag. |
| `conversation_threads` → `users`, `projects` | Thread title and user-written summary. |
| `conversation_messages` → threads, models | Role, content, status, source (APP/MCP), external client, context summary, generated `tsvector`. |
| `memories` | Scope/target check constraint, category, pinned, active, source (MANUAL/MESSAGE/COMMAND/MCP), generated `tsvector`. |
| `usage_records` | Exactly one origin: a run, a chat message, or an LLM-judge call of an eval run (`judge_eval_run_id`, V4). Tokens (input/output/cached/reasoning), `usage_source`. |
| `cost_records` → `usage_records`, `model_pricing` | Cost snapshot: rates applied, pricing version, `cost_basis`, long-context flag. |
| `eval_suites` → `prompts` (V4) | A named set of test cases for one prompt. `archived` instead of deletion; name unique per prompt among live suites. |
| `eval_cases` → `eval_suites` | Variable values (jsonb), optional reference answer, `checks` (jsonb array), position. |
| `eval_runs` → `eval_suites`, `prompt_versions`, `models` | One run of a suite: pinned prompt version, model ids, optional judge model, DEMO/LIVE, status. |
| `eval_results` → `eval_runs`, `eval_cases`, `models`, `execution_runs` | One graded case × model: passed, score (0..1), per-check results (jsonb), judge score and reason. |
| `experiments.source`, `experiments.eval_run_id` (V4) | `EVAL` experiments are the case × model calls of eval runs; the playground history leaves them out by default. |

### Indexes worth noting

- GIN on `conversation_messages.search_vector` and `memories.search_vector` (full-text relevance).
- `(thread_id, created_at, id)` on messages (recent window).
- `(owner_id, updated_at DESC)` on threads (thread list).
- Partial `WHERE active` indexes on memories by owner/scope, project, thread and workspace.
- `(user_id, created_at DESC)` and `created_at DESC` on experiments (history pagination).
- `usage_records(created_at)`, `(model_id, created_at)` and `(prompt_id, created_at)` (date-filtered analytics).
- Partial unique `model_pricing(model_id) WHERE active`.

## LLM evals (`com.promptlab.evals`)

- `EvalService.startRun` validates the suite (cases, models, judge, variable values), inserts an `eval_runs` row and returns at once. A virtual thread runs the cases, three at a time. Each case calls `ExperimentService.createForEval`, which is the normal multi-model experiment path, so concurrency, timeouts, failure isolation, usage and cost are shared with the playground.
- `EvalGrader` is pure logic, which makes it unit-testable. It grades one output against a case's checks. The LLM judge is passed in as a function, so a missing judge gives SKIPPED and a judge failure gives ERROR, never a silent pass.
- The judge call goes through `ProviderGateway` like any model call. It sends a fixed system prompt (the task, reference and answer are data, not instructions) and asks for JSON `{score: 1-5, reason}`. The score field is an integer enum, which every provider's structured output accepts. Its usage is recorded with `UsageService.recordJudge`.
- `AnthropicAdapter.wireSchema` adapts any JSON Schema to what Anthropic structured outputs accept before the call. `JsonValidationService` still validates against the original schema.

## Models from API keys

`ModelDiscoveryService` runs once when the backend starts (`PROMPTLAB_MODEL_SYNC`, default on) and whenever an admin clicks
**Refresh from API keys** (`POST /api/models/sync`). For each provider:

1. No key: every DISCOVERED/CONFIGURED model of that provider becomes unavailable.
2. Otherwise it lists the key's models: Anthropic through the official Java SDK (`client.models().list()`, which reports display name,
   context window, max output, structured-output and effort support), OpenAI through `GET {OPENAI_BASE_URL}/models` filtered to chat
   models. With `OPENAI_MODELS` / `ANTHROPIC_MODELS` set, exactly those ids are registered instead.
3. New models are inserted enabled; existing ones are marked available and get the limits the provider reported. The admin's `enabled`
   flag, display name and prices are never overwritten. Models no longer listed become unavailable (history keeps pointing at them).
4. A model without a price gets one from `pricing/catalog.json` when the catalog knows it.

A rejected key (401/403) marks that provider's models unavailable; a network error leaves the registry as it was and reports the error.
Runs, chat turns and eval runs accept only models that are enabled **and** available (`ModelRegistryService.requireUsable`).

## Memory Ask & Multi-Model OpenRouter Chat (`com.promptlab.memory` + `com.promptlab.finance`)

General ChatGPT-style consumer assistant with scoped long-term user memory, side-by-side 1–4 model streaming, Text/JSON schema switch, and temporary chats, backed strictly by PostgreSQL (`V19`–`V23`; no Redis, vectors, file storage, or OCR):

```mermaid
flowchart LR
  User["User turn / Form"] --> Scope["Assistant memory_types & memory_write"]
  Scope -->|Memory ON & !temporary| ReadMem["Load CLEAR [M...] + VAGUE user_memories"]
  Scope -->|Finance category ONLY| Calc["FinanceCalculator BigDecimal [C...]"]
  ReadMem --> Assemble["MemoryContextAssembler (per-model history)"]
  Calc --> Assemble
  Assemble --> Stream["1-4 Models Parallel SSE (TEXT or JSON Schema)"]
  Stream -->|Finance category ONLY| Verify["FinanceNumberVerifier"]
  Stream -->|Post-reply @Async| Extract["MemoryExtractionService (Safety + Sensitive Gate + Reconcile)"]
  Extract --> DB[("user_memories (PGSQL)")]
```

- **Scoped assistants & Prompt Library controls (`prompts.memory_types`, `prompts.memory_write`, `prompts.icon`):** Approved assistants are grouped by category (`Science`, `Personal`, `Finance`, `Other`) and specify which memory types they can read (e.g. Science tutors read `[PROFILE, PREFERENCE, EDUCATION]` and never private `[FINANCE]`).
- **General user memory (`user_memories`, `memory_keys`, `users.memory_enabled`):** Supports 9 types (`PROFILE`, `PREFERENCE`, `WORK`, `EDUCATION`, `PERSONAL`, `GOAL`, `HEALTH`, `FINANCE`, `OTHER`), `CLEAR` / `VAGUE` clarity, partial unique index `(user_id, key) WHERE status = 'ACTIVE' AND clarity = 'CLEAR'`, `supersedes_id` history + **Undo**, `"forget that"` / `"don't have X anymore"` deletion, **Export my data** (`JSON`), **Delete all chats**, and **Forget everything**.
- **Safety & sensitive topic gating (`MemorySafetyFilter`, `MemoryExtractor`):** Credentials (passwords, OTPs, CVVs, Luhn card numbers, bank account numbers) are blocked before persistence; PAN/Aadhaar numbers are masked to last 4 digits. `HEALTH` and sensitive `PERSONAL` details (`religion`, `politics`, `sexuality`, `caste`) are never saved automatically unless the user asks (`"remember this"`) or confirms a suggestion chip.
- **Multi-model Ask + Text/JSON (`AskChatService`, `MemoryContextAssembler`):** Supports 1–4 parallel models with independent per-model history, independent **Retry** for failures, **Continue with this model**, 👍/👎 answer rating (`compare_feedback`), pre-send token & cost estimates (`CostEstimateService`), running chat totals, `Output: Text | JSON` switch (`JsonValidationService`), and temporary chats auto-purged after 24 hours.
- **Finance specialization preserved (`FinanceParser`, `FinanceCalculator`, `FinanceNumberVerifier`):** Runs strictly for `Finance`-category assistants (Indian number parsing `20k`/`2.5L`/`1 cr`, `BigDecimal` totals `[C...]`, ±5% form trust tolerance, 10× sanity check, post-answer numeric check).
- **Strict privacy:** Every `user_memories` and `ask_conversations` endpoint filters by `user_id` and returns `404` to everyone else (including admins); `GET /api/memory/admin/stats` returns aggregate counts only (zero user text/PII).
