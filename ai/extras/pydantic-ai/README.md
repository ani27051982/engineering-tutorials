# Pydantic AI: typed agents, tested offline

[![coverage](https://img.shields.io/endpoint?url=https://raw.githubusercontent.com/ani27051982/engineering-tutorials/badges/ai--extras-pydantic-ai.json)](https://github.com/ani27051982/engineering-tutorials/actions/workflows/ai.yml)

Author: Animesh Kumar Dubey

Pydantic AI is an agent framework built around one idea: the result of an agent
run is a validated Python object, not a string you hope to parse. These four
lessons build a small helpdesk (ticket triage, billing tools, refund decisions,
order status) and spend as much time on **testing** agents as on writing them,
because an agent you cannot test is an agent you cannot change.

Every test and every demo runs **offline**. The models are pydantic-ai's own
`TestModel` and `FunctionModel`, plus thin, clearly labelled stand-ins built on
`FunctionModel` in `fakes.py` (a scripted model and a chunked streaming model).
`tests/conftest.py` sets `models.ALLOW_MODEL_REQUESTS = False` and blocks sockets,
so a real model can never be reached by accident.

## Lessons

| Lesson | What it teaches | Tests |
|---|---|---|
| [01-typed-agents](01-typed-agents/README.md) | `Agent`, `output_type` as a contract, what the model is shown (output tool and schema), `TestModel` for plumbing, `FunctionModel` for behaviour, retries on invalid output | `unit/test_typed_agents.py`, `regression/test_golden.py` |
| [02-tools-and-dependencies](02-tools-and-dependencies/README.md) | Tools with `RunContext`, typed deps injected per run, dynamic instructions, `ModelRetry`, argument validation retries, per-tool and per-agent retry budgets, `UsageLimits` | `unit/test_tools_deps.py`, `integration/...`, `regression/...` |
| [03-structured-output-and-validation](03-structured-output-and-validation/README.md) | Output validators with deps, union outputs as named output tools, tool vs native vs prompted output modes, streaming structured output and partial validation | `unit/test_structured_output.py`, `integration/...`, `regression/...` |
| [04-testing-agents](04-testing-agents/README.md) | `Agent.override`, `capture_run_messages`, normalised transcripts, `ALLOW_MODEL_REQUESTS`, `FallbackModel` with a simulated outage, `UsageLimits` against a looping model | `unit/test_testing_agents.py`, `integration/...`, `regression/...` |

Shared code: `offline.py` (switches off the banner and the version check),
`fakes.py` (model stand-ins), `helpdesk.py` (plain domain data and the deps class).

## Versions

| Package | Version | Why |
|---|---|---|
| pydantic-ai-slim | 2.82.0 | latest 2.x on PyPI; the slim package has no provider SDKs, which is all an offline suite needs |
| pydantic-graph | 2.82.0 (pulled in) | the run loop pydantic-ai is built on |
| pydantic | 2.14.4 (pulled in) | validation |
| pytest | 9.2.0 | test runner (async tests use `asyncio.run`, no plugin) |
| Python | 3.12 (CI) and 3.13 | |

Lesson 04 builds its production agent as `Agent("anthropic:claude-sonnet-5-5",
defer_model_check=True)`. The id is taken from the anthropic SDK's `ModelParam`
literal; nothing resolves or imports the provider until a run needs it, and tests
always override it.

## Gotchas that apply to every lesson

* **The import makes network calls unless told not to.** pydantic-ai 2.x prints a
  banner on the first run and checks `info.pydantic.dev` for new releases.
  `PYDANTIC_AI_NO_BANNER=1` and `PYDANTIC_AI_NO_VERSION_CHECK=1` switch both off;
  `offline.py` sets them and the Makefile exports them.
* **Tool retries are tool returns.** In 2.x a `ModelRetry` (or an argument
  validation error) comes back as `ToolReturnPart(outcome="retried")` with a
  `RetryInfo`, not as a `RetryPromptPart`. Old assertions find nothing.
* **`result.usage` is a property** in 2.x, not a method.
* **Message history is full of volatile fields** (timestamps, run ids,
  `FunctionModel` tool call ids). Compare normalised transcripts (lesson 04).

## How to run

```bash
python3 -m venv /home/claude/venvs/extras-pydantic-ai   # any path works
/home/claude/venvs/extras-pydantic-ai/bin/pip install -r requirements.txt
make test PYTHON=/home/claude/venvs/extras-pydantic-ai/bin/python
make run-all PYTHON=/home/claude/venvs/extras-pydantic-ai/bin/python
```

One lesson by hand: `PYDANTIC_AI_NO_VERSION_CHECK=1 PYTHONPATH=.:01-typed-agents python -m typed_agents`.
Golden files: `GOLDEN_UPDATE=1 make test-regression`, then review the diff.

## Using a real provider

Install the provider extra (`pip install "pydantic-ai-slim[anthropic]==2.82.0"`),
set credentials (`ANTHROPIC_API_KEY`), and pass a model string such as
`"anthropic:claude-sonnet-5-5"` to the agent factories, or run the lesson 04 agent
without an override. No test needs this.
