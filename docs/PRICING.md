# Prices

PromptLab has **no built-in models**. Models are registered from your API keys (see README section 3). Prices come from a bundled
catalog, `backend/src/main/resources/pricing/catalog.json`, copied from the official pages:

- OpenAI: https://developers.openai.com/api/docs/pricing
- Anthropic: https://platform.claude.com/docs/en/about-claude/pricing

When a key lists a model that has no price yet, the backend looks it up in the catalog (by exact id, by id without a date suffix such as
`-20250929`, or by Anthropic's display name) and stores it as pricing version 1. The catalog never creates a model. A model it does not
know still runs: tokens are tracked and its cost shows as *price not set* until an admin adds a price in **Model Registry**.

Catalog contents (USD per million tokens, standard tier):

| Provider | Model | Ids | Input | Output | Cached input | Notes |
|---|---|---|---|---|---|---|
| Anthropic | Claude Fable 5.2 | `claude-fable-5-2` | 8 | 40 | 0.2 | (checked 2026-12-06) |
| Anthropic | Claude Opus 5.5 | `claude-opus-5-5` | 4 | 20 | 0.2 | (checked 2026-12-06) |
| Anthropic | Claude Sonnet 5.5 | `claude-sonnet-5-5` | 2 | 10 | 0.1 | (checked 2026-12-06) |
| Anthropic | Claude Haiku 5.5 | `claude-haiku-5-5` | 0.1 | 0.5 | 0.01 | Prompts above 100K input tokens: 0.5 in / 2.5 out (checked 2026-12-06) |
| Anthropic | Claude Mythos 5.2 | `claude-mythos-5-2` | 8 | 40 | 0.2 | (checked 2026-12-06) |
| Anthropic | Claude Fable 5.1 | `claude-fable-5-1` | 10 | 50 | 0.25 | (checked 2026-12-06) |
| Anthropic | Claude Mythos 5.1 | `claude-mythos-5-1` | 10 | 50 | 0.25 | (checked 2026-12-06) |
| Anthropic | Claude Fable 5 | `claude-fable-5` | 10 | 50 | 1 | (checked 2026-12-06) |
| Anthropic | Claude Mythos 5 | `claude-mythos-5` | 10 | 50 | 1 | (checked 2026-12-06) |
| Anthropic | Claude Opus 5 | `claude-opus-5` | 5 | 25 | 0.5 | (checked 2026-12-06) |
| Anthropic | Claude Opus 4.8 | `claude-opus-4-8` | 5 | 25 | 0.5 | (checked 2026-12-06) |
| Anthropic | Claude Opus 4.7 | `claude-opus-4-7` | 5 | 25 | 0.5 | (checked 2026-12-06) |
| Anthropic | Claude Opus 4.6 | `claude-opus-4-6` | 5 | 25 | 0.5 | (checked 2026-12-06) |
| Anthropic | Claude Opus 4.5 | `claude-opus-4-5` | 5 | 25 | 0.5 | (checked 2026-12-06) |
| Anthropic | Claude Opus 4.1 | `claude-opus-4-1` | 15 | 75 | 1.5 | (checked 2026-12-06) |
| Anthropic | Claude Opus 4 | `claude-opus-4` | 15 | 75 | 1.5 | (checked 2026-12-06) |
| Anthropic | Claude Sonnet 5 | `claude-sonnet-5` | 2 | 10 | 0.2 | (checked 2026-12-06) |
| Anthropic | Claude Sonnet 4.6 | `claude-sonnet-4-6` | 3 | 15 | 0.3 | (checked 2026-12-06) |
| Anthropic | Claude Sonnet 4.5 | `claude-sonnet-4-5` | 3 | 15 | 0.3 | (checked 2026-12-06) |
| Anthropic | Claude Sonnet 4 | `claude-sonnet-4` | 3 | 15 | 0.3 | (checked 2026-12-06) |
| Anthropic | Claude Haiku 4.5 | `claude-haiku-4-5` | 1 | 5 | 0.1 | (checked 2026-12-06) |
| OpenAI | `gpt-6.2-astra` |  | 8.0 | 40.0 | 0.4 | (checked 2026-12-06) |
| OpenAI | `gpt-6.2-sol` |  | 2.0 | 10.0 | 0.1 | (checked 2026-12-06) |
| OpenAI | `gpt-6-astra` |  | 10.0 | 50.0 | 1.0 | (checked 2026-12-06) |
| OpenAI | `gpt-6.1-sol` |  | 2.0 | 10.0 | 0.1 | (checked 2026-12-06) |
| OpenAI | `gpt-6-luna` |  | 0.1 | 0.5 | 0.01 | (checked 2026-12-05) |
| OpenAI | `gpt-5-nano` |  | 0.05 | 0.4 | 0.005 | (checked 2026-12-05) |

Prices change. Before a live demo, re-check the pages above and add a new pricing version in **Model Registry** if anything moved. A new
version never changes past runs: each run keeps the rate snapshot it was charged at. To change the catalog itself, edit `catalog.json`;
it only fills in models that have no price yet.

## Cost formula (`CostCalculator`)

```
uncachedInput = inputTokens - cachedInputTokens
cost = uncachedInput × inputRate / 1e6
     + cachedInputTokens × (cachedRate ?? inputRate) / 1e6
     + outputTokens × outputRate / 1e6
```

When `inputTokens` is above `long_context_threshold_tokens` and long rates are set, the long rates replace the input and output rates for the whole request. Reasoning tokens are already counted in output tokens by both providers.

Each cost row records which data it was calculated from (`cost_basis`):
- `PROVIDER_USAGE`: token counts reported by the provider.
- `ESTIMATED_USAGE`: the provider omitted usage, so tokens were estimated at about 4 characters per token. Labelled in the UI.
- `DEMO`: simulated and never billed.

## Not modelled

These pricing modifiers are not modelled, so the estimate can differ from the invoice:
- Batch discounts.
- Data-residency or regional multipliers.
- Priority, flex or fast tiers.
- Prompt-cache *write* premiums.
- Server-side tool fees (web search, code execution).
- Image or audio tokens.

The provider's billing dashboard is authoritative.
