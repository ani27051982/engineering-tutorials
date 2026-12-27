"""Integration tests for lesson 04 against a real Postgres with pgvector.

Author: Animesh Kumar Dubey

Skipped when PGVECTOR_URL is not set. Every test uses its own table, named with the
section prefix and the process id, and drops it afterwards.
"""

import asyncio
import os

import pytest
import sqlalchemy
from llama_index.core import VectorStoreIndex
from llama_index.core.storage.docstore import SimpleDocumentStore
from llama_index.core.vector_stores import SimpleVectorStore

from corpus import handbook_documents
from fakes import HashingEmbedding
from pgvector_store import EMBED_DIM, close_store, demo, describe_table, drop_table, engine, ingestion_pipeline, open_store, physical_table, search, table_name_for

pytestmark = pytest.mark.integration


def table_exists(url, table):
    with engine(url) as eng, eng.connect() as conn:
        return conn.execute(sqlalchemy.text("SELECT to_regclass(:t) IS NOT NULL"), {"t": physical_table(table)}).scalar_one()


@pytest.fixture
def store(pg_url, request):
    table = table_name_for(f"t{os.getpid()}_{abs(hash(request.node.name)) % 10_000}")
    drop_table(pg_url, table)
    store = open_store(pg_url, table)
    yield store, table
    close_store(store)
    drop_table(pg_url, table)
    assert not table_exists(pg_url, table)


def test_extension_is_available(pg_url):
    with engine(pg_url) as eng, eng.connect() as conn:
        assert conn.execute(sqlalchemy.text("SELECT extversion FROM pg_extension WHERE extname = 'vector'")).scalar_one()


def test_ingest_creates_table_with_vector_column_and_hnsw_index(pg_url, store):
    pg_store, table = store
    nodes = ingestion_pipeline(pg_store, SimpleDocumentStore()).run(documents=handbook_documents())
    assert describe_table(pg_url, table) == {"rows": len(nodes), "vector_type": f"vector({EMBED_DIM})", "hnsw": True}


def test_search_and_metadata_filter_run_in_sql(store):
    pg_store, _ = store
    ingestion_pipeline(pg_store, SimpleDocumentStore()).run(documents=handbook_documents())
    assert search(pg_store, "How long can customers ask for a refund?")[0][0] == "billing/refunds.md"
    assert {s for s, _ in search(pg_store, "refund invoice outage password", team="ops", top_k=6)} == {"ops/outage-runbook.md", "ops/sla.md"}


def test_scores_match_the_in_memory_index(store):
    pg_store, _ = store
    ingestion_pipeline(pg_store, SimpleDocumentStore()).run(documents=handbook_documents())
    memory = VectorStoreIndex(ingestion_pipeline(SimpleVectorStore(), SimpleDocumentStore()).run(documents=handbook_documents()), embed_model=HashingEmbedding(dim=EMBED_DIM))
    question = "What is the monthly uptime target?"
    expected = [(r.node.metadata["source"], round(r.score, 4)) for r in memory.as_retriever(similarity_top_k=3).retrieve(question)]
    assert search(pg_store, question) == expected


def test_upsert_replaces_rows_of_a_changed_document(pg_url, store):
    pg_store, table = store
    docstore = SimpleDocumentStore()
    pipeline = ingestion_pipeline(pg_store, docstore)
    first = pipeline.run(documents=handbook_documents())
    docs = handbook_documents()
    docs[0].set_content(docs[0].text + " Refunds are paid back to the original card.")
    changed = pipeline.run(documents=docs)
    assert len(changed) >= 1 and all(n.ref_doc_id == "billing/refunds.md" for n in changed)
    assert describe_table(pg_url, table)["rows"] == len(first) - len([n for n in first if n.ref_doc_id == "billing/refunds.md"]) + len(changed)
    assert pipeline.run(documents=docs) == []


def test_new_process_with_an_empty_docstore_doubles_the_table(pg_url, store):
    """Stable node ids are not enough: the table has no unique constraint on node_id."""
    pg_store, table = store
    for _ in range(2):  # each fresh docstore is a new process
        ingestion_pipeline(pg_store, SimpleDocumentStore()).run(documents=handbook_documents())
    assert describe_table(pg_url, table)["rows"] == 12
    for doc in handbook_documents():
        pg_store.delete(doc.id_)
    ingestion_pipeline(pg_store, SimpleDocumentStore()).run(documents=handbook_documents())
    assert describe_table(pg_url, table)["rows"] == 6


def test_delete_by_document_id(pg_url, store):
    pg_store, table = store
    ingestion_pipeline(pg_store, SimpleDocumentStore()).run(documents=handbook_documents())
    before = describe_table(pg_url, table)["rows"]
    pg_store.delete("ops/sla.md")
    assert describe_table(pg_url, table)["rows"] == before - 1
    assert "ops/sla.md" not in {s for s, _ in search(pg_store, "uptime target credit", top_k=6)}


def test_async_query_path(store):
    pg_store, _ = store
    ingestion_pipeline(pg_store, SimpleDocumentStore()).run(documents=handbook_documents())
    index = VectorStoreIndex.from_vector_store(pg_store, embed_model=HashingEmbedding(dim=EMBED_DIM))

    async def go():
        return await index.as_retriever(similarity_top_k=2).aretrieve("Who pages the on-call engineer?")

    results = asyncio.run(go())
    assert results[0].node.metadata["source"] == "ops/outage-runbook.md"


def test_demo_cleans_up_after_itself(pg_url):
    report = demo(pg_url, f"demo_test_{os.getpid()}")
    assert report["first_run_nodes"] == 6 and report["second_run_nodes"] == 0
    assert not table_exists(pg_url, table_name_for(f"demo_test_{os.getpid()}"))
