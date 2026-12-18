"""Maximal marginal relevance (MMR): relevant *and* different from what is already selected.

Author: Animesh Kumar Dubey

Real corpora are full of near-duplicates (the same policy pasted into an FAQ, a macro and a
wiki page). Plain top-k then spends the whole context window on one fact. MMR picks greedily:
``lambda_mult * sim(query, d) - (1 - lambda_mult) * max sim(d, already picked)``.
``lambda_mult=1`` is plain similarity search, ``0`` is maximum diversity. ``fetch_k`` is the
candidate pool MMR chooses from; it must be well above ``k`` or there is nothing to diversify.
"""

from __future__ import annotations

from collections.abc import Sequence

from langchain_core.documents import Document
from langchain_core.embeddings import Embeddings
from langchain_core.vectorstores import InMemoryVectorStore

#: Copies of the refund-processing fact, as they appear in a support FAQ and in reply macros.
NEAR_DUPLICATES = [
    Document(
        id="faq#0",
        page_content="Refund FAQ - Processing: Approved refunds are paid back to the original payment method within 5 business days.",
        metadata={"chunk_id": "faq#0", "doc_id": "faq", "source": "faq.md"},
    ),
    Document(
        id="macros#0",
        page_content="Support macros - Refund processing: Approved refunds are paid back to the original payment method within 5 business days.",
        metadata={"chunk_id": "macros#0", "doc_id": "macros", "source": "macros.md"},
    ),
]


def store_with_duplicates(chunks: Sequence[Document], embeddings: Embeddings) -> InMemoryVectorStore:
    store = InMemoryVectorStore(embedding=embeddings)
    docs = list(chunks) + NEAR_DUPLICATES
    store.add_documents(docs, ids=[str(d.id) for d in docs])
    return store


def top_k_vs_mmr(store: InMemoryVectorStore, query: str, k: int = 3, fetch_k: int = 10, lambda_mult: float = 0.5) -> tuple[list[str], list[str]]:
    plain = store.similarity_search(query, k=k)
    diverse = store.max_marginal_relevance_search(query, k=k, fetch_k=fetch_k, lambda_mult=lambda_mult)
    return [str(d.id) for d in plain], [str(d.id) for d in diverse]
