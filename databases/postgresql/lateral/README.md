# LATERAL joins: a subquery that runs once per row

Author: Animesh Kumar Dubey

A subquery in `FROM` normally cannot see the other tables in the same `FROM` clause: each
item is planned on its own and then joined. `LATERAL` removes that restriction. A lateral
subquery may refer to columns of every item listed before it, so conceptually it is
evaluated once for each of those rows, like a correlated subquery that is allowed to return
several rows and several columns. That makes it the natural tool for "the top N rows per
group", for reusing computed values, and for calling set-returning functions per row.

| Script | [`postgresql.sql`](postgresql.sql) |
|---|---|
| Uses | the shared sample data in [`../../sql/seed`](../../sql/seed) (customers, orders, order_items) |
| Checked results | [`expected.json`](expected.json) |

## How it works

```sql
SELECT c.customer_name, t.order_id, t.order_value
FROM customers c
CROSS JOIN LATERAL (
    SELECT ot.order_id, ot.order_value
    FROM order_totals ot
    WHERE ot.customer_id = c.customer_id      -- refers to the row on the left
    ORDER BY ot.order_value DESC, ot.order_id
    LIMIT 2
) t;
```

- `CROSS JOIN LATERAL` behaves like an inner join: a left row whose subquery returns nothing
  disappears (customer 10 has no orders).
- `LEFT JOIN LATERAL (...) t ON true` keeps such rows with `NULL`s. `ON true` is required by
  the grammar; the real join condition lives inside the subquery.
- Functions in `FROM` (`generate_series`, `unnest`, `jsonb_array_elements`, your own
  `RETURNS TABLE` functions) are implicitly lateral, so `FROM orders o, generate_series(o.order_date, ...)` works without the keyword.
- The plan is a Nested Loop with the lateral subquery on the inner side. With an index on
  the correlated column (here `orders (customer_id, order_date DESC)`), each inner run reads
  only the rows it returns and `LIMIT` stops early. The lesson prints that plan.

### LATERAL or ROW_NUMBER for top N per group?

Both give the same rows (the lesson checks both). `ROW_NUMBER() OVER (PARTITION BY ...)`
numbers every row of every group and then filters, which is best when groups are small or
you need most of each group. `LATERAL ... LIMIT n` is best when groups are large, `n` is small
and an index matches the inner `ORDER BY`: it reads n index entries per group and stops.

## Comparison with the other databases

| | PostgreSQL | MySQL 8.4 | Oracle 23ai | SQL Server 2022 |
|---|---|---|---|---|
| Inner form | `CROSS JOIN LATERAL (...) t` | `JOIN LATERAL (...) t ON true` (8.0.14+) | `CROSS JOIN LATERAL (...)` or `CROSS APPLY (...)` | `CROSS APPLY (...) t` |
| Outer form | `LEFT JOIN LATERAL (...) t ON true` | `LEFT JOIN LATERAL (...) t ON true` | `OUTER APPLY (...)` | `OUTER APPLY (...) t` |
| Limit inside | `LIMIT 2` | `LIMIT 2` | `FETCH FIRST 2 ROWS ONLY` | `TOP (2)` |
| Table function per row | implicit lateral | `JSON_TABLE` only | `TABLE(f(x))` | `CROSS APPLY dbo.f(x)` |

## Run it

From `databases/` with the databases running (`make up`):

```bash
make run LESSON=postgresql/lateral DB=postgresql
make check LESSON=postgresql/lateral
```

## When to use it

- Top N per group, latest row per group with several columns, nearest match per row.
- Several related aggregates per outer row (first order, last order, gap) in one subquery.
- Naming an expression once (`CROSS JOIN LATERAL (SELECT a * b AS total) x`) so `WHERE` and
  `ORDER BY` can use it.
- Expanding arrays or JSON stored in a row and joining the elements.

## Common mistakes

- Forgetting `LATERAL`: the subquery then cannot reference the outer table and fails with
  "invalid reference to FROM-clause entry".
- Using `CROSS JOIN LATERAL` when rows without matches must stay: use `LEFT JOIN LATERAL ... ON true`.
- `LIMIT` without a tie-breaker in the inner `ORDER BY`: "top 2" changes between runs.
- No index on the correlated column: every outer row then scans the inner table.
