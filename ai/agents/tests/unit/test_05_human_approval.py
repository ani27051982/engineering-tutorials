"""Unit tests for lesson 05: interrupt() before risky tools, Command(resume=...).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest
from langgraph.errors import is_invalid_resume
from langgraph.types import Command
from pydantic import ValidationError

from human_approval.approval import LEDGER, REVIEW_ENTRIES, ask, build_graph
from human_approval.prebuilt import build_prebuilt_agent

pytestmark = pytest.mark.unit


@pytest.fixture(autouse=True)
def clean():
    LEDGER.clear()
    REVIEW_ENTRIES.clear()


def cfg(tid: str = "t") -> dict:
    return {"configurable": {"thread_id": tid}}


def test_safe_tool_runs_without_asking_and_risky_tool_pauses():
    graph = build_graph()
    out = graph.invoke(ask(), cfg(), version="v2")
    assert len(out.interrupts) == 1
    payload = out.interrupts[0].value
    assert payload["action"] == "issue_refund" and payload["args"] == {"order_id": "A100", "amount": 42.5}
    assert LEDGER == []  # nothing irreversible happened yet
    assert graph.get_state(cfg()).next == ("review",)


def test_interrupt_carries_a_json_schema_for_the_reviewer_ui():
    out = build_graph().invoke(ask(), cfg(), version="v2")
    schema = out.interrupts[0].response_schema
    assert schema["properties"]["type"]["enum"] == ["approve", "reject", "edit"]


def test_invalid_resume_is_rejected_and_can_be_answered_again():
    graph = build_graph()
    graph.invoke(ask(), cfg(), version="v2")
    with pytest.raises(ValidationError) as info:
        graph.invoke(Command(resume={"type": "maybe"}), cfg(), version="v2")
    assert is_invalid_resume(info.value)
    out = graph.invoke(Command(resume={"type": "approve"}), cfg(), version="v2")
    assert out.interrupts[0].value["action"] == "send_email"


def test_edit_changes_what_runs_and_rewrites_the_ai_message():
    graph = build_graph()
    graph.invoke(ask(), cfg(), version="v2")
    graph.invoke(Command(resume={"type": "edit", "args": {"order_id": "A100", "amount": 5}}), cfg(), version="v2")
    out = graph.invoke(Command(resume={"type": "approve"}), cfg(), version="v2")
    assert LEDGER[0] == "refund A100 5.00"
    calls = [m for m in out.value["messages"] if m.type == "ai" and m.tool_calls][-1].tool_calls
    assert calls[0]["args"] == {"order_id": "A100", "amount": 5}


def test_reject_returns_an_error_tool_message_and_skips_the_tool():
    graph = build_graph()
    graph.invoke(ask(), cfg(), version="v2")
    graph.invoke(Command(resume={"type": "reject", "reason": "fraud"}), cfg(), version="v2")
    out = graph.invoke(Command(resume={"type": "reject"}), cfg(), version="v2")
    assert LEDGER == []
    rejected = [m for m in out.value["messages"] if m.type == "tool" and m.status == "error"]
    assert [m.content for m in rejected] == ["Rejected by reviewer: fraud", "Rejected by reviewer: no reason given"]


def test_node_reruns_from_the_top_on_every_resume():
    graph = build_graph()
    graph.invoke(ask(), cfg(), version="v2")
    graph.invoke(Command(resume={"type": "approve"}), cfg(), version="v2")
    graph.invoke(Command(resume={"type": "approve"}), cfg(), version="v2")
    # turn 1 (lookup only): 1 entry; turn 2: initial + 2 resumes = 3 entries
    assert len(REVIEW_ENTRIES) == 4
    assert len(LEDGER) == 2  # but the irreversible work ran exactly once each


def test_threads_wait_independently():
    graph = build_graph()
    graph.invoke(ask(), cfg("a"), version="v2")
    graph.invoke(ask(), cfg("b"), version="v2")
    graph.invoke(Command(resume={"type": "approve"}), cfg("a"), version="v2")
    assert graph.get_state(cfg("a")).interrupts[0].value["action"] == "send_email"
    assert graph.get_state(cfg("b")).interrupts[0].value["action"] == "issue_refund"


def test_prebuilt_middleware_batches_both_calls_into_one_interrupt():
    agent = build_prebuilt_agent()
    out = agent.invoke({"messages": [{"role": "user", "content": "refund A100"}]}, cfg(), version="v2")
    requests = out.interrupts[0].value["action_requests"]
    assert [r["name"] for r in requests] == ["issue_refund", "send_email"]
    out = agent.invoke(
        Command(resume={"decisions": [{"type": "approve"}, {"type": "reject", "message": "no email"}]}),
        cfg(), version="v2",
    )
    assert LEDGER == ["refund A100 42.50"]
    assert out.value["messages"][-1].content.startswith("Done. Refund: refunded 42.50")
