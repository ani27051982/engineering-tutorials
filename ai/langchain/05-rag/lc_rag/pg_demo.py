"""Lesson 05, PGVector path: the same cited-answer chain on Postgres + pgvector.

Author: Animesh Kumar Dubey

Needs ``PGVECTOR_URL`` (for example ``postgresql://postgres@127.0.0.1:5433/ai``) pointing at a
database where ``CREATE EXTENSION vector`` has been run. Without it the demo prints a skip line,
so ``make run-all`` works offline. It creates a uniquely named ``langchain_`` table and drops it.

Run: ``PGVECTOR_URL=... make run L=05``.
"""

from __future__ import annotations

import os
import uuid
from typing import Any

from lc_fakes import KeywordEmbeddings, RuleChatModel, grounded_answer_responder
from lc_fakes.report import print_report
from lc_rag.chain import cited_answer_chain
from lc_rag.indexing import TABLE_PREFIX, close_engine, handbook_chunks, index_into_pg, pg_engine, pg_store


def run_pg_demo(url: str) -> dict[str, Any]:
    embeddings = KeywordEmbeddings()
    engine = pg_engine(url)
    table = f"{TABLE_PREFIX}rag_demo_{uuid.uuid4().hex[:8]}"
    try:
        store = pg_store(engine, table, embeddings, vector_size=embeddings.size)
        chunks = handbook_chunks()
        index_into_pg(store, chunks)
        index_into_pg(store, chunks)  # idempotent: same ids, still 24 rows
        hits = store.similarity_search_with_score("refund approval by a manager", k=3)
        chain = cited_answer_chain(store.as_retriever(search_kwargs={"k": 3}), RuleChatModel(responder=grounded_answer_responder))
        result = chain.invoke("How many business days until an approved refund is paid?")
        filtered = store.similarity_search("days", k=3, filter={"doc_id": {"$eq": "data-retention"}})
        return {
            "table": "langchain_rag_demo_<random>",
            "pg_hits_cosine_distance": [[d.metadata["chunk_id"], round(score, 3)] for d, score in hits],
            "pg_answer": result["answer"],
            "pg_citations": result["citations"],
            "pg_filtered": sorted(d.metadata["chunk_id"] for d in filtered),
        }
    finally:
        engine.drop_table(table)
        close_engine(engine)


def main() -> None:
    url = os.environ.get("PGVECTOR_URL")
    if not url:
        print("== Lesson 05: RAG on PGVector ==\nskipped: set PGVECTOR_URL to run against Postgres + pgvector")
        return
    print_report("Lesson 05: RAG on PGVector", run_pg_demo(url))


if __name__ == "__main__":
    main()
