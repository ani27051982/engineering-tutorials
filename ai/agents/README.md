# AI agents with LangGraph (Python)

[![coverage](https://img.shields.io/endpoint?url=https://raw.githubusercontent.com/ani27051982/engineering-tutorials/badges/ai--agents.json)](https://github.com/ani27051982/engineering-tutorials/actions/workflows/ai.yml)

Author: Animesh Kumar Dubey

Eight lessons that take an agent from a hand-written loop to a supervised team of
agents with memory, human approval, reflection and safety limits. Lesson 01 uses no
framework at all, so you can see exactly what LangGraph and LangChain add in the
lessons after it.

Everything runs **offline**. Every model in this folder is a deterministic fake
(`agentkit/fakes.py`), so the demos and all tests give the same output on every run,
with no API key and no network. The fakes are stand-ins, clearly labelled as such;
each lesson README shows where a real chat model plugs in.

Spring AI basics (ChatClient, prompts, structured output, advisors, memory, tool
calling, RAG) live in [`../../spring/spring-ai`](../../spring/spring-ai) and are not
repeated here.

## Lessons

| Lesson | What it teaches | Tests (unit / integration / regression) |
|---|---|---|
| [01-agent-loop](01-agent-loop/README.md) | The agent loop with no framework: tool calls, stop reasons, step limit, loop detection, retries, a failing tool as an error result | `unit/test_01_agent_loop.py` / `integration/test_lessons_together.py` / golden + `test_bug_01_*` |
| [02-react-agent](02-react-agent/README.md) | `langchain.agents.create_agent` (the successor of `create_react_agent`), typed Pydantic tools, validation errors, `ToolErrorMiddleware`, `ModelCallLimitMiddleware`, `ToolStrategy` structured answers | `unit/test_02_react_agent.py` / `integration/test_lessons_together.py` / golden |
| [03-graphs-and-state](03-graphs-and-state/README.md) | `StateGraph`, nodes, edges, conditional routing, reducers (`add_messages`, `operator.add`, custom), parallel branches and joins, `Send` map-reduce, recursion limit | `unit/test_03_graphs_and_state.py` / golden |
| [04-memory-and-checkpoints](04-memory-and-checkpoints/README.md) | `InMemorySaver`, `thread_id`, resuming a conversation, state history, replay and fork (time travel), bounded memory | `unit/test_04_memory_and_checkpoints.py` / `integration/*` / golden + `test_bug_04_*` |
| [05-human-approval](05-human-approval/README.md) | `interrupt()` before risky tools, `Command(resume=...)` with approve / edit / reject, validated resume values, node re-execution, the prebuilt `HumanInTheLoopMiddleware` | `unit/test_05_human_approval.py` / `integration/test_team_with_approval_and_memory.py` / golden + `test_bug_05_*` |
| [06-multi-agent](06-multi-agent/README.md) | A supervisor routing with `Command(goto=...)`, specialist `create_agent` subgraphs, handoff tools with `Command.PARENT`, a hop limit | `unit/test_06_multi_agent.py` / `integration/test_team_with_approval_and_memory.py` / golden + `test_bug_06_*` |
| [07-plan-execute-reflect](07-plan-execute-reflect/README.md) | Planner with a typed plan, step executor, writer, critic, critique-and-retry loop with a retry budget, a safe calculator | `unit/test_07_plan_execute_reflect.py` / `integration/test_lessons_together.py` / golden |
| [08-agent-safety](08-agent-safety/README.md) | Prompt injection through tool output, scanning and fencing untrusted text, tool allow-lists, taint, business-rule argument validation, step / token / cost budgets | `unit/test_08_agent_safety.py` / `integration/test_lessons_together.py` / golden + `test_bug_08_*` |

Test counts: **113 unit**, **10 integration**, **18 regression** (8 golden trace files
and 10 named bug regressions).

## Versions

| Component | Version |
|---|---|
| Python | 3.12 (CI) and 3.13 (written on) |
| langgraph | 1.3.4 (pulls langgraph-checkpoint 4.4.1, langgraph-prebuilt 1.1.3) |
| langchain-core | 1.9.5 |
| langchain | 1.7.0 (only for `create_agent` and its middleware) |
| pytest | 9.2.0 |

## Layout

```
ai/agents/
├── Makefile            test-unit / test-integration / test-regression / test / golden / run-all / clean
├── pytest.ini          markers, --strict-markers, every lesson folder on the path
├── requirements.txt    pinned versions
├── agentkit/           shared support code (not a lesson): fakes.py, trace.py
├── 01-agent-loop/      README.md + agent_loop/ (loop.py, fakes.py, demo.py)
├── 02-react-agent/     README.md + react_agent/
├── ...                 one package per lesson, each with demo.py
└── tests/
    ├── unit/           one lesson at a time
    ├── integration/    lessons composed (supervisor + checkpointer + interrupt, ...)
    └── regression/     golden/*.json traces + named bug regressions
```

Lesson folder names (`01-agent-loop`) are not valid Python module names, so each
folder holds one package (`agent_loop`) and `pytest.ini` / the Makefile put every
lesson folder on the import path.

## The fake models (read this first)

`agentkit/fakes.py` has two stand-ins:

- `ScriptedChatModel` is langchain-core's own `GenericFakeChatModel` plus the one
  method it lacks for agents, `bind_tools`. It replays a fixed list of replies and
  fails loudly (`StopIteration`) if the agent calls the model once too often.
- `RuleChatModel` runs a Python `policy(messages)` function that returns the next
  `AIMessage` (text or tool calls). Lessons use it wherever the reply must depend on
  the conversation: supervisors, replayed or forked threads, parallel branches.

Both attach `usage_metadata` computed as whitespace words (a stand-in tokenizer), so
the budget code in lesson 08 is tested to the exact token. Both support
`with_structured_output(Schema)`: the policy answers with a tool call named after the
schema, exactly like a real tool-calling model.

`agentkit/trace.py` turns messages into plain JSON (role, text, tool calls, tool
call id, status, agent name) and drops random ids, which is what the golden files
store.

## How to run

```bash
cd ai/agents
python3 -m venv .venv && . .venv/bin/activate     # or any venv
pip install -r requirements.txt

make test              # unit + integration + regression
make test-unit         # or one suite
make run-all           # every lesson's demo
make golden            # rewrite golden files after an intended change, then review the diff

# one lesson's demo by hand
PYTHONPATH=.:01-agent-loop python -m agent_loop.demo
```

No database, no services, no environment variables.

## Using a real model

Every builder takes the model as an argument. Swap the fake for any LangChain chat
model that supports tool calling, for example:

```python
from langchain.chat_models import init_chat_model
model = init_chat_model("anthropic:claude-sonnet-5-5")   # needs langchain-anthropic and an API key
agent = build_agent(model)                               # lesson 02
```

The tests never do this; they only use the fakes.
