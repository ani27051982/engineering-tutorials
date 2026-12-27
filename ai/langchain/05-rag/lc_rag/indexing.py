"""Embeddings and vector stores: ``InMemoryVectorStore`` and PGVector (``langchain-postgres``).

Author: Animesh Kumar Dubey

Both stores implement the same ``VectorStore`` interface (``add_documents``,
``similarity_search``, ``as_retriever``...), so the RAG chain does not care which one it gets.
What differs, and bites in production:

* Score direction. ``InMemoryVectorStore.similarity_search_with_score`` returns cosine
  *similarity* (higher is better); ``PGVectorStore`` returns cosine *distance* (lower is
  better). A score threshold copied from one to the other silently inverts.
* Ids. Re-indexing with random ids duplicates every chunk. Derive ids from content identity
  (here ``doc_id#n``) and upsert. PGVectorStore's id column is a UUID, so map the readable id
  through ``uuid5`` (same input, same UUID, on every machine).
* Filtering. ``InMemoryVectorStore`` filters with a Python callable over ``Document``;
  PGVectorStore filters with a Mongo-style dict, and only on columns declared as
  ``metadata_columns`` when the table was created.
"""

from __future__ import annotations

import asyncio
import uuid
from collections.abc import Sequence

from langchain_core.documents import Document
from langchain_core.embeddings import Embeddings
from langchain_core.vectorstores import InMemoryVectorStore
from langchain_postgres import Column, PGEngine, PGVectorStore

from lc_fakes.corpus import HANDBOOK_DIR
from lc_rag.loaders import MarkdownFolderLoader
from lc_rag.splitting import markdown_sections

#: Every table this section creates starts with this prefix, so sections never collide.
TABLE_PREFIX = "langchain_"


def handbook_chunks() -> list[Document]:
    """Load the handbook and split it into one chunk per section (24 chunks)."""
    return markdown_sections(list(MarkdownFolderLoader(HANDBOOK_DIR).lazy_load()))


def memory_store(chunks: Sequence[Document], embeddings: Embeddings) -> InMemoryVectorStore:
    store = InMemoryVectorStore(embedding=embeddings)
    store.add_documents(list(chunks), ids=[c.metadata["chunk_id"] for c in chunks])
    return store


def stable_uuid(chunk_id: str) -> str:
    """Readable chunk id -> deterministic UUID for a UUID primary key."""
    return str(uuid.uuid5(uuid.NAMESPACE_URL, f"handbook:{chunk_id}"))


def async_driver_url(url: str) -> str:
    """``PGEngine`` uses SQLAlchemy's async engine: pick the psycopg 3 driver explicitly.

    What a plain ``postgresql://`` URL loads depends on the SQLAlchemy version: psycopg2 before
    2.1 (it has no async support), psycopg 3 since 2.1. ``postgres://``, which some hosting
    providers hand out, is not accepted by any version.
    """
    for prefix in ("postgresql+psycopg://", "postgresql://", "postgres://"):
        if url.startswith(prefix):
            return "postgresql+psycopg://" + url[len(prefix):]
    raise ValueError(f"not a PostgreSQL URL: {url}")


def pg_engine(url: str) -> PGEngine:
    return PGEngine.from_connection_string(async_driver_url(url))


def close_engine(engine: PGEngine) -> None:
    """Dispose the connection pool (``close`` is async; run it to completion from sync code)."""
    asyncio.run(engine.close())


def pg_store(engine: PGEngine, table: str, embeddings: Embeddings, vector_size: int) -> PGVectorStore:
    """Create the table (``doc_id`` as a real, filterable column) and open a store on it."""
    if not table.startswith(TABLE_PREFIX):
        raise ValueError(f"table names in this section must start with {TABLE_PREFIX!r}")
    engine.init_vectorstore_table(
        table, vector_size, metadata_columns=[Column("doc_id", "TEXT")], overwrite_existing=True
    )
    return PGVectorStore.create_sync(
        engine=engine, embedding_service=embeddings, table_name=table, metadata_columns=["doc_id"]
    )


def index_into_pg(store: PGVectorStore, chunks: Sequence[Document]) -> list[str]:
    """Upsert: the same chunks always map to the same UUIDs, so re-running does not duplicate."""
    return store.add_documents(list(chunks), ids=[stable_uuid(c.metadata["chunk_id"]) for c in chunks])
