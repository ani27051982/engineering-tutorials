"""Lesson 04 demo: tool schemas, bound tools, executing calls, tool errors and a bounded loop.

Author: Animesh Kumar Dubey

Run: ``make run L=04``.
"""

from __future__ import annotations

import asyncio
from typing import Any

from langchain.messages import AIMessage
from langchain_core.utils.function_calling import convert_to_openai_tool

from lc_fakes import RuleChatModel, ToolCallingFakeChatModel
from lc_fakes.report import print_report
from lc_tools.executor import aexecute_tool_calls, execute_tool_call, run_with_tools
from lc_tools.fakes import stubborn_responder, support_agent_responder
from lc_tools.tools import TOOLS, order_status


def _transcript(messages: list[Any]) -> list[str]:
    lines = []
    for m in messages[1:]:  # skip the system prompt
        if m.type == "ai" and m.tool_calls:
            lines.append("ai -> " + ", ".join(f"{c['name']}{c['args']}" for c in m.tool_calls))
        elif m.type == "tool":
            lines.append(f"tool[{m.status}] {m.name}: {m.text}")
        else:
            lines.append(f"{m.type}: {m.text}")
    return lines


def run_demo() -> dict[str, Any]:
    by_name = {t.name: t for t in TOOLS}
    model = RuleChatModel(responder=support_agent_responder)

    status_run = run_with_tools(model, TOOLS, "Where is order 42?", user_id="u1")
    refund_run = run_with_tools(model, TOOLS, "Please refund 600 dollars on order 43", user_id="u1")
    foreign_run = run_with_tools(model, TOOLS, "Where is order 77?", user_id="u1")
    only_status = run_with_tools(model, [order_status], "Show my orders", user_id="u1")
    loop_run = run_with_tools(RuleChatModel(responder=stubborn_responder), TOOLS, "anything", user_id="u1", max_steps=3)

    injected = execute_tool_call(
        {"name": "list_orders", "args": {"user_id": "u2"}, "id": "c9", "type": "tool_call"}, by_name, user_id="u1"
    )
    hallucinated = execute_tool_call({"name": "delete_account", "args": {}, "id": "c10", "type": "tool_call"}, by_name, "u1")
    scripted = ToolCallingFakeChatModel(
        messages=iter([AIMessage("", tool_calls=[
            {"name": "order_status", "args": {"order_id": 42}, "id": "a", "type": "tool_call"},
            {"name": "order_status", "args": {"order_id": "forty-three"}, "id": "b", "type": "tool_call"},
        ])])
    )
    calls = scripted.bind_tools(TOOLS).invoke("status of 42 and 43").tool_calls
    concurrent = asyncio.run(aexecute_tool_calls(calls, by_name, user_id="u1"))

    return {
        "schemas_seen_by_model": {t.name: convert_to_openai_tool(t)["function"]["parameters"].get("required", []) for t in TOOLS},
        "status_run": _transcript(status_run.messages),
        "refund_over_limit": _transcript(refund_run.messages),
        "someone_elses_order": _transcript(foreign_run.messages),
        "tool_not_bound": _transcript(only_status.messages),
        "loop_steps": loop_run.steps,
        "loop_stopped_by_limit": loop_run.stopped_by_limit,
        "model_tried_to_choose_user": [injected.text, injected.artifact],
        "hallucinated_tool": [hallucinated.status, hallucinated.text],
        "concurrent_results": [[m.tool_call_id, m.status, m.text] for m in concurrent],
    }


def main() -> None:
    print_report("Lesson 04: tools", run_demo())


if __name__ == "__main__":
    main()
