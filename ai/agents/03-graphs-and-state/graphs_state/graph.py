"""A ticket-triage graph that shows every core StateGraph feature once.

Author: Animesh Kumar Dubey

    START -> classify --(route)--> refund_start -> check_order  -+-> decide -> END
                         |                     +-> check_policy -+
                         |--(Send x N)--> search (one task per source) -> summarize -> END
                         +--> escalate -> END

State is a TypedDict. Each key is a *channel*; a node returns a partial dict
and LangGraph merges it into the channel:

- no annotation: last write wins, and two writes in the same step is an error
  (`InvalidUpdateError`), because LangGraph will not guess which one you meant;
- `Annotated[list, operator.add]`: concatenation, so parallel nodes can all append;
- `Annotated[list, add_messages]`: append, but replace a message with the same id
  and delete on `RemoveMessage`;
- `Annotated[dict, merge_max]`: any pure function (old, new) -> merged.
"""

from __future__ import annotations

import operator
from typing import Annotated, Literal, TypedDict

from langchain_core.messages import AIMessage, AnyMessage, BaseMessage
from langgraph.graph import END, START, StateGraph
from langgraph.graph.message import add_messages
from langgraph.types import Send

from agentkit.fakes import RuleChatModel, last_human

SOURCES = ["faq", "forum", "changelog"]


def merge_max(old: dict[str, float] | None, new: dict[str, float]) -> dict[str, float]:
    """Custom reducer: keep the highest score seen per key. Must be pure and order-free."""
    merged = dict(old or {})
    for key, value in new.items():
        merged[key] = max(value, merged.get(key, value))
    return merged


class TriageState(TypedDict, total=False):
    messages: Annotated[list[AnyMessage], add_messages]
    category: str                                   # last write wins
    findings: Annotated[list[str], operator.add]    # parallel-safe append
    scores: Annotated[dict[str, float], merge_max]  # custom reducer
    decision: str


class SearchTask(TypedDict):
    """Private input for one `search` task: Send can carry any payload, not the whole state."""

    source: str
    query: str


def classifier_policy(messages: list[BaseMessage]) -> str:
    """Stand-in for an LLM classifier: keyword rules, answers with one label."""
    text = last_human(messages).lower()
    if "refund" in text or "money back" in text:
        return "refund"
    if "how do i" in text or "how to" in text:
        return "research"
    return "other"


def build_graph(classifier: RuleChatModel | None = None):
    model = classifier or RuleChatModel(policy=classifier_policy, name_tag="classifier")

    def classify(state: TriageState) -> TriageState:
        label = str(model.invoke(state["messages"]).content).strip()
        return {"category": label, "messages": [AIMessage(f"category={label}", name="classifier")]}

    def route(state: TriageState) -> list[Send] | Literal["refund_start", "escalate"]:
        # A conditional edge returns the next node name(s), or Send packets for map-reduce.
        if state["category"] == "refund":
            return "refund_start"
        if state["category"] == "research":
            query = last_human(state["messages"])
            return [Send("search", {"source": s, "query": query}) for s in SOURCES]
        return "escalate"

    def refund_start(state: TriageState) -> TriageState:
        return {"findings": ["refund requested"]}

    # check_order and check_policy run in the SAME step (a "superstep"), in parallel.
    def check_order(state: TriageState) -> TriageState:
        return {"findings": ["order A100 delivered 3 days ago"], "scores": {"eligibility": 0.9}}

    def check_policy(state: TriageState) -> TriageState:
        return {"findings": ["policy: refunds within 30 days"], "scores": {"eligibility": 0.7, "risk": 0.1}}

    def decide(state: TriageState) -> TriageState:
        ok = state["scores"]["eligibility"] >= 0.8 and state["scores"].get("risk", 0) < 0.5
        decision = "approve_refund" if ok else "manual_review"
        return {"decision": decision, "messages": [AIMessage(f"decision={decision}", name="triage")]}

    def search(task: SearchTask) -> TriageState:
        return {"findings": [f"{task['source']}: 1 hit for '{task['query']}'"], "scores": {task["source"]: 0.5}}

    def summarize(state: TriageState) -> TriageState:
        hits = [f for f in state["findings"] if ": 1 hit" in f]
        return {"decision": "answer_from_docs", "messages": [AIMessage(f"found {len(hits)} sources", name="triage")]}

    def escalate(state: TriageState) -> TriageState:
        return {"decision": "escalate_to_human", "messages": [AIMessage("escalated", name="triage")]}

    g = StateGraph(TriageState)
    for name, fn in [
        ("classify", classify), ("refund_start", refund_start), ("check_order", check_order),
        ("check_policy", check_policy), ("decide", decide), ("search", search),
        ("summarize", summarize), ("escalate", escalate),
    ]:
        g.add_node(name, fn)
    g.add_edge(START, "classify")
    # `path_map` lists every possible target: it documents the graph and lets
    # `get_graph()` draw the branch without running it.
    g.add_conditional_edges("classify", route, ["refund_start", "search", "escalate"])
    g.add_edge("refund_start", "check_order")
    g.add_edge("refund_start", "check_policy")
    g.add_edge(["check_order", "check_policy"], "decide")  # join: waits for BOTH
    g.add_edge("search", "summarize")  # runs once, after every Send task finished
    g.add_edge("decide", END)
    g.add_edge("summarize", END)
    g.add_edge("escalate", END)
    return g.compile()


def build_conflicting_graph():
    """The gotcha: two parallel nodes write a key that has no reducer."""

    class S(TypedDict):
        category: str

    g = StateGraph(S)
    g.add_node("start", lambda s: {})
    g.add_node("a", lambda s: {"category": "refund"})
    g.add_node("b", lambda s: {"category": "shipping"})
    g.add_edge(START, "start")
    g.add_edge("start", "a")
    g.add_edge("start", "b")
    g.add_edge("a", END)
    g.add_edge("b", END)
    return g.compile()


def build_runaway_graph():
    """A loop whose exit condition never becomes true: stopped by recursion_limit."""

    class S(TypedDict):
        n: int

    g = StateGraph(S)
    g.add_node("work", lambda s: {"n": s["n"] + 1})
    g.add_edge(START, "work")
    g.add_conditional_edges("work", lambda s: END if s["n"] < 0 else "work", ["work", END])
    return g.compile()
