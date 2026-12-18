"""Named regressions: each test pins one behaviour that has bitten (or would bite)
real integrations. The test name says what went wrong.

Author: Animesh Kumar Dubey
"""

import json
import typing

import anthropic
import httpx2
import openai
import pydantic
import pytest
import respx

import messages_streaming
import prompt_caching
from fakes import ANTHROPIC_BASE_URL, DUMMY_API_KEY, OPENAI_BASE_URL, recording, recording_jsonl, sse
from provider_models import ANTHROPIC_MODEL, OPENAI_MODEL
from tests.conftest import NetworkBlocked

pytestmark = pytest.mark.regression
SSE = {"content-type": "text/event-stream"}


def test_respx_mock_alone_does_not_intercept_the_httpx2_based_sdks():
    """anthropic 2.x / openai 3.x use httpx2. ``respx.mock`` patches httpx only, so the
    request bypasses respx and heads for the network (stopped here by the socket
    guard). The fix is the RespxBridge transport used everywhere else."""
    client = anthropic.Anthropic(api_key=DUMMY_API_KEY, base_url=ANTHROPIC_BASE_URL, max_retries=0,
                                 http_client=httpx2.Client(trust_env=False))
    with respx.mock(assert_all_called=False) as mocked:
        route = mocked.post(f"{ANTHROPIC_BASE_URL}/v1/messages").respond(200, json=recording("anthropic_message_text"))
        with pytest.raises((NetworkBlocked, anthropic.APIConnectionError)):
            client.messages.create(model=ANTHROPIC_MODEL, max_tokens=8, messages=[{"role": "user", "content": "x"}])
        assert route.call_count == 0


def test_mid_stream_overloaded_error_is_not_retried_and_has_status_200(router, anthropic_client, sleeps):
    """Once a stream has started, an ``error`` event raises a plain APIStatusError
    carrying the HTTP status of the stream (200), not OverloadedError, and the SDK
    does not retry: the caller has already seen partial text and must decide."""
    route = router.post(f"{ANTHROPIC_BASE_URL}/v1/messages").respond(
        200, content=sse(recording("anthropic_stream_overloaded")), headers=SSE
    )
    with pytest.raises(anthropic.APIStatusError) as caught:
        messages_streaming.anthropic_stream(anthropic_client, "q")
    assert type(caught.value) is anthropic.APIStatusError and caught.value.status_code == 200
    assert route.call_count == 1 and sleeps == []


def test_stream_usage_takes_the_cumulative_message_delta_count(router, anthropic_client):
    """message_start reports output_tokens=1; message_delta reports the running total
    (12). Adding them double counts: the final usage must be 12."""
    router.post(f"{ANTHROPIC_BASE_URL}/v1/messages").respond(200, content=sse(recording("anthropic_stream_text")), headers=SSE)
    assert messages_streaming.anthropic_stream(anthropic_client, "q").reply.output_tokens == 12


def test_openai_cached_tokens_are_inside_input_tokens_not_extra():
    usage = openai.types.responses.ResponseUsage.model_validate(recording("openai_cache_warm")["usage"])
    report = prompt_caching.openai_cache_report(usage)
    assert report.total_input == usage.input_tokens  # not input_tokens + cached_tokens


def test_timestamp_in_the_system_prompt_busts_the_cache_prefix():
    """A 'Today is ...' line in the cached system prompt changes the prefix every
    call, so every request pays for a cache write and none reads."""
    def with_clock(now: str) -> dict:
        request = prompt_caching.anthropic_cached_request("DOC", "Q")
        request["system"].insert(0, {"type": "text", "text": f"Today is {now}."})
        return request

    a = prompt_caching.cacheable_prefix_fingerprint(with_clock("2026-12-18T10:00:00Z"), "anthropic")
    b = prompt_caching.cacheable_prefix_fingerprint(with_clock("2026-12-18T10:00:01Z"), "anthropic")
    assert a != b


def test_x_should_retry_false_beats_a_retryable_status(router, anthropic_client, sleeps):
    route = router.post(f"{ANTHROPIC_BASE_URL}/v1/messages").respond(
        429, json=recording("anthropic_error_rate_limit"), headers={"x-should-retry": "false"}
    )
    with pytest.raises(anthropic.RateLimitError):
        anthropic_client.messages.create(model=ANTHROPIC_MODEL, max_tokens=8, messages=[{"role": "user", "content": "x"}])
    assert route.call_count == 1 and sleeps == []


def test_batch_results_are_matched_by_custom_id_not_position():
    lines = [json.loads(x) for x in recording_jsonl("anthropic_batch_results").splitlines()]
    assert [line["custom_id"] for line in lines] != sorted(line["custom_id"] for line in lines)


def test_lesson_model_ids_are_listed_in_the_sdk_literals():
    anthropic_ids = typing.get_args(typing.get_args(anthropic.types.ModelParam)[0])
    openai_ids = typing.get_args(openai.types.shared.ChatModel)
    assert ANTHROPIC_MODEL in anthropic_ids and OPENAI_MODEL in openai_ids


def test_recordings_validate_against_the_sdk_response_models():
    from anthropic.types import Message, RawMessageStreamEvent
    from anthropic.types.messages import MessageBatch, MessageBatchIndividualResponse
    from openai.types import Batch, FileObject
    from openai.types.responses import Response, ResponseStreamEvent

    def check(model, data):
        pydantic.TypeAdapter(model).validate_python(data)

    for name in ("anthropic_message_text", "anthropic_tool_use_turn1", "anthropic_tool_use_turn2",
                 "anthropic_cache_write", "anthropic_cache_read"):
        check(Message, recording(name))
    for name in ("anthropic_stream_text", "anthropic_stream_overloaded"):
        for event in recording(name):
            if event["type"] not in ("ping", "error"):  # the SDK handles these two before parsing
                check(RawMessageStreamEvent, event)
    for name in ("anthropic_batch_in_progress", "anthropic_batch_ended"):
        check(MessageBatch, recording(name))
    for line in recording_jsonl("anthropic_batch_results").splitlines():
        check(MessageBatchIndividualResponse, json.loads(line))
    for name in ("openai_response_text", "openai_tool_call_turn1", "openai_tool_call_turn2",
                 "openai_cache_cold", "openai_cache_warm"):
        check(Response, recording(name))
    for event in recording("openai_stream_text"):
        check(ResponseStreamEvent, event)
    for name in ("openai_batch_validating", "openai_batch_completed"):
        check(Batch, recording(name))
    check(FileObject, recording("openai_file_uploaded"))
