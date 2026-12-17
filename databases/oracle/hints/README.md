# Execution plans, optimizer statistics and hints

Author: Animesh Kumar Dubey

Oracle's cost-based optimizer chooses how to run a query (which index, which join order,
which join method) from **statistics**: row counts, distinct values, value distributions
(histograms), how well an index's order matches the table's (clustering factor).
`EXPLAIN PLAN` stores the plan it would pick and `DBMS_XPLAN` formats it. A **hint** is a
comment that starts with a plus sign, `/*+ ... */`, and tells the optimizer to take a
certain path. The lesson's message: a hint changes how a query runs, never what it
returns, and most bad plans are fixed with better statistics, not hints.

| Script | [`oracle.sql`](oracle.sql) |
|---|---|
| Uses | 50 000 generated sales and 500 customers (built in the script) |
| Checked results | [`expected.json`](expected.json): statistics and query results only; plans are printed, not checked, because they depend on version and data |

## How it works

- **Statistics.** `DBMS_STATS.GATHER_TABLE_STATS(USER, 'T')` fills `NUM_ROWS`, per-column
  `NUM_DISTINCT` and, where needed, histograms. Oracle gathers automatically at night and
  during `CREATE TABLE AS SELECT` and direct-path loads, but not after ordinary inserts.
- **Reading a plan.** `EXPLAIN PLAN SET STATEMENT_ID = 'x' FOR <query>`, then
  `SELECT * FROM TABLE(DBMS_XPLAN.DISPLAY('PLAN_TABLE', 'x', 'TYPICAL'))`. Read from the most
  indented line outwards; `Rows` is the estimate, `Cost` a relative price.
- **A surprise worth reading.** A query for 100 of 50 000 rows still gets a full scan: the
  100 rows are spread over every block, so the index's `CLUSTERING_FACTOR` is close to the
  number of rows and 100 single-block reads cost more than one multiblock scan of a small
  table.
- **Access hints.** `FULL(s)` forces a full scan, `INDEX(s ix_name)` an index. Use the
  table's alias when the query has one.
- **Join hints.** `LEADING(c s)` fixes the join order, `USE_NL(s)` asks for nested loops into
  `s`, `USE_HASH(s)` for a hash join.
- **`PARALLEL(s 4)`** asks for four parallel servers. Oracle Database Free does not include
  parallel execution, so the plan stays serial here; on Enterprise Edition it gains
  `PX COORDINATOR` and `PX BLOCK ITERATOR` lines.
- **Silent failure.** A misspelled or unusable hint is ignored without an error. Since 19c
  `DBMS_XPLAN` with the `HINT_REPORT` format lists unused hints (`N - Unresolved`,
  `E - Syntax error`).
- **Estimates against reality.** Run the query with `/*+ GATHER_PLAN_STATISTICS */`, then
  `DBMS_XPLAN.DISPLAY_CURSOR(NULL, NULL, 'ALLSTATS LAST')` shows `E-Rows` next to `A-Rows`.
  The lesson's skewed `segment` column is estimated at 250 rows and returns 10; after a
  frequency histogram the estimate is 10.

## Syntax side by side

| | Oracle | PostgreSQL | MySQL 8.4 | SQL Server |
|---|---|---|---|---|
| Show the plan | `EXPLAIN PLAN` + `DBMS_XPLAN.DISPLAY` | `EXPLAIN` | `EXPLAIN`, `EXPLAIN FORMAT=TREE` | estimated plan, `SET SHOWPLAN_XML ON` |
| Plan with actual rows | `GATHER_PLAN_STATISTICS` + `DISPLAY_CURSOR` | `EXPLAIN (ANALYZE, BUFFERS)` | `EXPLAIN ANALYZE` | actual plan, `SET STATISTICS XML ON` |
| Gather statistics | `DBMS_STATS.GATHER_TABLE_STATS` | `ANALYZE` | `ANALYZE TABLE` | `UPDATE STATISTICS` |
| Hints | `/*+ INDEX(t ix) LEADING(a b) USE_HASH(b) */` | none built in (`pg_hint_plan` extension, `enable_*` settings) | `/*+ JOIN_ORDER(a,b) */`, `USE INDEX`, `FORCE INDEX` | `WITH (INDEX(ix))`, `OPTION (HASH JOIN, RECOMPILE)` |
| Pin a plan without changing code | SQL plan baselines, SQL patches | none built in | none built in | Query Store plan forcing and hints |

More on plans and indexes across all four databases: [`../../sql/indexes`](../../sql/indexes).

## Run it

From `databases/` with the databases running (`make up`):

```bash
make run LESSON=oracle/hints DB=oracle      # prints every plan
make check LESSON=oracle/hints
```

## When to use it

Hints are a last resort:

- They freeze one plan while the data keeps changing; the hint that helped at 10 000 rows
  hurts at 10 million.
- They are ignored silently when an index is renamed or an alias changes.
- They hide the real problem: missing or stale statistics, a missing index, a function on an
  indexed column, an implicit type conversion.

Fix those first. If a plan must be pinned without touching application code, use a SQL
plan baseline (`DBMS_SPM`) or a SQL patch (`DBMS_SQLDIAG.CREATE_SQL_PATCH`). Reasonable
uses of hints in code: `GATHER_PLAN_STATISTICS` while tuning, `APPEND` for direct-path
loads, `PARALLEL` in a reporting job you control.

## Common mistakes

- Naming the table instead of its alias in the hint (`INDEX(sales_facts ...)` when the query
  says `sales_facts s`): ignored.
- Trusting `EXPLAIN PLAN` as what happened: it is a prediction and can differ from the plan
  actually used (bind peeking, adaptive plans). Use `DISPLAY_CURSOR` for the truth.
- Comparing `Cost` between different queries: it only ranks plans of the same query.
- Forcing an index for an unselective filter: 25 000 single-block visits instead of one scan.
- Gathering statistics on a table in the middle of a load, or locking stale statistics in
  place by accident (`DBMS_STATS.LOCK_TABLE_STATS`).
