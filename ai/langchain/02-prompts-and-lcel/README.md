# 02. Prompts and LCEL

Author: Animesh Kumar Dubey

## What it is

Prompt templates and the LangChain Expression Language (LCEL): composing prompts, models and
parsers with `|`, running branches in parallel, routing, and making a chain survive a flaky
provider.

- `lc_lcel/prompts.py`: a support prompt with a `MessagesPlaceholder` for history and a
  `partial` for the company name, f-string vs mustache templates for prompts that contain JSON,
  and few-shot examples as message pairs.
- `lc_lcel/lcel.py`: a triage chain built from `RunnablePassthrough.assign` and a dict literal
  (an implicit `RunnableParallel`), routing by returning a runnable from a `RunnableLambda`, the
  same routing with `RunnableBranch`, `with_retry`, `with_fallbacks`,
  `configurable_alternatives`, and reading `RunnableConfig` metadata inside a step.
- `lc_lcel/fakes.py`: responders for the classifier, summarizer and writer, and a `Flaky`
  wrapper that fails a set number of times with a transient or permanent error.

## Why it matters

LCEL is what makes a chain streamable, batchable, traceable and async without extra code. The
production questions are about failure: which errors to retry, how often, what the backup is,
and how per-request context (tenant, user, feature flag) reaches a step five levels deep
without threading arguments by hand.

## How the code works

`triage_chain` normalizes the ticket, then classifies and summarizes it in parallel: two model
calls in the latency of one. `reply_chain` adds a reply with a prompt chosen by the category.
`route_by_category` is a plain function that returns the prompt to run next; LangChain invokes
whatever runnable a `RunnableLambda` returns, and it still appears as a child run in traces.

`with_retries` retries only `TransientError` (think 429 or 503), with jittered exponential
backoff in production and none in tests. `with_backup` retries the primary and then falls back.
`tenant_greeting` reads `config["metadata"]["tenant"]`, set once at the top of the call.
`switchable_model` lets a request pick the model with
`config={"configurable": {"llm": "backup"}}`.

## Gotchas

- `with_retry` retries every `Exception` by default, three attempts in all. A bad request is
  sent three times for nothing, and a reply that fails validation is paid for three times. Always pass `retry_if_exception_type`.
- Order matters: `primary.with_retry().with_fallbacks([backup])` tries the primary N times then
  the backup; `primary.with_fallbacks([backup]).with_retry()` runs primary and backup on every
  retry. The demo shows three attempts for a transient error and one for a permanent error.
- f-string templates treat every `{` as a variable, so JSON examples need doubled braces.
  Mustache templates use `{{var}}`, so JSON can be pasted as is. Mixing them up gives a
  `KeyError` for a variable you never meant to declare.
- A missing template variable raises `KeyError` at invoke time, not at build time. The demo
  prints the message so you know what it looks like in a log.
- `RunnableBranch` checks conditions one by one. For many routes, a routing function with a
  dict lookup is simpler and faster.
- Branches of a `RunnableParallel` run on a thread pool, so their callbacks can arrive in any
  order. Lesson 08 sorts siblings before comparing traces.

## How to run

```bash
make run L=02
python -m pytest tests/unit/test_02_prompts_and_lcel.py
```
