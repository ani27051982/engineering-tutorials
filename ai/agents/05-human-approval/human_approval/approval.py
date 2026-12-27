"""Human approval for risky tool calls, built from LangGraph primitives.

Author: Animesh Kumar Dubey

    START -> agent --(tool calls?)--> review --> run_tools --> agent
               +--(no tool calls)--> END

`review` calls `interrupt(payload, response_schema=Decision)` once per risky
call. The first time, interrupt() raises: the run stops, the checkpointer saves
the state, and the caller receives the payload. The caller resumes with
`graph.invoke(Command(resume=decision), same_config)`. LangGraph then runs
`review` AGAIN FROM ITS FIRST LINE; this time interrupt() returns the decision.

Rules that follow from "the node re-runs":
1. Anything before an interrupt() runs again on every resume. Keep it pure.
   `REVIEW_ENTRIES` records each entry so the tests can prove it: a
   "notify the reviewer" call placed there would fire once per resume.
2. Several interrupts in one node are matched to resume values BY ORDER.
   Never make the number or order of interrupts depend on something that can
   change between runs (time, random, a fresh API read).
3. Do the irreversible work (the refund) in a later node, after every
   decision is in. A resume then never repeats it.
4. That is not yet "exactly once". LangGraph saves a node's result when the
   node ENDS: if the process dies after the refund and before that, the node
   runs again. Send an idempotency key (thread id + tool call id) with every
   irreversible call, so the service ignores the second one. The service has to
   check it: a list of finished calls on our side leaves the same gap, between
   the payment and our own entry.
"""

from __future__ import annotations

import json
import threading
from typing import Annotated, Any, Literal

from langchain_core.messages import AIMessage, BaseMessage, ToolMessage
from langchain_core.runnables import RunnableConfig
from langchain_core.tools import BaseTool, InjectedToolCallId, tool
from langgraph.checkpoint.memory import InMemorySaver
from langgraph.graph import END, START, MessagesState, StateGraph
from langgraph.types import interrupt
from pydantic import BaseModel, Field, model_validator

from agentkit.fakes import RuleChatModel, call_tools, tool_call, tool_results


class Ledger(list[str]):
    """The "real world": what actually happened, once per idempotency key.

    Stands for the payment and mail services, not for a table of ours. The same key with the
    same request changes nothing, the same key with a different request is an error. Looking the
    key up and booking are one step (the lock), or two requests at once would both pay.
    """

    def __init__(self) -> None:
        super().__init__()
        self._by_key: dict[str, str] = {}
        self._lock = threading.Lock()

    def record(self, key: str, entry: str) -> None:
        with self._lock:
            if key not in self._by_key:
                self._by_key[key] = entry
                self.append(entry)
            elif self._by_key[key] != entry:
                raise ValueError(f"idempotency key {key} was already used for {self._by_key[key]!r}")

    def clear(self) -> None:
        super().clear()
        self._by_key.clear()


LEDGER = Ledger()
REVIEW_ENTRIES: list[int] = []  # one entry each time the review node starts


def idempotency_key(tool_call_id: str, config: RunnableConfig) -> str:
    """Stable across a crash, a resume and a replay: the thread plus the model's tool call id."""
    return f"{config['configurable']['thread_id']}:{tool_call_id}"


@tool
def lookup_order(order_id: str) -> str:
    """Read-only: fetch an order."""
    return json.dumps({"order_id": order_id, "total": 42.5, "email": "ada@example.com"})


@tool
def issue_refund(
    order_id: str, amount: float, tool_call_id: Annotated[str, InjectedToolCallId], config: RunnableConfig
) -> str:
    """IRREVERSIBLE: refund money to the customer."""
    LEDGER.record(idempotency_key(tool_call_id, config), f"refund {order_id} {amount:.2f}")
    return f"refunded {amount:.2f} on {order_id}"


@tool
def send_email(to: str, body: str, tool_call_id: Annotated[str, InjectedToolCallId], config: RunnableConfig) -> str:
    """Send an email to a customer."""
    LEDGER.record(idempotency_key(tool_call_id, config), f"email {to}")
    return f"email sent to {to}"


TOOLS: dict[str, BaseTool] = {t.name: t for t in (lookup_order, issue_refund, send_email)}
READ_ONLY = {"lookup_order"}
RISKY = set(TOOLS) - READ_ONLY  # a tool nobody classified asks first


class Decision(BaseModel):
    """What a reviewer may answer. Validated on resume via response_schema."""

    type: Literal["approve", "reject", "edit"]
    args: dict[str, Any] | None = Field(default=None, description="Replacement arguments for 'edit'")
    reason: str | None = None

    @model_validator(mode="after")
    def edit_needs_arguments(self) -> Decision:
        # Falling back to the model's arguments would run the call the reviewer wanted to change.
        if self.type == "edit" and not self.args:
            raise ValueError("an edit must carry the replacement arguments")
        return self


def support_policy(messages: list[BaseMessage]) -> AIMessage | str:
    """Stand-in LLM for 'refund order A100 and email the customer'."""
    results = tool_results(messages)
    if "c1" not in results:
        return call_tools(tool_call("lookup_order", {"order_id": "A100"}, "c1"))
    if "c2" not in results:
        order = json.loads(results["c1"])
        return call_tools(
            tool_call("issue_refund", {"order_id": "A100", "amount": order["total"]}, "c2"),
            tool_call("send_email", {"to": order["email"], "body": "Your refund is on its way."}, "c3"),
        )
    return f"Done. Refund: {results['c2']}. Email: {results['c3']}."


class ApprovalState(MessagesState):
    # tool_call_id -> rejection reason, written by review, read by run_tools.
    rejected: dict[str, str]


def pending_calls(messages: list[BaseMessage]) -> tuple[AIMessage, list[dict]]:
    """Tool calls of the last AI message that have no ToolMessage yet."""
    ai = next(m for m in reversed(messages) if isinstance(m, AIMessage))
    answered = {m.tool_call_id for m in messages if isinstance(m, ToolMessage)}
    return ai, [c for c in ai.tool_calls if c["id"] not in answered]


def build_graph(model: RuleChatModel | None = None, checkpointer: Any = None):
    llm = (model or RuleChatModel(policy=support_policy, name_tag="support")).bind_tools(list(TOOLS.values()))

    def agent(state: ApprovalState) -> dict:
        return {"messages": [llm.invoke(state["messages"])]}

    def after_agent(state: ApprovalState) -> Literal["review", "__end__"]:
        last = state["messages"][-1]
        return "review" if isinstance(last, AIMessage) and last.tool_calls else END

    def review(state: ApprovalState) -> dict:
        REVIEW_ENTRIES.append(len(REVIEW_ENTRIES) + 1)  # rule 1: runs again on every resume
        ai, calls = pending_calls(state["messages"])
        rejected: dict[str, str] = {}
        final_calls = {c["id"]: c for c in ai.tool_calls}
        for call in calls:
            if call["name"] not in RISKY:
                continue  # read-only tools run without asking
            decision: Decision = interrupt(
                {"action": call["name"], "args": call["args"], "tool_call_id": call["id"],
                 "allowed": ["approve", "reject", "edit"]},
                response_schema=Decision,
            )
            if decision.type == "edit":
                final_calls[call["id"]] = {**call, "args": decision.args}
            elif decision.type == "reject":
                rejected[call["id"]] = decision.reason or "no reason given"
        update: dict[str, Any] = {"rejected": rejected}
        new_calls = [final_calls[c["id"]] for c in ai.tool_calls]
        if new_calls != ai.tool_calls:
            # Same message id => add_messages REPLACES the AI message, so the transcript
            # shows the arguments that actually ran, not the ones the model proposed.
            update["messages"] = [ai.model_copy(update={"tool_calls": new_calls})]
        return update

    def run_tools(state: ApprovalState, config: RunnableConfig) -> dict:
        # Irreversible work happens here, after every decision is in (rule 3).
        # Results keep the order of the calls, rejected ones included.
        _, calls = pending_calls(state["messages"])
        rejected = state.get("rejected", {})
        out: list[ToolMessage] = []
        failed = ""
        for call in calls:
            if call["id"] in rejected:
                out.append(ToolMessage(f"Rejected by reviewer: {rejected[call['id']]}",
                                       tool_call_id=call["id"], name=call["name"], status="error"))
                continue
            if failed and call["name"] in RISKY:
                # The reviewer approved the calls together: no "your refund is on its way" without the refund.
                out.append(ToolMessage(f"{call['name']} not run: {failed} failed before it",
                                       tool_call_id=call["id"], name=call["name"], status="error"))
                continue
            try:
                # BaseTool.invoke(ToolCall) returns a ToolMessage with the right tool_call_id.
                out.append(TOOLS[call["name"]].invoke({**call, "type": "tool_call"}, config))
            except (TimeoutError, ConnectionError):
                # Unknown outcome: the refund may have been paid. "Failed" would be a guess, and a new
                # call from the model has a new key. Stop here; a resume repeats the node, same keys.
                raise
            except Exception as exc:  # noqa: BLE001 - bad arguments, unknown tool, refused by the service
                # Raising here would leave the thread stuck: every resume would fail the same way.
                failed = call["name"]
                out.append(ToolMessage(f"{call['name']} failed: {type(exc).__name__}: {exc}",
                                       tool_call_id=call["id"], name=call["name"], status="error"))
        return {"messages": out, "rejected": {}}

    g = StateGraph(ApprovalState)
    g.add_node("agent", agent)
    g.add_node("review", review)
    g.add_node("run_tools", run_tools)
    g.add_edge(START, "agent")
    g.add_conditional_edges("agent", after_agent, ["review", END])
    g.add_edge("review", "run_tools")
    g.add_edge("run_tools", "agent")
    return g.compile(checkpointer=checkpointer if checkpointer is not None else InMemorySaver())


def ask(question: str = "Refund order A100 and email the customer") -> dict:
    return {"messages": [{"role": "user", "content": question}], "rejected": {}}


__all__ = ["Decision", "LEDGER", "REVIEW_ENTRIES", "RISKY", "build_graph", "ask"]
