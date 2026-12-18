"""Offline stand-in for a tool-calling model, in this lesson's own message types.

Author: Animesh Kumar Dubey

STAND-IN NOTICE: lesson 01 uses no framework, so it cannot use LangChain's fake
models. `ScriptedModel` replays a fixed list of assistant turns and records
what it was shown, which is all a test needs.
"""

from __future__ import annotations

from collections.abc import Sequence
from typing import Any

from agent_loop.loop import Message, ToolCall


def ask(*calls: tuple[str, str, dict[str, Any]]) -> Message:
    """Assistant turn requesting tools: ask(("c1", "get_order", {"order_id": "A100"}))."""
    return Message("assistant", tool_calls=tuple(ToolCall(i, n, a) for i, n, a in calls))


def say(text: str) -> Message:
    return Message("assistant", text)


class ScriptedModel:
    def __init__(self, replies: Sequence[Message]) -> None:
        self._replies = list(replies)
        self.prompts: list[list[Message]] = []
        self.tool_specs: list[dict[str, Any]] = []

    def respond(self, messages: Sequence[Message], tools: Sequence[dict[str, Any]]) -> Message:
        self.prompts.append(list(messages))
        self.tool_specs = list(tools)
        if not self._replies:
            raise AssertionError("ScriptedModel ran out of replies: the loop called the model too often")
        return self._replies.pop(0)


class EchoLoopModel:
    """Always asks for the same call: the classic stuck agent."""

    def respond(self, messages: Sequence[Message], tools: Sequence[dict[str, Any]]) -> Message:
        return ask(("c%d" % len(messages), "get_order", {"order_id": "A100"}))


class CuriousModel:
    """Never stops asking for new lookups: only the step limit ends it."""

    def respond(self, messages: Sequence[Message], tools: Sequence[dict[str, Any]]) -> Message:
        n = len(messages)
        return ask((f"c{n}", "get_order", {"order_id": f"A{100 + n}"}))
