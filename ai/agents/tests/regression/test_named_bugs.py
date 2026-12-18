"""Named bug regressions: each test pins one mistake that was made (or is easy to
make) while writing these lessons, so it cannot come back silently.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest
from langchain_core.messages import AIMessage, HumanMessage, ToolMessage

pytestmark = pytest.mark.regression


def unanswered_tool_calls(messages) -> set[str]:
    asked = {c["id"] for m in messages if isinstance(m, AIMessage) for c in m.tool_calls}
    return asked - {m.tool_call_id for m in messages if isinstance(m, ToolMessage)}


def test_bug_01_loop_detection_left_a_tool_call_without_result():
    """First version returned on the duplicate call before answering it: the transcript
    ended with a tool call and no result, which providers reject on the next request."""
    from agent_loop.demo import make_tools
    from agent_loop.fakes import EchoLoopModel
    from agent_loop.loop import run_agent

    msgs = run_agent(EchoLoopModel(), make_tools(0), "x").messages
    assert msgs[-1].role == "tool" and msgs[-1].is_error


def test_bug_04_fork_without_the_original_message_id_appends_instead_of_replacing():
    """update_state merges through the reducer: a new message without the old id is
    APPENDED, so the 'edited' history still contains the original message."""
    from memory_checkpoints.chat import build_chat, thread

    chat = build_chat()
    chat.invoke({"messages": [HumanMessage("My name is Ada", id="h1")]}, thread("t"))
    before = next(s for s in chat.get_state_history(thread("t")) if s.metadata["step"] == 0)
    wrong = chat.update_state(before.config, {"messages": [HumanMessage("My name is Grace")]})
    right = chat.update_state(before.config, {"messages": [HumanMessage("My name is Grace", id="h1")]})
    assert [m.content for m in chat.get_state(wrong).values["messages"]] == ["My name is Ada", "My name is Grace"]
    assert [m.content for m in chat.get_state(right).values["messages"]] == ["My name is Grace"]


def test_bug_05_edited_arguments_must_show_in_the_transcript():
    """Running edited args while keeping the model's original AI message makes the
    audit trail lie about what ran."""
    from langgraph.types import Command

    from human_approval.approval import LEDGER, ask, build_graph

    LEDGER.clear()
    g, cfg = build_graph(), {"configurable": {"thread_id": "t"}}
    g.invoke(ask(), cfg, version="v2")
    g.invoke(Command(resume={"type": "edit", "args": {"order_id": "A100", "amount": 1.0}}), cfg, version="v2")
    out = g.invoke(Command(resume={"type": "reject"}), cfg, version="v2")
    ai = [m for m in out.value["messages"] if isinstance(m, AIMessage) and m.tool_calls][-1]
    assert ai.tool_calls[0]["args"]["amount"] == 1.0 and LEDGER == ["refund A100 1.00"]


def test_bug_05_tool_results_follow_call_order_even_when_one_is_rejected():
    """First version wrote rejections in the review node and results later, so the
    rejected (second) call's message came BEFORE the first call's result."""
    from langgraph.types import Command

    from human_approval.approval import ask, build_graph

    g, cfg = build_graph(), {"configurable": {"thread_id": "t"}}
    g.invoke(ask(), cfg, version="v2")
    g.invoke(Command(resume={"type": "approve"}), cfg, version="v2")
    out = g.invoke(Command(resume={"type": "reject"}), cfg, version="v2")
    assert [m.tool_call_id for m in out.value["messages"] if isinstance(m, ToolMessage)] == ["c1", "c2", "c3"]


def test_bug_06_static_edge_after_a_specialist_ran_the_supervisor_in_parallel():
    """add_edge("shipping", "supervisor") plus a handoff Command(goto="billing")
    scheduled BOTH next step, and both wrote `hops`: InvalidUpdateError."""
    from multi_agent.team import ask, build_team

    steps: dict[int, list[str]] = {}
    for event in build_team().stream(ask("My order is late and I want a refund"), stream_mode="debug"):
        if event["type"] == "task":
            steps.setdefault(event["step"], []).append(event["payload"]["name"])
    assert all(len(names) == 1 for names in steps.values()), steps


def test_bug_06_handoff_tool_could_not_see_the_parent_hop_counter():
    """create_agent's default state has no `hops`; InjectedState then read 0 and the
    counter restarted at every handoff, so the hop limit never triggered."""
    from multi_agent.team import ask, build_team

    assert build_team().invoke(ask("My order is late and I want a refund"))["hops"] == 2


def test_bug_06_supervisor_ended_every_follow_up_turn():
    """The supervisor looked at the whole thread for a specialist answer, so on a
    checkpointed thread every later question finished without an answer."""
    from langgraph.checkpoint.memory import InMemorySaver

    from multi_agent.team import ask, build_team

    team, cfg = build_team(checkpointer=InMemorySaver()), {"configurable": {"thread_id": "t"}}
    team.invoke(ask("Where is my order?"), cfg)
    out = team.invoke(ask("Where is it now?"), cfg)
    assert out["messages"][-1].type == "ai" and out["messages"][-1].name == "shipping"


def test_bug_06_drawing_the_team_graph():
    """Declaring "supervisor" both in destinations=... and as a conditional-edge target
    crashes get_graph() in langgraph 1.3.4 (TypeError: str < None)."""
    from multi_agent.team import build_team

    assert "supervisor" in build_team().get_graph().draw_mermaid()


def test_bug_08_sandbox_prefix_check_on_the_raw_string():
    """`path.startswith("/srv/reports")` accepts /srv/reports-evil and anything with
    '..' after the prefix. Normalise first, compare with a trailing slash."""
    from agent_safety.policy import ToolPolicy

    policy = ToolPolicy(allowed=frozenset({"read_file"}))
    assert not policy.validate("read_file", {"path": "/srv/reports-evil/x"}).allowed
    assert not policy.validate("read_file", {"path": "a/../../../etc/shadow"}).allowed
    assert policy.validate("read_file", {"path": "a/../b.txt"}).allowed


def test_bug_08_budget_stop_must_not_leave_the_last_tool_call_unanswered():
    from agent_safety.agent import ask, build_agent, endless_reader_policy
    from agent_safety.policy import Budget
    from agentkit.fakes import RuleChatModel

    out = build_agent(RuleChatModel(policy=endless_reader_policy), budget=Budget(max_tokens=150, max_steps=20)).invoke(ask("x"))
    assert unanswered_tool_calls(out["messages"]) == set()
