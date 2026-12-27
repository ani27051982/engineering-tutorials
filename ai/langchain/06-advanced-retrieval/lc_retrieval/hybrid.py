"""Hybrid retrieval: BM25 keyword search + vector search, merged with reciprocal rank fusion.

Author: Animesh Kumar Dubey

Vector search is good at paraphrase and weak at exact tokens (error codes, command names,
ids); keyword search is the opposite. Run both and fuse the *rankings*. Scores from different
retrievers live on different scales (BM25 is unbounded, cosine is -1..1), so do not add them;
reciprocal rank fusion only uses positions: ``score(d) = sum_i w_i / (k + rank_i(d))``.

``BM25Retriever`` lives in ``langchain-community`` (and needs ``rank_bm25``); this small
implementation keeps the lesson dependency-free and shows the formula.
"""

from __future__ import annotations

import math
from collections import Counter
from collections.abc import Sequence

from langchain_core.callbacks import CallbackManagerForRetrieverRun
from langchain_core.documents import Document
from langchain_core.retrievers import BaseRetriever
from pydantic import PrivateAttr

from lc_fakes import content_words


class BM25Retriever(BaseRetriever):
    """Okapi BM25 over stemmed content words. ``k1`` saturates term frequency, ``b`` normalises length."""

    docs: list[Document]
    k: int = 4
    k1: float = 1.5
    b: float = 0.75

    _tokens: list[list[str]] = PrivateAttr()
    _df: Counter[str] = PrivateAttr()
    _avg_len: float = PrivateAttr()

    def model_post_init(self, context: object, /) -> None:
        self._tokens = [content_words(d.page_content) for d in self.docs]
        self._df = Counter(word for tokens in self._tokens for word in set(tokens))
        self._avg_len = sum(map(len, self._tokens)) / max(len(self._tokens), 1)

    def scores(self, query: str) -> list[float]:
        n = len(self.docs)
        query_words = content_words(query)
        result = []
        for tokens in self._tokens:
            tf = Counter(tokens)
            score = 0.0
            for word in query_words:
                if word not in tf:
                    continue
                idf = math.log(1 + (n - self._df[word] + 0.5) / (self._df[word] + 0.5))
                norm = tf[word] + self.k1 * (1 - self.b + self.b * len(tokens) / self._avg_len)
                score += idf * tf[word] * (self.k1 + 1) / norm
            result.append(score)
        return result

    def _get_relevant_documents(self, query: str, *, run_manager: CallbackManagerForRetrieverRun) -> list[Document]:
        scores = self.scores(query)
        ranked = sorted(range(len(self.docs)), key=lambda i: (-scores[i], i))
        return [self.docs[i] for i in ranked if scores[i] > 0][: self.k]


def doc_key(doc: Document) -> str:
    """What makes two results the same document. ``Document.id`` is optional, and using
    ``str(None)`` as the key would merge every document without an id into one."""
    return doc.id if doc.id is not None else doc.page_content


def reciprocal_rank_fusion(rankings: Sequence[Sequence[Document]], weights: Sequence[float] | None = None, c: int = 60, k: int = 4) -> list[Document]:
    """Fuse ranked lists by position. ``c=60`` is the constant from the original RRF paper.

    A larger ``c`` flattens the curve (rank 1 and rank 5 count almost the same); a smaller one
    lets the top of each list dominate. Ties are broken by first appearance, for determinism.
    """
    weights = weights or [1.0] * len(rankings)
    scores: dict[str, float] = {}
    first_seen: dict[str, tuple[int, Document]] = {}
    for weight, ranking in zip(weights, rankings, strict=True):
        for rank, doc in enumerate(ranking, start=1):
            key = doc_key(doc)
            scores[key] = scores.get(key, 0.0) + weight / (c + rank)
            first_seen.setdefault(key, (len(first_seen), doc))
    ordered = sorted(scores, key=lambda key: (-scores[key], first_seen[key][0]))
    return [first_seen[key][1] for key in ordered[:k]]


class HybridRetriever(BaseRetriever):
    """Run every retriever, fuse with RRF."""

    retrievers: list[BaseRetriever]
    weights: list[float] | None = None
    k: int = 4

    def _get_relevant_documents(self, query: str, *, run_manager: CallbackManagerForRetrieverRun) -> list[Document]:
        rankings = [r.invoke(query, config={"callbacks": run_manager.get_child()}) for r in self.retrievers]
        return reciprocal_rank_fusion(rankings, self.weights, k=self.k)
