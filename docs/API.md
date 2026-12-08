# REST API overview

Interactive docs:
- Swagger UI: **http://localhost:8080/swagger-ui.html**
- OpenAPI JSON: `/v3/api-docs`

All endpoints except `/api/health` require HTTP Basic (local demo login). Errors are JSON in the form `{ status, code, message, details[] }`. Responses 401 and 403 have no browser auth popup.

| Area | Endpoints | Roles |
|---|---|---|
| Auth | `GET /api/health`, `GET /api/auth/me` | any |
| Prompts | `GET/POST /api/prompts`, `GET/PUT /api/prompts/{id}`, `GET /api/prompts/{id}/versions[/{n}]`, `PUT /api/prompts/{id}/status`, `POST /api/prompts/{id}/resolve` | create: ADMIN/CREATOR; edit: any WRITER, the owning CREATOR, ADMIN (not archived); approve: owning CREATOR or ADMIN; consumers see approved prompts only |
| JSON | `POST /api/json/validate`, `POST /api/json/check-schema` | any |
| Experiments | `POST /api/experiments[?wait=true]`, `GET /api/experiments` (filters: prompt, model, status, user, from, to, includeEvals, page, size), `GET /api/experiments/{id}`, `GET /api/runs/{id}`, `POST /api/runs/{id}/retry` | consumers: approved prompts only; history: own, or all for ADMIN/ANALYST |
| LLM evals | `GET/POST /api/evals/suites` (`promptId` filter), `GET/PATCH/DELETE /api/evals/suites/{id}`, `POST /api/evals/suites/{id}/cases`, `PUT/DELETE /api/evals/cases/{id}`, `GET/POST /api/evals/suites/{id}/runs[?wait=true]`, `GET /api/evals/runs/{id}` | build and run: ADMIN/CREATOR/WRITER (run also needs execute rights on the prompt); read: those plus ANALYST; delete a suite: its creator or ADMIN; CONSUMER: none |
| Compare chat | `GET/POST /api/compare-chats`, `GET/PATCH /api/compare-chats/{id}`, `POST /api/compare-chats/{id}/turns` (ask; returns one pending answer per model), `POST /api/compare-chats/turns/{turnId}/answers/{modelId}[?retry=true]` (one model's answer), `GET /api/compare-chats/turns/{turnId}`, `POST /api/compare-chats/turns/{turnId}/judge` (reference-free judge), `PUT /api/compare-chats/turns/{turnId}/best`, `PUT /api/compare-chats/answers/{replyId}/rating`, `GET /api/compare-chats/stats[?sessionId]`, `GET /api/compare-chats/golden[?sessionId]`, `POST /api/compare-chats/golden/eval-suite` | ADMIN/PROMPT_CREATOR/PROMPT_WRITER; own comparisons only |
| Analytics | `GET /api/analytics/usage?from&to&basis`, `GET /api/dashboard` | usage: ADMIN/ANALYST |
| Models | `GET /api/models` (usable models; `?includeDisabled=true` for all), `POST/PATCH /api/models/{id}`, `GET/POST /api/models/{id}/pricing`, `GET /api/providers`, `PATCH /api/providers/{code}` | writes: ADMIN |
| Models from API keys | `POST /api/models/sync` asks each provider which models the configured key can use and updates the registry; `GET /api/models/sync` returns the last result (204 before the first one) | POST: ADMIN |
| Threads | `GET/POST /api/threads`, `GET/PATCH/DELETE /api/threads/{id}`, `PUT /api/threads/{id}/summary`, `GET/POST /api/threads/{id}/messages`, `POST /api/threads/{id}/messages/external`, `POST /api/threads/{id}/context-preview` | owner only |
| Memories | `GET/POST /api/memories`, `GET/PATCH/DELETE /api/memories/{id}`, `POST /api/messages/{id}/memories`, `POST /api/context/relevant` | visibility by scope |
| Consumer Ask & Your Memory | `GET /api/ask/assistants`, `GET /api/ask/form-prefill`, `POST /api/ask/estimate`, `GET /api/ask/spend`, `GET/POST /api/ask/conversations`, `GET/DELETE /api/ask/conversations/{id}`, `PUT /api/ask/conversations/{id}/primary-model`, `GET /api/ask/conversations/{id}/messages/{messageId}`, `PUT /api/ask/messages/{messageId}/rating`, `POST /api/ask/conversations/{id}/messages/stream`, `POST /api/ask/conversations/{id}/messages/{messageId}/retry/stream`, `GET /api/memory/keys`, `GET/PUT /api/memory/settings`, `GET/POST /api/memory`, `PUT/DELETE /api/memory/{id}`, `POST /api/memory/{id}/undo`, `POST /api/memory/{id}/confirm`, `POST /api/memory/confirm-suggestion`, `POST /api/memory/dismiss-suggestion`, `DELETE /api/memory/chats`, `DELETE /api/memory/all`, `GET /api/memory/export`, `GET /api/memory/admin/stats` (plus `/api/finance/**` compatibility routes) | Ask: CONSUMER, ADMIN, PROMPT_CREATOR; memories & chats: strict owner only (`404` for everyone else including ADMIN); admin stats: ADMIN/ANALYST aggregate counts only |
| Admin | `GET/POST /api/users`, `PATCH /api/users/{id}`, `PUT /api/users/{id}/roles`, `GET /api/roles`, `GET /api/users/directory`, `GET/POST /api/projects`, `PUT /api/projects/{id}/members`, `GET/PUT /api/settings` | ADMIN (settings GET: any, reports only whether each key is present) |

### Eval example

```bash
# create a suite with one case (writer), then run it on two models with a judge and wait for the grades
curl -u writer:demo1234 -H 'Content-Type: application/json' localhost:8080/api/evals/suites -d '{
  "promptId": 2, "name": "Smoke",
  "cases": [{"name": "Rahul", "variableValues": {"document_text": "Customer Name: Rahul Verma\nAverage Monthly Balance: 420000"},
             "checks": [{"type": "schema_valid"}, {"type": "field_equals", "path": "category", "value": "High Value"},
                        {"type": "llm_judge", "criteria": "Reasons cite the profile", "minScore": 4}]}]}'
curl -u writer:demo1234 -H 'Content-Type: application/json' 'localhost:8080/api/evals/suites/3/runs?wait=true' \
  -d '{"modelIds": [1, 3], "judgeModelId": 2}'
```

The run response has `leaderboard` (per model: pass rate, average check and judge scores, latency, tokens, cost, failed calls), `cases` (each case × model cell with every check's PASS/FAIL/SKIPPED/ERROR and detail, the judge's score and reason, and the output) and `judgeUsage`. IDs depend on your database: list them with `GET /api/prompts`, `GET /api/models` and `GET /api/evals/suites`.
