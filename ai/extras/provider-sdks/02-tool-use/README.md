# 02: Tool use, the full round trip

Author: Animesh Kumar Dubey

## What it is

The tool-calling loop written by hand in both SDKs (`tool_use.py`): define a tool,
let the model call it (twice in parallel, one call fails), send the results back,
get the final answer. One `ToolSpec` (name, description, pydantic argument model,
function) feeds both providers' tool definitions.

## Why it matters

Frameworks run this loop for you. When it breaks (a call id mismatch, a tool that
throws, a loop that never stops) you need to know the wire format to debug it.

## How the code works

| Step | Anthropic Messages | OpenAI Responses |
|---|---|---|
| Tool definition | `{name, description, input_schema, strict}` | `{type: "function", name, description, parameters, strict}` |
| Model asks for a call | `stop_reason == "tool_use"`, `tool_use` content blocks with `id`, `input` (a dict) | `function_call` output items with `call_id`, `arguments` (a JSON **string**) |
| Echo the model's turn | `message.to_param()` appended as the assistant message | every `response.output` item appended to `input` (needed with `store=False`) |
| Send results | one `user` message with all `tool_result` blocks (`tool_use_id`, `content`, `is_error`) | one `function_call_output` item per call (`call_id`, `output`) |
| Done | `stop_reason == "end_turn"` | no `function_call` items in the output |

`run_tool` validates arguments with pydantic (`extra="forbid"`), runs the function,
and turns model mistakes (unknown tool, bad arguments, `ToolFailed`) into error
results instead of exceptions, so the model can recover.

## Gotchas

* **All parallel results go back in ONE user message.** Splitting them across
  messages teaches the model to stop calling tools in parallel.
* **Never drop a failed call.** Return it with `is_error: true` (Anthropic) or an
  `ERROR:` output (OpenAI has no error flag). A missing result for a call id is a 400.
* **Check the stop reason before running tools.** `max_tokens` can cut a `tool_use`
  block in half; `refusal` has no usable content. The loop raises `ToolLoopError`.
* **OpenAI `arguments` is a string** and may be invalid JSON; parse it defensively.
* **Bound the loop** (`max_round_trips`): a model that keeps calling tools is a cost
  and latency incident, not an answer.
* `tool_choice={"type": "auto"}`: current Anthropic models reject forced
  `{"type": "any"}` / `{"type": "tool"}` with a 400. Use `strict: true` and the prompt.
* With `store=False` the server keeps nothing, so each reasoning item brings its own
  `encrypted_content`. Echo it back unchanged with the other items. Older examples ask for it
  with `include=["reasoning.encrypted_content"]`; that is still accepted, but the field now
  comes by default.

## Run it

```bash
PYTHONPATH=.:02-tool-use python -m tool_use
python -m pytest tests/unit/test_tool_use.py
```
