# 04: Testing agents

Author: Animesh Kumar Dubey

## What

An order status agent declared the way production code declares it, with a real
model name, and the toolkit to test it without ever calling that model:
`Agent.override`, `capture_run_messages`, a normalised `transcript()`,
`ALLOW_MODEL_REQUESTS`, `UsageLimits` and `FallbackModel`.

## Why

Agents usually live deep inside an application: a web handler calls a service that
runs the agent. Tests should exercise that real path with the real agent object, and
change only the model. They also need to see what happened when a run fails, and to
compare runs without being broken by timestamps and random ids.

## How the code works

* `order_agent = Agent("anthropic:claude-sonnet-5-5", defer_model_check=True, ...)`:
  the provider is not imported or resolved at import time, so the module imports
  cleanly without the anthropic package or credentials.
* `answer_order_question()` is application code. Tests wrap it in
  `with order_agent.override(model=order_script()):` and it never knows.
* `capture_run_messages()` collects the history of the run inside the block, even if
  the run raises.
* `transcript()` keeps who said what, which tool, which arguments and retry causes,
  and drops timestamps, ids, run ids, usage and repeated instructions.
* `with_fallback(outage_model(), backup)` builds a `FallbackModel`; `outage_model()`
  raises the same `ModelHTTPError(503)` a provider outage raises.

## Gotchas

* **Set `models.ALLOW_MODEL_REQUESTS = False` for the whole test session**
  (`tests/conftest.py`). `TestModel` and `FunctionModel` still work; a real model fails.
* **`override` is a context manager**. Outside the block the production model is
  back, which is what you want, and what bites if you assert after the block.
* **`override(deps=...)` replaces the deps passed by the caller**, handy when
  application code builds deps itself.
* **A failed run's raw history ends with an empty `ModelRequest`**; the transcript
  skips it. The call that exhausted the retries is the last response.
* **`UsageLimits(request_limit=4)` lets four requests (and their tool calls) run**
  and blocks the fifth.
* **`FallbackModel` falls back on `ModelAPIError`** (HTTP errors, rate limits,
  connection errors), not on validation failures. Test both paths.
* Asserting on raw messages ties tests to library internals. Assert on outputs,
  deps side effects and transcripts; keep one golden transcript per behaviour.

## How to run

```bash
make test-unit PYTHON=/path/to/venv/bin/python     # tests/unit/test_testing_agents.py
PYDANTIC_AI_NO_VERSION_CHECK=1 PYTHONPATH=.:04-testing-agents python -m testing_agents
```
