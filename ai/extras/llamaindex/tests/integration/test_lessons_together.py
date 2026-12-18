"""Integration tests: lessons 01 to 03 wired together, sync and async.

Author: Animesh Kumar Dubey
"""

import asyncio
import importlib

import pytest
from llama_index.core import VectorStoreIndex
from llama_index.core.ingestion import IngestionPipeline
from llama_index.core.storage.docstore import SimpleDocumentStore
from llama_index.core.vector_stores import SimpleVectorStore

from advanced import reranking_engine, sub_question_engine
from corpus import handbook_documents
from fakes import HashingEmbedding, RuleLLM
from indexes import query_engine
from ingestion import build_pipeline

pytestmark = pytest.mark.integration


def test_pipeline_nodes_feed_an_index_and_a_reranking_engine():
    nodes = build_pipeline().run(documents=handbook_documents())
    index = VectorStoreIndex(nodes, embed_model=HashingEmbedding())  # nodes are already embedded
    response = reranking_engine(index, RuleLLM()).query("How quickly must a postmortem be written?")
    assert response.response == "Write a postmortem within 5 working days."
    assert {n.node.metadata["section"] for n in response.source_nodes} >= {"After the outage"}


def test_incremental_ingestion_replaces_only_the_changed_document():
    store = SimpleVectorStore()
    pipeline = build_pipeline(vector_store=store, docstore=SimpleDocumentStore())
    pipeline.run(documents=handbook_documents())

    def vectors_of(doc_id):
        return sorted(k for k, meta in store.data.metadata_dict.items() if meta["ref_doc_id"] == doc_id)

    before_changed, before_other = vectors_of("account/password-reset.md"), vectors_of("ops/sla.md")
    docs = handbook_documents()
    for doc in docs:
        if doc.id_ == "account/password-reset.md":
            doc.set_content(doc.text.replace("expire after 1 hour", "expire after 20 minutes"))
    assert len(pipeline.run(documents=docs)) == 2  # both sections of the changed document

    # Stable node ids: the same two ids now hold the new embeddings; nothing else moved.
    assert vectors_of("account/password-reset.md") == before_changed
    assert vectors_of("ops/sla.md") == before_other
    assert len(store.data.embedding_dict) == 9
    assert before_changed == ["account/password-reset.md#0", "account/password-reset.md#1"]


def test_pipeline_state_persists_across_processes(tmp_path):
    first = build_pipeline(vector_store=SimpleVectorStore())
    first.run(documents=handbook_documents())
    first.persist(str(tmp_path))

    second = build_pipeline(vector_store=SimpleVectorStore())
    second.load(str(tmp_path))
    assert second.run(documents=handbook_documents()) == []


def test_async_query_matches_sync_query():
    index = VectorStoreIndex.from_documents(handbook_documents(), embed_model=HashingEmbedding())
    sync = query_engine(index, RuleLLM()).query("What is the monthly uptime target?")
    async_ = asyncio.run(query_engine(index, RuleLLM()).aquery("What is the monthly uptime target?"))
    assert async_.response == sync.response == "The monthly uptime target is 99.9 percent."


def test_sub_question_engine_with_async_sub_queries():
    from llama_index.core.query_engine import SubQuestionQueryEngine
    from llama_index.core.question_gen import LLMQuestionGenerator
    from llama_index.core.response_synthesizers import get_response_synthesizer

    from advanced import handbook_tools

    question = "What SLA credits apply after an outage and how are refunds issued for billing?"
    llm = RuleLLM()
    parallel = SubQuestionQueryEngine.from_defaults(
        query_engine_tools=handbook_tools(llm),
        question_gen=LLMQuestionGenerator.from_defaults(llm=llm),
        response_synthesizer=get_response_synthesizer(llm=llm),
        llm=llm,
        use_async=True,
        verbose=False,
    )
    response = asyncio.run(parallel.aquery(question))
    assert response.response == sub_question_engine(RuleLLM()).query(question).response


def test_ingestion_pipeline_runs_async():
    pipeline = IngestionPipeline(transformations=build_pipeline().transformations)
    nodes = asyncio.run(pipeline.arun(documents=handbook_documents()))
    assert len(nodes) == 9 and all(n.embedding for n in nodes)


@pytest.mark.parametrize("module", ["ingestion", "indexes", "advanced", "pgvector_store"])
def test_every_lesson_demo_runs(module, capsys, monkeypatch):
    importlib.import_module(module).main()
    assert capsys.readouterr().out.strip()
