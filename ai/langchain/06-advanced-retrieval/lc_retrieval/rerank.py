"""Reranking: fetch many candidates cheaply, then reorder them with a better (slower) scorer.

Author: Animesh Kumar Dubey

Vector search compares a query vector with document vectors computed independently. A
reranker (a cross-encoder such as Cohere Rerank or bge-reranker) reads query and document
*together* and scores relevance much better, but it is too slow to run over the whole corpus.
So: retrieve top ``fetch_k`` by vectors, rerank, keep ``top_n``.

:class:`LexicalReranker` is a deterministic STAND-IN for a cross-encoder: it scores the
fraction of the query's content words that a document contains, weighted by how rare each word
is in the candidate set, matching words on a 5-letter prefix so "approve" meets "approval". It
implements LangChain's ``BaseDocumentCompressor`` interface, the
same one real reranker integrations implement, so swapping it out is one line.
"""

from __future__ import annotations

import math
from collections.abc import Sequence

from langchain_core.callbacks import CallbackManagerForRetrieverRun, Callbacks
from langchain_core.documents import BaseDocumentCompressor, Document
from langchain_core.retrievers import BaseRetriever

from lc_fakes import content_words


def _terms(text: str) -> set[str]:
    return {word[:5] for word in content_words(text)}


class LexicalReranker(BaseDocumentCompressor):
    """Score = sum of IDF of query terms found in the document / sum of IDF of all query terms."""

    top_n: int = 3

    def compress_documents(self, documents: Sequence[Document], query: str, callbacks: Callbacks | None = None) -> Sequence[Document]:
        wanted = _terms(query)
        doc_words = [_terms(d.page_content) for d in documents]
        n = len(documents)
        idf = {w: math.log(1 + n / (1 + sum(w in words for words in doc_words))) for w in wanted}
        total = sum(idf.values()) or 1.0
        scored = []
        for index, (doc, words) in enumerate(zip(documents, doc_words, strict=True)):
            score = sum(idf[w] for w in wanted & words) / total
            # Copy, never mutate: the same Document object may be cached or shared with a store.
            scored.append((score, -index, Document(page_content=doc.page_content, metadata={**doc.metadata, "relevance_score": round(score, 4)}, id=doc.id)))
        scored.sort(key=lambda item: (item[0], item[1]), reverse=True)  # ties keep the original rank
        return [doc for _, _, doc in scored[: self.top_n]]


class RerankingRetriever(BaseRetriever):
    """Base retriever fetches ``fetch_k`` candidates; the compressor keeps the best ``top_n``."""

    base: BaseRetriever
    reranker: BaseDocumentCompressor

    def _get_relevant_documents(self, query: str, *, run_manager: CallbackManagerForRetrieverRun) -> list[Document]:
        candidates = self.base.invoke(query, config={"callbacks": run_manager.get_child()})
        return list(self.reranker.compress_documents(candidates, query, callbacks=run_manager.get_child()))
