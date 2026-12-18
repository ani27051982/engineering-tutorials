"""The same approval gate with LangChain's prebuilt `HumanInTheLoopMiddleware`.

Author: Animesh Kumar Dubey

Use this when the agent is a `create_agent` agent and approve / edit / reject
per tool is all you need. Use the hand-built graph in `approval.py` when the
review step needs your own state, routing or UI payload.

Batched mode (the default): ONE interrupt per model turn whose value lists every
gated call (`action_requests`); resume with
`Command(resume={"decisions": [...]})`, one decision per gated call, in order.
"""

from __future__ import annotations

from langchain.agents import create_agent
from langchain.agents.middleware import HumanInTheLoopMiddleware
from langgraph.checkpoint.memory import InMemorySaver

from agentkit.fakes import RuleChatModel
from human_approval.approval import TOOLS, support_policy


def build_prebuilt_agent(model: RuleChatModel | None = None):
    return create_agent(
        model or RuleChatModel(policy=support_policy, name_tag="support"),
        list(TOOLS.values()),
        middleware=[HumanInTheLoopMiddleware(interrupt_on={"issue_refund": True, "send_email": True})],
        checkpointer=InMemorySaver(),  # interrupts need a checkpointer
    )
