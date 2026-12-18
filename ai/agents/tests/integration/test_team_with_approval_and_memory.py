"""Integration: supervisor + specialists (06) + checkpointer (04) + interrupt approval (05).

Author: Animesh Kumar Dubey

The refund tool inside the billing agent (a subgraph two levels below the
caller) asks for approval with lesson 05's `Decision` schema. The interrupt
bubbles up through the subgraph, the parent thread is checkpointed, and a
`Command(resume=...)` sent to the PARENT thread resumes deep inside billing.
"""

from __future__ import annotations

import pytest
from langgraph.checkpoint.memory import InMemorySaver
from langgraph.types import Command, interrupt

from human_approval.approval import Decision
from multi_agent.team import ask, build_team

pytestmark = pytest.mark.integration
QUESTION = "My order A100 is late and I want a refund for the delay"
GATE_CALLS: list[tuple[str, float]] = []


def approval_gate(order_id: str, amount: float) -> bool:
    GATE_CALLS.append((order_id, amount))  # runs again on resume (lesson 05, rule 1)
    decision: Decision = interrupt(
        {"action": "issue_refund", "args": {"order_id": order_id, "amount": amount}},
        response_schema=Decision,
    )
    return decision.type == "approve"


@pytest.fixture
def team():
    GATE_CALLS.clear()
    return build_team(refund_gate=approval_gate, checkpointer=InMemorySaver())


def cfg(tid: str) -> dict:
    return {"configurable": {"thread_id": tid}}


def test_interrupt_inside_a_specialist_pauses_the_whole_team(team):
    out = team.invoke(ask(QUESTION), cfg("t1"), version="v2")
    assert [i.value["action"] for i in out.interrupts] == ["issue_refund"]
    state = team.get_state(cfg("t1"), subgraphs=True)
    assert state.next == ("billing",)
    inner = state.tasks[0].state  # the billing subgraph's own checkpoint
    assert inner.next == ("tools",)


def test_approve_resumes_inside_billing_and_finishes(team):
    team.invoke(ask(QUESTION), cfg("t2"), version="v2")
    out = team.invoke(Command(resume={"type": "approve"}), cfg("t2"), version="v2")
    assert not out.interrupts
    assert out.value["route_log"] == ["supervisor->shipping", "handoff->billing", "finish"]
    assert "Refunded 4.25 on A100" in out.value["messages"][-1].content
    assert GATE_CALLS == [("A100", 4.25), ("A100", 4.25)]  # once to ask, once to resume


def test_reject_reaches_the_customer_answer(team):
    team.invoke(ask(QUESTION), cfg("t3"), version="v2")
    out = team.invoke(Command(resume={"type": "reject", "reason": "over limit"}), cfg("t3"), version="v2")
    assert "reviewer declined" in out.value["messages"][-1].content


def test_paused_threads_are_independent(team):
    team.invoke(ask(QUESTION), cfg("a"), version="v2")
    team.invoke(ask("Please refund the charge on A100"), cfg("b"), version="v2")
    team.invoke(Command(resume={"type": "approve"}), cfg("b"), version="v2")
    assert team.get_state(cfg("a")).next == ("billing",)
    assert team.get_state(cfg("b")).next == ()


def test_follow_up_turn_on_the_same_thread_is_routed_again(team):
    team.invoke(ask(QUESTION), cfg("t4"), version="v2")
    team.invoke(Command(resume={"type": "approve"}), cfg("t4"), version="v2")
    out = team.invoke(ask("thanks, where is it now?"), cfg("t4"), version="v2")
    assert out.value["route_log"] == [
        "supervisor->shipping", "handoff->billing", "finish",  # turn 1 (route_log appends)
        "supervisor->shipping", "finish",                      # turn 2
    ]
    assert out.value["hops"] == 1  # reset by ask(): a per-turn budget
    # 10 messages from turn 1, the new question, the shipping answer
    assert len(out.value["messages"]) == 12
    assert out.value["messages"][-1].name == "shipping"


def test_history_lets_us_rewind_to_before_the_approval(team):
    team.invoke(ask(QUESTION), cfg("t5"), version="v2")
    team.invoke(Command(resume={"type": "approve"}), cfg("t5"), version="v2")
    paused = next(s for s in team.get_state_history(cfg("t5")) if s.next == ("billing",) and s.interrupts)
    assert paused.interrupts[0].value["action"] == "issue_refund"


def test_streaming_with_subgraphs_shows_which_agent_is_working(team):
    namespaces = []
    for ns, _update in team.stream(ask("Please refund the charge on A100"), cfg("t6"), stream_mode="updates", subgraphs=True):
        root = ns[0].split(":")[0] if ns else "team"
        if not namespaces or namespaces[-1] != root:
            namespaces.append(root)
    assert namespaces == ["team", "billing", "team"]
