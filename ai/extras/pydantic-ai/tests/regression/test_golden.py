"""Golden JSON regressions: what each lesson sends to the model and what it returns.

Author: Animesh Kumar Dubey

The "request" side of an agent is what the model is shown: instructions, tool
definitions and output schemas. The "output" side is the validated result and the
normalised message transcript. ``GOLDEN_UPDATE=1`` rewrites the files.
"""

import json
from decimal import Decimal

import pytest
from pydantic_ai import Agent, capture_run_messages
from pydantic_ai.messages import ModelResponse, ToolCallPart
from pydantic_ai.models.function import AgentInfo, FunctionModel

from fakes import chunked_stream_model, final_output, scripted_model
from helpdesk import sample_deps
from structured_output import DRAFT, build_decision_agent, output_modes, stream_draft
from testing_agents import order_agent, order_script, sample_orders, transcript
from tests.support.golden import assert_golden
from tools_deps import build_helpdesk_agent, happy_path_script
from typed_agents import build_triage_agent, output_contract, triage

pytestmark = pytest.mark.regression


def jsonable(value):
    return json.loads(json.dumps(value, default=str))


def model_view(agent: Agent, deps=None) -> dict:
    """Everything the model is shown on the first request of a run."""
    seen: dict = {}

    def spy(messages, info: AgentInfo) -> ModelResponse:
        seen.update(
            instructions=info.instructions,
            function_tools=[
                {"name": t.name, "description": t.description, "parameters": t.parameters_json_schema}
                for t in info.function_tools
            ],
            output_tools=[
                {"name": t.name, "description": t.description, "parameters": t.parameters_json_schema}
                for t in info.output_tools
            ],
            output_mode=info.model_request_parameters.output_mode,
            allow_text_output=info.allow_text_output,
        )
        raise _Stop

    with agent.override(model=FunctionModel(spy)), pytest.raises(_Stop):
        agent.run_sync("golden", deps=deps)
    return jsonable(seen)


class _Stop(Exception):
    pass


TICKETS = [
    "The dashboard has been down since 09:00, every page returns 500.",
    "I was charged twice for the March invoice, please refund one.",
    "Locked out after resetting my password.",
    "Do you have a dark mode?",
]


def test_01_requests():
    assert_golden("01_requests", {"model_view": model_view(build_triage_agent()), "contract": jsonable(output_contract())})


def test_01_outputs():
    assert_golden("01_outputs", [{"ticket": t, **triage(t).model_dump()} for t in TICKETS])


def test_02_requests():
    assert_golden("02_requests", model_view(build_helpdesk_agent(), deps=sample_deps()))


def test_02_outputs():
    deps = sample_deps()
    with capture_run_messages() as messages:
        result = build_helpdesk_agent(happy_path_script()).run_sync("ana@example.com: inv_101 was a duplicate", deps=deps)
    assert_golden(
        "02_outputs",
        jsonable(
            {
                "output": result.output.model_dump(),
                "refunds": [[r.invoice_id, str(r.amount)] for r in deps.refunds],
                "usage": {"requests": result.usage.requests, "tool_calls": result.usage.tool_calls},
                "transcript": transcript(messages),
            }
        ),
    )


def test_03_requests():
    assert_golden("03_requests", {"decision_agent": model_view(build_decision_agent(), deps=sample_deps()), "modes": output_modes()})


def test_03_outputs():
    deps = sample_deps()
    decisions = {}
    for label, args in {
        "within_policy": {"invoice_id": "inv_101", "amount": "29.00", "reason": "duplicate"},
        "over_limit": {"invoice_id": "inv_200", "amount": "120.00", "reason": "cancelled"},
    }.items():
        model = scripted_model([ModelResponse(parts=[ToolCallPart("approve_refund", args)])])
        out = build_decision_agent(model).run_sync(label, deps=deps).output
        decisions[label] = {"type": type(out).__name__, **out.model_dump()}
    partials, final = stream_draft(chunked_stream_model(DRAFT, chunk=16))
    assert_golden(
        "03_outputs",
        jsonable({"decisions": decisions, "stream": {"partials": [p.model_dump() for p in partials], "final": final.model_dump()}}),
    )


def test_04_outputs():
    with order_agent.override(model=order_script()), capture_run_messages() as messages:
        order_agent.run_sync("Where is A-1001?", deps=sample_orders())
    assert_golden("04_outputs", {"transcript": jsonable(transcript(messages))})
