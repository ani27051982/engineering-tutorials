"""Unit tests for lesson 06: multi-query, reranking, parent documents, hybrid RRF and MMR.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest
from langchain_core.documents import Document
from langchain_core.retrievers import BaseRetriever

from lc_fakes import KeywordEmbeddings, RuleChatModel, query_rewrite_responder
from lc_fakes.corpus import HANDBOOK_DIR
from lc_rag.indexing import handbook_chunks, memory_store
from lc_rag.loaders import MarkdownFolderLoader
from lc_retrieval.hybrid import BM25Retriever, HybridRetriever, reciprocal_rank_fusion
from lc_retrieval.mmr import store_with_duplicates, top_k_vs_mmr
from lc_retrieval.multi_query import MultiQueryRetriever, query_generator
from lc_retrieval.parent_document import build_parent_retriever
from lc_retrieval.rerank import LexicalReranker, RerankingRetriever

pytestmark = pytest.mark.unit


@pytest.fixture(scope="module")
def chunks() -> list[Document]:
    return handbook_chunks()


@pytest.fixture(scope="module")
def store(chunks):  # type: ignore[no-untyped-def]
    return memory_store(chunks, KeywordEmbeddings())


def doc(doc_id: str) -> Document:
    return Document(page_content=doc_id, id=doc_id)


def test_query_generator_caps_and_strips_lines() -> None:
    model = RuleChatModel(responder=lambda m, k: " one \n\n two \n three \n four ")
    assert query_generator(model, max_queries=3).invoke({"question": "q"}) == ["one", "two", "three"]


def test_rewriter_maps_user_words_to_handbook_words() -> None:
    queries = query_generator(RuleChatModel(responder=query_rewrite_responder)).invoke({"question": "How do I get my money back?"})
    assert queries[0] == "How do I get my refund?"


def test_multi_query_finds_what_vector_search_misses(store) -> None:  # type: ignore[no-untyped-def]
    question = "How long until I get my money back?"
    base = store.as_retriever(search_kwargs={"k": 2})
    rewriter = RuleChatModel(responder=query_rewrite_responder)
    found = MultiQueryRetriever(base=base, generator=query_generator(rewriter)).invoke(question)
    assert not any(d.id.startswith("refunds") for d in base.invoke(question))
    assert any(d.id.startswith("refunds") for d in found)
    assert len({d.id for d in found}) == len(found)  # deduplicated
    assert rewriter.calls == 1


def test_multi_query_keeps_original_results_first(store) -> None:  # type: ignore[no-untyped-def]
    base = store.as_retriever(search_kwargs={"k": 2})
    generator = query_generator(RuleChatModel(responder=query_rewrite_responder))
    question = "When is the deploy freeze?"
    found = MultiQueryRetriever(base=base, generator=generator).invoke(question)
    assert [d.id for d in found[:2]] == [d.id for d in base.invoke(question)]


def test_reranker_orders_by_relevance_and_trims() -> None:
    docs = [Document(page_content=t, id=str(i)) for i, t in enumerate(["cats sleep", "refund approval needs manager", "refund later"])]
    ranked = LexicalReranker(top_n=2).compress_documents(docs, "who approves a refund")
    assert [d.id for d in ranked] == ["1", "2"]
    assert ranked[0].metadata["relevance_score"] > ranked[1].metadata["relevance_score"]


def test_reranker_does_not_mutate_input_documents() -> None:
    original = Document(page_content="refund", id="a", metadata={"k": 1})
    LexicalReranker(top_n=1).compress_documents([original], "refund")
    assert original.metadata == {"k": 1}


def test_reranking_retriever_promotes_the_right_chunk(store) -> None:  # type: ignore[no-untyped-def]
    question = "Who must approve a large refund?"
    wide = store.as_retriever(search_kwargs={"k": 8})
    assert wide.invoke(question)[0].id != "refunds#1"
    assert RerankingRetriever(base=wide, reranker=LexicalReranker(top_n=3)).invoke(question)[0].id == "refunds#1"


def test_parent_retriever_returns_whole_documents() -> None:
    parents = list(MarkdownFolderLoader(HANDBOOK_DIR).lazy_load())
    retriever = build_parent_retriever(parents, KeywordEmbeddings(), k=1)
    found = retriever.invoke("How long is a break glass session?")
    assert [d.metadata["doc_id"] for d in found] == ["production-access"]
    assert found[0].page_content.startswith("# Production access")


def test_parent_children_carry_their_heading() -> None:
    parents = list(MarkdownFolderLoader(HANDBOOK_DIR).lazy_load())
    retriever = build_parent_retriever(parents, KeywordEmbeddings())
    children = retriever.children.similarity_search("rollback", k=50)
    assert all(" - " in c.page_content.split(":")[0] for c in children)


def test_bm25_prefers_rare_exact_tokens(chunks) -> None:  # type: ignore[no-untyped-def]
    assert BM25Retriever(docs=chunks, k=1).invoke("Explain error 429")[0].id == "rate-limits#1"


def test_bm25_returns_nothing_for_unknown_words(chunks) -> None:  # type: ignore[no-untyped-def]
    assert BM25Retriever(docs=chunks).invoke("quantum zebra") == []


def test_rrf_math() -> None:
    fused = reciprocal_rank_fusion([[doc("a"), doc("b"), doc("c")], [doc("c"), doc("d")]], c=60, k=4)
    # c: 1/63 + 1/61 beats a: 1/61; d (1/62) beats b (1/62)? tie -> first seen (b first)
    assert [d.id for d in fused] == ["c", "a", "b", "d"]


def test_rrf_weights_shift_the_balance() -> None:
    lists = [[doc("a"), doc("b")], [doc("b"), doc("a")]]
    assert reciprocal_rank_fusion(lists, weights=[2.0, 1.0])[0].id == "a"
    assert reciprocal_rank_fusion(lists, weights=[1.0, 2.0])[0].id == "b"


def test_hybrid_recovers_exact_identifier_matches(chunks, store) -> None:  # type: ignore[no-untyped-def]
    vector: BaseRetriever = store.as_retriever(search_kwargs={"k": 3})
    hybrid = HybridRetriever(retrievers=[BM25Retriever(docs=chunks, k=3), vector], k=3)
    assert not any(d.id.startswith("incidents") for d in vector.invoke("What is a SEV1?"))
    assert hybrid.invoke("What is a SEV1?")[0].id.startswith("incidents")


def test_mmr_removes_near_duplicates(chunks) -> None:  # type: ignore[no-untyped-def]
    store = store_with_duplicates(chunks, KeywordEmbeddings())
    plain, diverse = top_k_vs_mmr(store, "How many days until refunds are paid?", lambda_mult=0.8)
    assert {"faq#0", "macros#0", "refunds#1"} == set(plain)
    assert len({"faq#0", "macros#0", "refunds#1"} & set(diverse)) == 2
    assert all(d.startswith(("faq", "refunds", "macros")) for d in diverse)


def test_mmr_with_low_lambda_pulls_in_irrelevant_chunks(chunks) -> None:  # type: ignore[no-untyped-def]
    store = store_with_duplicates(chunks, KeywordEmbeddings())
    _, diverse = top_k_vs_mmr(store, "How many days until refunds are paid?", lambda_mult=0.5)
    assert not all(d.startswith(("faq", "refunds", "macros")) for d in diverse)
