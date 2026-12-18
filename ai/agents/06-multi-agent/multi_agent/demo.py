"""Lesson 06 demo: supervisor routing, a handoff, and the hop limit.

Author: Animesh Kumar Dubey

Run: PYTHONPATH=.:06-multi-agent python -m multi_agent.demo   (from ai/agents)
"""

from __future__ import annotations

from typing import Any

from agentkit.fakes import RuleChatModel
from agentkit.trace import render, trace
from multi_agent.team import ask, build_team, ping_pong_policy

LATE_AND_REFUND = "My order A100 is late and I want a refund for the delay"


def run_demo() -> dict[str, dict[str, Any]]:
    runs: dict[str, dict[str, Any]] = {}
    for name, question, team in [
        ("handoff", LATE_AND_REFUND, build_team()),
        ("billing_only", "Please refund the charge on A100", build_team()),
        ("ping_pong", "Where is my order A100?", build_team(
            shipping_model=RuleChatModel(policy=ping_pong_policy("ship", "billing")),
            billing_model=RuleChatModel(policy=ping_pong_policy("bill", "shipping")),
            max_hops=3,
        )),
    ]:
        out = team.invoke(ask(question))
        runs[name] = {"route_log": out["route_log"], "hops": out["hops"], "messages": out["messages"]}
    return runs


def golden() -> dict[str, Any]:
    return {k: {**v, "messages": trace(v["messages"])} for k, v in run_demo().items()}


def main() -> None:
    for name, r in run_demo().items():
        print(f"== {name}: hops={r['hops']} route={r['route_log']}")
        print(render(r["messages"]))


if __name__ == "__main__":
    main()
