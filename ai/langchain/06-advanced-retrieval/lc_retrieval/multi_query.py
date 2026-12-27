"""Multi-query retrieval: let a model rephrase the question, search with every phrasing, merge.

Author: Animesh Kumar Dubey

Users do not use the corpus's vocabulary ("money back" vs "refund"). Embeddings bridge some of
that gap; a model that rewrites the query bridges more. Cost: one extra LLM call and N searches
per question, so cache it (lesson 07) and cap N.

LangChain 0.x shipped ``MultiQueryRetriever`` in ``langchain.retrievers``; in 1.x the classic
retrievers moved to the separate ``langchain-classic`` package. The pattern is small enough to
own, and owning it lets you choose the merge (here: first-seen order, deduplicated by id).
"""

from __future__ import annotations

from langchain_core.callbacks import CallbackManagerForRetrieverRun
from langchain_core.documents import Document
from langchain_core.language_models import BaseChatModel
from langchain_core.output_parsers import StrOutputParser
from langchain_core.prompts import ChatPromptTemplate
from langchain_core.retrievers import BaseRetriever
from langchain_core.runnables import Runnable, RunnableLambda

from lc_retrieval.hybrid import doc_key

REWRITE_PROMPT = ChatPromptTemplate.from_messages(
    [
        ("system", "Write 3 alternative search queries for the question, one per line, using the vocabulary of an engineering handbook."),
        ("human", "Question: {question}"),
    ]
)


def query_generator(model: BaseChatModel, max_queries: int = 3) -> Runnable[dict[str, str], list[str]]:
    """prompt -> model -> one query per non-empty line (capped: models ignore "3")."""
    return (
        REWRITE_PROMPT
        | model
        | StrOutputParser()
        | RunnableLambda(lambda text: [line.strip() for line in text.splitlines() if line.strip()][:max_queries])
    )


class MultiQueryRetriever(BaseRetriever):
    """Search with the original question plus generated variants; union, deduplicated by id."""

    base: BaseRetriever
    generator: Runnable[dict[str, str], list[str]]
    include_original: bool = True

    def _get_relevant_documents(self, query: str, *, run_manager: CallbackManagerForRetrieverRun) -> list[Document]:
        # Child callbacks: the rewrite and each search appear nested under this retriever in traces.
        variants = self.generator.invoke({"question": query}, config={"callbacks": run_manager.get_child()})
        queries = ([query] if self.include_original else []) + [v for v in variants if v != query]
        merged: dict[str, Document] = {}
        for q in queries:
            for doc in self.base.invoke(q, config={"callbacks": run_manager.get_child()}):
                merged.setdefault(doc_key(doc), doc)
        return list(merged.values())
