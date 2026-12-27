"""A cited-answer RAG chain: retrieve, format context with ids, answer, verify citations.

Author: Animesh Kumar Dubey

Citations are only worth something if you check them. The chain parses ``[chunk_id]`` markers
out of the answer and compares them with what was actually retrieved: a citation of a chunk
the model never saw is a hallucination, and the answer is flagged (not silently trusted).
"""

from __future__ import annotations

import re
from collections.abc import Sequence
from typing import Any

from langchain_core.documents import Document
from langchain_core.language_models import BaseChatModel
from langchain_core.output_parsers import StrOutputParser
from langchain_core.prompts import ChatPromptTemplate
from langchain_core.retrievers import BaseRetriever
from langchain_core.runnables import Runnable, RunnableLambda, RunnablePassthrough

RAG_PROMPT = ChatPromptTemplate.from_messages(
    [
        (
            "system",
            "Answer the question using only the context. Cite the chunk id in square brackets "
            "after the sentence you used, for example [refunds#1]. If the context does not "
            "contain the answer, say you don't know.",
        ),
        ("human", "Context:\n{context}\n\nQuestion: {question}"),
    ]
)

#: ``[refunds#1]``, but also ``[refunds#1, SLA_policy#2]``: ids come from file names, and models put
#: several into one bracket. A citation the pattern misses is never checked.
_BRACKET = re.compile(r"\[([^\[\]]*#\d[^\[\]]*)\]")
_CHUNK_ID = re.compile(r"[^\s,;]+#\d+")


def chunk_id(doc: Document) -> str:
    return str(doc.metadata.get("chunk_id") or doc.id)


def format_context(docs: Sequence[Document]) -> str:
    """``[chunk_id] text`` per line: the ids are what the model cites."""
    return "\n".join(f"[{chunk_id(d)}] {d.page_content}" for d in docs)


def verify(state: dict[str, Any]) -> dict[str, Any]:
    retrieved = [chunk_id(d) for d in state["docs"]]
    cited = list(dict.fromkeys(i for group in _BRACKET.findall(state["answer"]) for i in _CHUNK_ID.findall(group)))
    return {
        "question": state["question"],
        "answer": state["answer"],
        "citations": cited,
        "unsupported_citations": [c for c in cited if c not in retrieved],
        "retrieved": retrieved,
        "sources": sorted({str(d.metadata.get("source")) for d in state["docs"] if chunk_id(d) in cited}),
    }


def cited_answer_chain(retriever: BaseRetriever | Runnable[str, list[Document]], model: BaseChatModel) -> Runnable[str, dict[str, Any]]:
    """question -> ``{question, answer, citations, unsupported_citations, retrieved, sources}``.

    The retrieved documents are kept in the state (``docs``) instead of being formatted away,
    so the verifier and the caller can see exactly what the model was given.
    """
    answer = (
        RunnablePassthrough.assign(context=lambda s: format_context(s["docs"]))
        | RAG_PROMPT
        | model
        | StrOutputParser()
    )
    return (
        {"question": RunnablePassthrough(), "docs": retriever}
        | RunnablePassthrough.assign(answer=answer)
        | RunnableLambda(verify)
    ).with_config(run_name="cited_answer")
