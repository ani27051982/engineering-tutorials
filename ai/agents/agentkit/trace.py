"""Message traces as plain JSON, for demos and golden regression files.

Author: Animesh Kumar Dubey

LangGraph's `add_messages` reducer stamps every message without an id with a
random UUID, and providers add response metadata. Neither belongs in a golden
file, so `trace()` keeps only what describes the conversation: role, text,
tool calls (name, args, id), the tool result's call id and status, and the
agent name when one is set.
"""

from __future__ import annotations

import json
from collections.abc import Iterable
from typing import Any

from langchain_core.messages import BaseMessage


def message_to_dict(message: BaseMessage) -> dict[str, Any]:
    entry: dict[str, Any] = {"type": message.type, "content": message.content}
    if message.name:
        entry["name"] = message.name
    calls = getattr(message, "tool_calls", None)
    if calls:
        entry["tool_calls"] = [{"name": c["name"], "args": c["args"], "id": c["id"]} for c in calls]
    if message.type == "tool":
        entry["tool_call_id"] = message.tool_call_id  # type: ignore[attr-defined]
        entry["status"] = getattr(message, "status", "success")
    return entry


def trace(messages: Iterable[BaseMessage]) -> list[dict[str, Any]]:
    return [message_to_dict(m) for m in messages]


def render(messages: Iterable[BaseMessage]) -> str:
    """One line per message, for the lessons' printed demos."""
    lines = []
    for m in messages:
        who = m.type if not m.name else f"{m.type}:{m.name}"
        text = m.content if isinstance(m.content, str) else json.dumps(m.content)
        calls = getattr(m, "tool_calls", None)
        if calls:
            text = (text + " " if text else "") + "; ".join(
                f"-> {c['name']}({json.dumps(c['args'], sort_keys=True)})" for c in calls
            )
        if m.type == "tool" and getattr(m, "status", "success") == "error":
            text = f"[error] {text}"
        text = " ".join(text.split())  # one line per message, even for multi-line errors
        lines.append(f"  {who:<14} {text}")
    return "\n".join(lines)
