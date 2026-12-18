"""Lesson 03: node postprocessors, LLM re-ranking, router and sub-question engines.

Author: Animesh Kumar Dubey

Plain top-k vector search returns the k nearest chunks, relevant or not. Production
pipelines retrieve wide and then narrow:

* ``SimilarityPostprocessor``: drop nodes under a score cutoff (scores depend on the
  embedding model, so the cutoff is tuned per model, never copied).
* ``ExcludeKeywords`` (written here): hard exclude rules, cheap and exact. The
  built-in ``KeywordNodePostprocessor`` needs spaCy installed; a ten-line custom
  postprocessor shows how to write your own.
* ``LLMRerank``: ask an LLM to score each node for the question, keep ``top_n``.
* ``LongContextReorder``: put the best nodes at the start and end of the context,
  where long-context models pay most attention.

Then two engines that decide *where* to look:

* ``RouterQueryEngine``: an LLM selector picks one engine per question from tool
  descriptions (billing handbook or ops handbook).
* ``SubQuestionQueryEngine``: an LLM splits a question into sub-questions, each sent
  to one tool, then synthesises one answer.

``fakes.RuleLLM`` plays the LLM for reranking, routing, question generation and
answering, using LlamaIndex's real default prompts.
"""

from __future__ import annotations

from llama_index.core import VectorStoreIndex
from llama_index.core.llms import LLM
from llama_index.core.node_parser import SentenceSplitter
from llama_index.core.postprocessor import LLMRerank, LongContextReorder, SimilarityPostprocessor
from llama_index.core.postprocessor.types import BaseNodePostprocessor
from llama_index.core.query_engine import RetrieverQueryEngine, RouterQueryEngine, SubQuestionQueryEngine
from llama_index.core.question_gen import LLMQuestionGenerator
from llama_index.core.response_synthesizers import ResponseMode, get_response_synthesizer
from llama_index.core.retrievers import VectorIndexRetriever
from llama_index.core.schema import NodeWithScore, QueryBundle
from llama_index.core.selectors import LLMSingleSelector
from llama_index.core.tools import QueryEngineTool, ToolMetadata

from corpus import HANDBOOK, handbook_documents, stable_node_id
from fakes import HashingEmbedding, RuleLLM


class ExcludeKeywords(BaseNodePostprocessor):
    """Drop nodes whose text contains any of the given words (case-insensitive)."""

    keywords: list[str]

    @classmethod
    def class_name(cls) -> str:
        return "ExcludeKeywords"

    def _postprocess_nodes(self, nodes: list[NodeWithScore], query_bundle: QueryBundle | None = None) -> list[NodeWithScore]:
        lowered = [k.lower() for k in self.keywords]
        return [n for n in nodes if not any(k in n.node.get_content().lower() for k in lowered)]


def team_index(team: str | None = None) -> VectorStoreIndex:
    paths = [p for p, meta in HANDBOOK.items() if team is None or meta["team"] == team]
    return VectorStoreIndex.from_documents(
        handbook_documents(paths),
        embed_model=HashingEmbedding(),
        transformations=[SentenceSplitter(chunk_size=96, chunk_overlap=8, id_func=stable_node_id)],
    )


def wide_retrieve(index: VectorStoreIndex, query: str, top_k: int = 8) -> list[NodeWithScore]:
    return VectorIndexRetriever(index=index, similarity_top_k=top_k).retrieve(query)


def postprocess(nodes: list[NodeWithScore], query: str, llm: LLM, *, cutoff: float = 0.1, top_n: int = 3, exclude: list[str] | None = None) -> dict[str, list[str]]:
    """Apply the postprocessors one by one and record what survives each step."""
    bundle = QueryBundle(query)
    steps: dict[str, list[str]] = {"retrieved": _ids(nodes)}
    nodes = SimilarityPostprocessor(similarity_cutoff=cutoff).postprocess_nodes(nodes, query_bundle=bundle)
    steps["similarity_cutoff"] = _ids(nodes)
    if exclude:
        nodes = ExcludeKeywords(keywords=exclude).postprocess_nodes(nodes, query_bundle=bundle)
        steps["keyword_exclude"] = _ids(nodes)
    nodes = LLMRerank(llm=llm, top_n=top_n, choice_batch_size=10).postprocess_nodes(nodes, query_bundle=bundle)
    steps["llm_rerank"] = _ids(nodes)
    nodes = LongContextReorder().postprocess_nodes(nodes, query_bundle=bundle)
    steps["long_context_reorder"] = _ids(nodes)
    return steps


def _ids(nodes: list[NodeWithScore]) -> list[str]:
    """Readable node labels: source file and the first words of the chunk."""
    return [f"{n.node.metadata['source']}: {' '.join(n.node.get_content().split()[:5])}" for n in nodes]


def reranking_engine(index: VectorStoreIndex, llm: LLM) -> RetrieverQueryEngine:
    return RetrieverQueryEngine(
        retriever=VectorIndexRetriever(index=index, similarity_top_k=8),
        node_postprocessors=[SimilarityPostprocessor(similarity_cutoff=0.1), LLMRerank(llm=llm, top_n=2)],
        response_synthesizer=get_response_synthesizer(llm=llm, response_mode=ResponseMode.COMPACT),
    )


def handbook_tools(llm: LLM) -> list[QueryEngineTool]:
    tools = []
    for team, description in [
        ("billing", "Billing handbook: refunds, duplicate charges, invoices and payment."),
        ("ops", "Operations handbook: outages, incidents, status page, uptime and SLA credits."),
    ]:
        engine = reranking_engine(team_index(team), llm)
        tools.append(QueryEngineTool(query_engine=engine, metadata=ToolMetadata(name=f"{team}_handbook", description=description)))
    return tools


def router_engine(llm: LLM) -> RouterQueryEngine:
    return RouterQueryEngine(
        selector=LLMSingleSelector.from_defaults(llm=llm),
        query_engine_tools=handbook_tools(llm),
        llm=llm,
    )


def sub_question_engine(llm: LLM) -> SubQuestionQueryEngine:
    return SubQuestionQueryEngine.from_defaults(
        query_engine_tools=handbook_tools(llm),
        question_gen=LLMQuestionGenerator.from_defaults(llm=llm),
        response_synthesizer=get_response_synthesizer(llm=llm, response_mode=ResponseMode.COMPACT),
        llm=llm,
        use_async=False,  # sequential sub-queries: deterministic order, no event loop needed
        verbose=False,
    )


def sub_answers(response) -> list[str]:
    """The sub-question engine returns one source node per sub-question answer."""
    texts = [n.node.get_content() for n in response.source_nodes]
    return [t.replace("\n", " | ") for t in texts if t.startswith("Sub question:")]


def main() -> None:
    llm = RuleLLM()
    index = team_index()
    query = "Is a duplicate charge refunded after 30 days?"
    for step, survivors in postprocess(wide_retrieve(index, query), query, llm).items():
        print(f"{step:<21} {len(survivors)}  first: {survivors[0] if survivors else '-'}")

    router = router_engine(RuleLLM())
    for question in ["How often is the status page updated during an outage?", "When are annual plans invoiced?"]:
        response = router.query(question)
        print(f"router -> {response.metadata['selector_result'].selections[0].index}: {response.response}")

    llm = RuleLLM()
    response = sub_question_engine(llm).query("What SLA credits apply after an outage and how are refunds issued for billing?")
    for text in sub_answers(response):
        print("  ", text)
    print("combined answer:", response.response)


if __name__ == "__main__":
    main()
