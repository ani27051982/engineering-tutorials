"""Lesson 08 demo: fake models, trace assertions, prompt snapshots and an offline evaluation.

Author: Animesh Kumar Dubey

Tests the RAG chain from lesson 05 with retrievers from lesson 06. Run: ``make run L=08``.
"""

from __future__ import annotations

from typing import Any

from langchain_core.language_models.fake_chat_models import FakeListChatModel

from lc_fakes import KeywordEmbeddings, RuleChatModel, grounded_answer_responder, query_rewrite_responder
from lc_fakes.report import print_report
from lc_rag.chain import RAG_PROMPT, cited_answer_chain
from lc_rag.indexing import handbook_chunks, memory_store
from lc_retrieval.multi_query import MultiQueryRetriever, query_generator
from lc_testing.evaluation import below_floor, evaluate
from lc_testing.golden import prompt_snapshot
from lc_testing.patterns import ScriptExhausted, strict_script
from lc_testing.tracing import RunTreeRecorder


def run_demo() -> dict[str, Any]:
    store = memory_store(handbook_chunks(), KeywordEmbeddings())
    answerer = RuleChatModel(responder=grounded_answer_responder)
    rewriter = RuleChatModel(responder=query_rewrite_responder)

    recorder = RunTreeRecorder()
    chain = cited_answer_chain(store.as_retriever(search_kwargs={"k": 2}), answerer)
    chain.invoke("When is the deploy freeze?", config={"callbacks": [recorder]})

    cycling = FakeListChatModel(responses=["first", "second"])
    cycled = [cycling.invoke("q").text for _ in range(3)]
    strict = strict_script("only answer")
    strict.invoke("q")
    try:
        strict.invoke("q")
        strict_result = "no error"
    except ScriptExhausted as exc:
        strict_result = str(exc)

    configurations = {
        "vector_k1": cited_answer_chain(store.as_retriever(search_kwargs={"k": 1}), answerer),
        "vector_k3": cited_answer_chain(store.as_retriever(search_kwargs={"k": 3}), answerer),
        "multi_query_k3": cited_answer_chain(
            MultiQueryRetriever(base=store.as_retriever(search_kwargs={"k": 3}), generator=query_generator(rewriter)), answerer
        ),
    }
    reports = {name: evaluate(c) for name, c in configurations.items()}

    return {
        "run_tree": recorder.tree(),
        "model_runs": recorder.count("llm"),
        "prompt_seen_by_model": [f"{m.type}: {m.text}" for m in answerer.prompts[0]],
        "prompt_snapshot": prompt_snapshot(RAG_PROMPT, {"context": "[x#0] some text", "question": "q?"}),
        "fake_list_cycles": cycled,
        "strict_script_extra_call": strict_result,
        "evaluation": reports,
        "below_quality_floor": {name: below_floor(r) for name, r in reports.items()},
    }


def main() -> None:
    print_report("Lesson 08: testing chains", run_demo())


if __name__ == "__main__":
    main()
