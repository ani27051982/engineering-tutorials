"""Unit tests for lesson 01 (typed agents).

Author: Animesh Kumar Dubey
"""

import pytest
from pydantic import ValidationError
from pydantic_ai import Agent
from pydantic_ai.exceptions import UnexpectedModelBehavior
from pydantic_ai.messages import ModelResponse, TextPart, ToolCallPart
from pydantic_ai.models.function import FunctionModel
from pydantic_ai.models.test import TestModel

from typed_agents import Triage, build_triage_agent, keyword_triage_model, output_contract, rule_based_triage, triage

pytestmark = pytest.mark.unit


@pytest.mark.parametrize(
    ("ticket", "category", "priority"),
    [
        ("API is down, every call returns 500", "outage", 1),
        ("I was charged twice", "billing", 2),
        ("Locked out, 2FA code never arrives", "account", 3),
        ("Feature idea: dark mode", "other", 4),
    ],
)
def test_keyword_stand_in_triages_by_rule(ticket, category, priority):
    result = triage(ticket)
    assert isinstance(result, Triage)
    assert (result.category, result.priority) == (category, priority)


def test_first_matching_rule_wins_so_outage_beats_billing():
    assert rule_based_triage("billing page is down")["category"] == "outage"


def test_testmodel_produces_schema_valid_output_without_understanding():
    out = build_triage_agent(TestModel()).run_sync("whatever").output
    assert isinstance(out, Triage)
    assert 1 <= out.priority <= 4


def test_testmodel_custom_output_args_are_still_validated():
    good = build_triage_agent(TestModel(custom_output_args={"category": "billing", "priority": 2, "summary": "s"}))
    assert good.run_sync("x").output.category == "billing"
    bad = build_triage_agent(TestModel(custom_output_args={"category": "billing", "priority": 9, "summary": "s"}))
    with pytest.raises(UnexpectedModelBehavior):
        bad.run_sync("x")


def test_output_contract_is_a_tool_with_the_pydantic_schema():
    contract = output_contract()
    assert contract["output_mode"] == "tool"
    assert contract["allow_text_output"] is False
    schema = contract["parameters"]
    assert set(schema["required"]) == {"category", "priority", "summary"}
    assert schema["properties"]["category"]["enum"] == ["billing", "outage", "account", "other"]
    assert schema["properties"]["priority"]["minimum"] == 1


def test_plain_text_reply_is_rejected_when_a_structured_output_is_required():
    def chatty(messages, info):
        return ModelResponse(parts=[TextPart("Sounds like billing to me!")])

    with pytest.raises(UnexpectedModelBehavior):
        build_triage_agent(FunctionModel(chatty)).run_sync("x")


def test_invalid_output_gets_one_retry_then_succeeds():
    calls = []

    def flaky(messages, info):
        calls.append(len(messages))
        args = {"category": "nonsense", "priority": 1, "summary": "s"} if len(calls) == 1 else {"category": "other", "priority": 4, "summary": "s"}
        return ModelResponse(parts=[ToolCallPart(info.output_tools[0].name, args)])

    assert build_triage_agent(FunctionModel(flaky)).run_sync("x").output.category == "other"
    assert len(calls) == 2


def test_triage_model_rejects_out_of_range_priority_directly():
    with pytest.raises(ValidationError):
        Triage(category="other", priority=0, summary="x")


def test_agent_without_a_model_fails_at_run_time_not_import_time():
    agent = build_triage_agent()
    assert isinstance(agent, Agent)
    with pytest.raises(Exception, match="model"):
        agent.run_sync("x")
    assert build_triage_agent(keyword_triage_model()).run_sync("refund please").output.category == "billing"
