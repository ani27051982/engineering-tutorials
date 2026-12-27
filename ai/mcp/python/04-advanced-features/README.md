# 04 Advanced features: sampling, elicitation, progress, cancellation, logging

Author: Animesh Kumar Dubey

## What

Lesson 01's server plus four tools (`advanced_features/server.py`) and a client that answers for
them (`advanced_features/client.py`):

| Tool | Feature | Direction |
|---|---|---|
| `write_blurb(book_id)` | sampling: the server borrows the **client's** model | server asks client |
| `join_waitlist(book_id)` | elicitation: the server asks the **user** a question mid-call | server asks client |
| `rebuild_index()` | progress notifications and protocol logging | server tells client |
| `export_catalogue(delay_per_book)` | cancellation with guaranteed cleanup | client tells server |

The client side is deterministic and offline: `fake_sampling_callback` is a clearly labelled
stand-in for the host's LLM, and `ScriptedUser` answers forms from a script.

## Why

Sampling lets a server use an LLM without holding an API key or choosing a model: the host keeps
control (and a human can review the request). Elicitation keeps a human in the loop for decisions
the model should not make alone. Progress and cancellation make long tools usable.

## How the code works

* **Resolvers.** In mcp 2.x a tool parameter declared as `Annotated[T, Resolve(fn)]` is filled
  before the body runs. `fn` returns `Sample(...)` or `Elicit(message, Model)`, and the SDK gets the
  answer from the client. The same code works on both protocol eras:
  * 2026-07-28: the call returns `InputRequiredResult` with `input_requests` and an opaque,
    server-sealed `request_state`; the client answers and **retries the same call**.
    `manual_round_trip()` drives this by hand so you can see it.
  * 2025-11-25: the server sends `sampling/createMessage` / `elicitation/create` requests to the
    client while the call is open.
* Elicitation results are a union: `AcceptedElicitation(data=...)`, `DeclinedElicitation`,
  `CancelledElicitation`. The tool `match`es on it. Accepted content is validated against the form
  schema (`WaitlistForm`), so a bad answer is an error, not a half-valid object.
* The resolver only asks when it matters: for an available book it raises `ToolError` and the user
  is never bothered.
* Passing `sampling_callback=` / `elicitation_callback=` to `Client` **is** the capability
  declaration. Without it the server gets a protocol error (`-32021`) instead of silently
  continuing.
* Progress: `ctx.report_progress(i, total, message)`; the client passes `progress_callback=` per
  call. Values must strictly increase.
* Cancellation: leaving `anyio.move_on_after()` (or hitting `read_timeout_seconds`) cancels the
  request and the server's task. Cleanup lives in `finally`, inside
  `anyio.move_on_after(5, shield=True)`, because every `await` in a cancelled task is cancelled too.

## Gotchas

* Do not use `from __future__ import annotations` in a module whose tools use closure resolvers:
  the SDK cannot evaluate the string annotation and raises `InvalidSignature` (regression test
  `test_closure_resolvers_break_under_postponed_annotations`).
* A resolver's request must be identical on every retry round (no timestamps, no random ids): on
  2026-07-28 the answer is matched to the exact question.
* **Sampling and protocol logging are deprecated** by 2026-07-28 (SEP-2577, with roots). They still
  work, but the specification says new implementations should not add them: call a model provider
  from the server instead of sampling, and log to stderr or OpenTelemetry. Elicitation stays.
* Protocol logging (`ctx.info()`) emits `MCPDeprecationWarning`.
  On a modern connection nothing arrives unless the client opts in with `Client(log_level="info")`,
  and lower levels are filtered. On a legacy connection mcp 2.3.0 sent every level, opt-in or not
  (unit test `test_legacy_logging_is_not_filtered_by_level`): filter on the client.
* `ctx.elicit()` and `ctx.session.create_message()` only work on legacy connections. Resolvers
  work on both, which is why this lesson uses them.

## Run

```
PYTHONPATH=01-first-server:04-advanced-features python -m advanced_features.client
```

Tests: `tests/unit/test_04_advanced.py` (every test in both eras), `tests/integration/test_04_advanced.py`
(over real HTTP), golden file `04_advanced_demo.json`.
