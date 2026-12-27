"""Lesson 01 demo: one healthy run and two runs stopped by guards.

Author: Animesh Kumar Dubey

Run: PYTHONPATH=.:01-agent-loop python -m agent_loop.demo   (from ai/agents)
"""

from __future__ import annotations

from typing import Any

from agent_loop.fakes import CuriousModel, EchoLoopModel, ScriptedModel, ask, say
from agent_loop.loop import RunResult, Tool, TransientToolError, run_agent

ORDERS = {"A100": {"status": "delivered", "total": 42.5}, "A101": {"status": "shipped", "total": 10.0}}


def make_tools(flaky_failures: int = 1) -> list[Tool]:
    """get_order fails `flaky_failures` times first, like a cold cache or a 503."""
    state = {"failures_left": flaky_failures}

    def get_order(order_id: str) -> dict[str, Any]:
        if state["failures_left"] > 0:
            state["failures_left"] -= 1
            raise TransientToolError("orders service timed out")
        if order_id not in ORDERS:
            raise KeyError(f"no order {order_id}")
        return {"order_id": order_id, **ORDERS[order_id]}

    def refund_quote(total: float, percent: int) -> str:
        if not 0 < percent <= 100:
            raise ValueError("percent must be in 1..100")
        return f"{total * percent / 100:.2f}"

    return [
        Tool("get_order", "Fetch an order by id.", {"order_id": str}, get_order),
        Tool("refund_quote", "Refund amount for a percentage.", {"total": float, "percent": int}, refund_quote),
    ]


def healthy_script() -> ScriptedModel:
    return ScriptedModel([
        ask(("c1", "get_order", {"order_id": "A100"})),            # transient failure, retried inside the loop
        ask(("c2", "refund_quote", {"total": 42.5, "percent": "50"})),  # wrong type: error result
        ask(("c3", "refund_quote", {"total": 42.5, "percent": 500})),   # tool raises ValueError
        ask(("c4", "refund_quote", {"total": 42.5, "percent": 50})),    # fixed
        say("Order A100 was delivered; a 50% refund would be 21.25."),
    ])


def run_demo() -> dict[str, RunResult]:
    return {
        "healthy": run_agent(healthy_script(), make_tools(), "Can I get half of order A100 refunded?", sleep=lambda _s: None),
        "loop_detected": run_agent(EchoLoopModel(), make_tools(0), "Status of A100?"),
        "max_steps": run_agent(CuriousModel(), make_tools(0), "Check every order", max_steps=3),
    }


def main() -> None:
    for name, result in run_demo().items():
        print(f"== {name}: stop={result.stop_reason.value} steps={result.steps} tool_calls={result.tool_calls_made}")
        for m in result.messages[1:]:
            calls = "; ".join(f"-> {c.name}({c.args})" for c in m.tool_calls)
            flag = "[error] " if m.is_error else ""
            print(f"  {m.role:<10} {flag}{m.content}{calls}")
        print(f"  answer: {result.answer}")


if __name__ == "__main__":
    main()
