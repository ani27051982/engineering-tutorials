"""Golden JSON: the exact request bodies each lesson sends and the outputs it
derives. A change in an SDK's serialisation or in a lesson's request builder shows
up as a reviewable diff (GOLDEN_UPDATE=1 rewrites the files).

Author: Animesh Kumar Dubey
"""

import json
from dataclasses import asdict

import pytest
import respx

import batches_retries
import messages_streaming
import prompt_caching
import tool_use
from fakes import ANTHROPIC_BASE_URL, OPENAI_BASE_URL, recording, recording_jsonl, sse
from tests.support.golden import assert_golden

pytestmark = pytest.mark.regression
SSE = {"content-type": "text/event-stream"}


def _bodies(route) -> list:
    return [json.loads(call.request.content) for call in route.calls]


def test_golden_messages_and_streaming(router, anthropic_client, openai_client):
    a = router.post(f"{ANTHROPIC_BASE_URL}/v1/messages")
    o = router.post(f"{OPENAI_BASE_URL}/responses")
    a.side_effect = [
        respx.MockResponse(200, json=recording("anthropic_message_text")),
        respx.MockResponse(200, content=sse(recording("anthropic_stream_text")), headers=SSE),
    ]
    o.side_effect = [
        respx.MockResponse(200, json=recording("openai_response_text")),
        respx.MockResponse(200, content=sse(recording("openai_stream_text")), headers=SSE),
    ]
    outputs = {
        "anthropic_ask": asdict(messages_streaming.anthropic_ask(anthropic_client, "What is MVCC?", system="One sentence.")),
        "anthropic_stream": asdict(messages_streaming.anthropic_stream(anthropic_client, "What is a WAL?")),
        "openai_ask": asdict(messages_streaming.openai_ask(openai_client, "What is MVCC?", instructions="One sentence.")),
        "openai_stream": asdict(messages_streaming.openai_stream(openai_client, "What is a WAL?")),
    }
    assert_golden("01_requests", {"anthropic": _bodies(a), "openai": _bodies(o)})
    assert_golden("01_outputs", outputs)


def test_golden_tool_use_round_trips(router, anthropic_client, openai_client):
    a = router.post(f"{ANTHROPIC_BASE_URL}/v1/messages")
    a.side_effect = [respx.MockResponse(200, json=recording(f"anthropic_tool_use_turn{i}")) for i in (1, 2)]
    o = router.post(f"{OPENAI_BASE_URL}/responses")
    o.side_effect = [respx.MockResponse(200, json=recording(f"openai_tool_call_turn{i}")) for i in (1, 2)]
    question = "Weather in Paris and Atlantis?"
    outputs = {
        "anthropic": asdict(tool_use.anthropic_tool_loop(anthropic_client, question, [tool_use.WEATHER_TOOL])),
        "openai": asdict(tool_use.openai_tool_loop(openai_client, question, [tool_use.WEATHER_TOOL])),
    }
    assert_golden("02_requests", {"anthropic": _bodies(a), "openai": _bodies(o)})
    assert_golden("02_outputs", outputs)


def test_golden_prompt_caching(router, anthropic_client, openai_client):
    a = router.post(f"{ANTHROPIC_BASE_URL}/v1/messages")
    a.side_effect = [respx.MockResponse(200, json=recording(n)) for n in ("anthropic_cache_write", "anthropic_cache_read")]
    o = router.post(f"{OPENAI_BASE_URL}/responses")
    o.side_effect = [respx.MockResponse(200, json=recording(n)) for n in ("openai_cache_cold", "openai_cache_warm")]
    document = prompt_caching.contract_text(clauses=3)  # short, so the golden file stays readable
    reports = []
    for question in ("What caps liability?", "How can either party terminate?"):
        ra = prompt_caching.anthropic_cached_request(document, question)
        ro = prompt_caching.openai_cached_request(document, question, cache_key="contract-review-v1")
        report_a = prompt_caching.anthropic_cache_report(anthropic_client.messages.create(**ra).usage)
        report_o = prompt_caching.openai_cache_report(openai_client.responses.create(**ro).usage)
        reports.append({
            "anthropic": {**asdict(report_a), "hit_ratio": report_a.hit_ratio, "billed": report_a.billed_equivalent(),
                          "prefix": prompt_caching.cacheable_prefix_fingerprint(ra, "anthropic")},
            "openai": {**asdict(report_o), "hit_ratio": report_o.hit_ratio,
                       "prefix": prompt_caching.cacheable_prefix_fingerprint(ro, "openai")},
        })
    assert_golden("03_requests", {"anthropic": _bodies(a), "openai": _bodies(o)})
    assert_golden("03_outputs", reports)


def test_golden_batches(router, anthropic_client, openai_client):
    tickets = {"ticket-0001": "I was charged twice.", "ticket-0002": "The API is down.", "ticket-0003": ""}
    batch = "msgbatch_01HkcTjaV5uDC8jWR4ZsDV8d"
    create = router.post(f"{ANTHROPIC_BASE_URL}/v1/messages/batches").respond(200, json=recording("anthropic_batch_ended"))
    router.get(f"{ANTHROPIC_BASE_URL}/v1/messages/batches/{batch}").respond(200, json=recording("anthropic_batch_ended"))
    router.get(f"{ANTHROPIC_BASE_URL}/v1/messages/batches/{batch}/results").respond(
        200, content=recording_jsonl("anthropic_batch_results"))
    outcome = batches_retries.anthropic_run_batch(anthropic_client, batches_retries.anthropic_batch_requests(tickets))
    openai_lines = [json.loads(x) for x in batches_retries.openai_batch_jsonl(tickets).decode().splitlines()]
    assert_golden("04_requests", {"anthropic_create": _bodies(create), "openai_jsonl": openai_lines})
    assert_golden("04_outputs", {"anthropic": asdict(outcome), "backoff": batches_retries.sdk_backoff_schedule(6)})
