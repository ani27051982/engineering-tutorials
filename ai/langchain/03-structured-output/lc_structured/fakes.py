"""STAND-IN model behaviour for lesson 03 (deterministic, offline).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import json
from typing import Any

from langchain_core.messages import BaseMessage

from lc_fakes import last_human_text

GOOD = {"category": "billing", "priority": 2, "summary": "Charged twice for order 77", "order_id": 77}
BAD_PRIORITY = {**GOOD, "priority": 9}


def triage_tool_call(args: dict[str, Any], call_id: str = "call_1") -> dict[str, Any]:
    """The tool call a provider returns when forced to call the ``TicketTriage`` tool."""
    return {"name": "TicketTriage", "args": args, "id": call_id, "type": "tool_call"}


def careless_then_careful(messages: list[BaseMessage], _: dict[str, Any]) -> str:
    """First answer breaks a constraint and wraps JSON in a code fence; after feedback it is fixed."""
    if "failed validation" in last_human_text(messages):
        return json.dumps(GOOD)
    return "```json\n" + json.dumps(BAD_PRIORITY) + "\n```"


def never_learns(messages: list[BaseMessage], _: dict[str, Any]) -> str:
    """Keeps returning the same invalid object, so the repair loop must give up."""
    return json.dumps(BAD_PRIORITY)
