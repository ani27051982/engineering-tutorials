"""An agent loop with no framework: the whole idea in ~200 lines.

Author: Animesh Kumar Dubey

An "agent" is a loop around a model that may ask for tools:

    messages = [system, user]
    repeat:
        reply = model(messages, tool_specs)
        if reply has no tool calls: stop, reply is the answer
        for each tool call: run it, append the result as a tool message

Everything interesting is in what can go wrong, so this module makes every
exit explicit (`StopReason`) and never lets a tool exception escape the loop:
a failing tool becomes an error *result* the model can read and recover from.
"""

from __future__ import annotations

import json
import time
from collections.abc import Callable, Sequence
from dataclasses import dataclass, field
from enum import Enum
from typing import Any, Protocol


# --- messages ---------------------------------------------------------------

@dataclass(frozen=True)
class ToolCall:
    id: str
    name: str
    args: dict[str, Any]


@dataclass(frozen=True)
class Message:
    role: str  # "system" | "user" | "assistant" | "tool"
    content: str = ""
    tool_calls: tuple[ToolCall, ...] = ()
    tool_call_id: str | None = None
    is_error: bool = False

    def to_dict(self) -> dict[str, Any]:
        d: dict[str, Any] = {"role": self.role, "content": self.content}
        if self.tool_calls:
            d["tool_calls"] = [{"id": c.id, "name": c.name, "args": c.args} for c in self.tool_calls]
        if self.tool_call_id:
            d["tool_call_id"] = self.tool_call_id
        if self.is_error:
            d["is_error"] = True
        return d


# --- tools --------------------------------------------------------------------

class TransientToolError(Exception):
    """A failure worth retrying (timeout, 503, rate limit). Anything else is final.

    A timeout does not say whether the work was done. Raise this from a tool that writes
    only if the write carries an idempotency key; otherwise the retry can do it twice.
    """


@dataclass(frozen=True)
class Tool:
    """A callable plus the schema the model sees. `params` maps name -> python type."""

    name: str
    description: str
    params: dict[str, type]
    fn: Callable[..., Any]

    def spec(self) -> dict[str, Any]:
        types = {str: "string", int: "integer", float: "number", bool: "boolean"}
        return {
            "name": self.name,
            "description": self.description,
            "parameters": {
                "type": "object",
                "properties": {k: {"type": types[t]} for k, t in self.params.items()},
                "required": sorted(self.params),
                "additionalProperties": False,
            },
        }

    def validate(self, args: dict[str, Any]) -> str | None:
        """Return an error string, or None when `args` match the schema exactly."""
        missing = sorted(set(self.params) - set(args))
        extra = sorted(set(args) - set(self.params))
        if missing or extra:
            return f"bad arguments: missing={missing} unexpected={extra}"
        for key, typ in self.params.items():
            value = args[key]
            # bool is a subclass of int in Python; a model sending true for an int is a bug.
            if isinstance(value, bool) and typ is not bool:
                return f"bad arguments: {key} must be {typ.__name__}, got bool"
            if typ is float and isinstance(value, int):
                continue
            if not isinstance(value, typ):
                return f"bad arguments: {key} must be {typ.__name__}, got {type(value).__name__}"
        return None


# --- the model contract -------------------------------------------------------

class ChatModel(Protocol):
    def respond(self, messages: Sequence[Message], tools: Sequence[dict[str, Any]]) -> Message: ...


# --- the loop -----------------------------------------------------------------

class StopReason(str, Enum):
    FINAL_ANSWER = "final_answer"   # the model answered without asking for a tool
    MAX_STEPS = "max_steps"         # step limit hit: the run is cut off, not answered
    LOOP_DETECTED = "loop_detected"  # same tool call with same args again: the model is stuck


@dataclass
class RunResult:
    answer: str | None
    stop_reason: StopReason
    steps: int
    messages: list[Message] = field(default_factory=list)
    tool_calls_made: int = 0

    def trace(self) -> list[dict[str, Any]]:
        return [m.to_dict() for m in self.messages]


def execute_tool(
    tools: dict[str, Tool],
    call: ToolCall,
    *,
    max_retries: int,
    sleep: Callable[[float], None],
) -> Message:
    """Run one tool call and ALWAYS return a tool message (errors included)."""

    def result(text: str, error: bool = False) -> Message:
        return Message(role="tool", content=text, tool_call_id=call.id, is_error=error)

    tool = tools.get(call.name)
    if tool is None:
        # Models do invent tool names. Tell them what exists so the next turn can recover.
        return result(f"unknown tool {call.name!r}; available: {sorted(tools)}", error=True)
    problem = tool.validate(call.args)
    if problem:
        return result(problem, error=True)

    for attempt in range(max_retries + 1):
        try:
            value = tool.fn(**call.args)
            return result(value if isinstance(value, str) else json.dumps(value, sort_keys=True))
        except TransientToolError as exc:
            if attempt == max_retries:
                return result(f"{call.name} failed after {attempt + 1} attempts: {exc}", error=True)
            sleep(0.1 * 2**attempt)  # exponential backoff; injected so tests never sleep
        except Exception as exc:  # noqa: BLE001 - the loop must survive any tool bug
            # Name the type, keep the message short; never send a stack trace to the model.
            return result(f"{call.name} raised {type(exc).__name__}: {exc}", error=True)
    raise AssertionError("unreachable")


def run_agent(
    model: ChatModel,
    tools: Sequence[Tool],
    user_input: str,
    *,
    system: str = "You are a helpful order-support agent. Use tools for facts.",
    max_steps: int = 6,
    max_tool_retries: int = 1,
    sleep: Callable[[float], None] | None = None,
) -> RunResult:
    sleep = sleep or time.sleep  # the real wait is the default; only tests replace it
    by_name = {t.name: t for t in tools}
    specs = [t.spec() for t in tools]
    messages = [Message("system", system), Message("user", user_input)]
    seen_calls: set[tuple[str, str]] = set()
    calls_made = 0

    for step in range(1, max_steps + 1):
        reply = model.respond(messages, specs)
        messages.append(reply)
        if not reply.tool_calls:
            return RunResult(reply.content, StopReason.FINAL_ANSWER, step, messages, calls_made)

        stuck = False
        for call in reply.tool_calls:
            key = (call.name, json.dumps(call.args, sort_keys=True))
            if key in seen_calls:
                # A second identical call means the model is not making progress. Still
                # answer the call: every tool call needs a result, or the transcript is
                # invalid and providers reject it if the conversation continues.
                stuck = True
                messages.append(Message("tool", "duplicate call refused", tool_call_id=call.id, is_error=True))
                continue
            seen_calls.add(key)
            calls_made += 1
            messages.append(execute_tool(by_name, call, max_retries=max_tool_retries, sleep=sleep))
        if stuck:
            return RunResult(None, StopReason.LOOP_DETECTED, step, messages, calls_made)

    return RunResult(None, StopReason.MAX_STEPS, max_steps, messages, calls_made)
