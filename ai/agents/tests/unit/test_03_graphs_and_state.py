"""Unit tests for lesson 03: StateGraph, routing, reducers, parallel branches.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import operator
from typing import Annotated, TypedDict

import pytest
from langchain_core.messages import AIMessage, HumanMessage, RemoveMessage
from langgraph.errors import GraphRecursionError, InvalidUpdateError
from langgraph.graph import END, START, StateGraph
from langgraph.graph.message import add_messages

from agentkit.fakes import RuleChatModel
from graphs_state.graph import build_conflicting_graph, build_graph, build_runaway_graph, merge_max

pytestmark = pytest.mark.unit


def run(text: str, **kw):
    return build_graph(**kw).invoke({"messages": [HumanMessage(text)]})


@pytest.mark.parametrize(
    "text, category, decision",
    [
        ("refund please", "refund", "approve_refund"),
        ("How do I reset my password", "research", "answer_from_docs"),
        ("hello", "other", "escalate_to_human"),
    ],
)
def test_conditional_routing(text, category, decision):
    out = run(text)
    assert (out["category"], out["decision"]) == (category, decision)


def test_parallel_branches_both_contribute_and_join_waits_for_both():
    out = run("refund please")
    assert out["findings"] == ["refund requested", "order A100 delivered 3 days ago", "policy: refunds within 30 days"]
    assert out["scores"] == {"eligibility": 0.9, "risk": 0.1}  # merge_max kept the higher eligibility


def test_send_fans_out_one_task_per_source_with_private_input():
    out = run("how to export")
    assert [f.split(":")[0] for f in out["findings"]] == ["faq", "forum", "changelog"]


def test_parallel_branches_run_in_the_same_superstep():
    steps: dict[int, list[str]] = {}
    for event in build_graph().stream({"messages": [HumanMessage("refund")]}, stream_mode="debug"):
        if event["type"] == "task":
            steps.setdefault(event["step"], []).append(event["payload"]["name"])
    assert steps == {1: ["classify"], 2: ["refund_start"], 3: ["check_order", "check_policy"], 4: ["decide"]}


def test_classifier_model_can_be_swapped():
    out = run("anything", classifier=RuleChatModel(policy=lambda m: "refund"))
    assert out["decision"] == "approve_refund"


def test_merge_max_is_order_independent():
    a, b = {"x": 1.0}, {"x": 2.0, "y": 0.5}
    assert merge_max(merge_max(None, a), b) == merge_max(merge_max(None, b), a) == {"x": 2.0, "y": 0.5}


def test_add_messages_appends_replaces_by_id_and_removes():
    msgs = add_messages([HumanMessage("a", id="1")], [AIMessage("b", id="2")])
    msgs = add_messages(msgs, [HumanMessage("A!", id="1")])
    assert [m.content for m in msgs] == ["A!", "b"]
    assert [m.content for m in add_messages(msgs, [RemoveMessage(id="2")])] == ["A!"]


def test_operator_add_reducer_concatenates_in_graph():
    class S(TypedDict):
        items: Annotated[list[int], operator.add]

    g = StateGraph(S)
    g.add_node("a", lambda s: {"items": [1]})
    g.add_node("b", lambda s: {"items": [2]})
    g.add_edge(START, "a")
    g.add_edge(START, "b")
    g.add_edge("a", END)
    g.add_edge("b", END)
    assert sorted(g.compile().invoke({"items": [0]})["items"]) == [0, 1, 2]


def test_parallel_write_without_reducer_is_an_error():
    with pytest.raises(InvalidUpdateError):
        build_conflicting_graph().invoke({"category": ""})


def test_recursion_limit_stops_a_runaway_loop():
    with pytest.raises(GraphRecursionError):
        build_runaway_graph().invoke({"n": 0}, {"recursion_limit": 5})


def test_graph_structure_lists_every_conditional_target():
    edges = {(e.source, e.target) for e in build_graph().get_graph().edges}
    assert {("classify", "refund_start"), ("classify", "search"), ("classify", "escalate")} <= edges


def test_default_recursion_limit_is_too_high_to_protect_a_model_loop():
    """The guide says so; if an upgrade changes the default, this test asks for a new sentence."""
    with pytest.raises(GraphRecursionError, match="Recursion limit of 10007 reached"):
        build_runaway_graph().invoke({"n": 0})
