"""Unit tests for lesson 02: create_agent with typed tools and middleware.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest
from langchain_core.messages import ToolMessage
from langchain_core.utils.function_calling import convert_to_openai_tool

from agentkit.fakes import ScriptedChatModel, call_tools, tool_call
from react_agent.agent import build_agent
from react_agent.demo import QUESTION, run_demo
from react_agent.tools import OrderServiceDown, check_stock, refund_quote

pytestmark = pytest.mark.unit


def ask(agent, text: str = QUESTION):
    return agent.invoke({"messages": [{"role": "user", "content": text}]})


def tool_messages(out) -> list[ToolMessage]:
    return [m for m in out["messages"] if isinstance(m, ToolMessage)]


def test_schema_exposes_enums_ranges_and_defaults():
    stock = convert_to_openai_tool(check_stock)["function"]["parameters"]
    assert stock["properties"]["warehouse"]["enum"] == ["north", "south"]
    assert stock["required"] == ["title"]
    refund = convert_to_openai_tool(refund_quote)["function"]["parameters"]["properties"]["percent"]
    assert (refund["minimum"], refund["maximum"]) == (1, 100)


def test_structured_output_schema_is_bound_as_an_extra_tool():
    result = run_demo()
    assert result["bound_tools"] == ["lookup_order", "check_stock", "refund_quote", "SupportAnswer"]
    assert result["structured_response"]["refund"] == "21.25"


def test_parallel_tool_results_keep_call_order():
    ids = [m.tool_call_id for m in run_demo()["messages"] if isinstance(m, ToolMessage)]
    assert ids[:2] == ["call_1", "call_2"]


def test_validation_error_becomes_error_tool_message_and_tool_body_never_runs():
    out = run_demo()["messages"]
    bad = next(m for m in out if isinstance(m, ToolMessage) and m.tool_call_id == "call_3")
    assert bad.status == "error" and "less than or equal to 100" in bad.content


def test_handled_execution_error_is_returned_to_the_model():
    model = ScriptedChatModel.from_replies([
        call_tools(tool_call("lookup_order", {"order_id": "A999"}, "c1")),
        call_tools(tool_call("SupportAnswer", {"order_id": "A999", "status": "unknown"}, "c2")),
    ])
    out = ask(build_agent(model))
    err = tool_messages(out)[0]
    assert err.status == "error" and "temporarily unavailable" in err.content
    assert out["structured_response"].status == "unknown"


def test_unhandled_execution_error_propagates(monkeypatch):
    def broken(order_id: str) -> dict:
        raise ZeroDivisionError("bug")

    from react_agent import tools as tools_module

    monkeypatch.setattr(tools_module.lookup_order, "func", broken)
    model = ScriptedChatModel.from_replies([call_tools(tool_call("lookup_order", {"order_id": "A100"}, "c1"))])
    with pytest.raises(ZeroDivisionError):
        ask(build_agent(model))


def test_business_miss_is_data_not_an_error():
    model = ScriptedChatModel.from_replies([
        call_tools(tool_call("lookup_order", {"order_id": "A555"}, "c1")),
        call_tools(tool_call("SupportAnswer", {"order_id": "A555", "status": "not found"}, "c2")),
    ])
    msg = tool_messages(ask(build_agent(model)))[0]
    assert msg.status == "success" and "no order A555" in msg.content


def test_model_call_limit_ends_the_run_without_error():
    replies = [call_tools(tool_call("check_stock", {"title": "Dune"}, f"c{i}")) for i in range(10)]
    model = ScriptedChatModel.from_replies(replies)
    out = ask(build_agent(model, max_model_calls=3))
    assert len([m for m in out["messages"] if m.type == "ai" and m.tool_calls]) == 3
    assert out.get("structured_response") is None  # gotcha: a limit stop has NO typed answer
    assert "limit" in str(out["messages"][-1].content).lower()


def test_system_prompt_is_sent_first():
    model = ScriptedChatModel.from_replies([
        call_tools(tool_call("SupportAnswer", {"order_id": "A100", "status": "x"}, "c1")),
    ])
    ask(build_agent(model))
    assert model.seen[0][0].type == "system" and "bookshop" in model.seen[0][0].content


def test_order_service_down_is_a_runtime_error():
    assert issubclass(OrderServiceDown, RuntimeError)
