"""Lesson 04 demo: memory per thread, a restart, history, replay and a fork.

Author: Animesh Kumar Dubey

Run: PYTHONPATH=.:04-memory-and-checkpoints python -m memory_checkpoints.demo   (from ai/agents)
"""

from __future__ import annotations

from typing import Any

from langchain_core.messages import HumanMessage
from langgraph.checkpoint.memory import InMemorySaver

from agentkit.trace import trace
from memory_checkpoints.chat import build_chat, thread


def last_reply(out: dict) -> str:
    return str(out["messages"][-1].content)


def run_demo() -> dict[str, Any]:
    saver = InMemorySaver()
    chat = build_chat(saver)
    ada = thread("ada")
    result: dict[str, Any] = {}

    # 1. Memory: the second call sends ONLY the new message.
    chat.invoke({"messages": [HumanMessage("My name is Ada", id="h1")]}, ada)
    result["same_thread"] = last_reply(chat.invoke({"messages": [HumanMessage("What is my name?", id="h2")]}, ada))

    # 2. Isolation: another thread knows nothing.
    result["other_thread"] = last_reply(chat.invoke({"messages": [HumanMessage("What is my name?")]}, thread("bob")))

    # 3. "Restart": a brand-new graph object over the same saver picks the thread up.
    restarted = build_chat(saver)
    result["after_restart"] = last_reply(restarted.invoke({"messages": [HumanMessage("And my name?", id="h3")]}, ada))

    # 4. History: one checkpoint per step, newest first. step -1 is the empty input.
    history = list(chat.get_state_history(ada))
    result["history"] = [
        {"step": s.metadata["step"], "source": s.metadata["source"], "next": list(s.next), "messages": len(s.values.get("messages", []))}
        for s in history
    ]

    # 5. Replay: re-run from the checkpoint taken when turn 2's input arrived.
    #    Steps after it execute again (the model is called again); earlier ones do not.
    turn2_input = next(s for s in history if s.metadata["source"] == "input" and s.metadata["step"] == 2)
    replayed = chat.invoke(None, turn2_input.config)
    result["replay"] = trace(replayed["messages"])

    # 6. Fork: go back to just before the model answered turn 1, edit the human
    #    message (same id = replace), and run from there. A new branch is created
    #    on the same thread; the old branch stays in history.
    before_first_answer = next(s for s in history if s.metadata["step"] == 0)
    fork = chat.update_state(before_first_answer.config, {"messages": [HumanMessage("My name is Grace", id="h1")]})
    chat.invoke(None, fork)
    forked = chat.invoke({"messages": [HumanMessage("What is my name?", id="h4")]}, ada)
    result["fork"] = trace(forked["messages"])
    result["history_after_fork"] = len(list(chat.get_state_history(ada)))

    # 7. Bounded memory: only the last 2 messages survive in the checkpoint.
    short = build_chat(InMemorySaver(), keep_last=2)
    t = thread("short")
    short.invoke({"messages": [HumanMessage("My name is Lin")]}, t)
    out = short.invoke({"messages": [HumanMessage("hello")]}, t)
    out = short.invoke({"messages": [HumanMessage("What is my name?")]}, t)
    result["trimmed"] = {"reply": last_reply(out), "kept": len(out["messages"])}
    return result


def main() -> None:
    r = run_demo()
    print(f"== same thread:  {r['same_thread']}")
    print(f"== other thread: {r['other_thread']}")
    print(f"== after restart: {r['after_restart']}")
    print("== history (newest first)")
    for h in r["history"]:
        print(f"  step={h['step']:>2} source={h['source']:<6} next={h['next']} messages={h['messages']}")
    print(f"== replay from turn 2 input: {r['replay'][-1]['content']}")
    print(f"== fork (Ada -> Grace), latest on thread: {r['fork'][-1]['content']}")
    print(f"== checkpoints on thread after fork: {r['history_after_fork']}")
    print(f"== keep_last=2: {r['trimmed']}")


if __name__ == "__main__":
    main()
