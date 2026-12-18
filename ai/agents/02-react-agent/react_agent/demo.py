"""Lesson 02 demo: parallel tool calls, a validation error, a typed final answer.

Author: Animesh Kumar Dubey

Run: PYTHONPATH=.:02-react-agent python -m react_agent.demo   (from ai/agents)
"""

from __future__ import annotations

import json
from typing import Any

from langchain_core.utils.function_calling import convert_to_openai_tool

from agentkit.fakes import ScriptedChatModel, call_tools, tool_call
from agentkit.trace import render, trace
from react_agent.agent import build_agent
from react_agent.tools import lookup_order

QUESTION = "Order A100: is Dune still in stock, and what is a 50% refund?"


def demo_script() -> ScriptedChatModel:
    return ScriptedChatModel.from_replies([
        # Two calls in one turn: ToolNode runs them concurrently (thread pool) and
        # appends results in call order, not completion order.
        call_tools(
            tool_call("lookup_order", {"order_id": "A100"}, "call_1"),
            tool_call("check_stock", {"title": "Dune"}, "call_2"),
        ),
        call_tools(tool_call("refund_quote", {"order_id": "A100", "percent": 150}, "call_3")),  # fails validation
        call_tools(tool_call("refund_quote", {"order_id": "A100", "percent": 50}, "call_4")),
        call_tools(tool_call(
            "SupportAnswer",
            {"order_id": "A100", "status": "delivered", "refund": "21.25", "in_stock": True},
            "call_5",
        )),
    ])


def run_demo() -> dict[str, Any]:
    model = demo_script()
    agent = build_agent(model)
    out = agent.invoke({"messages": [{"role": "user", "content": QUESTION}]})
    return {
        "bound_tools": model.bound_tools,
        "messages": out["messages"],
        "structured_response": out["structured_response"].model_dump(),
    }


def main() -> None:
    schema = convert_to_openai_tool(lookup_order)["function"]
    print("== what the model sees for lookup_order")
    print("  " + json.dumps(schema, sort_keys=True))
    result = run_demo()
    print(f"== tools bound to the model: {result['bound_tools']}")
    print("== trace")
    print(render(result["messages"]))
    print(f"== structured_response: {json.dumps(result['structured_response'], sort_keys=True)}")


def golden() -> dict[str, Any]:
    r = run_demo()
    return {"bound_tools": r["bound_tools"], "trace": trace(r["messages"]), "structured_response": r["structured_response"]}


if __name__ == "__main__":
    main()
