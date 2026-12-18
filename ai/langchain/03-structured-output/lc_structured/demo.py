"""Lesson 03 demo: structured output with tool calling, parsers, validation and repair.

Author: Animesh Kumar Dubey

Run: ``make run L=03``.
"""

from __future__ import annotations

import json
from typing import Any

from langchain.messages import AIMessage
from langchain_core.language_models.fake_chat_models import FakeListChatModel, GenericFakeChatModel
from langchain_core.utils.function_calling import convert_to_openai_tool

from lc_fakes import RuleChatModel, ToolCallingFakeChatModel
from lc_fakes.report import print_report
from lc_structured.fakes import BAD_PRIORITY, GOOD, careless_then_careful, never_learns, triage_tool_call
from lc_structured.schemas import TicketTriage
from lc_structured.structured import (
    short_error,
    stream_partial_json,
    triage_with_parser,
    triage_with_raw,
    triage_with_repair,
    triage_with_tools,
)

TICKET = {"ticket": "I was charged twice for order 77"}


def run_demo() -> dict[str, Any]:
    tool_schema = convert_to_openai_tool(TicketTriage)["function"]

    good_model = ToolCallingFakeChatModel(messages=iter([AIMessage("", tool_calls=[triage_tool_call(GOOD)])]))
    parsed = triage_with_tools(good_model).invoke(TICKET)

    bad_model = ToolCallingFakeChatModel(messages=iter([AIMessage("", tool_calls=[triage_tool_call(BAD_PRIORITY)])]))
    raw = triage_with_raw(bad_model).invoke(TICKET)

    text_model = FakeListChatModel(responses=["```json\n" + json.dumps(GOOD) + "\n```"])
    from_text = triage_with_parser(text_model).invoke(TICKET)

    stream_model = GenericFakeChatModel(messages=iter([json.dumps({"category": "bug", "priority": 1, "summary": "App crashes on login"})]))
    partials = stream_partial_json(stream_model, "The app crashes")

    repaired = triage_with_repair(RuleChatModel(responder=careless_then_careful), TICKET["ticket"])
    gave_up = triage_with_repair(RuleChatModel(responder=never_learns), TICKET["ticket"], max_attempts=2)

    return {
        "tool_name": tool_schema["name"],
        "tool_description": tool_schema["description"],
        "tool_required": tool_schema["parameters"]["required"],
        "with_structured_output": parsed.model_dump(),
        "include_raw_parsed": raw["parsed"],
        "include_raw_error": short_error(raw["parsing_error"]),
        "parser_from_fenced_text": from_text.model_dump(),
        "partial_json_stream": partials,
        "repair_attempts": repaired.attempts,
        "repair_errors": repaired.errors,
        "repaired_value": repaired.value.model_dump() if repaired.value else None,
        "gave_up_after": gave_up.attempts,
        "gave_up_value": gave_up.value,
    }


def main() -> None:
    print_report("Lesson 03: structured output", run_demo())


if __name__ == "__main__":
    main()
