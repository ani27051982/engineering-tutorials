# 05. Retrieval-augmented generation

Author: Animesh Kumar Dubey

## What it is

A complete RAG pipeline over the eight handbook pages in `data/handbook/`: load, split, embed,
store, retrieve, answer with citations, and check the citations. The same pipeline runs on an
in-memory store and on Postgres with pgvector.

- `lc_rag/loaders.py`: `MarkdownFolderLoader`, a `BaseLoader` with `lazy_load` that yields one
  document per file with `doc_id`, `source` and `title` metadata, in a stable order.
- `lc_rag/splitting.py`: `RecursiveCharacterTextSplitter` by characters and by tokens
  (`length_function`), hard token windows with `split_text_on_tokens`, and a section splitter
  that gives each chunk a readable id such as `refunds#1` and repeats the heading in the text.
- `lc_rag/indexing.py`: `InMemoryVectorStore`, and `PGVectorStore` from langchain-postgres with
  `PGEngine`, a real `doc_id` metadata column, stable UUIDs for idempotent upserts, and a table
  prefix check.
- `lc_rag/chain.py`: the cited-answer chain and its verifier.
- `lc_rag/demo.py` (in memory) and `lc_rag/pg_demo.py` (Postgres, skipped without
  `PGVECTOR_URL`).

## Why it matters

The model is the easy part of RAG. Quality is decided by chunking, by whether the right chunk
is retrieved, and by whether the answer only says what the chunks say. A citation the chain can
check turns "the model said so" into something a test or a UI can verify.

## How the code works

`markdown_sections` splits each page on `## ` headings into 24 chunks and prefixes each with
"Title - Section:", so a chunk still makes sense on its own. `cited_answer_chain` keeps the
retrieved documents in the state instead of formatting them away:

```
question -> {question, docs} -> + answer (prompt | model | parser) -> verify
```

`verify` extracts `[chunk#n]` citations from the answer (several ids in one bracket too) and reports `unsupported_citations`
(cited but not retrieved), `retrieved` and `sources`. The prompt tells the model to say it does
not know when the context lacks the answer; the demo's last question shows that path.

The model is `grounded_answer_responder`, a labelled stand-in that answers with the context
sentence that shares the most words with the question. Embeddings are `KeywordEmbeddings`, a
stand-in that makes similar text land close together. The demo also runs LangChain's own
`DeterministicFakeEmbedding` to show why that one is fine for plumbing tests but returns
unrelated chunks for real questions.

For Postgres, `PGEngine` uses SQLAlchemy's async engine, `init_vectorstore_table` creates the
table with a `doc_id` column you can filter and index, and `add_documents` with stable UUIDs
makes re-indexing an upsert.

## Gotchas

- `InMemoryVectorStore` scores are cosine similarity (higher is better); `PGVectorStore` with
  the default strategy returns cosine distance (lower is better, equal to 1 minus similarity).
  A shared relevance threshold across stores is a bug waiting to happen.
- `PGVectorStore` ids are UUIDs. Map readable chunk ids with `uuid5`, or every re-index
  inserts duplicates.
- `PGEngine.from_connection_string` needs an async driver. A plain `postgresql://` loads
  psycopg 3 since SQLAlchemy 2.1 and psycopg2, which has no async support, before that;
  `async_driver_url` always asks for `postgresql+psycopg://`.
- `PGEngine` owns a connection pool on its own event loop. Close it (`close_engine`) or the
  process warns at exit.
- Metadata you want to filter on fast should be a real column (`metadata_columns`), not only a
  key inside the JSON metadata.
- `langchain_postgres.PGVector` (the older v1 class) still exists, but it uses fixed shared
  tables (`langchain_pg_collection`, `langchain_pg_embedding`). This lesson uses the v2
  `PGVectorStore`, one table per store, which langchain-postgres recommends.
- Token-aware splitting must use the same tokenizer as the model's context limit, or "fits in
  40 tokens" is a guess. The lesson's tokenizer is a regex stand-in.

## How to run

```bash
make run L=05            # runs lc_rag.demo and lc_rag.pg_demo
PGVECTOR_URL=postgresql://postgres:postgres@localhost:5432/ai make run L=05
python -m pytest tests/unit/test_05_rag.py
PGVECTOR_URL=... python -m pytest tests/integration/test_pgvector.py
```
