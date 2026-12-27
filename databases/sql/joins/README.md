# Joins: inner, outer, cross, self, semi and anti joins

Author: Animesh Kumar Dubey

A join pairs rows of two tables that satisfy the `ON` condition. Every kind of join agrees
on the matching pairs; they differ only in what happens to a row that has **no partner**.
An inner join drops it, a left, right or full outer join keeps it and fills the other side
with `NULL`s, and a semi or anti join does not return the partner at all, only whether one
exists. Most join bugs are about those unmatched rows, so the sample data has some on
purpose: Hugo (employee 20) has no department, Legal (department 8) has no employees,
Juniper Health (customer 10) never ordered.

| Scripts | [`postgresql.sql`](postgresql.sql) · [`mysql.sql`](mysql.sql) · [`oracle.sql`](oracle.sql) · [`sqlserver.sql`](sqlserver.sql) |
|---|---|
| Uses | `employees`, `departments`, `customers`, `orders`, `order_items`, `products`, `daily_sales` from [`../seed`](../seed), plus a `salary_bands` table |
| Checked results | [`expected.json`](expected.json), identical on all four databases |

## How it works

```
employees (left)        departments (right)
 Asha    -> 1  -----------  1 Head Office
 ...                        ...
 Hugo    -> NULL            8 Legal   (nobody points here)

INNER JOIN   matched pairs only                 19 rows (Hugo and Legal gone)
LEFT JOIN    every employee, dept may be NULL   20 rows (Hugo with NULL)
RIGHT JOIN   every department, emp may be NULL  20 rows (Legal with NULL)
FULL JOIN    both kinds of leftovers            21 rows
```

- **Inner join** (`JOIN` = `INNER JOIN`): only pairs that match.
- **Left / right outer join**: all rows of one side; the other side's columns are `NULL` where
  nothing matched. A right join is a left join with the tables swapped.
- **Full outer join**: unmatched rows from both sides. MySQL has none: the lesson builds it
  from a `LEFT JOIN` and the right-only rows of a `RIGHT JOIN` with `UNION ALL`.
- **Cross join**: every row with every row (2 regions times 3 categories = 6 rows), useful to
  build a complete grid before filling in figures.
- **Self join**: the table twice under two aliases, here employee and manager. It is a `LEFT`
  join so the CEO, who has no manager, stays.
- **Semi join** (`EXISTS`, or `IN (subquery)`): "rows that have at least one partner", each
  returned once. A plain join returns a customer once per matching order (24 rows versus 9).
- **Anti join**: "rows with no partner". Three spellings:
  `NOT EXISTS` (correct and NULL-safe), `LEFT JOIN ... WHERE right.key IS NULL` (correct), and
  `NOT IN (subquery)`, which returns **nothing** as soon as the subquery yields a `NULL`
  (Hugo's `dept_id`). `x NOT IN (1, 2, NULL)` means `x <> 1 AND x <> 2 AND x <> NULL`, and the
  last comparison is UNKNOWN.
- **`ON` versus `WHERE` in an outer join**: a condition on the right table placed in `ON`
  decides what matches and keeps every left row; placed in `WHERE` it runs after the join,
  removes the `NULL` rows, and turns the left join into an inner join (8 departments versus 4).
- **Non-equi join**: `ON` may be any condition, for example `salary >= min AND salary < max`. For
  bands that touch, prefer this half-open form to `BETWEEN`, which leaves gaps for decimal values.

## Syntax side by side

| | PostgreSQL | MySQL | Oracle | SQL Server |
|---|---|---|---|---|
| Inner, left, right, cross join | yes | yes | yes | yes |
| `FULL OUTER JOIN` | yes | no: `LEFT JOIN` `UNION ALL` right-only rows | yes | yes |
| `NATURAL JOIN`, `USING (col)` | yes | yes | yes | no |
| Table alias keyword | `employees AS e` or `employees e` | both | `employees e` only (`AS` is an error) | both |
| Lateral join (subquery that sees the left row) | `JOIN LATERAL` | `JOIN LATERAL` (8.0.14+) | `CROSS APPLY` / `LATERAL` (12c+) | `CROSS APPLY` / `OUTER APPLY` |
| Old outer-join syntax | none | none | `WHERE a.x = b.x(+)` (avoid) | `*=` (removed) |
| Semi / anti join | `EXISTS` / `NOT EXISTS` everywhere | | | |

## Run it

From `databases/` with the databases running (`make up`):

```bash
make run LESSON=sql/joins DB=postgresql      # or mysql, oracle, sqlserver
make check LESSON=sql/joins                  # compare all four with expected.json
```

## When to use which

- Use `INNER JOIN` when a row is meaningless without its partner (an order line without its product).
- Use `LEFT JOIN` when the left rows must all appear (every department, every customer), and
  aggregate with `COUNT(right.key)` so unmatched rows count as 0, not 1.
- Use `EXISTS` / `NOT EXISTS` when you only need to know whether a partner exists; it never
  multiplies rows and is safe with `NULL`s. Prefer `NOT EXISTS` over `NOT IN` for anti joins.
- Use `CROSS JOIN` deliberately and with small inputs: the row count is the product.

## Common mistakes

- `NOT IN (SELECT col ...)` where `col` can be `NULL`: the query returns no rows at all.
- Filtering the right table of a `LEFT JOIN` in `WHERE` (`WHERE e.salary > 100000`): the
  unmatched rows disappear. Put the condition in `ON`, or write `WHERE e.emp_id IS NULL OR ...`.
- Joining to a one-to-many table and then `SUM`ming a column of the "one" side: the value is
  counted once per matching row. Aggregate before joining, or use `EXISTS`.
- Adding `DISTINCT` to hide duplicates from a join that should have been a semi join.
- A forgotten join condition (or `ON 1 = 1`): an accidental cross join.
- In the anti join via `LEFT JOIN`, testing a right-table column that can be `NULL` on matched
  rows too; test the join key or a `NOT NULL` column.
