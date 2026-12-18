"""Unit tests for lesson 06: supervisor routing and agent handoffs.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest
from langchain_core.messages import AIMessage, HumanMessage, ToolMessage

from agentkit.fakes import RuleChatModel
from multi_agent.team import Route, ask, build_team, ping_pong_policy, supervisor_policy

pytestmark = pytest.mark.unit


def run(text: str, **kw):
    return build_team(**kw).invoke(ask(text))


def speakers(out) -> list[str]:
    return [m.name for m in out["messages"] if isinstance(m, AIMessage)]


@pytest.mark.parametrize(
    "text, first",
    [("Where is my parcel?", "shipping"), ("Refund the charge please", "billing")],
)
def test_supervisor_routes_by_question(text, first):
    out = run(text)
    assert out["route_log"][0] == f"supervisor->{first}"
    assert out["route_log"][-1] == "finish"


def test_supervisor_uses_structured_output():
    msg = supervisor_policy([HumanMessage("where is it")])
    assert msg.tool_calls[0]["name"] == "Route"
    assert Route(**msg.tool_calls[0]["args"]).next == "shipping"


def test_supervisor_finishes_immediately_when_nothing_matches():
    out = run("hello")
    assert out["route_log"] == ["finish"] and len(out["messages"]) == 1


def test_handoff_moves_control_without_going_through_the_supervisor():
    out = run("My order is late and I want a refund")
    assert out["route_log"] == ["supervisor->shipping", "handoff->billing", "finish"]
    assert speakers(out) == ["shipping", "shipping", "billing", "billing", "billing"]


def test_handoff_leaves_a_valid_transcript():
    out = run("My order is late and I want a refund")
    asked = {c["id"] for m in out["messages"] if isinstance(m, AIMessage) for c in m.tool_calls}
    answered = {m.tool_call_id for m in out["messages"] if isinstance(m, ToolMessage)}
    assert asked == answered


def test_receiving_agent_sees_what_the_first_agent_found():
    out = run("My order is late and I want a refund")
    assert "delayed 4 days" in out["messages"][-1].content


def test_hop_limit_refuses_handoff_and_stops_ping_pong():
    out = run(
        "Where is it?",
        shipping_model=RuleChatModel(policy=ping_pong_policy("ship", "billing")),
        billing_model=RuleChatModel(policy=ping_pong_policy("bill", "shipping")),
        max_hops=3,
    )
    assert out["hops"] == 3
    assert out["route_log"][-1] == "stop:max_hops"
    refused = [m for m in out["messages"] if isinstance(m, ToolMessage) and "hop limit" in m.content]
    assert len(refused) == 1


def test_refund_gate_can_block_the_irreversible_tool():
    out = run("Refund the charge please", refund_gate=lambda order, amount: False)
    assert "reviewer declined" in out["messages"][-1].content.lower()


def test_graph_declares_command_destinations():
    edges = {(e.source, e.target) for e in build_team().get_graph().edges}
    assert {("supervisor", "shipping"), ("supervisor", "billing"), ("shipping", "billing")} <= edges
