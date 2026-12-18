"""Lesson 02: VectorStoreIndex, retrievers, response synthesizers, persistence.

Author: Animesh Kumar Dubey

A query engine is three parts you can test separately:

1. a **retriever** (query -> scored nodes), here ``VectorIndexRetriever`` with
   ``similarity_top_k`` and optional metadata filters;
2. optional **node postprocessors** (lesson 03);
3. a **response synthesizer** (nodes + query -> answer), whose ``response_mode``
   decides how many LLM calls are made and what each prompt contains.

Offline stand-ins: ``fakes.HashingEmbedding`` for the embedding model,
``fakes.RuleLLM`` (answers with the context sentence that best matches the query)
and LlamaIndex's own ``MockLLM`` (echoes the prompt, useful to see what was sent).
"""

from __future__ import annotations

from pathlib import Path

from llama_index.core import StorageContext, VectorStoreIndex, load_index_from_storage
from llama_index.core.llms import LLM, MockLLM
from llama_index.core.node_parser import SentenceSplitter
from llama_index.core.query_engine import RetrieverQueryEngine
from llama_index.core.response_synthesizers import BaseSynthesizer, ResponseMode, get_response_synthesizer
from llama_index.core.response_synthesizers.no_text import NoText
from llama_index.core.retrievers import VectorIndexRetriever
from llama_index.core.schema import NodeWithScore
from llama_index.core.vector_stores import FilterOperator, MetadataFilter, MetadataFilters

from corpus import handbook_documents, stable_node_id
from fakes import HashingEmbedding, RuleLLM


def build_index(embed_model: HashingEmbedding | None = None) -> VectorStoreIndex:
    """Embed the handbook into an in-memory vector index (pass embed_model explicitly)."""
    return VectorStoreIndex.from_documents(
        handbook_documents(),
        embed_model=embed_model or HashingEmbedding(),
        transformations=[SentenceSplitter(chunk_size=128, chunk_overlap=16, id_func=stable_node_id)],
    )


def team_filter(team: str) -> MetadataFilters:
    return MetadataFilters(filters=[MetadataFilter(key="team", value=team, operator=FilterOperator.EQ)])


def retrieve(index: VectorStoreIndex, query: str, *, top_k: int = 3, team: str | None = None) -> list[NodeWithScore]:
    retriever = VectorIndexRetriever(index=index, similarity_top_k=top_k, filters=team_filter(team) if team else None)
    return retriever.retrieve(query)


def ranked_sources(results: list[NodeWithScore]) -> list[tuple[str, float]]:
    return [(r.node.metadata["source"], round(r.score or 0.0, 4)) for r in results]


def synthesizer(llm: LLM, mode: ResponseMode = ResponseMode.COMPACT, streaming: bool = False) -> BaseSynthesizer:
    """``get_response_synthesizer`` with one fix: for ``NO_TEXT`` the factory drops the
    ``llm`` argument, and the synthesizer then resolves ``Settings.llm`` (OpenAI by
    default). Building ``NoText`` directly keeps the LLM we were given."""
    if mode == ResponseMode.NO_TEXT:
        return NoText(llm=llm, streaming=streaming)
    return get_response_synthesizer(llm=llm, response_mode=mode, streaming=streaming)


def query_engine(index: VectorStoreIndex, llm: LLM, mode: ResponseMode = ResponseMode.COMPACT, top_k: int = 3, streaming: bool = False) -> RetrieverQueryEngine:
    """Retriever and synthesizer wired explicitly, so nothing falls back to Settings."""
    return RetrieverQueryEngine(
        retriever=VectorIndexRetriever(index=index, similarity_top_k=top_k),
        response_synthesizer=synthesizer(llm, mode, streaming),
    )


def llm_calls_per_mode(index: VectorStoreIndex, query: str) -> dict[str, int]:
    """How many LLM calls each response mode makes for the same three nodes."""
    counts = {}
    for mode in (ResponseMode.COMPACT, ResponseMode.REFINE, ResponseMode.TREE_SUMMARIZE, ResponseMode.NO_TEXT):
        llm = RuleLLM()
        query_engine(index, llm, mode).query(query)
        counts[mode.value] = len(llm.calls)
    return counts


def persist_and_reload(index: VectorStoreIndex, directory: Path) -> VectorStoreIndex:
    """Persist to disk and load it back. The embedding model is not persisted:
    pass the same one again, or queries are embedded with a different model."""
    index.storage_context.persist(persist_dir=str(directory))
    storage = StorageContext.from_defaults(persist_dir=str(directory))
    return load_index_from_storage(storage, embed_model=HashingEmbedding())


def main() -> None:
    index = build_index()
    question = "How long do refund requests stay open after an invoice?"
    print("top 3:", ranked_sources(retrieve(index, question)))
    print("ops only:", ranked_sources(retrieve(index, "What happens during an outage?", team="ops")))

    llm = RuleLLM()
    response = query_engine(index, llm).query(question)
    print("answer:", response.response)
    print("cited:", sorted({n.node.metadata["source"] for n in response.source_nodes}))

    echo = query_engine(index, MockLLM(), top_k=1).query("password reset link expiry")
    print("MockLLM echoes the prompt; it starts with:", str(echo.response).splitlines()[0])
    print("LLM calls per response mode:", llm_calls_per_mode(index, question))

    streaming = query_engine(index, RuleLLM(), streaming=True).query("When are invoices issued?")
    print("streamed tokens:", len(list(streaming.response_gen)))


if __name__ == "__main__":
    main()
