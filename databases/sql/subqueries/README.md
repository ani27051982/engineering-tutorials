# Subqueries: scalar, correlated, IN, EXISTS, ANY/ALL, derived tables

Author: Animesh Kumar Dubey

A subquery is a `SELECT` inside another statement, written in parentheses. Where it sits
decides what it must return: a **single value** in `SELECT`, `WHERE` or `HAVING` (a scalar
subquery), a **list** after `IN`, `ANY` or `ALL`, a **yes or no** inside `EXISTS`, or a
**whole table** in `FROM` (a derived table). A subquery that refers to a column of the outer
query is **correlated**: logically it runs once per outer row. Subqueries are standard SQL and
look the same in all four databases; the differences are small (aliases on derived tables,
`LATERAL` versus `CROSS APPLY`, how to take the first row) and the traps are the same
everywhere, above all `NOT IN` with a `NULL` in the list.

| Scripts | [`postgresql.sql`](postgresql.sql) · [`mysql.sql`](mysql.sql) · [`oracle.sql`](oracle.sql) · [`sqlserver.sql`](sqlserver.sql) |
|---|---|
| Uses | `employees`, `departments`, `customers`, `orders`, `order_items`, `products` from [`../seed`](../seed) |
| Checked results | [`expected.json`](expected.json), identical on all four databases |

## How it works

| Where | Returns | Example in the scripts |
|---|---|---|
| `WHERE col > (SELECT ...)` | one value | salary above the company average (122000) |
| `SELECT ..., (SELECT ...)` | one value per row | gap to the top salary |
| `WHERE col IN (SELECT ...)` | a list | products sold in 2025 |
| `WHERE EXISTS (SELECT ...)` | true / false | customers with a cancelled order |
| `col > ALL (...)`, `col > ANY (...)` | a list | more than everyone / anyone in department 7 |
| `FROM (SELECT ...) t` | a table | department averages, then filtered and joined |
| `HAVING AVG(x) > (SELECT ...)` | one value | departments above the company average |
| `JOIN LATERAL` / `CROSS APPLY` | a table per outer row | each customer's latest order |
| `UPDATE ... SET col = (SELECT ...)` | one value per row | store each department's headcount |

- **Scalar subqueries** must return at most one row: zero rows give `NULL`, two rows are a
  runtime error (shown with `-- expect-error`). The error appears only when the data has two
  rows, so a query can work for months and then fail.
- **Correlated subqueries** read `e.dept_id` from the outer row. "Above my department's
  average" is written once as a correlated subquery and once as a join to a derived table of
  department averages; both return the same 7 rows. The join form computes each average once.
- **`ALL` / `ANY`**: `> ALL (list)` means greater than the maximum, `> ANY (list)` greater than
  the minimum. Over an **empty** list `ALL` is true for every row (all 20 employees "earn more
  than everyone in Legal"), and `ANY` is false.
- **`NOT IN` with a `NULL`**: "employees who manage nobody" with
  `emp_id NOT IN (SELECT manager_id FROM employees)` returns nothing, because the CEO's
  `manager_id` is `NULL` and `x <> NULL` is UNKNOWN. `NOT EXISTS` returns the 12 right rows.
- **`LATERAL` / `APPLY`** lets a derived table see the outer row, so it can sort and take the
  first row per customer: a top-N per group without window functions.

## Syntax side by side

| | PostgreSQL | MySQL | Oracle | SQL Server |
|---|---|---|---|---|
| Derived table alias | required before 16, optional since | required | optional | required |
| `ORDER BY` in a derived table | allowed | allowed (usually ignored) | allowed | only with `TOP`/`OFFSET` |
| Correlated table expression | `JOIN LATERAL (...) x ON TRUE` | `JOIN LATERAL (...) x ON TRUE` (8.0.14+) | `CROSS APPLY (...) x` or `CROSS JOIN LATERAL` (12c+) | `CROSS APPLY (...) x`, `OUTER APPLY` |
| First row inside it | `FETCH FIRST 1 ROW ONLY` / `LIMIT 1` | `LIMIT 1` | `FETCH FIRST 1 ROW ONLY` | `TOP (1)` |
| `ANY` / `SOME` / `ALL` | yes | yes | yes | yes |
| Row value `IN` (`(a, b) IN (SELECT x, y ...)`) | yes | yes | yes | no (use `EXISTS`) |
| Subquery reading the `UPDATE`/`DELETE` target table | allowed | error 1093 (wrap it in a derived table) | allowed | allowed |
| Scalar subquery with two rows | error | error 1242 | ORA-01427 | error 512 |

## Run it

From `databases/` with the databases running (`make up`):

```bash
make run LESSON=sql/subqueries DB=postgresql      # or mysql, oracle, sqlserver
make check LESSON=sql/subqueries                  # compare all four with expected.json
```

## When to use which

- `EXISTS` / `NOT EXISTS` for "has a partner / has none": NULL-safe, never duplicates rows.
- `IN (subquery)` is fine for semi joins; avoid `NOT IN (subquery)` unless the column is
  `NOT NULL` (and add `WHERE col IS NOT NULL` anyway, for the day it is not).
- A derived table or a CTE (see [`../ctes`](../ctes)) when you must aggregate first and then
  join or filter on the aggregate.
- A correlated subquery when it reads most naturally; check the plan on large tables and
  rewrite as a join to a pre-aggregated derived table if it runs once per row.
- `LATERAL` / `APPLY` for "the top N rows per parent" when there is an index on
  (parent, every `ORDER BY` column): it can seek once per parent instead of ranking every row.
  Check the plan, because not every database stops early (measured in
  [`../windowpatterns`](../windowpatterns)).

## Common mistakes

- `NOT IN (SELECT nullable_col ...)`: the result is empty as soon as one `NULL` appears.
- A scalar subquery that "always" returns one row until the data changes; add the key that
  makes it unique, or aggregate (`MAX`), or use `EXISTS`.
- Reading `> ANY` as "greater than all": `ANY` is "at least one".
- Forgetting that `ALL` over an empty list is true: "more expensive than every product in an
  empty category" matches everything.
- Writing a correlated subquery in `SELECT` for several columns of the same related row (one
  subquery per column, each run per row). Join once, or use `LATERAL` / `APPLY`.
- Putting `ORDER BY` in a subquery and expecting the outer query to keep that order: only the
  outermost `ORDER BY` decides the order of the result.
