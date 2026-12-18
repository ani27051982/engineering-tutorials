"""Integration tests: several lessons and the full agent graph together.

Author: Animesh Kumar Dubey

These go through the real Pydantic AI run loop (graph, tool manager, output
validation, streaming), sync and async, with stand-in models only.
"""

import asyncio
import importlib
from decimal import Decimal

import pytest
from pydantic_ai import Agent, RunContext, UsageLimits, capture_run_messages
from pydantic_ai.exceptions import UsageLimitExceeded
from pydantic_ai.messages import ModelRequest, ModelResponse, ToolCallPart, ToolReturnPart, UserPromptPart

from fakes import call, chunked_stream_model, final_output, say, scripted_model
from helpdesk import HelpdeskDeps, sample_deps
from structured_output import DRAFT, Draft, Escalation, RefundDecision, build_decision_agent
from testing_agents import order_agent, order_script, sample_orders, transcript
from tools_deps import build_helpdesk_agent, happy_path_script
from typed_agents import build_triage_agent, keyword_triage_model

pytestmark = pytest.mark.integration


def handle_ticket(ticket: str, deps: HelpdeskDeps, decision_model) -> object:
    """Lesson 01 routes, lesson 03 decides: only billing tickets reach the refund agent."""
    triage = build_triage_agent(keyword_triage_model()).run_sync(ticket).output
    if triage.category != "billing":
        return triage
    return build_decision_agent(decision_model).run_sync(ticket, deps=deps).output


def test_triage_then_decision_pipeline():
    deps = sample_deps()
    refund = scripted_model([ModelResponse(parts=[ToolCallPart("approve_refund", {"invoice_id": "inv_101", "amount": "29.00", "reason": "dup"})])])
    assert handle_ticket("charged twice on inv_101", deps, refund) == RefundDecision(invoice_id="inv_101", amount=Decimal("29.00"), reason="dup")
    outage = handle_ticket("site is down", deps, scripted_model([]))
    assert outage.category == "outage"


def test_agent_delegation_shares_one_usage_budget():
    """A tool that runs another agent passes ctx.usage, so limits cover both agents."""
    triage_agent = build_triage_agent(keyword_triage_model())
    router: Agent[None, str] = Agent(scripted_model([call("classify", ticket="refund please"), call("classify", ticket="down"), say("done")]))

    @router.tool
    async def classify(ctx: RunContext[None], ticket: str) -> str:
        # Must be async: run_sync inside a running agent raises UserError (deadlock guard).
        return (await triage_agent.run(ticket, usage=ctx.usage)).output.category

    result = router.run_sync("route these")
    assert result.output == "done"
    assert result.usage.requests == 5  # 3 router requests + 2 delegated triage requests
    with pytest.raises(UsageLimitExceeded):
        router.run_sync("route these", usage_limits=UsageLimits(request_limit=3))


def test_async_runs_in_parallel_keep_their_deps_apart():
    agent = build_helpdesk_agent(happy_path_script())

    async def both():
        a, b = sample_deps(), sample_deps()
        b.invoices.pop("inv_101")  # second tenant: the refund target does not exist
        results = await asyncio.gather(agent.run("a", deps=a), agent.run("b", deps=b))
        return a, b, results

    a, b, results = asyncio.run(both())
    assert len(a.refunds) == 1 and b.refunds == []
    retried = [
        p.tool_name
        for m in results[1].all_messages()
        if isinstance(m, ModelRequest)
        for p in m.parts
        if isinstance(p, ToolReturnPart) and p.outcome == "retried"
    ]
    # Tenant b's tool refused the refund. (A script does not react to that, a real model would.)
    assert retried == ["find_customer", "issue_refund"]


def test_async_streaming_structured_output():
    async def stream():
        agent = Agent(chunked_stream_model(DRAFT, chunk=12), output_type=Draft)
        async with agent.run_stream("x") as result:
            partials = [p async for p in result.stream_output(debounce_by=None)]
            return partials, await result.get_output()

    partials, final = asyncio.run(stream())
    assert final == Draft(**DRAFT) and len(partials) > 3


def test_conversation_continues_with_message_history():
    seen = []

    def remember(messages, info):
        seen.append([p.content for m in messages if isinstance(m, ModelRequest) for p in m.parts if isinstance(p, UserPromptPart)])
        return say(f"turn {len(seen)}")

    from pydantic_ai.models.function import FunctionModel

    agent = Agent(FunctionModel(remember))
    first = agent.run_sync("my order is A-1001")
    second = agent.run_sync("when will it arrive?", message_history=first.new_messages())
    assert second.output == "turn 2"
    assert seen[1] == ["my order is A-1001", "when will it arrive?"]
    assert len(second.all_messages()) == 4 and len(second.new_messages()) == 2


def test_override_works_from_inside_async_application_code():
    async def app():
        with order_agent.override(model=order_script("A-1002")):
            return await order_agent.run("Where is A-1002?", deps=sample_orders())

    result = asyncio.run(app())
    assert transcript(result.all_messages())[-1] == {"response": [{"text": "Order A-1002 is processing, expected 2026-12-28."}]}


def test_validator_and_tools_in_one_run():
    """Tools gather data, the output validator enforces policy on the final answer."""
    agent = build_decision_agent(
        scripted_model(
            [
                ModelResponse(parts=[ToolCallPart("approve_refund", {"invoice_id": "inv_200", "amount": "130.00", "reason": "r"})]),
                ModelResponse(parts=[ToolCallPart("approve_refund", {"invoice_id": "inv_200", "amount": "120.00", "reason": "r"})]),
            ]
        )
    )
    with capture_run_messages() as messages:
        out = agent.run_sync("x", deps=sample_deps()).output
    assert out == Escalation(team="billing", reason="120.00 exceeds the auto refund limit")
    returns = [p for m in messages if isinstance(m, ModelRequest) for p in m.parts if isinstance(p, ToolReturnPart)]
    assert [p.outcome for p in returns] == ["retried", "success"]


@pytest.mark.parametrize("module", ["typed_agents", "tools_deps", "structured_output", "testing_agents"])
def test_every_lesson_demo_runs(module, capsys):
    importlib.import_module(module).main()
    assert capsys.readouterr().out.strip()
