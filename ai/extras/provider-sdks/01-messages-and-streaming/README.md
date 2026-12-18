# 01: Messages and streaming

Author: Animesh Kumar Dubey

## What it is

One request and one stream with each official SDK: Anthropic `messages.create` and
the `messages.stream` helper, OpenAI `responses.create` with and without
`stream=True`. `messages_streaming.py` returns a provider-neutral `Reply` and a
`StreamTrace` (event types in order, text deltas, final reply).

## Why it matters

Streaming is how users see a fast answer, and it is where most production bugs
are: half-finished answers shown as finished, usage double counted, errors that
arrive after a 200 status.

## How the code works

* `anthropic_ask` sends `system` + one user message and joins the `text` blocks of
  `message.content` (content is a list of typed blocks, not a string).
* `anthropic_stream` iterates `client.messages.stream(...)`. You get the raw SSE
  events (`message_start`, `content_block_start`, `content_block_delta`,
  `content_block_stop`, `message_delta`, `message_stop`) plus derived `text` events,
  and `get_final_message()` returns the accumulated `Message`.
* `openai_ask` uses the Responses API with `store=False`; `output_text` joins all
  output text parts.
* `openai_stream` iterates raw events; text arrives in `response.output_text.delta`
  and the authoritative object, with usage, in `response.completed`.

## Gotchas

* **Anthropic `message_delta.usage` is cumulative.** `message_start` says
  `output_tokens: 1`, `message_delta` says 12: the answer is 12, not 13. The SDK
  helper overwrites rather than adds (regression test pins it).
* **Errors can arrive after `200 OK`.** A mid-stream `event: error` (for example
  `overloaded_error`) raises a plain `APIStatusError` with `status_code == 200`, not
  `OverloadedError`, and the SDK does **not** retry it: the user may already have
  seen partial text. Decide in the application whether to restart or show a
  partial answer.
* **No `response.completed`, no answer.** If an OpenAI stream ends without it, the
  deltas are not a finished answer (`openai_stream` raises).
* **`ping` events** are keep-alives; the Anthropic SDK drops them before you see
  them.
* **No `temperature` on current Anthropic models.** The SDK pins API version
  `2026-10-21`, which rejects `temperature`, `top_p` and `top_k`.
* `store=False` on OpenAI means nothing is kept server-side: you own the history
  (and `previous_response_id` will not work).

## Run it

```bash
PYTHONPATH=.:01-messages-and-streaming python -m messages_streaming
python -m pytest tests/unit/test_messages_streaming.py
```
