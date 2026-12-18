# 01. Models and messages

Author: Animesh Kumar Dubey

## What it is

The layer every other lesson sits on: what a chat model takes and returns, and the four ways
to call one (`invoke`, `stream`, `batch`, and the event stream), plus callbacks that observe
every call.

- `lc_models/messages.py`: message types (`SystemMessage`, `HumanMessage`, `AIMessage` with
  `tool_calls`, `ToolMessage`), coercing tuples and dicts into messages, provider-neutral
  `content_blocks`, and trimming a history to a token budget without breaking tool pairs.
- `lc_models/streaming.py`: `stream` and `astream`, merging `AIMessageChunk`s with `+` (text and
  tool call chunks both merge), `astream_events` filtered by run name, what you keep when a
  stream fails half way, and the new typed `stream_events(version="v3")` API.
- `lc_models/batching.py`: `batch` and `abatch` with `max_concurrency`, `batch_as_completed`,
  and `return_exceptions=True`.
- `lc_models/callbacks.py`: a `BaseCallbackHandler` that records starts, tokens, ends, errors,
  tags and metadata.

## Why it matters

Most production incidents with LLM apps are not about the model. They are a history that grew
past the context window, a trimmed history that starts on an orphan `ToolMessage` (providers
reject it with a 400), a batch of 500 calls fired at once into a rate limit, or a stream that
died and left half an answer on screen. All of these live in this layer.

## How the code works

The demo uses `GenericFakeChatModel` and `FakeListChatModel` for scripted replies and the
section's `RuleChatModel` stand-in (see the section README) where the reply must depend on the
input, for example under concurrency, where a script cannot know which call gets which entry.
`RuleChatModel` also records `peak_in_flight`, so the tests can prove `max_concurrency` holds.

`trim_history` wraps `trim_messages` with `strategy="last"`, `include_system=True` and
`start_on="human"`. `tool_pairing_problems` checks that every tool call has a result and every
result has a call, which is how the tests show what goes wrong without `start_on`.

`chain_events` runs a small prompt-model-parser chain through `astream_events(version="v2")` and
keeps only the events you would forward to a UI. Giving the chain a `run_name` lets you filter
on it instead of on class names that change between versions.

## Gotchas

- `trim_messages` decides whether your `token_counter` takes one message or a list by checking
  `annotation is BaseMessage`. With `from __future__ import annotations` the annotation is a
  string, so a per-message counter gets called with a list and fails. Write list counters.
- Without `start_on="human"` a trimmed window can begin with a `ToolMessage` whose `AIMessage`
  was cut off. The demo prints exactly that problem.
- `batch` returns results in input order even though calls finish in any order. Use
  `batch_as_completed` to show results as they arrive.
- One bad input makes `batch` raise and throws away every other result you already paid for.
  `return_exceptions=True` returns the exception in that slot instead.
- `FakeListChatModel` overrides `batch` to run sequentially and cycles its responses forever.
  It cannot test concurrency, and it will not tell you that your code made an extra call.
- Callback handlers swallow their own exceptions (logged as a warning) unless the handler sets
  `raise_error = True`. Lesson 07 relies on this for its cost budget.
- Callback `metadata` also carries LangChain's own `ls_*` and `lc_*` keys; filter them before
  asserting on it.
- `stream_events(version="v3")` is marked beta in langchain-core 1.9. The lesson shows it, the
  rest of the section uses `astream_events(version="v2")`.

## How to run

```bash
make run L=01                 # or: python -m lc_models.demo with PYTHONPATH set as in the Makefile
python -m pytest tests/unit/test_01_models_and_messages.py
```
