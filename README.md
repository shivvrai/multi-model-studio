# PromptLab: Multi-Model AI Playground with Shared Context Memory

PromptLab is a local MVP of the **Multi-Model AI Prompt Playground** assignment. It lets a team:

- **Manage prompts** in a library with immutable versions and `{{variables}}`.
- **Compare models** by running one prompt on several OpenAI and Anthropic models at once. Each model's run is isolated, can be retried on its own, and shows structured-JSON validation, tokens, latency and estimated cost side by side.
- **Share context across models** through persistent, provider-neutral conversation threads plus a scoped memory library. Any model, and any MCP client (for example Google Antigravity), can continue the same conversation, because PostgreSQL owns the history.
- **Evaluate prompts with LLM evals**: save test cases for a prompt, run them on several models at once, and grade every output with rule checks and an optional LLM judge. The result is a pass-rate leaderboard per model with tokens, latency and cost.

Section 0 maps every acceptance criterion in the brief to where it is implemented. A 75-second captioned walkthrough is in [docs/demo/promptlab-demo.mp4](docs/demo/promptlab-demo.mp4). The shared context memory, the MCP server and LLM evals go beyond the brief: they are extras and are not needed for the core flow. (The brief lists automated model quality evaluation as out of scope. Evals were added later on request; see [LLM evals](#llm-evals).)

All bundled data is **synthetic**: fictional payslips, people and companies. Do not load real customer, employee, PAN, bank, payroll or tax data.

| Part | Stack | Folder |
|### Consumer experience (`/ask`)

- **Dedicated home & backend enforcement:** For `CONSUMER`, **Ask** (`/ask`) replaces **Playground** as their home page (`/` redirects to `/ask`). Admins and prompt creators can also open `/ask` from the sidebar to preview it. All prompt and experiment endpoints strip system instructions, prompt templates, resolved prompts, and version history (`403` on `/versions`, `/versions/{n}`, and `/resolve`) for pure consumers (`ConsumerPrompt` / sanitized `ExperimentView`), and restrict execution strictly to current `APPROVED` versions.
- **Categories & structured Input fields editor:** In **Prompt Library**, authors can set a prompt **Category** (`prompts.category` via Flyway V17) and configure each variable under **Input fields** (label, type: *Text*, *Long text*, *Number*, *Dropdown* with options, *Date*, *Yes / No*, help text, default value, and required flag), falling back to a humanized text field (`customer_name` → `Customer name`) when metadata is omitted. Required fields and types are validated on both client and server.
- **Chat-like answers, confidence sorting & feedback:** Consumers search approved prompts by name, description, or category, fill out the generated form, pick 1–6 enabled models with the live cost & budget estimator, and stream answers into a conversation thread (**Ask again** keeps previous runs above; **My history** replays past runs). JSON answers render as plain labels, bulleted lists, *Yes*/*No* badges, and a confidence bar (`0.92` → `92% confident`) with raw JSON and schema checks tucked behind **Show details**. Cards sort highest confidence first, completion order otherwise, and failures last with a friendly message and **Retry**. A top spend panel shows monthly spend vs personal budget (`GET /api/ask/spend`), and 👍/👎 ratings with optional comments (`PUT /api/runs/{runId}/rating`) feed directly into **Improvements**.

---|### Consumer experience (`/ask`)

- **Dedicated home & backend enforcement:** For `CONSUMER`, **Ask** (`/ask`) replaces **Playground** as their home page (`/` redirects to `/ask`). Admins and prompt creators can also open `/ask` from the sidebar to preview it. All prompt and experiment endpoints strip system instructions, prompt templates, resolved prompts, and version history (`403` on `/versions`, `/versions/{n}`, and `/resolve`) for pure consumers (`ConsumerPrompt` / sanitized `ExperimentView`), and restrict execution strictly to current `APPROVED` versions.
- **Categories & structured Input fields editor:** In **Prompt Library**, authors can set a prompt **Category** (`prompts.category` via Flyway V17) and configure each variable under **Input fields** (label, type: *Text*, *Long text*, *Number*, *Dropdown* with options, *Date*, *Yes / No*, help text, default value, and required flag), falling back to a humanized text field (`customer_name` → `Customer name`) when metadata is omitted. Required fields and types are validated on both client and server.
- **Chat-like answers, confidence sorting & feedback:** Consumers search approved prompts by name, description, or category, fill out the generated form, pick 1–6 enabled models with the live cost & budget estimator, and stream answers into a conversation thread (**Ask again** keeps previous runs above; **My history** replays past runs). JSON answers render as plain labels, bulleted lists, *Yes*/*No* badges, and a confidence bar (`0.92` → `92% confident`) with raw JSON and schema checks tucked behind **Show details**. Cards sort highest confidence first, completion order otherwise, and failures last with a friendly message and **Retry**. A top spend panel shows monthly spend vs personal budget (`GET /api/ask/spend`), and 👍/👎 ratings with optional comments (`PUT /api/runs/{runId}/rating`) feed directly into **Improvements**.

---|### Consumer experience (`/ask`)

- **Dedicated home & backend enforcement:** For `CONSUMER`, **Ask** (`/ask`) replaces **Playground** as their home page (`/` redirects to `/ask`). Admins and prompt creators can also open `/ask` from the sidebar to preview it. All prompt and experiment endpoints strip system instructions, prompt templates, resolved prompts, and version history (`403` on `/versions`, `/versions/{n}`, and `/resolve`) for pure consumers (`ConsumerPrompt` / sanitized `ExperimentView`), and restrict execution strictly to current `APPROVED` versions.
- **Categories & structured Input fields editor:** In **Prompt Library**, authors can set a prompt **Category** (`prompts.category` via Flyway V17) and configure each variable under **Input fields** (label, type: *Text*, *Long text*, *Number*, *Dropdown* with options, *Date*, *Yes / No*, help text, default value, and required flag), falling back to a humanized text field (`customer_name` → `Customer name`) when metadata is omitted. Required fields and types are validated on both client and server.
- **Chat-like answers, confidence sorting & feedback:** Consumers search approved prompts by name, description, or category, fill out the generated form, pick 1–6 enabled models with the live cost & budget estimator, and stream answers into a conversation thread (**Ask again** keeps previous runs above; **My history** replays past runs). JSON answers render as plain labels, bulleted lists, *Yes*/*No* badges, and a confidence bar (`0.92` → `92% confident`) with raw JSON and schema checks tucked behind **Show details**. Cards sort highest confidence first, completion order otherwise, and failures last with a friendly message and **Retry**. A top spend panel shows monthly spend vs personal budget (`GET /api/ask/spend`), and 👍/👎 ratings with optional comments (`PUT /api/runs/{runId}/rating`) feed directly into **Improvements**.

---|
| API | Java 21, Spring Boot 3.5, Spring Security, JDBC, Flyway, springdoc OpenAPI | `backend/` |
| Database | PostgreSQL 16 (Docker Compose), full-text search via `tsvector` and GIN | `docker-compose.yml` |
| UI | React 19, TypeScript, Vite | `frontend/` |
| MCP server | TypeScript, official `@modelcontextprotocol/sdk`, stdio | `mcp-server/` |

More detail lives in `docs/`:

- [architecture.md](docs/architecture.md): design, tables, indexes, context assembly.
- [API.md](docs/API.md): REST endpoints.
- [MCP.md](docs/MCP.md): MCP tools and client setup.
- [PRICING.md](docs/PRICING.md): the bundled price catalog and cost rules.

### Consumer experience (`/ask`)

- **Dedicated home & backend enforcement:** For `CONSUMER`, **Ask** (`/ask`) replaces **Playground** as their home page (`/` redirects to `/ask`). Admins and prompt creators can also open `/ask` from the sidebar to preview it. All prompt and experiment endpoints strip system instructions, prompt templates, resolved prompts, and version history (`403` on `/versions`, `/versions/{n}`, and `/resolve`) for pure consumers (`ConsumerPrompt` / sanitized `ExperimentView`), and restrict execution strictly to current `APPROVED` versions.
- **Categories & structured Input fields editor:** In **Prompt Library**, authors can set a prompt **Category** (`prompts.category` via Flyway V17) and configure each variable under **Input fields** (label, type: *Text*, *Long text*, *Number*, *Dropdown* with options, *Date*, *Yes / No*, help text, default value, and required flag), falling back to a humanized text field (`customer_name` → `Customer name`) when metadata is omitted. Required fields and types are validated on both client and server.
- **Chat-like answers, confidence sorting & feedback:** Consumers search approved prompts by name, description, or category, fill out the generated form, pick 1–6 enabled models with the live cost & budget estimator, and stream answers into a conversation thread (**Ask again** keeps previous runs above; **My history** replays past runs). JSON answers render as plain labels, bulleted lists, *Yes*/*No* badges, and a confidence bar (`0.92` → `92% confident`) with raw JSON and schema checks tucked behind **Show details**. Cards sort highest confidence first, completion order otherwise, and failures last with a friendly message and **Retry**. A top spend panel shows monthly spend vs personal budget (`GET /api/ask/spend`), and 👍/👎 ratings with optional comments (`PUT /api/runs/{runId}/rating`) feed directly into **Improvements**.

---

## 0. Assignment coverage

| Acceptance criterion (from the brief) | Where |
|### Consumer experience (`/ask`)

- **Dedicated home & backend enforcement:** For `CONSUMER`, **Ask** (`/ask`) replaces **Playground** as their home page (`/` redirects to `/ask`). Admins and prompt creators can also open `/ask` from the sidebar to preview it. All prompt and experiment endpoints strip system instructions, prompt templates, resolved prompts, and version history (`403` on `/versions`, `/versions/{n}`, and `/resolve`) for pure consumers (`ConsumerPrompt` / sanitized `ExperimentView`), and restrict execution strictly to current `APPROVED` versions.
- **Categories & structured Input fields editor:** In **Prompt Library**, authors can set a prompt **Category** (`prompts.category` via Flyway V17) and configure each variable under **Input fields** (label, type: *Text*, *Long text*, *Number*, *Dropdown* with options, *Date*, *Yes / No*, help text, default value, and required flag), falling back to a humanized text field (`customer_name` → `Customer name`) when metadata is omitted. Required fields and types are validated on both client and server.
- **Chat-like answers, confidence sorting & feedback:** Consumers search approved prompts by name, description, or category, fill out the generated form, pick 1–6 enabled models with the live cost & budget estimator, and stream answers into a conversation thread (**Ask again** keeps previous runs above; **My history** replays past runs). JSON answers render as plain labels, bulleted lists, *Yes*/*No* badges, and a confidence bar (`0.92` → `92% confident`) with raw JSON and schema checks tucked behind **Show details**. Cards sort highest confidence first, completion order otherwise, and failures last with a friendly message and **Retry**. A top spend panel shows monthly spend vs personal budget (`GET /api/ask/spend`), and 👍/👎 ratings with optional comments (`PUT /api/runs/{runId}/rating`) feed directly into **Improvements**.

---|### Consumer experience (`/ask`)

- **Dedicated home & backend enforcement:** For `CONSUMER`, **Ask** (`/ask`) replaces **Playground** as their home page (`/` redirects to `/ask`). Admins and prompt creators can also open `/ask` from the sidebar to preview it. All prompt and experiment endpoints strip system instructions, prompt templates, resolved prompts, and version history (`403` on `/versions`, `/versions/{n}`, and `/resolve`) for pure consumers (`ConsumerPrompt` / sanitized `ExperimentView`), and restrict execution strictly to current `APPROVED` versions.
- **Categories & structured Input fields editor:** In **Prompt Library**, authors can set a prompt **Category** (`prompts.category` via Flyway V17) and configure each variable under **Input fields** (label, type: *Text*, *Long text*, *Number*, *Dropdown* with options, *Date*, *Yes / No*, help text, default value, and required flag), falling back to a humanized text field (`customer_name` → `Customer name`) when metadata is omitted. Required fields and types are validated on both client and server.
- **Chat-like answers, confidence sorting & feedback:** Consumers search approved prompts by name, description, or category, fill out the generated form, pick 1–6 enabled models with the live cost & budget estimator, and stream answers into a conversation thread (**Ask again** keeps previous runs above; **My history** replays past runs). JSON answers render as plain labels, bulleted lists, *Yes*/*No* badges, and a confidence bar (`0.92` → `92% confident`) with raw JSON and schema checks tucked behind **Show details**. Cards sort highest confidence first, completion order otherwise, and failures last with a friendly message and **Retry**. A top spend panel shows monthly spend vs personal budget (`GET /api/ask/spend`), and 👍/👎 ratings with optional comments (`PUT /api/runs/{runId}/rating`) feed directly into **Improvements**.

---|
| Create and save a prompt (name, description, system and user prompt, `{{variables}}`) | **Prompt Library** page; `POST/PUT /api/prompts`; every edit is a new row in `prompt_versions` |
| Run the same prompt against at least two models, in parallel | **Playground**: pick up to 6 models from OpenAI and Anthropic (the UI asks for 2 or more to compare); runs execute concurrently on virtual threads |
| Outputs side by side | One card per model, laid out in columns; each card fills in independently |
| Token consumption per model (input, output, total) | Each card; stored in `usage_records` with its source (provider-reported, estimated, or demo) |
| Execution cost calculated and displayed | Each card; `cost_records` keeps the rate used. Prices live in the DB and can be changed on **Model Registry** |
| Execution latency displayed | Each card (ms); stored on `execution_runs` |
| JSON responses generated and validated against a schema | JSON mode with native structured output where the model supports it. Syntax and schema validation are shown separately, with the schema errors. Copy and download buttons. The schema can be generated from an example JSON |
| One model failing doesn't fail the experiment | Failures, timeouts and rate limits stay on their own card; **Retry this model only** |
| Execution history persisted | **Execution History** page with filters and pagination; open any past experiment to compare again |
| Basic usage dashboard | **Usage & Spend**: totals, model-wise and prompt-wise usage and spend, per day, recent calls, date filters |
| Role-based access (Admin, Prompt Creator, Prompt Writer, Consumer, Analyst) | Enforced in the backend on every request (see the role table below); the UI hides what a role can't use |
| Runs locally with documented setup | Section 2 below; Docker Compose for Postgres; Maven wrapper; Swagger at `/swagger-ui.html` |

Deliverables:

| Deliverable | Location |
|### Consumer experience (`/ask`)

- **Dedicated home & backend enforcement:** For `CONSUMER`, **Ask** (`/ask`) replaces **Playground** as their home page (`/` redirects to `/ask`). Admins and prompt creators can also open `/ask` from the sidebar to preview it. All prompt and experiment endpoints strip system instructions, prompt templates, resolved prompts, and version history (`403` on `/versions`, `/versions/{n}`, and `/resolve`) for pure consumers (`ConsumerPrompt` / sanitized `ExperimentView`), and restrict execution strictly to current `APPROVED` versions.
- **Categories & structured Input fields editor:** In **Prompt Library**, authors can set a prompt **Category** (`prompts.category` via Flyway V17) and configure each variable under **Input fields** (label, type: *Text*, *Long text*, *Number*, *Dropdown* with options, *Date*, *Yes / No*, help text, default value, and required flag), falling back to a humanized text field (`customer_name` → `Customer name`) when metadata is omitted. Required fields and types are validated on both client and server.
- **Chat-like answers, confidence sorting & feedback:** Consumers search approved prompts by name, description, or category, fill out the generated form, pick 1–6 enabled models with the live cost & budget estimator, and stream answers into a conversation thread (**Ask again** keeps previous runs above; **My history** replays past runs). JSON answers render as plain labels, bulleted lists, *Yes*/*No* badges, and a confidence bar (`0.92` → `92% confident`) with raw JSON and schema checks tucked behind **Show details**. Cards sort highest confidence first, completion order otherwise, and failures last with a friendly message and **Retry**. A top spend panel shows monthly spend vs personal budget (`GET /api/ask/spend`), and 👍/👎 ratings with optional comments (`PUT /api/runs/{runId}/rating`) feed directly into **Improvements**.

---|### Consumer experience (`/ask`)

- **Dedicated home & backend enforcement:** For `CONSUMER`, **Ask** (`/ask`) replaces **Playground** as their home page (`/` redirects to `/ask`). Admins and prompt creators can also open `/ask` from the sidebar to preview it. All prompt and experiment endpoints strip system instructions, prompt templates, resolved prompts, and version history (`403` on `/versions`, `/versions/{n}`, and `/resolve`) for pure consumers (`ConsumerPrompt` / sanitized `ExperimentView`), and restrict execution strictly to current `APPROVED` versions.
- **Categories & structured Input fields editor:** In **Prompt Library**, authors can set a prompt **Category** (`prompts.category` via Flyway V17) and configure each variable under **Input fields** (label, type: *Text*, *Long text*, *Number*, *Dropdown* with options, *Date*, *Yes / No*, help text, default value, and required flag), falling back to a humanized text field (`customer_name` → `Customer name`) when metadata is omitted. Required fields and types are validated on both client and server.
- **Chat-like answers, confidence sorting & feedback:** Consumers search approved prompts by name, description, or category, fill out the generated form, pick 1–6 enabled models with the live cost & budget estimator, and stream answers into a conversation thread (**Ask again** keeps previous runs above; **My history** replays past runs). JSON answers render as plain labels, bulleted lists, *Yes*/*No* badges, and a confidence bar (`0.92` → `92% confident`) with raw JSON and schema checks tucked behind **Show details**. Cards sort highest confidence first, completion order otherwise, and failures last with a friendly message and **Retry**. A top spend panel shows monthly spend vs personal budget (`GET /api/ask/spend`), and 👍/👎 ratings with optional comments (`PUT /api/runs/{runId}/rating`) feed directly into **Improvements**.

---|
| Frontend source | `frontend/` |
| Backend source | `backend/` |
| Database schema and migrations | `backend/src/main/resources/db/migration/` (Flyway V1 schema, V2 reference data, V3 writer edits, V4 LLM evals, V5 models from API keys, V6 compare chat) |
| API documentation | Swagger UI at http://localhost:8080/swagger-ui.html, plus [docs/API.md](docs/API.md) |
| README with setup | This file |
| Sample prompts and JSON schemas | `backend/src/main/resources/samples/prompts/` (seeded on first start, see section 2) |
| Sample eval suites (extra) | `backend/src/main/resources/samples/evals/` (seeded on first start, see [LLM evals](#llm-evals)) |
| Short demo | [docs/demo/promptlab-demo.mp4](docs/demo/promptlab-demo.mp4); re-record with `frontend/scripts/record-demo.mjs` |

### Consumer experience (`/ask`)

- **Dedicated home & backend enforcement:** For `CONSUMER`, **Ask** (`/ask`) replaces **Playground** as their home page (`/` redirects to `/ask`). Admins and prompt creators can also open `/ask` from the sidebar to preview it. All prompt and experiment endpoints strip system instructions, prompt templates, resolved prompts, and version history (`403` on `/versions`, `/versions/{n}`, and `/resolve`) for pure consumers (`ConsumerPrompt` / sanitized `ExperimentView`), and restrict execution strictly to current `APPROVED` versions.
- **Categories & structured Input fields editor:** In **Prompt Library**, authors can set a prompt **Category** (`prompts.category` via Flyway V17) and configure each variable under **Input fields** (label, type: *Text*, *Long text*, *Number*, *Dropdown* with options, *Date*, *Yes / No*, help text, default value, and required flag), falling back to a humanized text field (`customer_name` → `Customer name`) when metadata is omitted. Required fields and types are validated on both client and server.
- **Chat-like answers, confidence sorting & feedback:** Consumers search approved prompts by name, description, or category, fill out the generated form, pick 1–6 enabled models with the live cost & budget estimator, and stream answers into a conversation thread (**Ask again** keeps previous runs above; **My history** replays past runs). JSON answers render as plain labels, bulleted lists, *Yes*/*No* badges, and a confidence bar (`0.92` → `92% confident`) with raw JSON and schema checks tucked behind **Show details**. Cards sort highest confidence first, completion order otherwise, and failures last with a friendly message and **Retry**. A top spend panel shows monthly spend vs personal budget (`GET /api/ask/spend`), and 👍/👎 ratings with optional comments (`PUT /api/runs/{runId}/rating`) feed directly into **Improvements**.

---

## 1. Prerequisites

| Tool | Version | Check |
|### Consumer experience (`/ask`)

- **Dedicated home & backend enforcement:** For `CONSUMER`, **Ask** (`/ask`) replaces **Playground** as their home page (`/` redirects to `/ask`). Admins and prompt creators can also open `/ask` from the sidebar to preview it. All prompt and experiment endpoints strip system instructions, prompt templates, resolved prompts, and version history (`403` on `/versions`, `/versions/{n}`, and `/resolve`) for pure consumers (`ConsumerPrompt` / sanitized `ExperimentView`), and restrict execution strictly to current `APPROVED` versions.
- **Categories & structured Input fields editor:** In **Prompt Library**, authors can set a prompt **Category** (`prompts.category` via Flyway V17) and configure each variable under **Input fields** (label, type: *Text*, *Long text*, *Number*, *Dropdown* with options, *Date*, *Yes / No*, help text, default value, and required flag), falling back to a humanized text field (`customer_name` → `Customer name`) when metadata is omitted. Required fields and types are validated on both client and server.
- **Chat-like answers, confidence sorting & feedback:** Consumers search approved prompts by name, description, or category, fill out the generated form, pick 1–6 enabled models with the live cost & budget estimator, and stream answers into a conversation thread (**Ask again** keeps previous runs above; **My history** replays past runs). JSON answers render as plain labels, bulleted lists, *Yes*/*No* badges, and a confidence bar (`0.92` → `92% confident`) with raw JSON and schema checks tucked behind **Show details**. Cards sort highest confidence first, completion order otherwise, and failures last with a friendly message and **Retry**. A top spend panel shows monthly spend vs personal budget (`GET /api/ask/spend`), and 👍/👎 ratings with optional comments (`PUT /api/runs/{runId}/rating`) feed directly into **Improvements**.

---|### Consumer experience (`/ask`)

- **Dedicated home & backend enforcement:** For `CONSUMER`, **Ask** (`/ask`) replaces **Playground** as their home page (`/` redirects to `/ask`). Admins and prompt creators can also open `/ask` from the sidebar to preview it. All prompt and experiment endpoints strip system instructions, prompt templates, resolved prompts, and version history (`403` on `/versions`, `/versions/{n}`, and `/resolve`) for pure consumers (`ConsumerPrompt` / sanitized `ExperimentView`), and restrict execution strictly to current `APPROVED` versions.
- **Categories & structured Input fields editor:** In **Prompt Library**, authors can set a prompt **Category** (`prompts.category` via Flyway V17) and configure each variable under **Input fields** (label, type: *Text*, *Long text*, *Number*, *Dropdown* with options, *Date*, *Yes / No*, help text, default value, and required flag), falling back to a humanized text field (`customer_name` → `Customer name`) when metadata is omitted. Required fields and types are validated on both client and server.
- **Chat-like answers, confidence sorting & feedback:** Consumers search approved prompts by name, description, or category, fill out the generated form, pick 1–6 enabled models with the live cost & budget estimator, and stream answers into a conversation thread (**Ask again** keeps previous runs above; **My history** replays past runs). JSON answers render as plain labels, bulleted lists, *Yes*/*No* badges, and a confidence bar (`0.92` → `92% confident`) with raw JSON and schema checks tucked behind **Show details**. Cards sort highest confidence first, completion order otherwise, and failures last with a friendly message and **Retry**. A top spend panel shows monthly spend vs personal budget (`GET /api/ask/spend`), and 👍/👎 ratings with optional comments (`PUT /api/runs/{runId}/rating`) feed directly into **Improvements**.

---|### Consumer experience (`/ask`)

- **Dedicated home & backend enforcement:** For `CONSUMER`, **Ask** (`/ask`) replaces **Playground** as their home page (`/` redirects to `/ask`). Admins and prompt creators can also open `/ask` from the sidebar to preview it. All prompt and experiment endpoints strip system instructions, prompt templates, resolved prompts, and version history (`403` on `/versions`, `/versions/{n}`, and `/resolve`) for pure consumers (`ConsumerPrompt` / sanitized `ExperimentView`), and restrict execution strictly to current `APPROVED` versions.
- **Categories & structured Input fields editor:** In **Prompt Library**, authors can set a prompt **Category** (`prompts.category` via Flyway V17) and configure each variable under **Input fields** (label, type: *Text*, *Long text*, *Number*, *Dropdown* with options, *Date*, *Yes / No*, help text, default value, and required flag), falling back to a humanized text field (`customer_name` → `Customer name`) when metadata is omitted. Required fields and types are validated on both client and server.
- **Chat-like answers, confidence sorting & feedback:** Consumers search approved prompts by name, description, or category, fill out the generated form, pick 1–6 enabled models with the live cost & budget estimator, and stream answers into a conversation thread (**Ask again** keeps previous runs above; **My history** replays past runs). JSON answers render as plain labels, bulleted lists, *Yes*/*No* badges, and a confidence bar (`0.92` → `92% confident`) with raw JSON and schema checks tucked behind **Show details**. Cards sort highest confidence first, completion order otherwise, and failures last with a friendly message and **Retry**. A top spend panel shows monthly spend vs personal budget (`GET /api/ask/spend`), and 👍/👎 ratings with optional comments (`PUT /api/runs/{runId}/rating`) feed directly into **Improvements**.

---|
| Docker Desktop (or Docker Engine) | any recent | `docker --version` |
| Java JDK | **21** | `java -version` |
| Node.js | **22.12+** (or 20.19+) | `node -v` |

You don't need Maven: the backend ships the Maven wrapper (`mvnw` / `mvnw.cmd`).

## 2. Run it

**Where your API keys go:** copy `.env.example` to `.env` in the project folder (next to `docker-compose.yml`) and fill in
`OPENAI_API_KEY` and/or `ANTHROPIC_API_KEY`. That is the only place a key goes. See [section 3](#3-api-keys-models-and-live-mode) for details.
With no key at all the app still starts, but there are no models to pick until you add one.

Open three terminals in the project folder.

**Terminal 1: database and API**

```bash
docker compose up -d                 # PostgreSQL on localhost:5432 (db/user/password: promptlab)
cd backend
./mvnw spring-boot:run               # Windows PowerShell or cmd: .\mvnw.cmd spring-boot:run
```

Flyway creates the schema on first start. The backend then asks each provider which models your key can use and registers them (the log
shows `Model sync openai: OK (N models offered ...)`). The API listens on http://localhost:8080. Swagger UI is at http://localhost:8080/swagger-ui.html.

**Terminal 2: UI**

```bash
cd frontend
npm install
npm run dev                          # http://localhost:5173
```

**Terminal 3 (optional): MCP server build**

```bash
cd mcp-server
npm install
npm run build                        # produces mcp-server/dist/index.js for your MCP client
```

Sign in at http://localhost:5173 with one of the seeded demo users. They all use the password **`demo1234`**, which you can change with `PROMPTLAB_DEMO_PASSWORD` before the first start.

| Username | Role | Can do |
|### Consumer experience (`/ask`)

- **Dedicated home & backend enforcement:** For `CONSUMER`, **Ask** (`/ask`) replaces **Playground** as their home page (`/` redirects to `/ask`). Admins and prompt creators can also open `/ask` from the sidebar to preview it. All prompt and experiment endpoints strip system instructions, prompt templates, resolved prompts, and version history (`403` on `/versions`, `/versions/{n}`, and `/resolve`) for pure consumers (`ConsumerPrompt` / sanitized `ExperimentView`), and restrict execution strictly to current `APPROVED` versions.
- **Categories & structured Input fields editor:** In **Prompt Library**, authors can set a prompt **Category** (`prompts.category` via Flyway V17) and configure each variable under **Input fields** (label, type: *Text*, *Long text*, *Number*, *Dropdown* with options, *Date*, *Yes / No*, help text, default value, and required flag), falling back to a humanized text field (`customer_name` → `Customer name`) when metadata is omitted. Required fields and types are validated on both client and server.
- **Chat-like answers, confidence sorting & feedback:** Consumers search approved prompts by name, description, or category, fill out the generated form, pick 1–6 enabled models with the live cost & budget estimator, and stream answers into a conversation thread (**Ask again** keeps previous runs above; **My history** replays past runs). JSON answers render as plain labels, bulleted lists, *Yes*/*No* badges, and a confidence bar (`0.92` → `92% confident`) with raw JSON and schema checks tucked behind **Show details**. Cards sort highest confidence first, completion order otherwise, and failures last with a friendly message and **Retry**. A top spend panel shows monthly spend vs personal budget (`GET /api/ask/spend`), and 👍/👎 ratings with optional comments (`PUT /api/runs/{runId}/rating`) feed directly into **Improvements**.

---|### Consumer experience (`/ask`)

- **Dedicated home & backend enforcement:** For `CONSUMER`, **Ask** (`/ask`) replaces **Playground** as their home page (`/` redirects to `/ask`). Admins and prompt creators can also open `/ask` from the sidebar to preview it. All prompt and experiment endpoints strip system instructions, prompt templates, resolved prompts, and version history (`403` on `/versions`, `/versions/{n}`, and `/resolve`) for pure consumers (`ConsumerPrompt` / sanitized `ExperimentView`), and restrict execution strictly to current `APPROVED` versions.
- **Categories & structured Input fields editor:** In **Prompt Library**, authors can set a prompt **Category** (`prompts.category` via Flyway V17) and configure each variable under **Input fields** (label, type: *Text*, *Long text*, *Number*, *Dropdown* with options, *Date*, *Yes / No*, help text, default value, and required flag), falling back to a humanized text field (`customer_name` → `Customer name`) when metadata is omitted. Required fields and types are validated on both client and server.
- **Chat-like answers, confidence sorting & feedback:** Consumers search approved prompts by name, description, or category, fill out the generated form, pick 1–6 enabled models with the live cost & budget estimator, and stream answers into a conversation thread (**Ask again** keeps previous runs above; **My history** replays past runs). JSON answers render as plain labels, bulleted lists, *Yes*/*No* badges, and a confidence bar (`0.92` → `92% confident`) with raw JSON and schema checks tucked behind **Show details**. Cards sort highest confidence first, completion order otherwise, and failures last with a friendly message and **Retry**. A top spend panel shows monthly spend vs personal budget (`GET /api/ask/spend`), and 👍/👎 ratings with optional comments (`PUT /api/runs/{runId}/rating`) feed directly into **Improvements**.

---|### Consumer experience (`/ask`)

- **Dedicated home & backend enforcement:** For `CONSUMER`, **Ask** (`/ask`) replaces **Playground** as their home page (`/` redirects to `/ask`). Admins and prompt creators can also open `/ask` from the sidebar to preview it. All prompt and experiment endpoints strip system instructions, prompt templates, resolved prompts, and version history (`403` on `/versions`, `/versions/{n}`, and `/resolve`) for pure consumers (`ConsumerPrompt` / sanitized `ExperimentView`), and restrict execution strictly to current `APPROVED` versions.
- **Categories & structured Input fields editor:** In **Prompt Library**, authors can set a prompt **Category** (`prompts.category` via Flyway V17) and configure each variable under **Input fields** (label, type: *Text*, *Long text*, *Number*, *Dropdown* with options, *Date*, *Yes / No*, help text, default value, and required flag), falling back to a humanized text field (`customer_name` → `Customer name`) when metadata is omitted. Required fields and types are validated on both client and server.
- **Chat-like answers, confidence sorting & feedback:** Consumers search approved prompts by name, description, or category, fill out the generated form, pick 1–6 enabled models with the live cost & budget estimator, and stream answers into a conversation thread (**Ask again** keeps previous runs above; **My history** replays past runs). JSON answers render as plain labels, bulleted lists, *Yes*/*No* badges, and a confidence bar (`0.92` → `92% confident`) with raw JSON and schema checks tucked behind **Show details**. Cards sort highest confidence first, completion order otherwise, and failures last with a friendly message and **Retry**. A top spend panel shows monthly spend vs personal budget (`GET /api/ask/spend`), and 👍/👎 ratings with optional comments (`PUT /api/runs/{runId}/rating`) feed directly into **Improvements**.

---|
| `admin` | ADMIN | Everything: users, roles, projects, models, pricing, settings, budgets, improvements, `/ask` preview, live/demo switch |
| `creator` | PROMPT_CREATOR | Create and save prompts (with categories & input fields), edit and approve their own prompts, suggest fixes from Improvements, run prompts, preview `/ask` |
| `writer` | PROMPT_WRITER | Edit any existing (non-archived) prompt; every save is a new version. Cannot create or approve, so a content edit to an APPROVED prompt sends it back to DRAFT until its creator or an admin approves it again |
| `consumer` | CONSUMER | Home page is **Ask** (`/ask`): pick approved prompts, fill generated forms, run enabled models, view personal monthly spend, rate answers (👍/👎), and browse own history. Never sees system instructions, templates, versions, or drafts |
| `analyst` | ANALYST | Usage and spend analytics, monthly budgets overview, and all execution history (read only) |

Roles are enforced in the backend (`@PreAuthorize` plus service-level ownership checks). The UI only hides what you can't use. Sign-in is a **local demo login** (HTTP Basic with bcrypt hashes, labelled `LOCAL_DEMO_HTTP_BASIC`), not production SSO.

### Sample prompts

These are seeded on first start (and added to an existing database if missing). The inputs are synthetic and prefilled, so each one runs with one click.

| Prompt | Output | Status | Shows |
|### Consumer experience (`/ask`)

- **Dedicated home & backend enforcement:** For `CONSUMER`, **Ask** (`/ask`) replaces **Playground** as their home page (`/` redirects to `/ask`). Admins and prompt creators can also open `/ask` from the sidebar to preview it. All prompt and experiment endpoints strip system instructions, prompt templates, resolved prompts, and version history (`403` on `/versions`, `/versions/{n}`, and `/resolve`) for pure consumers (`ConsumerPrompt` / sanitized `ExperimentView`), and restrict execution strictly to current `APPROVED` versions.
- **Categories & structured Input fields editor:** In **Prompt Library**, authors can set a prompt **Category** (`prompts.category` via Flyway V17) and configure each variable under **Input fields** (label, type: *Text*, *Long text*, *Number*, *Dropdown* with options, *Date*, *Yes / No*, help text, default value, and required flag), falling back to a humanized text field (`customer_name` → `Customer name`) when metadata is omitted. Required fields and types are validated on both client and server.
- **Chat-like answers, confidence sorting & feedback:** Consumers search approved prompts by name, description, or category, fill out the generated form, pick 1–6 enabled models with the live cost & budget estimator, and stream answers into a conversation thread (**Ask again** keeps previous runs above; **My history** replays past runs). JSON answers render as plain labels, bulleted lists, *Yes*/*No* badges, and a confidence bar (`0.92` → `92% confident`) with raw JSON and schema checks tucked behind **Show details**. Cards sort highest confidence first, completion order otherwise, and failures last with a friendly message and **Retry**. A top spend panel shows monthly spend vs personal budget (`GET /api/ask/spend`), and 👍/👎 ratings with optional comments (`PUT /api/runs/{runId}/rating`) feed directly into **Improvements**.

---|### Consumer experience (`/ask`)

- **Dedicated home & backend enforcement:** For `CONSUMER`, **Ask** (`/ask`) replaces **Playground** as their home page (`/` redirects to `/ask`). Admins and prompt creators can also open `/ask` from the sidebar to preview it. All prompt and experiment endpoints strip system instructions, prompt templates, resolved prompts, and version history (`403` on `/versions`, `/versions/{n}`, and `/resolve`) for pure consumers (`ConsumerPrompt` / sanitized `ExperimentView`), and restrict execution strictly to current `APPROVED` versions.
- **Categories & structured Input fields editor:** In **Prompt Library**, authors can set a prompt **Category** (`prompts.category` via Flyway V17) and configure each variable under **Input fields** (label, type: *Text*, *Long text*, *Number*, *Dropdown* with options, *Date*, *Yes / No*, help text, default value, and required flag), falling back to a humanized text field (`customer_name` → `Customer name`) when metadata is omitted. Required fields and types are validated on both client and server.
- **Chat-like answers, confidence sorting & feedback:** Consumers search approved prompts by name, description, or category, fill out the generated form, pick 1–6 enabled models with the live cost & budget estimator, and stream answers into a conversation thread (**Ask again** keeps previous runs above; **My history** replays past runs). JSON answers render as plain labels, bulleted lists, *Yes*/*No* badges, and a confidence bar (`0.92` → `92% confident`) with raw JSON and schema checks tucked behind **Show details**. Cards sort highest confidence first, completion order otherwise, and failures last with a friendly message and **Retry**. A top spend panel shows monthly spend vs personal budget (`GET /api/ask/spend`), and 👍/👎 ratings with optional comments (`PUT /api/runs/{runId}/rating`) feed directly into **Improvements**.

---|### Consumer experience (`/ask`)

- **Dedicated home & backend enforcement:** For `CONSUMER`, **Ask** (`/ask`) replaces **Playground** as their home page (`/` redirects to `/ask`). Admins and prompt creators can also open `/ask` from the sidebar to preview it. All prompt and experiment endpoints strip system instructions, prompt templates, resolved prompts, and version history (`403` on `/versions`, `/versions/{n}`, and `/resolve`) for pure consumers (`ConsumerPrompt` / sanitized `ExperimentView`), and restrict execution strictly to current `APPROVED` versions.
- **Categories & structured Input fields editor:** In **Prompt Library**, authors can set a prompt **Category** (`prompts.category` via Flyway V17) and configure each variable under **Input fields** (label, type: *Text*, *Long text*, *Number*, *Dropdown* with options, *Date*, *Yes / No*, help text, default value, and required flag), falling back to a humanized text field (`customer_name` → `Customer name`) when metadata is omitted. Required fields and types are validated on both client and server.
- **Chat-like answers, confidence sorting & feedback:** Consumers search approved prompts by name, description, or category, fill out the generated form, pick 1–6 enabled models with the live cost & budget estimator, and stream answers into a conversation thread (**Ask again** keeps previous runs above; **My history** replays past runs). JSON answers render as plain labels, bulleted lists, *Yes*/*No* badges, and a confidence bar (`0.92` → `92% confident`) with raw JSON and schema checks tucked behind **Show details**. Cards sort highest confidence first, completion order otherwise, and failures last with a friendly message and **Retry**. A top spend panel shows monthly spend vs personal budget (`GET /api/ask/spend`), and 👍/👎 ratings with optional comments (`PUT /api/runs/{runId}/rating`) feed directly into **Improvements**.

---|### Consumer experience (`/ask`)

- **Dedicated home & backend enforcement:** For `CONSUMER`, **Ask** (`/ask`) replaces **Playground** as their home page (`/` redirects to `/ask`). Admins and prompt creators can also open `/ask` from the sidebar to preview it. All prompt and experiment endpoints strip system instructions, prompt templates, resolved prompts, and version history (`403` on `/versions`, `/versions/{n}`, and `/resolve`) for pure consumers (`ConsumerPrompt` / sanitized `ExperimentView`), and restrict execution strictly to current `APPROVED` versions.
- **Categories & structured Input fields editor:** In **Prompt Library**, authors can set a prompt **Category** (`prompts.category` via Flyway V17) and configure each variable under **Input fields** (label, type: *Text*, *Long text*, *Number*, *Dropdown* with options, *Date*, *Yes / No*, help text, default value, and required flag), falling back to a humanized text field (`customer_name` → `Customer name`) when metadata is omitted. Required fields and types are validated on both client and server.
- **Chat-like answers, confidence sorting & feedback:** Consumers search approved prompts by name, description, or category, fill out the generated form, pick 1–6 enabled models with the live cost & budget estimator, and stream answers into a conversation thread (**Ask again** keeps previous runs above; **My history** replays past runs). JSON answers render as plain labels, bulleted lists, *Yes*/*No* badges, and a confidence bar (`0.92` → `92% confident`) with raw JSON and schema checks tucked behind **Show details**. Cards sort highest confidence first, completion order otherwise, and failures last with a friendly message and **Retry**. A top spend panel shows monthly spend vs personal budget (`GET /api/ask/spend`), and 👍/👎 ratings with optional comments (`PUT /api/runs/{runId}/rating`) feed directly into **Improvements**.

---|
| Customer value classification | JSON: `customer_name`, `category` (High/Medium/Low Value), `confidence` (0 to 1), `reasons` | Approved | The brief's JSON example, with an enum and a bounded number in the schema |
| Synthetic payslip extraction | JSON: employee, employer, financial year, gross, deductions, net | Approved | Extraction with patterns and numeric fields |
| Support ticket triage | JSON: category, priority, sentiment, summary, needs_human | Approved | Several enums and a boolean |
| Release notes for customers | Plain text | Draft | Comparing writing quality; the edit and approve flow |

Each file holds the prompt, its variables with example values, and its JSON Schema. You can copy a schema straight into the UI. `SamplePromptsTest` checks that every schema is valid and that the demo output validates against it.

### Demo walkthrough (about 5 minutes)

1. **Prompt Library**: open *Customer value classification*. It has a variable and a JSON Schema. Sign in as `writer` and edit a prompt: a new immutable version appears, and the old version stays readable.
2. **Playground**: choose that prompt, tick two of the models your keys offer (one OpenAI and one Anthropic model makes the best comparison), and click **Run**. The cards fill in independently. Each card shows the JSON syntax result and the schema result separately, plus tokens, latency and estimated cost.
3. **Failure isolation**: add `[[demo:flaky:anthropic]]` to a variable and run again. The Anthropic card fails and the OpenAI card succeeds. Click **Retry** on the failed card: only that model runs again, as attempt 2.
4. **Shared Context**: create a thread in the *Payroll Extraction* project, pick an OpenAI model, and send `Decision: store payslip amounts as integer paise`. This saves a memory.
5. Switch the model picker to *Claude Sonnet 5.5* and ask "What did we decide about amounts?". Click **Preview context** to see exactly what will be sent: the summary, recent messages, relevant older messages and memories, with character and token counts. The demo reply lists the decision it received.
6. **Execution History** and **Usage & Spend** (sign in as `analyst` or `admin`) show every call. Every demo row is labelled DEMO, and DEMO usage is never billed.
7. **MCP**: configure Antigravity as shown below and call `search_memories` with "paise". You get the same decision back from the same database.
8. **LLM Evals** (sign in as `writer`): open *Segment accuracy (synthetic profiles)*, keep the four models and the judge, and click **Run**. You get a leaderboard and a case × model grid. Click a red cell to see which check failed and why.

### LLM evals

An **eval suite** belongs to one prompt and holds **test cases**. A test case has values for the prompt's variables, an optional reference answer, and the **checks** its output must pass. A **run** executes every case on every chosen model against the prompt's current version (recorded on the run), then grades each output.

Each case × model call is an ordinary experiment run, so it is concurrent, isolated (one failure never stops the others), and its tokens, latency and cost are recorded like any playground run. Eval runs are left out of **Execution History** by default (`includeEvals=true` shows them) and counted separately on **Usage & Spend**.

| Check | Passes when |
|### Consumer experience (`/ask`)

- **Dedicated home & backend enforcement:** For `CONSUMER`, **Ask** (`/ask`) replaces **Playground** as their home page (`/` redirects to `/ask`). Admins and prompt creators can also open `/ask` from the sidebar to preview it. All prompt and experiment endpoints strip system instructions, prompt templates, resolved prompts, and version history (`403` on `/versions`, `/versions/{n}`, and `/resolve`) for pure consumers (`ConsumerPrompt` / sanitized `ExperimentView`), and restrict execution strictly to current `APPROVED` versions.
- **Categories & structured Input fields editor:** In **Prompt Library**, authors can set a prompt **Category** (`prompts.category` via Flyway V17) and configure each variable under **Input fields** (label, type: *Text*, *Long text*, *Number*, *Dropdown* with options, *Date*, *Yes / No*, help text, default value, and required flag), falling back to a humanized text field (`customer_name` → `Customer name`) when metadata is omitted. Required fields and types are validated on both client and server.
- **Chat-like answers, confidence sorting & feedback:** Consumers search approved prompts by name, description, or category, fill out the generated form, pick 1–6 enabled models with the live cost & budget estimator, and stream answers into a conversation thread (**Ask again** keeps previous runs above; **My history** replays past runs). JSON answers render as plain labels, bulleted lists, *Yes*/*No* badges, and a confidence bar (`0.92` → `92% confident`) with raw JSON and schema checks tucked behind **Show details**. Cards sort highest confidence first, completion order otherwise, and failures last with a friendly message and **Retry**. A top spend panel shows monthly spend vs personal budget (`GET /api/ask/spend`), and 👍/👎 ratings with optional comments (`PUT /api/runs/{runId}/rating`) feed directly into **Improvements**.

---|### Consumer experience (`/ask`)

- **Dedicated home & backend enforcement:** For `CONSUMER`, **Ask** (`/ask`) replaces **Playground** as their home page (`/` redirects to `/ask`). Admins and prompt creators can also open `/ask` from the sidebar to preview it. All prompt and experiment endpoints strip system instructions, prompt templates, resolved prompts, and version history (`403` on `/versions`, `/versions/{n}`, and `/resolve`) for pure consumers (`ConsumerPrompt` / sanitized `ExperimentView`), and restrict execution strictly to current `APPROVED` versions.
- **Categories & structured Input fields editor:** In **Prompt Library**, authors can set a prompt **Category** (`prompts.category` via Flyway V17) and configure each variable under **Input fields** (label, type: *Text*, *Long text*, *Number*, *Dropdown* with options, *Date*, *Yes / No*, help text, default value, and required flag), falling back to a humanized text field (`customer_name` → `Customer name`) when metadata is omitted. Required fields and types are validated on both client and server.
- **Chat-like answers, confidence sorting & feedback:** Consumers search approved prompts by name, description, or category, fill out the generated form, pick 1–6 enabled models with the live cost & budget estimator, and stream answers into a conversation thread (**Ask again** keeps previous runs above; **My history** replays past runs). JSON answers render as plain labels, bulleted lists, *Yes*/*No* badges, and a confidence bar (`0.92` → `92% confident`) with raw JSON and schema checks tucked behind **Show details**. Cards sort highest confidence first, completion order otherwise, and failures last with a friendly message and **Retry**. A top spend panel shows monthly spend vs personal budget (`GET /api/ask/spend`), and 👍/👎 ratings with optional comments (`PUT /api/runs/{runId}/rating`) feed directly into **Improvements**.

---|
| `schema_valid` | The output matches the prompt's JSON Schema (skipped if the prompt has none) |
| `json_valid` | The output parses as JSON |
| `field_equals` `{path, value}` | A JSON field equals the value. Text is compared trimmed and ignoring case; numbers numerically. Paths look like `category` or `items.0.name` |
| `field_in_range` `{path, min?, max?}` | A numeric field is within the bounds |
| `contains` / `not_contains` `{value, path?, caseSensitive?}` | The output (or one field) contains / does not contain the text |
| `regex` `{pattern, path?}` | The output (or one field) matches the regular expression |
| `max_latency_ms` / `max_cost_usd` `{value}` | The call was fast or cheap enough |
| `llm_judge` `{criteria, minScore?}` | A judge model you choose scores the answer 1–5 against your criteria (pass at 4 by default). It sees the task, the reference answer and the output |

A case **passes** when none of its checks fail. Its **score** is the share of graded checks that passed (skipped checks don't count). The leaderboard ranks models by pass rate, then average score, then average judge score, then cost. LLM judge calls are billed model calls: they are recorded under *LLM-as-judge (evals)* on **Usage & Spend**, and each run shows its judge tokens and cost. Without a judge, `llm_judge` checks are skipped.

Roles: ADMIN, PROMPT_CREATOR and PROMPT_WRITER build and run suites (running needs permission to execute the prompt), ANALYST reads suites and results, CONSUMER has no access. Deleting a suite archives it, so past runs and their usage stay on record.

Two synthetic suites are seeded: *Segment accuracy* for **Customer value classification** (5 profiles, including a borderline case and a prompt-injection attempt), and *Routing accuracy* for **Support ticket triage** (4 tickets). `SampleEvalsTest` checks that each reference answer passes its own rule checks.

In DEMO mode both the model outputs and the judge's scores are simulated. The pass rates then show how grading works, not how good a model is. Use LIVE mode for real comparisons.

### Compare chat (chatbot mode, graded without a golden set)

**Compare Chat** in the sidebar is a chatbot that asks 2 to 6 models every question at once. Each model keeps its own conversation history (it never sees the other models' answers), so you see how each model answers each question, side by side, with latency, input/output tokens and estimated cost per answer. Every answer is its own request: one model failing or timing out never blocks the others, and **Retry this model** asks only that one again.

Questions you make up on the fly have no golden answer, so answers are graded in three ways that need no reference:

| Signal | How it works |
|### Consumer experience (`/ask`)

- **Dedicated home & backend enforcement:** For `CONSUMER`, **Ask** (`/ask`) replaces **Playground** as their home page (`/` redirects to `/ask`). Admins and prompt creators can also open `/ask` from the sidebar to preview it. All prompt and experiment endpoints strip system instructions, prompt templates, resolved prompts, and version history (`403` on `/versions`, `/versions/{n}`, and `/resolve`) for pure consumers (`ConsumerPrompt` / sanitized `ExperimentView`), and restrict execution strictly to current `APPROVED` versions.
- **Categories & structured Input fields editor:** In **Prompt Library**, authors can set a prompt **Category** (`prompts.category` via Flyway V17) and configure each variable under **Input fields** (label, type: *Text*, *Long text*, *Number*, *Dropdown* with options, *Date*, *Yes / No*, help text, default value, and required flag), falling back to a humanized text field (`customer_name` → `Customer name`) when metadata is omitted. Required fields and types are validated on both client and server.
- **Chat-like answers, confidence sorting & feedback:** Consumers search approved prompts by name, description, or category, fill out the generated form, pick 1–6 enabled models with the live cost & budget estimator, and stream answers into a conversation thread (**Ask again** keeps previous runs above; **My history** replays past runs). JSON answers render as plain labels, bulleted lists, *Yes*/*No* badges, and a confidence bar (`0.92` → `92% confident`) with raw JSON and schema checks tucked behind **Show details**. Cards sort highest confidence first, completion order otherwise, and failures last with a friendly message and **Retry**. A top spend panel shows monthly spend vs personal budget (`GET /api/ask/spend`), and 👍/👎 ratings with optional comments (`PUT /api/runs/{runId}/rating`) feed directly into **Improvements**.

---|### Consumer experience (`/ask`)

- **Dedicated home & backend enforcement:** For `CONSUMER`, **Ask** (`/ask`) replaces **Playground** as their home page (`/` redirects to `/ask`). Admins and prompt creators can also open `/ask` from the sidebar to preview it. All prompt and experiment endpoints strip system instructions, prompt templates, resolved prompts, and version history (`403` on `/versions`, `/versions/{n}`, and `/resolve`) for pure consumers (`ConsumerPrompt` / sanitized `ExperimentView`), and restrict execution strictly to current `APPROVED` versions.
- **Categories & structured Input fields editor:** In **Prompt Library**, authors can set a prompt **Category** (`prompts.category` via Flyway V17) and configure each variable under **Input fields** (label, type: *Text*, *Long text*, *Number*, *Dropdown* with options, *Date*, *Yes / No*, help text, default value, and required flag), falling back to a humanized text field (`customer_name` → `Customer name`) when metadata is omitted. Required fields and types are validated on both client and server.
- **Chat-like answers, confidence sorting & feedback:** Consumers search approved prompts by name, description, or category, fill out the generated form, pick 1–6 enabled models with the live cost & budget estimator, and stream answers into a conversation thread (**Ask again** keeps previous runs above; **My history** replays past runs). JSON answers render as plain labels, bulleted lists, *Yes*/*No* badges, and a confidence bar (`0.92` → `92% confident`) with raw JSON and schema checks tucked behind **Show details**. Cards sort highest confidence first, completion order otherwise, and failures last with a friendly message and **Retry**. A top spend panel shows monthly spend vs personal budget (`GET /api/ask/spend`), and 👍/👎 ratings with optional comments (`PUT /api/runs/{runId}/rating`) feed directly into **Improvements**.

---|
| **Reference-free LLM judge** (optional) | A judge model you choose sees every answer to the question at once, **anonymised as A, B, C and shuffled**, and scores each 1 to 5 for correctness, helpfulness and clarity, then names the best one (or none). It cannot tell which model wrote what. Its calls are billed and shown as *LLM-as-judge (compare chat)* on **Usage & Spend**. Pick a judge that is not one of the contestants when you can: models tend to prefer their own answers |
| **Your votes** | 👍 / 👎 on any answer, and **Mark best** on the one you trust most. These are the ground truth: the scoreboard ranks models by your best picks first, then the judge's average score |
| **Judge agreement** | On questions where both you and the judge picked a best answer, how often you agreed. If it is low, trust your votes over the judge |

The **Scoreboard** tab (per comparison, or across all of them) shows per model: your best picks, average judge score, judge wins, 👍/👎, answers, failures, average latency, tokens and estimated cost.

**Building a golden set over time:** every question where you mark a best answer joins the **Golden set** tab, with that answer as the reference. Download it as JSONL, or click **Export to LLM Evals**: this creates an eval suite on the prompt *Compare chat golden set* (one variable, `{{question}}`, created on first export by an ADMIN or PROMPT_CREATOR). Each case keeps the earlier questions of the conversation as context and is graded by an LLM judge against your picked answer, so new models can be regression-tested on real questions.

Roles: ADMIN, PROMPT_CREATOR and PROMPT_WRITER (consumers only run approved prompts). Comparisons are private to their owner; deleting is done by archiving, so usage history stays on record.

### Text vs JSON output, feedback, and Improvements

- **Text vs JSON output:** Choosing **Text** in Prompt Library or Playground clears any output schema and omits all JSON-mode parameters (`response_format`, Anthropic `output_config.format`, JSON instructions, and `<json_schema>`) from provider requests, skips server-side JSON validation (`NOT_APPLICABLE`), and renders answers as plain prose with Markdown support.
- **Compare Chat feedback & flexible models:** Inside any active Compare Chat session, users with Compare Chat access (`ADMIN`, `PROMPT_CREATOR`, `PROMPT_WRITER`) can rate answers with 👍 or 👎 (with an optional comment up to 500 characters stored alongside the user, model, prompt/system prompt, and question) and change their own vote at any time. Sessions also support adding, removing, or swapping models (`2` to `6`), preserving earlier model answers with their original labels and letting you ask newly added models earlier questions.
- **Improvements (`ADMIN` and `PROMPT_CREATOR` only):** The **Improvements** page aggregates feedback (`👎` / `👍` counts and comments) grouped by prompt and model (newest first) with filters for prompt, model, date, and unaddressed items, plus direct links to each Compare Chat session. Clicking **Improve prompt** opens the prompt editor as a **new `DRAFT` version** (requiring standard approval before becoming `APPROVED`) with the related feedback in a side panel, an optional model-powered **Suggest fix** diff view (requiring human acceptance), and automatic tracking of feedback items as **addressed** once saved to the new version.

### Version diff, cost estimate and budgets

- **Version diff and rollback (Prompt Library):** in a prompt's **Version history**, click **Compare versions** (or **Compare** on a row) to see any two versions side by side: system instructions, user template, variables, output format and schema, with added and removed lines highlighted and unchanged parts folded. **Roll back to vN** saves that version's content as a **new** version (`POST /api/prompts/{id}/versions/{n}/restore`, note "Rolled back to vN"), so history is never rewritten. The usual edit rules apply: a Prompt Writer's rollback of an `APPROVED` prompt sends it back to `DRAFT`; consumers and analysts cannot roll back.
- **Cost estimate before a run (Playground):** as you type and pick models, the Playground shows the estimated input and output tokens and cost per model, the total, and the worst case if every model uses its full output budget (`POST /api/experiments/estimate`, same validation as a run, nothing saved or sent to a provider). Input is about 4 characters per token. Output uses each model's average answer length over the last 30 days (3 or more runs), otherwise 400 tokens. In demo mode it shows what the run would cost live.
- **Monthly budgets (Usage & Spend):** admins set a monthly USD limit per user or per model with a warning level (default 80%). The **Monthly budgets** card shows this month's spend (UTC calendar month), a progress bar and *On track* / *Near limit* / *Over limit*. The Playground estimate warns when a run would push your budget or a selected model's budget past the warning level or the limit. Budgets warn and do not block runs. Live mode counts real spend only; demo mode counts simulated spend so budgets can be tried. Analysts can view budgets; only admins add, edit or delete them (`/api/budgets`).

### Consumer experience (`/ask`)

- **Dedicated home & backend enforcement:** For `CONSUMER`, **Ask** (`/ask`) replaces **Playground** as their home page (`/` redirects to `/ask`). Admins and prompt creators can also open `/ask` from the sidebar to preview it. All prompt and experiment endpoints strip system instructions, prompt templates, resolved prompts, and version history (`403` on `/versions`, `/versions/{n}`, and `/resolve`) for pure consumers (`ConsumerPrompt` / sanitized `ExperimentView`), and restrict execution strictly to current `APPROVED` versions.
- **Categories & structured Input fields editor:** In **Prompt Library**, authors can set a prompt **Category** (`prompts.category` via Flyway V17) and configure each variable under **Input fields** (label, type: *Text*, *Long text*, *Number*, *Dropdown* with options, *Date*, *Yes / No*, help text, default value, and required flag), falling back to a humanized text field (`customer_name` → `Customer name`) when metadata is omitted. Required fields and types are validated on both client and server.
- **Chat-like answers, confidence sorting & feedback:** Consumers search approved prompts by name, description, or category, fill out the generated form, pick 1–6 enabled models with the live cost & budget estimator, and stream answers into a conversation thread (**Ask again** keeps previous runs above; **My history** replays past runs). JSON answers render as plain labels, bulleted lists, *Yes*/*No* badges, and a confidence bar (`0.92` → `92% confident`) with raw JSON and schema checks tucked behind **Show details**. Cards sort highest confidence first, completion order otherwise, and failures last with a friendly message and **Retry**. A top spend panel shows monthly spend vs personal budget (`GET /api/ask/spend`), and 👍/👎 ratings with optional comments (`PUT /api/runs/{runId}/rating`) feed directly into **Improvements**.

---

## 3. API keys, models and live mode

Live calls cost money. Spend shown in PromptLab is an **estimate**. The provider's billing dashboard is the source of truth.

### Where each key goes

All keys go in **one file: `.env` in the project folder** (copy `.env.example`). The backend reads it on start from the folder you start it in
or that folder's parent, so `cd backend && ./mvnw spring-boot:run` finds it. Real environment variables win over the file. `.env` is gitignored.

| Variable | Needed? | What it does |
|### Consumer experience (`/ask`)

- **Dedicated home & backend enforcement:** For `CONSUMER`, **Ask** (`/ask`) replaces **Playground** as their home page (`/` redirects to `/ask`). Admins and prompt creators can also open `/ask` from the sidebar to preview it. All prompt and experiment endpoints strip system instructions, prompt templates, resolved prompts, and version history (`403` on `/versions`, `/versions/{n}`, and `/resolve`) for pure consumers (`ConsumerPrompt` / sanitized `ExperimentView`), and restrict execution strictly to current `APPROVED` versions.
- **Categories & structured Input fields editor:** In **Prompt Library**, authors can set a prompt **Category** (`prompts.category` via Flyway V17) and configure each variable under **Input fields** (label, type: *Text*, *Long text*, *Number*, *Dropdown* with options, *Date*, *Yes / No*, help text, default value, and required flag), falling back to a humanized text field (`customer_name` → `Customer name`) when metadata is omitted. Required fields and types are validated on both client and server.
- **Chat-like answers, confidence sorting & feedback:** Consumers search approved prompts by name, description, or category, fill out the generated form, pick 1–6 enabled models with the live cost & budget estimator, and stream answers into a conversation thread (**Ask again** keeps previous runs above; **My history** replays past runs). JSON answers render as plain labels, bulleted lists, *Yes*/*No* badges, and a confidence bar (`0.92` → `92% confident`) with raw JSON and schema checks tucked behind **Show details**. Cards sort highest confidence first, completion order otherwise, and failures last with a friendly message and **Retry**. A top spend panel shows monthly spend vs personal budget (`GET /api/ask/spend`), and 👍/👎 ratings with optional comments (`PUT /api/runs/{runId}/rating`) feed directly into **Improvements**.

---|### Consumer experience (`/ask`)

- **Dedicated home & backend enforcement:** For `CONSUMER`, **Ask** (`/ask`) replaces **Playground** as their home page (`/` redirects to `/ask`). Admins and prompt creators can also open `/ask` from the sidebar to preview it. All prompt and experiment endpoints strip system instructions, prompt templates, resolved prompts, and version history (`403` on `/versions`, `/versions/{n}`, and `/resolve`) for pure consumers (`ConsumerPrompt` / sanitized `ExperimentView`), and restrict execution strictly to current `APPROVED` versions.
- **Categories & structured Input fields editor:** In **Prompt Library**, authors can set a prompt **Category** (`prompts.category` via Flyway V17) and configure each variable under **Input fields** (label, type: *Text*, *Long text*, *Number*, *Dropdown* with options, *Date*, *Yes / No*, help text, default value, and required flag), falling back to a humanized text field (`customer_name` → `Customer name`) when metadata is omitted. Required fields and types are validated on both client and server.
- **Chat-like answers, confidence sorting & feedback:** Consumers search approved prompts by name, description, or category, fill out the generated form, pick 1–6 enabled models with the live cost & budget estimator, and stream answers into a conversation thread (**Ask again** keeps previous runs above; **My history** replays past runs). JSON answers render as plain labels, bulleted lists, *Yes*/*No* badges, and a confidence bar (`0.92` → `92% confident`) with raw JSON and schema checks tucked behind **Show details**. Cards sort highest confidence first, completion order otherwise, and failures last with a friendly message and **Retry**. A top spend panel shows monthly spend vs personal budget (`GET /api/ask/spend`), and 👍/👎 ratings with optional comments (`PUT /api/runs/{runId}/rating`) feed directly into **Improvements**.

---|### Consumer experience (`/ask`)

- **Dedicated home & backend enforcement:** For `CONSUMER`, **Ask** (`/ask`) replaces **Playground** as their home page (`/` redirects to `/ask`). Admins and prompt creators can also open `/ask` from the sidebar to preview it. All prompt and experiment endpoints strip system instructions, prompt templates, resolved prompts, and version history (`403` on `/versions`, `/versions/{n}`, and `/resolve`) for pure consumers (`ConsumerPrompt` / sanitized `ExperimentView`), and restrict execution strictly to current `APPROVED` versions.
- **Categories & structured Input fields editor:** In **Prompt Library**, authors can set a prompt **Category** (`prompts.category` via Flyway V17) and configure each variable under **Input fields** (label, type: *Text*, *Long text*, *Number*, *Dropdown* with options, *Date*, *Yes / No*, help text, default value, and required flag), falling back to a humanized text field (`customer_name` → `Customer name`) when metadata is omitted. Required fields and types are validated on both client and server.
- **Chat-like answers, confidence sorting & feedback:** Consumers search approved prompts by name, description, or category, fill out the generated form, pick 1–6 enabled models with the live cost & budget estimator, and stream answers into a conversation thread (**Ask again** keeps previous runs above; **My history** replays past runs). JSON answers render as plain labels, bulleted lists, *Yes*/*No* badges, and a confidence bar (`0.92` → `92% confident`) with raw JSON and schema checks tucked behind **Show details**. Cards sort highest confidence first, completion order otherwise, and failures last with a friendly message and **Retry**. A top spend panel shows monthly spend vs personal budget (`GET /api/ask/spend`), and 👍/👎 ratings with optional comments (`PUT /api/runs/{runId}/rating`) feed directly into **Improvements**.

---|
| `OPENAI_API_KEY` | for OpenAI models | Key from platform.openai.com. Every chat model the key can use is registered |
| `ANTHROPIC_API_KEY` | for Claude models | Key from platform.claude.com. Every current Claude model the key can use is registered |
| `OPENAI_MODELS` | optional | Comma-separated model ids. When set, only these OpenAI models are registered |
| `ANTHROPIC_MODELS` | optional | Comma-separated model ids. When set, only these Claude models are registered |
| `OPENAI_BASE_URL` | optional | Any OpenAI-compatible endpoint (a gateway, OpenRouter, a local server). Default `https://api.openai.com/v1` |
| `ANTHROPIC_BASE_URL` | optional | Override for the Anthropic API URL (a proxy). Default is Anthropic's own API |
| `PROMPTLAB_MODE` | optional | `auto` (default), `live` or `demo`, see below |

You need at least one of the two keys. Keys stay on the backend: they are never sent to the browser, stored in the database or logged.
The **Model Registry** and **Settings** pages only show whether a key is set. The MCP server does not need provider keys; it signs in to
PromptLab with `PROMPTLAB_USERNAME` / `PROMPTLAB_PASSWORD` (section 4).

### Models come from your keys

No model name is built into the code. On every start the backend calls each provider's List Models API with your key:

- **Anthropic** (`GET /v1/models`, through the official Java SDK) reports each model's display name, context window, output limit and
  whether it supports structured outputs and the effort setting. PromptLab uses exactly those values.
- **OpenAI** (`GET /v1/models`) lists every model type. PromptLab keeps the chat models and leaves out embeddings, speech, image, moderation,
  search, Codex and other non-chat models, plus dated snapshots of a model it already lists. OpenAI does not report limits, so 128K context
  and 16K output are assumed; an admin can correct them in **Model Registry**.
- A model the key no longer lists, or whose key was removed, is marked **not offered** and disappears from the pickers. Its history stays.
- Models with a price in the bundled catalog (`backend/src/main/resources/pricing/catalog.json`, copied from the official pricing pages)
  get that price. Any other model still runs; its cost shows as *price not set* until an admin adds a price.
- Nothing is preselected anywhere: you choose the models for every run, chat and eval yourself.
- JSON output uses one of three modes per model, shown on each result card: **native schema** (the schema goes to the provider's structured-output API), **JSON mode** (the provider only guarantees valid JSON) or **prompt only**. In JSON mode and prompt only, the JSON Schema is written into the system prompt so the model sees the exact field names and case-sensitive enum values. Every reply is still validated strictly against the full schema. Models behind a custom `OPENAI_BASE_URL` start in prompt only; tick *Native JSON schema* in **Model Registry** if your gateway supports it.

After you add or change a key, restart the backend, or click **Model Registry → Refresh from API keys** (admin) if only the provider side changed.
An admin can still switch single models off, or add one by hand for a model the list does not show.

### Execution mode

| Mode | Behaviour |
|### Consumer experience (`/ask`)

- **Dedicated home & backend enforcement:** For `CONSUMER`, **Ask** (`/ask`) replaces **Playground** as their home page (`/` redirects to `/ask`). Admins and prompt creators can also open `/ask` from the sidebar to preview it. All prompt and experiment endpoints strip system instructions, prompt templates, resolved prompts, and version history (`403` on `/versions`, `/versions/{n}`, and `/resolve`) for pure consumers (`ConsumerPrompt` / sanitized `ExperimentView`), and restrict execution strictly to current `APPROVED` versions.
- **Categories & structured Input fields editor:** In **Prompt Library**, authors can set a prompt **Category** (`prompts.category` via Flyway V17) and configure each variable under **Input fields** (label, type: *Text*, *Long text*, *Number*, *Dropdown* with options, *Date*, *Yes / No*, help text, default value, and required flag), falling back to a humanized text field (`customer_name` → `Customer name`) when metadata is omitted. Required fields and types are validated on both client and server.
- **Chat-like answers, confidence sorting & feedback:** Consumers search approved prompts by name, description, or category, fill out the generated form, pick 1–6 enabled models with the live cost & budget estimator, and stream answers into a conversation thread (**Ask again** keeps previous runs above; **My history** replays past runs). JSON answers render as plain labels, bulleted lists, *Yes*/*No* badges, and a confidence bar (`0.92` → `92% confident`) with raw JSON and schema checks tucked behind **Show details**. Cards sort highest confidence first, completion order otherwise, and failures last with a friendly message and **Retry**. A top spend panel shows monthly spend vs personal budget (`GET /api/ask/spend`), and 👍/👎 ratings with optional comments (`PUT /api/runs/{runId}/rating`) feed directly into **Improvements**.

---|### Consumer experience (`/ask`)

- **Dedicated home & backend enforcement:** For `CONSUMER`, **Ask** (`/ask`) replaces **Playground** as their home page (`/` redirects to `/ask`). Admins and prompt creators can also open `/ask` from the sidebar to preview it. All prompt and experiment endpoints strip system instructions, prompt templates, resolved prompts, and version history (`403` on `/versions`, `/versions/{n}`, and `/resolve`) for pure consumers (`ConsumerPrompt` / sanitized `ExperimentView`), and restrict execution strictly to current `APPROVED` versions.
- **Categories & structured Input fields editor:** In **Prompt Library**, authors can set a prompt **Category** (`prompts.category` via Flyway V17) and configure each variable under **Input fields** (label, type: *Text*, *Long text*, *Number*, *Dropdown* with options, *Date*, *Yes / No*, help text, default value, and required flag), falling back to a humanized text field (`customer_name` → `Customer name`) when metadata is omitted. Required fields and types are validated on both client and server.
- **Chat-like answers, confidence sorting & feedback:** Consumers search approved prompts by name, description, or category, fill out the generated form, pick 1–6 enabled models with the live cost & budget estimator, and stream answers into a conversation thread (**Ask again** keeps previous runs above; **My history** replays past runs). JSON answers render as plain labels, bulleted lists, *Yes*/*No* badges, and a confidence bar (`0.92` → `92% confident`) with raw JSON and schema checks tucked behind **Show details**. Cards sort highest confidence first, completion order otherwise, and failures last with a friendly message and **Retry**. A top spend panel shows monthly spend vs personal budget (`GET /api/ask/spend`), and 👍/👎 ratings with optional comments (`PUT /api/runs/{runId}/rating`) feed directly into **Improvements**.

---|
| `auto` (default) | Live calls as soon as either key is set. With no key, simulated, clearly labelled replies |
| `live` | Always calls the providers. A model whose key is missing fails on its own card with `MISSING_CREDENTIALS` |
| `demo` | Never calls a provider. Deterministic, labelled replies; usage marked DEMO and never billed |

An admin can change the mode at runtime in **Settings → Execution mode**; the workspace setting overrides `PROMPTLAB_MODE`. If you switched it to
DEMO earlier, switch it back to AUTO there.

Spend controls:
- `execution.max_output_tokens` (default 4096) caps output per call.
- Each experiment is limited to 6 models.
- Context per chat turn is bounded to about 32,000 characters (about 8K tokens).
- The playground shows an input-token estimate before you run.

Model Registry keeps prices in the database. A price change creates a new pricing version; past runs keep the rate snapshot they were charged at.

### Consumer experience (`/ask`)

- **Dedicated home & backend enforcement:** For `CONSUMER`, **Ask** (`/ask`) replaces **Playground** as their home page (`/` redirects to `/ask`). Admins and prompt creators can also open `/ask` from the sidebar to preview it. All prompt and experiment endpoints strip system instructions, prompt templates, resolved prompts, and version history (`403` on `/versions`, `/versions/{n}`, and `/resolve`) for pure consumers (`ConsumerPrompt` / sanitized `ExperimentView`), and restrict execution strictly to current `APPROVED` versions.
- **Categories & structured Input fields editor:** In **Prompt Library**, authors can set a prompt **Category** (`prompts.category` via Flyway V17) and configure each variable under **Input fields** (label, type: *Text*, *Long text*, *Number*, *Dropdown* with options, *Date*, *Yes / No*, help text, default value, and required flag), falling back to a humanized text field (`customer_name` → `Customer name`) when metadata is omitted. Required fields and types are validated on both client and server.
- **Chat-like answers, confidence sorting & feedback:** Consumers search approved prompts by name, description, or category, fill out the generated form, pick 1–6 enabled models with the live cost & budget estimator, and stream answers into a conversation thread (**Ask again** keeps previous runs above; **My history** replays past runs). JSON answers render as plain labels, bulleted lists, *Yes*/*No* badges, and a confidence bar (`0.92` → `92% confident`) with raw JSON and schema checks tucked behind **Show details**. Cards sort highest confidence first, completion order otherwise, and failures last with a friendly message and **Retry**. A top spend panel shows monthly spend vs personal budget (`GET /api/ask/spend`), and 👍/👎 ratings with optional comments (`PUT /api/runs/{runId}/rating`) feed directly into **Improvements**.

---

## 4. MCP server and Google Antigravity setup

The MCP server is a thin stdio adapter over the **same authenticated REST API** the UI uses. It never touches the database directly, and it acts as one PromptLab user, so every role and visibility rule still applies.

**Tools:**
- `search_memories`
- `list_threads`
- `read_thread`
- `create_thread`
- `get_relevant_context`
- `append_message`
- `save_memory`
- `update_thread_summary`

To set it up:

1. Start the backend, then run `cd mcp-server && npm install && npm run build`.
2. Find Antigravity's `mcp_config.json`. Use the global file `~/.gemini/config/mcp_config.json` or the workspace file `<workspace>/.agents/mcp_config.json`. To open it:
   - **Antigravity IDE:** agent panel **…** → **MCP Servers** → **Manage MCP Servers** → **View raw config**.
   - **Antigravity App:** **Customizations** → **Installed** → **MCP Servers** → **Copy Config File Path**.
3. Add this entry, using the **absolute** path to `dist/index.js` on your machine:

```json
{
  "mcpServers": {
    "promptlab": {
      "command": "node",
      "args": ["C:\\Users\\yashm\\source\\promptlab\\mcp-server\\dist\\index.js"],
      "env": {
        "PROMPTLAB_API_URL": "http://localhost:8080",
        "PROMPTLAB_USERNAME": "creator",
        "PROMPTLAB_PASSWORD": "demo1234"
      }
    }
  }
}
```

On macOS or Linux, use a path such as `/Users/you/promptlab/mcp-server/dist/index.js`. A ready-made copy of this file is at `mcp-server/antigravity.mcp_config.example.json`.

The server writes logs to **stderr only**, because stdout carries the MCP protocol. Logs include the method, path, status and timing, and never the credentials or message content. Set `PROMPTLAB_MCP_QUIET=1` to silence them.

**What it does not do:** it does not sync the private, built-in memory of third-party apps (ChatGPT, Claude.ai, Antigravity's own memory). Shared context exists only where the client explicitly calls these tools, for example "append this exchange to PromptLab thread 12" or "save this decision". Content written this way is tagged `source = MCP` with the client name.

### Consumer experience (`/ask`)

- **Dedicated home & backend enforcement:** For `CONSUMER`, **Ask** (`/ask`) replaces **Playground** as their home page (`/` redirects to `/ask`). Admins and prompt creators can also open `/ask` from the sidebar to preview it. All prompt and experiment endpoints strip system instructions, prompt templates, resolved prompts, and version history (`403` on `/versions`, `/versions/{n}`, and `/resolve`) for pure consumers (`ConsumerPrompt` / sanitized `ExperimentView`), and restrict execution strictly to current `APPROVED` versions.
- **Categories & structured Input fields editor:** In **Prompt Library**, authors can set a prompt **Category** (`prompts.category` via Flyway V17) and configure each variable under **Input fields** (label, type: *Text*, *Long text*, *Number*, *Dropdown* with options, *Date*, *Yes / No*, help text, default value, and required flag), falling back to a humanized text field (`customer_name` → `Customer name`) when metadata is omitted. Required fields and types are validated on both client and server.
- **Chat-like answers, confidence sorting & feedback:** Consumers search approved prompts by name, description, or category, fill out the generated form, pick 1–6 enabled models with the live cost & budget estimator, and stream answers into a conversation thread (**Ask again** keeps previous runs above; **My history** replays past runs). JSON answers render as plain labels, bulleted lists, *Yes*/*No* badges, and a confidence bar (`0.92` → `92% confident`) with raw JSON and schema checks tucked behind **Show details**. Cards sort highest confidence first, completion order otherwise, and failures last with a friendly message and **Retry**. A top spend panel shows monthly spend vs personal budget (`GET /api/ask/spend`), and 👍/👎 ratings with optional comments (`PUT /api/runs/{runId}/rating`) feed directly into **Improvements**.

---

## 5. Tests

| Suite | Command | Needs |
|### Consumer experience (`/ask`)

- **Dedicated home & backend enforcement:** For `CONSUMER`, **Ask** (`/ask`) replaces **Playground** as their home page (`/` redirects to `/ask`). Admins and prompt creators can also open `/ask` from the sidebar to preview it. All prompt and experiment endpoints strip system instructions, prompt templates, resolved prompts, and version history (`403` on `/versions`, `/versions/{n}`, and `/resolve`) for pure consumers (`ConsumerPrompt` / sanitized `ExperimentView`), and restrict execution strictly to current `APPROVED` versions.
- **Categories & structured Input fields editor:** In **Prompt Library**, authors can set a prompt **Category** (`prompts.category` via Flyway V17) and configure each variable under **Input fields** (label, type: *Text*, *Long text*, *Number*, *Dropdown* with options, *Date*, *Yes / No*, help text, default value, and required flag), falling back to a humanized text field (`customer_name` → `Customer name`) when metadata is omitted. Required fields and types are validated on both client and server.
- **Chat-like answers, confidence sorting & feedback:** Consumers search approved prompts by name, description, or category, fill out the generated form, pick 1–6 enabled models with the live cost & budget estimator, and stream answers into a conversation thread (**Ask again** keeps previous runs above; **My history** replays past runs). JSON answers render as plain labels, bulleted lists, *Yes*/*No* badges, and a confidence bar (`0.92` → `92% confident`) with raw JSON and schema checks tucked behind **Show details**. Cards sort highest confidence first, completion order otherwise, and failures last with a friendly message and **Retry**. A top spend panel shows monthly spend vs personal budget (`GET /api/ask/spend`), and 👍/👎 ratings with optional comments (`PUT /api/runs/{runId}/rating`) feed directly into **Improvements**.

---|### Consumer experience (`/ask`)

- **Dedicated home & backend enforcement:** For `CONSUMER`, **Ask** (`/ask`) replaces **Playground** as their home page (`/` redirects to `/ask`). Admins and prompt creators can also open `/ask` from the sidebar to preview it. All prompt and experiment endpoints strip system instructions, prompt templates, resolved prompts, and version history (`403` on `/versions`, `/versions/{n}`, and `/resolve`) for pure consumers (`ConsumerPrompt` / sanitized `ExperimentView`), and restrict execution strictly to current `APPROVED` versions.
- **Categories & structured Input fields editor:** In **Prompt Library**, authors can set a prompt **Category** (`prompts.category` via Flyway V17) and configure each variable under **Input fields** (label, type: *Text*, *Long text*, *Number*, *Dropdown* with options, *Date*, *Yes / No*, help text, default value, and required flag), falling back to a humanized text field (`customer_name` → `Customer name`) when metadata is omitted. Required fields and types are validated on both client and server.
- **Chat-like answers, confidence sorting & feedback:** Consumers search approved prompts by name, description, or category, fill out the generated form, pick 1–6 enabled models with the live cost & budget estimator, and stream answers into a conversation thread (**Ask again** keeps previous runs above; **My history** replays past runs). JSON answers render as plain labels, bulleted lists, *Yes*/*No* badges, and a confidence bar (`0.92` → `92% confident`) with raw JSON and schema checks tucked behind **Show details**. Cards sort highest confidence first, completion order otherwise, and failures last with a friendly message and **Retry**. A top spend panel shows monthly spend vs personal budget (`GET /api/ask/spend`), and 👍/👎 ratings with optional comments (`PUT /api/runs/{runId}/rating`) feed directly into **Improvements**.

---|### Consumer experience (`/ask`)

- **Dedicated home & backend enforcement:** For `CONSUMER`, **Ask** (`/ask`) replaces **Playground** as their home page (`/` redirects to `/ask`). Admins and prompt creators can also open `/ask` from the sidebar to preview it. All prompt and experiment endpoints strip system instructions, prompt templates, resolved prompts, and version history (`403` on `/versions`, `/versions/{n}`, and `/resolve`) for pure consumers (`ConsumerPrompt` / sanitized `ExperimentView`), and restrict execution strictly to current `APPROVED` versions.
- **Categories & structured Input fields editor:** In **Prompt Library**, authors can set a prompt **Category** (`prompts.category` via Flyway V17) and configure each variable under **Input fields** (label, type: *Text*, *Long text*, *Number*, *Dropdown* with options, *Date*, *Yes / No*, help text, default value, and required flag), falling back to a humanized text field (`customer_name` → `Customer name`) when metadata is omitted. Required fields and types are validated on both client and server.
- **Chat-like answers, confidence sorting & feedback:** Consumers search approved prompts by name, description, or category, fill out the generated form, pick 1–6 enabled models with the live cost & budget estimator, and stream answers into a conversation thread (**Ask again** keeps previous runs above; **My history** replays past runs). JSON answers render as plain labels, bulleted lists, *Yes*/*No* badges, and a confidence bar (`0.92` → `92% confident`) with raw JSON and schema checks tucked behind **Show details**. Cards sort highest confidence first, completion order otherwise, and failures last with a friendly message and **Retry**. A top spend panel shows monthly spend vs personal budget (`GET /api/ask/spend`), and 👍/👎 ratings with optional comments (`PUT /api/runs/{runId}/rating`) feed directly into **Improvements**.

---|
| Backend unit and integration tests (67) | `cd backend && ./mvnw test` | Docker Postgres running (uses the `promptlab_test` database that Compose creates) |
| Backend live provider smoke test (optional, costs a few cents) | `cd backend && ./mvnw test -Plive-tests` | `OPENAI_API_KEY` + `LIVE_OPENAI_MODEL` and/or `ANTHROPIC_API_KEY` + `LIVE_ANTHROPIC_MODEL` (no model is assumed) |
| MCP unit tests (6) | `cd mcp-server && npm test` | nothing |
| MCP end-to-end against the real API (10 checks) | `cd mcp-server && npm run build && npm run e2e` | backend running |
| Frontend type check and build | `cd frontend && npm run build` | nothing |

If your Postgres volume existed before `docker/init-test-db.sql` was added, create the test database once with `docker exec promptlab-postgres createdb -U promptlab promptlab_test`.

Required behaviour and the tests that cover it:

| # | Requirement | Test |
|### Consumer experience (`/ask`)

- **Dedicated home & backend enforcement:** For `CONSUMER`, **Ask** (`/ask`) replaces **Playground** as their home page (`/` redirects to `/ask`). Admins and prompt creators can also open `/ask` from the sidebar to preview it. All prompt and experiment endpoints strip system instructions, prompt templates, resolved prompts, and version history (`403` on `/versions`, `/versions/{n}`, and `/resolve`) for pure consumers (`ConsumerPrompt` / sanitized `ExperimentView`), and restrict execution strictly to current `APPROVED` versions.
- **Categories & structured Input fields editor:** In **Prompt Library**, authors can set a prompt **Category** (`prompts.category` via Flyway V17) and configure each variable under **Input fields** (label, type: *Text*, *Long text*, *Number*, *Dropdown* with options, *Date*, *Yes / No*, help text, default value, and required flag), falling back to a humanized text field (`customer_name` → `Customer name`) when metadata is omitted. Required fields and types are validated on both client and server.
- **Chat-like answers, confidence sorting & feedback:** Consumers search approved prompts by name, description, or category, fill out the generated form, pick 1–6 enabled models with the live cost & budget estimator, and stream answers into a conversation thread (**Ask again** keeps previous runs above; **My history** replays past runs). JSON answers render as plain labels, bulleted lists, *Yes*/*No* badges, and a confidence bar (`0.92` → `92% confident`) with raw JSON and schema checks tucked behind **Show details**. Cards sort highest confidence first, completion order otherwise, and failures last with a friendly message and **Retry**. A top spend panel shows monthly spend vs personal budget (`GET /api/ask/spend`), and 👍/👎 ratings with optional comments (`PUT /api/runs/{runId}/rating`) feed directly into **Improvements**.

---|### Consumer experience (`/ask`)

- **Dedicated home & backend enforcement:** For `CONSUMER`, **Ask** (`/ask`) replaces **Playground** as their home page (`/` redirects to `/ask`). Admins and prompt creators can also open `/ask` from the sidebar to preview it. All prompt and experiment endpoints strip system instructions, prompt templates, resolved prompts, and version history (`403` on `/versions`, `/versions/{n}`, and `/resolve`) for pure consumers (`ConsumerPrompt` / sanitized `ExperimentView`), and restrict execution strictly to current `APPROVED` versions.
- **Categories & structured Input fields editor:** In **Prompt Library**, authors can set a prompt **Category** (`prompts.category` via Flyway V17) and configure each variable under **Input fields** (label, type: *Text*, *Long text*, *Number*, *Dropdown* with options, *Date*, *Yes / No*, help text, default value, and required flag), falling back to a humanized text field (`customer_name` → `Customer name`) when metadata is omitted. Required fields and types are validated on both client and server.
- **Chat-like answers, confidence sorting & feedback:** Consumers search approved prompts by name, description, or category, fill out the generated form, pick 1–6 enabled models with the live cost & budget estimator, and stream answers into a conversation thread (**Ask again** keeps previous runs above; **My history** replays past runs). JSON answers render as plain labels, bulleted lists, *Yes*/*No* badges, and a confidence bar (`0.92` → `92% confident`) with raw JSON and schema checks tucked behind **Show details**. Cards sort highest confidence first, completion order otherwise, and failures last with a friendly message and **Retry**. A top spend panel shows monthly spend vs personal budget (`GET /api/ask/spend`), and 👍/👎 ratings with optional comments (`PUT /api/runs/{runId}/rating`) feed directly into **Improvements**.

---|### Consumer experience (`/ask`)

- **Dedicated home & backend enforcement:** For `CONSUMER`, **Ask** (`/ask`) replaces **Playground** as their home page (`/` redirects to `/ask`). Admins and prompt creators can also open `/ask` from the sidebar to preview it. All prompt and experiment endpoints strip system instructions, prompt templates, resolved prompts, and version history (`403` on `/versions`, `/versions/{n}`, and `/resolve`) for pure consumers (`ConsumerPrompt` / sanitized `ExperimentView`), and restrict execution strictly to current `APPROVED` versions.
- **Categories & structured Input fields editor:** In **Prompt Library**, authors can set a prompt **Category** (`prompts.category` via Flyway V17) and configure each variable under **Input fields** (label, type: *Text*, *Long text*, *Number*, *Dropdown* with options, *Date*, *Yes / No*, help text, default value, and required flag), falling back to a humanized text field (`customer_name` → `Customer name`) when metadata is omitted. Required fields and types are validated on both client and server.
- **Chat-like answers, confidence sorting & feedback:** Consumers search approved prompts by name, description, or category, fill out the generated form, pick 1–6 enabled models with the live cost & budget estimator, and stream answers into a conversation thread (**Ask again** keeps previous runs above; **My history** replays past runs). JSON answers render as plain labels, bulleted lists, *Yes*/*No* badges, and a confidence bar (`0.92` → `92% confident`) with raw JSON and schema checks tucked behind **Show details**. Cards sort highest confidence first, completion order otherwise, and failures last with a friendly message and **Retry**. A top spend panel shows monthly spend vs personal budget (`GET /api/ask/spend`), and 👍/👎 ratings with optional comments (`PUT /api/runs/{runId}/rating`) feed directly into **Improvements**.

---|
| 1 | Prompt versions are immutable; edits create versions | `PromptLibraryIT.createEditVersionAndList` |
| 2 | Variables: missing required ones are reported, defaults applied | `PromptLibraryIT.reportsMissingVariablesAndAppliesDefaults`, `TemplateAndKeywordsTest` |
| 3 | Multiple models run concurrently | `LiveProvidersMockedIT.executesModelsConcurrently` |
| 4 | One model failing doesn't break the others; retry runs only that model | `LiveProvidersMockedIT.partialFailureKeepsSuccessAndRetryRunsOnlyTheFailedModel`, `DemoModeIT.demoFailureInjectionAndFlakyRetry` |
| 5 | Timeouts are isolated | `LiveProvidersMockedIT.timeoutIsIsolated` |
| 6 | JSON syntax and schema validation are reported separately | `JsonValidationServiceTest` (6 tests) |
| 7 | Provider usage is normalised; estimates are labelled | `ProviderNormalizationTest` |
| 8 | Cost formula, cached input and long-context tiers | `CostCalculatorTest` |
| 9 | History persists with prompt version and cost snapshot | `LiveProvidersMockedIT.historyPersistsWithPromptVersionAndCostSnapshot` |
| 10 | Role-based access is enforced in the backend | `RoleAuthorizationIT` (4 tests) |
| 11 | Memory scopes are isolated (USER/PROJECT/WORKSPACE/THREAD) | `MemoryScopeIT.scopesAreIsolated` |
| 12 | Context assembly: recent plus relevant older messages, budget, dedup, summary, pinned memories | `ContextAssemblyIT` (4 tests) |
| 13 | Switching provider mid-thread keeps history and memory | `LiveProvidersMockedIT.switchingProvidersMidThreadCarriesHistoryAndMemory` |
| 14 | Failed replies are stored but never used as context | `LiveProvidersMockedIT.failedReplyIsKeptButNeverUsedAsContext` |
| 15 | Demo mode needs no keys and is labelled; live mode without keys fails clearly | `DemoModeIT` (4 tests) |
| 16 | MCP tools call the same API; stdout is protocol-only; no secrets in logs | `mcp-server/test/tools.test.ts`, `npm run e2e` |
| 17 | Sample prompts and schemas are valid and run | `SamplePromptsTest` |
| 18 | Eval checks grade outputs correctly; the judge's threshold, skips and errors are handled | `EvalGraderTest` (7 tests), `SampleEvalsTest` |
| 19 | Eval runs grade every case on every model, record judge usage, stay out of history, and follow the roles | `EvalIT` (4 tests) |
| 20 | Anthropic gets a schema its structured outputs accept; the full schema is still checked after the call | `AnthropicSchemaTest` |
| 21 | Models come only from the keys: listed chat models are registered with reported limits and catalog prices; unlisted, keyless or rejected-key models are unavailable; pins replace the list; admin choices survive a refresh | `ModelDiscoveryIT` (4 tests, fake OpenAI and Anthropic servers), `ModelDiscoveryRulesTest` (4 tests) |
| 22 | Models without native structured output get the JSON Schema in the system prompt; native-schema calls don't get it twice | `SchemaInPromptTest` (3 tests) |

The automated suite never uses real keys (the test profile blanks them) and registers its own fixture models.

### Consumer experience (`/ask`)

- **Dedicated home & backend enforcement:** For `CONSUMER`, **Ask** (`/ask`) replaces **Playground** as their home page (`/` redirects to `/ask`). Admins and prompt creators can also open `/ask` from the sidebar to preview it. All prompt and experiment endpoints strip system instructions, prompt templates, resolved prompts, and version history (`403` on `/versions`, `/versions/{n}`, and `/resolve`) for pure consumers (`ConsumerPrompt` / sanitized `ExperimentView`), and restrict execution strictly to current `APPROVED` versions.
- **Categories & structured Input fields editor:** In **Prompt Library**, authors can set a prompt **Category** (`prompts.category` via Flyway V17) and configure each variable under **Input fields** (label, type: *Text*, *Long text*, *Number*, *Dropdown* with options, *Date*, *Yes / No*, help text, default value, and required flag), falling back to a humanized text field (`customer_name` → `Customer name`) when metadata is omitted. Required fields and types are validated on both client and server.
- **Chat-like answers, confidence sorting & feedback:** Consumers search approved prompts by name, description, or category, fill out the generated form, pick 1–6 enabled models with the live cost & budget estimator, and stream answers into a conversation thread (**Ask again** keeps previous runs above; **My history** replays past runs). JSON answers render as plain labels, bulleted lists, *Yes*/*No* badges, and a confidence bar (`0.92` → `92% confident`) with raw JSON and schema checks tucked behind **Show details**. Cards sort highest confidence first, completion order otherwise, and failures last with a friendly message and **Retry**. A top spend panel shows monthly spend vs personal budget (`GET /api/ask/spend`), and 👍/👎 ratings with optional comments (`PUT /api/runs/{runId}/rating`) feed directly into **Improvements**.

---

## 6. Configuration reference

Everything is read from `.env` in the project folder (copy `.env.example`) or from environment variables, which win over the file:

- Provider keys and models: `OPENAI_API_KEY`, `ANTHROPIC_API_KEY`, `OPENAI_MODELS`, `ANTHROPIC_MODELS`, `OPENAI_BASE_URL`, `ANTHROPIC_BASE_URL` (section 3)
- `PROMPTLAB_MODE` (`auto`, `live`, `demo`)
- `PROMPTLAB_MODEL_SYNC` (default `true`: register models from the keys on start)
- `PROMPTLAB_DB_URL`, `PROMPTLAB_DB_USER`, `PROMPTLAB_DB_PASSWORD`, `PROMPTLAB_TEST_DB_URL`
- `PROMPTLAB_PORT`, `PROMPTLAB_CORS_ORIGINS`
- `PROMPTLAB_SEED_DEMO_USERS`, `PROMPTLAB_DEMO_PASSWORD`

Workspace settings (admin, **Settings** page) are stored in the database:

| Setting | Default |
|### Consumer experience (`/ask`)

- **Dedicated home & backend enforcement:** For `CONSUMER`, **Ask** (`/ask`) replaces **Playground** as their home page (`/` redirects to `/ask`). Admins and prompt creators can also open `/ask` from the sidebar to preview it. All prompt and experiment endpoints strip system instructions, prompt templates, resolved prompts, and version history (`403` on `/versions`, `/versions/{n}`, and `/resolve`) for pure consumers (`ConsumerPrompt` / sanitized `ExperimentView`), and restrict execution strictly to current `APPROVED` versions.
- **Categories & structured Input fields editor:** In **Prompt Library**, authors can set a prompt **Category** (`prompts.category` via Flyway V17) and configure each variable under **Input fields** (label, type: *Text*, *Long text*, *Number*, *Dropdown* with options, *Date*, *Yes / No*, help text, default value, and required flag), falling back to a humanized text field (`customer_name` → `Customer name`) when metadata is omitted. Required fields and types are validated on both client and server.
- **Chat-like answers, confidence sorting & feedback:** Consumers search approved prompts by name, description, or category, fill out the generated form, pick 1–6 enabled models with the live cost & budget estimator, and stream answers into a conversation thread (**Ask again** keeps previous runs above; **My history** replays past runs). JSON answers render as plain labels, bulleted lists, *Yes*/*No* badges, and a confidence bar (`0.92` → `92% confident`) with raw JSON and schema checks tucked behind **Show details**. Cards sort highest confidence first, completion order otherwise, and failures last with a friendly message and **Retry**. A top spend panel shows monthly spend vs personal budget (`GET /api/ask/spend`), and 👍/👎 ratings with optional comments (`PUT /api/runs/{runId}/rating`) feed directly into **Improvements**.

---|### Consumer experience (`/ask`)

- **Dedicated home & backend enforcement:** For `CONSUMER`, **Ask** (`/ask`) replaces **Playground** as their home page (`/` redirects to `/ask`). Admins and prompt creators can also open `/ask` from the sidebar to preview it. All prompt and experiment endpoints strip system instructions, prompt templates, resolved prompts, and version history (`403` on `/versions`, `/versions/{n}`, and `/resolve`) for pure consumers (`ConsumerPrompt` / sanitized `ExperimentView`), and restrict execution strictly to current `APPROVED` versions.
- **Categories & structured Input fields editor:** In **Prompt Library**, authors can set a prompt **Category** (`prompts.category` via Flyway V17) and configure each variable under **Input fields** (label, type: *Text*, *Long text*, *Number*, *Dropdown* with options, *Date*, *Yes / No*, help text, default value, and required flag), falling back to a humanized text field (`customer_name` → `Customer name`) when metadata is omitted. Required fields and types are validated on both client and server.
- **Chat-like answers, confidence sorting & feedback:** Consumers search approved prompts by name, description, or category, fill out the generated form, pick 1–6 enabled models with the live cost & budget estimator, and stream answers into a conversation thread (**Ask again** keeps previous runs above; **My history** replays past runs). JSON answers render as plain labels, bulleted lists, *Yes*/*No* badges, and a confidence bar (`0.92` → `92% confident`) with raw JSON and schema checks tucked behind **Show details**. Cards sort highest confidence first, completion order otherwise, and failures last with a friendly message and **Retry**. A top spend panel shows monthly spend vs personal budget (`GET /api/ask/spend`), and 👍/👎 ratings with optional comments (`PUT /api/runs/{runId}/rating`) feed directly into **Improvements**.

---|
| Context character budget | 32000 |
| Recent messages | 20 |
| Relevant older messages | 3 |
| Max memories | 5 |
| Provider timeout | 120 s |
| Max output tokens | 4096 |
| Chat system instructions | a general assistant prompt (answer directly, use Markdown, use the shared context, never invent facts) |
| Execution mode | from `PROMPTLAB_MODE` (default AUTO) |

## 7. Production readiness / known limitations

PromptLab is built as an internal team workstation and includes a `prod` Spring profile (`application-prod.yml`, requiring `PROMPTLAB_DB_PASSWORD`, disabling Swagger/OpenAPI docs, and disabling demo user seeding). Before exposing it as a multi-user production service, note the following architectural limitations:

- **Authentication (no SSO / JWT):** Authentication uses local database accounts with HTTP Basic credentials stored in browser `sessionStorage`, rather than OIDC/SAML SSO or short-lived HttpOnly JWT/session cookies.
- **TLS enforcement:** The Spring Boot server serves HTTP by default; terminate TLS/HTTPS at a trusted reverse proxy or ingress before running outside localhost.
- **PII & secret redaction:** Prompts, shared threads/memories, eval inputs/outputs, and judge payloads are stored verbatim in PostgreSQL without automated PII or secret redaction.
- **Single-workspace multi-tenancy:** Although tables carry `workspace_id`, there is no self-serve tenant onboarding, cross-tenant key KMS isolation, or per-tenant noisy-neighbor rate limiting.
- **Run cancellation & cost caps:** Experiment, chat, compare, and eval jobs run on in-process virtual threads. In-flight eval runs cannot be cancelled mid-run, there are no automated per-run or per-workspace hard spend caps (to prevent runaway token spend), and a backend restart mid-run leaves those runs marked `RUNNING`.
- **Temperature, seed & multi-trial (`pass@k`) controls:** Eval and comparison calls do not yet expose configurable `temperature`/`seed` parameters or run `k` repeated stochastic trials (`pass@k` / `pass^k`).
- **Statistical significance:** Eval and compare leaderboards report point pass rates and average judge scores without confidence intervals, bootstrap error bars, or paired statistical significance tests.
- **Swap-and-rejudge position bias controls:** Compare Chat shuffles candidate order per turn to mitigate position bias, but does not execute swapped AB/BA multi-pass rejudging to measure or average out judge order sensitivity.
- **CI runner:** Evals execute via the web UI and REST API; there is no headless CLI or CI/CD runner (for example GitHub Actions gating on pass-rate thresholds).
- Relevance retrieval uses PostgreSQL full-text search, not embeddings (by design: no vector database).
- Spend is estimated from token counts multiplied by stored prices. These pricing modifiers are not modelled:
  - batch discounts
  - data residency
  - priority or fast tiers
  - cache-write premiums
  - server-tool fees (web search and similar)
- An LLM judge is itself a model: it can be wrong or biased (for example toward its own provider's style, or self-judging when included in the evaluated models). Pin its criteria to observable facts, and prefer rule checks where they work.
- Anthropic structured outputs reject some JSON Schema keywords (`minimum`, `maximum`, `minLength`, `maxLength`, `maxItems`, `minItems` above 1, and others). PromptLab sends Anthropic a copy without them, with the constraint written into the field description, and still validates the response against the full schema. A response can therefore come back schema-INVALID on those constraints. See [Anthropic's list](https://platform.claude.com/docs/en/build-with-claude/structured-outputs#json-schema-limitations).
- The optional live provider smoke test has not been run by the author, because it needs paid keys. Model discovery was tested against fake OpenAI and Anthropic servers that answer like the real List Models APIs, not against the real ones.
- OpenAI's model list carries no limits or capabilities, so OpenAI context windows are assumed (128K) and JSON Schema support is assumed for current GPT and o-series models. Adjust a model in **Model Registry** if a provider documents other values.
- Chat replies arrive whole, not streamed token by token.
