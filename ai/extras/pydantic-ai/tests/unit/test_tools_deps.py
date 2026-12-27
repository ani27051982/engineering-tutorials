"""Unit tests for lesson 02 (tools, deps, ModelRetry).

Author: Animesh Kumar Dubey
"""

from decimal import Decimal

import pytest
from pydantic_ai import UsageLimits, capture_run_messages
from pydantic_ai.exceptions import ToolRetriesExceeded, UnexpectedModelBehavior, UsageLimitExceeded
from pydantic_ai.messages import ModelRequest, RetryPromptPart, ToolReturnPart
from pydantic_ai.models.function import FunctionModel
from pydantic_ai.models.test import TestModel

from fakes import call, final_output, scripted_model
from helpdesk import sample_deps
from tools_deps import Resolution, build_helpdesk_agent, happy_path_script, stubborn_script

pytestmark = pytest.mark.unit


def parts(messages, kind):
    return [p for m in messages if isinstance(m, ModelRequest) for p in m.parts if isinstance(p, kind)]


def retried(messages):
    """In pydantic-ai 2.x a tool retry is a ToolReturnPart with outcome 'retried'."""
    return [p for p in parts(messages, ToolReturnPart) if p.outcome == "retried"]


def succeeded(messages):
    return [p for p in parts(messages, ToolReturnPart) if p.outcome != "retried"]


def test_happy_path_refunds_through_deps():
    deps = sample_deps()
    result = build_helpdesk_agent(happy_path_script()).run_sync("refund inv_101", deps=deps)
    assert result.output == Resolution(customer_id="cus_1", action="refunded", detail="Duplicate charge on inv_101")
    assert [(r.invoice_id, r.amount) for r in deps.refunds] == [("inv_101", Decimal("29.00"))]


def test_deps_are_per_run_so_runs_do_not_share_state():
    agent = build_helpdesk_agent(happy_path_script(with_mistake=False))
    first, second = sample_deps(), sample_deps()
    agent.run_sync("a", deps=first)
    agent.run_sync("b", deps=second)
    assert len(first.refunds) == len(second.refunds) == 1


def test_model_retry_message_is_sent_back_to_the_model():
    with capture_run_messages() as messages:
        build_helpdesk_agent(happy_path_script()).run_sync("x", deps=sample_deps())
    retries = retried(messages)
    assert len(retries) == 1
    assert retries[0].tool_name == "find_customer"
    assert retries[0].retry.cause == "model_retry"
    assert (retries[0].retry.attempt, retries[0].retry.max_retries) == (1, 2)  # agent-level retries=2
    assert "No customer has the email 'ana@exmaple.com'" in retries[0].content
    assert parts(messages, RetryPromptPart) == []


def test_argument_validation_errors_become_retries_too():
    script = scripted_model(
        [
            call("issue_refund", invoice_id="inv_100", amount="twenty"),  # not a Decimal
            call("issue_refund", invoice_id="inv_100", amount="5.00"),
            final_output({"customer_id": "cus_1", "action": "refunded", "detail": "partial"}),
        ]
    )
    deps = sample_deps()
    with capture_run_messages() as messages:
        build_helpdesk_agent(script).run_sync("x", deps=deps)
    retry = retried(messages)[0]
    assert retry.retry.cause == "validation_error"
    assert retry.retry.max_retries == 1  # the per-tool retries=1 wins over the agent default
    assert retry.content[0]["loc"] == ["amount"]
    assert deps.refunds[0].amount == Decimal("5.00")


def test_refund_cannot_exceed_invoice_even_across_two_refunds():
    deps = sample_deps()
    script = scripted_model(
        [
            call("issue_refund", invoice_id="inv_100", amount="20.00"),
            call("issue_refund", invoice_id="inv_100", amount="20.00"),
            final_output({"customer_id": "cus_1", "action": "refunded", "detail": "x"}),
        ]
    )
    with capture_run_messages() as messages:
        build_helpdesk_agent(script).run_sync("x", deps=deps)
    assert [r.amount for r in deps.refunds] == [Decimal("20.00")]
    assert "20.00 was already refunded" in retried(messages)[0].content


def test_retries_are_bounded_per_tool():
    deps = sample_deps()
    with pytest.raises(ToolRetriesExceeded) as info:
        build_helpdesk_agent(stubborn_script()).run_sync("x", deps=deps)
    assert isinstance(info.value, UnexpectedModelBehavior)
    assert deps.refunds == []


def test_dynamic_instructions_come_from_this_runs_deps():
    seen = []

    def spy(messages, info):
        seen.append(info.instructions)
        return final_output({"customer_id": "-", "action": "no_action", "detail": "-"})(messages, info)

    deps = sample_deps()
    deps.auto_refund_limit = Decimal("75")
    build_helpdesk_agent(FunctionModel(spy)).run_sync("x", deps=deps)
    assert "Refunds above 75 USD must be escalated" in seen[0]
    assert "Always look the customer up by email first" in seen[0]


def test_tools_are_advertised_with_docstring_descriptions_and_schemas():
    seen = {}

    def spy(messages, info):
        seen.update({t.name: t for t in info.function_tools})
        return final_output({"customer_id": "-", "action": "no_action", "detail": "-"})(messages, info)

    build_helpdesk_agent(FunctionModel(spy)).run_sync("x", deps=sample_deps())
    assert sorted(seen) == ["find_customer", "issue_refund", "list_invoices"]
    assert seen["find_customer"].description == "Find a customer by email address."
    assert seen["issue_refund"].parameters_json_schema["required"] == ["invoice_id", "amount"]
    assert "ctx" not in seen["list_invoices"].parameters_json_schema["properties"]


def test_testmodel_calls_every_tool_and_exposes_weak_tools():
    # TestModel calls each tool with generated arguments: a cheap way to find tools
    # that crash on unexpected input instead of raising ModelRetry.
    with pytest.raises(ToolRetriesExceeded):
        build_helpdesk_agent(TestModel()).run_sync("x", deps=sample_deps())
    model = TestModel(call_tools=["list_invoices"])
    with capture_run_messages() as messages:
        with pytest.raises(ToolRetriesExceeded):
            build_helpdesk_agent(model).run_sync("x", deps=sample_deps())
    assert {p.tool_name for p in retried(messages)} == {"list_invoices"}


def test_usage_limits_stop_a_run_before_the_next_request():
    with pytest.raises(UsageLimitExceeded):
        build_helpdesk_agent(happy_path_script()).run_sync(
            "x", deps=sample_deps(), usage_limits=UsageLimits(request_limit=2)
        )


def test_usage_counts_requests_and_successful_tool_calls():
    result = build_helpdesk_agent(happy_path_script()).run_sync("x", deps=sample_deps())
    assert result.usage.requests == 5
    names = [p.tool_name for p in succeeded(result.all_messages())]
    assert names == ["find_customer", "list_invoices", "issue_refund", "final_result"]  # output tool too
    assert result.usage.tool_calls == 3  # the retried call is not counted
