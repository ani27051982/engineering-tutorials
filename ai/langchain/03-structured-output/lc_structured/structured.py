"""Structured output: ``with_structured_output``, output parsers, validation errors and repair.

Author: Animesh Kumar Dubey

Two ways to get typed data out of a model:

1. ``model.with_structured_output(Schema)``: the provider enforces the shape (tool calling,
   or native JSON-schema mode where supported via ``method="json_schema"``). Prefer this.
2. A prompt with format instructions plus an output parser (``PydanticOutputParser``,
   ``JsonOutputParser``): works with any text model, but the model may ignore you.

Either way the output can still fail validation. Production code needs a policy: surface the
error (``include_raw=True``), repair locally, or re-ask the model with the error attached.
"""

from __future__ import annotations

from dataclasses import dataclass, field
from typing import Any

from langchain.messages import AIMessage, HumanMessage, SystemMessage
from langchain_core.exceptions import OutputParserException
from langchain_core.language_models import BaseChatModel
from langchain_core.messages import BaseMessage
from langchain_core.output_parsers import JsonOutputParser, PydanticOutputParser
from langchain_core.prompts import ChatPromptTemplate
from langchain_core.runnables import Runnable, RunnableLambda
from pydantic import ValidationError

from lc_structured.schemas import TicketTriage

SYSTEM = "Triage the support ticket."


def _require_tool_call(parsed: TicketTriage | None) -> TicketTriage:
    if parsed is None:
        raise OutputParserException("the model did not call the TicketTriage tool")
    return parsed


def triage_with_tools(model: BaseChatModel) -> Runnable[Any, Any]:
    """The model is shown ``TicketTriage`` as a tool and forced to call it (``tool_choice="any"``).

    Returns a ``TicketTriage`` instance, or raises ``ValidationError`` if the arguments the
    model produced break a constraint. If the model answers in prose instead (some models do
    not accept a forced ``tool_choice``), LangChain returns ``None``; here that is an error.
    """
    prompt = ChatPromptTemplate.from_messages([("system", SYSTEM), ("human", "{ticket}")])
    return prompt | model.with_structured_output(TicketTriage) | RunnableLambda(_require_tool_call)


def triage_with_raw(model: BaseChatModel) -> Runnable[Any, Any]:
    """``include_raw=True`` never raises on bad output: returns ``{"raw", "parsed", "parsing_error"}``.

    Use it when you want to log the raw message, count failures, or repair instead of crashing.
    A reply without a tool call gives ``parsed=None`` *and* ``parsing_error=None``: test ``parsed``.
    """
    prompt = ChatPromptTemplate.from_messages([("system", SYSTEM), ("human", "{ticket}")])
    return prompt | model.with_structured_output(TicketTriage, include_raw=True)


PARSER = PydanticOutputParser(pydantic_object=TicketTriage)


def instructed_prompt() -> ChatPromptTemplate:
    """Format instructions go in the prompt; ``partial`` fills them once at build time."""
    return ChatPromptTemplate.from_messages(
        [("system", SYSTEM + "\n{format_instructions}"), ("human", "{ticket}")]
    ).partial(format_instructions=PARSER.get_format_instructions())


def triage_with_parser(model: BaseChatModel) -> Runnable[Any, TicketTriage]:
    """Text model + parser. ``PydanticOutputParser`` already strips Markdown code fences."""
    return instructed_prompt() | model | PARSER


def stream_partial_json(model: BaseChatModel, ticket: str) -> list[dict[str, Any]]:
    """``JsonOutputParser`` streams *partial* objects as the JSON arrives.

    A UI can show the category before the summary is finished. Partial objects are not
    validated: only trust the last one, and validate it.
    """
    return list((instructed_prompt() | model | JsonOutputParser()).stream({"ticket": ticket}))


@dataclass
class RepairResult:
    """What happened while getting a valid object out of the model."""

    value: TicketTriage | None
    attempts: int
    errors: list[str] = field(default_factory=list)


def short_error(exc: Exception) -> str:
    """Every problem pydantic found, one ``field | reason`` each; the model fixes what it is told."""
    cause = exc if isinstance(exc, ValidationError) else exc.__cause__
    if not isinstance(cause, ValidationError):
        return "the reply is not valid JSON"
    return "; ".join(
        f"{'.'.join(map(str, e['loc']))} | {e['msg']} [type={e['type']}, input_value={e['input']!r}, input_type={type(e['input']).__name__}]"
        for e in cause.errors()
    )


def triage_with_repair(model: BaseChatModel, ticket: str, max_attempts: int = 3) -> RepairResult:
    """Parse; on failure send the bad output and the validation error back and ask again.

    Bounded: every repair round is another paid call, and a model that misunderstands the schema
    will not converge. Show the model its own output (as an ``AIMessage``) plus the error, so it
    can fix that output instead of starting over.
    """
    messages: list[BaseMessage] = [SystemMessage(SYSTEM + "\n" + PARSER.get_format_instructions()), HumanMessage(ticket)]
    errors: list[str] = []
    for attempt in range(1, max_attempts + 1):
        reply = model.invoke(messages)
        try:
            return RepairResult(PARSER.invoke(reply), attempt, errors)
        except OutputParserException as exc:
            errors.append(short_error(exc))
            messages += [
                AIMessage(reply.text),
                HumanMessage(f"Your answer failed validation: {errors[-1]}. Reply with corrected JSON only."),
            ]
    return RepairResult(None, max_attempts, errors)
