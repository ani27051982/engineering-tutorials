"""Golden JSON regressions: node splits, prompts sent to the LLM, retrieval and answers.

Author: Animesh Kumar Dubey

For a RAG pipeline the "request body" is the prompt the LLM receives (context
layout, metadata lines, template wording) and the "output" is what was retrieved
and answered. Both are pinned here. ``GOLDEN_UPDATE=1`` rewrites the files.
"""

import pytest

from advanced import postprocess, router_engine, sub_answers, sub_question_engine, team_index, wide_retrieve
from corpus import handbook_documents
from fakes import RuleLLM
from indexes import build_index, llm_calls_per_mode, query_engine, ranked_sources, retrieve
from ingestion import ingest_twice_with_one_change, markdown_sections, sentence_chunks
from tests.support.golden import assert_golden

pytestmark = pytest.mark.regression

QUESTIONS = [
    "How long do refund requests stay open after an invoice?",
    "What happens during an outage?",
    "When do reset links expire?",
]


def test_01_outputs():
    docs = handbook_documents()
    assert_golden(
        "01_outputs",
        {
            "sentence_chunks": [
                {"source": n.metadata["source"], "start": " ".join(n.get_content().split()[:6]), "words": len(n.get_content().split())}
                for n in sentence_chunks(docs)
            ],
            "markdown_sections": [[n.metadata["source"], n.metadata["header_path"]] for n in markdown_sections(docs)],
            "incremental": ingest_twice_with_one_change(),
        },
    )


def test_02_requests():
    llm = RuleLLM()
    query_engine(build_index(), llm).query(QUESTIONS[0])
    assert_golden("02_requests", {"qa_prompt": llm.calls[0][1]})


def test_02_outputs():
    index = build_index()
    answers = {q: query_engine(index, RuleLLM()).query(q).response for q in QUESTIONS}
    assert_golden(
        "02_outputs",
        {
            "retrieval": {q: ranked_sources(retrieve(index, q)) for q in QUESTIONS},
            "answers": answers,
            "llm_calls_per_mode": llm_calls_per_mode(index, QUESTIONS[0]),
        },
    )


def _tail(prompt: str, marker: str) -> str:
    return prompt[prompt.index(marker) :]


def test_03_requests():
    query = "Is a duplicate charge refunded after 30 days?"
    rerank_llm = RuleLLM()
    postprocess(wide_retrieve(team_index(), query), query, rerank_llm)
    router_llm = RuleLLM()
    router_engine(router_llm).query("When are annual plans invoiced?")
    sub_llm = RuleLLM()
    sub_question_engine(sub_llm).query("What SLA credits apply after an outage and how are refunds issued for billing?")
    assert_golden(
        "03_requests",
        {
            "rerank_prompt": _tail(rerank_llm.calls[0][1], "Let's try this now:"),
            "router_prompt": router_llm.calls[0][1],
            "sub_question_prompt": _tail(sub_llm.calls[0][1], "# Example 2"),
            "sub_question_reply": sub_llm.complete(sub_llm.calls[0][1]).text,
        },
    )


def test_03_outputs():
    query = "Is a duplicate charge refunded after 30 days?"
    router = router_engine(RuleLLM())
    routed = {}
    for q in ["How often is the status page updated during an outage?", "When are annual plans invoiced?"]:
        response = router.query(q)
        routed[q] = [response.metadata["selector_result"].selections[0].index, response.response]
    sub = sub_question_engine(RuleLLM()).query("What SLA credits apply after an outage and how are refunds issued for billing?")
    assert_golden(
        "03_outputs",
        {
            "postprocess_steps": postprocess(wide_retrieve(team_index(), query), query, RuleLLM(), exclude=["workspaces"]),
            "router": routed,
            "sub_questions": sub_answers(sub),
            "sub_question_answer": sub.response,
        },
    )


def test_04_outputs(pg_url):
    """Needs Postgres (skipped when PGVECTOR_URL is unset)."""
    import os

    from pgvector_store import demo

    report = demo(pg_url, f"golden_{os.getpid()}")
    report["table"] = "data_ai_extras_llamaindex_golden_<pid>"
    assert_golden("04_outputs", report)
