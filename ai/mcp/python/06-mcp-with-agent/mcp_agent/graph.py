"""The agent loop as an explicit LangGraph StateGraph: model -> tools -> model -> ... -> END.

Author: Animesh Kumar Dubey

Written out instead of `langgraph.prebuilt.create_react_agent`, which LangGraph 1.x marks
deprecated in favour of `langchain.agents.create_agent`. The explicit graph is also easier
to reason about: two nodes, one conditional edge, and a recursion limit as the circuit
breaker for a model that never stops calling tools.
"""

from __future__ import annotations

from collections.abc import Sequence
from typing import Any

from langchain_core.language_models import BaseChatModel
from langchain_core.messages import BaseMessage, HumanMessage
from langchain_core.tools import BaseTool
from langgraph.graph import END, START, MessagesState, StateGraph
from langgraph.prebuilt import ToolNode, tools_condition


def build_agent(model: BaseChatModel, tools: Sequence[BaseTool]) -> Any:
    """Compile a tool-calling agent graph. `tools` may come from MCP or anywhere else."""
    bound = model.bind_tools(list(tools))

    async def call_model(state: MessagesState) -> dict[str, list[BaseMessage]]:
        return {"messages": [await bound.ainvoke(state["messages"])]}

    graph = StateGraph(MessagesState)
    graph.add_node("agent", call_model)
    # ToolNode runs every tool call in the last AIMessage (in parallel) and appends
    # ToolMessages. MCP tool errors arrive as ToolMessage(status="error"), not exceptions,
    # because langchain-mcp-adapters defaults to handle_tool_errors=True.
    graph.add_node("tools", ToolNode(list(tools)))
    graph.add_edge(START, "agent")
    graph.add_conditional_edges("agent", tools_condition, {"tools": "tools", END: END})
    graph.add_edge("tools", "agent")
    return graph.compile()


async def run_agent(agent: Any, question: str, *, max_steps: int = 10) -> list[BaseMessage]:
    state = await agent.ainvoke({"messages": [HumanMessage(content=question)]}, {"recursion_limit": max_steps})
    return state["messages"]


def summarise(messages: Sequence[BaseMessage]) -> list[str]:
    """One stable line per message, for demos and golden files."""
    lines = []
    for m in messages:
        if m.type == "ai" and getattr(m, "tool_calls", None):
            calls = ", ".join(f"{c['name']}({_args(c['args'])})" for c in m.tool_calls)
            lines.append(f"ai -> {calls}")
        elif m.type == "tool":
            lines.append(f"tool[{m.name}] {getattr(m, 'status', 'success')}: {_tool_text(m)}")
        else:
            lines.append(f"{m.type}: {m.content}")
    return lines


def _args(args: dict[str, Any]) -> str:
    return ", ".join(f"{k}={v!r}" for k, v in sorted(args.items()))


def _tool_text(message: BaseMessage) -> str:
    artifact = getattr(message, "artifact", None)
    if isinstance(artifact, dict) and artifact.get("structured_content") is not None:
        sc = artifact["structured_content"]
        if "books" in sc:
            return "books=" + ",".join(b["id"] for b in sc["books"])
        return ",".join(f"{k}={v}" for k, v in sorted(sc.items()))
    content = message.content
    text = content if isinstance(content, str) else " ".join(b.get("text", "") for b in content if isinstance(b, dict))
    return text.splitlines()[0] if text else ""
