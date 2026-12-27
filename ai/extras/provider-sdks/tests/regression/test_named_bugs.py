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

import batches_retries
import messages_streaming
import prompt_caching
import tool_use
from fakes import ANTHROPIC_BASE_URL, DUMMY_API_KEY, OPENAI_BASE_URL, recording, recording_jsonl, sse
from provider_models import ANTHROPIC_MODEL, OPENAI_MODEL
from tests.conftest import NetworkBlocked

pytestmark = pytest.mark.regression
SSE = {"content-type": "text/event-stream"}
TICKETS = {"ticket-0001": "I was charged twice.", "ticket-0002": "The API is down.", "ticket-0003": ""}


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


def test_batch_line_that_stopped_early_was_counted_as_a_result(router, anthropic_client, openai_client):
    """``succeeded`` (Anthropic) and ``status_code: 200`` (OpenAI) only say that the request ran.
    A reply cut off at the token limit, or refused, was stored as an empty classification."""
    lines = [json.loads(x) for x in recording_jsonl("anthropic_batch_results").splitlines()]
    message = next(x for x in lines if x["custom_id"] == "ticket-0001")["result"]["message"]
    message.update(stop_reason="max_tokens", content=[{"type": "thinking", "thinking": "", "signature": "s"}])
    batch = recording("anthropic_batch_ended")
    router.post(f"{ANTHROPIC_BASE_URL}/v1/messages/batches").respond(200, json=batch)
    router.get(f"{ANTHROPIC_BASE_URL}/v1/messages/batches/{batch['id']}").respond(200, json=batch)
    router.get(f"{ANTHROPIC_BASE_URL}/v1/messages/batches/{batch['id']}/results").respond(
        200, content="\n".join(json.dumps(x) for x in lines).encode())
    outcome = batches_retries.anthropic_run_batch(anthropic_client, batches_retries.anthropic_batch_requests({"ticket-0001": "x"}))
    assert outcome.succeeded == {"ticket-0002": "outage"}
    assert outcome.errored["ticket-0001"] == "stopped early: max_tokens"

    lines = [json.loads(x) for x in recording_jsonl("openai_batch_output").splitlines()]
    body = next(x for x in lines if x["custom_id"] == "ticket-0001")["response"]["body"]
    body.update(status="incomplete", incomplete_details={"reason": "max_output_tokens"}, output=[])
    _openai_batch(router, recording("openai_batch_completed"), "\n".join(json.dumps(x) for x in lines).encode())
    outcome = batches_retries.openai_run_batch(openai_client, batches_retries.openai_batch_jsonl(TICKETS))
    assert outcome.succeeded == {"ticket-0002": "outage"}
    assert outcome.errored["ticket-0001"] == "stopped early: max_output_tokens"


def _openai_batch(router, final, output=None):
    router.post(f"{OPENAI_BASE_URL}/files").respond(200, json=recording("openai_file_uploaded"))
    router.post(f"{OPENAI_BASE_URL}/batches").respond(200, json=final)
    router.get(f"{OPENAI_BASE_URL}/files/{recording('openai_batch_completed')['output_file_id']}/content").respond(
        200, content=output or recording_jsonl("openai_batch_output"))
    router.get(f"{OPENAI_BASE_URL}/files/{recording('openai_batch_completed')['error_file_id']}/content").respond(
        200, content=recording_jsonl("openai_batch_errors"))


@pytest.mark.parametrize("status", ["expired", "cancelled"])
def test_openai_batch_that_ran_out_of_time_threw_away_paid_results(router, openai_client, status):
    """An expired or cancelled batch keeps (and bills) the requests that finished. Raising on
    every status but ``completed`` discarded them."""
    final = recording("openai_batch_completed") | {"status": status}
    _openai_batch(router, final)
    outcome = batches_retries.openai_run_batch(openai_client, batches_retries.openai_batch_jsonl(TICKETS))
    assert outcome.succeeded == {"ticket-0001": "billing", "ticket-0002": "outage"} and set(outcome.errored) == {"ticket-0003"}


def test_unicode_line_separator_in_an_answer_broke_the_whole_batch(router, openai_client):
    """JSON allows a raw U+2028 inside a string, and ``str.splitlines()`` splits there. One such
    answer raised JSONDecodeError and no result of the batch was returned."""
    lines = [json.loads(x) for x in recording_jsonl("openai_batch_output").splitlines()]
    body = next(x for x in lines if x["custom_id"] == "ticket-0001")["response"]["body"]
    next(i for i in body["output"] if i["type"] == "message")["content"][0]["text"] = "bill\u2028ing"
    output = "\n".join(json.dumps(x, ensure_ascii=False) for x in lines).encode()
    _openai_batch(router, recording("openai_batch_completed"), output)
    outcome = batches_retries.openai_run_batch(openai_client, batches_retries.openai_batch_jsonl(TICKETS))
    assert outcome.succeeded == {"ticket-0001": "bill\u2028ing", "ticket-0002": "outage"}


def test_openai_request_without_a_line_in_either_file_is_reported(router, openai_client):
    """A cancelled batch can end with no files at all; its tickets must not just disappear."""
    final = recording("openai_batch_completed") | {"status": "cancelled", "output_file_id": None, "error_file_id": None}
    _openai_batch(router, final)
    outcome = batches_retries.openai_run_batch(openai_client, batches_retries.openai_batch_jsonl(TICKETS))
    assert outcome.errored == dict.fromkeys(TICKETS, "no result: batch cancelled")


def test_batch_requests_leave_room_for_thinking():
    """Both models think before they answer and that counts toward the limit, so 16 tokens
    for a one-word answer could end before the word."""
    ours = batches_retries.anthropic_batch_requests({"t": "x"})[0]["params"]["max_tokens"]
    theirs = json.loads(batches_retries.openai_batch_jsonl({"t": "x"}))["body"]["max_output_tokens"]
    assert min(ours, theirs) >= 1024


def test_custom_id_with_a_trailing_newline_passed_the_check():
    """In Python ``$`` also matches before a final newline; ``fullmatch`` does not."""
    with pytest.raises(ValueError, match="invalid custom_id"):
        batches_retries.anthropic_batch_requests({"ticket-1\n": "x"})


def test_reordered_schema_keys_looked_like_the_same_cache_prefix():
    """The cache compares bytes. The fingerprint sorted the keys first, so it could not see the
    unstable key order that it was written to catch."""
    def request(schema):
        return prompt_caching.anthropic_cached_request("DOC", "Q") | {"tools": [{"name": "t", "input_schema": schema}]}

    a = request({"type": "object", "additionalProperties": False})
    b = request({"additionalProperties": False, "type": "object"})
    assert prompt_caching.cacheable_prefix_fingerprint(a, "anthropic") != prompt_caching.cacheable_prefix_fingerprint(b, "anthropic")


def test_reasoning_items_go_back_with_their_encrypted_content(router, openai_client):
    """With ``store=False`` nothing is kept on the server. The API puts ``encrypted_content`` in every
    reasoning item by default; a loop that echoes only the function calls loses the reasoning."""
    reasoning = {"type": "reasoning", "id": "rs_1", "summary": [], "encrypted_content": "gAAAA-opaque"}
    first = recording("openai_tool_call_turn1")
    first["output"].insert(0, reasoning)
    route = router.post(f"{OPENAI_BASE_URL}/responses")
    route.side_effect = [respx.MockResponse(200, json=r) for r in (first, recording("openai_tool_call_turn2"))]
    tool_use.openai_tool_loop(openai_client, "q", [tool_use.WEATHER_TOOL])
    echoed = json.loads(route.calls[1].request.content)["input"][1]
    assert {k: echoed[k] for k in reasoning} == reasoning


@pytest.mark.parametrize(("seconds", "anthropic_waits", "openai_calls"), [("120", [120.0], 2), ("121", [121.0], 1)])
def test_long_retry_after_is_treated_differently_by_the_two_sdks(
    router, anthropic_client, openai_client, sleeps, seconds, anthropic_waits, openai_calls
):
    """anthropic 2.22 sleeps as long as the server says; openai 3.73 gives up above 120 s."""
    limited = {"headers": {"retry-after": seconds}, "json": recording("anthropic_error_rate_limit")}
    router.post(f"{ANTHROPIC_BASE_URL}/v1/messages").respond(429, **limited)
    with pytest.raises(anthropic.RateLimitError):
        anthropic_client.with_options(max_retries=1).messages.create(
            model=ANTHROPIC_MODEL, max_tokens=8, messages=[{"role": "user", "content": "x"}])
    assert sleeps == anthropic_waits
    route = router.post(f"{OPENAI_BASE_URL}/responses").respond(429, **limited)
    with pytest.raises(openai.RateLimitError):
        openai_client.with_options(max_retries=1).responses.create(model=OPENAI_MODEL, input="x")
    assert route.call_count == openai_calls
