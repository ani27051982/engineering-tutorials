"""STAND-IN tool-calling behaviour for lesson 04 (deterministic, offline).

Author: Animesh Kumar Dubey

:func:`support_agent_responder` behaves like a tool-calling model: it only calls tools that
were bound (it reads ``kwargs["tools"]``), picks them from the question, and once tool results
arrive it answers from them.
"""

from __future__ import annotations

import re
from typing import Any

from langchain.messages import AIMessage
from langchain_core.messages import BaseMessage

from lc_fakes import last_human_text


def _bound_names(kwargs: dict[str, Any]) -> set[str]:
    return {t["function"]["name"] for t in kwargs.get("tools", [])}


def support_agent_responder(messages: list[BaseMessage], kwargs: dict[str, Any]) -> AIMessage:
    tool_results = []
    for message in reversed(messages):
        if message.type != "tool":
            break
        tool_results.append(message)
    if tool_results:
        lines = [f"{m.name}: {m.text}" for m in reversed(tool_results)]
        return AIMessage("Here is what I found. " + " / ".join(lines))

    question = last_human_text(messages).lower()
    available = _bound_names(kwargs)
    calls = []
    for number in re.findall(r"order (\d+)", question):
        if "refund" in question and "refund_order" in available:
            amount = float(re.search(r"(\d+(?:\.\d+)?) dollars", question).group(1))  # type: ignore[union-attr]
            calls.append({"name": "refund_order", "args": {"order_id": int(number), "amount": amount, "reason": "damaged"}})
        elif "order_status" in available:
            calls.append({"name": "order_status", "args": {"order_id": int(number)}})
    if "my orders" in question and "list_orders" in available:
        calls.append({"name": "list_orders", "args": {}})
    if not calls:
        return AIMessage("I can't help with that using my tools.")
    return AIMessage(
        "", tool_calls=[{**c, "id": f"call_{i}", "type": "tool_call"} for i, c in enumerate(calls, start=1)]
    )


def stubborn_responder(messages: list[BaseMessage], _: dict[str, Any]) -> AIMessage:
    """Calls a tool forever, whatever it gets back. The step limit must stop it."""
    step = sum(1 for m in messages if m.type == "ai") + 1
    return AIMessage("", tool_calls=[{"name": "order_status", "args": {"order_id": 999}, "id": f"loop_{step}", "type": "tool_call"}])
