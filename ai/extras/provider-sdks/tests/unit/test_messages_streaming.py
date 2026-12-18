"""Unit tests for lesson 01 (messages and streaming).

Author: Animesh Kumar Dubey
"""

import json

import anthropic
import pytest

from fakes import ANTHROPIC_BASE_URL, OPENAI_BASE_URL, recording, sse
from messages_streaming import anthropic_ask, anthropic_stream, openai_ask, openai_stream
from provider_models import ANTHROPIC_MODEL, OPENAI_MODEL

pytestmark = pytest.mark.unit
SSE = {"content-type": "text/event-stream"}


def test_anthropic_ask_sends_system_and_reads_text_blocks(router, anthropic_client):
    route = router.post(f"{ANTHROPIC_BASE_URL}/v1/messages").respond(200, json=recording("anthropic_message_text"))
    reply = anthropic_ask(anthropic_client, "What is MVCC?", system="One sentence.")
    body = json.loads(route.calls.last.request.content)
    assert body == {
        "model": ANTHROPIC_MODEL,
        "max_tokens": 1024,
        "system": "One sentence.",
        "messages": [{"role": "user", "content": "What is MVCC?"}],
    }
    assert "temperature" not in body  # rejected by API version 2026-10-21
    assert reply.text.startswith("MVCC lets readers")
    assert (reply.stop_reason, reply.input_tokens, reply.output_tokens) == ("end_turn", 42, 27)


def test_anthropic_requests_carry_version_and_auth_headers(router, anthropic_client):
    route = router.post(f"{ANTHROPIC_BASE_URL}/v1/messages").respond(200, json=recording("anthropic_message_text"))
    anthropic_ask(anthropic_client, "q", system="s")
    headers = route.calls.last.request.headers
    assert headers["anthropic-version"] == "2026-10-21"
    assert headers["authorization"] == "Bearer dummy-key-offline-only"
    assert headers["x-stainless-retry-count"] == "0"


def test_anthropic_stream_yields_raw_and_derived_events(router, anthropic_client):
    route = router.post(f"{ANTHROPIC_BASE_URL}/v1/messages")
    route.respond(200, content=sse(recording("anthropic_stream_text")), headers=SSE)
    trace = anthropic_stream(anthropic_client, "What is a WAL?")
    assert json.loads(route.calls.last.request.content)["stream"] is True
    assert "ping" not in trace.event_types  # the SDK drops keep-alive pings
    assert trace.event_types.count("text") == 3
    assert trace.deltas == ["WAL writes", " changes to a log", " before the data pages."]
    assert trace.reply.text == "".join(trace.deltas)
    assert trace.reply.stop_reason == "end_turn"


def test_anthropic_stream_error_event_raises_after_partial_text(router, anthropic_client):
    router.post(f"{ANTHROPIC_BASE_URL}/v1/messages").respond(
        200, content=sse(recording("anthropic_stream_overloaded")), headers=SSE
    )
    with pytest.raises(anthropic.APIStatusError) as caught:
        anthropic_stream(anthropic_client, "q")
    assert caught.value.body["error"]["type"] == "overloaded_error"


def test_openai_ask_uses_responses_api_without_storing(router, openai_client):
    route = router.post(f"{OPENAI_BASE_URL}/responses").respond(200, json=recording("openai_response_text"))
    reply = openai_ask(openai_client, "What is MVCC?", instructions="One sentence.")
    assert json.loads(route.calls.last.request.content) == {
        "model": OPENAI_MODEL,
        "instructions": "One sentence.",
        "input": "What is MVCC?",
        "store": False,
    }
    assert reply.text.startswith("MVCC keeps old row versions")
    assert (reply.stop_reason, reply.input_tokens, reply.output_tokens) == ("completed", 38, 21)


def test_openai_stream_collects_deltas_and_final_usage(router, openai_client):
    router.post(f"{OPENAI_BASE_URL}/responses").respond(200, content=sse(recording("openai_stream_text")), headers=SSE)
    trace = openai_stream(openai_client, "What is a WAL?")
    assert trace.event_types[0] == "response.created" and trace.event_types[-1] == "response.completed"
    assert trace.deltas == ["WAL writes", " changes to a log", " before the data pages."]
    assert (trace.reply.input_tokens, trace.reply.output_tokens) == (29, 12)


def test_openai_stream_without_completed_event_is_an_error(router, openai_client):
    truncated = [e for e in recording("openai_stream_text") if e["type"] != "response.completed"]
    router.post(f"{OPENAI_BASE_URL}/responses").respond(200, content=sse(truncated), headers=SSE)
    with pytest.raises(RuntimeError, match="before response.completed"):
        openai_stream(openai_client, "q")
