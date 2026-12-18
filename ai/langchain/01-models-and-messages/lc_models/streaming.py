"""Streaming: ``stream``/``astream`` chunks, merging chunks, ``astream_events``, and failures mid-stream.

Author: Animesh Kumar Dubey

Streaming is about time to first token, not total time. Three levels:

* ``model.stream(...)`` / ``astream`` yield ``AIMessageChunk`` objects. Chunks are addable:
  ``a + b`` concatenates text, merges ``tool_call_chunks`` by index and sums usage.
* ``chain.astream_events(..., version="v2")`` streams what happens *inside* a chain (model
  tokens, parser output, retriever results), which is what a UI usually wants.
* ``model.stream_events(..., version="v3")`` (beta in langchain-core 1.9) returns a typed
  ``ChatModelStream`` with projections such as ``.text`` and ``.output``.
"""

from __future__ import annotations

import operator
from collections.abc import Sequence
from dataclasses import dataclass
from functools import reduce

from langchain.messages import AIMessageChunk
from langchain_core.language_models import BaseChatModel
from langchain_core.language_models.fake_chat_models import FakeListChatModelError
from langchain_core.output_parsers import StrOutputParser
from langchain_core.prompts import ChatPromptTemplate
from langchain_core.runnables import Runnable


def stream_text(model: BaseChatModel, prompt: str) -> list[str]:
    """The text deltas, in arrival order."""
    return [chunk.text for chunk in model.stream(prompt)]


def merge_chunks(chunks: Sequence[AIMessageChunk]) -> AIMessageChunk:
    """Fold chunks into one message. This is what ``invoke`` does for a streaming provider."""
    return reduce(operator.add, chunks)


async def astream_text(model: BaseChatModel, prompt: str) -> list[str]:
    return [chunk.text async for chunk in model.astream(prompt)]


def answer_chain(model: BaseChatModel) -> Runnable[dict[str, str], str]:
    prompt = ChatPromptTemplate.from_messages([("system", "Answer in one sentence."), ("human", "{question}")])
    return (prompt | model | StrOutputParser()).with_config(run_name="answer_chain")


async def chain_events(chain: Runnable[dict[str, str], str], question: str) -> list[tuple[str, str]]:
    """``(event, name)`` pairs from ``astream_events`` v2, ignoring per-token stream events.

    Filters (``include_types``, ``include_names``, ``include_tags``) are applied server-side of
    the generator; use them instead of filtering a firehose in the UI.
    """
    events = []
    async for event in chain.astream_events({"question": question}, version="v2"):
        if not event["event"].endswith("_stream"):
            events.append((event["event"], event["name"]))
    return events


async def model_tokens_from_events(chain: Runnable[dict[str, str], str], question: str) -> list[str]:
    """Only the chat model's token stream, selected by type."""
    tokens = []
    async for event in chain.astream_events({"question": question}, version="v2", include_types=["chat_model"]):
        if event["event"] == "on_chat_model_stream":
            tokens.append(event["data"]["chunk"].text)
    return tokens


@dataclass(frozen=True)
class PartialStream:
    """What a client had already shown when the stream broke."""

    text: str
    error: str | None


def stream_until_failure(model: BaseChatModel, prompt: str) -> PartialStream:
    """Collect text until the stream raises.

    A provider can fail after the first tokens (connection reset, overload). ``with_retry`` and
    ``with_fallbacks`` cannot help once tokens reached the user: retrying would duplicate them.
    Decide explicitly: show the partial text with an error marker, or discard and retry.
    """
    received: list[str] = []
    try:
        for chunk in model.stream(prompt):
            received.append(chunk.text)
    except FakeListChatModelError as exc:
        return PartialStream("".join(received), f"{type(exc).__name__} after {len(received)} chunks")
    return PartialStream("".join(received), None)


def typed_stream_text(model: BaseChatModel, prompt: str) -> tuple[list[str], str]:
    """Beta ``stream_events(version="v3")``: iterate ``.text`` for deltas, ``.output`` for the message."""
    stream = model.stream_events(prompt, version="v3")
    deltas = list(stream.text)
    return deltas, stream.output.text
