"""Named regressions: each test pins one behaviour that bit someone once.

Author: Animesh Kumar Dubey
"""

import pytest
from pydantic import BaseModel
from pydantic_ai import Agent, ModelRetry, RunContext, capture_run_messages
from pydantic_ai.messages import ModelRequest, RetryPromptPart, ToolReturnPart
from pydantic_ai.usage import RunUsage

from fakes import call, chunked_stream_model, say, scripted_model
from testing_agents import order_agent, order_script, sample_orders, transcript

pytestmark = pytest.mark.regression


class Note(BaseModel):
    title: str
    body: str


NOTE = {"title": "Release notes", "body": "Fixed the login redirect loop on Safari."}


def test_bug_version_check_and_banner_stay_off():
    """pydantic-ai 2.x checks for new releases over HTTP and prints a banner unless told not to."""
    import os

    from pydantic_ai import _version_check  # private, but it is the gate the library uses

    assert "PYDANTIC_AI_NO_VERSION_CHECK" in os.environ and "PYDANTIC_AI_NO_BANNER" in os.environ
    assert _version_check.version_check_enabled() is False


def test_bug_tool_retry_is_a_tool_return_not_a_retry_prompt():
    """2.x reports ModelRetry from a tool as ToolReturnPart(outcome='retried'); code that
    searched for RetryPromptPart silently found nothing."""
    script = scripted_model([call("lookup_order", order_id="nope"), say("not found")])
    with order_agent.override(model=script), capture_run_messages() as messages:
        order_agent.run_sync("x", deps=sample_orders())
    request_parts = [p for m in messages if isinstance(m, ModelRequest) for p in m.parts]
    assert not any(isinstance(p, RetryPromptPart) for p in request_parts)
    retried = [p for p in request_parts if isinstance(p, ToolReturnPart) and p.outcome == "retried"]
    assert retried[0].retry.cause == "model_retry"


def test_bug_default_debounce_makes_partial_count_timing_dependent():
    """stream_output() debounces by 0.1 s by default; tests must pass debounce_by=None."""
    agent = Agent(chunked_stream_model(NOTE, chunk=10), output_type=Note)
    with agent.run_stream_sync("x") as result:
        partials = list(result.stream_output(debounce_by=None))
    with agent.run_stream_sync("x") as again:
        partials_again = list(again.stream_output(debounce_by=None))
    assert partials == partials_again
    assert len(partials) > 4


def test_bug_validator_without_partial_guard_hides_streaming_partials():
    """A validator that raises ModelRetry on an incomplete draft drops every partial."""

    def build(guarded: bool) -> Agent:
        agent = Agent(chunked_stream_model(NOTE, chunk=10), output_type=Note)

        @agent.output_validator
        def must_end_with_full_stop(ctx: RunContext[None], output: Note) -> Note:
            if guarded and ctx.partial_output:
                return output
            if not output.body.endswith("."):
                raise ModelRetry("End the body with a full stop.")
            return output

        return agent

    counts = {}
    for guarded in (True, False):
        with build(guarded).run_stream_sync("x") as result:
            counts[guarded] = len([p for p in result.stream_output(debounce_by=None) if p.body != NOTE["body"]])
    assert counts[True] > 0
    assert counts[False] == 0


def test_bug_function_model_tool_call_ids_are_random_so_compare_transcripts():
    def run():
        with order_agent.override(model=order_script()), capture_run_messages() as messages:
            order_agent.run_sync("Where is A-1001?", deps=sample_orders())
        return messages

    first, second = run(), run()
    assert first[1].parts[0].tool_call_id != second[1].parts[0].tool_call_id
    assert transcript(first) == transcript(second)


def test_bug_usage_is_a_property():
    """``result.usage()`` was a method in 1.x; in 2.x it is a property returning RunUsage."""
    result = Agent(scripted_model([say("hi")])).run_sync("x")
    assert isinstance(result.usage, RunUsage)
    assert result.usage.requests == 1


def test_bug_run_sync_inside_a_tool_is_refused():
    """Nested run_sync deadlocks the event loop; pydantic-ai raises UserError instead."""
    from pydantic_ai.exceptions import UserError

    inner = Agent(scripted_model([say("inner")]))
    outer = Agent(scripted_model([call("ask_inner"), say("outer")]))

    @outer.tool_plain
    def ask_inner() -> str:
        return inner.run_sync("x").output

    with pytest.raises(UserError, match="cannot be used inside a synchronous tool"):
        outer.run_sync("x")


def test_bug_failed_run_history_ends_with_an_empty_request():
    from pydantic_ai.exceptions import ToolRetriesExceeded

    with order_agent.override(model=scripted_model([call("lookup_order", order_id="Z-9")] * 3)):
        with capture_run_messages() as messages, pytest.raises(ToolRetriesExceeded):
            order_agent.run_sync("x", deps=sample_orders())
    assert isinstance(messages[-1], ModelRequest) and messages[-1].parts == []
    assert "request" in transcript(messages)[-2] and "response" in transcript(messages)[-1]


def _refund_run(deps, *steps):
    from fakes import final_output
    from tools_deps import build_helpdesk_agent

    done = final_output({"customer_id": "cus_2", "action": "refunded", "detail": "x"})
    with capture_run_messages() as messages:
        build_helpdesk_agent(scripted_model([*steps, done])).run_sync("x", deps=deps)
    returns = [p for m in messages if isinstance(m, ModelRequest) for p in m.parts if isinstance(p, ToolReturnPart)]
    return [p.content for p in returns if p.outcome == "retried"]


def test_bug_open_invoice_was_refunded():
    """The tool promised to refund a *paid* invoice and never looked at the status, so a
    customer could be paid back money that never arrived."""
    from dataclasses import replace

    from helpdesk import sample_deps

    deps = sample_deps()
    deps.invoices["inv_100"] = replace(deps.invoices["inv_100"], status="open")
    refusals = _refund_run(deps, call("issue_refund", invoice_id="inv_100", amount="5.00"))
    assert deps.refunds == [] and "is open, not paid" in refusals[0]


def test_bug_auto_refund_limit_was_per_call_so_two_calls_beat_it():
    """100 of 120 USD went out in two refunds of 50 although everything above 50 needs a person."""
    from helpdesk import sample_deps

    deps = sample_deps()
    fifty = call("issue_refund", invoice_id="inv_200", amount="50.00")
    refusals = _refund_run(deps, fifty, fifty)
    assert [str(r.amount) for r in deps.refunds] == ["50.00"] and "above the auto refund limit" in refusals[0]


def test_bug_two_refund_calls_in_one_reply_raced_past_the_check():
    """Tool calls of one reply run at the same time (sync tools in threads). Both read
    "0 already refunded" before either wrote, and the invoice was refunded twice."""
    import time

    from pydantic_ai.messages import ModelResponse, ToolCallPart

    from helpdesk import sample_deps

    class SlowLedger(list):
        def __iter__(self):
            snapshot = list.copy(self)
            time.sleep(0.05)  # the time a real query takes
            return iter(snapshot)

    deps = sample_deps()
    deps.refunds = SlowLedger()
    args = {"invoice_id": "inv_100", "amount": "29.00"}
    both = ModelResponse(parts=[ToolCallPart("issue_refund", args), ToolCallPart("issue_refund", args)])
    _refund_run(deps, both)
    assert len(deps.refunds) == 1
