"""Lesson 05 demo: load, split, embed, index, retrieve and answer with verified citations.

Author: Animesh Kumar Dubey

Runs fully in memory. The PGVector path is exercised by the integration tests
(``PGVECTOR_URL``) and by ``python -m lc_rag.pg_demo``.

Run: ``make run L=05``.
"""

from __future__ import annotations

from typing import Any

from langchain_core.embeddings import DeterministicFakeEmbedding

from lc_fakes import KeywordEmbeddings, RuleChatModel, grounded_answer_responder
from lc_fakes.corpus import HANDBOOK_DIR
from lc_fakes.report import print_report
from lc_rag.chain import cited_answer_chain
from lc_rag.indexing import handbook_chunks, memory_store
from lc_rag.loaders import MarkdownFolderLoader
from lc_rag.splitting import hard_token_windows, recursive_char_split, token_aware_split

QUESTIONS = [
    "How many business days until an approved refund is paid?",
    "What is the time to live for cached catalog entries?",
    "Who approves direct production access?",
    "What is the office wifi password?",
]


def run_demo() -> dict[str, Any]:
    docs = list(MarkdownFolderLoader(HANDBOOK_DIR).lazy_load())
    refunds = [d for d in docs if d.metadata["doc_id"] == "refunds"]
    chunks = handbook_chunks()

    store = memory_store(chunks, KeywordEmbeddings())
    hits = store.similarity_search_with_score("refund approval by a manager", k=3)
    random_store = memory_store(chunks, DeterministicFakeEmbedding(size=256))
    random_hits = random_store.similarity_search("refund approval by a manager", k=3)

    retriever = store.as_retriever(search_kwargs={"k": 3})
    chain = cited_answer_chain(retriever, RuleChatModel(responder=grounded_answer_responder))
    answers = chain.batch(QUESTIONS)

    filtered = store.similarity_search("days", k=3, filter=lambda d: d.metadata["doc_id"] == "data-retention")
    return {
        "loaded": [d.metadata["source"] for d in docs],
        "recursive_char_chunks_refunds": len(recursive_char_split(refunds)),
        "token_aware_chunks_refunds": len(token_aware_split(refunds)),
        "hard_token_windows": hard_token_windows("Refunds above 500 dollars need approval from a support manager before they are paid."),
        "section_chunks": len(chunks),
        "first_chunk": chunks[0].page_content,
        "keyword_embedding_hits": [[d.id, round(score, 3)] for d, score in hits],
        "random_embedding_hits": [d.id for d in random_hits],
        "filtered_search": [d.id for d in filtered],
        "answers": [{k: a[k] for k in ("question", "answer", "citations", "unsupported_citations", "sources")} for a in answers],
    }


def main() -> None:
    print_report("Lesson 05: RAG", run_demo())


if __name__ == "__main__":
    main()
