# Views, updatable views and materialized views

Author: Animesh Kumar Dubey

A **view** is a named, stored `SELECT`. It holds no rows: every query against it runs the
underlying query again, so it is always current, and it can hide joins, columns (salaries) and
complexity behind a simple name. Simple views are **updatable**: an `INSERT`, `UPDATE` or `DELETE`
through them changes the base table, and `WITH CHECK OPTION` stops writes that the view itself
could not see. A **materialized view** stores the result like a table: reads are fast, but the
data is a snapshot that goes **stale** until it is refreshed. Each database does this part
differently, which is the heart of this lesson.

| Scripts | [`postgresql.sql`](postgresql.sql) · [`mysql.sql`](mysql.sql) · [`oracle.sql`](oracle.sql) · [`sqlserver.sql`](sqlserver.sql) |
|---|---|
| Uses | the shared sample data in [`../seed`](../seed) (employees, departments, products, orders, order_items) |
| Checked results | [`expected.json`](expected.json); SQL Server's never-stale indexed view in [`expected.sqlserver.json`](expected.sqlserver.json); MySQL's failed refresh in [`expected.mysql.json`](expected.mysql.json); Oracle's extra ON COMMIT checks in [`expected.oracle.json`](expected.oracle.json) |

## How it works

1. `v_employee_directory` joins employees to departments and leaves out `salary`.
2. `v_engineering` (one table, a `WHERE`, no aggregates) is updatable: a raise through the view
   lands in `employees`.
3. `v_books` accepts a product in category Home, which is then invisible through the view: the
   **disappearing row**.
4. `v_books_checked ... WITH CHECK OPTION` refuses that insert, and refuses an `UPDATE` that would
   move a book out of the view.
5. `v_category_summary` has `GROUP BY`: read-only everywhere.
6. A materialized category revenue summary is built, a new order (2 keyboards, 240) is inserted,
   and the summary is read before and after the refresh:

| Database | What "materialized" means | After the insert, before refresh | Refresh |
|---|---|---|---|
| PostgreSQL | `CREATE MATERIALIZED VIEW` | stale (Electronics 2100) | `REFRESH MATERIALIZED VIEW [CONCURRENTLY]`, manual or scheduled |
| MySQL | **no materialized views**: a summary table | stale | a procedure (`CALL refresh_category_sales()`), run by an `EVENT` |
| Oracle | `CREATE MATERIALIZED VIEW ... REFRESH COMPLETE ON DEMAND` | stale | `DBMS_MVIEW.REFRESH('MV', 'C')`; or `REFRESH FAST ON COMMIT` with an MV log (always current) |
| SQL Server | **indexed view**: `WITH SCHEMABINDING` + unique clustered index | **already current** (2340) | none: maintained inside every write |

The MySQL procedure has an exit handler that rolls back. Without it, an `INSERT` that fails after
the `DELETE` leaves the transaction open with an empty summary, and the next `COMMIT` of that
session publishes the empty table. The script makes one refresh fail and checks that the old rows
are still there (`summary_after_failed_refresh`).

The Oracle script also builds `mv_dept_payroll REFRESH FAST ON COMMIT`: an uncommitted insert
does not change it (`on_commit_pending`), the `COMMIT` does (`on_commit_committed`).

## Syntax side by side

| | PostgreSQL | MySQL | Oracle | SQL Server |
|---|---|---|---|---|
| Create / change | `CREATE OR REPLACE VIEW` (may only add columns at the end) | `CREATE OR REPLACE VIEW` | `CREATE OR REPLACE VIEW` | `CREATE OR ALTER VIEW` (own batch: `GO`) |
| Check option | `WITH [CASCADED \| LOCAL] CHECK OPTION` | same | `WITH CHECK OPTION` (a constraint of type `V`) | `WITH CHECK OPTION` |
| Error when it fires | "new row violates check option" | 1369 CHECK OPTION failed | ORA-01402 | 550 |
| Updatable join views | no (use an `INSTEAD OF` trigger) | yes, one table per statement | yes, key-preserved tables (`USER_UPDATABLE_COLUMNS`) | yes, one table per statement |
| Materialized | `CREATE MATERIALIZED VIEW` | summary table + procedure / event | `CREATE MATERIALIZED VIEW` | indexed view |
| Refresh | `REFRESH MATERIALIZED VIEW [CONCURRENTLY]` (concurrent needs a unique index) | `CALL proc()`; `CREATE EVENT ... EVERY 1 HOUR` | `DBMS_MVIEW.REFRESH`; `ON COMMIT`; `START WITH ... NEXT` | automatic, synchronous |
| Incremental refresh | no (full re-run) | write it yourself | `REFRESH FAST` using `MATERIALIZED VIEW LOG` | always incremental |
| Optimizer uses it for other queries | no | no | `ENABLE QUERY REWRITE` | Enterprise/Developer: index matching; Standard: `WITH (NOEXPAND)` |
| Catalog | `information_schema.views`, `pg_matviews` | `information_schema.views`, `.events` | `USER_VIEWS`, `USER_MVIEWS` | `INFORMATION_SCHEMA.VIEWS`, `sys.views` + `sys.indexes` |

## Run it

From `databases/` with the databases running (`make up`):

```bash
make run LESSON=sql/views DB=oracle        # or postgresql, mysql, sqlserver
make check LESSON=sql/views                # compare all four with the expected files
```

## When to use it

- Plain views: a stable interface over changing tables, hiding columns from a role (see
  [`../security`](../security)), naming a complicated join once.
- `WITH CHECK OPTION` on every view that applications write through, so the view's filter is a
  rule and not a suggestion.
- Materialized views: expensive aggregates read far more often than the data changes, where
  "as of the last refresh" is acceptable (dashboards, reports). Pick the refresh by how stale the
  readers may be: on demand / scheduled (cheap writes, stale reads), Oracle `ON COMMIT` or a
  SQL Server indexed view (current reads, every write pays).

## Common mistakes

- Writing through a view without `WITH CHECK OPTION` and "losing" rows that land outside it.
- `SELECT *` in a view: the column list is fixed when the view is created, so columns added later do
  not appear. PostgreSQL, MySQL and Oracle store the expanded list; SQL Server keeps the text
  `SELECT *`, but the view shows a new column only after `sp_refreshview`.
- MySQL stores the view text with the schema name hard-coded (`` `db`.`products` ``): a view
  copied to another schema still reads the old one.
- Forgetting the unique index before `REFRESH MATERIALIZED VIEW CONCURRENTLY`, or never scheduling
  the refresh at all.
- A SQL Server indexed view on a busy table: every insert pays for the aggregate. Also check the
  `SET` options (`ANSI_NULLS`, `QUOTED_IDENTIFIER`, `ARITHABORT` ON), or writes to the base tables
  fail with error 1934.
- Oracle `REFRESH FAST` without an MV log: `CREATE MATERIALIZED VIEW` fails (ORA-23413). `ON COMMIT`
  with a query Oracle cannot maintain, such as `COUNT(DISTINCT col)`, fails too (ORA-12054). Without
  `COUNT(*)` and `COUNT(col)` next to `SUM(col)` the MV is created, but its fast refresh fails after
  the first `UPDATE` or `DELETE` (ORA-32314).
