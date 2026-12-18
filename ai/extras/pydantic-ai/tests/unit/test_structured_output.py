"""Unit tests for lesson 03 (validators, unions, streaming).

Author: Animesh Kumar Dubey
"""

from decimal import Decimal

import pytest
from pydantic_ai import Agent, RunContext, capture_run_messages
from pydantic_ai.exceptions import UnexpectedModelBehavior
from pydantic_ai.messages import ModelRequest, ModelResponse, ToolCallPart, ToolReturnPart
from pydantic_ai.models.function import FunctionModel

from fakes import chunked_stream_model, scripted_model
from helpdesk import sample_deps
from structured_output import DRAFT, Draft, Escalation, RefundDecision, build_decision_agent, output_modes, stream_draft

pytestmark = pytest.mark.unit


def answer(tool, **args):
    return ModelResponse(parts=[ToolCallPart(tool, args)])


def decide(*steps):
    return build_decision_agent(scripted_model(list(steps))).run_sync("case", deps=sample_deps()).output


def test_each_union_member_is_its_own_named_output_tool():
    seen = {}

    def spy(messages, info):
        seen["names"] = [t.name for t in info.output_tools]
        seen["descriptions"] = [t.description for t in info.output_tools]
        return answer("escalate", team="legal", reason="r")

    build_decision_agent(FunctionModel(spy)).run_sync("x", deps=sample_deps())
    assert seen["names"] == ["approve_refund", "escalate"]
    assert seen["descriptions"] == ["Approve a refund", "Hand the case to a human team"]


def test_refund_within_policy_passes_through():
    out = decide(answer("approve_refund", invoice_id="inv_101", amount="29.00", reason="dup"))
    assert out == RefundDecision(invoice_id="inv_101", amount=Decimal("29.00"), reason="dup")


def test_validator_rewrites_large_refund_into_escalation_without_a_retry():
    out = decide(answer("approve_refund", invoice_id="inv_200", amount="120.00", reason="r"))
    assert out == Escalation(team="billing", reason="120.00 exceeds the auto refund limit")


def test_validator_sends_the_model_back_when_the_refund_exceeds_the_invoice():
    with capture_run_messages() as messages:
        out = decide(
            answer("approve_refund", invoice_id="inv_100", amount="290.00", reason="r"),
            answer("approve_refund", invoice_id="inv_100", amount="29.00", reason="r"),
        )
    assert out.amount == Decimal("29.00")
    retries = [p for m in messages if isinstance(m, ModelRequest) for p in m.parts if isinstance(p, ToolReturnPart) and p.outcome == "retried"]
    assert len(retries) == 1 and "only 29.00" in retries[0].content


def test_output_retry_budget_is_separate_and_bounded():
    bad = answer("approve_refund", invoice_id="inv_999", amount="1.00", reason="r")
    with pytest.raises(UnexpectedModelBehavior):
        decide(bad, bad, bad, bad)
    # the output budget is 2 retries: two bad answers then a good one still succeeds
    good = answer("escalate", team="fraud", reason="unknown invoice")
    assert decide(bad, bad, good) == Escalation(team="fraud", reason="unknown invoice")


def test_schema_rules_are_checked_before_the_validator_runs():
    with capture_run_messages() as messages:
        out = decide(
            answer("approve_refund", invoice_id="inv_100", amount="-5", reason="r"),
            answer("escalate", team="billing", reason="r"),
        )
    assert isinstance(out, Escalation)
    retry = [p for m in messages if isinstance(m, ModelRequest) for p in m.parts if isinstance(p, ToolReturnPart)][0]
    assert retry.retry.cause == "validation_error"


def test_output_modes_differ_in_what_the_model_is_given():
    modes = output_modes()
    assert modes["tool"] == {"output_mode": "tool", "output_tools": ["final_result"], "allow_text_output": False, "schema_in_instructions": False}
    assert modes["native"]["output_mode"] == "native" and modes["native"]["output_tools"] == []
    assert modes["prompted"]["schema_in_instructions"] is True
    assert modes["native"]["schema_in_instructions"] is False


def test_streaming_yields_growing_partials_then_the_final_value():
    partials, final = stream_draft(chunked_stream_model(DRAFT, chunk=16))
    assert final == Draft(**DRAFT)
    bodies = [p.body for p in partials]
    assert bodies == sorted(bodies, key=len)
    assert all(DRAFT["body"].startswith(b) for b in bodies)


def test_partial_outputs_reach_validators_flagged_as_partial():
    flags = []
    agent = Agent(chunked_stream_model(DRAFT, chunk=20), output_type=Draft)

    @agent.output_validator
    def record(ctx: RunContext[None], output: Draft) -> Draft:
        flags.append(ctx.partial_output)
        return output

    with agent.run_stream_sync("x") as result:
        list(result.stream_output(debounce_by=None))
        result.get_output()
    assert flags[-1] is False
    assert flags.count(False) >= 1 and flags.count(True) >= 2
