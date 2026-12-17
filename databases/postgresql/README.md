# PostgreSQL: extra lessons

Author: Animesh Kumar Dubey

The shared SQL lessons in [`../sql`](../sql) run the same queries on PostgreSQL, MySQL,
Oracle and SQL Server. The lessons in this folder cover what only PostgreSQL has, or what
PostgreSQL does very differently. They run on PostgreSQL 17 with the pgvector extension (the
`pgvector/pgvector:pg17` container in [`../docker-compose.yml`](../docker-compose.yml)), and like
the core lessons every one is checked against its own `expected.json`.

## What makes PostgreSQL different

- **Extensible by design.** New types, operators, index methods and languages are installed with
  `CREATE EXTENSION`: pgvector, PostGIS, TimescaleDB and pg_trgm all plug into the core server.
- **Rich built-in types.** `jsonb` with GIN indexes, arrays of any type, ranges, `uuid`, `inet`,
  full-text `tsvector`, and composite types, all usable as column types.
- **MVCC inside the table.** Updates write new row versions next to the old ones; readers never
  block writers, and `VACUUM` (usually autovacuum) cleans up afterwards.
- **Transactional DDL.** `CREATE`, `ALTER` and `DROP` run inside transactions and roll back like
  any other statement, which makes migrations safe to retry.
- **Many index types.** B-tree, hash, GIN, GiST, SP-GiST and BRIN, plus partial and expression
  indexes, and HNSW / IVFFlat through pgvector.
- **SQL conveniences of its own.** `DISTINCT ON`, aggregate `FILTER`, `LATERAL`,
  `generate_series`, `RETURNING` on every DML statement, `INSERT ... ON CONFLICT`.
- **Schemas inside a database.** `search_path` decides where unqualified names resolve; the lesson
  runner gives every lesson its own schema and puts it first, before `public`.

## Extra lessons

| Lesson | What it teaches |
|---|---|
| [`jsonb`](jsonb) | `json` versus `jsonb`, `->`, `->>`, `#>`, `#>>`, containment `@>`, key existence `?`, `?|`, `?&`, `jsonb_set` and `jsonb_insert`, SQL/JSON path (`jsonb_path_query`, `@?`, `@@`, lax and strict), GIN with `jsonb_ops` versus `jsonb_path_ops`, expression indexes |
| [`arrays`](arrays) | array columns and literals, 1-based subscripts and slices, `ANY` / `ALL` and their empty and `NULL` traps, `unnest WITH ORDINALITY`, zipping arrays, `array_agg` with `ORDER BY`, `@>`, `<@`, `&&`, GIN indexes on arrays |
| [`lateral`](lateral) | `LATERAL` subqueries, top 2 orders per customer, `LEFT JOIN LATERAL ... ON true`, the same with `ROW_NUMBER`, reusing expressions, set-returning and user-defined table functions per row, the nested loop plan |
| [`distincton`](distincton) | `DISTINCT ON` for the latest row per group, the `ORDER BY` rule, tie-breakers, ties with `RANK`, comparison with `ROW_NUMBER` and their plans |
| [`filter`](filter) | aggregate `FILTER (WHERE ...)` versus `CASE` inside aggregates, the `ELSE 0` bugs, pivots, `FILTER` with `array_agg`, ordered-set and window aggregates, `FILTER` versus `WHERE` |
| [`generateseries`](generateseries) | `generate_series` for integers, `numeric`, dates and timestamps, the month-end trap, time zones (PostgreSQL 16+), filling the gaps in `daily_sales`, finding missing days, test data |
| [`mvcc`](mvcc) | `xmin`, `xmax`, `ctid`, row versions seen from two sessions, snapshots, dead tuples in `pg_stat_user_tables`, `VACUUM` and `VACUUM FULL`, HOT updates, autovacuum settings, transaction id wraparound |
| [`extensions`](extensions) | `pg_available_extensions`, `CREATE` / `DROP EXTENSION`, what the pgvector image ships, pg_trgm similarity and a GIN trigram index, pgcrypto `digest`, `hmac`, bcrypt `crypt`, PGP encryption, `gen_random_uuid` |
| [`pgvector`](pgvector) | the `vector` type, `<->`, `<=>`, `<#>`, `<+>`, nearest-neighbour queries, filtered search, HNSW and IVFFlat with their build and query parameters, iterative scans, `halfvec` and binary quantization, RAG and semantic search |

## Shared core lessons

These run on all four databases, PostgreSQL included, with the differences explained in each
README: [`datatypes`](../sql/datatypes), [`querying`](../sql/querying), [`joins`](../sql/joins),
[`aggregates`](../sql/aggregates), [`subqueries`](../sql/subqueries), [`ctes`](../sql/ctes),
[`partitionby`](../sql/partitionby), [`ranking`](../sql/ranking),
[`valuefunctions`](../sql/valuefunctions), [`windowpatterns`](../sql/windowpatterns),
[`setoperations`](../sql/setoperations), [`pivot`](../sql/pivot), [`indexes`](../sql/indexes),
[`transactions`](../sql/transactions), [`schemadesign`](../sql/schemadesign),
[`views`](../sql/views), [`procedures`](../sql/procedures), [`partitioning`](../sql/partitioning),
[`json`](../sql/json), [`security`](../sql/security), [`operations`](../sql/operations).

## Run them

From `databases/` with the databases running (`make up`):

```bash
make run LESSON=postgresql/jsonb DB=postgresql     # print what one lesson's queries return
make check LESSON=postgresql/jsonb                 # compare with expected.json
python3 tools/sqlrun.py check postgresql/jsonb postgresql/arrays postgresql/lateral \
    postgresql/distincton postgresql/filter postgresql/generateseries postgresql/mvcc \
    postgresql/extensions postgresql/pgvector
```

Each lesson runs in a fresh schema (`t_postgresql_<lesson>`) with the shared sample data loaded
first; `search_path` is that schema, then `public`. By hand: connect with
`psql -h localhost -U tutorial tutorial`, create and select an empty schema
(`CREATE SCHEMA demo; SET search_path = demo, public;`), run `\i ../sql/seed/postgresql.sql`,
then the lesson's `postgresql.sql`. The `mvcc` lesson has steps for a second session, marked
`-- session: b`.
