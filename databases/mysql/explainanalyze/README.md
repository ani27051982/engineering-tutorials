# Reading MySQL plans: EXPLAIN, EXPLAIN ANALYZE, optimizer hints and invisible indexes

Author: Animesh Kumar Dubey

Before MySQL runs a query, the optimizer picks a plan: which table to read first, which index
to use, how to join. `EXPLAIN` shows that plan without running the query; `EXPLAIN ANALYZE`
(MySQL 8.0.18+) runs it and reports, for every step, how many rows really came out and how long
it took. Comparing the estimate with reality is the core skill of query tuning. This lesson
builds a 20,000-row `sales` table, explains the same join before and after indexing in all three
formats, steers the optimizer with hints, and uses invisible indexes and histograms.

| Script | [`mysql.sql`](mysql.sql) |
|---|---|
| Uses | its own generated `stores` (50 rows) and `sales` (20,000 rows) tables |
| Checked results | [`expected.json`](expected.json) for query results; every plan is printed with `-- show:` because costs and timings vary |

## How it works

### The three EXPLAIN formats

| Format | Gives | Read first |
|---|---|---|
| `EXPLAIN` (traditional) | one row per table access | `type`, `key`, `rows`, `filtered`, `Extra` |
| `EXPLAIN FORMAT=TREE` | the iterator tree the executor runs, with cost and estimated rows per step | the innermost (most indented) lines run first |
| `EXPLAIN FORMAT=JSON` | everything, including `cost_info`, `used_columns`, `attached_condition` | `EXPLAIN FORMAT=JSON INTO @v` (8.1+) lets JSON functions extract fields |
| `EXPLAIN ANALYZE` | the tree plus `actual time=first..last rows=N loops=L` | estimated `rows` versus actual `rows` |

`type` in the traditional format, from best to worst: `const` / `eq_ref` (one row by a unique
key), `ref` (index lookup, several rows), `range` (index range), `index` (whole index), `ALL`
(whole table). `Extra` warns about `Using temporary`, `Using filesort` and `Using join buffer`.

### What the lesson shows

1. Without indexes on the join or filter columns, the join is an **inner hash join**: the one
   matching store is hashed and all 20,000 sales are scanned and probed. `EXPLAIN ANALYZE` shows
   the optimizer estimated about 10,000 joined rows; the actual number is 400.
2. After adding a primary key and indexes on `stores.city` and `sales.store_id`, the plan is a
   **nested loop**: one index lookup finds the store, a second fetches its 400 sales. The actual
   time drops from about 3 ms to 0.4 ms in one run; the result is identical (checked).
3. `INDEX(...)`, `NO_INDEX(...)` and `JOIN_ORDER(...)` hints change the plan and never the result.
4. An invisible index is ignored by the optimizer (and by hints), still maintained on every
   write, and can be tested per session with `use_invisible_indexes=on`.
5. A histogram on an unindexed column improves the `filtered` estimate for `amount > 95`.

### Optimizer hints

```sql
SELECT /*+ INDEX(sa idx_sales_date) */ ...           -- consider only this index for sa
SELECT /*+ NO_INDEX(sa idx_sales_store) */ ...        -- never this one
SELECT /*+ JOIN_ORDER(sa, st) */ ...                  -- join sa before st
SELECT /*+ SET_VAR(sort_buffer_size = 1048576) */ ... -- a session variable for one statement
SELECT /*+ MAX_EXECUTION_TIME(5000) */ ...            -- stop after 5 seconds
```

Hints sit in a comment right after the `SELECT` (or `UPDATE`, `DELETE`) keyword, apply to one
query block, and are ignored with a warning when they cannot apply, so a typo fails silently;
check `SHOW WARNINGS` and the plan. The older `USE INDEX` / `FORCE INDEX` / `IGNORE INDEX`
syntax still works, but raises an error when the index does not exist or is invisible.

### Invisible indexes

```sql
ALTER TABLE sales ALTER INDEX idx_sales_store INVISIBLE;   -- instant, metadata only
ALTER TABLE sales ALTER INDEX idx_sales_store VISIBLE;
```

Use them before dropping an index you suspect is unused: if something gets slow, switching it
back is instant, while re-creating a dropped index on a big table takes a long time. A primary
key cannot be invisible.

## Comparison with the other databases

| | MySQL 8.4 | PostgreSQL | Oracle 23ai | SQL Server 2022 |
|---|---|---|---|---|
| Estimated plan | `EXPLAIN`, `FORMAT=TREE/JSON` | `EXPLAIN` | `EXPLAIN PLAN FOR` + `DBMS_XPLAN.DISPLAY` | `SET SHOWPLAN_XML ON` / estimated plan |
| Actual plan | `EXPLAIN ANALYZE` | `EXPLAIN (ANALYZE, BUFFERS)` | `/*+ GATHER_PLAN_STATISTICS */` + `DBMS_XPLAN.DISPLAY_CURSOR` | `SET STATISTICS XML ON` / actual plan |
| Hints | `/*+ INDEX(t i) */` | none built in (`pg_hint_plan` extension) | `/*+ INDEX(t i) */` and many more | `WITH (INDEX(i))`, `OPTION (...)` |
| Hide an index | `INVISIBLE` | none (drop, or `pg_hint_plan`) | `INVISIBLE` | `ALTER INDEX ... DISABLE` (drops its data) |
| Column histograms | `ANALYZE TABLE ... UPDATE HISTOGRAM` | automatic with `ANALYZE` | automatic with `DBMS_STATS` | automatic statistics |

## Run it

From `databases/` with the databases running (`make up`):

```bash
make run LESSON=mysql/explainanalyze DB=mysql     # prints every plan
make check LESSON=mysql/explainanalyze
```

## When to use it

- `EXPLAIN` on every new query that touches a large table, before it reaches production.
- `EXPLAIN ANALYZE` when a query is slow: find the step where actual rows explode or the
  estimate is far off, then fix statistics (`ANALYZE TABLE`, histograms) or indexes.
- Hints as a last resort, after statistics and indexes, and with a comment explaining why:
  the data changes, the hint does not.

## Common mistakes

- Reading `rows` as the result size: it is the estimated number of rows examined per access.
- Forgetting that `EXPLAIN ANALYZE` executes the query.
- Comparing plans of a tiny development table with production: the optimizer correctly prefers
  full scans of small tables.
- Leaving hints in code after the data distribution changed.
- Dropping an index without making it invisible first.
- Expecting histograms to update themselves: by default only `ANALYZE TABLE ... UPDATE HISTOGRAM`
  refreshes them. MySQL 8.4 added `... UPDATE HISTOGRAM ON col AUTO UPDATE`: with it, every
  `ANALYZE TABLE` and every automatic recalculation of the InnoDB statistics refreshes the histogram.
