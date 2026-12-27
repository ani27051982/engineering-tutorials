# 03: Prompt caching

Author: Animesh Kumar Dubey

## What it is

`prompt_caching.py` builds requests that cache a long contract once and ask many
questions against it, reads the cache fields of each provider's usage block into one
`CacheReport`, and fingerprints the cacheable prefix so a silent cache buster is
caught in a test instead of on the bill.

## Why it matters

Cached input is billed at a fraction of the normal price and cuts time to first
token. A cache that never hits costs *more* than no cache (writes carry a premium),
and nothing errors: you only see it in the usage fields.

## How the code works

* **Anthropic** (opt-in). `anthropic_cached_request` puts `cache_control:
  {"type": "ephemeral"}` on the last system block. Render order is tools, system,
  messages, so that single breakpoint caches tools + instructions + document. The
  question comes after it. `anthropic_conversation_request` adds the top-level
  `cache_control` (automatic caching), which follows the end of a growing chat.
  `validate_breakpoints` rejects what the API would 400 on: more than 4 breakpoints,
  or a `1h` entry after a `5m` one.
* **OpenAI** (automatic for long prompts). `openai_cached_request` keeps the stable
  part first and sets `prompt_cache_key` so requests sharing the prefix land on the
  same cache.
* **Reading usage.** Anthropic reports three disjoint numbers: `input_tokens` (after
  the last breakpoint), `cache_creation_input_tokens`, `cache_read_input_tokens`.
  OpenAI reports `input_tokens` as the **total**, with `cached_tokens` and
  `cache_write_tokens` inside it. `CacheReport` normalises both.

## Gotchas

* **Any byte change before the breakpoint is a full miss**: a timestamp, a request
  id, unsorted JSON in a tool schema, a tool list that varies per request. The
  regression `test_timestamp_in_the_system_prompt_busts_the_cache_prefix` shows it;
  `cacheable_prefix_fingerprint` lets you assert stability in your own tests.
* **Too short does not cache, silently.** Each model has a minimum cacheable prefix
  (hundreds to a few thousand tokens). Below it you get
  `cache_creation_input_tokens: 0` and no error.
* **Do not add OpenAI's numbers up**: `cached_tokens` is already inside
  `input_tokens`.
* **TTL**: the default is 5 minutes and every read refreshes it; `ttl: "1h"` costs
  more per write and only pays off when requests sharing the prefix are more than
  5 minutes apart. Longer TTLs must come before shorter ones.
* `billed_equivalent()` uses the standard 1.25x write / 0.1x read multipliers as
  defaults. Prices differ by model and change, so pass the current numbers: a read on
  `claude-sonnet-5-5` costs 0.05x (pricing page, December 2026), and the demo passes that.

## Run it

```bash
PYTHONPATH=.:03-prompt-caching python -m prompt_caching
python -m pytest tests/unit/test_prompt_caching.py
```
