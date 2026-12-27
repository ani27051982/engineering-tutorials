"""Lesson 04: PGVectorStore, a production vector store on Postgres with pgvector.

Author: Animesh Kumar Dubey

The in-memory ``SimpleVectorStore`` from lessons 01 to 03 is gone when the process
ends. ``PGVectorStore`` (package ``llama-index-vector-stores-postgres``) keeps
vectors, text and metadata in one Postgres table, with an HNSW index for fast
approximate search and JSONB metadata for filters that run inside SQL.

What production code has to get right, and this lesson shows:

* **Two drivers, two URLs.** The store opens a sync engine (psycopg2) and an async
  engine (asyncpg). ``pg_urls`` derives both from one ``postgresql://`` URL.
* **Table naming.** You pass ``table_name``; the library creates ``data_<table_name>``.
  Postgres truncates identifiers at 63 bytes, so long names collide silently.
* **Embedding dimension is part of the schema** (``vector(256)``). Changing the
  embedding model means a new table, not an in-place update.
* **Incremental ingestion** works across processes only when the docstore is persistent
  too. The table has no unique constraint on the node id, so with a new docstore every
  row is inserted a second time. Here the docstore is in memory: one process only.
* **Cleanup**: ``close()`` is a coroutine; engines must be disposed or connections leak.

The database URL comes from the environment variable ``PGVECTOR_URL``. Tests skip
this lesson when it is not set. Embeddings come from ``fakes.HashingEmbedding``.
"""

from __future__ import annotations

import asyncio
import os
import re
from collections.abc import Iterator
from contextlib import contextmanager

import sqlalchemy
from llama_index.core import VectorStoreIndex
from llama_index.core.ingestion import DocstoreStrategy, IngestionPipeline
from llama_index.core.node_parser import SentenceSplitter
from llama_index.core.storage.docstore import SimpleDocumentStore
from llama_index.core.vector_stores import FilterOperator, MetadataFilter, MetadataFilters
from llama_index.core.vector_stores.types import BasePydanticVectorStore
from llama_index.vector_stores.postgres import PGVectorStore
from sqlalchemy.engine import make_url

from corpus import handbook_documents, stable_node_id
from fakes import HashingEmbedding

ENV_VAR = "PGVECTOR_URL"
TABLE_PREFIX = "ai_extras_llamaindex"  # every table this section creates starts with it
EMBED_DIM = 256
HNSW = {"hnsw_m": 16, "hnsw_ef_construction": 64, "hnsw_ef_search": 40, "hnsw_dist_method": "vector_cosine_ops"}
_IDENTIFIER = re.compile(r"[a-z_][a-z0-9_]*")


def pg_urls(url: str) -> tuple[str, str]:
    """``postgresql://user:pw@host:port/db`` -> (psycopg2 URL, asyncpg URL), password kept."""
    base = make_url(url)
    if base.get_backend_name() != "postgresql":
        raise ValueError(f"not a Postgres URL: {base.render_as_string(hide_password=True)}")
    sync = base.set(drivername="postgresql+psycopg2").render_as_string(hide_password=False)
    async_ = base.set(drivername="postgresql+asyncpg").render_as_string(hide_password=False)
    return sync, async_


def table_name_for(suffix: str) -> str:
    """Our part of the table name; PGVectorStore adds ``data_`` in front."""
    name = f"{TABLE_PREFIX}_{suffix}".lower()
    if not _IDENTIFIER.fullmatch(name):  # match() with "$" would accept a trailing newline
        raise ValueError(f"unsafe table name {name!r}")
    if len(f"data_{name}") > 63:
        raise ValueError(f"data_{name} is longer than 63 bytes; Postgres would truncate it")
    return name


def physical_table(table: str) -> str:
    return f"data_{table}"


def open_store(url: str, table: str, embed_dim: int = EMBED_DIM) -> PGVectorStore:
    sync, async_ = pg_urls(url)
    return PGVectorStore.from_params(
        connection_string=sync,
        async_connection_string=async_,
        table_name=table,
        embed_dim=embed_dim,
        use_jsonb=True,  # JSONB metadata: filters run in SQL (index a key with indexed_metadata_keys)
        hnsw_kwargs=HNSW,
    )


def close_store(store: PGVectorStore) -> None:
    """``PGVectorStore.close`` is async and disposes both engines."""
    asyncio.run(store.close())


@contextmanager
def engine(url: str) -> Iterator[sqlalchemy.Engine]:
    eng = sqlalchemy.create_engine(pg_urls(url)[0])
    try:
        yield eng
    finally:
        eng.dispose()


def drop_table(url: str, table: str) -> None:
    with engine(url) as eng, eng.begin() as conn:
        conn.execute(sqlalchemy.text(f'DROP TABLE IF EXISTS "{physical_table(table)}"'))


def describe_table(url: str, table: str) -> dict[str, object]:
    """Row count, vector column type and index definitions, read from the catalog."""
    name = physical_table(table)
    with engine(url) as eng, eng.connect() as conn:
        rows = conn.execute(sqlalchemy.text(f'SELECT count(*) FROM "{name}"')).scalar_one()
        vector_type = conn.execute(
            sqlalchemy.text(
                "SELECT format_type(atttypid, atttypmod) FROM pg_attribute "
                "WHERE attrelid = CAST(:t AS regclass) AND attname = 'embedding'"
            ),
            {"t": name},
        ).scalar_one()
        indexes = conn.execute(sqlalchemy.text("SELECT indexdef FROM pg_indexes WHERE tablename = :t ORDER BY indexname"), {"t": name}).scalars().all()
    return {"rows": rows, "vector_type": vector_type, "hnsw": any("USING hnsw" in i for i in indexes)}


def ingestion_pipeline(store: BasePydanticVectorStore, docstore: SimpleDocumentStore) -> IngestionPipeline:
    return IngestionPipeline(
        transformations=[SentenceSplitter(chunk_size=128, chunk_overlap=16, id_func=stable_node_id), HashingEmbedding(dim=EMBED_DIM)],
        vector_store=store,
        docstore=docstore,
        docstore_strategy=DocstoreStrategy.UPSERTS,
    )


def search(store: PGVectorStore, query: str, *, team: str | None = None, top_k: int = 3) -> list[tuple[str, float]]:
    index = VectorStoreIndex.from_vector_store(store, embed_model=HashingEmbedding(dim=EMBED_DIM))
    filters = MetadataFilters(filters=[MetadataFilter(key="team", value=team, operator=FilterOperator.EQ)]) if team else None
    results = index.as_retriever(similarity_top_k=top_k, filters=filters).retrieve(query)
    return [(r.node.metadata["source"], round(r.score or 0.0, 4)) for r in results]


def demo(url: str, suffix: str) -> dict[str, object]:
    table = table_name_for(suffix)
    store = open_store(url, table)
    try:
        docstore = SimpleDocumentStore()
        pipeline = ingestion_pipeline(store, docstore)
        first = len(pipeline.run(documents=handbook_documents()))
        second = len(pipeline.run(documents=handbook_documents()))
        return {
            "table": physical_table(table),
            "first_run_nodes": first,
            "second_run_nodes": second,
            "catalog": describe_table(url, table),
            "refund_question": search(store, "How long can customers ask for a refund?"),
            "ops_only": search(store, "What happens when uptime is missed?", team="ops"),
        }
    finally:
        close_store(store)
        drop_table(url, table)


def main() -> None:
    url = os.environ.get(ENV_VAR)
    if not url:
        print(f"{ENV_VAR} is not set; skipping the pgvector demo (see README.md).")
        return
    for key, value in demo(url, f"demo_{os.getpid()}").items():
        print(f"{key:<17} {value}")


if __name__ == "__main__":
    main()
