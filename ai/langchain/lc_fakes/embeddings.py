"""A deterministic embedding model that keeps meaning (STAND-IN for a real embedding model).

Author: Animesh Kumar Dubey

LangChain ships ``DeterministicFakeEmbedding``: it seeds a random generator with the SHA-256 of
the text, so the same text always gets the same vector, but two texts that share words are no
closer than two unrelated texts. That is perfect for testing plumbing (ids, metadata, filters,
round trips through Postgres) and useless for testing retrieval quality.

``KeywordEmbeddings`` is a hashed bag of content words: lower-case, drop stop words, strip a
few English suffixes, hash each word into one of ``size`` (512) buckets with SHA-256 (never Python's
``hash()``, which is salted per process), weight by ``1 + log(tf)`` and L2-normalise. Texts that
share content words get a high cosine similarity, texts that do not get roughly zero. It has no
notion of synonyms ("refund" and "money back" are unrelated to it), which lesson 06 uses on
purpose to show why multi-query retrieval exists.

It also ignores tokens that contain a digit ("429", "sev1", "v2"). That is a caricature of a real
weakness: dense embedding models blur exact identifiers such as error codes, ticket numbers and
versions. Lesson 06 shows keyword search (BM25) catching what the vectors miss.
"""

from __future__ import annotations

import hashlib
import math
import re

from langchain_core.embeddings import Embeddings
from pydantic import BaseModel

STOP_WORDS = frozenset(
    """a an and are as at be by can do does for from has have how i in is it its of on or our
    should the their there this to was we what when where which who why will with within you
    your after before must may any all per not no than then into over under about my me get""".split()
)


def stem(word: str) -> str:
    """Very small suffix stripper: 'deploys', 'deployed', 'deploying' -> 'deploy'; 'days' -> 'day'.

    Keeps at least three letters and never strips the 's' of '-ss' ('business', 'access').
    """
    for suffix in ("ing", "ed", "s"):
        if word.endswith(suffix) and len(word) - len(suffix) >= 3:
            if suffix == "s" and word.endswith("ss"):
                continue
            return word[: -len(suffix)]
    return word


def content_words(text: str) -> list[str]:
    """Lower-cased, stemmed words of ``text`` without stop words, in order."""
    words = re.findall(r"[a-z0-9]+", text.lower())
    return [stem(w) for w in words if w not in STOP_WORDS]


class KeywordEmbeddings(BaseModel, Embeddings):
    """Hashed bag-of-words embeddings. Deterministic across processes, machines and Python versions."""

    size: int = 512

    def _bucket(self, word: str) -> int:
        return int.from_bytes(hashlib.sha256(word.encode("utf-8")).digest()[:4], "big") % self.size

    def _embed(self, text: str) -> list[float]:
        counts: dict[int, int] = {}
        for word in content_words(text):
            if any(ch.isdigit() for ch in word):
                continue
            bucket = self._bucket(word)
            counts[bucket] = counts.get(bucket, 0) + 1
        if not counts:
            # A text with no content words still needs a non-zero vector: cosine similarity
            # divides by the norm, and a zero vector turns every score into NaN.
            counts[self._bucket("<empty>")] = 1
        vector = [0.0] * self.size
        for bucket, tf in counts.items():
            vector[bucket] = 1.0 + math.log(tf)
        norm = math.sqrt(sum(v * v for v in vector))
        return [v / norm for v in vector]

    def embed_documents(self, texts: list[str]) -> list[list[float]]:
        return [self._embed(t) for t in texts]

    def embed_query(self, text: str) -> list[float]:
        return self._embed(text)
