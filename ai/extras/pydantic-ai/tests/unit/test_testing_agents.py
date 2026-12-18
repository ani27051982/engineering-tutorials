"""Unit tests for lesson 04 (override, capture_run_messages, transcripts).

Author: Animesh Kumar Dubey
"""

import pytest
from pydantic_ai import capture_run_messages, models
from pydantic_ai.exceptions import ModelHTTPError, ToolRetriesExceeded, UsageLimitExceeded
from pydantic_ai.models.test import TestModel

from fakes import call, say, scripted_model
from testing_agents import (
    PRODUCTION_MODEL,
    answer_order_question,
    looping_model,
    order_agent,
    order_script,
    outage_model,
    sample_orders,
    transcript,
    with_fallback,
)

pytestmark = pytest.mark.unit


def test_model_requests_are_disabled_for_the_whole_test_session():
    assert models.ALLOW_MODEL_REQUESTS is False


def test_production_agent_is_built_with_the_real_model_name_but_never_resolved():
    assert PRODUCTION_MODEL == "anthropic:claude-sonnet-5-5"
    with pytest.raises(Exception):  # no anthropic package and no network: fails before any request
        order_agent.run_sync("x", deps=sample_orders())


def test_override_reaches_application_code_and_ends_with_the_block():
    deps = sample_orders()
    with order_agent.override(model=order_script()):
        assert answer_order_question("Where is A-1001?", deps) == "Order A-1001 is shipped, expected 2026-12-21."
    assert deps.lookups == ["A-1001"]
    with pytest.raises(Exception):
        answer_order_question("again", deps)


def test_override_can_swap_deps_too():
    other = sample_orders()
    other.orders["A-1001"]["status"] = "lost"
    with order_agent.override(model=order_script(), deps=other):
        assert "is lost" in answer_order_question("Where is A-1001?", sample_orders())
    assert other.lookups == ["A-1001"]


def test_transcript_drops_ids_and_timestamps():
    with order_agent.override(model=order_script()), capture_run_messages() as messages:
        answer_order_question("Where is A-1001?", sample_orders())
    steps = transcript(messages)
    assert steps[1] == {"response": [{"call": "lookup_order", "args": {"order_id": "A-1001"}}]}
    assert "instructions" in steps[0] and "instructions" not in steps[2]
    assert "timestamp" not in repr(steps) and "pyd_ai" not in repr(steps)


def test_transcript_shows_retries_with_their_cause():
    script = scripted_model([call("lookup_order", order_id="nope"), say("I could not find it.")])
    with order_agent.override(model=script), capture_run_messages() as messages:
        answer_order_question("x", sample_orders())
    assert transcript(messages)[2]["request"] == [
        {"retry": "lookup_order", "cause": "model_retry", "content": "No order 'nope'. Order ids look like A-1001."}
    ]


def test_capture_run_messages_keeps_history_of_a_failed_run():
    with order_agent.override(model=scripted_model([call("lookup_order", order_id="Z-9")] * 3)):
        with capture_run_messages() as messages, pytest.raises(ToolRetriesExceeded):
            answer_order_question("x", sample_orders())
    steps = transcript(messages)
    # The history ends with the call that used up the retries; the error itself is the exception.
    assert [list(step)[0] for step in steps] == ["request", "response", "request", "response"]
    assert steps[2]["request"][0]["retry"] == "lookup_order"
    assert steps[3] == {"response": [{"call": "lookup_order", "args": {"order_id": "Z-9"}}]}
    assert messages[-1].parts == []  # raw history: an empty, never sent request


def test_usage_limits_stop_a_looping_model():
    deps = sample_orders()
    with order_agent.override(model=looping_model()), pytest.raises(UsageLimitExceeded):
        answer_order_question("x", deps)
    # 4 requests were sent and their tool calls ran; the limit blocks the 5th request.
    assert len(deps.lookups) == 4


def test_outage_surfaces_as_model_http_error_without_fallback():
    with order_agent.override(model=outage_model()), pytest.raises(ModelHTTPError) as info:
        answer_order_question("x", sample_orders())
    assert info.value.status_code == 503


def test_fallback_model_moves_on_to_the_backup():
    with order_agent.override(model=with_fallback(outage_model(), order_script("A-1002"))):
        assert answer_order_question("x", sample_orders()).startswith("Order A-1002 is processing")


def test_testmodel_text_output_for_quick_plumbing_checks():
    with order_agent.override(model=TestModel(call_tools=[], custom_output_text="ok")):
        assert answer_order_question("x", sample_orders()) == "ok"
