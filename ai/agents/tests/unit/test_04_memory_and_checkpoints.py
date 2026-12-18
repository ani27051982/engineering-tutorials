"""Unit tests for lesson 04: checkpointers, threads, history, replay and fork.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest
from langchain_core.messages import HumanMessage
from langgraph.checkpoint.memory import InMemorySaver

from agentkit.fakes import RuleChatModel
from memory_checkpoints.chat import build_chat, memory_policy, thread
from memory_checkpoints.demo import run_demo

pytestmark = pytest.mark.unit


def say(graph, text, tid="t", **kw):
    return graph.invoke({"messages": [HumanMessage(text, **kw)]}, thread(tid))


def test_policy_without_memory_does_not_know():
    assert memory_policy([HumanMessage("What is my name?")]) == "I do not know your name yet."


def test_same_thread_remembers_and_model_sees_full_history():
    model = RuleChatModel(policy=memory_policy)
    seen: list[int] = []
    original = model.policy
    model.policy = lambda msgs: (seen.append(len(msgs)), original(msgs))[1]
    chat = build_chat(model=model)
    say(chat, "My name is Ada")
    out = say(chat, "What is my name?")
    assert out["messages"][-1].content == "Your name is Ada."
    assert seen == [1, 3]


def test_threads_are_isolated():
    chat = build_chat()
    say(chat, "My name is Ada", "a")
    assert say(chat, "What is my name?", "b")["messages"][-1].content == "I do not know your name yet."


def test_new_graph_over_same_saver_resumes_thread():
    saver = InMemorySaver()
    say(build_chat(saver), "My name is Ada")
    assert say(build_chat(saver), "my name?")["messages"][-1].content == "Your name is Ada."


def test_without_checkpointer_a_thread_id_does_nothing():
    from langgraph.graph import START, MessagesState, StateGraph

    g = StateGraph(MessagesState)
    g.add_node("bot", lambda s: {"messages": [RuleChatModel(policy=memory_policy).invoke(s["messages"])]})
    g.add_edge(START, "bot")
    stateless = g.compile()  # no checkpointer
    stateless.invoke({"messages": [HumanMessage("My name is Ada")]}, thread("t"))
    out = stateless.invoke({"messages": [HumanMessage("What is my name?")]}, thread("t"))
    assert out["messages"][-1].content == "I do not know your name yet."


def test_history_is_newest_first_with_one_checkpoint_per_step():
    chat = build_chat()
    say(chat, "My name is Ada")
    history = list(chat.get_state_history(thread("t")))
    assert [(s.metadata["step"], s.metadata["source"], s.next) for s in history] == [
        (1, "loop", ()), (0, "loop", ("chatbot",)), (-1, "input", ("__start__",)),
    ]
    assert history[0].parent_config == history[1].config


def test_get_state_on_unknown_thread_is_empty():
    snap = build_chat().get_state(thread("nobody"))
    assert snap.values == {} and snap.next == ()


def test_replay_and_fork_do_not_delete_history():
    r = run_demo()
    assert r["replay"][-1]["content"] == "Your name is Ada."
    assert r["fork"][1]["content"] == "Nice to meet you, Grace."
    assert r["fork"][-1]["content"] == "Your name is Grace."
    assert r["history_after_fork"] > len(r["history"])


def test_fork_from_checkpoint_with_update_state_marks_source_update():
    chat = build_chat()
    say(chat, "My name is Ada", id="h1")
    before = next(s for s in chat.get_state_history(thread("t")) if s.metadata["step"] == 0)
    fork = chat.update_state(before.config, {"messages": [HumanMessage("My name is Grace", id="h1")]})
    snap = chat.get_state(fork)
    assert snap.metadata["source"] == "update" and snap.next == ("chatbot",)
    assert [m.content for m in snap.values["messages"]] == ["My name is Grace"]


def test_keep_last_trims_the_checkpoint():
    chat = build_chat(keep_last=2)
    say(chat, "My name is Lin")
    say(chat, "hello")  # pushes the introduction out of the 2-message window
    out = say(chat, "What is my name?")
    assert len(out["messages"]) == 2
    assert out["messages"][-1].content == "I do not know your name yet."  # forgotten by design
