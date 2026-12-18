"""Lesson 01: typed agents, output types, TestModel and FunctionModel.

Author: Animesh Kumar Dubey

An ``Agent`` is a reusable, stateless description of a job: which model, what
instructions, what the output must look like. ``output_type`` is the contract.
Pydantic AI turns a Pydantic model into an output tool (by default) and validates
whatever the model returns against it, so callers receive a ``Triage`` object or
an exception, never a half-parsed dict.

Two offline models stand in for a real provider here:

* ``TestModel``: no prompt understanding at all. It produces schema-valid data
  from the JSON schema (or ``custom_output_args`` you give it). Use it to prove
  the plumbing (schema, validation, wiring) works.
* ``FunctionModel``: you write the model. ``keyword_triage_model`` is a clearly
  labelled stand-in that reads the prompt and answers with simple keyword rules,
  which lets tests assert on behaviour, not just on shape.
"""

from __future__ import annotations

import offline  # noqa: F401  (must run before pydantic_ai is imported)

from typing import Literal

from pydantic import BaseModel, Field
from pydantic_ai import Agent
from pydantic_ai.messages import ModelMessage, ModelRequest, ModelResponse, ToolCallPart, UserPromptPart
from pydantic_ai.models import Model
from pydantic_ai.models.function import AgentInfo, FunctionModel
from pydantic_ai.models.test import TestModel

Category = Literal["billing", "outage", "account", "other"]

TRIAGE_INSTRUCTIONS = (
    "You triage customer support tickets. Pick exactly one category, a priority "
    "from 1 (drop everything) to 4 (whenever), and a one sentence summary."
)


class Triage(BaseModel):
    """What every caller of the triage agent gets back."""

    category: Category
    priority: int = Field(ge=1, le=4, description="1 is most urgent")
    summary: str = Field(min_length=1, max_length=200)


def build_triage_agent(model: Model | str | None = None) -> Agent[None, Triage]:
    """A factory, not a module-level agent, so each caller picks its model."""
    return Agent(model, output_type=Triage, instructions=TRIAGE_INSTRUCTIONS, name="triage")


# ---------------------------------------------------------------- stand-in model

_RULES: list[tuple[tuple[str, ...], Category, int]] = [
    (("down", "outage", "500", "cannot reach", "unavailable"), "outage", 1),
    (("refund", "charged", "invoice", "billing"), "billing", 2),
    (("password", "login", "2fa", "locked"), "account", 3),
]


def latest_user_prompt(messages: list[ModelMessage]) -> str:
    for message in reversed(messages):
        if isinstance(message, ModelRequest):
            for part in message.parts:
                if isinstance(part, UserPromptPart) and isinstance(part.content, str):
                    return part.content
    return ""


def rule_based_triage(text: str) -> dict[str, object]:
    lowered = text.lower()
    for keywords, category, priority in _RULES:
        if any(word in lowered for word in keywords):
            return {"category": category, "priority": priority, "summary": text.strip()[:200]}
    return {"category": "other", "priority": 4, "summary": text.strip()[:200]}


def keyword_triage_model() -> FunctionModel:
    """Deterministic stand-in for a real LLM (keyword rules, no network).

    It answers the way a real model does in tool output mode: one call to the
    output tool that Pydantic AI advertised in ``info.output_tools``."""

    def respond(messages: list[ModelMessage], info: AgentInfo) -> ModelResponse:
        args = rule_based_triage(latest_user_prompt(messages))
        return ModelResponse(parts=[ToolCallPart(info.output_tools[0].name, args)])

    return FunctionModel(respond, model_name="keyword-triage")


def triage(ticket: str, model: Model | None = None) -> Triage:
    agent = build_triage_agent(model or keyword_triage_model())
    return agent.run_sync(ticket).output


def output_contract() -> dict[str, object]:
    """What the model is actually shown: the output tool name and JSON schema."""
    seen: dict[str, object] = {}

    def spy(messages: list[ModelMessage], info: AgentInfo) -> ModelResponse:
        tool = info.output_tools[0]
        seen.update(
            tool_name=tool.name,
            parameters=tool.parameters_json_schema,
            allow_text_output=info.allow_text_output,
            output_mode=info.model_request_parameters.output_mode,
            instructions=info.instructions,
        )
        return ModelResponse(parts=[ToolCallPart(tool.name, {"category": "other", "priority": 4, "summary": "x"})])

    build_triage_agent(FunctionModel(spy)).run_sync("anything")
    return seen


def main() -> None:
    for ticket in [
        "The dashboard has been down since 09:00, every page returns 500.",
        "I was charged twice for the March invoice, please refund one.",
        "Locked out after resetting my password.",
        "Do you have a dark mode?",
    ]:
        result = triage(ticket)
        print(f"{result.category:<8} p{result.priority}  {ticket}")

    plumbing = build_triage_agent(TestModel()).run_sync("ignored by TestModel").output
    print("TestModel output (schema-valid, meaningless):", plumbing.model_dump())
    contract = output_contract()
    print("output tool shown to the model:", contract["tool_name"], "mode:", contract["output_mode"])


if __name__ == "__main__":
    main()
