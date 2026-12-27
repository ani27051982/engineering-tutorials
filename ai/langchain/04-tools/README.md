# 04. Tools

Author: Animesh Kumar Dubey

## What it is

Giving a model functions to call, and running those calls safely. Three tools over a small
in-memory order table: `order_status`, `refund_order` and `list_orders`.

- `lc_tools/tools.py`: `@tool(parse_docstring=True)` so the `Args:` section becomes argument
  descriptions, an explicit `args_schema` with constraints (`amount > 0`, a `Literal` reason),
  `InjectedToolArg` for the user id, `response_format="content_and_artifact"`, and error
  handling that turns failures into messages the model can read.
- `lc_tools/executor.py`: executing tool calls (sync and concurrent async), injecting trusted
  arguments, answering hallucinated tool names, and a bounded model-tool-model loop.
- `lc_tools/fakes.py`: a support agent responder that decides tool calls from the question and
  only calls tools that were actually bound, and a stubborn responder that never stops.

## Why it matters

A tool is an API you expose to text that anyone can influence. The model picks the arguments,
so identity and authorization must come from your session, not from the model. Business rules
(the refund limit) must live in the tool, not only in the prompt. And the loop must end even
when the model does not.

## How the code works

`bind_tools` converts each tool to the provider's schema; the model replies with
`AIMessage.tool_calls`. `execute_tool_call` looks the tool up by name, overwrites `user_id` with
the authenticated user, and invokes the tool with the whole `ToolCall`. Invoking with a
`ToolCall` (not just its args) makes the tool return a `ToolMessage` with the matching
`tool_call_id`, which providers require.

Errors never crash the loop: `handle_tool_error=True` turns a `ToolException` ("order 77 not
found", "needs human approval") into a `ToolMessage` with `status="error"`, and
`handle_validation_error=explain_validation_error` tells the model which argument was wrong.
Any other exception is logged and reported to the model by type only. An unknown tool name and
arguments that are not valid JSON (`invalid_tool_calls`) get an error message too.
`run_with_tools` stops after `max_steps`.

`list_orders` returns `(content, artifact)`: a short string goes back to the model, the full
rows stay on `ToolMessage.artifact` for the application.

## Gotchas

- `tool.args` is the model-facing schema, so it does not contain injected arguments. Checking
  `"user_id" in tool.args` before overwriting skips the overwrite, and a model that sends
  `user_id="u2"` reads another customer's orders. Check `tool.get_input_schema().model_fields`.
  The demo and a named regression test pin this.
- Always overwrite injected arguments, never `setdefault`: hiding an argument from the schema
  does not stop a model or a prompt injection from sending it.
- Check limits against the total, not per call. Two refunds of 490 pass a limit of 500 one by
  one, so `refund_order` keeps what it has already paid back for each order.
- `handle_tool_error=True` covers `ToolException` only. With `asyncio.gather`, any other error
  would also throw away the results of the calls that did succeed.
- Return the same error for "missing" and "not yours", so the tool cannot be used to discover
  other customers' order ids.
- `handle_validation_error=True` only says "Tool input validation error". A callable that names
  the field lets the model fix its call in one round.
- Without a step limit, a model that keeps calling a failing tool loops and bills forever.
- `ToolCallingFakeChatModel` and `RuleChatModel` are stand-ins: they format tools exactly as a
  provider integration does, but the choice of tool comes from a script or a Python function.

## How to run

```bash
make run L=04
python -m pytest tests/unit/test_04_tools.py
```
