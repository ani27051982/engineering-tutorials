"""Unit tests for the shared fake chat models and trace helpers.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest
from langchain_core.messages import AIMessage, HumanMessage, ToolMessage
from pydantic import BaseModel

from agentkit.fakes import RuleChatModel, ScriptedChatModel, call_tools, count_tokens, tool_call
from agentkit.trace import render, trace

pytestmark = pytest.mark.unit


def test_scripted_model_replays_in_order_and_fails_loudly_when_exhausted():
    model = ScriptedChatModel.from_replies(["one", "two"])
    assert model.invoke("hi").content == "one"
    assert model.invoke("hi").content == "two"
    with pytest.raises(StopIteration):
        model.invoke("hi")


def test_bind_tools_records_names_and_keeps_the_script_position():
    class Answer(BaseModel):
        text: str

    model = ScriptedChatModel.from_replies(["a", "b"])
    model.invoke("x")
    bound = model.bind_tools([Answer])
    assert model.bound_tools == ["Answer"]
    assert bound.invoke("y").content == "b"


def test_usage_metadata_is_word_count_of_prompt_and_reply():
    model = RuleChatModel(policy=lambda m: "two words")
    reply = model.invoke([HumanMessage("three little words")])
    assert reply.usage_metadata == {"input_tokens": 3, "output_tokens": 2, "total_tokens": 5}
    assert count_tokens("  a  b ") == 2


def test_rule_model_with_structured_output_parses_a_tool_call():
    class Route(BaseModel):
        next: str

    model = RuleChatModel(policy=lambda m: call_tools(tool_call("Route", {"next": "billing"}, "r1")))
    assert model.with_structured_output(Route).invoke("go").next == "billing"


def test_trace_keeps_conversation_fields_and_drops_ids():
    msgs = [
        HumanMessage("hi", id="random-uuid"),
        AIMessage("", tool_calls=[tool_call("t", {"a": 1}, "c1")], name="bot"),
        ToolMessage("bad", tool_call_id="c1", name="t", status="error"),
    ]
    assert trace(msgs) == [
        {"type": "human", "content": "hi"},
        {"type": "ai", "content": "", "name": "bot", "tool_calls": [{"name": "t", "args": {"a": 1}, "id": "c1"}]},
        {"type": "tool", "content": "bad", "name": "t", "tool_call_id": "c1", "status": "error"},
    ]
    assert "[error] bad" in render(msgs)
