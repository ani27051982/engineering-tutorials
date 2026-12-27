# Aggregate FILTER (WHERE ...) versus CASE

Author: Animesh Kumar Dubey

`aggregate(...) FILTER (WHERE condition)` passes only the rows that satisfy the condition
to that one aggregate, while the other aggregates in the same `SELECT` still see every row.
It is standard SQL (SQL:2003) and PostgreSQL has supported it since 9.4. Every database can
do the same with `CASE WHEN ... END` inside the aggregate, but that trick has two well-known
bugs (`ELSE 0` in `COUNT` and in `AVG`) and does not work cleanly with `array_agg` or
`string_agg`. The lesson builds status counts, a revenue pivot, a median per department and
a filtered running total, each next to its `CASE` equivalent.

| Script | [`postgresql.sql`](postgresql.sql) |
|---|---|
| Uses | the shared sample data in [`../../sql/seed`](../../sql/seed) (orders, order_items, employees, customers, daily_sales) |
| Checked results | [`expected.json`](expected.json) |

## How it works

| You want | FILTER | CASE equivalent | Trap |
|---|---|---|---|
| count matching rows | `COUNT(*) FILTER (WHERE c)` | `COUNT(CASE WHEN c THEN 1 END)` | `ELSE 0` counts every row |
| sum matching rows | `SUM(x) FILTER (WHERE c)` | `SUM(CASE WHEN c THEN x ELSE 0 END)` | gives 0, FILTER gives `NULL`, when nothing matches |
| average of matching rows | `AVG(x) FILTER (WHERE c)` | `AVG(CASE WHEN c THEN x END)` | `ELSE 0` drags the average down |
| list of matching values | `array_agg(x) FILTER (WHERE c)` | `array_agg(CASE WHEN c THEN x END)` | the list fills up with `NULL`s |

- `FILTER` goes after the aggregate's closing parenthesis and before `OVER` when the
  aggregate is used as a window function: `SUM(x) FILTER (WHERE c) OVER (ORDER BY d)`.
- It also works with ordered-set aggregates: `percentile_cont(0.5) WITHIN GROUP (ORDER BY x) FILTER (WHERE c)`.
- It is only for aggregates. On a plain function it is an error.
- `WHERE` removes rows before grouping, so a group with no matches disappears. `FILTER`
  keeps the group and reports `NULL` (or 0 for `COUNT`).

## Comparison with the other databases

| | PostgreSQL | MySQL 8.4 | Oracle 23ai | SQL Server 2022 |
|---|---|---|---|---|
| `FILTER (WHERE ...)` | yes | no | from 23.26.1 (26ai) | no |
| Portable form | `COUNT(CASE WHEN c THEN 1 END)` | same | same | same |
| MySQL shortcut | | `SUM(c)` works because a condition is 0 or 1 | | |
| Pivot syntax | `crosstab()` from `tablefunc`, or FILTER | none | `PIVOT` | `PIVOT` |

## Run it

From `databases/` with the databases running (`make up`):

```bash
make run LESSON=postgresql/filter DB=postgresql
make check LESSON=postgresql/filter
```

## When to use it

- Reports with one column per category, status or period (a pivot) in PostgreSQL.
- Several conditional counts or sums computed in one pass over the table instead of several
  queries or self-joins.
- Building arrays or strings of only the matching values.
- Use `CASE` instead when the same SQL must run on MySQL, SQL Server or an older Oracle.

## Common mistakes

- `COUNT(CASE WHEN c THEN 1 ELSE 0 END)`: counts every row.
- `AVG(CASE WHEN c THEN x ELSE 0 END)`: averages the zeros too.
- Expecting 0 from `SUM(...) FILTER` when nothing matches: it is `NULL`; wrap in `COALESCE`.
- Integer division in ratios: `COUNT(*) FILTER (...) / COUNT(*)` is 0 or 1; cast to `numeric` first.
- Putting the condition in `WHERE` when other columns of the same query need all rows.
