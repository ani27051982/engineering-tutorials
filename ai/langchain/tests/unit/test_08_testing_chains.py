"""Unit tests for lesson 08: trace recording, golden files, fake-model patterns, evaluation metrics.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from pathlib import Path

import pytest
from langchain_core.language_models.fake_chat_models import FakeListChatModel, FakeMessagesListChatModel
from langchain_core.messages import AIMessage
from langchain_core.output_parsers import StrOutputParser
from langchain_core.prompts import ChatPromptTemplate
from langchain_core.runnables import RunnableLambda

from lc_fakes import ABSTAIN, RuleChatModel, echo_responder
from lc_testing.evaluation import DATASET, EvalCase, below_floor, score_case
from lc_testing.golden import GoldenMismatch, canonical, check_golden, prompt_snapshot
from lc_testing.patterns import ScriptExhausted, strict_script
from lc_testing.tracing import RunTreeRecorder

pytestmark = pytest.mark.unit


def simple_chain():  # type: ignore[no-untyped-def]
    prompt = ChatPromptTemplate.from_messages([("human", "{q}")])
    return (prompt | RuleChatModel(responder=echo_responder) | StrOutputParser()).with_config(run_name="simple")


def test_run_tree_records_nesting_and_order() -> None:
    recorder = RunTreeRecorder()
    simple_chain().invoke({"q": "hi"}, config={"callbacks": [recorder]})
    assert recorder.tree() == ["chain:simple", "  chain:ChatPromptTemplate", "  llm:RuleChatModel", "  chain:StrOutputParser"]
    assert recorder.count("llm") == 1


def test_run_tree_sorts_parallel_branches() -> None:
    recorder = RunTreeRecorder()
    parallel = {"b": RunnableLambda(lambda x: x).with_config(run_name="zeta"), "a": RunnableLambda(lambda x: x).with_config(run_name="alpha")}
    (RunnableLambda(lambda x: x) | parallel).invoke(1, config={"callbacks": [recorder]})
    assert recorder.tree()[2:] == ["  chain:RunnableParallel<b,a>", "    chain:alpha", "    chain:zeta"]


def test_run_tree_marks_errors() -> None:
    recorder = RunTreeRecorder()

    def boom(_: object) -> None:
        raise ValueError("x")

    with pytest.raises(ValueError):
        RunnableLambda(boom).with_config(run_name="step").invoke(1, config={"callbacks": [recorder]})
    assert recorder.tree() == ["chain:step !ValueError"]


def test_golden_roundtrip(tmp_path: Path, monkeypatch: pytest.MonkeyPatch) -> None:
    path = tmp_path / "g.json"
    monkeypatch.delenv("GOLDEN_UPDATE", raising=False)
    with pytest.raises(GoldenMismatch, match="missing"):
        check_golden(path, {"a": 1})
    monkeypatch.setenv("GOLDEN_UPDATE", "1")
    check_golden(path, {"a": 1})
    monkeypatch.delenv("GOLDEN_UPDATE")
    check_golden(path, {"a": 1})
    with pytest.raises(GoldenMismatch, match="differs"):
        check_golden(path, {"a": 2})


def test_canonical_json_is_order_independent() -> None:
    assert canonical({"b": 1, "a": [1, "é"]}) == canonical({"a": [1, "é"], "b": 1})
    assert canonical({"a": "é"}).endswith("\n") and "é" in canonical({"a": "é"})


def test_prompt_snapshot_has_no_ids() -> None:
    snapshot = prompt_snapshot(ChatPromptTemplate.from_messages([("system", "s {x}"), ("human", "h")]), {"x": "1"})
    assert snapshot == [{"type": "system", "content": "s 1"}, {"type": "human", "content": "h"}]


def test_fake_list_model_cycles_silently() -> None:
    model = FakeListChatModel(responses=["a", "b"])
    assert [model.invoke("q").text for _ in range(3)] == ["a", "b", "a"]


def test_fake_messages_list_model_replays_tool_calls() -> None:
    call = AIMessage("", tool_calls=[{"name": "t", "args": {}, "id": "1", "type": "tool_call"}])
    model = FakeMessagesListChatModel(responses=[call, AIMessage("done")])
    assert model.invoke("q").tool_calls[0]["name"] == "t"
    assert model.invoke("q").text == "done"


def test_strict_script_fails_loudly_on_extra_calls() -> None:
    model = strict_script("one")
    assert model.invoke("q").text == "one"
    with pytest.raises(ScriptExhausted):
        model.invoke("q")


@pytest.mark.asyncio
async def test_strict_script_fails_loudly_in_async_code_too() -> None:
    model = strict_script()
    with pytest.raises(ScriptExhausted):
        await model.ainvoke("q")


def test_rule_model_records_prompts() -> None:
    model = RuleChatModel(responder=echo_responder)
    simple_chain().invoke({"q": "x"})
    model.invoke("direct")
    assert [m.text for m in model.prompts[0]] == ["direct"]


def test_score_case_answerable() -> None:
    case = EvalCase("q", "a#1", ("5 days",))
    hit = score_case(case, {"retrieved": ["b#0", "a#1"], "citations": ["a#1"], "answer": "It takes 5 days [a#1]", "unsupported_citations": []})
    assert (hit.hit, hit.reciprocal_rank, hit.correct) == (True, 0.5, True)
    miss = score_case(case, {"retrieved": ["b#0"], "citations": [], "answer": ABSTAIN, "unsupported_citations": []})
    assert (miss.hit, miss.reciprocal_rank, miss.correct) == (False, 0.0, False)


def test_score_case_unanswerable_requires_abstaining() -> None:
    case = EvalCase("q", None)
    assert score_case(case, {"retrieved": [], "citations": [], "answer": ABSTAIN, "unsupported_citations": []}).correct
    assert not score_case(case, {"retrieved": [], "citations": [], "answer": "Sure!", "unsupported_citations": []}).correct


def test_dataset_has_answerable_and_unanswerable_cases() -> None:
    assert len(DATASET) == 10
    assert sum(c.expected_chunk is None for c in DATASET) == 2


def test_below_floor_lists_each_failing_metric() -> None:
    report = {"retrieval_hit_rate": 0.9, "answer_accuracy": 0.5, "citation_precision": 0.1}
    assert below_floor(report) == ["answer_accuracy=0.5 < 0.85", "citation_precision=0.1 < 0.85"]
