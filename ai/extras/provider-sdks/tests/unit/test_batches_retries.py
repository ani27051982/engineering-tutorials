"""Unit tests for lesson 04 (batches, retries, timeouts, errors).

Author: Animesh Kumar Dubey
"""

import json

import anthropic
import httpx
import openai
import pytest
import respx

from batches_retries import (
    anthropic_batch_requests,
    anthropic_run_batch,
    classify_error,
    openai_batch_jsonl,
    openai_run_batch,
    sdk_backoff_schedule,
    with_retry_policy,
)
from fakes import ANTHROPIC_BASE_URL, OPENAI_BASE_URL, recording, recording_jsonl
from provider_models import ANTHROPIC_MODEL, OPENAI_MODEL

pytestmark = pytest.mark.unit
BATCH = "msgbatch_01HkcTjaV5uDC8jWR4ZsDV8d"
TICKETS = {"ticket-0001": "I was charged twice.", "ticket-0002": "The API is down.", "ticket-0003": ""}


def _ask(client):
    return client.messages.create(model=ANTHROPIC_MODEL, max_tokens=8, messages=[{"role": "user", "content": "hi"}])


def test_batch_requests_wrap_plain_message_params():
    request = anthropic_batch_requests({"t-1": "hello"})[0]
    assert request["custom_id"] == "t-1"
    assert request["params"]["messages"] == [{"role": "user", "content": "hello"}]


@pytest.mark.parametrize("ids", [["has space"], ["x" * 65], ["dup", "dup"]])
def test_custom_ids_are_validated_before_anything_is_sent(ids):
    from batches_retries import _check_ids

    with pytest.raises(ValueError):
        _check_ids(ids)


def test_anthropic_batch_polls_until_ended_and_keys_results_by_custom_id(router, anthropic_client):
    router.post(f"{ANTHROPIC_BASE_URL}/v1/messages/batches").respond(200, json=recording("anthropic_batch_in_progress"))
    router.get(f"{ANTHROPIC_BASE_URL}/v1/messages/batches/{BATCH}").side_effect = [
        respx.MockResponse(200, json=recording("anthropic_batch_in_progress")),
        respx.MockResponse(200, json=recording("anthropic_batch_ended")),
        respx.MockResponse(200, json=recording("anthropic_batch_ended")),
    ]
    router.get(f"{ANTHROPIC_BASE_URL}/v1/messages/batches/{BATCH}/results").respond(
        200, content=recording_jsonl("anthropic_batch_results")
    )
    waits: list[float] = []
    outcome = anthropic_run_batch(anthropic_client, anthropic_batch_requests(TICKETS), sleep=waits.append, poll_seconds=30)
    assert waits == [30, 30] and outcome.polls == 2
    assert outcome.succeeded == {"ticket-0001": "billing", "ticket-0002": "outage"}
    assert outcome.errored == {"ticket-0003": "messages: text content blocks must be non-empty"}


def test_anthropic_batch_poll_budget_is_enforced(router, anthropic_client):
    router.post(f"{ANTHROPIC_BASE_URL}/v1/messages/batches").respond(200, json=recording("anthropic_batch_in_progress"))
    router.get(f"{ANTHROPIC_BASE_URL}/v1/messages/batches/{BATCH}").respond(200, json=recording("anthropic_batch_in_progress"))
    with pytest.raises(TimeoutError):
        anthropic_run_batch(anthropic_client, anthropic_batch_requests(TICKETS), sleep=lambda _: None, max_polls=3)


def test_openai_batch_jsonl_lines_target_the_responses_endpoint():
    lines = [json.loads(line) for line in openai_batch_jsonl({"t-1": "hello"}).decode().splitlines()]
    assert lines == [{
        "custom_id": "t-1", "method": "POST", "url": "/v1/responses",
        "body": {"model": OPENAI_MODEL, "instructions": lines[0]["body"]["instructions"], "input": "hello", "max_output_tokens": 1024},
    }]


def _openai_batch_routes(router, final):
    router.post(f"{OPENAI_BASE_URL}/files").respond(200, json=recording("openai_file_uploaded"))
    router.post(f"{OPENAI_BASE_URL}/batches").respond(200, json=recording("openai_batch_validating"))
    router.get(f"{OPENAI_BASE_URL}/batches/batch_6750a0b1c2d3e4f5").respond(200, json=final)
    router.get(f"{OPENAI_BASE_URL}/files/file-9Zr4output000000000001/content").respond(200, content=recording_jsonl("openai_batch_output"))
    router.get(f"{OPENAI_BASE_URL}/files/file-9Zr4errors000000000001/content").respond(200, content=recording_jsonl("openai_batch_errors"))


def test_openai_batch_reads_output_and_error_files(router, openai_client):
    _openai_batch_routes(router, recording("openai_batch_completed"))
    outcome = openai_run_batch(openai_client, openai_batch_jsonl(TICKETS), sleep=lambda _: None)
    assert outcome.succeeded == {"ticket-0001": "billing", "ticket-0002": "outage"}
    assert outcome.errored == {"ticket-0003": "Invalid 'input': empty string."}


def test_openai_batch_failure_status_raises(router, openai_client):
    failed = recording("openai_batch_completed")
    failed.update(status="failed", output_file_id=None, error_file_id=None)
    _openai_batch_routes(router, failed)
    with pytest.raises(RuntimeError, match="ended as failed"):
        openai_run_batch(openai_client, openai_batch_jsonl(TICKETS), sleep=lambda _: None)


def test_backoff_schedule_doubles_and_caps():
    assert sdk_backoff_schedule(6) == [0.5, 1.0, 2.0, 4.0, 8.0, 8.0]


def test_sdk_backs_off_exponentially_without_a_retry_header(router, anthropic_client, sleeps):
    route = router.post(f"{ANTHROPIC_BASE_URL}/v1/messages")
    route.side_effect = [respx.MockResponse(529, json=recording("anthropic_error_overloaded"))] * 2 + [
        respx.MockResponse(200, json=recording("anthropic_message_text"))
    ]
    _ask(anthropic_client)
    assert sleeps == sdk_backoff_schedule(2)
    assert [c.request.headers["x-stainless-retry-count"] for c in route.calls] == ["0", "1", "2"]


def test_sdk_honours_retry_after_ms(router, anthropic_client, sleeps):
    route = router.post(f"{ANTHROPIC_BASE_URL}/v1/messages")
    route.side_effect = [
        respx.MockResponse(429, json=recording("anthropic_error_rate_limit"), headers={"retry-after-ms": "1500"}),
        respx.MockResponse(200, json=recording("anthropic_message_text")),
    ]
    _ask(anthropic_client)
    assert sleeps == [1.5]


def test_rate_limit_error_exposes_request_id_and_retry_after(router, anthropic_client, sleeps):
    router.post(f"{ANTHROPIC_BASE_URL}/v1/messages").respond(
        429, json=recording("anthropic_error_rate_limit"), headers={"retry-after": "20", "request-id": "req_abc"}
    )
    with pytest.raises(anthropic.RateLimitError) as caught:
        _ask(anthropic_client.with_options(max_retries=0))
    assert caught.value.request_id == "req_abc" and caught.value.response.headers["retry-after"] == "20"
    assert classify_error(caught.value) == "slow-down" and sleeps == []


def test_bad_request_is_never_retried(router, anthropic_client, sleeps):
    route = router.post(f"{ANTHROPIC_BASE_URL}/v1/messages").respond(400, json=recording("anthropic_error_invalid_request"))
    with pytest.raises(anthropic.BadRequestError) as caught:
        _ask(anthropic_client)
    assert route.call_count == 1 and sleeps == []
    assert classify_error(caught.value) == "fix-request"


def test_timeouts_are_retried_then_raised_as_api_timeout_error(router, anthropic_client, sleeps):
    route = router.post(f"{ANTHROPIC_BASE_URL}/v1/messages").mock(side_effect=httpx.ReadTimeout("slow"))
    client = with_retry_policy(anthropic_client, max_retries=1, total_seconds=2.0)
    with pytest.raises(anthropic.APITimeoutError) as caught:
        _ask(client)
    assert route.call_count == 2 and sleeps == [0.5]
    assert classify_error(caught.value) == "timeout"
    assert route.calls.last.request.headers["x-stainless-read-timeout"] == "2.0"


def test_openai_on_retry_observer_sees_planned_delays(router, sleeps):
    from fakes import offline_openai

    events = []
    client = offline_openai(router, max_retries=2, on_retry=events.append)
    router.post(f"{OPENAI_BASE_URL}/responses").side_effect = [
        respx.MockResponse(500, json={"error": {"message": "boom", "type": "server_error", "param": None, "code": None}}),
        respx.MockResponse(200, json=recording("openai_response_text")),
    ]
    client.responses.create(model=OPENAI_MODEL, input="hi", store=False)
    assert [(e.attempt, e.status_code, e.planned_delay, e.delay_source) for e in events] == [(1, 500, 0.5, "backoff")]


@pytest.mark.parametrize(
    ("error", "expected"),
    [
        (ValueError("x"), "bug"),
        (openai.APIConnectionError(request=__import__("httpx2").Request("GET", "https://x")), "network"),
    ],
)
def test_classify_error_fallbacks(error, expected):
    assert classify_error(error) == expected
