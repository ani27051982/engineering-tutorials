# 02: Tools with RunContext, dependency injection and ModelRetry

Author: Animesh Kumar Dubey

## What

A helpdesk agent with three tools (`find_customer`, `list_invoices`,
`issue_refund`) over an injected `HelpdeskDeps` object, dynamic instructions built
from the deps, and bounded retries.

## Why

Tools are where an agent touches real systems, so they need what any service code
needs: injected dependencies (no globals), input validation, clear errors, limits.
Pydantic AI gives each one a framework feature:

| Need | Feature |
|---|---|
| Per-run state and clients | `deps_type=` on the agent, `deps=` on the run, `ctx.deps` in tools |
| Tell the model it got it wrong | `raise ModelRetry("message for the model")` |
| Validate arguments | type hints; a `ValidationError` becomes a retry automatically |
| Stop a model that never learns | `retries=` per agent or per tool, then `ToolRetriesExceeded` |
| Stop a runaway run | `UsageLimits(request_limit=...)`, then `UsageLimitExceeded` |

## How the code works

* `build_helpdesk_agent` registers the tools with `@agent.tool` (they receive
  `RunContext[HelpdeskDeps]`); the `ctx` parameter is hidden from the model's schema.
  Docstrings become tool descriptions.
* `@agent.instructions` adds the refund limit from `ctx.deps` on every request.
* `issue_refund` checks that the invoice exists and is paid, then compares the new refund
  plus the earlier ones with the invoice amount and with the auto refund limit. It writes
  to `ctx.deps.refunds` only when everything passes.
* `happy_path_script()` is a labelled stand-in model: a typo in the email first (to
  show a `ModelRetry`), then the calls a competent model would make, then the output.
  `stubborn_script()` repeats an impossible refund to hit the retry budget.

## Gotchas

* **A tool retry is a `ToolReturnPart` with `outcome="retried"`** in 2.x, with
  `retry.cause` set to `model_retry` or `validation_error`. It is not a
  `RetryPromptPart`.
* **Budgets nest**: the agent has `retries=2`, `issue_refund` has `retries=1`; the
  per-tool value wins (see `retry.max_retries` in the tests).
* **Use `Decimal` for money**. Its JSON schema is `number or string`; ask models for
  strings to avoid float rounding (`"29.00"`, not `29.0`).
* **Tool calls of one reply run at the same time** (sync tools in threads). A tool that
  checks and then writes needs `sequential=True`, or two refunds of the same invoice both
  see "0 already refunded". With a real database, put the check in the transaction too:
  another run can refund the same invoice at the same moment.
* **`usage.tool_calls` counts successful calls only**; the retried call is not in it.
* **`TestModel` calls every tool with generated arguments**, which makes it a cheap
  fuzz test: a tool that crashes instead of raising `ModelRetry` shows up at once.
* **Never `run_sync` another agent inside a tool**. It raises `UserError` (deadlock
  guard). Make the tool `async` and `await other.run(..., usage=ctx.usage)` so the
  usage limits cover both agents (see the integration test).

## How to run

```bash
make test-unit PYTHON=/path/to/venv/bin/python     # tests/unit/test_tools_deps.py
PYDANTIC_AI_NO_VERSION_CHECK=1 PYTHONPATH=.:02-tools-and-dependencies python -m tools_deps
```
