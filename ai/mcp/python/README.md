# Model Context Protocol in Python

[![coverage](https://img.shields.io/endpoint?url=https://raw.githubusercontent.com/ani27051982/engineering-tutorials/badges/ai--mcp-python.json)](https://github.com/ani27051982/engineering-tutorials/actions/workflows/ai.yml)

Author: Animesh Kumar Dubey

Six lessons on MCP with the official Python SDK (`mcp` 2.x), built around one small domain: a
**library catalogue** server. Books have `id`, `title`, `author`, `year` and `available`; the
server offers the tools `search_books` and `reserve_book`, the resource
`catalogue://books/{id}` and the prompt `summarise_book`. The Java and TypeScript folders next to
this one teach the same lessons with the same names.

Everything runs offline: no API keys, no model provider. Where a model is needed (sampling in
lesson 04, the agent in lesson 06) a deterministic stand-in is used and labelled as such.

## Lessons

| Lesson | What it teaches | Tests |
|---|---|---|
| [01-first-server](01-first-server/README.md) | `MCPServer`: tools with input and output schemas, static and templated resources, prompts, the three error channels | unit 20, regression 2 golden |
| [02-client](02-client/README.md) | `mcp.Client`: discovery, pagination, calling tools, reading resources, prompts, handling tool, validation and protocol errors | unit 6, regression 1 golden |
| [03-transports](03-transports/README.md) | stdio subprocess and Streamable HTTP (uvicorn on a free port); 2026-07-28 sessionless vs 2025-11-25 sessions; stateless mode; raw wire | unit 4, integration 7, regression 1 golden |
| [04-advanced-features](04-advanced-features/README.md) | sampling and elicitation via resolvers (both protocol eras), progress, cancellation with cleanup, logging | unit 33, integration 3, regression 1 golden |
| [05-security](05-security/README.md) | bearer auth with a fake token verifier, protected resource metadata, audience checks, per-tool scopes, input validation, tool poisoning and rug pulls | unit 40, integration 5, regression 2 golden |
| [06-mcp-with-agent](06-mcp-with-agent/README.md) | LangGraph agent with a scripted tool-calling model, tools loaded through langchain-mcp-adapters, sessions per call vs persistent | unit 7, integration 7, regression 1 golden |

Plus 16 named bug regressions in `tests/regression/test_bugs.py`. Totals: unit 110,
integration 22, regression 24.

## Versions

| Package | Main environment | Agent environment (lesson 06 only) |
|---|---|---|
| mcp | 2.3.0 | 1.30.0 |
| langchain-mcp-adapters | not installed | 0.3.2 |
| langgraph | 1.3.4 | 1.3.4 |
| langchain-core | 1.9.5 | 1.9.5 |
| pydantic | 2.14.4 | 2.14.4 |
| httpx2 / uvicorn / starlette | 2.18.1 / 0.58.0 / 1.10.0 | (from mcp) |
| anyio | 4.16.0 | 4.16.0 |
| pytest | 9.2.0 | not needed |
| Python | 3.12 and 3.13 | 3.12 and 3.13 |

**Why two environments.** `langchain-mcp-adapters` 0.3.2 (newest release) requires `mcp<2`, while
lessons 01 to 05 teach the 2.x API, which renamed `FastMCP` to `MCPServer`, moved the types to
`mcp_types` and added the 2026-07-28 protocol. Lesson 06 therefore runs its agent as a subprocess
with mcp 1.x, which talks to the mcp 2.x server over stdio or HTTP using the 2025-11-25 protocol.
Version negotiation makes this work, and the integration tests prove it.

## Layout

Each lesson folder holds one importable package (`first_server`, `client_basics`, `transports`,
`advanced_features`, `mcp_security`, `mcp_agent`) and a README. `pytest.ini` puts every lesson
folder on `sys.path`; `make run-all` sets `PYTHONPATH` the same way. Tests live in `tests/` and
are selected by marker (`unit`, `integration`, `regression`), never by folder.

* unit: one lesson, in memory, with the SDK's `Client(server)` pairing (no sockets, no processes).
  Most lesson 01 and 04 tests run in both protocol eras (`mode="auto"` and `mode="legacy"`).
* integration: real stdio subprocesses, real Streamable HTTP servers on OS-chosen free ports, and
  real agent subprocesses in the second environment.
* regression: golden JSON in `tests/regression/golden/` (tool lists and schemas, every demo
  output, agent runs and model-facing schemas) plus named bug regressions. Golden files are only
  rewritten with `GOLDEN_UPDATE=1` (`make golden`).

## Running

The one-step way: `./setup-and-run.sh` builds both environments and runs lesson 06's demo and tests
(`--all-tests` runs everything, `--setup-only` just builds). Or by hand:

```
python3 -m venv .venv && . .venv/bin/activate
pip install -r requirements.txt
make agent-venv                  # builds ./.venv-agent from requirements-agent.txt
make test                        # or test-unit, test-integration, test-regression
make run-all                     # every lesson's demo
make run-06                      # lesson 06 only (make test-06 for its tests)
```

Lesson 06 needs the second environment; its README has the step-by-step setup:
[06-mcp-with-agent/README.md](06-mcp-with-agent/README.md#run-it-on-your-machine).

`AGENT_PYTHON` overrides the agent interpreter (default `./.venv-agent/bin/python`). Only lesson
06's integration and regression tests and its demo need it; they fail with instructions when it
is missing rather than skipping.

## CI

No services, no secrets, no apt packages, no network after install. With Python 3.12:

```
cd ai/mcp/python
python -m pip install -r requirements.txt
make agent-venv PYTHON=python
make test-unit test-integration test-regression run-all PYTHON=python
```
