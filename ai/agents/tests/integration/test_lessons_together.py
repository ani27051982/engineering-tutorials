"""Integration: the hand-written loop (01) vs create_agent (02), memory for the
prebuilt agent (02 + 04), and safety policy applied to a plan (07 + 08).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest
from langchain_core.messages import ToolMessage
from langchain_core.tools import tool
from langgraph.checkpoint.memory import InMemorySaver

from agent_loop.fakes import ScriptedModel, ask, say
from agent_loop.loop import StopReason, Tool, run_agent
from agent_safety.policy import Budget, ToolPolicy
from agentkit.fakes import RuleChatModel, ScriptedChatModel, call_tools, tool_call, tool_results
from langchain.agents import create_agent
from plan_execute.workflow import EXECUTORS, Plan, planner_policy
from react_agent.agent import build_agent

pytestmark = pytest.mark.integration


def test_hand_written_loop_and_create_agent_produce_the_same_tool_results():
    def lookup(order_id: str) -> str:
        return f"{order_id}: shipped"

    plain = run_agent(
        ScriptedModel([ask(("c1", "lookup", {"order_id": "A1"})), ask(("c2", "lookup", {"order_id": "A2"})), say("done")]),
        [Tool("lookup", "Look up.", {"order_id": str}, lookup)],
        "status?",
    )
    framework = create_agent(
        ScriptedChatModel.from_replies([
            call_tools(tool_call("lookup", {"order_id": "A1"}, "c1")),
            call_tools(tool_call("lookup", {"order_id": "A2"}, "c2")),
            "done",
        ]),
        [tool(lookup, description="Look up.")],
    ).invoke({"messages": [{"role": "user", "content": "status?"}]})

    assert plain.stop_reason is StopReason.FINAL_ANSWER
    assert [m.content for m in plain.messages if m.role == "tool"] == [
        m.content for m in framework["messages"] if isinstance(m, ToolMessage)
    ]
    assert plain.answer == framework["messages"][-1].content


def test_prebuilt_agent_with_checkpointer_remembers_earlier_tool_results():
    def policy(messages):
        results = tool_results(messages)
        if "c1" not in results:
            return call_tools(tool_call("lookup_order", {"order_id": "A101"}, "c1"))
        n = sum(1 for m in messages if m.type == "ai")
        return call_tools(tool_call("SupportAnswer", {"order_id": "A101", "status": "shipped"}, f"done{n}"))

    model = RuleChatModel(policy=policy)
    agent = build_agent(model, checkpointer=InMemorySaver())
    cfg = {"configurable": {"thread_id": "support-1"}}
    agent.invoke({"messages": [{"role": "user", "content": "Where is A101?"}]}, cfg)
    calls_after_first = model.calls
    out = agent.invoke({"messages": [{"role": "user", "content": "And again?"}]}, cfg)
    # Second turn: the earlier lookup is in the checkpoint, so no new lookup call.
    assert model.calls == calls_after_first + 1
    assert out["structured_response"].status == "shipped"
    assert sum(isinstance(m, ToolMessage) and m.name == "lookup_order" for m in out["messages"]) == 1


def test_safety_policy_vets_a_plan_before_the_executor_runs_it():
    plan = RuleChatModel(policy=planner_policy).with_structured_output(Plan).invoke("ship 3 books to canada")
    read_only = ToolPolicy(allowed=frozenset({"search_docs"}))
    verdicts = [read_only.check(s.tool, {}, tainted=False) for s in plan.steps]
    assert [v.allowed for v in verdicts] == [True, False]

    budget = Budget(max_steps=1)
    ran = []
    for step, verdict in zip(plan.steps, verdicts, strict=True):
        if not verdict.allowed or budget.before_call():
            continue
        budget.record({"input_tokens": 5, "output_tokens": 5})
        ran.append(EXECUTORS[step.tool](step.input))
    assert len(ran) == 1 and ran[0].endswith("[source: rates.md]")
