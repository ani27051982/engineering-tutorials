"""Lesson 06 demo: multi-query, reranking, parent documents, hybrid search with RRF, and MMR.

Author: Animesh Kumar Dubey

Builds on lesson 05's loader, splitter and in-memory index. Run: ``make run L=06``.
"""

from __future__ import annotations

from typing import Any

from lc_fakes import KeywordEmbeddings, RuleChatModel, query_rewrite_responder
from lc_fakes.corpus import HANDBOOK_DIR
from lc_fakes.report import print_report
from lc_rag.indexing import handbook_chunks, memory_store
from lc_rag.loaders import MarkdownFolderLoader
from lc_retrieval.hybrid import BM25Retriever, HybridRetriever
from lc_retrieval.mmr import store_with_duplicates, top_k_vs_mmr
from lc_retrieval.multi_query import MultiQueryRetriever, query_generator
from lc_retrieval.parent_document import build_parent_retriever
from lc_retrieval.rerank import LexicalReranker, RerankingRetriever


def _ids(docs: list[Any]) -> list[str]:
    return [str(d.id) for d in docs]


def run_demo() -> dict[str, Any]:
    embeddings = KeywordEmbeddings()
    chunks = handbook_chunks()
    store = memory_store(chunks, embeddings)

    money_back = "How long until I get my money back?"
    base = store.as_retriever(search_kwargs={"k": 2})
    generator = query_generator(RuleChatModel(responder=query_rewrite_responder))
    multi = MultiQueryRetriever(base=base, generator=generator)

    big_refund = "Who must approve a large refund?"
    wide = store.as_retriever(search_kwargs={"k": 8})
    reranked = RerankingRetriever(base=wide, reranker=LexicalReranker(top_n=3)).invoke(big_refund)

    parents = build_parent_retriever(list(MarkdownFolderLoader(HANDBOOK_DIR).lazy_load()), embeddings, k=2)
    session = "How long is a break glass session?"

    bm25 = BM25Retriever(docs=chunks, k=3)
    vector = store.as_retriever(search_kwargs={"k": 3})
    hybrid = HybridRetriever(retrievers=[bm25, vector], k=3)
    sev1 = "What is a SEV1?"
    error_429 = "Explain error 429"

    duplicates = store_with_duplicates(chunks, embeddings)
    refund_days = "How many days until refunds are paid?"
    plain, mmr_08 = top_k_vs_mmr(duplicates, refund_days, lambda_mult=0.8)
    _, mmr_05 = top_k_vs_mmr(duplicates, refund_days, lambda_mult=0.5)

    return {
        "rewrites": generator.invoke({"question": money_back}),
        "vector_only": _ids(base.invoke(money_back)),
        "multi_query": _ids(multi.invoke(money_back)),
        "before_rerank_top4": _ids(wide.invoke(big_refund))[:4],
        "after_rerank": [[d.id, d.metadata["relevance_score"]] for d in reranked],
        "parent_child_hits": _ids(parents.children.similarity_search(session, k=3)),
        "parent_documents": [d.metadata["doc_id"] for d in parents.invoke(session)],
        "sev1_vector": _ids(vector.invoke(sev1)),
        "sev1_bm25": _ids(bm25.invoke(sev1)),
        "sev1_hybrid_rrf": _ids(hybrid.invoke(sev1)),
        "error_429_vector": _ids(vector.invoke(error_429)),
        "error_429_hybrid_rrf": _ids(hybrid.invoke(error_429)),
        "top_k_with_duplicates": plain,
        "mmr_lambda_0_8": mmr_08,
        "mmr_lambda_0_5": mmr_05,
    }


def main() -> None:
    print_report("Lesson 06: advanced retrieval", run_demo())


if __name__ == "__main__":
    main()
