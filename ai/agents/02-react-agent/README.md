# 02: The prebuilt ReAct agent with typed tools

Author: Animesh Kumar Dubey

## What it is

The loop from lesson 01, prebuilt: `langchain.agents.create_agent(model, tools, ...)`
compiles a LangGraph `StateGraph` with a `model` node and a `tools` node and loops
between them until the model answers without a tool call.

**API note.** `langgraph.prebuilt.create_react_agent` still imports in LangGraph 1.3
but is deprecated with the message "create_react_agent has been moved to
`langchain.agents`. Please update your import to
`from langchain.agents import create_agent`." This lesson uses the new function.
The parameter for the prompt is now `system_prompt=`, and cross-cutting behaviour
moved into `middleware=[...]`.

## Why it matters

Hand-written loops are fine for learning; a production agent also needs streaming,
checkpointing, interrupts and a common place for limits and error policy. The
prebuilt agent gives all of that, and the tool *schema* becomes the most important
prompt you write: it is all the model knows about a tool.

## How the code works

- `react_agent/tools.py`: three tools with Pydantic `args_schema` models. Patterns
  (`^A\d{3}$`), ranges (`1..100`), `Literal` enums and per-field descriptions all
  appear in the JSON Schema the model receives (the demo prints it).
- `react_agent/agent.py`: `build_agent(model)` wires
  - `response_format=ToolStrategy(SupportAnswer)`: the typed final answer is offered
    to the model as one more tool (`SupportAnswer`); calling it ends the run and fills
    `structured_response`.
  - `ToolErrorMiddleware(on_error=...)`: turns the execution exceptions you choose
    into error `ToolMessage`s. Unhandled ones still propagate.
  - `ModelCallLimitMiddleware(run_limit=8, exit_behavior="end")`: a hard ceiling.
- `react_agent/demo.py`: one scripted run with two tool calls in one turn, a call
  that fails validation and is corrected, and a typed answer.

## Gotchas

- **Validation errors and execution errors are different paths.** `ToolNode` always
  converts argument validation errors into an error `ToolMessage` (the tool body
  never runs). Exceptions raised *inside* the tool abort the run unless a middleware
  such as `ToolErrorMiddleware` handles them. Handling is opt-in on purpose: you do
  not want arbitrary internal errors serialised to the model or the user.
- **A business miss is not an error.** "No such order" is a normal result
  (`{"error": ...}` as data); reserve exceptions for failures.
- **Parallel tool calls run concurrently.** `ToolNode` runs the calls of one turn in
  a thread pool but appends results in call order. Tools must be thread-safe.
- **A limit stop has no structured answer.** When `ModelCallLimitMiddleware` ends the
  run, `structured_response` is `None` and the last message is the limit notice.
  Callers must check before using the typed answer.
- **The structured-output tool counts as a tool.** It appears in `bind_tools` (see
  `bound_tools` in the demo) and costs a model turn.

## How to run

```bash
cd ai/agents
PYTHONPATH=.:02-react-agent python -m react_agent.demo
python -m pytest tests/unit/test_02_react_agent.py
```

With a real model, replace the fake: `build_agent(init_chat_model("anthropic:claude-sonnet-5-5"))`.
