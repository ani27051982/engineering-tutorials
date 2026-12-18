"""Unit tests for lesson 04: tool definitions, execution and the bounded tool loop.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest
from langchain.messages import AIMessage, ToolMessage
from langchain_core.utils.function_calling import convert_to_openai_tool

from lc_fakes import RuleChatModel, ToolCallingFakeChatModel
from lc_tools.executor import aexecute_tool_calls, execute_tool_call, run_with_tools
from lc_tools.fakes import stubborn_responder, support_agent_responder
from lc_tools.tools import TOOLS, list_orders, order_status, refund_order

pytestmark = pytest.mark.unit
BY_NAME = {t.name: t for t in TOOLS}


def call(name: str, args: dict, call_id: str = "c1") -> dict:
    return {"name": name, "args": args, "id": call_id, "type": "tool_call"}


def test_docstring_args_become_schema_descriptions() -> None:
    params = convert_to_openai_tool(order_status)["function"]["parameters"]
    assert params["properties"]["order_id"] == {"description": "The numeric order id, for example 42.", "type": "integer"}


def test_injected_argument_is_hidden_from_the_model() -> None:
    for tool in TOOLS:
        schema = convert_to_openai_tool(tool)["function"]["parameters"]
        assert "user_id" not in schema.get("properties", {}), tool.name
        assert "user_id" in tool.get_input_schema().model_fields, tool.name


def test_pydantic_args_schema_exposes_constraints() -> None:
    props = convert_to_openai_tool(refund_order)["function"]["parameters"]["properties"]
    assert props["amount"]["exclusiveMinimum"] == 0
    assert props["reason"]["enum"] == ["damaged", "late", "duplicate_charge", "other"]


def test_invoking_with_a_tool_call_returns_a_paired_tool_message() -> None:
    result = execute_tool_call(call("order_status", {"order_id": 42}, "abc"), BY_NAME, "u1")
    assert isinstance(result, ToolMessage)
    assert (result.tool_call_id, result.status, result.text) == ("abc", "success", "order 42 is shipped")


def test_tool_exception_becomes_an_error_message() -> None:
    result = execute_tool_call(call("refund_order", {"order_id": 43, "amount": 600, "reason": "late"}), BY_NAME, "u1")
    assert result.status == "error"
    assert result.text == "refund of 600.00 needs human approval (limit 500)"


def test_refund_cannot_exceed_amount_paid() -> None:
    result = execute_tool_call(call("refund_order", {"order_id": 42, "amount": 130, "reason": "late"}), BY_NAME, "u1")
    assert result.text == "cannot refund 130.00, order 42 only paid 120.00"


def test_validation_error_names_the_bad_arguments() -> None:
    result = execute_tool_call(call("refund_order", {"order_id": 42, "amount": -5, "reason": "bored"}), BY_NAME, "u1")
    assert result.status == "error"
    assert result.text.startswith("invalid arguments: amount: Input should be greater than 0; reason:")


def test_other_users_orders_look_missing() -> None:
    assert execute_tool_call(call("order_status", {"order_id": 77}), BY_NAME, "u1").text == "order 77 not found"
    assert execute_tool_call(call("order_status", {"order_id": 77}), BY_NAME, "u2").text == "order 77 is delivered"


def test_artifact_stays_with_the_application() -> None:
    result = execute_tool_call(call("list_orders", {}), BY_NAME, "u1")
    assert result.text == "42:shipped, 43:processing"
    assert [row["order_id"] for row in result.artifact] == [42, 43]


def test_unknown_tool_is_answered_not_raised() -> None:
    result = execute_tool_call(call("drop_tables", {}), BY_NAME, "u1")
    assert (result.status, result.text) == ("error", "unknown tool 'drop_tables'")


@pytest.mark.asyncio
async def test_concurrent_execution_keeps_call_order() -> None:
    calls = [call("order_status", {"order_id": 43}, "a"), call("list_orders", {}, "b"), call("order_status", {"order_id": 42}, "c")]
    results = await aexecute_tool_calls(calls, BY_NAME, "u1")
    assert [r.tool_call_id for r in results] == ["a", "b", "c"]
    assert results[0].text == "order 43 is processing"


def test_bind_tools_formats_every_tool_for_the_provider() -> None:
    model = ToolCallingFakeChatModel(messages=iter([AIMessage("x")]))
    bound = model.bind_tools(TOOLS)
    assert [t["function"]["name"] for t in bound.kwargs["tools"]] == ["order_status", "refund_order", "list_orders"]  # type: ignore[attr-defined]


def test_loop_runs_tools_then_answers() -> None:
    run = run_with_tools(RuleChatModel(responder=support_agent_responder), TOOLS, "Where is order 42?", user_id="u1")
    assert [m.type for m in run.messages] == ["system", "human", "ai", "tool", "ai"]
    assert run.answer == "Here is what I found. order_status: order 42 is shipped"
    assert run.steps == 2 and not run.stopped_by_limit


def test_model_only_calls_tools_it_was_shown() -> None:
    run = run_with_tools(RuleChatModel(responder=support_agent_responder), [order_status], "Show my orders", user_id="u1")
    assert run.answer == "I can't help with that using my tools."


def test_step_limit_stops_a_runaway_loop() -> None:
    model = RuleChatModel(responder=stubborn_responder)
    run = run_with_tools(model, TOOLS, "anything", user_id="u1", max_steps=3)
    assert run.stopped_by_limit
    assert model.calls == 3


def test_list_orders_tool_alone_ignores_model_supplied_user() -> None:
    assert list_orders.invoke(call("list_orders", {"user_id": "u2"})).text == "77:delivered"  # raw tool trusts args
    assert execute_tool_call(call("list_orders", {"user_id": "u2"}), BY_NAME, "u1").text == "42:shipped, 43:processing"
