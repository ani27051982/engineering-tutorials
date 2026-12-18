"""Lesson 05 demo: approve, edit, reject, and what really happened.

Author: Animesh Kumar Dubey

Run: PYTHONPATH=.:05-human-approval python -m human_approval.demo   (from ai/agents)
"""

from __future__ import annotations

from typing import Any

from langgraph.types import Command

from agentkit.trace import render, trace
from human_approval.approval import LEDGER, REVIEW_ENTRIES, ask, build_graph


def scenario(decisions: list[dict], thread_id: str) -> dict[str, Any]:
    LEDGER.clear()
    REVIEW_ENTRIES.clear()
    graph = build_graph()
    cfg = {"configurable": {"thread_id": thread_id}}
    out = graph.invoke(ask(), cfg, version="v2")
    asked = []
    for decision in decisions:
        # One pending interrupt at a time; its value is what a reviewer UI would show.
        assert len(out.interrupts) == 1, out.interrupts
        asked.append(out.interrupts[0].value["action"])
        out = graph.invoke(Command(resume=decision), cfg, version="v2")
    assert not out.interrupts
    return {
        "asked": asked,
        "ledger": list(LEDGER),
        "review_node_entries": len(REVIEW_ENTRIES),
        "messages": out.value["messages"],
    }


def run_demo() -> dict[str, dict[str, Any]]:
    return {
        "approve_both": scenario([{"type": "approve"}, {"type": "approve"}], "t-approve"),
        "edit_refund": scenario(
            [{"type": "edit", "args": {"order_id": "A100", "amount": 20.0}}, {"type": "approve"}], "t-edit"
        ),
        "reject_email": scenario([{"type": "approve"}, {"type": "reject", "reason": "customer asked for no email"}], "t-reject"),
    }


def golden() -> dict[str, Any]:
    return {k: {**v, "messages": trace(v["messages"])} for k, v in run_demo().items()}


def main() -> None:
    for name, r in run_demo().items():
        print(f"== {name}: asked={r['asked']} review_node_entries={r['review_node_entries']}")
        print(f"  ledger={r['ledger']}")
        print(render(r["messages"][1:]))


if __name__ == "__main__":
    main()
