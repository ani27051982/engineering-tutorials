# Query Store: queries, plans, run-time statistics, plan forcing

Author: Animesh Kumar Dubey

Query Store (SQL Server 2016+) is a flight recorder inside each database. It keeps every
query text, every plan the optimizer produced for it, and run-time statistics per plan in
time intervals: executions, duration, CPU, logical reads, waits. Unlike the plan cache it
survives restarts, so "this query was fast last Tuesday, what changed?" has an answer. Its
most famous use is fixing a **plan regression** without touching the application: find the
query whose new plan is slower and **force** the old plan. SQL Server 2022 turns Query Store
on by default for new databases and adds **Query Store hints**.

| Script | [`sqlserver.sql`](sqlserver.sql) |
|---|---|
| Uses | the shared sample data in [`../../sql/seed`](../../sql/seed) (orders, customers, order_items) |
| Checked results | [`expected.json`](expected.json): only deterministic facts (settings, query and plan counts, forced flag, hint text, query results); ids and durations are printed only |

## How it works

- **Switch it on and configure it:**

  ```sql
  ALTER DATABASE CURRENT SET QUERY_STORE = ON;
  ALTER DATABASE CURRENT SET QUERY_STORE (OPERATION_MODE = READ_WRITE,
      QUERY_CAPTURE_MODE = ALL, INTERVAL_LENGTH_MINUTES = 15, MAX_STORAGE_SIZE_MB = 100);
  ```

  `sys.database_query_store_options` shows `desired_state_desc` (what you asked for) and
  `actual_state_desc` (what it runs as; it becomes `READ_ONLY` by itself when the store is
  full). The lesson uses `QUERY_CAPTURE_MODE = ALL` because the default `AUTO` skips trivial
  queries like the lesson's; keep `AUTO` in production.
- **The views.** `sys.query_store_query_text` (the text) -> `sys.query_store_query` (one query
  per text and parameterisation) -> `sys.query_store_plan` (each plan) ->
  `sys.query_store_runtime_stats` (numbers per plan per interval). Data is flushed to disk
  every `DATA_FLUSH_INTERVAL_SECONDS`, but the views include what is still in memory.
- **Parameterisation matters.** The same `sp_executesql` statement run with three values is
  one query, one plan, three executions. With literals in the text it depends: SQL Server
  turns a very simple statement (one table, one comparison) into a parameterised one by itself
  (*simple parameterisation*), but any join, `GROUP BY` or subquery stops that, and then three
  literals are three queries.
- **Forcing a plan.** `EXEC sp_query_store_force_plan @query_id, @plan_id` makes the optimizer
  use that plan from now on: `sys.query_store_plan.is_forced_plan = 1`,
  `plan_forcing_type_desc = 'MANUAL'`. If the plan becomes impossible (its index was dropped)
  the optimizer compiles normally and `force_failure_count` rises. `sp_query_store_unforce_plan`
  undoes it. Treat forcing as a bandage while you find out why the plan changed.
- **Query Store hints (2022).** `sp_query_store_set_hints @query_id, N'OPTION (MAXDOP 1)'`
  attaches a hint to a query without changing its SQL; `sys.query_store_query_hints` lists
  them, `sp_query_store_clear_hints` removes them. A query cannot have a forced plan and
  hints at the same time (error 12457).
- **Automatic tuning** (`ALTER DATABASE ... SET AUTOMATIC_TUNING (FORCE_LAST_GOOD_PLAN = ON)`)
  builds on the same data to force the last good plan automatically when a regression is
  detected. It is not demonstrated here: it needs a real regression under load.

## Syntax side by side

| | SQL Server | Oracle | PostgreSQL | MySQL 8.4 |
|---|---|---|---|---|
| Persistent query history | Query Store (per database) | AWR snapshots (Diagnostics Pack licence), `V$SQL` while cached | `pg_stat_statements` (cumulative, no plans) | `performance_schema` statement digests (in memory) |
| Plan history per query | yes | `DBA_HIST_SQL_PLAN` (AWR) | no (`auto_explain` logs plans) | no |
| Pin a plan without code changes | `sp_query_store_force_plan` | SQL plan baselines (`DBMS_SPM`) | no built-in | no built-in |
| Add a hint without code changes | Query Store hints (2022) | SQL patch (`DBMS_SQLDIAG`) | `pg_hint_plan` hint table (extension) | query rewrite plugin |

Oracle's plans, statistics and hints are covered in [`../../oracle/hints`](../../oracle/hints).

## Run it

From `databases/` with the databases running (`make up`):

```bash
make run LESSON=sqlserver/querystore DB=sqlserver     # prints captured queries and durations
make check LESSON=sqlserver/querystore
```

The lesson runs in a fresh, almost idle database, so the run-time numbers are tiny. In real
use, open the SSMS reports "Regressed Queries" and "Top Resource Consuming Queries", which
read the same views.

## When to use it

- Always on in production (`AUTO` capture, a sensible size limit): it is the first place to
  look when performance changes.
- Plan forcing or a Query Store hint as an emergency fix for a regressed query in an
  application you cannot change quickly.
- Comparing performance before and after an upgrade or a compatibility level change.

## Common mistakes

- Leaving the size limit small: the store fills up, flips to `READ_ONLY` and stops
  recording exactly when you need it. Watch `actual_state_desc` and `readonly_reason`.
- `QUERY_CAPTURE_MODE = ALL` on a busy server with many ad-hoc queries: the store fills with
  one-off texts.
- Forcing plans and forgetting them: after schema or data changes the forced plan may be the
  slow one.
- Expecting non-parameterised queries with different literals to be grouped as one query: only
  the simplest ones are.
- Reading `avg_duration` without the execution count and the interval it belongs to.
