# Core SQL, taught on PostgreSQL, MySQL, Oracle and SQL Server

Author: Animesh Kumar Dubey

These 21 lessons teach SQL once and run it on four databases: PostgreSQL 17, MySQL 8.4,
Oracle 23ai Free and SQL Server 2022. Every lesson folder holds one script per database
(`postgresql.sql`, `mysql.sql`, `oracle.sql`, `sqlserver.sql`) with the same steps in the
same order, a README that puts the syntax side by side, and an `expected.json` with the rows
each checked query must return. Most results are identical on all four databases; where a
difference is the point of the lesson (Oracle storing `''` as `NULL`, MySQL and SQL Server
sorting `NULL` first), it is recorded in an `expected.<db>.json` and explained in the README.

Work through them in order: each lesson assumes the ones above it.

## Lessons

| # | Lesson | What it covers |
|---|---|---|
| 1 | [`datatypes`](datatypes) | Connecting with psql, mysql, SQLcl/SQL*Plus and sqlcmd; `CREATE TABLE`; choosing types (integers, exact `DECIMAL` versus float rounding, `VARCHAR`/`VARCHAR2`/`NVARCHAR`, text and `CLOB`, dates, timestamps and time zones, booleans); identity columns; `DEFAULT`, `NOT NULL`, `CHECK`; Oracle's `''` = `NULL`; implicit conversions |
| 2 | [`querying`](querying) | `SELECT`, `WHERE` (`AND`/`OR` precedence, `IN`, `BETWEEN`, `LIKE` with escapes, `IS NULL` and three-valued logic), `ORDER BY` and where `NULL`s sort, `DISTINCT`, `LIMIT` / `TOP` / `FETCH FIRST` / `OFFSET`, `CASE`, `COALESCE`, `NULLIF`, string and date functions |
| 3 | [`joins`](joins) | Inner, left, right and full outer joins (MySQL emulation), cross and self joins, semi joins (`EXISTS`, `IN`), anti joins and the `NOT IN` `NULL` trap, conditions in `ON` versus `WHERE` |
| 4 | [`aggregates`](aggregates) | `COUNT(*)` / `COUNT(col)` / `COUNT(DISTINCT)`, `SUM`/`AVG`/`MIN`/`MAX`, `GROUP BY`, `HAVING` versus `WHERE`, `NULL` in aggregates, SQL Server's integer `AVG`, `ROLLUP`, `GROUPING SETS`, `CUBE`, `STRING_AGG` / `GROUP_CONCAT` / `LISTAGG` |
| 5 | [`subqueries`](subqueries) | Scalar, correlated, `IN`, `EXISTS`, `ANY`/`ALL`, derived tables, subqueries in `SELECT`/`FROM`/`WHERE`/`HAVING`, the `NOT IN` trap, rewriting correlated subqueries as joins, `LATERAL` / `CROSS APPLY` |
| 6 | [`ctes`](ctes) | `WITH`, several CTEs, a CTE used twice, recursive CTEs for the org chart and the department tree, generating a date series, recursion limits and cycle detection per database, CTE versus subquery versus temporary table |
| 7 | [`partitionby`](partitionby) | Window aggregates with `PARTITION BY` versus `GROUP BY`, `ROWS` versus `RANGE` frames, the default frame, running totals, moving averages, share of total, frame support per database |
| 8 | [`ranking`](ranking) | `ROW_NUMBER`, `RANK`, `DENSE_RANK`, `NTILE`, `PERCENT_RANK`, `CUME_DIST` and how each numbers ties |
| 9 | [`valuefunctions`](valuefunctions) | `LAG`, `LEAD`, `FIRST_VALUE`, `LAST_VALUE`, `NTH_VALUE`: reading other rows of the window |
| 10 | [`windowpatterns`](windowpatterns) | Window function patterns: top N per group, latest row per key, percent of total, finding duplicates, gaps and islands, medians |
| 11 | [`setoperations`](setoperations) | `UNION`, `UNION ALL`, `INTERSECT`, `EXCEPT` / `MINUS` |
| 12 | [`pivot`](pivot) | Pivot and unpivot: rows to columns and back (conditional aggregation, `PIVOT` / `UNPIVOT`) |
| 13 | [`indexes`](indexes) | B-tree indexes, composite and covering indexes, partial and expression indexes, reading execution plans |
| 14 | [`transactions`](transactions) | `COMMIT`, `ROLLBACK`, savepoints, isolation levels and row locks, shown with two sessions (`NOWAIT`, `SKIP LOCKED`, lock timeouts) |
| 15 | [`schemadesign`](schemadesign) | Schema design: keys, constraints and normalization |
| 16 | [`views`](views) | Views, updatable views and materialized views |
| 17 | [`procedures`](procedures) | Stored procedures, functions, error handling and triggers in PL/pgSQL, MySQL, PL/SQL and T-SQL |
| 18 | [`partitioning`](partitioning) | Table partitioning: range, list and hash |
| 19 | [`json`](json) | JSON in a relational table: store and validate, extract values, unnest arrays, build documents, update, index |
| 20 | [`security`](security) | Users, roles and privileges, and keeping data safe |
| 21 | [`operations`](operations) | Day-to-day operation: statistics, maintenance, monitoring and backups |

## The sample data

Every lesson starts from the same small company, defined once in
[`../tools/make_seed.py`](../tools/make_seed.py) and written out per database to
[`seed/`](seed) (`postgresql.sql`, `mysql.sql`, `oracle.sql`, `sqlserver.sql`). Only the
types and literal syntax differ between the four files, so a query returns the same rows
everywhere. Change the data in `make_seed.py` and run `make seed`; never edit the seed files.

| Table | Rows | What it is for |
|---|---|---|
| `departments` | 8 | A small tree through `parent_dept_id` (Head Office → Engineering → Platform, Data; Sales → Marketing; Finance) for recursive CTEs. Legal has no employees, for outer and anti joins. |
| `employees` | 20 | `manager_id` builds the org chart (self joins, recursive CTEs). Two salary ties (Meera and Tom at 150000, Priya and Arjun at 120000) for ranking and frames. Hugo has no department, for `NULL` handling in joins, `NOT IN` and `GROUP BY`. |
| `customers` | 10 | Customers in four countries; Juniper Health never ordered (anti joins). |
| `products` | 10 | Three categories with list prices; the Webcam was never sold. |
| `orders` | 24 | Orders from January 2024 to March 2025 with a status (delivered, cancelled, shipped, pending), for aggregates by month, year and status. |
| `order_items` | 37 | Order lines (order, product, quantity, price paid); two lines sold below list price. Revenue = `quantity * unit_price`. |
| `daily_sales` | 25 | Daily amounts for two regions, 1 to 14 January 2025. North skips 4, 5 and 9 January: gaps and islands, filling missing days, `ROWS` versus `RANGE` frames, running totals and pivots. |

## Run a lesson

Start the databases once from `databases/` with `make up` (Docker), then:

```bash
make run LESSON=sql/joins DB=postgresql      # print every checked query's rows (or mysql, oracle, sqlserver)
make check LESSON=sql/joins                  # run on all four databases and compare with expected.json
make record LESSON=sql/joins DB=postgresql   # rewrite expected.json after changing a lesson
```

`make run` and `make check` call [`../tools/sqlrun.py`](../tools/sqlrun.py), which gives the
lesson a fresh schema (PostgreSQL), database (MySQL, SQL Server) or user (Oracle), loads the
seed, and runs the script statement by statement the way each database's own client would.
Comments such as `-- check: name` mark the queries whose rows are compared, and
`-- expect-error` marks statements that must fail (constraint violations, the errors a lesson
demonstrates).

The scripts are plain SQL and also run in the native clients against an empty schema: load
the seed first, then the lesson (for example `psql -f seed/postgresql.sql -f joins/postgresql.sql`).
For SQL Server start `sqlcmd` with `-I`: it switches `QUOTED_IDENTIFIER` on, which filtered
indexes, indexed views and indexes on computed columns need.
The connect command for each client is in [`datatypes`](datatypes/README.md#connecting).
