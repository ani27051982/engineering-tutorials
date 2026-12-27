# CROSS APPLY and OUTER APPLY

Author: Animesh Kumar Dubey

`APPLY` runs a table expression once for every row of the table on its left, and that
expression may use the left row's columns. A normal `JOIN` cannot do that, because both
sides of a join are independent of each other. `CROSS APPLY` keeps only the left rows for
which the right side returned something, like an inner join; `OUTER APPLY` keeps every left
row and fills `NULL`s, like a left join. With `APPLY` you can take the top N rows per group,
call a table-valued function per row, shred JSON per row, and unpivot with a `VALUES`
list.

| Script | [`sqlserver.sql`](sqlserver.sql) |
|---|---|
| Uses | the shared sample data in [`../../sql/seed`](../../sql/seed) (customers, orders, order_items, employees) plus a small JSON table |
| Checked results | [`expected.json`](expected.json) |

## How it works

```sql
SELECT c.customer_name, recent.order_id
FROM customers c
CROSS APPLY (SELECT TOP (2) o.order_id, o.order_date
             FROM orders o
             WHERE o.customer_id = c.customer_id      -- uses the outer row
             ORDER BY o.order_date DESC, o.order_id DESC) AS recent;
```

- **Top N per group.** The subquery may use `TOP` and `ORDER BY` because it runs per
  customer. With an index on `(customer_id, order_date)` this is one seek per customer, with no
  sort: `order_id` is the clustered key, which SQL Server adds to the end of the index, so the
  whole `ORDER BY` is there. On a heap, or with another tie-breaker, name that column in the
  index too, or every customer's orders are read and sorted.
  `OUTER APPLY` keeps Juniper Health, which has no orders.
- **Table-valued functions.** `CROSS APPLY dbo.customer_spend(c.customer_id)`. An *inline*
  TVF (`RETURNS TABLE AS RETURN (SELECT ...)`) is expanded into the query like a view with
  parameters; a *multi-statement* TVF (`RETURNS @t TABLE ... BEGIN ... END`) is a black box
  with a fixed row estimate of 100. (Interleaved execution, 2017+, replaces that guess by the
  real count, but not for a function called per row by `APPLY`.)
- **APPLY as "let".** `CROSS APPLY (SELECT e.salary / 12 AS monthly) AS calc` names an
  expression once; `calc.monthly` can then be used in `SELECT`, `WHERE` and `ORDER BY`, and
  a second `APPLY` can build on it.
- **Unpivot with `VALUES`.** `CROSS APPLY (VALUES ('signup', c.signup_date), ('first order',
  agg.first_order)) AS d (event, event_date)` turns columns into rows. Unlike `UNPIVOT` it
  keeps `NULL`s and can mix expressions.
- **OPENJSON.** `CROSS APPLY OPENJSON(payload) WITH (customer NVARCHAR(100) '$.customer',
  lines NVARCHAR(MAX) '$.lines' AS JSON)` shreds each row's document; a second `APPLY` over
  `lines` gives one row per order line. An empty array produces no rows, so `CROSS APPLY`
  drops that order and `OUTER APPLY` keeps it.
- **STRING_SPLIT.** `CROSS APPLY STRING_SPLIT(tags, ',', 1)`: the third argument (2022+) adds
  an `ordinal` column; without it the order of the pieces is not guaranteed.

## Syntax side by side

| | SQL Server | PostgreSQL | MySQL 8.4 | Oracle |
|---|---|---|---|---|
| Correlated table expression, inner | `CROSS APPLY (...)` | `CROSS JOIN LATERAL (...)` or `, LATERAL (...)` | `JOIN LATERAL (...) ON TRUE` (8.0.14+) | `CROSS APPLY` or `CROSS JOIN LATERAL` (12c+) |
| Correlated table expression, outer | `OUTER APPLY (...)` | `LEFT JOIN LATERAL (...) ON TRUE` | `LEFT JOIN LATERAL (...) ON TRUE` | `OUTER APPLY` |
| Per-row JSON to rows | `OPENJSON ... WITH` | `jsonb_to_recordset`, `JSON_TABLE` (17) | `JSON_TABLE` | `JSON_TABLE` |
| Split a string | `STRING_SPLIT(s, ',', 1)` | `string_to_table` / `regexp_split_to_table` with `WITH ORDINALITY` | `JSON_TABLE` trick or recursive CTE | `REGEXP_SUBSTR ... CONNECT BY LEVEL` |

The PostgreSQL side of this idea is [`../../postgresql/lateral`](../../postgresql/lateral);
the portable "top N per group" with window functions is in
[`../../sql/windowpatterns`](../../sql/windowpatterns).

## Run it

From `databases/` with the databases running (`make up`):

```bash
make run LESSON=sqlserver/apply DB=sqlserver
make check LESSON=sqlserver/apply
```

## When to use it

- Top N per group when there are few groups, many rows per group, and an index on
  (group, sort key).
- Calling an inline table-valued function per row.
- Shredding JSON or delimited strings stored in a column.
- Naming intermediate expressions instead of repeating them.

## Common mistakes

- Using `CROSS APPLY` where rows without matches must stay: use `OUTER APPLY`.
- Forgetting the tie-breaker in the inner `ORDER BY`, so "the latest order" changes between
  runs when two orders share a date.
- Multi-statement TVFs in `APPLY` over large inputs: poor estimates and row-by-row execution.
  Rewrite as inline TVFs.
- Expecting `STRING_SPLIT` without the ordinal argument to return pieces in order.
- `OPENJSON` with the wrong path case: JSON paths are case-sensitive, and a missing path
  returns `NULL` in lax mode instead of failing.
