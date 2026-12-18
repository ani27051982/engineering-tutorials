# LlamaIndex: ingestion, retrieval and pgvector, tested offline

[![coverage](https://img.shields.io/endpoint?url=https://raw.githubusercontent.com/ani27051982/engineering-tutorials/badges/ai--extras-llamaindex.json)](https://github.com/ani27051982/engineering-tutorials/actions/workflows/ai.yml)

Author: Animesh Kumar Dubey

LlamaIndex is a data framework for retrieval augmented generation (RAG): it turns
documents into nodes, embeds them, stores them, retrieves the right ones for a
question and has an LLM answer from them. These four lessons index a small internal
handbook (refunds, invoices, outages, SLA, passwords, data retention) and focus on
what decides quality in production: chunking and metadata, incremental ingestion,
retrieval tuning, re-ranking, routing, and a real vector database.

Lessons 01 to 03 run **offline**. Two clearly labelled stand-ins in `fakes.py`
replace the model providers: `HashingEmbedding` (a deterministic hashed bag of words,
so similar texts really are close) and `RuleLLM` (answers LlamaIndex's own default
prompts with word-overlap rules and logs every prompt). LlamaIndex's `MockLLM` is
used where seeing the raw prompt is the point. Lesson 04 talks to a real Postgres
with pgvector at `PGVECTOR_URL` and is skipped when that is not set.

## Lessons

| Lesson | What it teaches | Tests |
|---|---|---|
| [01-ingestion-and-chunking](01-ingestion-and-chunking/README.md) | Documents with stable ids, `SentenceSplitter` vs `MarkdownNodeParser`, metadata inheritance and exclusion, custom transformations, `IngestionPipeline` with docstore strategies and cache, stable node ids | `unit/test_ingestion.py`, `integration/...`, `regression/...` |
| [02-indexes-and-query-engines](02-indexes-and-query-engines/README.md) | `VectorStoreIndex`, `VectorIndexRetriever` with `similarity_top_k` and metadata filters, response synthesizer modes and their LLM call counts, streaming, persist and reload | `unit/test_indexes.py`, `integration/...`, `regression/...` |
| [03-advanced-retrieval](03-advanced-retrieval/README.md) | `SimilarityPostprocessor`, a custom postprocessor, `LLMRerank`, `LongContextReorder`, `RouterQueryEngine` with `LLMSingleSelector`, `SubQuestionQueryEngine` | `unit/test_advanced.py`, `integration/...`, `regression/...` |
| [04-pgvector](04-pgvector/README.md) | `PGVectorStore` with HNSW and JSONB metadata, sync and async URLs, table naming, upserts and deletes in SQL, cleanup | `unit/test_pgvector_store.py`, `integration/test_pgvector.py`, `regression/test_golden.py` |

Shared code: `corpus.py` (the handbook and `stable_node_id`), `fakes.py` (stand-ins).

## Versions

| Package | Version | Why |
|---|---|---|
| llama-index-core | 0.14.26 | latest on PyPI; ships tiktoken and nltk data, so splitting needs no download |
| llama-index-vector-stores-postgres | 0.10.0 | `PGVectorStore` (lesson 04 only) |
| SQLAlchemy | 2.0.59 (pulled in) | engines for the store and for the lesson's catalog queries |
| psycopg2-binary / asyncpg | 2.9.13 / 0.32.0 (pulled in) | sync and async Postgres drivers |
| pgvector (Python) | 0.5.1 (pulled in) | SQLAlchemy `VECTOR` type |
| pytest | 9.2.0 | test runner (async via `asyncio.run`, no plugin) |
| Postgres + pgvector | 16 + 0.6 here, any Postgres 13+ with pgvector 0.5+ | HNSW needs pgvector 0.5 or later |
| Python | 3.12 (CI) and 3.13 | |

## Gotchas that apply to every lesson

* **Pass `llm=` and `embed_model=` explicitly.** Anything you forget falls back to
  `Settings`, whose default is OpenAI. Here that is an `ImportError` (the OpenAI
  integration is not installed), which is the point: a silent fallback would be a
  network call. One library path drops your `llm` even when you pass it
  (`get_response_synthesizer(..., response_mode=NO_TEXT)`, see lesson 02).
* **Random node ids** make every run different: upserts cannot overwrite, and score
  ties shuffle. Lessons use deterministic ids (`stable_node_id`, `StableIds`).
* **Never use Python's `hash()` for anything persisted**; it is salted per process.
  `HashingEmbedding` uses blake2b (named regression).

## How to run

```bash
python3 -m venv /home/claude/venvs/extras-llamaindex   # any path works
/home/claude/venvs/extras-llamaindex/bin/pip install -r requirements.txt
make test PYTHON=/home/claude/venvs/extras-llamaindex/bin/python      # lesson 04 tests skip
PGVECTOR_URL=postgresql://postgres:postgres@localhost:5432/ai make test PYTHON=...  # with Postgres
make run-all PYTHON=/home/claude/venvs/extras-llamaindex/bin/python
```

Postgres needs the extension available (`CREATE EXTENSION vector` is run by the
store if the role may; the `pgvector/pgvector:pg16` image has it). Every table this
project creates starts with `data_ai_extras_llamaindex_` and is dropped after use.
Golden files: `GOLDEN_UPDATE=1 make test-regression` (with `PGVECTOR_URL` set, or
`04_outputs.json` is not refreshed), then review the diff.

## Using real models

Install an integration (for example `llama-index-llms-anthropic` and an embeddings
package), build the LLM and embedding model, and pass them wherever the lessons pass
`RuleLLM()` and `HashingEmbedding()`. Change `EMBED_DIM` in lesson 04 to the model's
dimension; that means a new table. No test needs this.
