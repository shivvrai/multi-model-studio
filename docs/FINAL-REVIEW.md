# PromptLab: final review against the assignment brief

Date: 2026-12-07 · Branch: `fix/final-review` (from `fix/audit-quick-wins` @ 4a328cd)

How this was checked: the backend jar was started against the **`promptlab_test`** database with `PROMPTLAB_MODE=demo`,
model sync off and provider keys blanked, on port 8091. Every role (`admin`, `creator`, `writer`, `consumer`, `analyst`,
password `demo1234`) was driven through the REST API the UI uses (curl, HTTP Basic). Code was read for the paths below.
Roles were checked against the brief's own table (Admin: users, roles, models, settings; Prompt Creator: create and save prompts; Prompt Writer: edit existing prompts; Consumer: execute approved prompts and view results; Analyst: usage and spend analytics). README.md §2 matches it.

## 1. Brief compliance

| # | Criterion (brief A–G and deliverables) | Verdict | Evidence |
|---|---|---|---|
| A1 | Create and save a prompt (name, description, system, user template) | Met | `POST /api/prompts` → 201 as admin/creator; `PromptService.java:136` |
| A2 | `{{variables}}` with required/default handling | Met | `POST /api/prompts/{id}/resolve`; `TemplateEngine.java`; `PromptLibraryIT` |
| A3 | Edits create immutable versions | Met | `PromptService.java:169-177` inserts a new `prompt_versions` row; `GET /api/prompts/{id}/versions` |
| B1 | Run one prompt on ≥2 models in parallel | Met | `ExperimentService.java:165` fans out on a virtual-thread executor (`ExecutorConfig.java:14`); 2-model run returned 2 SUCCEEDED runs |
| B2 | One model failing does not fail the experiment; retry one model | Met | Demo `[[demo:flaky:anthropic]]` → per-run FAILED, `POST /api/runs/{id}/retry` → SUCCEEDED attempt 2; `ExperimentRunner.java` catch blocks |
| C1 | Side-by-side output with model, response, input/output/total tokens, latency, cost, status | Met | `RunCard.tsx`; API `RunView` carries `usage.inputTokens/outputTokens/totalTokens`, `latencyMs`, `cost.totalCost`, `status` |
| C2 | Cost math | Met | Verified: 5 in × $0.10/M + 6 out × $0.50/M = $0.0000035 (returned 3.5e-06); `CostCalculator.java` |
| C3 | Cost uses pricing version snapshot | Met | `cost_records.pricing_version`, rates copied per call (`UsageService.java` insert) |
| D1 | JSON mode + schema validation, syntax and schema errors shown separately | Met | JSON run returned `jsonParseStatus=VALID`, `schemaValidationStatus=VALID`; `JsonValidationService.java` |
| D2 | Copy / download JSON | Met | `RunCard.tsx:141` (copy), `RunCard.tsx:143` (download) |
| E1 | Usage dashboard, totals | Met | `GET /api/analytics/usage` (`AnalyticsService.summary`) |
| E2 | Model-wise and prompt-wise spend | Met | `byModel`, `byPrompt` in the same response |
| F1 | Execution history persisted, filterable, paged | Met | `GET /api/experiments` (`ExperimentService.history`) |
| F2 | Reopen a past experiment for comparison | Met | `/history/:id` renders `ExperimentResults` from `GET /api/experiments/{id}` |
| G1 | RBAC enforced in the backend | Met (was Partial, P2 fixed in 2e3164f) | `@PreAuthorize` + service checks; matrix in §2. Approval is not tied to a version (P2) |
| D-1 | Runs locally with documented setup | Met | README §1–§2, Docker Compose, Maven wrapper |
| D-2 | Sample prompts and JSON schemas | Met | `backend/src/main/resources/samples/prompts/01..04*.json` |
| D-3 | OpenAPI docs | Met | `/v3/api-docs` (60 paths), Swagger UI `/swagger-ui.html` |
| D-4 | Required tables | Met | users, roles, user_roles, prompts, prompt_versions, models, model_pricing, experiments, execution_runs, usage_records, cost_records (V1) |
| D-5 | Demo video | Met | `docs/demo/promptlab-demo.mp4` |

## 2. Role matrix (expected per README role table vs actual API result)

| Action | admin | creator | writer | consumer | analyst |
|---|---|---|---|---|---|
| Create prompt | ✓ 201 | ✓ 201 | ✗ 403 ✓ | ✗ 403 ✓ | ✗ 403 ✓ |
| See drafts | ✓ | ✓ | ✓ | ✗ (404 on draft, list shows APPROVED only) ✓ | ✓ (read) |
| Edit existing prompt | ✓ | own only ✓ | any non-archived ✓ | ✗ 403 ✓ | ✗ 403 ✓ |
| Approve / change status | ✓ | own only ✓ | ✗ 403 ✓ | ✗ 403 ✓ | ✗ 403 ✓ |
| Run APPROVED prompt | ✓ | ✓ | ✓ | ✓ | ✗ 403 ✓ (message fixed, P3, 79bd696) |
| Run draft prompt | ✓ | own ✓ | ✓ | ✗ 404 ✓ | ✗ ✓ |
| Run ad-hoc prompt | ✓ | ✓ | ✓ | ✗ 403 ✓ | ✗ 403 ✓ |
| Consumer runs only reviewed content | — | — | — | ✓ after fix: a writer's edit sends the prompt to DRAFT (P2, 2e3164f) | — |
| History | all | own | own | own (404 on others) | all |
| Usage & Spend | ✓ 200 | ✗ 403 ✓ | ✗ 403 ✓ | ✗ 403 ✓ | ✓ 200 |
| Users / settings / pricing writes | ✓ | ✗ 403 ✓ | ✗ 403 ✓ | ✗ 403 ✓ | ✗ 403 ✓ |
| Playground nav shown | ✓ | ✓ | ✓ | ✓ | hidden after fix (P4, 19f20fb) |

## 3. Problems

| # | Severity | Status |
|---|---|---|
| P1 | Medium | Fixed in 76a1c98 (`ExperimentRunnerRobustnessTest`) |
| P2 | Medium | Fixed in 2e3164f (`RoleAuthorizationIT.promptPermissions`; README role table updated) |
| P3 | Low | Fixed in 79bd696 |
| P4 | Low | Fixed in 19f20fb |
| P5 | Low | Fixed in b4c73bc (`ExperimentRunnerRobustnessTest`) |
| P6 | Low | Fixed in e184baa (one usage query per experiment read) |
| P7 | Low | Fixed in c67f680 (retries with backoff up to 15 s on network/5xx errors, cards stay visible) |
| P8 | Low | Fixed in 6d77979 (users who cannot edit the prompt run only its current version; `RoleAuthorizationIT`) |
| P9 | Low | Fixed in 7b34bd0 (headline shows live spend; demo spend shown apart as not billed) |

Verification after all fixes: `./mvnw test` 96 tests, 0 failures, 0 errors (BUILD SUCCESS); frontend `npm run build` succeeded; mcp-server `npm test` 6/6 passed.

Severity: Critical / High / Medium / Low. "Out of scope" = beyond the brief, kept as known limitation (README §7).

**P1 · Medium · Runs can stay PENDING/RUNNING forever** —
`backend/src/main/java/com/promptlab/experiments/ExperimentRunner.java:41-52` (`repo.run`, `repo.find`, `repo.markRunning`,
`settings.getInt`, request building) runs outside the `try`; `ExperimentService.java:165,183` submits it with
`CompletableFuture.runAsync` and nobody reads the exception. Any unexpected exception there (DB hiccup, bad setting value)
leaves the run non-terminal, the experiment never reports `complete`, and `ExperimentResults.tsx` polls every second forever.
Repro: make `markRunning` throw (e.g. DB connection drop) → run stays PENDING. Fix: wrap the whole body; on any
`RuntimeException` mark the run FAILED/INTERNAL_ERROR (best effort) and log.

**P2 · Medium · Approval is not tied to a version: edits to an APPROVED prompt go live to consumers unreviewed** —
`backend/src/main/java/com/promptlab/prompts/PromptService.java:169-177`. A writer (who cannot approve) edits an APPROVED
prompt; the new version becomes current while status stays APPROVED, and consumers immediately run it.
Repro: `PUT /api/prompts/4 {"userTemplate":"WRITER CHANGED {{ticket}}"}` as writer → status APPROVED, v2; consumer
`POST /api/experiments {"promptId":4,...}` runs "WRITER CHANGED t". Fix (minimal): when the content of an APPROVED prompt
changes and the editor may not change its status (i.e. not admin and not the owning creator), set status back to DRAFT so an
approver re-approves it. Test in `RoleAuthorizationIT`.

**P3 · Low · Misleading 403 message for analyst** — `ExperimentService.java:104` says "You may only execute APPROVED
prompts" when an analyst runs an APPROVED prompt. Fix: when the prompt is APPROVED, say the role cannot run prompts.

**P4 · Low · Analyst sees Playground** — `frontend/src/App.tsx:80` shows Playground to ANALYST, who can run nothing
(read-only role). Fix: restrict the nav item and route to ADMIN, PROMPT_CREATOR, PROMPT_WRITER, CONSUMER.

**P5 · Low · Provider success lost if usage recording fails** — `ExperimentRunner.java:64` records usage before saving the
response; if recording throws, the run is marked INTERNAL_ERROR and the paid response is discarded. Fix: save the response,
then record usage in its own try/catch. Not fixed (unlikely; cost/usage tables are constrained and covered by tests).

**P6 · Low · N+1 when reading an experiment** — `ExperimentService.java:217-218` runs one usage query per run on every poll
(≤ 6 runs + retries, indexed by the UNIQUE `usage_records.execution_run_id`). Fine at the 6-model cap. Not fixed.

**P7 · Low · Polling stops after one transient error** — `frontend/src/components/ExperimentResults.tsx:30` shows the error
and stops polling. Fix: keep polling with backoff while incomplete. Not fixed.

**P8 · Low · Consumer can run an older version of an approved prompt** via `versionNumber` (`ExperimentService.java`
create, `versionOf`). Versions from before approval are runnable. Not fixed (would need an `approved_version_id`).

**P9 · Low · Usage page default basis ALL includes DEMO cost in the headline** — `frontend/src/pages/Usage.tsx:48`. The
response also splits `demo_spend`, and DEMO rows are labelled. Not fixed.

Checked and fine: cost formula incl. cached and long-context tiers (`CostCalculator.java`), token normalisation
(Anthropic cache read/write added to input, OpenAI reasoning in output), total = input + output (DB CHECK), retry race
(`repo.supersede` inside a transaction), prompt versioning under `SELECT … FOR UPDATE`, per-call timeout covering provider
retries (`ProviderGateway.java`), indexes on every hot lookup, history is paged.

Out of scope (known limitations, README §7): SSO/JWT, PII redaction, statistical significance, run cancellation and spend caps,
restart leaving runs RUNNING.
