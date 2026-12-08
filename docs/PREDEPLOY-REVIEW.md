# PromptLab: pre-deployment review

Date: 2026-12-08 · Branch: `fix/predeploy-verification` (from `main` @ 13092ae)

## How this was checked

- **Code review** of everything added since the last review (`docs/FINAL-REVIEW.md`, merge ce56b1a): SSE streaming,
  LiteLLM price import, model health check, Text/JSON answer view, Compare Chat feedback and model changes,
  the Improvements workflow, the draft workflow in `PromptService`.
- **API checks**: the backend jar ran against **`promptlab_test`** with `PROMPTLAB_MODE=demo`, keys blanked and model sync
  off, on port 8092. All five roles (`admin`, `creator`, `writer`, `consumer`, `analyst`, password `demo1234`) were
  driven with curl. The checks covered happy paths, bad input (empty, wrong type, too long, unknown ids) and other users' ids.
- **Totals**: on the Usage page, totals, model-wise, prompt-wise and daily sums were compared and agree.
  Input + output tokens equal total tokens.
- **Test suite**: `./mvnw clean test`, 116 tests, all pass after the merge in P1.

## Feature checklist (after the merge in P1)

| Feature | Result | Evidence |
|---|---|---|
| Prompt library: create, edit, versions, duplicate names, invalid schema, schema with TEXT | Pass | 201 / 409 / 400 / 400 as expected |
| Variables: required variable with default applied | Pass | run of *Support ticket triage* without values uses the default |
| Playground: 1 to 6 models, 7 models rejected, null model id, bad format, retry rules | Pass | 400 "Select at most 6 models", 409 on retrying a SUCCEEDED run |
| Streaming (Playground): per-model deltas, isolated failure, complete event | Pass | `[[demo:fail:openai]]` gives 1 `error` + 1 `done` + `complete` |
| Streaming: wrong `Accept` header | Fixed (P5) | 406 instead of 500 |
| JSON mode + schema validation, schema in the prompt for non-native modes | Pass | `SchemaInPromptTest`, API runs |
| History: filters, paging, another user's run is 404 | Pass (P7 for bad filters) | |
| Usage & Spend: totals = sum of parts | Pass | 4 = 4 = 4 executions, $0.0001305 in every breakdown |
| Usage & Spend: every model call counted | Fixed (P2, P3) | Suggest fix and health probes are paid calls with no usage row |
| Shared Context: other users' threads and memories | Pass | 404 on read, patch and delete |
| Compare Chat: 2 to 6 models, swap, add, remove, ask an added model an old question, ratings with comment | Pass | 400 for 1 model and for a 501-char comment |
| Compare Chat: other users' sessions and replies | Pass | 404 on read, rate, edit, patch and ask-model |
| Improvements: list, suggest fix, roles | Pass (P2, P6) | admin and creator get 200; writer, consumer and analyst get 403 |
| Model health check | Fixed (P4) | transient errors disable models |
| LiteLLM price preview and import: admin only | Pass | creator gets 403 |
| Settings validation | Pass | out-of-range, non-integer, unknown key and bad mode all give 400 |
| User admin: duplicate username, short password, no roles, removing your own admin role, deactivating yourself | Pass | 409 / 400 / 400 / 400 / 400 |
| Database migrations start cleanly | **Fail before P1** | two `V11` migrations |

## Role matrix (expected from the brief vs actual)

| Action | admin | creator | writer | consumer | analyst |
|---|---|---|---|---|---|
| Create prompt | 201 ✓ | 201 ✓ | 403 ✓ | 403 ✓ | 403 ✓ |
| Edit existing prompt | ✓ | own ✓ | ✓ (approved → draft) | 403 ✓ | 403 ✓ |
| Approve / archive | ✓ | own ✓ | 403 ✓ | 403 ✓ | 403 ✓ |
| Run approved prompt | ✓ | ✓ | ✓ | ✓ (current version only) | 403 ✓ |
| Run ad-hoc / streaming ad-hoc | ✓ | ✓ | ✓ | 403 ✓ | 403 ✓ |
| Compare Chat | ✓ | ✓ | ✓ | 403 ✓ | 403 ✓ |
| Improvements | ✓ | ✓ | 403 (see P10) | 403 ✓ | 403 ✓ |
| Usage & Spend | ✓ | 403 ✓ | 403 ✓ | 403 ✓ | ✓ |
| Users, settings, pricing, health check | ✓ | 403 ✓ | 403 ✓ | 403 ✓ | 403 ✓ |
| Another user's experiment, thread, memory or comparison | admin and analyst see experiments; private items are 404 | 404 ✓ | 404 ✓ | 404 ✓ | experiments read-only |

## Status after fixes

| # | Severity | Finding | Status |
|---|---|---|---|
| P1 | High | Release branch missing features, duplicate V11 migration | Fixed (merge 79d0d66, migrations renumbered to V13/V14) |
| P2 | High | Suggest-fix calls not tracked as usage | Fixed (154ec98, V15 `other_origin`; test in `CompareFeedbackAndModelsIT`) |
| P3 | Medium | Health-check probes not tracked as usage | Fixed (origin `HEALTH_CHECK`; `ModelHealthServiceTest`) |
| P4 | Medium | Health check disables models on temporary errors | Fixed (disable only on permanent errors; `ModelHealthServiceTest`) |
| P5 | Low | Stream endpoints return 500 to JSON-only clients | Fixed (406 `NOT_ACCEPTABLE`; `ApiEdgeCasesIT`) |
| P6 | Low | Misleading 403 text on Improvements | Fixed ("Admin or Prompt Creator"; `CompareFeedbackAndModelsIT`) |
| P7 | Low | Unknown `basis` / `status` filters accepted | Fixed (400 listing allowed values; `ApiEdgeCasesIT`) |
| P8 | Low | Feedback not marked addressed on metadata-only save | Fixed (marked against the live version; `CompareFeedbackAndModelsIT`) |
| P9 | Low | Cancelled streams record no partial usage | Known limitation, not changed |
| P10 | Low | Writers cannot open Improvements | Product decision, not changed |
| P11 | Low | Stale context defaults in `docs/architecture.md` | Fixed (20 messages, 32,000 characters) |

## Findings

**P1 · High · Release branch missing features, and duplicate migration version stops startup**
- **Where:** `main` vs `feat/streaming-pricing-views`; `backend/src/main/resources/db/migration/V11__*.sql`.
- **What:** streaming, LiteLLM price import, the Text/JSON answer view and the model health check exist only on
  `feat/streaming-pricing-views`, which was never merged into `main`.
- **Why it matters:** merging it adds a second `V11` migration. Flyway then refuses to start with "Found more than one
  migration with version 11".
- **Fix:** merge the branch, resolve the Compare Chat conflicts by keeping both sides (feedback comments, model
  changes, streaming/TTFT), and renumber that branch's migrations to `V13__compare_reply_ttft.sql` and
  `V14__pricing_source.sql`. Both are idempotent (`ADD COLUMN IF NOT EXISTS`).
- **Deployment note:** a database that already applied the streaming branch's old `V11`/`V12` needs a Flyway `repair`
  (or a fresh database) before this release starts.

**P2 · High · "Suggest fix" model calls are not tracked as usage or cost**
- **Where:** `improvements/ImprovementsService.java` `suggestFix` (the `gateway.call` with no usage record).
- **Repro:** read `/api/analytics/usage` totals, call `POST /api/improvements/suggest-fix`, read the totals again.
  The executions count stays the same, although the call used 123 input + 22 output tokens.
- **Expected:** every model call is tracked (brief E).
- **Fix:** add a usage origin for these calls (migration: an `other_origin` column included in `usage_one_origin`),
  record usage and cost in `UsageService`, and label it "Prompt improvement (suggest fix)" in Usage & Spend.

**P3 · Medium · Health-check probes are not tracked as usage**
- **Where:** `models/ModelHealthService.java` `probeOne`.
- **What:** each probe is a real paid call in live mode, but no usage is recorded.
- **Fix:** use the same origin as P2, labelled "Model health check".

**P4 · Medium · The health check disables models on temporary errors**
- **Where:** `models/ModelHealthService.java` `probeOne`.
- **What:** with "disable failing" on, any `ProviderException` disables the model, including RATE_LIMIT, TIMEOUT,
  NETWORK and PROVIDER_ERROR. One 429 takes a healthy model out of every picker.
- **Fix:** disable only on permanent errors (MISSING_CREDENTIALS, AUTHENTICATION, INVALID_REQUEST,
  PROVIDER_DISABLED, UNSUPPORTED), and report the others as failing without disabling.

**P5 · Low · Streaming endpoints answer 500 to a client that only accepts JSON**
- **Where:** `common/ApiExceptionHandler.java`.
- **Repro:** `POST /api/experiments/stream` with `Accept: application/json` returns 500 INTERNAL_ERROR
  (`HttpMediaTypeNotAcceptableException`).
- **Fix:** map it to 406 with a clear message.

**P6 · Low · Misleading 403 text**
- **Where:** `common/ApiExceptionHandler.java` `denied`.
- **What:** any `@PreAuthorize` refusal outside `/api/analytics` says "You don't have Admin access", including
  `/api/improvements`, which admins and creators can use.
- **Fix:** name the right roles per area.

**P7 · Low · Unknown filter values are silently accepted**
- **Where:** `analytics/AnalyticsService` (basis) and `experiments/ExperimentService.history` (status).
- **What:** `basis=BOGUS` and `status=BOGUS` return 200 with empty results.
- **Fix:** return 400 listing the allowed values.

**P8 · Low · Feedback not marked addressed when only metadata is saved**
- **Where:** `prompts/PromptService.update`.
- **What:** when `addressedFeedbackIds` are sent with no content change payload (`content == null`), the feedback
  is not marked addressed.
- **Fix:** mark it against the current version in that case.

**P9 · Low · Cancelled or timed-out streams record no usage for partial output**
- **Where:** `ExperimentRunner` / `CompareChatService` streaming paths.
- **What:** the provider may have billed the tokens it streamed before the cancel.
- **Status:** known limitation. Providers report usage only at the end of a stream.

**P10 · Low · Prompt Writers cannot open Improvements**
- **Where:** `improvements/ImprovementsController.java` `@PreAuthorize`; frontend `IMPROVEMENTS_ROLES`.
- **What:** writers edit prompts (brief G) but cannot see the feedback that motivates edits. The current rule
  (admin and creator) matches the request "send the report to admin".
- **Status:** product decision, left as is.

**P11 · Low · Stale documentation**
- **Where:** `docs/architecture.md`.
- **What:** it still lists the old context defaults (8 recent messages, 16,000 characters). The real defaults are
  20 and 32,000 (V5 migration and `ContextAssembler`).
- **Fix:** correct the text.

Out of scope, as known limitations in README §7: SSO/JWT, PII redaction, statistical significance, distributed
execution and run cancellation of eval jobs.
