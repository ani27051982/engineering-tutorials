# 04: PGVectorStore on Postgres with pgvector

Author: Animesh Kumar Dubey

## What

The handbook ingested into a real Postgres table through `PGVectorStore`, with an
HNSW index, JSONB metadata filters, re-ingestion that skips unchanged documents, deletes by document id,
the async query path, and guaranteed cleanup.

## Why

Postgres is often the vector database teams already run: backups, access control and
transactions come for free, and metadata filters are SQL. The integration has sharp
edges (two drivers, generated table names, fixed vector dimensions, async-only
cleanup) that are worth meeting in a test rather than in an incident.

## How the code works

* `pg_urls` turns one `postgresql://` URL into a `postgresql+psycopg2://` URL (sync
  engine) and a `postgresql+asyncpg://` URL (async engine), keeping the password.
* `table_name_for` builds `ai_extras_llamaindex_<suffix>`; the store creates
  `data_<that>`. Names are checked against a safe pattern and the 63 byte limit.
* `open_store` sets `embed_dim=256`, `use_jsonb=True` and HNSW parameters with cosine
  distance. `describe_table` reads row count, column type and indexes from the catalog.
* `ingestion_pipeline` pairs the store with a docstore (`upserts`), so the second run
  inserts nothing.
* `demo` and the tests always call `close_store` (an `asyncio.run` of the async
  `close`) and `DROP TABLE`.

## Gotchas

* **The URL needs a driver per engine.** A bare `postgresql://` URL suits the sync
  engine (psycopg2 is SQLAlchemy's default) but not the async one, which needs
  `postgresql+asyncpg://`. Derive both from one setting rather than keeping two.
* **`data_` is prepended to your table name**; look for `data_<name>` in `psql`.
* **`vector(256)` is fixed at table creation.** A new embedding model means a new
  table and a re-index; mixing dimensions fails at insert time.
* **`use_jsonb=True`** stores metadata as JSONB instead of JSON: indexable, and
  required by some filter operators. Filters run inside SQL either way.
* **HNSW is approximate.** On a handful of rows results equal exact search (a test
  compares with the in-memory index); at scale, tune `hnsw_ef_search` for recall.
* **`close()` is a coroutine.** Forgetting it leaves the sync and async connection pools open.
* **The docstore here is in memory**, so a new process starts with an empty one, ingests
  everything again and doubles the table: `node_id` has no unique constraint, so stable
  node ids do not turn the insert into an upsert. In production persist the docstore too
  (for example a Postgres-backed one), or call `store.delete(<document id>)` for each
  document before you ingest it. Both are pinned in
  `test_new_process_with_an_empty_docstore_doubles_the_table`.
* Tests skip only when `PGVECTOR_URL` is unset; a wrong URL fails loudly.

## How to run

```bash
PGVECTOR_URL=postgresql://postgres:postgres@localhost:5432/ai make test-integration PYTHON=/path/to/venv/bin/python
PGVECTOR_URL=postgresql://postgres:postgres@localhost:5432/ai PYTHONPATH=.:04-pgvector python -m pgvector_store
```

A local database: `docker run -e POSTGRES_PASSWORD=postgres -e POSTGRES_DB=ai -p 5432:5432 pgvector/pgvector:pg16`.
