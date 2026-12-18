# 01: Ingestion and chunking

Author: Animesh Kumar Dubey

## What

The handbook is loaded as `Document`s with stable ids and metadata, split two ways
(`SentenceSplitter` by token budget, `MarkdownNodeParser` by heading), enriched by a
custom transformation, and ingested with an `IngestionPipeline` that remembers what
it has already processed.

## Why

Most bad RAG answers are ingestion bugs: chunks that cut a rule in half, metadata
that eats the chunk budget, dates embedded as if they were content, or a nightly job
that re-embeds everything and duplicates every vector. These are cheap to test and
expensive to find in production.

## How the code works

* `corpus.handbook_documents()` builds documents with `id_=path` and metadata
  (`source`, `team`, `updated`). `updated` is in `excluded_embed_metadata_keys`: the
  LLM sees it, the embedding does not (`what_each_consumer_sees`).
* `sentence_chunks` and `markdown_sections` show the two parsers. Every node keeps
  its document's metadata, a `SOURCE` relationship and `PREVIOUS`/`NEXT` links.
* `SectionTitle` is a custom `TransformComponent` that copies the nearest heading
  into metadata. `StableIds` replaces random node ids with `<document id>#<n>` and
  rewrites relationships to match.
* `build_pipeline` chains markdown parsing, `SectionTitle`, sentence splitting,
  `StableIds` and `HashingEmbedding`, with a docstore and an explicit strategy.
* `ingest_twice_with_one_change` runs it three times: everything (9 nodes), one
  changed document plus one removed (1 node, the removed one deleted), nothing.

## Docstore strategies

| Strategy | Needs a vector store | On a changed document | On a removed document |
|---|---|---|---|
| `duplicates_only` | no | treated as new (old nodes stay) | stays |
| `upserts` | yes | old nodes deleted, new ones added | stays |
| `upserts_and_delete` | yes | as upserts | its nodes are deleted |

## Gotchas

* **Without stable document ids, every deploy duplicates every chunk.** The pipeline
  cache hides it within one process; a fresh process with the same stores does not
  (`test_without_stable_ids_the_next_deploy_duplicates_every_chunk`).
* **`upserts` without a vector store** only warns and falls back to
  `duplicates_only`. `build_pipeline` picks the strategy explicitly.
* **Metadata counts against `chunk_size`.** Near the limit the splitter prints a
  warning (to stdout, not logging); over it, it raises `ValueError`.
* **`MarkdownNodeParser` with an `id_func`** passes `i == 0` for every section, so a
  `(parent id, i)` id collides and sections overwrite each other in a vector store.
  Renumber after parsing (`StableIds`).
* The default tokenizer is tiktoken's; its data ships inside llama-index-core, so no
  download happens. Chunk sizes are tokens, not words.

## How to run

```bash
make test-unit PYTHON=/path/to/venv/bin/python     # tests/unit/test_ingestion.py
PYTHONPATH=.:01-ingestion-and-chunking python -m ingestion
```
