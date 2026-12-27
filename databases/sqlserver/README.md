# SQL Server: extra lessons

Author: Animesh Kumar Dubey

The shared SQL lessons in [`../sql`](../sql) run the same queries on PostgreSQL, MySQL,
Oracle and SQL Server. The lessons in this folder cover what only SQL Server has, or what
it does very differently. They run on SQL Server 2022 (Developer Edition in the container
from [`../docker-compose.yml`](../docker-compose.yml)), each in a fresh database, and like
the core lessons every one is checked against its own `expected.json`.

## What makes SQL Server different

- **T-SQL everywhere, cut into batches.** Any script can declare variables and branch; `GO`
  (a client command) splits scripts into batches and variables die at the end of a batch.
- **Clustered indexes are a choice.** A table is a heap or a clustered index, and the
  clustered key travels inside every nonclustered index. Columnstore indexes sit next to
  B-trees in the same engine.
- **tempdb.** One shared scratch database per instance for `#temp` tables, table variables,
  spills and the row version store.
- **Its own row limiting:** `TOP (n)` with `WITH TIES` and `PERCENT`, `TOP` in `UPDATE` and
  `DELETE`, beside the standard `OFFSET ... FETCH`.
- **`APPLY`** (2005, long before `LATERAL` reached the others), `OPENJSON`, `PIVOT` and `UNPIVOT`.
- **`MERGE` with `OUTPUT $action`** and `WHEN NOT MATCHED BY SOURCE`, plus `OUTPUT` on every
  DML statement.
- **Partitioning through functions and schemes**, with `SWITCH` for instant loads and purges.
- **Query Store:** a per-database history of queries, plans and run-time statistics, with
  plan forcing and (2022) hints applied without changing code.
- **Locking reads by default.** `READ COMMITTED` takes shared locks unless
  `READ_COMMITTED_SNAPSHOT` is turned on (it is on by default only in Azure SQL Database).

## Extra lessons

| Lesson | What it teaches |
|---|---|
| [`tsql`](tsql) | variables and the `SELECT @x =` traps, `IF` / `WHILE`, `TRY...CATCH` with `THROW` and `ERROR_NUMBER()`, `XACT_ABORT` and `XACT_STATE()`, errors `CATCH` cannot catch, table types and table-valued parameters, `SET NOCOUNT ON`, `sp_executesql` with parameters and the SQL injection it prevents |
| [`offsetfetch`](offsetfetch) | `TOP (n)`, `WITH TIES`, `PERCENT`, `OFFSET ... FETCH` paging with a total count, why `ORDER BY` is required and must be unique, keyset (seek) paging forwards and backwards, `DELETE TOP` in chunks |
| [`apply`](apply) | `CROSS APPLY` and `OUTER APPLY`: top 2 orders per customer, inline table-valued functions, `APPLY` as "let", unpivot with `VALUES`, `OPENJSON ... WITH`, `STRING_SPLIT` with ordinal |
| [`merge`](merge) | `MERGE` with `OUTPUT $action`, `NULL`-safe change detection, `WHEN NOT MATCHED BY SOURCE`, the filter-in-`ON` trap, duplicate source rows, `HOLDLOCK` for race conditions, the `UPDATE` + `INSERT` alternative |
| [`temptables`](temptables) | `#temp` versus `##global` versus table variables versus CTEs: scope, statistics, recompiles, table variables ignoring `ROLLBACK`, temp tables in nested procedures, tempdb usage, collation |
| [`pivot`](pivot) | `PIVOT` and `UNPIVOT` in depth, the extra-column trap, conditional aggregation, dynamic `PIVOT` with `STRING_AGG`, `QUOTENAME` and `sp_executesql` |
| [`partitionschemes`](partitionschemes) | partition functions (`RANGE LEFT` versus `RIGHT` with `$PARTITION`), schemes, partitioned tables and aligned indexes, rows per partition from `sys.partitions`, `SWITCH` out and in, `MERGE RANGE`, `SPLIT RANGE`, truncating a partition |
| [`indexes`](indexes) | heap versus clustered table, key lookups, `INCLUDE`, filtered and filtered unique indexes, clustered and nonclustered columnstore, `sys.dm_db_index_usage_stats`, fragmentation and rebuilds |
| [`querystore`](querystore) | turning Query Store on, `sys.query_store_*` views, run-time statistics, forcing and unforcing a plan, Query Store hints (2022) |

## Shared core lessons

These run on all four databases, SQL Server included, with the differences explained in each
README: [`querying`](../sql/querying), [`datatypes`](../sql/datatypes),
[`joins`](../sql/joins), [`subqueries`](../sql/subqueries), [`setoperations`](../sql/setoperations),
[`aggregates`](../sql/aggregates), [`ctes`](../sql/ctes), [`ranking`](../sql/ranking),
[`valuefunctions`](../sql/valuefunctions), [`partitionby`](../sql/partitionby),
[`windowpatterns`](../sql/windowpatterns), [`pivot`](../sql/pivot), [`json`](../sql/json),
[`views`](../sql/views), [`indexes`](../sql/indexes), [`partitioning`](../sql/partitioning),
[`procedures`](../sql/procedures), [`transactions`](../sql/transactions),
[`schemadesign`](../sql/schemadesign), [`security`](../sql/security),
[`operations`](../sql/operations).

## Run them

From `databases/` with the databases running (`make up`):

```bash
make run LESSON=sqlserver/tsql DB=sqlserver     # print what one lesson's queries return
make check LESSON=sqlserver/tsql                # compare with expected.json
python3 tools/sqlrun.py check sqlserver/tsql sqlserver/offsetfetch sqlserver/apply \
    sqlserver/merge sqlserver/temptables sqlserver/pivot sqlserver/partitionschemes \
    sqlserver/indexes sqlserver/querystore
```

Each lesson gets its own database (created and dropped by the runner) with the shared sample
data loaded first. By hand: `sqlcmd -I -C -S localhost -U sa -d <db> -i ../sql/seed/sqlserver.sql`,
then the lesson's `sqlserver.sql`. `-I` switches `QUOTED_IDENTIFIER` on (sqlcmd starts with it
off), without which the filtered indexes of [`indexes`](indexes) fail with error 1934; `-C`
trusts the container's self-signed certificate. Lessons with `-- session: b` steps (`temptables`) need a
second `sqlcmd` window for those statements.
