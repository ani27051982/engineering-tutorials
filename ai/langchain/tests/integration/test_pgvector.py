"""Integration: the RAG lessons on real Postgres + pgvector (``PGVECTOR_URL``).

Skipped only when ``PGVECTOR_URL`` is unset. Each test creates its own ``langchain_test_*``
table and drops it afterwards, so the tests can run in parallel with other sections.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import psycopg
import pytest
from langchain_core.embeddings import DeterministicFakeEmbedding

from lc_fakes import KeywordEmbeddings, RuleChatModel, grounded_answer_responder, query_rewrite_responder
from lc_rag.chain import cited_answer_chain
from lc_rag.indexing import handbook_chunks, index_into_pg, memory_store, pg_store, stable_uuid
from lc_retrieval.hybrid import BM25Retriever, HybridRetriever
from lc_retrieval.multi_query import MultiQueryRetriever, query_generator
from lc_testing.evaluation import below_floor, evaluate

pytestmark = pytest.mark.integration


@pytest.fixture
def indexed(pg_table):  # type: ignore[no-untyped-def]
    engine, table = pg_table
    embeddings = KeywordEmbeddings()
    store = pg_store(engine, table, embeddings, vector_size=embeddings.size)
    index_into_pg(store, handbook_chunks())
    return store, table


def row_count(url: str, table: str) -> int:
    with psycopg.connect(url) as conn:
        return conn.execute(f'SELECT count(*) FROM "{table}"').fetchone()[0]  # type: ignore[index]


def test_upsert_is_idempotent(indexed, pgvector_url) -> None:  # type: ignore[no-untyped-def]
    store, table = indexed
    assert row_count(pgvector_url, table) == 24
    index_into_pg(store, handbook_chunks())
    assert row_count(pgvector_url, table) == 24


def test_pg_scores_are_distances_lower_is_better(indexed) -> None:  # type: ignore[no-untyped-def]
    store, _ = indexed
    pg_hits = store.similarity_search_with_score("refund approval by a manager", k=3)
    mem_hits = memory_store(handbook_chunks(), KeywordEmbeddings()).similarity_search_with_score("refund approval by a manager", k=3)
    assert [d.metadata["chunk_id"] for d, _ in pg_hits] == [d.id for d, _ in mem_hits]
    distances = [s for _, s in pg_hits]
    assert distances == sorted(distances)
    for (_, distance), (_, similarity) in zip(pg_hits, mem_hits, strict=True):
        assert distance == pytest.approx(1 - similarity, abs=1e-6)


def test_metadata_column_filter(indexed) -> None:  # type: ignore[no-untyped-def]
    store, _ = indexed
    hits = store.similarity_search("days", k=5, filter={"doc_id": {"$eq": "data-retention"}})
    assert sorted(d.metadata["chunk_id"] for d in hits) == ["data-retention#0", "data-retention#1", "data-retention#2"]
    hits = store.similarity_search("days", k=5, filter={"doc_id": {"$in": ["refunds", "incidents"]}})
    assert {d.metadata["doc_id"] for d in hits} <= {"refunds", "incidents"}


def test_metadata_survives_the_round_trip(indexed) -> None:  # type: ignore[no-untyped-def]
    store, _ = indexed
    doc = store.similarity_search("deployctl rollback command", k=1)[0]
    assert doc.id == stable_uuid("deployments#2")
    assert doc.metadata["chunk_id"] == "deployments#2"
    assert doc.metadata["source"] == "deployments.md"
    assert doc.metadata["section"] == "Rollback"


def test_delete_by_id(indexed, pgvector_url) -> None:  # type: ignore[no-untyped-def]
    store, table = indexed
    store.delete(ids=[stable_uuid("refunds#0"), stable_uuid("refunds#1")])
    assert row_count(pgvector_url, table) == 22


@pytest.mark.asyncio
async def test_async_search(indexed) -> None:  # type: ignore[no-untyped-def]
    store, _ = indexed
    hits = await store.asimilarity_search("break glass session expires", k=1)
    assert hits[0].metadata["chunk_id"] == "production-access#1"


def test_cited_answer_chain_on_pgvector(indexed) -> None:  # type: ignore[no-untyped-def]
    store, _ = indexed
    chain = cited_answer_chain(store.as_retriever(search_kwargs={"k": 3}), RuleChatModel(responder=grounded_answer_responder))
    result = chain.invoke("How many business days until an approved refund is paid?")
    assert result["citations"] == ["refunds#1"]
    assert result["sources"] == ["refunds.md"]


def test_hybrid_and_multi_query_over_pgvector(indexed) -> None:  # type: ignore[no-untyped-def]
    store, _ = indexed
    vector = store.as_retriever(search_kwargs={"k": 3})
    bm25 = BM25Retriever(docs=handbook_chunks(), k=3)
    # pgvector documents carry UUID ids; give BM25 the same ids so RRF can match them up.
    for doc in bm25.docs:
        doc.id = stable_uuid(doc.metadata["chunk_id"])
    hybrid = HybridRetriever(retrievers=[bm25, vector], k=3)
    assert hybrid.invoke("What is a SEV1?")[0].metadata["chunk_id"].startswith("incidents")
    multi = MultiQueryRetriever(base=vector, generator=query_generator(RuleChatModel(responder=query_rewrite_responder)))
    assert any(d.metadata["chunk_id"].startswith("refunds") for d in multi.invoke("How do I get my money back?"))


def test_evaluation_gate_on_pgvector(indexed) -> None:  # type: ignore[no-untyped-def]
    store, _ = indexed
    report = evaluate(cited_answer_chain(store.as_retriever(search_kwargs={"k": 3}), RuleChatModel(responder=grounded_answer_responder)))
    assert below_floor(report) == []
    assert report["failures"] == []


def test_langchain_deterministic_fake_embedding_round_trips(pg_table) -> None:  # type: ignore[no-untyped-def]
    engine, table = pg_table
    store = pg_store(engine, table, DeterministicFakeEmbedding(size=32), vector_size=32)
    index_into_pg(store, handbook_chunks()[:3])
    text = handbook_chunks()[1].page_content
    doc, distance = store.similarity_search_with_score(text, k=1)[0]
    assert doc.page_content == text
    assert distance == pytest.approx(0.0, abs=1e-6)


def test_table_prefix_is_enforced(pg_table) -> None:  # type: ignore[no-untyped-def]
    engine, _ = pg_table
    with pytest.raises(ValueError, match="must start with"):
        pg_store(engine, "documents", KeywordEmbeddings(), vector_size=512)
