# 07. Caching and cost

Author: Animesh Kumar Dubey

## What it is

Controlling what model calls cost: not making a call twice, counting the tokens you actually
pay for, pacing calls under a provider's rate limit, and refusing a call before it would take
spend over a budget.

- `lc_cost/caching.py`: `InMemoryCache` per model (`cache=`) or process-wide
  (`set_llm_cache`), opting a model out with `cache=False`, a bounded cache with `maxsize`, and a
  context manager that restores the previous global cache.
- `lc_cost/usage.py`: `usage_metadata` on every `AIMessage`, `get_usage_metadata_callback`,
  and `billable`, which separates tokens served from tokens paid for.
- `lc_cost/rate_limit.py`: `InMemoryRateLimiter`, tested on a virtual clock.
- `lc_cost/budget.py`: `CostBudget`, a callback handler with per-model prices that reserves the
  worst case before each call and books the real cost after it.

## Why it matters

Model spend grows with traffic, retries, repair loops and agent steps, and it is easy to lose
track of. Caching removes repeated work, accurate accounting tells you what you are paying for,
client-side rate limiting turns 429 storms into a steady queue, and a hard budget is the guard
that stops a runaway loop before the invoice does.

## How the code works

The models are `RuleChatModel` stand-ins that fill `usage_metadata` and `model_name` the way a
provider does, so LangChain's real cache, usage handler and callbacks run unchanged.

The cache key is the serialized messages (with message ids removed) plus the model's
identifying parameters. A hit returns the stored message with `usage_metadata["total_cost"]`
set to 0 and the original token counts kept.

`virtual_time` swaps the `time` module that `langchain_core.rate_limiters` uses for a fake
clock, so the tests assert the exact timeline (calls at 0.5 s, 1.0 s, 1.5 s for 2 requests per
second) without sleeping. This is a test technique only.

`CostBudget.on_chat_model_start` prices the input plus `max_output_tokens` of output for the
model named in the invocation params, and reserves that amount or raises `BudgetExceeded`.
`on_llm_end` replaces the reservation by the real cost from `usage_metadata` and skips cache
hits. `on_llm_error` gives it back when the provider refused the request (a 4xx `status_code`)
and books it otherwise: after a timeout or a broken stream the provider may have written the reply
and may bill it. An unknown model name fails closed, and a reply without usage costs what was
reserved.

## Gotchas

- `get_usage_metadata_callback` counts cache hits again, so its totals are tokens served, not
  tokens billed. Use `total_cost == 0` to tell hits apart, as `billable` does.
- The usage handler silently ignores messages without `response_metadata["model_name"]`. Zero
  usage is a bug, not good news.
- A callback that raises is only logged unless the handler sets `raise_error = True`. A budget
  without it never stops anything (a named regression test proves it).
- A budget that only compares lets parallel calls through together: eight calls started at once
  all see the full budget. With the reservation, only as many start as it can pay for. It
  holds only if the model has the same output limit, so give the model the same number as
  `max_tokens`.
- Streaming bypasses the cache for any model that really streams.
- The cache is exact match. A timestamp in the system prompt, a changed temperature or a newly
  bound tool is a miss. With temperature above 0, a hit gives every user the same sample.
- `InMemoryCache()` has no size limit by default. Pass `maxsize` in long-running processes.
- The rate limiter's bucket starts empty, so the first call waits `1 / requests_per_second`.
  It limits requests, not tokens, and only inside one process: ten pods at 5 requests per second
  send 50. Cache hits skip the limiter, because the lookup happens first.
- Prices in `PRICES` are made-up examples. Load real prices from configuration, per model and
  per token type.

## How to run

```bash
make run L=07
python -m pytest tests/unit/test_07_caching_and_cost.py
```
