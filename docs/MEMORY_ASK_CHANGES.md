# PromptLab: Post-Finance Transformation Report (`financial-context` → `feat/memory-ask`)

This document records every architectural, database, backend, frontend, sample-data, test, and UX change implemented on branch `feat/memory-ask` (`66eb424` through `60b7d64`) after branching away from the finance-only baseline commit `e7608fb` (`financial-context` / `feat/finance-ask`).

## 1. Executive Summary & Commit Timeline

After `e7608fb` (`financial-context`), Consumer Ask Mode was transformed from a finance-only vertical tool into **Memory Ask**: a general ChatGPT-style assistant with scoped long-term user memory across categories (`Science`, `Personal`, `Finance`, `Other`), OpenRouter-style parallel multi-model streaming, JSON schema switching, temporary chats, LLM-as-a-judge comparison, and an unobtrusive chat UI.

| Commit | Summary | Focus |
|---|---|---|
| `66eb424` | `feat(memory): add V22 schema, assistant memory scopes, and seeded category assistants` | Flyway `V22`, prompt scopes, sample assistants `05`–`08` |
| `31343b2` | `feat(memory): generalize memory store, multi-model Ask chat, JSON toggle, and temporary chats` | `com.promptlab.memory` backend services, `V23`, removal of legacy `FinanceChat/Memory/Profile` services |
| `65d4a3f` | `feat(memory-ui): add Your memory page, category scopes, multi-model Ask UI, and JSON switch` | `Memory.tsx` replacing `FinanceProfile.tsx`, `Ask.tsx`, `Prompts.tsx`, `Dashboard.tsx`, `types.ts` |
| `aabfdd3` | `test(memory): add MemoryDomainTest, MemoryAskIT, and updated Memory Ask docs` | `MemoryDomainTest`, `MemoryAskIT`, `README.md`, `docs/architecture.md`, `docs/API.md` |
| `ba3532d` | `fix(memory): preserve first-person clarity, 2-col card layout, and clean sample prefill` | First-person clarity cues, 2-column compare cards, sample placeholder fix |
| `7d0fdc5` | `refactor(ask): streamline ChatGPT-style Ask UI, filter batch prompts, and add judge rubric button` | Dropdown-first ChatGPT Ask UI, `judgeTurn` endpoint & rubric comparison |
| `5e714fa` | `style(ask): use full-width flex layout and compact welcome padding` | Full-width flex layout tuning |
| `485ffe2` | `fix(ask): natural chatbot replies, filler-safe name/interest extraction, and collapsible memory UI` | `V24`, filler-safe name & interest extraction, natural replies, `Noted (N)` / `Memory used (N)` UI toggles |
| `60b7d64` | `fix(demo): prioritize hobbies/interest over education_level when answering interest queries` | Ensure `hobbies` / `custom.interest` overrides older `education_level` on interest queries |

---

## 2. Database Schema & Migrations (`backend/src/main/resources/db/migration/`)

Old migrations (`V1`–`V21`) were preserved untouched; three additive migrations (`V22`–`V24`) were introduced:

- **V22 (`V22__memory_ask.sql`):**
  - `prompts`: added `memory_types TEXT[] NOT NULL DEFAULT ARRAY['PROFILE', 'PREFERENCE']`, `memory_write BOOLEAN NOT NULL DEFAULT TRUE`, `icon VARCHAR(40)`. Updated Finance-category prompts to `ARRAY['PROFILE', 'FINANCE', 'WORK']`.
  - `users`: added `memory_enabled BOOLEAN NOT NULL DEFAULT TRUE`.
  - `ask_conversations`: added `temporary BOOLEAN NOT NULL DEFAULT FALSE` + partial index `idx_ask_conversations_temporary_created`.
  - `ask_messages`: added `clarify_key`, `status`, `error_message`, `output_format`, `structured_output_mode`, `json_parse_status`, `schema_validation_status`, `schema_errors` (`JSONB`), `provider_metadata` (`JSONB`), `ttft_ms`, and index `idx_ask_messages_conv_model`.
  - `memory_keys`: seeded 24 structured keys across `PROFILE`, `PREFERENCE`, `WORK`, `EDUCATION`, `PERSONAL`, `GOAL`, and `HEALTH` (with sensitive keys flagged).
  - `user_memories`: general store supporting 9 types (`PROFILE`, `PREFERENCE`, `WORK`, `EDUCATION`, `PERSONAL`, `GOAL`, `HEALTH`, `FINANCE`, `OTHER`), `clarity` (`CLEAR | VAGUE`), `sensitive`, `source` (`FORM | CHAT | MANUAL | MIGRATED`), `supersedes_id`, and partial unique index `uq_user_memories_active_clear`.
  - Data migration: copied all `finance_facts` rows into `user_memories` as `type = 'FINANCE'`, preserving IDs and `supersedes_id` chains.
  - `memory_skip_stats`: aggregate-only counter table for `'OTHER'` and `'HYPOTHETICAL'` skips (zero PII).
- **V23 (`V23__ask_feedback.sql`):**
  - Added `ask_messages.rating` (`-1`, `1`) and linked `compare_feedback.ask_message_id` to feed workspace Improvements analytics.
- **V24 (`V24__general_assistant_memory_scope.sql`):**
  - Expanded `"General assistant"`'s `memory_types` to `['PROFILE', 'PREFERENCE', 'WORK', 'EDUCATION', 'PERSONAL', 'GOAL', 'OTHER']`.

---

## 3. Backend Architecture (`backend/src/main/java/com/promptlab/`)

- **Removed finance-only orchestration:** Deleted `FinanceChatService.java`, `FinanceMemoryService.java`, and `FinanceProfileService.java`, retaining `FinanceCalculator`, `FinanceNumberVerifier`, `FinanceParser`, and `FinanceExtractor` strictly for `Finance`-category assistants.
- **Added `com.promptlab.memory`:**
  - `MemoryModels`, `MemorySafetyFilter` (blocks passwords, OTPs, CVVs, Luhn cards, bank accounts; masks PAN/Aadhaar; gates `HEALTH` and sensitive `PERSONAL` categories), `MemoryExtractor` (deterministic subject/tense/clarity, `"remember this"`, `"forget that"`, filler-safe name & typo-resilient interest extraction), `MemoryExtractionService` (async extraction, suggestion chips, clarifications), `MemoryService` (user-scoped CRUD, undo, confirm, export, wipe, aggregate stats), `MemoryContextAssembler` (cache-ordered context + natural reply rules), `AskChatService` (1–4 model parallel SSE, retry, `TEXT`/`JSON`, `judgeTurn`, 24h temp-chat purge, pre-send cost estimates), `AskChatController`, and `MemoryController`.
- **Demo & Judge updates:** Updated `DemoAdapter`, `CompareJudge`, `PromptService`, and `PromptController`.

---

## 4. Seeded Category Assistants (`backend/src/main/resources/samples/prompts/`)

- `05-finance-assistant.json` (`Finance`), `06-science-tutor.json` (`Science`), `07-life-coach.json` (`Personal`), and `08-general-assistant.json` (`Other`).

---

## 5. Frontend UI (`frontend/src/`)

- Replaced `FinanceProfile.tsx` with `Memory.tsx` (`/memory` — "Your memory" across all 9 categories, undo/history, JSON export, delete chats, forget everything).
- Streamlined `Ask.tsx` into a ChatGPT-style interface with multi-model streaming, `Brief | Balanced | Detailed`, `Text | JSON`, `Temporary` chat toggle, `Judge rubric`, thumbs up/down, token/cost footer, and collapsible `Noted (N)` / `Memory used (N)` drawers.
- Updated `Prompts.tsx` (category, `memoryTypes`, `memoryWrite`, variable `factKey`), `Dashboard.tsx` (aggregate `AdminMemoryStats` card), `App.tsx`, and `types.ts`.

---

## 6. Verification

- **Frontend build:** `cd frontend && npm run build` (`tsc -b && vite build`) — passed in `212ms`.
- **Backend test suite:** `cd backend && ./mvnw test` — **152/152** tests passed (`0` failures, `0` errors, `0` skipped).
- **Live browser verification (`http://localhost:5173/ask`):** Verified natural quantum physics reply, `"Your interest topic is **physcis**."`, `"Nice to meet you, **Asha**!"` with collapsed `Noted (1)`, and `"Your name is **Asha**."`.
