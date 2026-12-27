"""Lesson 04: batch APIs, and what the SDKs do when a request fails.

Author: Animesh Kumar Dubey

Batches trade latency for price and throughput: you submit many requests, poll, and
read results later (within 24 hours). Two shapes:

* Anthropic Message Batches: ``messages.batches.create(requests=[{custom_id, params}])``,
  poll ``processing_status`` until ``"ended"``, then stream ``batches.results(id)``
  (JSONL). Results come back in ANY order: key them by ``custom_id``.
* OpenAI Batch API: upload a JSONL file (``purpose="batch"``), ``batches.create``
  with the endpoint, poll ``status``, download ``output_file_id`` and, separately,
  ``error_file_id``. Failed lines are in the error file, not the output file.

Retries: both SDKs retry 408, 409, 429, 5xx and connection errors (default 2
retries), honour ``retry-after-ms`` / ``retry-after`` (OpenAI only up to 120 s; above
that it raises at once), and otherwise back off exponentially from 0.5 s, capped at 8 s, minus up to 25% jitter. The server can
force the decision with ``x-should-retry``. Anything else (400, 401, 403, 404, 422)
raises at once: retrying a bad request only spends rate limit.
"""

from __future__ import annotations

import json
import re
import time
from collections.abc import Callable
from dataclasses import dataclass, field
from typing import Any

import anthropic
import httpx2
import openai

from provider_models import ANTHROPIC_MODEL, OPENAI_MODEL

CLASSIFY = "Classify the support ticket as one word: billing, outage or other."
CUSTOM_ID = re.compile(r"^[a-zA-Z0-9_-]{1,64}$")  # the documented custom_id alphabet and length
RUNNING_OPENAI_STATES = {"validating", "in_progress", "finalizing", "cancelling"}
# Both models think before they answer, and thinking counts toward this limit. A limit sized
# for the one-word answer can be used up before the word is written.
MAX_OUTPUT_TOKENS = 1024


@dataclass
class BatchOutcome:
    batch_id: str
    succeeded: dict[str, str] = field(default_factory=dict)
    errored: dict[str, str] = field(default_factory=dict)
    polls: int = 0


def _check_ids(ids: list[str]) -> None:
    bad = [i for i in ids if not CUSTOM_ID.fullmatch(i)]  # fullmatch: "$" alone accepts "id\n"
    if bad:
        raise ValueError(f"invalid custom_id values: {bad}")
    if len(set(ids)) != len(ids):
        raise ValueError("custom_id values must be unique within a batch")


# ---------------------------------------------------------------- Anthropic batches


def anthropic_batch_requests(tickets: dict[str, str]) -> list[dict[str, Any]]:
    """One request per ticket. ``params`` is exactly a ``messages.create`` body."""
    _check_ids(list(tickets))
    return [
        {
            "custom_id": ticket_id,
            "params": {
                "model": ANTHROPIC_MODEL,
                "max_tokens": MAX_OUTPUT_TOKENS,
                "system": CLASSIFY,
                "messages": [{"role": "user", "content": text}],
            },
        }
        for ticket_id, text in tickets.items()
    ]


def anthropic_run_batch(
    client: anthropic.Anthropic,
    requests: list[dict[str, Any]],
    *,
    sleep: Callable[[float], None] = time.sleep,
    poll_seconds: float = 60.0,
    max_polls: int = 1440,
) -> BatchOutcome:
    batch = client.messages.batches.create(requests=requests)
    outcome = BatchOutcome(batch.id)
    while batch.processing_status != "ended":
        if outcome.polls >= max_polls:
            raise TimeoutError(f"batch {batch.id} still {batch.processing_status} after {max_polls} polls")
        sleep(poll_seconds)
        outcome.polls += 1
        batch = client.messages.batches.retrieve(batch.id)
    for line in client.messages.batches.results(batch.id):
        result = line.result
        if result.type == "succeeded" and result.message.stop_reason not in ("end_turn", "stop_sequence"):
            # "succeeded" means the request ran. max_tokens or refusal is not an answer.
            outcome.errored[line.custom_id] = f"stopped early: {result.message.stop_reason}"
        elif result.type == "succeeded":
            outcome.succeeded[line.custom_id] = "".join(
                b.text for b in result.message.content if b.type == "text"
            )
        elif result.type == "errored":
            outcome.errored[line.custom_id] = result.error.error.message
        else:  # canceled / expired: nothing ran, resubmit those ids if they matter
            outcome.errored[line.custom_id] = result.type
    return outcome


# ---------------------------------------------------------------- OpenAI batches


def openai_batch_jsonl(tickets: dict[str, str]) -> bytes:
    """One JSON object per line: custom_id, method, url, and the body for that url."""
    _check_ids(list(tickets))
    lines = [
        {
            "custom_id": ticket_id,
            "method": "POST",
            "url": "/v1/responses",
            "body": {"model": OPENAI_MODEL, "instructions": CLASSIFY, "input": text, "max_output_tokens": MAX_OUTPUT_TOKENS},
        }
        for ticket_id, text in tickets.items()
    ]
    return "".join(json.dumps(line, sort_keys=True) + "\n" for line in lines).encode()


def _output_text(body: dict[str, Any]) -> str:
    return "".join(
        part["text"]
        for item in body.get("output", [])
        if item.get("type") == "message"
        for part in item.get("content", [])
        if part.get("type") == "output_text"
    )


def openai_run_batch(
    client: openai.OpenAI,
    jsonl: bytes,
    *,
    sleep: Callable[[float], None] = time.sleep,
    poll_seconds: float = 60.0,
    max_polls: int = 1440,
) -> BatchOutcome:
    uploaded = client.files.create(file=("batch.jsonl", jsonl, "application/jsonl"), purpose="batch")
    batch = client.batches.create(
        input_file_id=uploaded.id,
        endpoint="/v1/responses",
        completion_window="24h",
        metadata={"job": "ticket-triage"},
    )
    outcome = BatchOutcome(batch.id)
    while batch.status in RUNNING_OPENAI_STATES:
        if outcome.polls >= max_polls:
            raise TimeoutError(f"batch {batch.id} still {batch.status} after {max_polls} polls")
        sleep(poll_seconds)
        outcome.polls += 1
        batch = client.batches.retrieve(batch.id)
    if batch.status == "failed":  # the input file was rejected: nothing ran
        raise RuntimeError(f"batch {batch.id} ended as {batch.status}")
    # An expired or cancelled batch still has (and bills) the requests that finished.
    for file_id in (batch.output_file_id, batch.error_file_id):
        if not file_id:
            continue
        # Bytes, not text: str.splitlines() also splits at U+2028, which JSON allows inside a string.
        for raw in client.files.content(file_id).content.splitlines():
            line = json.loads(raw)
            response = line.get("response") or {}
            body = response.get("body") or {}
            if response.get("status_code") == 200 and body.get("status") == "completed":
                outcome.succeeded[line["custom_id"]] = _output_text(body)
            elif response.get("status_code") == 200:
                reason = (body.get("incomplete_details") or {}).get("reason") or body.get("status")
                outcome.errored[line["custom_id"]] = f"stopped early: {reason}"
            else:
                error = body.get("error") or line.get("error") or {}
                outcome.errored[line["custom_id"]] = error.get("message", "unknown error")
    for raw in jsonl.splitlines():
        ticket_id = json.loads(raw)["custom_id"]
        if ticket_id not in outcome.succeeded and ticket_id not in outcome.errored:
            outcome.errored[ticket_id] = f"no result: batch {batch.status}"
    return outcome


# ---------------------------------------------------------------- retries and errors


def sdk_backoff_schedule(max_retries: int, *, initial: float = 0.5, cap: float = 8.0) -> list[float]:
    """The delays both SDKs use when the server sends no retry-after header, before
    jitter (jitter only shortens a delay, by up to 25%)."""
    return [min(initial * 2.0**attempt, cap) for attempt in range(max_retries)]


def with_retry_policy(client: anthropic.Anthropic, *, max_retries: int, total_seconds: float) -> anthropic.Anthropic:
    """A copy of the client with its own retry budget and timeouts. ``with_options``
    shares the connection pool, so it is cheap to call per use case."""
    return client.with_options(
        max_retries=max_retries,
        # connect fails fast; read is the long one (a non-streaming request waits for
        # the whole answer). Worst case wall time is about timeout * (retries + 1).
        timeout=httpx2.Timeout(total_seconds, connect=5.0),
    )


def classify_error(error: Exception) -> str:
    """Map SDK exceptions to what the caller should do. Order matters: specific
    classes first (OverloadedError is an InternalServerError, APITimeoutError is an
    APIConnectionError)."""
    if isinstance(error, (anthropic.RateLimitError, openai.RateLimitError)):
        return "slow-down"
    if isinstance(error, anthropic.OverloadedError):
        return "retry-later"
    if isinstance(error, (anthropic.InternalServerError, openai.InternalServerError)):
        return "retry-later"
    if isinstance(error, (anthropic.APITimeoutError, openai.APITimeoutError)):
        return "timeout"
    if isinstance(error, (anthropic.APIConnectionError, openai.APIConnectionError)):
        return "network"
    if isinstance(error, (anthropic.AuthenticationError, openai.AuthenticationError,
                          anthropic.PermissionDeniedError, openai.PermissionDeniedError)):
        return "credentials"
    if isinstance(error, (anthropic.BadRequestError, openai.BadRequestError)):
        return "fix-request"
    if isinstance(error, (anthropic.APIStatusError, openai.APIStatusError)):
        return f"http-{error.status_code}"
    return "bug"


# ---------------------------------------------------------------- demo


def main() -> None:
    import respx

    from fakes import ANTHROPIC_BASE_URL, OPENAI_BASE_URL, offline_anthropic, offline_openai, recording, recording_jsonl

    tickets = {"ticket-0001": "I was charged twice.", "ticket-0002": "The API is down.", "ticket-0003": ""}
    router = respx.Router(assert_all_called=False)
    batch_id = "msgbatch_01HkcTjaV5uDC8jWR4ZsDV8d"
    router.post(f"{ANTHROPIC_BASE_URL}/v1/messages/batches").respond(200, json=recording("anthropic_batch_in_progress"))
    router.get(f"{ANTHROPIC_BASE_URL}/v1/messages/batches/{batch_id}").side_effect = [
        respx.MockResponse(200, json=recording("anthropic_batch_in_progress")),
        respx.MockResponse(200, json=recording("anthropic_batch_ended")),
        respx.MockResponse(200, json=recording("anthropic_batch_ended")),  # results() retrieves once more
    ]
    router.get(f"{ANTHROPIC_BASE_URL}/v1/messages/batches/{batch_id}/results").respond(
        200, content=recording_jsonl("anthropic_batch_results")
    )
    outcome = anthropic_run_batch(offline_anthropic(router), anthropic_batch_requests(tickets), sleep=lambda _: None)
    print("anthropic batch:", outcome)

    router.post(f"{OPENAI_BASE_URL}/files").respond(200, json=recording("openai_file_uploaded"))
    router.post(f"{OPENAI_BASE_URL}/batches").respond(200, json=recording("openai_batch_validating"))
    router.get(f"{OPENAI_BASE_URL}/batches/batch_6750a0b1c2d3e4f5").respond(200, json=recording("openai_batch_completed"))
    router.get(f"{OPENAI_BASE_URL}/files/file-9Zr4output000000000001/content").respond(200, content=recording_jsonl("openai_batch_output"))
    router.get(f"{OPENAI_BASE_URL}/files/file-9Zr4errors000000000001/content").respond(200, content=recording_jsonl("openai_batch_errors"))
    outcome = openai_run_batch(offline_openai(router), openai_batch_jsonl(tickets), sleep=lambda _: None)
    print("openai batch   :", outcome)

    # Retries: two 429s with retry-after-ms, then success. The OpenAI SDK reports each
    # planned wait to an on_retry observer; the delay comes from the header.
    retry_router = respx.Router()
    route = retry_router.post(f"{OPENAI_BASE_URL}/responses")
    limited = {"retry-after-ms": "5"}
    route.side_effect = [
        respx.MockResponse(429, json=recording("openai_error_rate_limit"), headers=limited),
        respx.MockResponse(429, json=recording("openai_error_rate_limit"), headers=limited),
        respx.MockResponse(200, json=recording("openai_response_text")),
    ]
    events: list[Any] = []
    client = offline_openai(retry_router, max_retries=2, on_retry=events.append)
    client.responses.create(model=OPENAI_MODEL, input="ping", store=False)
    print("openai retries :", [(e.attempt, e.status_code, e.planned_delay, e.delay_source) for e in events])
    print("backoff (no header), 4 retries:", sdk_backoff_schedule(4))


if __name__ == "__main__":
    main()
