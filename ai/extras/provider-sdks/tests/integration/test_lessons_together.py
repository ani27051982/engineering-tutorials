"""Integration tests: lessons composed with each other, through the full SDK stack
(client -> retries -> httpx2 -> RespxBridge -> respx router), sync and async.

Author: Animesh Kumar Dubey
"""

import asyncio
import json

import anthropic
import httpx2
import openai
import pytest
import respx

import batches_retries
import messages_streaming
import prompt_caching
import tool_use
from fakes import ANTHROPIC_BASE_URL, DUMMY_API_KEY, OPENAI_BASE_URL, RespxBridge, recording, recording_jsonl, sse
from provider_models import ANTHROPIC_MODEL

pytestmark = pytest.mark.integration


def test_tool_loop_survives_an_overloaded_round_trip(router, anthropic_client, sleeps):
    """Lesson 02's loop inherits lesson 04's retry behaviour for free: a 529 in the
    middle of the loop is retried by the SDK, and the loop never notices."""
    route = router.post(f"{ANTHROPIC_BASE_URL}/v1/messages")
    route.side_effect = [
        respx.MockResponse(200, json=recording("anthropic_tool_use_turn1")),
        respx.MockResponse(529, json=recording("anthropic_error_overloaded")),
        respx.MockResponse(200, json=recording("anthropic_tool_use_turn2")),
    ]
    run = tool_use.anthropic_tool_loop(anthropic_client, "Weather?", [tool_use.WEATHER_TOOL])
    assert run.round_trips == 2 and route.call_count == 3 and sleeps == [0.5]
    # The retried request is byte-identical to the failed one.
    assert route.calls[1].request.content == route.calls[2].request.content


def test_cached_document_with_tools_keeps_one_stable_prefix(router, anthropic_client):
    """Lesson 03 + lesson 02: adding tools to a cached request keeps the prefix stable
    across questions, and the single system breakpoint covers the tools too."""
    route = router.post(f"{ANTHROPIC_BASE_URL}/v1/messages")
    route.side_effect = [
        respx.MockResponse(200, json=recording("anthropic_cache_write")),
        respx.MockResponse(200, json=recording("anthropic_cache_read")),
    ]
    document = prompt_caching.contract_text()
    reports, prints = [], []
    for question in ("What caps liability?", "How can either party terminate?"):
        request = prompt_caching.anthropic_cached_request(document, question)
        request["tools"] = tool_use.anthropic_tool_definitions([tool_use.WEATHER_TOOL])
        assert prompt_caching.validate_breakpoints(request) == 1
        prints.append(prompt_caching.cacheable_prefix_fingerprint(request, "anthropic"))
        reports.append(prompt_caching.anthropic_cache_report(anthropic_client.messages.create(**request).usage))
    assert prints[0] == prints[1]
    assert [r.read for r in reports] == [0, 6120] and reports[0].written == reports[1].read
    sent = [json.loads(c.request.content) for c in route.calls]
    assert sent[0]["system"] == sent[1]["system"] and sent[0]["tools"] == sent[1]["tools"]


def test_rate_limited_stream_is_retried_before_the_first_event(router, anthropic_client, sleeps):
    """A 429 on the HTTP response of a stream is retried like any request (no event
    has been seen yet); lesson 01's stream then runs normally."""
    route = router.post(f"{ANTHROPIC_BASE_URL}/v1/messages")
    route.side_effect = [
        respx.MockResponse(429, json=recording("anthropic_error_rate_limit"), headers={"retry-after": "2"}),
        respx.MockResponse(200, content=sse(recording("anthropic_stream_text")), headers={"content-type": "text/event-stream"}),
    ]
    trace = messages_streaming.anthropic_stream(anthropic_client, "q")
    assert sleeps == [2.0] and trace.reply.output_tokens == 12


def test_async_clients_stream_through_the_bridge(router):
    """The async SDK clients use ``handle_async_request`` on the same bridge."""
    router.post(f"{ANTHROPIC_BASE_URL}/v1/messages").respond(
        200, content=sse(recording("anthropic_stream_text")), headers={"content-type": "text/event-stream"}
    )
    router.post(f"{OPENAI_BASE_URL}/responses").respond(200, json=recording("openai_response_text"))

    async def run() -> tuple[str, str]:
        transport = RespxBridge(router)
        a = anthropic.AsyncAnthropic(api_key=DUMMY_API_KEY, base_url=ANTHROPIC_BASE_URL,
                                     http_client=httpx2.AsyncClient(transport=transport))
        o = openai.AsyncOpenAI(api_key=DUMMY_API_KEY, base_url=OPENAI_BASE_URL,
                               http_client=httpx2.AsyncClient(transport=transport))
        async with a.messages.stream(model=ANTHROPIC_MODEL, max_tokens=64,
                                     messages=[{"role": "user", "content": "q"}]) as stream:
            text = await stream.get_final_text()
        response = await o.responses.create(model="gpt-5.5", input="q", store=False)
        return text, response.output_text

    text, output = asyncio.run(run())
    assert text == "WAL writes changes to a log before the data pages."
    assert output.startswith("MVCC keeps")


def test_same_tickets_through_both_batch_apis_agree(router, anthropic_client, openai_client):
    tickets = {"ticket-0001": "I was charged twice.", "ticket-0002": "The API is down.", "ticket-0003": ""}
    batch = "msgbatch_01HkcTjaV5uDC8jWR4ZsDV8d"
    router.post(f"{ANTHROPIC_BASE_URL}/v1/messages/batches").respond(200, json=recording("anthropic_batch_in_progress"))
    router.get(f"{ANTHROPIC_BASE_URL}/v1/messages/batches/{batch}").respond(200, json=recording("anthropic_batch_ended"))
    router.get(f"{ANTHROPIC_BASE_URL}/v1/messages/batches/{batch}/results").respond(
        200, content=recording_jsonl("anthropic_batch_results"))
    router.post(f"{OPENAI_BASE_URL}/files").respond(200, json=recording("openai_file_uploaded"))
    router.post(f"{OPENAI_BASE_URL}/batches").respond(200, json=recording("openai_batch_completed"))
    router.get(f"{OPENAI_BASE_URL}/files/file-9Zr4output000000000001/content").respond(
        200, content=recording_jsonl("openai_batch_output"))
    router.get(f"{OPENAI_BASE_URL}/files/file-9Zr4errors000000000001/content").respond(
        200, content=recording_jsonl("openai_batch_errors"))
    a = batches_retries.anthropic_run_batch(anthropic_client, batches_retries.anthropic_batch_requests(tickets), sleep=lambda _: None)
    o = batches_retries.openai_run_batch(openai_client, batches_retries.openai_batch_jsonl(tickets), sleep=lambda _: None)
    assert a.succeeded == o.succeeded and set(a.errored) == set(o.errored) == {"ticket-0003"}
    # Anthropic's create answered in_progress (one poll); OpenAI's was already completed.
    assert (a.polls, o.polls) == (1, 0)


@pytest.mark.parametrize("module", [messages_streaming, tool_use, prompt_caching, batches_retries])
def test_every_lesson_demo_runs_offline(module, capsys):
    module.main()
    out = capsys.readouterr().out
    assert out.strip() and "Traceback" not in out
