"""Lesson 01: one request and one stream, with both official SDKs.

Author: Animesh Kumar Dubey

Every function takes an already-built client, so production code passes a real
``anthropic.Anthropic()`` / ``openai.OpenAI()`` and the tests pass clients whose
transport is a respx router (see ``fakes``). No function reads an API key.

Anthropic: ``messages.create`` for one shot, ``messages.stream`` (a helper that
accumulates the raw SSE events into a snapshot) for streaming.
OpenAI: the Responses API, ``responses.create`` and ``responses.create(stream=True)``.
"""

from __future__ import annotations

from dataclasses import dataclass, field

import anthropic
import openai

from provider_models import ANTHROPIC_MODEL, OPENAI_MODEL


@dataclass(frozen=True)
class Reply:
    """The provider-neutral bits an application usually keeps from one call."""

    provider: str
    text: str
    stop_reason: str | None
    input_tokens: int
    output_tokens: int


@dataclass
class StreamTrace:
    """What a streaming call produced: the event types in arrival order, the text
    deltas, and the final reply rebuilt from the stream."""

    event_types: list[str] = field(default_factory=list)
    deltas: list[str] = field(default_factory=list)
    reply: Reply | None = None


# ---------------------------------------------------------------- Anthropic


def anthropic_ask(client: anthropic.Anthropic, question: str, *, system: str, max_tokens: int = 1024) -> Reply:
    """One non-streaming Messages call.

    Note what is *not* sent: no ``temperature``. The 2.x SDK pins API version
    ``2026-10-21``, which rejects ``temperature`` / ``top_p`` / ``top_k`` with a 400.
    """
    message = client.messages.create(
        model=ANTHROPIC_MODEL,
        max_tokens=max_tokens,
        system=system,
        messages=[{"role": "user", "content": question}],
    )
    # content is a list of typed blocks; text is only one possible block type.
    text = "".join(block.text for block in message.content if block.type == "text")
    return Reply("anthropic", text, message.stop_reason, message.usage.input_tokens, message.usage.output_tokens)


def anthropic_stream(client: anthropic.Anthropic, question: str, *, max_tokens: int = 1024) -> StreamTrace:
    """Stream with the ``messages.stream`` helper and keep a trace of the events.

    The helper yields the raw events (``message_start``, ``content_block_delta``...)
    plus derived convenience events (``text`` carries one delta and the snapshot so
    far). ``get_final_message()`` returns the accumulated ``Message``, with
    ``stop_reason`` and the final ``output_tokens`` taken from ``message_delta``.
    """
    trace = StreamTrace()
    with client.messages.stream(
        model=ANTHROPIC_MODEL,
        max_tokens=max_tokens,
        messages=[{"role": "user", "content": question}],
    ) as stream:
        for event in stream:
            trace.event_types.append(event.type)
            if event.type == "text":
                trace.deltas.append(event.text)
        final = stream.get_final_message()
    text = "".join(block.text for block in final.content if block.type == "text")
    trace.reply = Reply("anthropic", text, final.stop_reason, final.usage.input_tokens, final.usage.output_tokens)
    return trace


# ---------------------------------------------------------------- OpenAI


def openai_ask(client: openai.OpenAI, question: str, *, instructions: str) -> Reply:
    """One Responses API call. ``output_text`` joins every ``output_text`` part of
    every ``message`` item; ``status`` plays the role of a stop reason."""
    response = client.responses.create(
        model=OPENAI_MODEL,
        instructions=instructions,
        input=question,
        store=False,  # do not keep the response server-side; we hold the history ourselves
    )
    usage = response.usage
    return Reply(
        "openai",
        response.output_text,
        response.status,
        usage.input_tokens if usage else 0,
        usage.output_tokens if usage else 0,
    )


def openai_stream(client: openai.OpenAI, question: str) -> StreamTrace:
    """Stream raw Responses events. Text arrives in ``response.output_text.delta``;
    the authoritative final object (with usage) arrives in ``response.completed``.
    A stream that ends without ``response.completed`` is incomplete: do not trust the
    concatenated deltas as a finished answer."""
    trace = StreamTrace()
    completed = None
    stream = client.responses.create(model=OPENAI_MODEL, input=question, store=False, stream=True)
    with stream:
        for event in stream:
            trace.event_types.append(event.type)
            if event.type == "response.output_text.delta":
                trace.deltas.append(event.delta)
            elif event.type == "response.completed":
                completed = event.response
    if completed is None:
        raise RuntimeError("stream ended before response.completed")
    usage = completed.usage
    trace.reply = Reply(
        "openai",
        completed.output_text,
        completed.status,
        usage.input_tokens if usage else 0,
        usage.output_tokens if usage else 0,
    )
    return trace


# ---------------------------------------------------------------- demo


def main() -> None:
    import respx

    from fakes import ANTHROPIC_BASE_URL, OPENAI_BASE_URL, offline_anthropic, offline_openai, recording, sse

    router = respx.Router(assert_all_called=False)
    route_a = router.post(f"{ANTHROPIC_BASE_URL}/v1/messages")
    route_o = router.post(f"{OPENAI_BASE_URL}/responses")
    a_client, o_client = offline_anthropic(router), offline_openai(router)

    route_a.respond(200, json=recording("anthropic_message_text"))
    print("anthropic ask   :", anthropic_ask(a_client, "What is MVCC?", system="Answer in one sentence."))
    route_a.respond(200, content=sse(recording("anthropic_stream_text")), headers={"content-type": "text/event-stream"})
    trace = anthropic_stream(a_client, "What is a WAL?")
    print("anthropic events:", " ".join(trace.event_types))
    print("anthropic deltas:", trace.deltas)

    route_o.respond(200, json=recording("openai_response_text"))
    print("openai ask      :", openai_ask(o_client, "What is MVCC?", instructions="Answer in one sentence."))
    route_o.respond(200, content=sse(recording("openai_stream_text")), headers={"content-type": "text/event-stream"})
    trace = openai_stream(o_client, "What is a WAL?")
    print("openai events   :", " ".join(trace.event_types))
    print("openai reply    :", trace.reply)


if __name__ == "__main__":
    main()
