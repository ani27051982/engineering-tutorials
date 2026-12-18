"""Parent-document retrieval: search small chunks, return the larger document they came from.

Author: Animesh Kumar Dubey

Small chunks embed precisely (one idea per vector) but carry too little context to answer
from; large chunks carry context but embed vaguely. Index small *children* for matching, keep
the *parents* in a key-value store, and return parents. The trade-off is prompt size: k parents
can be many times larger than k children, so cap k and watch the token budget.
"""

from __future__ import annotations

from collections.abc import Sequence

from langchain_core.callbacks import CallbackManagerForRetrieverRun
from langchain_core.documents import Document
from langchain_core.embeddings import Embeddings
from langchain_core.retrievers import BaseRetriever
from langchain_core.stores import InMemoryStore
from langchain_core.vectorstores import InMemoryVectorStore, VectorStore

from lc_rag.splitting import markdown_sections, token_aware_split


class ParentDocumentRetriever(BaseRetriever):
    """Vector search over children; map hits to ``parent_id``; return unique parents in rank order."""

    children: VectorStore
    parents: InMemoryStore
    k: int = 2
    child_k: int = 6

    def _get_relevant_documents(self, query: str, *, run_manager: CallbackManagerForRetrieverRun) -> list[Document]:
        parent_ids: list[str] = []
        for child in self.children.similarity_search(query, k=self.child_k):
            parent_id = child.metadata["parent_id"]
            if parent_id not in parent_ids:
                parent_ids.append(parent_id)
        found = self.parents.mget(parent_ids[: self.k])
        return [doc for doc in found if doc is not None]


def build_parent_retriever(parents: Sequence[Document], embeddings: Embeddings, child_tokens: int = 16, k: int = 2) -> ParentDocumentRetriever:
    """Split each parent into token-sized children that remember their ``parent_id``.

    Children are cut from heading-prefixed sections, not from the raw file. Cutting the raw
    Markdown produces children such as ``"## Rollback"``: one word, an extreme embedding that
    matches unrelated queries. Every child should carry enough context to be matched on.
    """
    store = InMemoryStore()
    store.mset([(p.metadata["doc_id"], p) for p in parents])
    children = []
    for parent in parents:
        sections = markdown_sections([parent])
        for index, child in enumerate(token_aware_split(sections, max_tokens=child_tokens, overlap=0)):
            heading = f"{child.metadata['title']} - {child.metadata['section']}"
            if not child.page_content.startswith(heading):
                # A section longer than one child: repeat its heading on every piece.
                child.page_content = f"{heading}: {child.page_content}"
            child.metadata["parent_id"] = parent.metadata["doc_id"]
            child.id = f"{parent.metadata['doc_id']}/child{index}"
            children.append(child)
    vectors = InMemoryVectorStore(embedding=embeddings)
    vectors.add_documents(children, ids=[c.id for c in children])
    return ParentDocumentRetriever(children=vectors, parents=store, k=k)
