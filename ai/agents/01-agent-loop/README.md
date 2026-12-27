# 01: The agent loop, from scratch

Author: Animesh Kumar Dubey

## What it is

An agent is a loop around a model that may ask for tools:

```
messages = [system, user]
repeat:
    reply = model(messages, tool_specs)
    if reply has no tool calls: stop, reply is the answer
    for each tool call: run it, append the result as a tool message
```

`agent_loop/loop.py` implements exactly that in plain Python (dataclasses, no
LangChain, no LangGraph), with every exit made explicit.

## Why it matters

Every framework in the later lessons is this loop plus persistence, routing and
hooks. When a framework agent misbehaves in production (it loops, it stops early,
it crashes on a tool error, the provider rejects the transcript), the cause is
almost always one of the cases this file handles by hand. Knowing them makes the
framework's options obvious.

## How the code works

| Piece | Job |
|---|---|
| `Message`, `ToolCall` | The transcript. A tool result carries the `tool_call_id` it answers and an `is_error` flag. |
| `Tool` | A function plus the schema the model sees (`spec()`, JSON Schema with `additionalProperties: false`) and `validate()`, which checks names and types before the function runs. |
| `execute_tool()` | Runs one call and **always** returns a tool message: unknown tool, bad arguments, a transient failure after retries, or any exception all become error results the model can read. |
| `run_agent()` | The loop. Returns a `RunResult` with the answer and a `StopReason`: `final_answer`, `max_steps` or `loop_detected`. |
| `fakes.py` | A stand-in model that replays scripted turns (this lesson has no framework, so it cannot use LangChain's fakes). |

The demo runs three scenarios: a healthy run that survives a timeout (retried with
backoff), a wrongly typed argument and a tool that raises; a model stuck repeating
the same call; and a model that never stops asking, cut off by the step limit.

## Gotchas

- **A tool error is data, not an exception.** If a tool exception escapes the loop
  the whole run dies. Return it to the model; good models fix their arguments on the
  next turn (the demo's `percent: "50"` then `percent: 50`).
- **Never send a stack trace to the model.** It leaks internals and wastes tokens.
  Send the exception type and a short message.
- **Every tool call needs a result.** Providers reject a transcript in which an
  assistant tool call has no matching tool message. When the loop refuses a call
  (duplicate, budget, policy), it still answers it with an error result. See
  `test_bug_01_loop_detection_left_a_tool_call_without_result`.
- **Retry only what is transient.** Timeouts and 503s are worth a retry with
  exponential backoff; `KeyError` is not. A timeout does not tell you whether the work was
  done, so retry a tool that writes (a refund, an email) only with an idempotency key
  (lesson 05). The loop really sleeps by default; tests inject `sleep` so they never wait.
- **`bool` is an `int` in Python.** A model sending `true` for an integer parameter
  passes a naive `isinstance` check.
- **`max_steps` is not an answer.** A run that hits the limit has `answer=None` and
  must be reported as cut off, not as success.
- **Loop detection is heuristic.** Identical name and arguments twice is a strong
  signal; a model that varies one argument forever is caught only by the step limit.

## How to run

```bash
cd ai/agents
PYTHONPATH=.:01-agent-loop python -m agent_loop.demo
python -m pytest tests/unit/test_01_agent_loop.py
```
