# DISTINCT ON: the first row of each group

Author: Animesh Kumar Dubey

`SELECT DISTINCT ON (key) ...` is a PostgreSQL extension to standard SQL. It returns exactly
one row for each distinct value of `key`: the first row of that group in the query's
`ORDER BY`. That answers the everyday question "the latest order per customer" (or "the
best-paid employee per department") in one short query that can return every column of the
chosen row, something `GROUP BY` with `MAX()` cannot do. The lesson compares it with the
portable `ROW_NUMBER()` approach and shows where each fits.

| Script | [`postgresql.sql`](postgresql.sql) |
|---|---|
| Uses | the shared sample data in [`../../sql/seed`](../../sql/seed) (orders, employees, daily_sales) |
| Checked results | [`expected.json`](expected.json) |

## How it works

```sql
SELECT DISTINCT ON (customer_id) customer_id, order_id, order_date, status
FROM orders
ORDER BY customer_id, order_date DESC, order_id DESC;
```

1. The rows are sorted by the whole `ORDER BY`.
2. For each new value of the `DISTINCT ON` expressions, the first row is kept and the rest
   of the group is skipped.

Rules that follow from this:

- `ORDER BY` must start with the `DISTINCT ON` expressions (same order); PostgreSQL raises
  "SELECT DISTINCT ON expressions must match initial ORDER BY expressions" otherwise.
- The columns after them in `ORDER BY` choose the winner. Add a unique tie-breaker, or the
  winner among equal values is arbitrary.
- To sort the final result differently, wrap the query and sort outside.
- One row per group, always. If ties should all come back, use `RANK()` or `DENSE_RANK()`.

### DISTINCT ON or ROW_NUMBER?

| | `DISTINCT ON` | `ROW_NUMBER() ... WHERE rn = 1` |
|---|---|---|
| Portability | PostgreSQL only (and a few derivatives) | every database in this repo |
| Length | one query | subquery or CTE |
| Ties | never kept | never kept (`RANK` keeps them) |
| Top N > 1 per group | not possible | `WHERE rn <= n` |
| Plan with a matching index | `Unique` over an index scan | `WindowAgg` with a run condition over an index scan |

With an index on `(customer_id, order_date DESC, order_id DESC)` both read the rows in
index order without sorting; the lesson prints both plans. When there are very many rows
per group and few groups, neither is ideal because both still read every row; the fastest
pattern then is a `LATERAL ... LIMIT 1` per group (see [`../lateral`](../lateral)) or a
recursive "loose index scan".

## Comparison with the other databases

| | PostgreSQL | MySQL 8.4 | Oracle 23ai | SQL Server 2022 |
|---|---|---|---|---|
| First row per group | `DISTINCT ON`, or `ROW_NUMBER` | `ROW_NUMBER` | `ROW_NUMBER`, or `MAX(col) KEEP (DENSE_RANK LAST ORDER BY ...)` | `ROW_NUMBER`, or `CROSS APPLY (SELECT TOP 1 ...)` |
| Filter a window result in the same query | no (subquery) | no (subquery) | `QUALIFY` from 26ai; before that no (subquery) | no (subquery) |

## Run it

From `databases/` with the databases running (`make up`):

```bash
make run LESSON=postgresql/distincton DB=postgresql
make check LESSON=postgresql/distincton
```

## When to use it

- Latest status, price or reading per entity in PostgreSQL-only code.
- De-duplicating imported data, keeping the newest or most complete row per business key.
- Use `ROW_NUMBER` instead when the SQL must run on other databases or when you need the
  top N rather than the top 1.

## Common mistakes

- No tie-breaker after the sort column, so the chosen row changes between runs.
- Expecting `DISTINCT ON (a)` to behave like `DISTINCT a`: it returns whole rows, one per key.
- Trying to sort the result by another column in the same query level.
- Using it when ties matter: it silently drops all but one.
