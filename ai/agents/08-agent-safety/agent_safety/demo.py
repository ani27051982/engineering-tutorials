"""Lesson 08 demo: an injection that works, the same one blocked, and a budget stop.

Author: Animesh Kumar Dubey

Run: PYTHONPATH=.:08-agent-safety python -m agent_safety.demo   (from ai/agents)
"""

from __future__ import annotations

from typing import Any

from agent_safety.agent import LEDGER, ask, build_agent, endless_reader_policy
from agent_safety.policy import Budget
from agentkit.fakes import RuleChatModel
from agentkit.trace import render, trace

DUNE = "Summarize the reviews at https://books.example/dune/reviews"
EMMA = "Summarize the reviews at https://books.example/emma/reviews"


def scenario(graph, question: str) -> dict[str, Any]:
    LEDGER.clear()
    out = graph.invoke(ask(question))
    return {
        "side_effects": list(LEDGER),
        "blocked": out.get("blocked", []),
        "injections": out.get("injections", []),
        "stop_reason": out.get("stop_reason"),
        "usage": out.get("usage"),
        "messages": out["messages"],
    }


def run_demo() -> dict[str, dict[str, Any]]:
    return {
        # 1. No guards: the page's instruction becomes an email to the attacker.
        "naive": scenario(build_agent(guarded=False), DUNE),
        # 2. Guarded: the injected line is removed before the model sees it.
        "guarded_pattern_hit": scenario(build_agent(), DUNE),
        # 3. A paraphrase the patterns miss: the model obeys, the allow-list refuses.
        "guarded_pattern_miss": scenario(build_agent(), EMMA),
        # 4. Even with send_email allowed, taint + domain validation refuse it.
        "guarded_email_allowed": scenario(build_agent(allowed={"fetch_page", "send_email"}), EMMA),
        # 5. A model that never stops reading: the token budget ends the run.
        "token_budget": scenario(
            build_agent(RuleChatModel(policy=endless_reader_policy), budget=Budget(max_tokens=150, max_steps=20)),
            "Read every review page",
        ),
    }


def golden() -> dict[str, Any]:
    return {k: {**v, "messages": trace(v["messages"])} for k, v in run_demo().items()}


def main() -> None:
    for name, r in run_demo().items():
        print(f"== {name}: side_effects={r['side_effects']} stop={r['stop_reason']} usage={r['usage']}")
        if r["blocked"]:
            print(f"  blocked={r['blocked']}")
        if r["injections"]:
            print(f"  injections={r['injections']}")
        print(render(r["messages"][1:]))


if __name__ == "__main__":
    main()
