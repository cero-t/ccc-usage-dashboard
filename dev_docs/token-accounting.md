# Token And Credit Accounting

This document captures the Java app's token and credit accounting model.

## Primary Signal

Codex emits token-bearing OTLP log records on completion events:

```text
attributes.event.name = codex.sse_event
attributes.event.kind = response.completed
attributes.input_token_count
attributes.cached_token_count
attributes.output_token_count
attributes.reasoning_token_count
attributes.tool_token_count
attributes.conversation.id
attributes.model
attributes.originator
resource_attributes.host.name
```

The Java receiver stores OTLP log records raw after the receive-time drop filter;
`AnnotateJob` only keeps records with token counts or `error.message` in
`annotated_events`.

See [`codex-data-model.md`](codex-data-model.md) for the observed OTLP and
Codex SQLite fields, including which IDs are not present on completion rows.

Claude Code emits token-bearing OTLP log records as `api_request` events. The
dashboard stores them in the same `annotated_events` table with
`source_tool = 'claude'`:

```text
body = api_request
resource_attributes.service.name = claude-code / claude-code-desktop
attributes.request_id
attributes.session.id
attributes.model
attributes.input_tokens
attributes.cache_creation_tokens
attributes.cache_creation_1h_tokens
attributes.cache_read_tokens
attributes.output_tokens
attributes.cost_usd
attributes.prompt.id
attributes.query_source
attributes.agent.name
```

These fields follow the
[Claude Code Monitoring API request event](https://code.claude.com/docs/en/monitoring-usage).

Claude `request_id` is used for dedupe. `session.id` is stored as `thread_id`.
`cache_creation_tokens + cache_read_tokens` is stored in
`cached_input_token_count` for display and conversation totals. Claude
`reported_cost_usd` preserves the log-provided value when present. The dashboard
calculates and stores Claude `cost_usd` plus per-type USD columns at annotation
time. `total_credits` remains null for Claude rows because Codex credits are a
separate unit.

Claude cache writes are priced by cache lifetime: 1.25x the base input rate for
a five-minute write and 2x for a one-hour write. Claude Code v2.1.300 and later
reports `cache_creation_5m_tokens` and `cache_creation_1h_tokens` on the
`api_request` event. The one-hour tokens bill at the one-hour rate and the rest
of `cache_creation_tokens` at the five-minute rate. Both attributes are `0` when
the API response does not report a split, and older Claude Code versions omit
them, so anything not reported as a one-hour write is priced as a five-minute
write. Cost components are:

```text
cache_creation_1h       = min(cache_creation_1h_tokens, cache_creation_tokens)
cache_creation_5m       = cache_creation_tokens - cache_creation_1h

input_cost_usd          = input_tokens      * base_input_rate     / 1_000_000
cache_creation_cost_usd = cache_creation_5m * 5m_cache_write_rate / 1_000_000
                        + cache_creation_1h * 1h_cache_write_rate / 1_000_000
cache_read_cost_usd     = cache_read_tokens * cache_hit_rate      / 1_000_000
output_cost_usd         = output_tokens     * output_rate         / 1_000_000
cost_usd                = sum(component costs)
```

Claude Code requests the one-hour lifetime for the main conversation on a Claude
subscription within plan usage, and wherever `promptCacheTtl` is set to `1h`;
other requests default to five minutes. Rows annotated before the dashboard read
`cache_creation_1h_tokens` keep their five-minute estimate.

The live table is `credit/ClaudeRateCard.java`.

As of 2026-12-21:

| model | input | 5m cache write | 1h cache write | cache read | output |
|---|---:|---:|---:|---:|---:|
| claude-fable-5.2 / claude-mythos-5.2 | $8 | $10 | $16 | $0.20 | $40 |
| claude-fable-5.1 / claude-mythos-5.1 | $10 | $12.50 | $20 | $0.25 | $50 |
| claude-fable-5 / claude-mythos-5 | $10 | $12.50 | $20 | $1 | $50 |
| claude-opus-5.6 / claude-opus-5.5 | $4 | $5 | $8 | $0.20 | $20 |
| claude-opus-5 | $5 | $6.25 | $10 | $0.50 | $25 |
| claude-opus-4.5 through 4.8 | $5 | $6.25 | $10 | $0.50 | $25 |
| claude-opus-4 / 4.1 (legacy) | $15 | $18.75 | $30 | $1.50 | $75 |
| claude-sonnet-5.6 / claude-sonnet-5.5 | $2 | $2.50 | $4 | $0.10 | $10 |
| claude-sonnet-5 | $2 | $2.50 | $4 | $0.20 | $10 |
| claude-sonnet-4 through 4.6 | $3 | $3.75 | $6 | $0.30 | $15 |
| claude-haiku-5.5 (prompt up to 100,000 tokens) | $0.10 | $0.125 | $0.20 | $0.01 | $0.50 |
| claude-haiku-5.5 (prompt over 100,000 tokens) | $0.50 | $0.625 | $1 | $0.05 | $2.50 |
| claude-haiku-4.5 | $1 | $1.25 | $2 | $0.10 | $5 |
| claude-haiku-3.5 (legacy) | $0.80 | $1 | $1.60 | $0.08 | $4 |

Claude Fable 5.2, Claude Mythos 5.2, Claude Fable 5.1, and Claude Mythos 5.1
price cache reads at 0.025x the base input rate, and Claude Opus 5.6, Claude
Opus 5.5, Claude Sonnet 5.6, and Claude Sonnet 5.5 at 0.05x; every other model
uses the standard 0.1x multiplier.

Claude Haiku 3.5 no longer appears on the official pricing page. Its last
published rates stay in `ClaudeRateCard` so historical rows keep their
estimates.

Claude Haiku 5.5 is priced by prompt length. A request's prompt length is the
sum of its `input_tokens`, `cache_creation_tokens`, and `cache_read_tokens`; a
request whose prompt exceeds 100,000 tokens pays the higher row for every token
category, and each request is priced on its own. `ClaudeRateCard` selects the
row from those three counts at annotation time. Claude Code's `haiku` alias
resolves to Haiku 5.5 on the Anthropic API, so background requests such as
session titles commonly land on these rows.

Claude Sonnet 5's launch pricing ($2 / $10) was announced as introductory
through 2026-08-31, but Anthropic made it the standard price. The planned
2026-09-01 increase to $3 / $15 did not occur.

Rate changes must be applied promptly because annotation stores the
calculated USD cost rather than recalculating it at query time.

Source of truth:

```text
https://platform.claude.com/docs/en/about-claude/pricing
```

The Fable 5.2 / Mythos 5.2 and Fable 5.1 / Mythos 5.1 checks run before the
generic `fable-5` / `mythos-5` match, so IDs such as `claude-fable-5-2`,
`claude-fable-5.1`, or `claude-fable-5-1-*` pick up their own rates while
`claude-fable-5` keeps the Fable 5 rates. A future minor version with different
pricing still requires a rate-card update: until then it falls through to the
generic match and is estimated at the Fable 5 rates.
The same ordering applies to Claude Opus 5.6 / 5.5 and Claude Sonnet 5.6 / 5.5:
the `opus-5-6` / `opus-5-5` and `sonnet-5-6` / `sonnet-5-5` checks (and their
dotted spellings) run before the generic `opus-5` and `sonnet-5` matches, so the
5.6 and 5.5 models get their own rates while `claude-opus-5` and
`claude-sonnet-5` keep theirs.

### Claude Fast Mode

Claude Code sets `speed = "fast"` on the `api_request` event when the request
used fast mode, and omits it otherwise. `AnnotateJob` passes that value to
`ClaudeRateCard`, which bills fast requests at 2x the standard rate on every
token category. Prompt caching multipliers stack on top of fast mode pricing,
so cache writes and cache reads double as well:

| model | input | 5m cache write | 1h cache write | cache read | output |
|---|---:|---:|---:|---:|---:|
| claude-fable-5.2 / claude-mythos-5.2 (fast) | $16 | $20 | $32 | $0.40 | $80 |
| claude-opus-5.6 / claude-opus-5.5 (fast) | $8 | $10 | $16 | $0.40 | $40 |
| claude-opus-5 (fast) | $10 | $12.50 | $20 | $1 | $50 |
| claude-opus-4.8 (fast, until 2026-11-30) | $10 | $12.50 | $20 | $1 | $50 |

Only Claude Fable 5.2, Claude Mythos 5.2, Claude Opus 5.6, Claude Opus 5.5, and
Claude Opus 5 support fast mode. Claude Opus 5.6 has it on Claude Models on
Google Cloud only: on the Anthropic API, including subscription plans, Claude
Code runs Opus 5.6 at standard speed even while `/fast` shows ON, so a
`speed = "fast"` row for Opus 5.6 is expected only from Google Cloud.
`ClaudeRateCard` applies the 2x rate to any Opus 5.6 row that reports it.

Fast mode on Claude Opus 4.8 was removed on 2026-11-30 and the API now rejects
such requests; `ClaudeRateCard` still applies the multiplier to Opus 4.8 so
requests made before that date keep their rate.
Other models keep standard rates even when `speed = "fast"`: Claude Opus 4.6
runs such requests at standard speed and bills them at standard rates, and
Claude Opus 4.7 rejects them. The raw `speed` value is also stored in
`service_tier` for Claude rows.

Source of truth:

```text
https://platform.claude.com/docs/en/build-with-claude/fast-mode
```

## Credit Formula

`input_token_count` is the full input count. Cached input is a subset of it.

```text
uncached_input = max(0, input_token_count - cached_token_count)

input_credits  = uncached_input     * input_rate  / 1_000_000
cached_credits = cached_token_count * cached_rate / 1_000_000
output_credits = output_token_count * output_rate / 1_000_000
total_credits  = input_credits + cached_credits + output_credits
cost_usd       = total_credits * 0.04
```

`reasoning_token_count` is recorded by Codex but is not billed separately here;
it is a subset of output tokens.

Codex USD cost is an estimate derived from credits at 1000 credits = $40.
Existing Codex rows are backfilled into `cost_usd` during schema initialization
when `total_credits` is present and `cost_usd` is still null.

## Dashboard Token Mode

Dashboard panels that expose a `Cost / Tokens` toggle use token mode as the sum
of the additive token categories shown in the by-type chart:

```text
Codex tokens  = uncached_input + cached_input + output
Claude tokens = input_tokens + cache_creation_tokens + cache_read_tokens + output_tokens
```

Token-mode model, trigger, model x trigger, and trigger-over-time endpoints all
use the same source-specific token expression. Cost mode uses the stored
`cost_usd` and per-type USD component columns instead.

## Rate Card

The live table is `credit/RateCard.java`.

As of 2026-12-21, in credits per 1M tokens at the Standard rate:

| model | input | cached input | output |
|---|---:|---:|---:|
| gpt-6.3-astra | 200 | 10 | 1000 |
| gpt-6.2-astra | 200 | 10 | 1000 |
| gpt-6-astra | 250 | 25 | 1250 |
| gpt-6.2-sol | 50 | 2.5 | 250 |
| gpt-6.1-sol | 50 | 2.5 | 250 |
| gpt-6.1-terra | 25 | 1.25 | 125 |
| gpt-6-sol | 50 | 5 | 250 |
| gpt-6-luna | 2.5 | 0.25 | 12.5 |
| gpt-5.6 / gpt-5.6-sol | 125 | 12.5 | 750 |
| gpt-5.6-terra | 50 | 5 | 300 |
| gpt-5.6-luna | 5 | 0.5 | 30 |
| gpt-5.5 (historical) | 125 | 12.5 | 750 |
| gpt-5.4 (historical) | 62.5 | 6.25 | 375 |
| gpt-5.4-mini (historical) | 18.75 | 1.875 | 113 |
| gpt-5.3-codex-spark | research preview | research preview | research preview |
| gpt-5.3-codex (historical) | 43.75 | 4.375 | 350 |
| gpt-5.2 (historical) | 43.75 | 4.375 | 350 |
| gpt-image-2 (image tokens) | 200 | 50 | 750 |
| gpt-image-2 (text tokens) | 125 | 31.25 | 250 |

Unknown models fall back to `gpt-6-sol` / GPT-6 Sol rates.

GPT-5.4, GPT-5.4 mini, and GPT-5.5 no longer appear on the official rate card;
GPT-5.4 and GPT-5.4 mini retired from Codex with ChatGPT sign-in on 2026-08-31,
and GPT-5.5 on 2026-10-14. Their last published rates stay in `RateCard` so
historical rows keep their estimates.

GPT-5.6 Sol's promotional pricing (100 / 10 / 500) ran at least through
2026-11-21 and has ended, so the rate is back to 125 / 12.5 / 750. OpenAI does
not publish the exact end date; rows annotated before `RateCard` was updated
keep the promotional estimate. Codex removed GPT-5.6 Sol and GPT-5.6 Terra from
the model picker for most users on 2026-12-02 and switches affected threads to
another model from 2026-12-23.

Codex OTLP completion events expose aggregate input, cached-input, and output
token counts, but not the image/text token details needed to apply both
GPT-Image-2 rows exactly. `RateCard` therefore recognizes `gpt-image-2`, the
`gpt-image-2.0` name tracked by issue #2, and the
`gpt-image-2-2026-04-21` snapshot, and applies the image-token row to all three
aggregate counts. This prevents the unrelated unknown-model fallback and makes
mixed input an upper-bound estimate: text input may be overestimated until
Codex exports the modality split.

GPT-5.3-Codex-Spark has its own research-preview usage limits and OpenAI does
not publish a per-token credit rate. `RateCard` therefore maps it to zero
credits instead of incorrectly applying the unknown-model fallback. This is a
dashboard representation of an unavailable numeric rate, not a claim that
OpenAI publishes a zero-credit price.

Source of truth:

```text
https://learn.chatgpt.com/docs/pricing#what-are-tokens-and-credits
```

## Codex Fast / Priority Tier

Claude fast mode is covered in [Claude Fast Mode](#claude-fast-mode). This
section is about Codex only.

Codex OTLP does not export the service tier. `logs_2.sqlite` request/handler
frames can carry values such as:

```text
service_tier: Some("priority")
service_tier: Some(Some("priority"))
```

The Java app does not estimate `service_tier` for annotated rows. `AnnotateJob`
stores `service_tier = NULL` and computes credits at the standard rate, and
`RateCard` carries no Fast multiplier. OpenAI's pricing docs specify these
multipliers on the Standard rate, by model and billing type:

| speed mode | models | included subscription usage | purchased credits / Enterprise pay-as-you-go |
|---|---|---:|---:|
| Fast | GPT-6.3 Astra, GPT-6.2 Astra, GPT-6.2 Sol | 2× | 2× |
| Fast | GPT-6.1 Sol, GPT-6.1 Terra, GPT-6 Astra, GPT-6 Sol, GPT-6 Luna | 2.5× | 2× |
| Ultrafast | GPT-6.2 Astra, GPT-6.2 Sol | 6× | 3× through 2027-02-28, then 6× |
| Ultrafast | GPT-6 Astra, GPT-6.1 Sol | 8× | 6× |

GPT-6.3 Astra has no Ultrafast row. On ChatGPT Business, Fast uses the Standard
rate through 2026-12-31.

GPT-6 estimates here still use only the Standard rate. A future implementation
would apply the multiplier for the turn's speed mode and billing type once a
reliable per-turn tier source exists.

Important precision boundary: reliable service-tier values are turn-level
request-config signals in `logs_2`, while token-bearing OTLP completion rows do
not carry `turn_id` or `submission_id`. A broad thread/time join has low
coverage, and the latest tier seen in a thread can be wrong for mixed-tier
threads. Prefer the confidence model in
[`codex-data-model.md`](codex-data-model.md) before using tier for a Fast
surcharge. Until that is implemented, keep Fast surcharge out of credit totals.

Source of truth:

```text
https://learn.chatgpt.com/docs/pricing#what-are-tokens-and-credits
```

## Trigger Classification

Each annotated row gets a `trigger`:

- `user`: direct user request. For Codex this means `conversation.id` exists in
  `state_5.threads`; for Claude this is the non-agent default.
- `user_driven_agent`: Claude Code helper work tied to a user action, such as
  `generate_session_title`, or an agent `api_request` whose `prompt.id` has a
  matching `user_prompt` raw event.
- `agent`: Claude Code agent work without a matching `user_prompt` for the same
  `prompt.id`.
- `ambient`: Codex turn is not a known user thread, and `logs_2` contains
  ambient suggestion signatures.
- `memory`: Codex turn is not a known user thread, and `logs_2` contains memory
  signatures.
- `background`: no Codex thread id, no local match, or lookup unavailable.

Current signatures:

```text
ambient suggestions
"suggestions":[
\"suggestions\":

/memories/
MEMORY.md
memory_summary.md
```

This classification is best-effort because Codex local DB schemas are private
implementation details.

Compared with service-tier attribution, trigger classification has a stronger
shape: `user` is a direct `conversation.id` to `state_5.threads.id` join, while
`ambient` and `memory` are thread-level signatures. Service tier is per turn and
is not exported on the completion row, so it generally has lower recall than
trigger classification.

## Usage Percent

Usage percent is not stored in Codex SQLite. The usage job polls:

```text
codex app-server --listen stdio://
account/rateLimits/read
```

and appends returned windows to `usage_samples`. Window meaning comes from the
returned duration (for example 300 minutes or 10,080 minutes), not from whether
Codex placed the value in its primary or secondary slot.

Usage percent is account-wide and sampled at poll time. It is useful for local
correlation, not a replacement for official billing/accounting.

## Error Rows

Rows with `error.message` are stored in `annotated_events` even when they have no
token counts. They appear in the dashboard's Recent errors table. They are not
included in credit totals because `total_credits` is null.
