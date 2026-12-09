# PromptLab — Software Architecture, Design & Requirements Documentation

| Field | Value |
|---|---|
| **Document ID** | `PL-ARCH-2026-12` |
| **System** | PromptLab: Multi-Model AI Studio & Memory Ask Platform |
| **Baseline Branch & Commit** | `main` (`2de984c`, merged from `feat/memory-ask` @ `886a879`) |
| **Schema Version** | PostgreSQL 16 · Flyway Migrations `V1`–`V26` |
| **Backend Stack** | Java 21 · Spring Boot 3.5.16 · Spring Security · `JdbcClient` · Virtual Threads · OpenAPI 3 |
| **Frontend Stack** | React 19 · TypeScript · Vite 8 · Tailwind CSS |
| **Status** | Production-ready Local MVP (`LIVE` and `DEMO` modes) |

---

## 1. Executive Summary

PromptLab is a full-stack, multi-model AI workspace built on **Java 21 + Spring Boot**, **PostgreSQL 16**, and **React 19 + TypeScript**. It serves two complementary experiences inside a single RBAC-governed platform:

1. **Engineering & Authoring Workbench (`/playground`, `/prompts`, `/evals`, `/compare`, `/improvements`, `/usage`, `/models`):** Prompt engineers and administrators create, version, test, evaluate (rule checks + LLM-as-Judge), and monitor prompts across multiple providers in parallel with strict schema validation and per-token cost accounting.
2. **Consumer Ask & Long-Term Memory Assistant (`/ask`, `/memory`):** A streamlined, ChatGPT-style + OpenRouter-style multi-model chat interface where consumers pick shared or private custom assistants, stream 1–4 models side by side, toggle clean **Text** or metadata-rich **JSON** views, and benefit from scoped, cross-chat long-term user memory stored directly in PostgreSQL.

---

## 2. Requirements Specification & Product Evolution ("What Was Asked")

This section records all core functional requirements and iterative design directives integrated into the current system:

| Req ID | Area | Requirement Summary | Implemented Solution |
|---|---|---|---|
| **REQ-01** | Core Workbench | Create versioned prompts with `{{variables}}`, execute across multiple models concurrently on virtual threads, isolate failures with per-model retry, validate JSON schemas, and track usage & USD cost. | `PromptService`, `ExperimentService`, `ProviderGateway`, `JsonValidationService`, `UsageService`, `CostCalculator` (`V1`–`V18`). |
| **REQ-02** | Structured Finance Foundation | Consumer Ask form intake, Indian currency/period parsing (`20k`, `2.5L`, `1 cr`), `BigDecimal` computed income/deductions, ±5% form trust rule, 10× sanity gate, post-answer numeric check, and strict owner `404` privacy. | `com.promptlab.finance` (`FinanceParser`, `FinanceCalculator`, `FinanceNumberVerifier`, `FinanceExtractor`) preserved for Finance-category prompts (`V19`–`V21`). |
| **REQ-03** | Generic Memory Ask Pivot | Generalize Ask away from finance-only into a ChatGPT-style assistant usable by any organization across `Science`, `Personal`, `Finance`, and `Other` categories, migrating `finance_facts` to `user_memories`. | Replaced finance-only orchestrators with `com.promptlab.memory.*`, `user_memories`, `memory_keys`, `Memory.tsx` (`/memory`), and `prompts.memory_types` / `memory_write` (`V22`–`V24`). |
| **REQ-04** | Multi-Model Chat & Text/JSON | Support 1–4 simultaneous models in Ask chat with isolated per-model history, independent retry, Continue with model, 👍/👎 voting (`compare_feedback`), LLM-as-Judge rubric verdict, pre-send cost estimates, and per-reply `Text \| JSON` switching. | `AskChatService.streamTurn`, `MemoryContextAssembler.buildModelPriorHistory`, `judgeTurn`, `V23__ask_feedback.sql`, `Ask.tsx`. |
| **REQ-05** | Natural Chat & Clean Ask UX | Eliminate `"Noted:"` / inline `[M#]` boilerplate from general chat; fix filler-word name extraction (`"my name is by te way asha"` → `"Asha"`) and interest-topic priority (`"physcis"` over `"Nursing student"`); move composer controls to the bottom; collapse History drawer and routine `Noted (N)` / `Memory used (N)` pills until inspected; add Scroll-to-bottom button; allow mid-chat assistant switching. | `MemoryExtractor`, `MemoryContextAssembler`, `DemoAdapter`, `PUT /api/ask/conversations/{id}/assistant`, streamlined `Ask.tsx`. |
| **REQ-06** | Library Cleanup & UI Focus | Prune legacy finance/demo prompts (`Personal finance helper`, `Personal finance Q&A assistant`, `Release notes for customers`, `Customer value classification`, `Synthetic payslip extraction`, `Support ticket triage`); open clicked prompts in a modal window with Editor + Run in Playground; remove Ask Category picker from editor; hide `Shared Context` and `Execution History` from sidebar; run server in `LIVE` mode. | `V25__prune_legacy_prompts.sql`, `DemoDataSeeder`, `Prompts.tsx`, `App.tsx`, `PROMPTLAB_MODE=live`. |
| **REQ-07** | Private Consumer System Prompts | Allow consumers to create, edit, and delete their own custom system prompts directly inside Ask, strictly stored and usable only by the creator (`404` to everyone else, including Admins). | `V26__personal_assistants.sql` (`personal_owner_id`), `/api/ask/personal-assistants`, `+` / `Pencil` modal in `Ask.tsx`. |
| **REQ-08** | Inline Playground Editing | Allow editing `System instructions` and `User template` directly in Playground (instead of read-only locking) with immediate test execution and one-click **Save as new version**. | `Playground.tsx` (`promptModified` live override + `savePromptChanges`). |

---

## 3. High-Level System Architecture

PromptLab uses a clean **Modular Monolith** on the backend coupled with a **Single-Page Application (SPA)** frontend and zero external cache/vector middleware — **PostgreSQL 16 is the single source of truth** for relational state, full-text search, memory versioning, and usage/cost accounting.

```mermaid
flowchart TB
    subgraph Client["Frontend SPA (React 19 · TypeScript · Vite :5173)"]
        AskUI["Ask Chat UI (/ask)"]
        MemUI["Your Memory UI (/memory)"]
        PgUI["Playground (/playground)"]
        LibUI["Prompt Library (/prompts)"]
        EvalUI["Evals & Usage (/evals, /usage)"]
    end

    subgraph API["Spring Boot 3.5 REST & SSE API (:8080)"]
        Security["Spring Security (HTTP Basic + Method @PreAuthorize RBAC)"]
        AskCtrl["AskChatController · MemoryController"]
        WorkCtrl["PromptController · ExperimentController · EvalController · AnalyticsController"]
    end

    subgraph Domain["Domain Services (Java 21 + Virtual Threads)"]
        AskSvc["AskChatService · MemoryContextAssembler"]
        MemSvc["MemoryService · MemoryExtractionService (@Async) · MemorySafetyFilter"]
        FinSvc["FinanceCalculator · FinanceNumberVerifier (Finance-only)"]
        ExecSvc["ExperimentService · EvalService · CompareJudge · CostCalculator"]
    end

    subgraph Gateway["Provider Gateway (No LangChain — Direct Adapters)"]
        PG["ProviderGateway (Retry, Timeout, JSON Validation)"]
        Adapters["OpenAIAdapter · AnthropicAdapter · DemoAdapter"]
    end

    DB[("PostgreSQL 16 (Flyway V1-V26)")]

    Client -->|"/api/* proxy"| Security
    Security --> AskCtrl
    Security --> WorkCtrl
    AskCtrl --> AskSvc
    AskCtrl --> MemSvc
    AskSvc --> FinSvc
    WorkCtrl --> ExecSvc
    AskSvc --> PG
    MemSvc --> PG
    ExecSvc --> PG
    PG --> Adapters
    AskSvc --> DB
    MemSvc --> DB
    ExecSvc --> DB
```

### Design Principles
- **Zero-framework LLM orchestration:** No LangChain or external orchestrator; deterministic context assembly (`MemoryContextAssembler`), retry/backoff (`ProviderGateway`), and schema checks (`JsonValidationService`) run directly in testable pure Java.
- **Virtual thread concurrency:** Multi-model Ask streaming and multi-model Playground/Eval runs fan out across Java 21 virtual threads with strict failure isolation per model card.
- **Provider-neutral threads & pricing:** Model switches mid-conversation never tie history to one vendor, and `model_pricing` versions ensure historical `cost_records` remain immutable when pricing changes.

---

## 4. Database Design & Entity-Relationship Architecture

All persistence lives in PostgreSQL 16 managed exclusively via Flyway (`V1` through `V26`).

```mermaid
erDiagram
    workspaces ||--o{ users : "contains"
    workspaces ||--o{ prompts : "scopes"
    workspaces ||--o{ user_memories : "scopes"
    workspaces ||--o{ memory_skip_stats : "aggregates"

    users ||--o{ prompts : "owner_id / personal_owner_id"
    users ||--o{ ask_conversations : "owns"
    users ||--o{ user_memories : "owns"
    users ||--o{ experiments : "runs"

    prompts ||--o{ prompt_versions : "immutable history"
    prompts ||--o{ ask_conversations : "active prompt_id"
    prompts ||--o{ eval_suites : "evaluated by"

    ask_conversations ||--o{ ask_messages : "turns"
    models ||--o{ ask_messages : "model_id reply"
    models ||--o{ model_pricing : "versioned rates"
    models ||--o{ execution_runs : "model_id run"

    ask_messages ||--o{ user_memories : "source_message_id"
    ask_messages ||--o{ compare_feedback : "ask_message_id"
    user_memories ||--o| user_memories : "supersedes_id"

    experiments ||--o{ execution_runs : "parallel runs"
    execution_runs ||--o| usage_records : "run tokens"
    usage_records ||--o| cost_records : "cost snapshot"
```

### Key Tables, Constraints & Indexes

| Table | Purpose | Critical Constraints & Indexes |
|---|---|---|
| `prompts` | Shared & personal assistant definitions (`category`, `status`, `memory_types TEXT[]`, `memory_write`, `personal_owner_id`). | Partial unique `uq_prompts_shared_name(workspace_id, name) WHERE personal_owner_id IS NULL`; `uq_prompts_personal_name(personal_owner_id, lower(name)) WHERE personal_owner_id IS NOT NULL`. |
| `prompt_versions` | Append-only content snapshots (`system_instructions`, `user_template`, `variables JSONB`, `output_format`, `output_schema JSON`). | `UNIQUE (prompt_id, version_number)`. FK from `prompts.current_version_id` (`DEFERRABLE`). |
| `ask_conversations` | Consumer Ask chats (`user_id`, `prompt_id`, `model_id`, `title`, `temporary`). | `idx_ask_conversations_user(user_id, updated_at DESC, id DESC)`; partial `idx_ask_conversations_temporary_created` for 24h cleanup. |
| `ask_messages` | Individual `USER` & `ASSISTANT` messages (`model_id`, `output_format`, `status`, `clarify_key`, `citations`, `memory_events`, `input_tokens`, `output_tokens`, `cost`, `ttft_ms`, `rating`). | `idx_ask_messages_conv_model(conversation_id, role, model_id, id)` enables fast per-model history filtering. |
| `user_memories` | Durable user facts across 9 types (`PROFILE`, `PREFERENCE`, `WORK`, `EDUCATION`, `PERSONAL`, `GOAL`, `HEALTH`, `FINANCE`, `OTHER`), `clarity` (`CLEAR`/`VAGUE`), `sensitive`, `source` (`FORM`/`CHAT`/`MANUAL`/`MIGRATED`), `status` (`ACTIVE`/`SUPERSEDED`/`DELETED`), `supersedes_id`. | Partial unique index `uq_user_memories_active_clear(user_id, key) WHERE status = 'ACTIVE' AND clarity = 'CLEAR'`; `idx_user_memories_user_history(user_id, key, id DESC)`. |
| `memory_keys` & `finance_fields` | Seeded catalog tables (`24` general keys + `20` finance keys) providing labels, default periods, sensitivity flags, and extraction synonyms. | `PRIMARY KEY (key)` with `TEXT[]` synonyms. |
| `memory_skip_stats` | Aggregate-only workspace counters for skipped `'OTHER'` and `'HYPOTHETICAL'` statements. | `PRIMARY KEY (workspace_id, reason)` — stores zero PII or text. |
| `experiments` & `execution_runs` | Playground & Eval point-in-time resolved prompt runs and per-model execution telemetry (`attempt`, `retry_of_run_id`, JSON parse & schema statuses). | Cascading cleanup on runs; nullable `experiments.prompt_id` preserves spend when prompts are pruned. |
| `usage_records` & `cost_records` | Immutable token & USD cost ledger across runs, chat answers, eval judges, and `MEMORY_EXTRACTION`. | `CHECK` constraint ensures single origin; `cost_records` snapshots exact per-token pricing version used. |

### Flyway Migration History Summary

| Range | Scope |
|---|---|
| `V1`–`V4` | Core tenancy, RBAC, prompt versions, shared context threads, memories, usage/cost ledger, and LLM Eval suites. |
| `V5`–`V14` | Dynamic API-key model discovery, Compare Chat, editable golden sets, judge prompt pinning, feedback links, TTFT, and LiteLLM pricing source tracking. |
| `V15`–`V18` | Usage origin extension (`other_origin`), user monthly budgets, prompt categories & variable metadata, `ResponseDetail` (`LOW`/`MEDIUM`/`HIGH`) mode. |
| `V19`–`V21` | Initial Finance Ask tables (`finance_fields`, `ask_conversations`, `ask_messages`, `finance_facts`), `MEMORY_EXTRACTION` usage origin, `CLEAR`/`VAGUE` clarity & trust rules. |
| `V22`–`V24` | **Memory Ask generalization:** `prompts.memory_types`/`memory_write`/`icon`, `users.memory_enabled`, `ask_conversations.temporary`, `ask_messages` OpenRouter fields, `memory_keys`, `user_memories` (migrating `finance_facts`), `memory_skip_stats`, `V23` `compare_feedback` Ask ratings, `V24` `General assistant` memory scope expansion. |
| `V25`–`V26` | **`V25`**: Pruned legacy finance/demo sample prompts while preserving historical spend ledger. **`V26`**: Added `prompts.personal_owner_id` & owner-unique partial index for private consumer system prompts. |

---

## 5. End-to-End Runtime Workflows & Sequence Flows

### 5.1 Multi-Model Consumer Ask + Post-Reply Async Memory Pipeline

```mermaid
sequenceDiagram
    actor U as Consumer Browser (Ask.tsx)
    participant C as AskChatController
    participant S as AskChatService
    participant M as MemoryService & FinanceCalc
    participant A as MemoryContextAssembler
    participant G as ProviderGateway (1-4 Virtual Threads)
    participant E as MemoryExtractionService (@Async)
    participant DB as PostgreSQL 16

    U->>C: POST /api/ask/conversations/{id}/messages/stream
    C->>S: streamTurn(user, convId, modelIds, detail, format)
    S->>DB: Verify conv.user_id == caller (else 404) & save USER msg
    S->>M: Load ACTIVE user_memories filtered by prompt.memory_types
    opt Finance-category assistant
        S->>M: FinanceCalculator.compute(CLEAR finance facts)
    end
    par For each selected modelId (1..4)
        S->>A: assemble(sysPrompt, allowedMemories, modelPriorHistory, question)
        Note over A: Keep prompt+memories pinned; trim oldest msgs to fit ctxWindow - cap - 5%
        S->>G: Stream via OpenAI/Anthropic/DemoAdapter
        G-->>U: SSE delta & model_done events (TTFT, tokens, cost)
        S->>DB: Persist ASSISTANT row + usage_records + cost_records
    end
    S->>E: @Async extractAsync(user, convId, userMsgId, text)
    E->>E: Pre-filter -> Safety check -> Classify (CLEAR/VAGUE/OTHER/HYPOTHETICAL)
    E->>DB: Transactional SUPERSEDED + INSERT user_memories (or skip stat)
    U->>C: GET /conversations/{id}/messages/{userMsgId} (status poll)
    C-->>U: Updated memoryEvents ("Noted (N)" pill or consent prompt)
```

### 5.2 Token Budgeting & Prompt Cache Ordering (`MemoryContextAssembler`)
To maximize provider prompt-cache hit rates and guarantee grounded answers even in long sessions:
1. **Static Prefix (Never Dropped):** Task `systemInstructions` + Grounding & natural conversation rules.
2. **Scoped User Context (Never Dropped):** `## What you know about the user` (`[M<id>]` confirmed `CLEAR` items) + separate `## Unconfirmed memories` (`VAGUE` items). Skipped entirely if `users.memory_enabled = false` or `temporary = true`.
3. **Finance Only (Never Dropped):** Field catalog + exact Java `BigDecimal` computed metrics `[C<n>]`.
4. **Per-Model Conversation Window (`historyBudget`):**
   $$\text{historyBudget} = \max\big(0,\ \max(800,\ \text{ctxWindow} - \text{reserveOut} - \text{buffer}) - \text{sysTokens} - \text{questionTokens}\big)$$
   where `reserveOut = max(256, outputCap)` and `buffer = max(200, 5% of ctxWindow)`. `buildModelPriorHistory` keeps all `USER` turns plus **only that model's own** successful `ASSISTANT` turns, packing **newest → oldest** and dropping oldest messages once full.

---

## 6. Security, Privacy & Safety Engineering

### 6.1 Role-Based Access Control (RBAC)
| Capability | `ADMIN` | `PROMPT_CREATOR` | `PROMPT_WRITER` | `ANALYST` | `CONSUMER` |
|---|---|---|---|---|---|
| Ask Chat & Own Memory (`/ask`, `/memory`) | Yes | Yes | No | No | Yes |
| Personal Custom Assistants (`/api/ask/personal-assistants`) | Own only | Own only | — | — | Own only |
| Create / Approve Shared Prompts | Create & Approve | Own prompts | Edit non-archived | Read | Read-only approved |
| Playground & Inline Edits | Full + Save | Full + Save | Full + Save | Read | Approved only |
| Other Users' Chats, Memories, or Personal Prompts | **404 Not Found** | **404 Not Found** | **404 Not Found** | **404 Not Found** | **404 Not Found** |
| Workspace Aggregate Memory Stats (`/api/memory/admin/stats`) | Counts only (no PII) | No | No | Counts only (no PII) | No |

### 6.2 Memory Safety Filter & Data Governance (`MemorySafetyFilter`)
- **Hard Secret Blocking:** Regex + Luhn checksum detection blocks passwords, OTPs, CVVs, Luhn-valid card numbers, and 9–18 digit bank account numbers before storage, surfacing `"For your safety I didn't save that"`.
- **PII Masking:** Indian PAN (`[A-Z]{5}[0-9]{4}[A-Z]`) and 12-digit Aadhaar patterns are masked down to their last 4 characters (`XXXXXX123A`, `XXXXXXXX9012`).
- **Sensitive Category Gate:** `HEALTH` and sensitive `PERSONAL` attributes (`religion`, `politics`, `sexuality`, `caste`) are never persisted automatically — they trigger an interactive **Yes / No** confirmation chip (`SUGGESTED`) unless explicitly prefixed with `"Remember this"`.
- **Subject & Clarity Safeguards:** Statements about third parties (`OTHER`: *"my friend earns 50L"*) or hypotheticals/wishes (`HYPOTHETICAL`: *"if I earned 1 crore"*) are never saved and increment `memory_skip_stats` counts only. Uncertain statements default safely to `VAGUE`, while explicit `"Forget that"` / `"Delete all chats"` / `"Forget everything"` actions immediately remove data.

---

## 7. Frontend Architecture & Key UX Workflows

- **ChatGPT-Style Ask Workspace ([Ask.tsx](file:///Users/yashmit/Downloads/multi-model-studio-main/frontend/src/pages/Ask.tsx)):**
  - **Minimal Top Chrome:** Collapsible **History** drawer toggle (hidden by default for full-width chat), **New chat**, and **Memory** shortcut.
  - **Bottom Composer Bar:** Textarea + **Send/Stop**, inline **Assistant** dropdown (switchable mid-chat across shared + `"My assistants"`), **`+`** / **Edit** private assistant modal, **Multi-model picker (1–4)**, **Answer detail** (`LOW`=Brief / `MEDIUM`=Balanced / `HIGH`=Detailed), **Text | JSON** output toggle, and live pre-send token + USD estimate (`~in · ~out · Est. $`).
  - **Assistant Cards:** Streaming markdown replies with per-card **Text | JSON** view switcher, **Continue**, **Retry**, **Judge rubric**, 👍/👎 rating, token/cost/latency/TTFT footer, and tucked `Noted (N)` / `Memory used (N)` inspection pills.
- **Your Memory Page ([Memory.tsx](file:///Users/yashmit/Downloads/multi-model-studio-main/frontend/src/pages/Memory.tsx)):** Displays confirmed vs. unconfirmed memories grouped by all 9 categories with source provenance, supersede history, Confirm/Edit/Delete/Undo, JSON export, Delete all chats, and Forget everything.
- **Prompt Library Modal & Playground Inline Editor ([Prompts.tsx](file:///Users/yashmit/Downloads/multi-model-studio-main/frontend/src/pages/Prompts.tsx), [Playground.tsx](file:///Users/yashmit/Downloads/multi-model-studio-main/frontend/src/pages/Playground.tsx)):** Clicking a prompt opens a modal window containing **Run in Playground** and the full **Editor**; Playground lets authorized users modify `System instructions` and `User template` inline and persist them back via **Save as new version**.

---

## 8. API Endpoint Summary

| Domain | Endpoints | Access Control |
|---|---|---|
| **Ask & Personal Assistants** | `GET /api/ask/assistants`, `GET/POST/PUT/DELETE /api/ask/personal-assistants[/{id}]`, `GET /api/ask/form-prefill`, `POST /api/ask/estimate`, `GET/POST /api/ask/conversations`, `GET/DELETE /api/ask/conversations/{id}`, `PUT /conversations/{id}/assistant`, `PUT /conversations/{id}/primary-model`, `POST /conversations/{id}/messages/stream`, `POST /messages/{mid}/retry/stream`, `PUT /messages/{mid}/rating`, `POST /turns/{uid}/judge` | `CONSUMER`, `ADMIN`, `PROMPT_CREATOR` (Conversations & personal prompts isolated strictly by owner `404`). |
| **Memory Profile** | `GET /api/memory/keys`, `GET/PUT /api/memory/settings`, `GET/POST /api/memory`, `PUT/DELETE /api/memory/{id}`, `POST /api/memory/{id}/undo`, `POST /api/memory/{id}/confirm`, `POST /confirm-suggestion`, `POST /dismiss-suggestion`, `DELETE /api/memory/chats`, `DELETE /api/memory/all`, `GET /api/memory/export`, `GET /api/memory/admin/stats` | Caller-owned `404`; `admin/stats` (`ADMIN`, `ANALYST`, aggregate counts only). |
| **Prompts, Experiments, Evals, Models** | `/api/prompts/**`, `/api/experiments/**`, `/api/evals/**`, `/api/compare-chats/**`, `/api/analytics/**`, `/api/models/**`, `/api/settings/**` | Enforced via Spring Security + service-layer ownership checks (`docs/API.md`). |

---

## 9. Verification & Operational Runbook

### Verified Build & Test Runs
- **Frontend Production Bundle (`cd frontend && npm run build`):** `tsc -b && vite build` passed cleanly in **194ms** on final commit `2de984c` (Ask detail fix) and **222ms** on `0818738` (Playground inline edit).
- **Personal Assistant & Ask Integration Suite (`./mvnw test -Dtest=MemoryAskIT`):** **4/4** integration tests passed cleanly (`0` failures, `0` errors) covering cross-assistant isolation, temp chat 24h purge, parallel multi-model retry + rubric judge + JSON schema + sensitive gate + safety skip, `"Asha"` / `"physcis"` extraction/recall, and `personalAssistantIsStrictlyPrivateToOwnerAndUsableOnlyByOwner` (`404` checks for `ADMIN` and peer users).
- **Full Backend Regression Suite (`./mvnw test`):** Verified **152/152** passing (`0` failures, `0` errors) prior to additive migrations `V25`–`V26` (`MemoryAskIT` + `SamplePromptsTest` re-verified passing after `V25` and `V26`).
- **Live Browser Verification (`http://localhost:5173/ask` in `LIVE` & `DEMO` modes against PostgreSQL 16):** Verified `200 OK` health checks, `V25` prompt pruning (`General assistant`, `Life coach`, `Science tutor` remaining), bottom composer layout, mid-chat assistant switching, per-card `Text | JSON` toggle, and collapsed `Noted (1)` chip behavior.

### Local Operations (`LIVE` Mode)
```bash
# 1. Ensure PostgreSQL 16 container is running
docker start promptlab-postgres

# 2. Start Backend API (port 8080, LIVE mode using .env keys)
cd backend && PROMPTLAB_MODE=live ./mvnw spring-boot:run

# 3. Start Frontend Dev Server (port 5173, proxies /api -> localhost:8080)
cd frontend && npm run dev
```
