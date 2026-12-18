"""Lesson 04: testing agents with capture_run_messages, Agent.override and transcripts.

Author: Animesh Kumar Dubey

Production code builds its agent with a real model name. Tests must never reach
that model, yet they should exercise the very same agent object (same tools, same
instructions, same output type). The tools for that:

* ``models.ALLOW_MODEL_REQUESTS = False`` in the test session: any accidental real
  model request fails loudly instead of spending money.
* ``agent.override(model=..., deps=...)``: swaps the model and the deps for code
  that runs the agent deep inside your application, without changing its call
  sites. It is a context manager, so the swap ends with the test.
* ``capture_run_messages()``: gives you the message history even when the run
  raised, which is where a failing agent test needs to look.
* ``transcript()``: message history with timestamps, run ids and tool call ids
  removed, so tests can compare it with ``==`` or a golden file.
* ``FallbackModel``: a production pattern worth testing offline, by making the
  primary model raise the same ``ModelHTTPError`` a provider outage would.
"""

from __future__ import annotations

import offline  # noqa: F401  (must run before pydantic_ai is imported)

from dataclasses import dataclass, field
from typing import Any

from pydantic_ai import Agent, ModelRetry, RunContext, UsageLimits, capture_run_messages
from pydantic_ai.exceptions import ModelHTTPError, UnexpectedModelBehavior, UsageLimitExceeded
from pydantic_ai.messages import (
    ModelMessage,
    ModelRequest,
    ModelResponse,
    RetryPromptPart,
    SystemPromptPart,
    TextPart,
    ThinkingPart,
    ToolCallPart,
    ToolReturnPart,
    UserPromptPart,
)
from pydantic_ai.models import Model
from pydantic_ai.models.fallback import FallbackModel
from pydantic_ai.models.function import AgentInfo, FunctionModel

from fakes import call, say, scripted_model

# The id comes from the anthropic SDK's ModelParam literal. defer_model_check=True
# means nothing is resolved (or imported) until a run actually needs the model.
PRODUCTION_MODEL = "anthropic:claude-sonnet-5-5"


@dataclass
class OrderDeps:
    orders: dict[str, dict[str, str]]
    lookups: list[str] = field(default_factory=list)


def sample_orders() -> OrderDeps:
    return OrderDeps(
        orders={
            "A-1001": {"status": "shipped", "carrier": "DHL", "eta": "2026-12-21"},
            "A-1002": {"status": "processing", "carrier": "", "eta": "2026-12-28"},
        }
    )


order_agent: Agent[OrderDeps, str] = Agent(
    PRODUCTION_MODEL,
    defer_model_check=True,
    deps_type=OrderDeps,
    instructions="Answer questions about order status. Use the lookup_order tool; never guess.",
    name="order-status",
)


@order_agent.tool
def lookup_order(ctx: RunContext[OrderDeps], order_id: str) -> dict[str, str]:
    """Look up one order by id, for example A-1001."""
    ctx.deps.lookups.append(order_id)
    order = ctx.deps.orders.get(order_id.strip().upper())
    if order is None:
        raise ModelRetry(f"No order {order_id!r}. Order ids look like A-1001.")
    return order


def answer_order_question(question: str, deps: OrderDeps) -> str:
    """Application code: it knows nothing about tests or fake models."""
    return order_agent.run_sync(question, deps=deps, usage_limits=UsageLimits(request_limit=4)).output


# --------------------------------------------------------------- transcripts


def _part(part: Any) -> dict[str, Any]:
    if isinstance(part, SystemPromptPart):
        return {"system": part.content}
    if isinstance(part, UserPromptPart):
        return {"user": part.content}
    if isinstance(part, ToolCallPart):
        return {"call": part.tool_name, "args": part.args_as_dict()}
    if isinstance(part, ToolReturnPart) and part.outcome == "retried":
        # pydantic-ai 2.x: ModelRetry and argument validation errors come back as a
        # tool return with outcome "retried", not as a RetryPromptPart.
        content = part.content if isinstance(part.content, str) else "argument validation error"
        return {"retry": part.tool_name, "cause": part.retry.cause if part.retry else None, "content": content}
    if isinstance(part, ToolReturnPart):
        plain = isinstance(part.content, (str, int, float, bool, list, dict))
        return {"return": part.tool_name, "content": part.content if plain else part.model_response_str()}
    if isinstance(part, RetryPromptPart):
        return {"retry": part.tool_name, "content": part.content if isinstance(part.content, str) else "validation error"}
    if isinstance(part, TextPart):
        return {"text": part.content}
    if isinstance(part, ThinkingPart):
        return {"thinking": "..."}
    return {"other": type(part).__name__}


def transcript(messages: list[ModelMessage]) -> list[dict[str, Any]]:
    """Message history without the volatile fields (timestamps, ids, run ids, usage).

    Kept deliberately small: who said what, which tool, which arguments. That is what
    a behaviour test should pin; the rest changes with every run or library release."""
    out: list[dict[str, Any]] = []
    last_instructions: str | None = None
    for message in messages:
        if isinstance(message, ModelRequest):
            if not message.parts:
                # A run that raised mid-step can end with an empty request: nothing was sent.
                continue
            entry: dict[str, Any] = {"request": [_part(p) for p in message.parts]}
            if message.instructions != last_instructions:
                # Instructions are re-sent on every request; record them only when they change.
                entry["instructions"] = message.instructions
                last_instructions = message.instructions
            out.append(entry)
        elif isinstance(message, ModelResponse):
            out.append({"response": [_part(p) for p in message.parts]})
    return out


# -------------------------------------------------------- stand-in models


def order_script(order_id: str = "A-1001") -> Model:
    """Stand-in for the production model: look the order up, then answer from the tool result."""

    def answer(messages: list[ModelMessage], info: AgentInfo) -> ModelResponse:
        returns = [p for m in messages if isinstance(m, ModelRequest) for p in m.parts if isinstance(p, ToolReturnPart)]
        order = returns[-1].content
        return say(f"Order {order_id} is {order['status']}, expected {order['eta']}.")

    return scripted_model([call("lookup_order", order_id=order_id), answer], name="order-script")


def looping_model() -> Model:
    """Stand-in for a model that never stops calling tools."""

    def again(messages: list[ModelMessage], info: AgentInfo) -> ModelResponse:
        return ModelResponse(parts=[ToolCallPart("lookup_order", {"order_id": "A-1002"})])

    return FunctionModel(again, model_name="looping")


def outage_model() -> Model:
    """Stand-in for a provider that is down: raises what a real 503 would raise."""

    def fail(messages: list[ModelMessage], info: AgentInfo) -> ModelResponse:
        raise ModelHTTPError(503, "primary", body={"type": "error", "error": {"type": "overloaded_error"}})

    return FunctionModel(fail, model_name="primary")


def with_fallback(primary: Model, backup: Model) -> FallbackModel:
    """Production wiring: try the primary, fall back on any ModelAPIError (HTTP 5xx, 429...)."""
    return FallbackModel(primary, backup)


def main() -> None:
    deps = sample_orders()
    with order_agent.override(model=order_script()):
        with capture_run_messages() as messages:
            print("answer:", answer_order_question("Where is A-1001?", deps))
    for step in transcript(messages):
        print(" ", step)

    with order_agent.override(model=looping_model()):
        try:
            answer_order_question("Where is my order?", sample_orders())
        except UsageLimitExceeded as error:
            print("looping model stopped by UsageLimits:", type(error).__name__)

    fallback = with_fallback(outage_model(), order_script("A-1002"))
    with order_agent.override(model=fallback):
        print("with fallback:", answer_order_question("Where is A-1002?", sample_orders()))

    with order_agent.override(model=scripted_model([call("lookup_order", order_id="Z-9")] * 3)):
        with capture_run_messages() as messages:
            try:
                answer_order_question("Where is Z-9?", sample_orders())
            except UnexpectedModelBehavior as error:
                print("failed run kept", len(messages), "messages:", type(error).__name__)


if __name__ == "__main__":
    main()
