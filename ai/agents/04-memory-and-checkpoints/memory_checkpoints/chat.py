"""A chat graph whose memory lives in a checkpointer, not in the process.

Author: Animesh Kumar Dubey

`graph.compile(checkpointer=InMemorySaver())` makes LangGraph save a
*checkpoint* (all channel values + what runs next) after every step, keyed by
`config["configurable"]["thread_id"]`. Consequences:

- Memory: invoke again with the same thread_id and only the NEW message; the
  earlier ones are loaded from the last checkpoint.
- Isolation: another thread_id starts empty.
- History: `get_state_history(config)` lists every checkpoint, newest first.
- Time travel: invoke with an older `checkpoint_id` to *replay* from there, or
  `update_state(old_config, values)` to *fork* a new branch from it. Neither
  deletes anything: history is append-only and branches share their parents.

InMemorySaver is for tests and demos (lost on restart, one process). In
production use a durable saver (langgraph-checkpoint-postgres / -sqlite); the
graph code does not change.
"""

from __future__ import annotations

import re

from langchain_core.messages import BaseMessage, RemoveMessage
from langgraph.checkpoint.base import BaseCheckpointSaver
from langgraph.checkpoint.memory import InMemorySaver
from langgraph.graph import START, MessagesState, StateGraph

from agentkit.fakes import RuleChatModel, last_human

NAME = re.compile(r"my name is (\w+)", re.IGNORECASE)


def memory_policy(messages: list[BaseMessage]) -> str:
    """Stand-in LLM that can only 'remember' what is in the messages it is given."""
    text = last_human(messages)
    if m := NAME.search(text):
        return f"Nice to meet you, {m.group(1)}."
    if "my name" in text.lower():
        for msg in reversed(messages):
            if msg.type == "human" and (m := NAME.search(str(msg.content))):
                return f"Your name is {m.group(1)}."
        return "I do not know your name yet."
    return f"You said: {text}"


def build_chat(
    checkpointer: BaseCheckpointSaver | None = None,
    model: RuleChatModel | None = None,
    *,
    keep_last: int | None = None,
):
    """`keep_last` bounds memory: older messages are deleted from the checkpoint
    with `RemoveMessage`. Without it a long thread grows until it overflows the
    model's context window (and your bill)."""
    if keep_last is not None and keep_last < 1:
        raise ValueError("keep_last must be at least 1")  # messages[:-0] is empty: 0 would trim nothing
    llm = model or RuleChatModel(policy=memory_policy, name_tag="memory")

    def chatbot(state: MessagesState) -> MessagesState:
        return {"messages": [llm.invoke(state["messages"])]}

    def trim(state: MessagesState) -> MessagesState:
        assert keep_last is not None
        old = state["messages"][:-keep_last]
        return {"messages": [RemoveMessage(id=m.id) for m in old if m.id]}

    g = StateGraph(MessagesState)
    g.add_node("chatbot", chatbot)
    g.add_edge(START, "chatbot")
    if keep_last is not None:
        g.add_node("trim", trim)
        g.add_edge("chatbot", "trim")
    return g.compile(checkpointer=checkpointer if checkpointer is not None else InMemorySaver())


def thread(thread_id: str, checkpoint_id: str | None = None) -> dict:
    cfg: dict = {"configurable": {"thread_id": thread_id}}
    if checkpoint_id:
        cfg["configurable"]["checkpoint_id"] = checkpoint_id
    return cfg
