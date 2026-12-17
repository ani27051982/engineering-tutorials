# Indexes: heaps, clustered, nonclustered, INCLUDE, filtered, columnstore

Author: Animesh Kumar Dubey

In SQL Server a table is stored either as a **heap** (rows in no particular order, found by
a physical row id) or as a **clustered index** (the rows themselves kept in a B-tree in key
order; one per table). Every **nonclustered** index is a separate B-tree whose leaf rows
point back to the row: by row id on a heap, by the clustered key on a clustered table.
`INCLUDE` columns make an index covering, **filtered** indexes cover only some rows, and
**columnstore** indexes store each column separately and compressed for analytics. This
lesson builds each kind, checks it in the catalog, and shows index usage and
fragmentation.

| Script | [`sqlserver.sql`](sqlserver.sql) |
|---|---|
| Uses | 50 000 generated sales (`GENERATE_SERIES`, SQL Server 2022) |
| Checked results | [`expected.json`](expected.json): catalog facts and query results; usage counters, sizes and fragmentation percentages are printed only |

## How it works

- **Heap versus clustered.** `SELECT ... INTO` creates a heap (`index_id = 0`, `HEAP`).
  Adding a clustered primary key rewrites the table in key order (`index_id = 1`).
- **Key lookups.** A nonclustered index on `customer_id` finds the rows, but columns that
  are not in the index need a **key lookup** per row (a **RID lookup** on a heap). For 100
  rows scattered over the table the optimizer prefers a clustered index scan; the lesson
  forces the index with a hint so the lookups show up in the usage counters.
- **`INCLUDE`.** `CREATE INDEX ... ON t (customer_id) INCLUDE (amount, sale_date)` stores the
  extra columns only in the leaf: the index covers the query, and the included columns do
  not count against the key size limit or affect the order. `sys.index_columns.is_included_column`
  tells key and included columns apart.
- **Filtered indexes.** `... WHERE state = 'returned'` indexes 1% of the rows. A query with
  a parameter (`state = @s`) cannot use it unless recompiled with the value.
- **Unique when present.** A `UNIQUE` constraint in SQL Server allows only one `NULL`
  (unlike the standard and the other three databases). A filtered unique index
  `WHERE email IS NOT NULL` gives "unique if given".
- **Usage.** `sys.dm_db_index_usage_stats` counts seeks, scans, lookups and updates per
  index since the last restart. Judge an index unused only after a full business cycle.
- **Fragmentation.** `sys.dm_db_index_physical_stats` reports logical fragmentation and page
  density. Random keys (`NEWID()`) split pages everywhere (about 99% fragmented in the lesson);
  an increasing key (`IDENTITY`) appends at the end. `ALTER INDEX ... REBUILD` (or
  `REORGANIZE`) fixes it.
- **Clustered columnstore.** `INDEX cci CLUSTERED COLUMNSTORE` makes the table
  column-oriented: rowgroups of up to about one million rows, each column compressed
  separately, batch-mode aggregation. Small inserts wait in a delta store until the tuple
  mover or `REORGANIZE WITH (COMPRESS_ALL_ROW_GROUPS = ON)` compresses them.
  `sys.column_store_row_groups` shows the state of each rowgroup.
- **Nonclustered columnstore** on a rowstore table adds a column-oriented copy of chosen
  columns for reports, next to the B-tree indexes OLTP needs.

## Syntax side by side

| | SQL Server | PostgreSQL | MySQL 8.4 (InnoDB) | Oracle |
|---|---|---|---|---|
| Table storage | heap or clustered index (your choice) | heap (`CLUSTER` reorders once) | always clustered on the primary key | heap (index-organized table optional) |
| Secondary index points to | row id (heap) or clustered key | row id (ctid) | primary key | rowid |
| Included columns | `INCLUDE (...)` | `INCLUDE (...)` (11+) | no | no |
| Partial index | `WHERE ...` (filtered) | `WHERE ...` (partial) | no (functional indexes only) | no (function-based trick with `NULL`s) |
| Several `NULL`s in a unique index | no, one `NULL` (use a filtered index) | yes | yes | yes (all-`NULL` keys are not indexed) |
| Column store | clustered / nonclustered columnstore | no (extensions) | no (HeatWave is a separate service) | In-Memory column store (licensed option) |
| Index usage | `sys.dm_db_index_usage_stats` | `pg_stat_user_indexes` | `sys.schema_unused_indexes` | `DBA_INDEX_USAGE` |

The portable indexing lesson for all four databases is [`../../sql/indexes`](../../sql/indexes).

## Run it

From `databases/` with the databases running (`make up`):

```bash
make run LESSON=sqlserver/indexes DB=sqlserver
make check LESSON=sqlserver/indexes
```

## When to use it

- Give almost every table a clustered index on a narrow, unique, ever-increasing key;
  heaps suit staging tables that are loaded and read once.
- Add nonclustered indexes for frequent filters and joins, with `INCLUDE` for the columns
  those queries return.
- Filtered indexes for small, hot subsets (open orders, unprocessed rows) and "unique if
  present" rules.
- Clustered columnstore for large fact tables that are mostly scanned and aggregated;
  nonclustered columnstore for reporting on an OLTP table.

## Common mistakes

- A wide or random clustered key (a `UNIQUEIDENTIFIER` from `NEWID()`): every nonclustered
  index carries it, and inserts fragment the table.
- Many overlapping indexes (`(a)`, `(a, b)`, `(a, b) INCLUDE (c)`): each one slows every
  write. Check the usage DMV before adding another.
- Expecting a filtered index to help parameterised queries.
- Rebuilding everything every night because fragmentation is above 30%: update statistics
  first, and rebuild when page density or measured performance says so.
- Trickle-inserting single rows into a clustered columnstore and never compressing the
  delta store.
