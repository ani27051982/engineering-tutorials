"""Lesson 01 demo: messages, streaming, batching and callbacks on offline fake models.

Author: Animesh Kumar Dubey

Run: ``make run L=01`` (or ``PYTHONPATH=.:01-models-and-messages python -m lc_models.demo``).
"""

from __future__ import annotations

import asyncio
from typing import Any

from langchain.messages import AIMessage, AIMessageChunk, HumanMessage
from langchain_core.language_models.fake_chat_models import FakeListChatModel, GenericFakeChatModel

from lc_fakes import RuleChatModel, echo_responder
from lc_fakes.report import print_report
from lc_models.batching import abatch_texts, batch_keep_going, batch_texts
from lc_models.callbacks import ModelCallRecorder
from lc_models.messages import coerce, describe, standard_blocks, support_conversation, tool_pairing_problems, trim_history
from lc_models.streaming import answer_chain, chain_events, merge_chunks, stream_text, stream_until_failure


def _fail_on(word: str):
    def responder(messages, kwargs):
        text = messages[-1].text
        if word in text:
            raise ValueError(f"model refused {text!r}")
        return echo_responder(messages, kwargs)

    return responder


def run_demo() -> dict[str, Any]:
    conversation = support_conversation()
    longer = conversation + [HumanMessage("And order 43?")]
    trimmed = trim_history(longer, max_tokens=40)
    trimmed_unsafe = trim_history(longer, max_tokens=40, safe=False)
    broken = [m for m in conversation if m.type != "tool"]

    streaming_model = GenericFakeChatModel(messages=iter(["Order 42 ships Friday."]))
    deltas = stream_text(streaming_model, "Where is order 42?")
    merged = merge_chunks(
        [
            AIMessageChunk(content="", tool_call_chunks=[{"name": "order_status", "args": '{"order_', "id": "c1", "index": 0}]),
            AIMessageChunk(content="", tool_call_chunks=[{"name": None, "args": 'id": 42}', "id": None, "index": 0}]),
        ]
    )
    flaky_stream = FakeListChatModel(responses=["partial answer then boom"], error_on_chunk_number=8)

    events_model = GenericFakeChatModel(messages=iter(["Paris."]))
    events = asyncio.run(chain_events(answer_chain(events_model), "Capital of France?"))

    async_model = RuleChatModel(responder=echo_responder, latency_s=0.01)
    prompts = [f"ticket {i}" for i in range(6)]
    async_results = asyncio.run(abatch_texts(async_model, prompts, max_concurrency=2))

    recorder = ModelCallRecorder()
    traced = GenericFakeChatModel(messages=iter(["Hi there"]))
    list(traced.stream("hello", config={"callbacks": [recorder], "tags": ["demo"], "metadata": {"user": "u1"}}))

    return {
        "conversation": describe(conversation),
        "coerced_types": [m.type for m in coerce([("system", "s"), ("user", "u"), {"role": "assistant", "content": "a"}])],
        "trimmed_to_40_tokens": describe(trimmed),
        "trimmed_without_start_on": describe(trimmed_unsafe),
        "pairing_problems_without_start_on": tool_pairing_problems(trimmed_unsafe),
        "pairing_problems_after_dropping_tool_message": tool_pairing_problems(broken),
        "content_blocks": standard_blocks(
            AIMessage(content=[{"type": "thinking", "thinking": "check stock", "signature": "sig"}, {"type": "text", "text": "In stock."}],
                      response_metadata={"model_provider": "anthropic"})
        ),
        "stream_deltas": deltas,
        "merged_tool_call": merged.tool_calls[0]["args"],
        "partial_stream": vars(stream_until_failure(flaky_stream, "q")),
        "chain_events": [f"{event}:{name}" for event, name in events],
        "sync_batch": batch_texts(RuleChatModel(responder=echo_responder), ["a", "b", "c"], max_concurrency=2),
        "async_batch": async_results,
        "async_peak_in_flight": async_model.peak_in_flight,
        "batch_with_failure": batch_keep_going(RuleChatModel(responder=_fail_on("bad")), ["good", "bad", "fine"]),
        "callback_events": recorder.events,
        "callback_tokens": recorder.tokens,
        "callback_tags_and_metadata": [recorder.tags[0], recorder.metadata[0]],
    }


def main() -> None:
    print_report("Lesson 01: models and messages", run_demo())


if __name__ == "__main__":
    main()
