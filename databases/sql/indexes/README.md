# Indexes: B-trees, composite and covering indexes, partial and expression indexes, plans

Author: Animesh Kumar Dubey

An index is a second, sorted copy of one or more columns, with a pointer from every entry back
to its row. All four databases store it as a **B-tree** (a balanced tree of pages), so finding
one value takes a handful of page reads whether the table has a thousand rows or a billion, and
a range of values is a walk along the sorted leaf pages. The price is paid on writes: every
`INSERT`, `UPDATE` of an indexed column and `DELETE` must update every index too. This lesson
builds a 10 000-row `events` table, adds one kind of index at a time, prints the plan before and
after, and checks the results and the catalog.

| Scripts | [`postgresql.sql`](postgresql.sql) · [`mysql.sql`](mysql.sql) · [`oracle.sql`](oracle.sql) · [`sqlserver.sql`](sqlserver.sql) |
|---|---|
| Uses | a generated `events` table (10 000 rows) and a small `accounts` table; the shared seed is loaded but not needed |
| Checked results | [`expected.json`](expected.json): query results and the index catalog, identical on all four databases. Plans are printed by `make run` and never compared, because they change with versions and statistics |

## How it works

**Composite index and the left-prefix rule.** An index on `(user_id, created_at)` is sorted by
`user_id`, then by `created_at` within each user, like a phone book sorted by surname, then first
name. It can seek on any **left prefix** of its columns:

| Query | Uses `(user_id, created_at)`? |
|---|---|
| `WHERE user_id = 42` | yes, seek |
| `WHERE user_id = 42 AND created_at >= '2025-01-01'` | yes, seek on both |
| `WHERE user_id = 42 ORDER BY created_at` | yes, and no sort needed |
| `WHERE created_at = '2025-01-01'` | no seek: full scan, or a "skip scan" (Oracle, MySQL 8.0.13+) that probes once per distinct `user_id` |

So put columns compared with `=` first and the range or sort column last, and drop any index
that is a left prefix of another (the lesson drops `ix_events_user` once
`ix_events_user_time` exists).

**Covering index.** When every column a query needs is in the index, the table is never read:
PostgreSQL says *Index Only Scan*, MySQL *Covering index lookup*, Oracle shows no *TABLE ACCESS*
step, SQL Server has no *Key Lookup*. PostgreSQL and SQL Server can add non-key columns with
`INCLUDE (amount)`: they sit in the leaf pages but are not part of the sort order. MySQL and
Oracle have no `INCLUDE`, so you append the column to the key.

**Partial (filtered) index.** Index only the rows you search: 2% of events are `'open'`, so an
index of just those holds 200 entries instead of 10,000 (16 kB instead of 96 kB in PostgreSQL).
PostgreSQL and SQL Server write `WHERE status = 'open'` on the index. Oracle has no such clause,
but it never stores an index entry whose key is entirely NULL, so an index on `CASE WHEN status =
'open' THEN user_id END` holds only the open rows. MySQL has neither: a functional index on the
same `CASE` lets the query use an index on that expression, but InnoDB stores the NULL entries, so
it is not smaller.

**Sargability.** A predicate is *sargable* (usable as a search argument) when the indexed column
stands alone on one side: `created_at >= DATE '2025-03-01'`. Wrapping the column in a function,
`EXTRACT(MONTH FROM created_at) = 3`, `LOWER(email) = ...`, `amount * 2 > 10`, hides it from a
normal index, because the index is sorted by the column, not by the function's result. Rewrite the
predicate as a range on the bare column, or index the expression itself.

**Unique index.** Refuses a second row with the same key; primary key and `UNIQUE` constraints are
built on one. NULLs differ: PostgreSQL, MySQL and Oracle accept any number of NULLs in a unique
index; SQL Server accepts **one**, unless you make it a filtered unique index
`WHERE col IS NOT NULL`.

**Reading a plan.** Read it from the innermost (most indented) step outwards. Look for: a full scan
where you expected a seek, a seek followed by thousands of row lookups (a covering index would avoid
them), a sort that an index could have provided, and, in the actual plan, **estimated rows far from
actual rows**, which means stale statistics and usually a bad plan.

## Syntax side by side

| | PostgreSQL 17 | MySQL 8.4 | Oracle 23ai | SQL Server 2022 |
|---|---|---|---|---|
| Create / drop | `CREATE INDEX ix ON t (c)` / `DROP INDEX ix` | `... ON t (c)` / `DROP INDEX ix ON t` | `... ON t (c)` / `DROP INDEX ix` | `... ON t (c)` / `DROP INDEX ix ON t` |
| Covering columns | `INCLUDE (c2)` (11+) | extra key column | extra key column | `INCLUDE (c2)` |
| Partial index | `... WHERE status = 'open'` | none (functional index on a `CASE`, NULLs still stored) | index on `CASE WHEN ... THEN c END` (all-NULL keys are not stored) | `... WHERE status = 'open'` (filtered index) |
| Expression index | `ON t (LOWER(email))` | `ON t ((LOWER(email)))` (8.0.13+, double parentheses) | `ON t (LOWER(email))` | computed column `ADD email_lower AS LOWER(email)`, then index it |
| NULLs in a unique index | many (`NULLS NOT DISTINCT` for one, 15+) | many | many | **one** (use a filtered unique index for many) |
| Estimated plan | `EXPLAIN SELECT ...` | `EXPLAIN FORMAT=TREE SELECT ...` | `EXPLAIN PLAN FOR SELECT ...;` then `SELECT * FROM TABLE(DBMS_XPLAN.DISPLAY)` | `SET SHOWPLAN_TEXT ON` (alone in its batch), then the query |
| Actual plan | `EXPLAIN (ANALYZE, BUFFERS) ...` (runs it) | `EXPLAIN ANALYZE ...` (8.0.18+, runs it) | `/*+ GATHER_PLAN_STATISTICS */` hint, then `DBMS_XPLAN.DISPLAY_CURSOR(NULL, NULL, 'ALLSTATS LAST')` | `SET STATISTICS PROFILE ON` (or `STATISTICS XML`); `SET STATISTICS IO, TIME ON` for reads and CPU |
| Refresh statistics | `ANALYZE t` | `ANALYZE TABLE t` | `DBMS_STATS.GATHER_TABLE_STATS(USER, 'T')` | `UPDATE STATISTICS t` |
| List indexes | `pg_indexes` (columns: `pg_index` + `pg_attribute`) | `information_schema.statistics` or `SHOW INDEX FROM t` | `user_indexes`, `user_ind_columns`, `user_ind_expressions` | `sys.indexes`, `sys.index_columns` |
| Hide before dropping | none built in | `ALTER TABLE t ALTER INDEX ix INVISIBLE` | `ALTER INDEX ix INVISIBLE` | `ALTER INDEX ix ON t DISABLE` (drops the data; `REBUILD` to restore) |

Other index types exist and are out of scope here: PostgreSQL's GIN, GiST, BRIN and hash indexes,
MySQL's full-text and spatial indexes, Oracle's bitmap indexes, SQL Server's columnstore indexes.

## Run it

From `databases/` with the databases running (`make up`):

```bash
make run LESSON=sql/indexes DB=postgresql      # or mysql, oracle, sqlserver; prints every plan
make check LESSON=sql/indexes                  # compare results and catalog with expected.json
```

## When to use it

- Index the columns of frequent, selective `WHERE` conditions and of joins (foreign keys: only
  MySQL indexes them automatically).
- One well-ordered composite index usually beats several single-column ones.
- Make the hot, narrow queries covering; do not add `INCLUDE` columns to every index.
- Partial / filtered indexes for a small, hot subset (open orders, unprocessed jobs, non-NULL
  values in a sparse column).
- Do not index small tables, low-selectivity columns on their own (a status with two values), or
  write-heavy tables beyond what reads really need. Measure with the actual plan, not a guess.

## Common mistakes

- A function or calculation on the indexed column in `WHERE` (`YEAR(created_at) = 2025`,
  `LOWER(email) = ...`, `CAST(id AS VARCHAR) = '42'`), including implicit conversions when a
  string column is compared with a number.
- The wrong column order in a composite index, or expecting it to serve its second column alone.
- Redundant indexes (one is a left prefix of another) and indexes no query uses: every one slows
  every write.
- `LIKE '%term'` with a leading wildcard: no B-tree can seek it. `LIKE 'term%'` can, but in
  PostgreSQL only if the index uses the `C` collation or `text_pattern_ops` (`varchar_pattern_ops`);
  with the container's `en_US.utf8` a plain index is not used for it.
- Reading only the estimated plan, or reading a plan on a tiny test table: with ten rows a full
  scan is the right choice. Refresh statistics after bulk loads.
- Assuming a unique index allows many NULLs on SQL Server.
- `EXPLAIN ANALYZE` on an `UPDATE` or `DELETE`: it really runs it. Wrap it in a transaction and
  roll back.
