# MERGE: upserts, conditional updates, DELETE WHERE, DML error logging

Author: Animesh Kumar Dubey

`MERGE` compares a source (a table, view or query) with a target table on a join
condition and, in one statement, updates the rows that match and inserts the rows that do
not. Oracle has no `INSERT ... ON CONFLICT` and no `ON DUPLICATE KEY UPDATE`: `MERGE` is
how Oracle upserts. Oracle's `MERGE` goes beyond the SQL standard with a `WHERE` on each
branch and a `DELETE WHERE` inside the update branch, and any DML statement, `MERGE`
included, can send bad rows to an error table with `LOG ERRORS` instead of failing as a
whole.

| Script | [`oracle.sql`](oracle.sql) |
|---|---|
| Uses | the shared sample data in [`../../sql/seed`](../../sql/seed) (products, customers) |
| Checked results | [`expected.json`](expected.json) |

## How it works

```sql
MERGE INTO product_catalog t
USING price_feed s
ON (t.product_id = s.product_id)                 -- parentheses are required in Oracle
WHEN MATCHED THEN
    UPDATE SET t.unit_price = s.unit_price, t.active = ...
    WHERE t.unit_price <> s.unit_price OR s.discontinued = 'Y'   -- skip no-op updates
    DELETE WHERE t.active = 'N'                  -- checked AFTER the update
WHEN NOT MATCHED THEN
    INSERT (...) VALUES (...)
    WHERE s.discontinued = 'N';                  -- may only use source columns
```

- `DELETE WHERE` sees the **updated** values and applies only to rows the update branch
  actually touched. A row skipped by the update `WHERE` is never deleted, even if it
  matches the delete condition.
- `SQL%ROWCOUNT` after `MERGE` counts updated plus inserted rows (deleted ones count as
  updated). It is a PL/SQL attribute: copy it into a variable before using it in SQL.
- Either branch can be left out: an update-only `MERGE` is a correlated update that reads
  the source once.
- A one-row source from `DUAL` built from bind variables is the usual single-row upsert
  from an application.
- `ORA-30926`: two source rows hit the same target row; deduplicate the source first
  (`ROW_NUMBER()` or `GROUP BY`). `ORA-38104`: the `ON` columns cannot be updated.
- **DML error logging.** `DBMS_ERRLOG.CREATE_ERROR_LOG('T')` creates `ERR$_T`. Adding
  `LOG ERRORS INTO err$_t ('tag') REJECT LIMIT UNLIMITED` to the statement writes each
  failing row there with `ORA_ERR_NUMBER$`, `ORA_ERR_MESG$`, `ORA_ERR_OPTYP$` and your tag,
  and lets the good rows through. The error rows are written autonomously: a later
  `ROLLBACK` undoes the merged rows but keeps the log.

## Syntax side by side

| | Oracle | PostgreSQL 17 | MySQL 8.4 | SQL Server |
|---|---|---|---|---|
| Standard `MERGE` | yes (9i+) | yes (15+) | no | yes (2008+) |
| Native upsert | `MERGE` only | `INSERT ... ON CONFLICT DO UPDATE` | `INSERT ... ON DUPLICATE KEY UPDATE` | `MERGE`, or `UPDATE` + `INSERT` |
| Condition per branch | `UPDATE ... WHERE`, `INSERT ... WHERE` | `WHEN MATCHED AND cond` | n/a | `WHEN MATCHED AND cond` |
| Delete in the same statement | `DELETE WHERE` inside the update branch | `WHEN MATCHED THEN DELETE`, `WHEN NOT MATCHED BY SOURCE` (17) | n/a | `WHEN MATCHED THEN DELETE`, `WHEN NOT MATCHED BY SOURCE` |
| See what happened per row | `RETURNING ... BULK COLLECT INTO` (23ai) gives the changed rows, not the action; before that only the total, `SQL%ROWCOUNT` | `RETURNING merge_action()` (17) | n/a | `OUTPUT $action` |
| Keep going past bad rows | `LOG ERRORS INTO` | no (use `ON CONFLICT DO NOTHING` for keys only) | `INSERT IGNORE` (turns errors into warnings) | no |

The SQL Server version of this lesson, with its own pitfalls, is
[`../../sqlserver/merge`](../../sqlserver/merge).

## Run it

From `databases/` with the databases running (`make up`):

```bash
make run LESSON=oracle/merge DB=oracle
make check LESSON=oracle/merge
```

## When to use it

- Loading a staging table or a feed into a target: one pass over both, one statement.
- Single-row upserts from an application, with a retry on `DUP_VAL_ON_INDEX` for the rare
  race where two sessions insert the same new key at once.
- `LOG ERRORS` for bulk loads where a handful of bad rows should not stop millions of good
  ones; then fix and reload the rows in the error table.

## Common mistakes

- Duplicate keys in the source (`ORA-30926`). It can also appear when the source changes
  while the statement runs.
- Expecting `DELETE WHERE` to delete rows the update branch skipped.
- Updating every matched row even when nothing changed: more redo, more undo, triggers
  fire, "last updated" columns lie. Add a `WHERE` to the update branch.
- Comparing nullable columns with `<>` in that `WHERE`: `NULL <> 5` is not true, so a
  change from or to `NULL` is missed. Use `DECODE(a, b, 0, 1) = 1` (`DECODE` calls two `NULL`s
  equal). Wrapping the test, as in `NOT (a = b OR (a IS NULL AND b IS NULL))`, does not help:
  with one `NULL` side `a = b` is unknown, and `NOT` of unknown is unknown too.
- Forgetting that the error log table keeps rows across runs: clear it or filter by tag.
