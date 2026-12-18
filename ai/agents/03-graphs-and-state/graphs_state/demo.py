"""Lesson 03 demo: three tickets take three different paths through one graph.

Author: Animesh Kumar Dubey

Run: PYTHONPATH=.:03-graphs-and-state python -m graphs_state.demo   (from ai/agents)
"""

from __future__ import annotations

from typing import Any

from langgraph.errors import GraphRecursionError, InvalidUpdateError

from agentkit.trace import render, trace
from graphs_state.graph import build_conflicting_graph, build_graph, build_runaway_graph

TICKETS = {
    "refund": "I want my money back for order A100",
    "research": "How do I export my reading list?",
    "other": "Your site is slow today",
}


def run_demo() -> dict[str, Any]:
    graph = build_graph()
    runs = {}
    for name, text in TICKETS.items():
        out = graph.invoke({"messages": [{"role": "user", "content": text}]})
        runs[name] = {
            "category": out["category"],
            "decision": out["decision"],
            "findings": out.get("findings", []),
            "scores": out.get("scores", {}),
            "messages": out["messages"],
        }
    return runs


def gotchas() -> dict[str, str]:
    seen = {}
    try:
        build_conflicting_graph().invoke({"category": ""})
    except InvalidUpdateError as exc:
        seen["no_reducer_parallel_write"] = type(exc).__name__
    try:
        build_runaway_graph().invoke({"n": 0}, {"recursion_limit": 5})
    except GraphRecursionError as exc:
        seen["runaway_loop"] = type(exc).__name__
    return seen


def golden() -> dict[str, Any]:
    runs = run_demo()
    for r in runs.values():
        r["messages"] = trace(r["messages"])
    return {"runs": runs, "gotchas": gotchas()}


def main() -> None:
    for name, r in run_demo().items():
        print(f"== {name}: category={r['category']} decision={r['decision']}")
        print(f"  findings={r['findings']}")
        print(f"  scores={r['scores']}")
        print(render(r["messages"]))
    print(f"== gotchas: {gotchas()}")


if __name__ == "__main__":
    main()
