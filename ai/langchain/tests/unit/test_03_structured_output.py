"""Unit tests for lesson 03: structured output, parsers, validation and repair.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import json

import pytest
from langchain.messages import AIMessage
from langchain_core.exceptions import OutputParserException
from langchain_core.language_models.fake_chat_models import FakeListChatModel, GenericFakeChatModel
from pydantic import ValidationError

from lc_fakes import RuleChatModel, ToolCallingFakeChatModel
from lc_structured.fakes import BAD_PRIORITY, GOOD, careless_then_careful, never_learns, triage_tool_call
from lc_structured.schemas import TicketTriage
from lc_structured.structured import (
    PARSER,
    instructed_prompt,
    stream_partial_json,
    triage_with_parser,
    triage_with_raw,
    triage_with_repair,
    triage_with_tools,
)

pytestmark = pytest.mark.unit
TICKET = {"ticket": "charged twice for order 77"}


def scripted(*args: dict) -> ToolCallingFakeChatModel:
    return ToolCallingFakeChatModel(messages=iter([AIMessage("", tool_calls=[triage_tool_call(a)]) for a in args]))


def test_schema_constraints() -> None:
    assert TicketTriage(**GOOD).priority == 2
    with pytest.raises(ValidationError):
        TicketTriage(**BAD_PRIORITY)
    with pytest.raises(ValidationError, match="twelve words"):
        TicketTriage(**{**GOOD, "summary": "word " * 13})
    with pytest.raises(ValidationError):
        TicketTriage(**{**GOOD, "category": "sales"})


def test_with_structured_output_forces_the_schema_tool() -> None:
    model = scripted(GOOD)
    bound = model.with_structured_output(TicketTriage).first  # type: ignore[attr-defined]
    assert bound.kwargs["tool_choice"] == "any"
    assert [t["function"]["name"] for t in bound.kwargs["tools"]] == ["TicketTriage"]
    assert triage_with_tools(scripted(GOOD)).invoke(TICKET) == TicketTriage(**GOOD)


def test_with_structured_output_raises_on_invalid_arguments() -> None:
    with pytest.raises(ValidationError):
        triage_with_tools(scripted(BAD_PRIORITY)).invoke(TICKET)


def test_include_raw_returns_the_error_instead_of_raising() -> None:
    result = triage_with_raw(scripted(BAD_PRIORITY)).invoke(TICKET)
    assert result["parsed"] is None
    assert isinstance(result["parsing_error"], ValidationError)
    assert result["raw"].tool_calls[0]["args"]["priority"] == 9


def test_include_raw_success_has_no_error() -> None:
    result = triage_with_raw(scripted(GOOD)).invoke(TICKET)
    assert result["parsed"] == TicketTriage(**GOOD)
    assert result["parsing_error"] is None


def test_base_chat_model_without_bind_tools_cannot_do_structured_output() -> None:
    with pytest.raises(NotImplementedError):
        GenericFakeChatModel(messages=iter([])).with_structured_output(TicketTriage)


def test_format_instructions_are_in_the_prompt() -> None:
    system = instructed_prompt().invoke(TICKET).to_messages()[0].text
    assert '"priority"' in system and "JSON schema" in system


def test_pydantic_parser_strips_code_fences() -> None:
    model = FakeListChatModel(responses=["```json\n" + json.dumps(GOOD) + "\n```"])
    assert triage_with_parser(model).invoke(TICKET) == TicketTriage(**GOOD)


def test_pydantic_parser_reports_validation_errors_as_parser_exceptions() -> None:
    with pytest.raises(OutputParserException) as info:
        PARSER.parse(json.dumps(BAD_PRIORITY))
    assert info.value.llm_output == json.dumps(BAD_PRIORITY)


def test_partial_json_stream_grows_monotonically() -> None:
    final = {"category": "bug", "priority": 1, "summary": "App crashes on login"}
    partials = stream_partial_json(GenericFakeChatModel(messages=iter([json.dumps(final)])), "t")
    assert partials[-1] == final
    for earlier, later in zip(partials, partials[1:]):
        assert set(earlier) <= set(later)


def test_repair_feeds_the_error_back_and_succeeds() -> None:
    model = RuleChatModel(responder=careless_then_careful)
    result = triage_with_repair(model, TICKET["ticket"])
    assert result.value == TicketTriage(**GOOD)
    assert result.attempts == 2
    second_prompt = model.prompts[1]
    assert [m.type for m in second_prompt] == ["system", "human", "ai", "human"]
    assert "less than or equal to 5" in second_prompt[-1].text


def test_repair_is_bounded() -> None:
    model = RuleChatModel(responder=never_learns)
    result = triage_with_repair(model, TICKET["ticket"], max_attempts=3)
    assert result.value is None
    assert model.calls == 3
    assert len(result.errors) == 3
