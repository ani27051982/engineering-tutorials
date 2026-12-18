"""Lesson 07 demo: accepted after one critique, and a run that spends its budget.

Author: Animesh Kumar Dubey

Run: PYTHONPATH=.:07-plan-execute-reflect python -m plan_execute.demo   (from ai/agents)
"""

from __future__ import annotations

from typing import Any

from agentkit.fakes import RuleChatModel
from plan_execute.workflow import build_workflow, stubborn_writer_policy, task

GOAL = "How much does shipping 3 books to Canada cost?"
KEYS = ("plan", "results", "draft", "critiques", "attempts", "status")


def run_demo() -> dict[str, dict[str, Any]]:
    good = build_workflow().invoke(task(GOAL))
    stubborn = build_workflow(writer=RuleChatModel(policy=stubborn_writer_policy)).invoke(task(GOAL, max_attempts=2))
    return {
        "accepted_after_retry": {k: good.get(k) for k in KEYS},
        "budget_exhausted": {k: stubborn.get(k) for k in KEYS},
    }


def golden() -> dict[str, Any]:
    return run_demo()


def main() -> None:
    for name, r in run_demo().items():
        print(f"== {name}: status={r['status']} attempts={r['attempts']}")
        print(f"  plan={[(s['tool'], s['input']) for s in r['plan']]}")
        for line in r["results"]:
            print(f"  {line}")
        print(f"  critiques={r['critiques']}")
        print(f"  final draft: {r['draft']}")


if __name__ == "__main__":
    main()
