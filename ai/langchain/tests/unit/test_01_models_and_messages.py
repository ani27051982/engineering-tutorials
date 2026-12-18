"""Unit tests for lesson 01: messages, streaming, batching, callbacks.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest
from langchain.messages import AIMessage, AIMessageChunk, HumanMessage, SystemMessage, ToolMessage
from langchain_core.language_models.fake_chat_models import FakeListChatModel, GenericFakeChatModel

from lc_fakes import RuleChatModel, echo_responder
from lc_models.batching import abatch_texts, batch_as_completed_order, batch_keep_going, batch_texts
from lc_models.callbacks import ModelCallRecorder
from lc_models.messages import (
    coerce,
    describe,
    history_tokens,
    standard_blocks,
    support_conversation,
    tool_pairing_problems,
    trim_history,
)
from lc_models.streaming import (
    answer_chain,
    astream_text,
    chain_events,
    merge_chunks,
    model_tokens_from_events,
    stream_text,
    stream_until_failure,
    typed_stream_text,
)

pytestmark = pytest.mark.unit


def test_coerce_accepts_tuples_and_openai_dicts() -> None:
    messages = coerce([("system", "s"), ("user", "u"), {"role": "assistant", "content": "a"}, "plain string"])
    assert [type(m) for m in messages] == [SystemMessage, HumanMessage, AIMessage, HumanMessage]


def test_complete_conversation_has_no_pairing_problems() -> None:
    assert tool_pairing_problems(support_conversation()) == []


def test_missing_tool_result_is_reported() -> None:
    conversation = [m for m in support_conversation() if not isinstance(m, ToolMessage)]
    assert tool_pairing_problems(conversation) == ["tool call call_1 (order_status) has no result"]


def test_orphan_tool_result_is_reported() -> None:
    orphan = [HumanMessage("hi"), ToolMessage("x", tool_call_id="ghost")]
    assert tool_pairing_problems(orphan) == ["tool result ghost has no matching call"]


def test_trim_keeps_system_prompt_and_fits_budget() -> None:
    history = support_conversation() + [HumanMessage("And order 43?")]
    trimmed = trim_history(history, max_tokens=40)
    assert trimmed[0].type == "system"
    assert trimmed[-1].text == "And order 43?"
    assert history_tokens(trimmed) <= 40


def test_safe_trim_never_starts_on_a_tool_message() -> None:
    history = support_conversation() + [HumanMessage("And order 43?")]
    for budget in range(15, 60, 3):
        trimmed = trim_history(history, max_tokens=budget)
        assert tool_pairing_problems(trimmed) == [], budget


def test_unsafe_trim_can_orphan_a_tool_message() -> None:
    history = support_conversation() + [HumanMessage("And order 43?")]
    assert tool_pairing_problems(trim_history(history, max_tokens=40, safe=False))


def test_content_blocks_translate_provider_reasoning() -> None:
    message = AIMessage(
        content=[{"type": "thinking", "thinking": "hmm", "signature": "s"}, {"type": "text", "text": "Yes."}],
        response_metadata={"model_provider": "anthropic"},
    )
    assert [b["type"] for b in standard_blocks(message)] == ["reasoning", "text"]
    assert message.text == "Yes."


def test_describe_shows_tool_calls_by_name() -> None:
    assert describe(support_conversation())[2] == "ai: -> order_status({'order_id': 42})"


def test_stream_yields_word_and_space_deltas() -> None:
    model = GenericFakeChatModel(messages=iter(["one two three"]))
    assert stream_text(model, "q") == ["one", " ", "two", " ", "three"]


def test_chunks_merge_text_tool_call_args_and_usage() -> None:
    merged = merge_chunks(
        [
            AIMessageChunk(content="Hel", tool_call_chunks=[{"name": "f", "args": '{"a"', "id": "1", "index": 0}]),
            AIMessageChunk(
                content="lo",
                tool_call_chunks=[{"name": None, "args": ": 1}", "id": None, "index": 0}],
                usage_metadata={"input_tokens": 2, "output_tokens": 3, "total_tokens": 5},
            ),
        ]
    )
    assert merged.text == "Hello"
    assert merged.tool_calls == [{"name": "f", "args": {"a": 1}, "id": "1", "type": "tool_call"}]
    assert merged.usage_metadata == {"input_tokens": 2, "output_tokens": 3, "total_tokens": 5}


@pytest.mark.asyncio
async def test_astream_matches_stream() -> None:
    model = RuleChatModel(responder=lambda m, k: "a b c")
    assert await astream_text(model, "q") == ["a", " ", "b", " ", "c"]


def test_stream_failure_keeps_partial_text() -> None:
    model = FakeListChatModel(responses=["hello world"], error_on_chunk_number=5)
    partial = stream_until_failure(model, "q")
    assert partial.text == "hello"
    assert partial.error == "FakeListChatModelError after 5 chunks"


def test_typed_stream_v3_text_projection() -> None:
    deltas, final = typed_stream_text(GenericFakeChatModel(messages=iter(["fast tokens"])), "q")
    assert deltas == ["fast", " ", "tokens"]
    assert final == "fast tokens"


@pytest.mark.asyncio
async def test_chain_events_cover_prompt_model_and_parser() -> None:
    events = await chain_events(answer_chain(GenericFakeChatModel(messages=iter(["Paris."]))), "Capital?")
    assert events[0] == ("on_chain_start", "answer_chain")
    assert events[-1] == ("on_chain_end", "answer_chain")
    assert {name for _, name in events} == {"answer_chain", "ChatPromptTemplate", "GenericFakeChatModel", "StrOutputParser"}


@pytest.mark.asyncio
async def test_event_filter_selects_model_tokens_only() -> None:
    tokens = await model_tokens_from_events(answer_chain(GenericFakeChatModel(messages=iter(["Paris is nice."]))), "q")
    assert "".join(tokens) == "Paris is nice."


def test_batch_returns_results_in_input_order() -> None:
    model = RuleChatModel(responder=echo_responder, latency_s=0.005)
    prompts = [f"p{i}" for i in range(8)]
    assert batch_texts(model, prompts, max_concurrency=3) == [f"ECHO: P{i}" for i in range(8)]
    assert model.peak_in_flight <= 3


@pytest.mark.asyncio
async def test_abatch_respects_max_concurrency_exactly() -> None:
    model = RuleChatModel(responder=echo_responder, latency_s=0.01)
    await abatch_texts(model, [f"p{i}" for i in range(6)], max_concurrency=2)
    assert model.peak_in_flight == 2
    assert model.calls == 6


def test_batch_as_completed_yields_every_index_once() -> None:
    assert sorted(batch_as_completed_order(RuleChatModel(responder=echo_responder), ["a", "b", "c"])) == [0, 1, 2]


def test_fake_list_model_batch_is_sequential_and_ordered() -> None:
    # FakeListChatModel overrides batch to stay ordered: max_concurrency is ignored on purpose.
    model = FakeListChatModel(responses=["1", "2", "3"])
    assert [m.text for m in model.batch(["a", "b", "c"], config={"max_concurrency": 3})] == ["1", "2", "3"]


def test_return_exceptions_keeps_other_results() -> None:
    def responder(messages, kwargs):  # type: ignore[no-untyped-def]
        if messages[-1].text == "bad":
            raise ValueError("nope")
        return "ok"

    assert batch_keep_going(RuleChatModel(responder=responder), ["a", "bad", "c"]) == ["ok", "error: nope", "ok"]


def test_config_callbacks_see_tokens_tags_and_metadata() -> None:
    recorder = ModelCallRecorder()
    model = GenericFakeChatModel(messages=iter(["Hi there"]))
    list(model.stream("hello", config={"callbacks": [recorder], "tags": ["t1"], "metadata": {"user": "u1"}}))
    assert recorder.events == ["start: 1 messages, last='hello'", "end: 'Hi there'"]
    assert recorder.tokens == ["Hi", " ", "there"]
    assert recorder.tags == [["t1"]]
    assert recorder.metadata == [{"user": "u1"}]


def test_config_callbacks_are_inherited_by_child_runs() -> None:
    inherited = ModelCallRecorder()
    chain = answer_chain(GenericFakeChatModel(messages=iter(["a"])))
    chain.invoke({"question": "q"}, config={"callbacks": [inherited]})
    assert inherited.events == ["start: 2 messages, last='q'", "end: 'a'"]


def test_constructor_callbacks_fire_for_that_object_wherever_it_is_used() -> None:
    local = ModelCallRecorder()
    own = RuleChatModel(responder=echo_responder, callbacks=[local])
    answer_chain(own).invoke({"question": "q"})
    own.invoke("direct")
    assert local.events == ["start: 2 messages, last='q'", "end: 'ECHO: Q'", "start: 1 messages, last='direct'", "end: 'ECHO: DIRECT'"]


def test_errors_reach_on_llm_error() -> None:
    recorder = ModelCallRecorder()

    def boom(messages, kwargs):  # type: ignore[no-untyped-def]
        raise RuntimeError("down")

    with pytest.raises(RuntimeError):
        RuleChatModel(responder=boom).invoke("q", config={"callbacks": [recorder]})
    assert recorder.events[-1] == "error: RuntimeError"
