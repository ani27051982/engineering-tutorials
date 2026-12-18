"""Build the order-support agent with `langchain.agents.create_agent`.

Author: Animesh Kumar Dubey

API note: `langgraph.prebuilt.create_react_agent` still exists in LangGraph 1.x
but is deprecated ("moved to langchain.agents"). The replacement is
`langchain.agents.create_agent`: the same model -> tools -> model loop, compiled
to a LangGraph `StateGraph`, plus *middleware* hooks around model and tool
calls. This lesson uses three pieces of it:

- `response_format=ToolStrategy(Schema)`: the final answer is a typed object.
  The schema is offered to the model as one more tool; calling it ends the run
  and fills `structured_response`.
- `ToolErrorMiddleware`: opt-in conversion of tool *execution* exceptions into
  error `ToolMessage`s. Without it the exception aborts the whole run.
  (Argument *validation* errors are always converted by `ToolNode`.)
- `ModelCallLimitMiddleware`: a hard ceiling on model calls per run.
"""

from __future__ import annotations

from typing import Any

from langchain.agents import create_agent
from langchain.agents.middleware import ModelCallLimitMiddleware, ToolErrorMiddleware
from langchain.agents.middleware.types import ToolCallRequest
from langchain.agents.structured_output import ToolStrategy
from langchain_core.language_models import BaseChatModel
from pydantic import BaseModel, Field

from react_agent.tools import ALL_TOOLS, OrderServiceDown

SYSTEM_PROMPT = (
    "You are an order-support agent for a small bookshop. Use tools for every fact. "
    "Finish by calling SupportAnswer."
)


class SupportAnswer(BaseModel):
    """The agent's final, typed answer."""

    order_id: str
    status: str
    refund: str | None = Field(default=None, description="Quoted refund, if asked")
    in_stock: bool | None = None


def on_tool_error(exc: Exception, request: ToolCallRequest) -> str | None:
    """Surface only errors we understand. Returning None re-raises (fail loudly)."""
    if isinstance(exc, OrderServiceDown):
        return f"{request.tool_call['name']} is temporarily unavailable; tell the user to retry later."
    return None


def build_agent(model: BaseChatModel, *, max_model_calls: int = 8, checkpointer: Any = None):
    return create_agent(
        model,
        ALL_TOOLS,
        system_prompt=SYSTEM_PROMPT,
        response_format=ToolStrategy(SupportAnswer),
        middleware=[
            ToolErrorMiddleware(on_error=on_tool_error),
            ModelCallLimitMiddleware(run_limit=max_model_calls, exit_behavior="end"),
        ],
        checkpointer=checkpointer,
        name="support",
    )
