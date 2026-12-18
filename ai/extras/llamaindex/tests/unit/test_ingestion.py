"""Unit tests for lesson 01 (documents, node parsers, metadata, IngestionPipeline).

Author: Animesh Kumar Dubey
"""

import pytest
from llama_index.core import Document
from llama_index.core.ingestion import DocstoreStrategy, IngestionCache
from llama_index.core.node_parser import SentenceSplitter
from llama_index.core.schema import MetadataMode, NodeRelationship
from llama_index.core.vector_stores import SimpleVectorStore

from corpus import handbook_documents
from ingestion import SectionTitle, build_pipeline, describe, ingest_twice_with_one_change, markdown_sections, sentence_chunks, what_each_consumer_sees

pytestmark = pytest.mark.unit


def test_documents_have_stable_ids_and_metadata():
    docs = handbook_documents()
    assert [d.id_ for d in docs] == [d.id_ for d in handbook_documents()]
    assert docs[0].metadata == {"source": "billing/refunds.md", "team": "billing", "updated": "2026-11-02"}


def test_every_chunk_inherits_document_metadata_and_links_to_its_source():
    nodes = sentence_chunks(handbook_documents())
    assert all(n.metadata["source"] == n.ref_doc_id for n in nodes)
    assert all(NodeRelationship.SOURCE in n.relationships for n in nodes)


def test_neighbouring_chunks_are_linked_prev_and_next():
    nodes = sentence_chunks(handbook_documents(["ops/outage-runbook.md"]), chunk_size=48, chunk_overlap=0)
    described = [describe(n) for n in nodes]
    assert len(nodes) >= 2
    assert described[0]["has_prev"] is False and described[0]["has_next"] is True
    assert described[-1]["has_next"] is False


def test_smaller_chunks_mean_more_nodes():
    docs = handbook_documents()
    assert len(sentence_chunks(docs, chunk_size=48, chunk_overlap=0)) > len(sentence_chunks(docs, chunk_size=256, chunk_overlap=0))


def test_metadata_counts_against_the_chunk_size(capsys):
    SentenceSplitter(chunk_size=40, chunk_overlap=0).get_nodes_from_documents(handbook_documents(["ops/sla.md"]))
    assert "Metadata length" in capsys.readouterr().out
    with pytest.raises(ValueError, match="longer than chunk size"):
        doc = Document(text="x", metadata={"blob": "word " * 100})
        SentenceSplitter(chunk_size=40, chunk_overlap=0).get_nodes_from_documents([doc])


def test_markdown_parser_splits_on_headings_and_records_the_path():
    nodes = markdown_sections(handbook_documents(["billing/refunds.md"]))
    assert [n.metadata["header_path"] for n in nodes] == ["/", "/Refund policy/"]
    assert nodes[1].get_content().startswith("## Duplicate charges")


def test_excluded_metadata_keys_differ_for_llm_and_embedding():
    view = what_each_consumer_sees(handbook_documents(["ops/sla.md"])[0])
    assert "updated: 2026-09-20" in view["llm"]
    assert "updated" not in view["embed"] and "team: ops" in view["embed"]
    assert view["none"].startswith("# Service level agreement")


def test_section_title_transformation_adds_metadata():
    nodes = SectionTitle()(markdown_sections(handbook_documents(["account/password-reset.md"])))
    assert [n.metadata["section"] for n in nodes] == ["Password reset", "Locked accounts"]


def test_pipeline_embeds_every_node():
    nodes = build_pipeline().run(documents=handbook_documents())
    assert nodes and all(n.embedding and len(n.embedding) == 256 for n in nodes)
    assert all("section" in n.metadata for n in nodes)


def test_second_run_with_a_docstore_processes_only_changes():
    assert ingest_twice_with_one_change() == {
        "first_run_nodes": 9,
        "second_run_nodes": 1,
        "third_run_nodes": 0,
        "docs_tracked": 5,
        "vectors_stored": 8,
    }


def test_without_stable_ids_the_next_deploy_duplicates_every_chunk():
    """Two processes share the docstore and the vector store, each with a fresh cache."""
    store = SimpleVectorStore()
    first = build_pipeline(vector_store=store)
    first.run(documents=[Document(text="Same text every time.")])
    second = build_pipeline(vector_store=store, docstore=first.docstore)
    assert len(second.run(documents=[Document(text="Same text every time.")])) == 1
    assert len(store.data.embedding_dict) == 2  # the same chunk, stored twice


def test_with_stable_ids_the_next_deploy_processes_nothing():
    store = SimpleVectorStore()
    first = build_pipeline(vector_store=store)
    first.run(documents=handbook_documents())
    second = build_pipeline(vector_store=store, docstore=first.docstore)
    assert second.run(documents=handbook_documents()) == []
    assert len(store.data.embedding_dict) == 9


def test_duplicates_only_catches_identical_text_even_without_ids():
    pipeline = build_pipeline()
    assert len(pipeline.run(documents=[Document(text="Same text every time.")])) == 1
    assert pipeline.run(documents=[Document(text="Same text every time.")]) == []


def test_duplicates_only_strategy_works_without_a_vector_store():
    pipeline = build_pipeline(strategy=DocstoreStrategy.DUPLICATES_ONLY)
    assert len(pipeline.run(documents=handbook_documents())) == 9
    assert pipeline.run(documents=handbook_documents()) == []


def test_ingestion_cache_skips_recomputing_transformations():
    cache = IngestionCache()
    build_pipeline(cache=cache).run(documents=handbook_documents())
    cached_entries = len(cache.cache.get_all(collection=cache.collection))
    assert cached_entries > 0
    # A fresh docstore (so nothing is deduplicated) reuses the cached results.
    again = build_pipeline(cache=cache).run(documents=handbook_documents())
    assert len(again) == 9 and len(cache.cache.get_all(collection=cache.collection)) == cached_entries


def test_llm_rendering_includes_metadata_template():
    node = sentence_chunks(handbook_documents(["account/data-retention.md"]))[0]
    rendered = node.get_content(metadata_mode=MetadataMode.LLM)
    assert rendered.splitlines()[0] == "source: account/data-retention.md"
