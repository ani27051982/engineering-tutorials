# 06 MCP with an agent: LangGraph + langchain-mcp-adapters

Author: Animesh Kumar Dubey

## What

A LangGraph agent whose tools are loaded from the lesson 01 MCP server through
`langchain-mcp-adapters`, driven by a deterministic tool-calling chat model. The agent is asked
"Find an available book by Ursula K. Le Guin and reserve it for me" twice, then asked to reserve a
book that is on loan.

* `mcp_agent/fake_model.py`: `ScriptedToolCallingModel`, LangChain's `GenericFakeChatModel` plus
  `bind_tools()` (it records the JSON schemas the model would receive) and script steps that read
  the previous tool result. A **stand-in** for a provider model; no API key, no network.
* `mcp_agent/graph.py`: an explicit `StateGraph(MessagesState)` with an `agent` node, a `ToolNode`
  and `tools_condition`, plus a recursion limit as the circuit breaker.
* `mcp_agent/agent.py`: loads MCP tools with `MultiServerMCPClient` and an audit interceptor,
  runs the agent, prints JSON. **Runs in the agent environment** (see below).
* `mcp_agent/main.py`: the demo launcher in the main environment. It runs `agent.py` three times
  in the agent interpreter: stdio with one persistent session, stdio with a session per tool call,
  and HTTP against a server it hosts on a free port.

## Why two environments

`langchain-mcp-adapters` 0.3.2, the newest release, requires `mcp<2` and imports modules that mcp
2.x removed. The server side of these lessons is mcp 2.3.0. So the agent process runs mcp 1.30.0
and the server process runs mcp 2.3.0, and they meet on the wire: the 1.x client opens a
`2025-11-25` handshake, the 2.x server answers it. That is also the realistic case, since hosts and
servers upgrade on their own schedules and version negotiation keeps them talking.

`make agent-venv` builds `./.venv-agent` from `requirements-agent.txt`, or set `AGENT_PYTHON` to
any interpreter with those packages. Tests and `run-all` fail with instructions if it is missing.

## How the code works

* `MultiServerMCPClient({"library": {...}})` describes connections. `await client.get_tools()`
  returns LangChain `BaseTool`s whose args schema is the MCP `inputSchema`.
* Results use `response_format="content_and_artifact"`: the text goes to the model, and the
  artifact keeps MCP `structured_content`, which `last_tool_result()` prefers.
* An MCP tool error (`is_error`) becomes `ToolMessage(status="error")`, so the model can explain
  the failure instead of the graph crashing.
* Interceptors (`async (request, handler)`) see every call before the server does: audit, add
  per-user headers, retry, or refuse.

## Gotchas

* `get_tools()` opens a **new session for every tool call**. Over stdio that is a new server
  process each time, so in-process state is lost: in the demo the per-call run reserves the "same"
  book twice. Use `async with client.session("library")` plus `load_mcp_tools(session, ...)` for one
  session, or use HTTP, where all sessions share the server process.
  ```
  == stdio-persistent   run 2: Sorry, nothing matching 'le guin' is available right now.
  == stdio-per-call     run 2: Reserved 'The Left Hand of Darkness' (b3) for you.
  == http-per-call      run 2: Sorry, nothing matching 'le guin' is available right now.
  ```
* `GenericFakeChatModel` has no `bind_tools()`; that is why the subclass exists.
* `langgraph.prebuilt.create_react_agent` is deprecated in LangGraph 1.x; the graph is written out.
* The stdio child does not inherit your environment: it gets a small default (`HOME`, `PATH` and a
  few more) plus the connection's `env`. Pass `PYTHONPATH` explicitly.

## Run it on your machine

This lesson needs two Python environments side by side, because the adapter only works with
mcp 1.x while the server uses mcp 2.x. You build both once; after that `make` picks the right one.
Python 3.12 or newer is needed (on a Mac, `brew install python@3.12` if `python3 --version` is older).

**The quick way: one script does it all.** From `ai/mcp/python`:

```
./setup-and-run.sh              # builds both environments, runs the demo and lesson 06's tests
./setup-and-run.sh --all-tests  # the same, then every test in this folder
./setup-and-run.sh --setup-only # only builds the two environments
```

It finds Python 3.12+ (or use `PYTHON=/path/to/python3.12 ./setup-and-run.sh`) and is safe to run
again. The steps below are what it does, if you'd rather run them by hand.

```
cd engineering-tutorials/ai/mcp/python

# 1. Main environment (mcp 2.x): the server, lessons 01-05 and all the tests
python3 -m venv .venv
source .venv/bin/activate
pip install -r requirements.txt

# 2. Agent environment (mcp 1.x + langchain-mcp-adapters): builds ./.venv-agent
make agent-venv

# 3. Run lesson 06 (keep the main environment active)
make run-06        # the agent demo: the agent starts the server and calls its tools
make test-06       # only lesson 06's tests
make test          # every test in this folder
```

You never activate `.venv-agent` yourself: `mcp_agent.main` runs in the main environment and
starts the agent with `./.venv-agent/bin/python`. To use another interpreter for the agent, set
`AGENT_PYTHON=/path/to/python`. If the agent environment is missing, the demo and tests stop with
a message that says to run `make agent-venv`. Next time, only `source .venv/bin/activate` is needed.

The same demo without make:

```
PYTHONPATH=01-first-server:02-client:03-transports:06-mcp-with-agent python -m mcp_agent.main
```

Tests: `tests/unit/test_06_agent.py` (graph and model, main environment, no MCP),
`tests/integration/test_06_agent.py` (real adapter, real subprocesses), golden file
`06_agent_runs.json` (every run, the audit log and the model-facing tool schemas).
