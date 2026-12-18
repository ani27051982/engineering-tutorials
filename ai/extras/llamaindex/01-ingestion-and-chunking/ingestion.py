"""Lesson 01: documents, node parsers, metadata and incremental ingestion.

Author: Animesh Kumar Dubey

Retrieval quality is decided before the first query: by how documents are split,
which metadata travels with each chunk, and whether re-running ingestion creates
duplicates. This lesson covers the three building blocks:

* Node parsers: ``SentenceSplitter`` (token budget, sentence aware) and
  ``MarkdownNodeParser`` (one node per heading section, header path in metadata).
* Metadata: inherited by every node of a document, sent to the LLM and to the
  embedding model unless excluded, and counted against the chunk size.
* ``IngestionPipeline`` with a docstore: documents with stable ids are hashed, so a
  second run only processes what changed (``upserts``) and can delete what vanished
  (``upserts_and_delete``).

``fakes.HashingEmbedding`` stands in for a real embedding model.
"""

from __future__ import annotations

from collections.abc import Sequence

from llama_index.core import Document
from llama_index.core.ingestion import DocstoreStrategy, IngestionCache, IngestionPipeline
from llama_index.core.node_parser import MarkdownNodeParser, SentenceSplitter
from llama_index.core.schema import BaseNode, MetadataMode, NodeRelationship, TransformComponent
from llama_index.core.storage.docstore import SimpleDocumentStore
from llama_index.core.vector_stores import SimpleVectorStore

from corpus import handbook_documents, stable_node_id
from fakes import HashingEmbedding


class SectionTitle(TransformComponent):
    """Custom transformation: copy the closest markdown heading into metadata.

    Runs after the parser, so it sees nodes. Keeps no state, which keeps it cacheable."""

    def __call__(self, nodes: Sequence[BaseNode], **kwargs: object) -> list[BaseNode]:
        for node in nodes:
            headings = [line.lstrip("# ").strip() for line in node.get_content().splitlines() if line.startswith("#")]
            node.metadata["section"] = headings[-1] if headings else node.metadata.get("header_path", "").strip("/")
        return list(nodes)


class StableIds(TransformComponent):
    """Custom transformation: replace random node ids with ``<document id>#<n>``.

    Node parsers default to random UUIDs, so every run produces new ids. With stable
    ids an upsert overwrites the same vector rows and score ties sort the same way
    every run. Relationships (previous, next, parent) are rewritten to the new ids."""

    def __call__(self, nodes: Sequence[BaseNode], **kwargs: object) -> list[BaseNode]:
        counters: dict[str, int] = {}
        mapping: dict[str, str] = {}
        for node in nodes:
            doc = node.ref_doc_id or "orphan"
            mapping[node.node_id] = f"{doc}#{counters.get(doc, 0)}"
            counters[doc] = counters.get(doc, 0) + 1
        for node in nodes:
            node.id_ = mapping[node.node_id]
            for related in node.relationships.values():
                for info in related if isinstance(related, list) else [related]:
                    info.node_id = mapping.get(info.node_id, info.node_id)
        return list(nodes)


def sentence_chunks(documents: list[Document], chunk_size: int = 96, chunk_overlap: int = 16) -> list[BaseNode]:
    return SentenceSplitter(chunk_size=chunk_size, chunk_overlap=chunk_overlap, id_func=stable_node_id).get_nodes_from_documents(documents)


def markdown_sections(documents: list[Document]) -> list[BaseNode]:
    return MarkdownNodeParser().get_nodes_from_documents(documents)


def describe(node: BaseNode) -> dict[str, object]:
    rel = node.relationships
    return {
        "source": node.metadata["source"],
        "ref_doc_id": node.ref_doc_id,
        "has_prev": NodeRelationship.PREVIOUS in rel,
        "has_next": NodeRelationship.NEXT in rel,
        "words": len(node.get_content().split()),
    }


def what_each_consumer_sees(node: BaseNode) -> dict[str, str]:
    """The same node rendered for the LLM, for the embedding model, and raw."""
    return {
        "llm": node.get_content(metadata_mode=MetadataMode.LLM),
        "embed": node.get_content(metadata_mode=MetadataMode.EMBED),
        "none": node.get_content(metadata_mode=MetadataMode.NONE),
    }


def build_pipeline(
    *,
    docstore: SimpleDocumentStore | None = None,
    vector_store: SimpleVectorStore | None = None,
    strategy: DocstoreStrategy | None = None,
    cache: IngestionCache | None = None,
) -> IngestionPipeline:
    if strategy is None:
        # Upserts need a vector store to delete old nodes from. Without one the library
        # warns and falls back to duplicates_only on every run, so say it explicitly.
        strategy = DocstoreStrategy.UPSERTS if vector_store is not None else DocstoreStrategy.DUPLICATES_ONLY
    return IngestionPipeline(
        transformations=[MarkdownNodeParser(), SectionTitle(), SentenceSplitter(chunk_size=128, chunk_overlap=16), StableIds(), HashingEmbedding()],
        docstore=docstore if docstore is not None else SimpleDocumentStore(),
        vector_store=vector_store,
        docstore_strategy=strategy,
        cache=cache,
    )


def ingest_twice_with_one_change() -> dict[str, int]:
    """Run 1 ingests everything; run 2 changes one document and drops another."""
    vector_store = SimpleVectorStore()
    pipeline = build_pipeline(vector_store=vector_store, strategy=DocstoreStrategy.UPSERTS_AND_DELETE)
    first = pipeline.run(documents=handbook_documents())

    docs = handbook_documents()
    docs = [d for d in docs if d.id_ != "account/data-retention.md"]
    for doc in docs:
        if doc.id_ == "ops/sla.md":
            doc.set_content(doc.text + " Credits never exceed one month of fees.")
    second = pipeline.run(documents=docs)
    unchanged = pipeline.run(documents=docs)
    return {
        "first_run_nodes": len(first),
        "second_run_nodes": len(second),
        "third_run_nodes": len(unchanged),
        "docs_tracked": len(pipeline.docstore.get_all_document_hashes()),
        "vectors_stored": len(vector_store.data.embedding_dict),
    }


def main() -> None:
    docs = handbook_documents()
    sentence = sentence_chunks(docs)
    sections = markdown_sections(docs)
    print(f"{len(docs)} documents -> {len(sentence)} sentence chunks (96 tokens) or {len(sections)} markdown sections")
    first = next(n for n in sections if n.metadata["source"] == "billing/refunds.md")
    print("markdown node metadata:", {k: first.metadata[k] for k in ("source", "team", "header_path")})
    view = what_each_consumer_sees(first)
    print("LLM sees 'updated':", "updated" in view["llm"], "| embedding sees 'updated':", "updated" in view["embed"])
    for key, value in ingest_twice_with_one_change().items():
        print(f"{key:<17} {value}")


if __name__ == "__main__":
    main()
