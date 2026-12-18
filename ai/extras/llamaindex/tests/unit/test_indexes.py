"""Unit tests for lesson 02 (VectorStoreIndex, retrievers, synthesizers, persistence).

Author: Animesh Kumar Dubey
"""

import pytest
from llama_index.core.llms import MockLLM
from llama_index.core.response_synthesizers import ResponseMode

from fakes import HashingEmbedding, RuleLLM
from indexes import build_index, llm_calls_per_mode, persist_and_reload, query_engine, ranked_sources, retrieve

pytestmark = pytest.mark.unit


@pytest.fixture(scope="module")
def index():
    return build_index()


def test_retriever_ranks_the_matching_document_first(index):
    sources = ranked_sources(retrieve(index, "How long do refund requests stay open after an invoice?"))
    assert sources[0][0] == "billing/refunds.md"
    assert [s for _, s in sources] == sorted((s for _, s in sources), reverse=True)


def test_top_k_controls_how_many_nodes_come_back(index):
    assert len(retrieve(index, "outage", top_k=1)) == 1
    assert len(retrieve(index, "outage", top_k=5)) == 5


def test_metadata_filter_restricts_to_one_team(index):
    sources = ranked_sources(retrieve(index, "refund invoice outage password", top_k=6, team="ops"))
    assert {s for s, _ in sources} == {"ops/outage-runbook.md", "ops/sla.md"}


def test_query_engine_answers_and_cites_sources(index):
    response = query_engine(index, RuleLLM()).query("When do reset links expire?")
    assert response.response == "Reset links expire after 1 hour."
    assert "account/password-reset.md" in {n.node.metadata["source"] for n in response.source_nodes}


def test_mock_llm_shows_the_exact_prompt_that_was_built(index):
    response = query_engine(index, MockLLM(), top_k=1).query("password reset link expiry")
    text = str(response.response)
    assert text.startswith("Context information is below.")
    assert "source: account/password-reset.md" in text  # metadata is in the LLM context
    assert "Query: password reset link expiry" in text


def test_response_modes_trade_llm_calls_for_quality(index):
    assert llm_calls_per_mode(index, "refund window") == {"compact": 1, "refine": 3, "tree_summarize": 1, "no_text": 0}


def test_no_text_mode_returns_sources_only(index):
    llm = RuleLLM()
    response = query_engine(index, llm, ResponseMode.NO_TEXT).query("refund window")
    assert response.response is None or response.response == ""
    assert len(response.source_nodes) == 3 and llm.calls == []


def test_streaming_yields_the_same_answer_in_pieces(index):
    full = query_engine(index, RuleLLM()).query("When are invoices issued?").response
    streamed = query_engine(index, RuleLLM(), streaming=True).query("When are invoices issued?")
    assert "".join(streamed.response_gen) == full


def test_persist_and_reload_keeps_results(index, tmp_path):
    reloaded = persist_and_reload(index, tmp_path)
    question = "What is the uptime target?"
    assert ranked_sources(retrieve(reloaded, question)) == ranked_sources(retrieve(index, question))
    assert (tmp_path / "docstore.json").exists()


def test_reloading_with_another_embedding_model_silently_degrades(index, tmp_path):
    from llama_index.core import StorageContext, load_index_from_storage

    index.storage_context.persist(persist_dir=str(tmp_path))
    wrong = load_index_from_storage(StorageContext.from_defaults(persist_dir=str(tmp_path)), embed_model=HashingEmbedding(dim=128))
    with pytest.raises(ValueError):  # 128-d query against 256-d vectors
        retrieve(wrong, "uptime")
