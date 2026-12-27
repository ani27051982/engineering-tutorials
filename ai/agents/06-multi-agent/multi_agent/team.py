"""A support team: one supervisor, two specialist agents, handoffs between them.

Author: Animesh Kumar Dubey

    START -> supervisor --Command(goto=...)--> shipping --+
                ^   |                             ^  |    |
                |   +----------------> billing <--+--+    |  (handoff tools:
                |                         |               |   Command(goto=..., graph=PARENT))
                +-------------------------+---------------+
             supervisor --Command(goto=END)--> END

- The supervisor is a node that returns `Command(goto=<agent>)`: routing and a
  state update in one return value, no conditional edge needed. Its "LLM"
  picks the route with structured output (`with_structured_output(Route)`).
- Each specialist is a full `create_agent` graph added as a node (a subgraph).
  It shares the `messages` key with the parent, so it sees the whole
  conversation, and tags its replies with its `name`.
- A handoff is a tool whose return value is
  `Command(goto="billing", graph=Command.PARENT, update=...)`: "leave my own
  graph, jump to that node of the parent". The update must carry the AI
  message that made the call and a ToolMessage answering it, or the parent's
  transcript ends in a dangling tool call.
- `hops` counts every transfer of control. Two agents that keep handing the
  user back and forth is the classic multi-agent failure; `max_hops` ends it.
"""

from __future__ import annotations

import operator
from collections.abc import Callable
from typing import Annotated, Any, Literal

from langchain.agents import AgentState, create_agent
from langchain_core.messages import AIMessage, BaseMessage, ToolMessage
from langchain_core.tools import BaseTool, InjectedToolCallId, tool
from langgraph.graph import END, START, MessagesState, StateGraph
from langgraph.prebuilt import InjectedState
from langgraph.types import Command
from pydantic import BaseModel

from agentkit.fakes import RuleChatModel, call_tools, last_human, tool_call, tool_results

AGENTS = ("shipping", "billing")


class TeamState(MessagesState):
    hops: int
    route_log: Annotated[list[str], operator.add]


class SpecialistState(AgentState):
    """create_agent's state plus `hops`, so handoff tools can read the counter."""

    hops: int


class Route(BaseModel):
    """Supervisor's structured decision."""

    next: Literal["shipping", "billing", "FINISH"]
    why: str


# --- handoffs -------------------------------------------------------------------

def make_handoff(target: str, max_hops: int) -> BaseTool:
    @tool(f"transfer_to_{target}")
    def handoff(
        reason: str,
        state: Annotated[dict, InjectedState],
        tool_call_id: Annotated[str, InjectedToolCallId],
    ) -> Command | str:
        """Hand the conversation to another specialist."""
        hops = state.get("hops", 0)
        if hops >= max_hops:
            # Refuse as a normal tool result: the agent must answer itself now.
            return f"handoff refused: hop limit {max_hops} reached; answer the user yourself"
        if len(state["messages"][-1].tool_calls) > 1:
            # The jump leaves this subgraph before the results of the other calls are written,
            # so they would be lost and their tool calls would stay unanswered in the parent.
            return "handoff refused: call this tool alone, after the results of your other calls"
        note = ToolMessage(f"Transferred to {target}: {reason}", tool_call_id=tool_call_id, name=f"transfer_to_{target}")
        return Command(
            goto=target,
            graph=Command.PARENT,
            # state["messages"] is the subgraph's view: it already holds the AI
            # message that called this tool. add_messages dedupes by id.
            update={"messages": [*state["messages"], note], "hops": hops + 1, "route_log": [f"handoff->{target}"]},
        )

    return handoff


# --- domain tools ---------------------------------------------------------------

@tool
def track_package(order_id: str) -> str:
    """Where is the parcel for an order."""
    return f"{order_id}: delayed 4 days at the north depot"


@tool
def refund_quote(order_id: str, percent: int) -> str:
    """Quote a goodwill refund as a percentage of the order total (42.50)."""
    return f"{42.5 * percent / 100:.2f}"


def make_issue_refund(gate: Callable[[str, float], bool] | None) -> BaseTool:
    @tool
    def issue_refund(order_id: str, amount: float) -> str:
        """Issue a refund (irreversible)."""
        if gate is not None and not gate(order_id, amount):
            return "refund not issued: reviewer declined"
        return f"refunded {amount:.2f} on {order_id}"

    return issue_refund


# --- stand-in LLM policies (deterministic) --------------------------------------

def _answered_by(messages: list[BaseMessage], agent: str) -> bool:
    return any(isinstance(m, AIMessage) and m.name == agent and not m.tool_calls for m in messages)


def supervisor_policy(messages: list[BaseMessage]) -> AIMessage:
    text = last_human(messages).lower()
    # Only look at the CURRENT turn: on a checkpointed thread, answers to earlier
    # questions are still in `messages` and would end every follow-up at once.
    last_human_at = max(i for i, m in enumerate(messages) if m.type == "human")
    this_turn = messages[last_human_at:]
    if any(_answered_by(this_turn, a) for a in AGENTS):
        route = Route(next="FINISH", why="a specialist answered")
    elif "late" in text or "where" in text:
        route = Route(next="shipping", why="delivery question")
    elif "refund" in text or "charge" in text:
        route = Route(next="billing", why="money question")
    else:
        route = Route(next="FINISH", why="nothing for the team")
    n = sum(1 for m in messages if m.type == "ai")
    # with_structured_output() binds Route as a tool and parses this tool call.
    return call_tools(tool_call("Route", route.model_dump(), f"sup_{n}"))


def shipping_policy(messages: list[BaseMessage]) -> AIMessage | str:
    results = tool_results(messages)
    if "ship_1" not in results:
        return call_tools(tool_call("track_package", {"order_id": "A100"}, "ship_1"))
    if "refund" in last_human(messages).lower() and "ship_2" not in results:
        return call_tools(tool_call("transfer_to_billing", {"reason": "customer wants a refund for the delay"}, "ship_2"))
    return f"Tracking: {results['ship_1']}."


def billing_policy(messages: list[BaseMessage]) -> AIMessage | str:
    results = tool_results(messages)
    if "bill_1" not in results:
        return call_tools(tool_call("refund_quote", {"order_id": "A100", "percent": 10}, "bill_1"))
    if "bill_2" not in results:
        return call_tools(tool_call("issue_refund", {"order_id": "A100", "amount": float(results["bill_1"])}, "bill_2"))
    outcome = results["bill_2"][0].upper() + results["bill_2"][1:]
    if "ship_1" in results:  # the shipping agent's findings are in the shared transcript
        return f"Sorry about the delay ({results['ship_1']}). {outcome}."
    return f"{outcome}."


def ping_pong_policy(me: str, other: str) -> Callable[[list[BaseMessage]], AIMessage | str]:
    """A badly prompted agent that always hands off: drives the hop-limit gotcha."""

    def policy(messages: list[BaseMessage]) -> AIMessage | str:
        results = tool_results(messages)
        last = messages[-1]
        if isinstance(last, ToolMessage) and last.content.startswith("handoff refused"):
            return f"{me}: I will handle it myself."
        n = len(results)
        return call_tools(tool_call(f"transfer_to_{other}", {"reason": "not mine"}, f"{me}_{n}"))

    return policy


# --- the graph ------------------------------------------------------------------

def build_team(
    *,
    supervisor_model: RuleChatModel | None = None,
    shipping_model: RuleChatModel | None = None,
    billing_model: RuleChatModel | None = None,
    refund_gate: Callable[[str, float], bool] | None = None,
    max_hops: int = 4,
    checkpointer: Any = None,
):
    router = (supervisor_model or RuleChatModel(policy=supervisor_policy, name_tag="supervisor")).with_structured_output(Route)
    shipping = create_agent(
        shipping_model or RuleChatModel(policy=shipping_policy, name_tag="shipping"),
        [track_package, make_handoff("billing", max_hops)],
        system_prompt="You are the shipping specialist.",
        state_schema=SpecialistState,
        name="shipping",
    )
    billing = create_agent(
        billing_model or RuleChatModel(policy=billing_policy, name_tag="billing"),
        [refund_quote, make_issue_refund(refund_gate), make_handoff("shipping", max_hops)],
        system_prompt="You are the billing specialist.",
        state_schema=SpecialistState,
        name="billing",
    )

    def supervisor(state: TeamState) -> Command[Literal["shipping", "billing", "__end__"]]:
        hops = state.get("hops", 0)
        if hops >= max_hops:
            return Command(goto=END, update={"route_log": ["stop:max_hops"]})
        route: Route = router.invoke(state["messages"])  # type: ignore[assignment]
        if route.next == "FINISH":
            return Command(goto=END, update={"route_log": ["finish"]})
        return Command(goto=route.next, update={"hops": hops + 1, "route_log": [f"supervisor->{route.next}"]})

    g = StateGraph(TeamState)
    # destinations=... tells the graph (and its drawing) where Command may go.
    g.add_node("supervisor", supervisor, destinations=("shipping", "billing", END))
    # Handoff Commands go to the other specialist only. Do not also list "supervisor"
    # here: the conditional edge below declares it, and declaring the same target
    # twice breaks get_graph() drawing in langgraph 1.3.4 (TypeError while sorting).
    g.add_node("shipping", shipping, destinations=("billing",))
    g.add_node("billing", billing, destinations=("shipping",))
    g.add_edge(START, "supervisor")

    def after_specialist(state: TeamState) -> Literal["supervisor", "__end__"]:
        # A specialist that ANSWERED reports back to the supervisor. One that handed
        # off has already been routed by its Command; a plain add_edge here would ALSO
        # schedule the supervisor, running it in parallel with the next specialist.
        last = state["messages"][-1]
        return "supervisor" if isinstance(last, AIMessage) and not last.tool_calls else END

    g.add_conditional_edges("shipping", after_specialist, ["supervisor", END])
    g.add_conditional_edges("billing", after_specialist, ["supervisor", END])
    return g.compile(checkpointer=checkpointer)


def ask(text: str) -> dict:
    """Input for one user turn. `hops` is reset here: it is a per-turn budget, and on a
    checkpointed thread it would otherwise carry over and starve later turns."""
    return {"messages": [{"role": "user", "content": text}], "hops": 0, "route_log": []}
