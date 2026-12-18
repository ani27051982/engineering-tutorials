"""Unit tests for lesson 01: the framework-free agent loop.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from agent_loop.demo import make_tools
from agent_loop.fakes import CuriousModel, EchoLoopModel, ScriptedModel, ask, say
from agent_loop.loop import Message, StopReason, Tool, ToolCall, TransientToolError, execute_tool, run_agent

pytestmark = pytest.mark.unit


def tools_by_name(flaky: int = 0) -> dict[str, Tool]:
    return {t.name: t for t in make_tools(flaky)}


def test_answer_without_tools_stops_after_one_step():
    result = run_agent(ScriptedModel([say("hello")]), make_tools(0), "hi")
    assert (result.answer, result.stop_reason, result.steps, result.tool_calls_made) == ("hello", StopReason.FINAL_ANSWER, 1, 0)


def test_tool_result_is_fed_back_to_the_model():
    model = ScriptedModel([ask(("c1", "get_order", {"order_id": "A101"})), say("shipped")])
    run_agent(model, make_tools(0), "status?")
    tool_msg = model.prompts[1][-1]
    assert tool_msg.role == "tool" and tool_msg.tool_call_id == "c1" and '"shipped"' in tool_msg.content


def test_tool_specs_are_json_schema_with_no_extra_properties():
    model = ScriptedModel([say("ok")])
    run_agent(model, make_tools(0), "x")
    spec = next(s for s in model.tool_specs if s["name"] == "refund_quote")
    assert spec["parameters"]["required"] == ["percent", "total"]
    assert spec["parameters"]["additionalProperties"] is False


def test_unknown_tool_returns_error_listing_available_tools():
    msg = execute_tool(tools_by_name(), ToolCall("c", "delete_db", {}), max_retries=0, sleep=lambda s: None)
    assert msg.is_error and "available: ['get_order', 'refund_quote']" in msg.content


@pytest.mark.parametrize(
    "args, fragment",
    [
        ({}, "missing=['order_id']"),
        ({"order_id": "A100", "x": 1}, "unexpected=['x']"),
        ({"order_id": 100}, "order_id must be str, got int"),
    ],
)
def test_argument_validation_happens_before_the_tool_runs(args, fragment):
    msg = execute_tool(tools_by_name(), ToolCall("c", "get_order", args), max_retries=0, sleep=lambda s: None)
    assert msg.is_error and fragment in msg.content


def test_bool_is_not_accepted_for_an_int_parameter():
    tool = tools_by_name()["refund_quote"]
    assert tool.validate({"total": 1.0, "percent": True}) == "bad arguments: percent must be int, got bool"
    assert tool.validate({"total": 1, "percent": 5}) is None  # int is fine for float


def test_transient_errors_are_retried_with_backoff():
    sleeps: list[float] = []
    msg = execute_tool(tools_by_name(flaky=2), ToolCall("c", "get_order", {"order_id": "A100"}), max_retries=2, sleep=sleeps.append)
    assert not msg.is_error and sleeps == [0.1, 0.2]


def test_retries_exhausted_becomes_an_error_result_not_an_exception():
    msg = execute_tool(tools_by_name(flaky=5), ToolCall("c", "get_order", {"order_id": "A100"}), max_retries=1, sleep=lambda s: None)
    assert msg.is_error and "failed after 2 attempts" in msg.content


def test_unexpected_exception_is_reported_by_type_and_message():
    def boom() -> str:
        raise RuntimeError("disk full")

    tools = {"boom": Tool("boom", "x", {}, boom)}
    msg = execute_tool(tools, ToolCall("c", "boom", {}), max_retries=3, sleep=lambda s: None)
    assert msg.content == "boom raised RuntimeError: disk full" and "Traceback" not in msg.content


def test_repeated_identical_call_stops_with_loop_detected_and_answers_every_call():
    result = run_agent(EchoLoopModel(), make_tools(0), "x")
    assert result.stop_reason is StopReason.LOOP_DETECTED and result.answer is None
    asked = {c.id for m in result.messages for c in m.tool_calls}
    answered = {m.tool_call_id for m in result.messages if m.role == "tool"}
    assert asked == answered


def test_step_limit_ends_a_run_that_never_answers():
    result = run_agent(CuriousModel(), make_tools(0), "x", max_steps=4)
    assert (result.stop_reason, result.steps, result.tool_calls_made) == (StopReason.MAX_STEPS, 4, 4)


def test_parallel_calls_in_one_turn_each_get_a_result_in_order():
    model = ScriptedModel([
        ask(("a", "get_order", {"order_id": "A100"}), ("b", "get_order", {"order_id": "A101"})),
        say("done"),
    ])
    result = run_agent(model, make_tools(0), "both")
    assert [m.tool_call_id for m in result.messages if m.role == "tool"] == ["a", "b"]


def test_message_to_dict_omits_empty_fields():
    assert Message("user", "hi").to_dict() == {"role": "user", "content": "hi"}
    assert TransientToolError.__mro__[1] is Exception
